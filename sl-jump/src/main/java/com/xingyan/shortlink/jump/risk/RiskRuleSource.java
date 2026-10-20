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
 * 风控规则快照源（DESIGN 5.3 第 3 层 / 8.4，M4-03）。
 *
 * <p><b>为什么数据面要读字典库</b>：规则必须在跳转路径上求值，不读就无从评分。它读的是
 * {@code xsl_base.risk_rule} 的<b>带 TTL 的内存快照</b>，不是每请求一次查询——跳转路径的
 * 往返预算一个都不加（与 M3-10 的选域同一个取舍）。
 *
 * <p><b>MySQL 挂了会怎样</b>：留着上一次快照继续判（{@code last-known-good}）并计
 * {@code xsl_jump_risk_snapshot_total{result="stale"}}。这比"读不到就全判正常"诚实：
 * 规则变更会延迟到 TTL 之后才反映，但不会出现"数据库一抖、看板 bot 比例瞬间归零"这种假事实。
 * 一条都没启用时另计 {@code result="empty"}——那是运维真把规则关了，需要看得见。
 *
 * <p>数据源<b>刻意不注册成 bean</b>（同 {@code DomainPolicy}）：Boot 的 {@code JdbcTemplateAutoConfiguration}
 * 一见容器里有 {@code JdbcOperations} 就退让，分片主库那个 JdbcTemplate 反而会消失。
 * 连接超时压到 1.5s（M3-10 那条教训：Hikari 默认 30s 会把一次字典读变成把请求拖住 30 秒）。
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
        // contended 这一位在构造时就注册（值为 0 也要在 /actuator/prometheus 上读得到）：
        // 惰性注册会让"从没发生过"与"根本没埋点"长得一模一样，而 DESIGN 8.5 那条规矩要的是前者可分辨。
        registry.counter("xsl_jump_risk_snapshot_total", "result", "contended");
    }

    /** 测试与运维用：直接注入一个已经建好的 JDBC 模板（跳过连接参数那一套）。 */
    RiskRuleSource(JdbcTemplate jdbc, int refreshSeconds, MeterRegistry registry) {
        this.ds = null;
        this.jdbc = jdbc;
        this.registry = registry;
        this.ttlMillis = Math.max(1, refreshSeconds) * 1000L;
    }

    /** 测试用：一份永远不变的快照，不建任何连接（{@code jdbc == null} 时 {@link #snapshot()} 直接回它）。 */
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

    /** 收到失效广播时调用：把下次读取时间提前到"现在"，但不在订阅线程里做 IO（同 M3-02 的订阅端）。 */
    public void invalidate() {
        nextLoadAt = 0L;
    }

    /**
     * 刷新只用一把**可跳过的锁**，不再把整个方法同步掉（M5-06，评审 F12）。
     *
     * <p>原来的 synchronized reload() 意味着：TTL 到点那一次（或收到广播那一次），
     * <b>有一个请求线程替全实例去查库，其余请求线程排在监视器上等它</b>。库正常时看不出来（几毫秒），
     * 库一慢就是一次全实例的延迟尖刺——本机把 MySQL 冻住实测，20 个并发请求会整批拖到驱动的
     * socketTimeout 那一档，而其中 19 个根本不需要等新快照。
     * <p>语义保持不变：读时刷新 + 广播加速，只是刷新的代价改由<b>抢到锁的那一次请求</b>付，
     * 别人宁可拿旧一分钟的规则继续判。观测位是 result="contended"：没有它，
     * "跳过刷新"与"刷新得很快"在指标上长得一样。它和"读不到沿用上一份"(stale) 分开计——
     * 后者是故障，前者是设计。
     */

    private Snapshot reload() {
        if (System.currentTimeMillis() < nextLoadAt) {
            return current;
        }
        if (!refreshLock.tryLock()) {
            registry.counter("xsl_jump_risk_snapshot_total", "result", "contended").increment();
            return current;                        // 别人正在刷：旧快照够用，不在这里排队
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
            // 读不到就沿用上一次：宁可规则旧，也不要"突然所有流量都正常"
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

    /** 认不出的 rule_type：计数 + 跳过，不炸跳转（"静默跳过必须可数"沿用 M2-36 那条路由规则的做法）。 */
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
