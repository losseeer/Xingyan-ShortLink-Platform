package com.xingyan.shortlink.jump.risk;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * 评分入口：把取快照与求值合成一次调用，跳转链上只见这一个协作者。
 *
 * 快照读取走 {@link RiskRuleSource} 的 TTL 缓存，跳转路径不多一次查询。计数按 reason 分开累加，
 * 否则看不出哪条规则在误伤。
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
