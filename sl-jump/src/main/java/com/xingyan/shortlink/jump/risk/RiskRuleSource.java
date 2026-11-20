package com.xingyan.shortlink.jump.risk;

import com.xingyan.shortlink.common.hash.ContentDigest;
import com.xingyan.shortlink.common.risk.RiskContract;
import com.xingyan.shortlink.common.risk.RiskRule;
import com.xingyan.shortlink.common.risk.RiskRuleType;
import com.xingyan.shortlink.common.util.CsvTokens;
import com.xingyan.shortlink.jump.dict.RefreshedSnapshot;
import com.xingyan.shortlink.jump.dict.XslBaseJdbc;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

/**
 * 风控规则快照源：规则在跳转路径上求值，读的是 {@code xsl_base.risk_rule} 的带 TTL 内存快照，
 * 不是每请求一次查询——跳转的往返预算一个都不加。
 *
 * 读不到 MySQL 时沿用上一次快照继续判（last-known-good）并计 {@code result="stale"}：规则变更延迟到
 * TTL 之后生效，但不会出现"数据库一抖、bot 比例瞬间归零"这种假事实。一条都没启用另计
 * {@code result="empty"}，那是运维真把规则关了，需要看得见。
 */
@Component
public class RiskRuleSource extends RefreshedSnapshot<RiskRuleSource.Snapshot> {

    private static final Logger log = LoggerFactory.getLogger(RiskRuleSource.class);
    private static final String METRIC = "xsl_jump_risk_snapshot_total";
    // ORDER BY 只为快照稳定（version 哈希不因行序抖动）。评分是所有命中规则"分数求和 + 位或"，
    // 与顺序无关——这里的 priority 不像路由规则那样控制命中优先级，改它不会改变判定结果。
    private static final String SELECT =
            "SELECT rule_type, match_value, score, priority FROM risk_rule WHERE enabled = 1"
                    + " ORDER BY priority ASC, rule_type ASC";

    /** 编译后的规则快照。{@code version} 是它的短哈希，随每条事件落库（feature_version）。 */
    public record Snapshot(List<RiskRule> rules, String version, long loadedAtMillis) {

        public static Snapshot none() {
            return new Snapshot(List.of(), "none", 0L);
        }
    }

    @Autowired
    public RiskRuleSource(@Value("${XSL_MYSQL_HOST:127.0.0.1}") String host,
                          @Value("${XSL_MYSQL_PORT:3307}") int port,
                          @Value("${XSL_MYSQL_USER:root}") String user,
                          @Value("${XSL_MYSQL_PASSWORD:}") String password,
                          @Value("${xsl.jump.risk.refresh-seconds:30}") int refreshSeconds,
                          MeterRegistry registry) {
        super(new JdbcTemplate(XslBaseJdbc.open(host, port, user, password, "xsl-risk-db")),
                registry, refreshSeconds, METRIC, Snapshot.none());
    }

    /** 测试与运维用：注入现成的 JDBC 模板，跳过连接参数。 */
    RiskRuleSource(JdbcTemplate jdbc, int refreshSeconds, MeterRegistry registry) {
        super(jdbc, registry, refreshSeconds, METRIC, Snapshot.none());
    }

    /** 测试用：一份永远不变的快照，不建连接（{@code jdbc == null} 时 {@link #snapshot()} 直接回它）。 */
    public static RiskRuleSource fixed(Snapshot snapshot, MeterRegistry registry) {
        RiskRuleSource s = new RiskRuleSource((JdbcTemplate) null, 3600, registry);
        s.freeze(snapshot);
        return s;
    }

    public Snapshot snapshot() {
        return value();
    }

    @Override
    protected Snapshot load() {
        List<RiskRule> rules;
        try {
            rules = jdbc.query(SELECT, (rs, i) -> compile(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getInt(4)))
                    .stream().filter(Objects::nonNull).toList();
        } catch (RuntimeException e) {
            registry.counter(METRIC, "result", "stale").increment();
            log.warn("[risk] 规则快照读取失败，沿用上一份（{} 条，version={}）：{}",
                    current.rules().size(), current.version(), e.getMessage());
            return current;
        }
        registry.counter(METRIC, "result", rules.isEmpty() ? "empty" : "fresh").increment();
        Snapshot next = new Snapshot(rules, versionOf(rules), System.currentTimeMillis());
        if (!next.version().equals(current.version())) {
            log.info("[risk] 规则快照换版：{} → {}（{} 条启用）", current.version(), next.version(), rules.size());
        }
        return next;
    }

    /** 认不出或分值越界的规则：计数 + 跳过，不炸跳转。静默跳过必须可数。 */
    private RiskRule compile(String typeKey, String matchValue, int score, int priority) {
        RiskRuleType type = RiskRuleType.fromKey(typeKey).orElse(null);
        if (type == null) {
            registry.counter("xsl_jump_risk_rule_unusable_total", "type",
                    typeKey == null ? "null" : typeKey.trim()).increment();
            return null;
        }
        if (score < 0 || score > RiskContract.SCORE_CAP) {
            registry.counter("xsl_jump_risk_rule_unusable_total", "type", type.key()).increment();
            return null;
        }
        List<String> values = CsvTokens.lower(matchValue);
        return new RiskRule(type, values, score, priority);
    }

    private static String versionOf(List<RiskRule> rules) {
        StringBuilder sb = new StringBuilder();
        for (RiskRule r : rules) {
            sb.append(r.type().key()).append('=').append(r.score()).append('[')
                    .append(String.join(",", r.matchValues())).append("];");
        }
        return ContentDigest.shortSha256(sb.toString());
    }
}
