package com.xingyan.shortlink.jump.risk;

import com.xingyan.shortlink.common.risk.RiskRule;
import com.xingyan.shortlink.common.risk.RiskRuleType;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 风控规则快照源：规则在跳转路径上求值，读的是 {@code xsl_base.risk_rule} 的带 TTL 内存快照，
 * 不是每请求一次查询——跳转的往返预算一个都不加。
 *
 * 读不到 MySQL 时沿用上一次快照继续判（last-known-good）并计 {@code result="stale"}：规则变更延迟到
 * TTL 之后生效，但不会出现"数据库一抖、bot 比例瞬间归零"这种假事实。一条都没启用另计
 * {@code result="empty"}，那是运维真把规则关了，需要看得见。
 */
@Component
public class RiskRuleSource {

    private static final Logger log = LoggerFactory.getLogger(RiskRuleSource.class);
    private static final String SELECT =
            "SELECT rule_type, match_value, score, priority FROM risk_rule WHERE enabled = 1"
                    + " ORDER BY priority ASC, rule_type ASC";

    /** 编译后的规则快照。{@code version} 是它的短哈希，随每条事件落库（feature_version）。 */
    public record Snapshot(List<RiskRule> rules, String version, long loadedAtMillis) {

        public static Snapshot none() {
            return new Snapshot(List.of(), "none", 0L);
        }
    }

    private final HikariDataSource ds;
    private final JdbcTemplate jdbc;
    private final long ttlMillis;
    private final MeterRegistry registry;

    private volatile Snapshot current = Snapshot.none();
    private volatile long nextLoadAt;

    private final ReentrantLock refreshLock = new ReentrantLock();

    @Autowired
    public RiskRuleSource(@Value("${XSL_MYSQL_HOST:127.0.0.1}") String host,
                          @Value("${XSL_MYSQL_PORT:3307}") int port,
                          @Value("${XSL_MYSQL_USER:root}") String user,
                          @Value("${XSL_MYSQL_PASSWORD:}") String password,
                          @Value("${xsl.jump.risk.refresh-seconds:30}") int refreshSeconds,
                          MeterRegistry registry) {
        this.registry = registry;
        this.ttlMillis = Math.max(1, refreshSeconds) * 1000L;
        // 数据源刻意不注册成 bean：Boot 的 JdbcTemplateAutoConfiguration 见到容器里有 JdbcOperations
        // 就退让，分片主库那个 JdbcTemplate 会消失。连接超时压到 1.5s——Hikari 默认 30s，
        // 一次字典读慢了就变成把请求拖住 30 秒。
        HikariConfig cfg = new HikariConfig();
        cfg.setPoolName("xsl-risk-db");
        cfg.setJdbcUrl("jdbc:mysql://" + host + ":" + port + "/xsl_base"
                + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"
                + "&connectTimeout=2000&socketTimeout=3000");
        cfg.setUsername(user);
        cfg.setPassword(password);
        cfg.setMaximumPoolSize(2);
        cfg.setMinimumIdle(0);
        cfg.setConnectionTimeout(1500);
        cfg.setInitializationFailTimeout(-1);        // 字典库暂时不可达不该让数据面起不来
        this.ds = new HikariDataSource(cfg);
        this.jdbc = new JdbcTemplate(ds);
        // contended 位在构造时注册，值为 0 也要在 /actuator/prometheus 上读得到：
        // 惰性注册会让"从没发生过"与"根本没埋点"无法区分
        registry.counter("xsl_jump_risk_snapshot_total", "result", "contended");
    }

    /** 测试与运维用：注入现成的 JDBC 模板，跳过连接参数。 */
    RiskRuleSource(JdbcTemplate jdbc, int refreshSeconds, MeterRegistry registry) {
        this.ds = null;
        this.jdbc = jdbc;
        this.registry = registry;
        this.ttlMillis = Math.max(1, refreshSeconds) * 1000L;
    }

    /** 测试用：一份永远不变的快照，不建连接（{@code jdbc == null} 时 {@link #snapshot()} 直接回它）。 */
    public static RiskRuleSource fixed(Snapshot snapshot, MeterRegistry registry) {
        RiskRuleSource s = new RiskRuleSource((JdbcTemplate) null, 3600, registry);
        s.current = snapshot;
        s.nextLoadAt = Long.MAX_VALUE;
        return s;
    }

    public Snapshot snapshot() {
        if (jdbc == null || System.currentTimeMillis() < nextLoadAt) {
            return current;
        }
        return reload();
    }

    /** 收到失效广播时调用：把下次读取时间提前到"现在"，但不在订阅线程里做 IO。 */
    public void invalidate() {
        nextLoadAt = 0L;
    }

    /**
     * 刷新用一把可跳过的锁，整个方法不加同步：TTL 到点或收到广播时只有一个请求线程去查库，
     * 其余线程拿旧快照立刻返回而不是排队等它——库慢时那会变成一次全实例的延迟尖刺。
     *
     * 观测位 {@code result="contended"} 记录被跳过的次数，与 {@code stale}（读不到沿用上一份，是故障）
     * 分开计。
     */
    private Snapshot reload() {
        if (System.currentTimeMillis() < nextLoadAt) {
            return current;
        }
        if (!refreshLock.tryLock()) {
            registry.counter("xsl_jump_risk_snapshot_total", "result", "contended").increment();
            return current;
        }
        try {
            return doReload();
        } finally {
            refreshLock.unlock();
        }
    }

    private synchronized Snapshot doReload() {
        long now = System.currentTimeMillis();
        if (now < nextLoadAt) {
            return current;                     // 已被别的线程刷过
        }
        nextLoadAt = now + ttlMillis;
        List<RiskRule> rules;
        try {
            rules = jdbc.query(SELECT, (rs, i) -> compile(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getInt(4)))
                    .stream().filter(java.util.Objects::nonNull).toList();
        } catch (RuntimeException e) {
            registry.counter("xsl_jump_risk_snapshot_total", "result", "stale").increment();
            log.warn("[risk] 规则快照读取失败，沿用上一份（{} 条，version={}）：{}",
                    current.rules().size(), current.version(), e.getMessage());
            return current;
        }
        if (rules.isEmpty()) {
            registry.counter("xsl_jump_risk_snapshot_total", "result", "empty").increment();
        } else {
            registry.counter("xsl_jump_risk_snapshot_total", "result", "fresh").increment();
        }
        Snapshot next = new Snapshot(rules, versionOf(rules), now);
        if (!next.version().equals(current.version())) {
            log.info("[risk] 规则快照换版：{} → {}（{} 条启用）", current.version(), next.version(), rules.size());
        }
        current = next;
        return current;
    }

    /** 认不出或分值越界的规则：计数 + 跳过，不炸跳转。静默跳过必须可数。 */
    private RiskRule compile(String typeKey, String matchValue, int score, int priority) {
        RiskRuleType type = RiskRuleType.fromKey(typeKey).orElse(null);
        if (type == null) {
            registry.counter("xsl_jump_risk_rule_unusable_total", "type",
                    typeKey == null ? "null" : typeKey.trim()).increment();
            return null;
        }
        if (score < 0 || score > 100) {
            registry.counter("xsl_jump_risk_rule_unusable_total", "type", type.key()).increment();
            return null;
        }
        List<String> values = new ArrayList<>();
        for (String raw : (matchValue == null ? "" : matchValue).split(",")) {
            String v = raw.trim().toLowerCase(java.util.Locale.ROOT);
            if (!v.isEmpty()) {
                values.add(v);
            }
        }
        return new RiskRule(type, values, score, priority);
    }

    private static String versionOf(List<RiskRule> rules) {
        StringBuilder sb = new StringBuilder();
        for (RiskRule r : rules) {
            sb.append(r.type().key()).append('=').append(r.score()).append('[')
                    .append(String.join(",", r.matchValues())).append("];");
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(8);
            for (int i = 0; i < 4; i++) {
                hex.append(String.format("%02x", digest[i]));
            }
            return hex.toString();
        } catch (Exception e) {
            return "unknown";
        }
    }

    @PreDestroy
    void close() {
        if (ds != null) {
            ds.close();
        }
    }
}
