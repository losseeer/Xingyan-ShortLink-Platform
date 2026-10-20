package com.xingyan.shortlink.jump.risk;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * 评分入口（M4-04）：把"取快照"与"求值"合成一次调用，跳转链上只看见这一个协作者。
 *
 * <p>快照的读取走 {@link RiskRuleSource} 的 TTL 缓存，跳转路径不多一次查询；
 * 计数器 {@code xsl_jump_risk_score_total{reason}} 在这里按命中的位逐条累加——
 * <b>必须按 reason 分开</b>，否则"哪条规则在误伤"看不出来，而默认只开两条规则这件事
 * 正是靠那个数字支持的（DESIGN 5.3）。
 */
@Component
public class RiskService {

    private final RiskRuleSource source;
    private final RiskScorer scorer;
    private final MeterRegistry registry;

    public RiskService(RiskRuleSource source, RiskScorer scorer, MeterRegistry registry) {
        this.source = source;
        this.scorer = scorer;
        this.registry = registry;
    }

    public RiskScorer.Outcome evaluate(String userAgent, String referer, String ip, boolean rateLimited) {
        RiskScorer.Outcome out = scorer.evaluate(source.snapshot(), userAgent, referer, ip, rateLimited);
        for (com.xingyan.shortlink.common.risk.RiskRuleType t : com.xingyan.shortlink.common.risk.RiskRuleType.values()) {
            if ((out.flags() & t.bit()) == t.bit()) {
                registry.counter("xsl_jump_risk_score_total", "reason", t.key()).increment();
            }
        }
        registry.counter("xsl_jump_is_bot_total", "result", out.bot() ? "bot" : "clean").increment();
        return out;
    }
}
