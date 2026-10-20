package com.xingyan.shortlink.admin.risk;

import com.xingyan.shortlink.admin.link.XslBase;
import com.xingyan.shortlink.common.error.ErrorCode;
import com.xingyan.shortlink.admin.link.BizException;
import com.xingyan.shortlink.common.risk.IpRange;
import com.xingyan.shortlink.common.risk.RiskContract;
import com.xingyan.shortlink.common.risk.RiskRuleType;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 行为评分规则的行式真源（DESIGN 5.3 第 3 层 / 6.2 双轨模式，M4-03）。
 *
 * <p>与路由规则同一对关系：<b>这里是可逐条校验、可查冲突的真源</b>，jump 求值用的是它自己
 * 编译出的内存快照（{@code RiskRuleSource}）。所以"保存时校验"是这条链上唯一的护栏——
 * 一旦让非法值进了表，jump 侧只能计数并跳过（{@code xsl_jump_risk_rule_unusable_total}），
 * 那等于一次误配把整条评分静默废掉。
 *
 * <p>整体替换（PUT 语义）与路由规则一致：一次请求描述的就是"以后应该是哪几条"，
 * 没提到的类型会被删掉。这样"删一条规则"不需要另开一个 DELETE 端点，也不会出现
 * 半套规则被两个请求各自改了一半的状态。
 *
 * <p>写完发一次失效广播（{@code xsl:risk:evict}）。广播不在正确性链路上：丢了就是 TTL 之后自愈。
 * 它买到的是<b>「下一击就用到新快照」</b>（实测 0s，见 ITER-M4 §3 那条），不是"广播那一刻所有实例都已更新"——
 * 空闲实例握着旧快照直到它接到下一个请求，因为读库发生在请求线程里而不是订阅线程里。
 */
@Component
public class RiskRuleService {

    private static final Logger log = LoggerFactory.getLogger(RiskRuleService.class);
    private static final int MAX_RULES = 8;
    private static final int MAX_TOKENS = 32;
    private static final String SELECT_ALL =
            "SELECT rule_type, match_value, score, priority, enabled, remark FROM risk_rule"
                    + " ORDER BY priority ASC, rule_type ASC";
    private static final String UPSERT =
            "INSERT INTO risk_rule (rule_type, match_value, score, priority, enabled, remark)"
                    + " VALUES (?, ?, ?, ?, ?, ?)"
                    + " ON DUPLICATE KEY UPDATE match_value = VALUES(match_value), score = VALUES(score),"
                    + " priority = VALUES(priority), enabled = VALUES(enabled), remark = VALUES(remark)";

    private final JdbcTemplate base;
    private final StringRedisTemplate redis;
    private final MeterRegistry registry;

    /**
     * 两个构造函数的 @Component 必须自己标 @Autowired：不标的话 Spring 会去找无参构造，
     * 报 "No default constructor found" 并把整个管理面带崩（这条是 `make up` 的 --wait 抓到的，
     * 单测里因为走的是那个包级构造，全绿也看不见）。
     */
    @Autowired
    public RiskRuleService(@Value("${XSL_MYSQL_HOST:127.0.0.1}") String host,
                           @Value("${XSL_MYSQL_PORT:3307}") int port,
                           @Value("${XSL_MYSQL_USER:root}") String user,
                           @Value("${XSL_MYSQL_PASSWORD:}") String password,
                           StringRedisTemplate redis,
                           MeterRegistry registry) {
        this.base = new JdbcTemplate(XslBase.open(host, port, user, password, "xsl-risk-rule-db"));
        this.redis = redis;
        this.registry = registry;
    }

    /** 测试/运维用：外部已经连好 xsl_base 时直接注入。 */
    RiskRuleService(JdbcTemplate base, StringRedisTemplate redis, MeterRegistry registry) {
        this.base = base;
        this.redis = redis;
        this.registry = registry;
    }

    public List<Map<String, Object>> list() {
        List<Map<String, Object>> rows = new ArrayList<>();
        base.query(SELECT_ALL, (rs, i) -> {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("type", rs.getString(1));
            m.put("match_value", rs.getString(2));
            m.put("score", rs.getInt(3));
            m.put("priority", rs.getInt(4));
            m.put("enabled", rs.getInt(5));
            m.put("remark", rs.getString(6));
            rows.add(m);
            return null;
        });
        return rows;
    }

    /**
     * 整体替换。返回 {@code {changed: true|false, rules: [...]}}——
     * {@code changed=false} 也要能区分出来：不发广播的"保存成功"和发了广播的保存成功，
     * 在验收里是两件事（重复提交同一份规则不该让两个实例白刷一次快照）。
     */
    public Map<String, Object> replaceAll(List<RuleForm> forms) {
        List<RuleForm> valid;
        try {
            valid = validate(forms);
        } catch (BizException e) {
            registry.counter("xsl_risk_rule_total", "result", "rejected").increment();
            throw e;
        }
        String before = fingerprint(list());
        for (RuleForm f : valid) {
            base.update(UPSERT, f.type(), f.matchValue(), f.score(), f.priority(), f.enabled(),
                    f.remark() == null ? "" : f.remark());
        }
        if (!valid.isEmpty()) {
            String keeps = String.join(",", valid.stream().map(RuleForm::type).map(t -> "'" + t + "'").toList());
            base.update("DELETE FROM risk_rule WHERE rule_type NOT IN (" + keeps + ")");
        } else {
            base.update("DELETE FROM risk_rule WHERE 1 = 1");
        }
        List<Map<String, Object>> after = list();
        String now = fingerprint(after);
        boolean changed = !now.equals(before);
        if (changed) {
            try {
                redis.convertAndSend(RiskContract.EVICT_CHANNEL, RiskContract.EVICT_PAYLOAD);
            } catch (RuntimeException e) {
                // 广播失败不推翻这次保存：规则已经落库，最坏是 30s 后 TTL 到期才换新快照
                log.warn("[risk] 失效广播发送失败（规则已保存，jump 侧最长 {}s 后自行刷新）：{}",
                        30, e.getMessage());
            }
        }
        registry.counter("xsl_risk_rule_total", "result", changed ? "applied" : "noop").increment();
        log.info("[risk] 规则整体替换：{} 条，version {} → {}，广播 {}", valid.size(), before, now, changed ? "已发" : "无需发");
        return Map.of("changed", changed, "rules", after, "version", now);
    }

    /** 校验：任何一条非法都整批拒绝（400），库里一行都不动。 */
    private List<RuleForm> validate(List<RuleForm> forms) {
        if (forms == null || forms.isEmpty()) {
            throw bad("规则表不能整体置空：真要停用某条规则请把它 enabled=0 提交，留一行才能说明为什么没有分");
        }
        if (forms.size() > MAX_RULES) {
            throw bad("一次最多提交 " + MAX_RULES + " 条规则（现在有四类，多出来的位置是留给细分的，不是留给试验的）");
        }
        Set<String> seen = new LinkedHashSet<>();
        List<RuleForm> out = new ArrayList<>();
        for (RuleForm f : forms) {
            String type = f.type() == null ? "" : f.type().trim().toLowerCase(Locale.ROOT);
            if (RiskRuleType.fromKey(type).isEmpty()) {
                throw bad("rule_type '" + f.type() + "' 不认识；可用值："
                        + String.join("|", java.util.Arrays.stream(RiskRuleType.values()).map(RiskRuleType::key).toList()));
            }
            if (!seen.add(type)) {
                throw bad("rule_type '" + type + "' 出现两次：同一条规则两份分值时谁生效没人说得清");
            }
            int score = f.score() == null ? -1 : f.score();
            if (score < 0 || score > RiskContract.SCORE_CAP) {
                throw bad(type + " 的 score 必须在 0–" + RiskContract.SCORE_CAP + "（risk_score 是 UInt8，越界会回绕成小分数）");
            }
            int priority = f.priority() == null ? 100 : f.priority();
            if (priority < 0 || priority > 9999) {
                throw bad(type + " 的 priority 超范围（0–9999）");
            }
            int enabled = f.enabled() == null ? 1 : f.enabled();
            if (enabled != 0 && enabled != 1) {
                throw bad(type + " 的 enabled 只能是 0 或 1");
            }
            String match = f.matchValue() == null ? "" : f.matchValue().trim();
            List<String> tokens = split(match);
            boolean needsValue = RiskRuleType.UA_HEADLESS.key().equals(type) || RiskRuleType.IDC_CIDR.key().equals(type);
            if (needsValue && enabled == 1 && tokens.isEmpty()) {
                throw bad(type + " 启用时必须给出匹配值：一条永远匹配不上的规则比没有规则更糟——看板上它会一直是 0");
            }
            if (tokens.size() > MAX_TOKENS) {
                throw bad(type + " 的匹配值最多 " + MAX_TOKENS + " 段");
            }
            for (String t : tokens) {
                if (t.length() > 64) {
                    throw bad(type + " 有一段匹配值超过 64 字符");
                }
                if (RiskRuleType.IDC_CIDR.key().equals(type) && IpRange.parse(t).isEmpty()) {
                    throw bad(type + " 的 '" + t + "' 不是合法 IPv4 CIDR（例：10.0.0.0/8）");
                }
            }
            out.add(new RuleForm(type, String.join(",", tokens), score, priority, enabled, f.remark()));
        }
        return out;
    }

    private static List<String> split(String csv) {
        List<String> out = new ArrayList<>();
        for (String raw : csv.split(",")) {
            String v = raw.trim().toLowerCase(Locale.ROOT);
            if (!v.isEmpty()) {
                out.add(v);
            }
        }
        return out;
    }

    private static String fingerprint(List<Map<String, Object>> rows) {
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> r : rows) {
            sb.append(r.get("type")).append('=').append(r.get("score")).append('/')
                    .append(r.get("enabled")).append('[').append(r.get("match_value")).append("];");
        }
        return String.format("%08x", sb.toString().hashCode());
    }

    private static BizException bad(String msg) {
        return new BizException(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST, msg);
    }

    @PreDestroy
    void close() {
        var ds = base.getDataSource();
        if (ds instanceof com.zaxxer.hikari.HikariDataSource h) {
            h.close();
        }
    }

    /** 提交进来的形状。字段名走 snake_case（与全站请求体一致）。 */
    public record RuleForm(String type, String matchValue, Integer score, Integer priority, Integer enabled, String remark) {
    }
}
