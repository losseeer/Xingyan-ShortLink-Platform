package com.xingyan.shortlink.jump.risk;

import com.xingyan.shortlink.common.risk.RiskRule;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.Arrays;
import java.util.List;

/**
 * 单测夹具：一份**永不变化、不连库**的规则快照（DESIGN 5.3 的规则表在单测里不该要求 MySQL 在跑）。
 * 评分本身的分支由 RiskScorerTest 直接对着快照测；这里只负责把 RiskService 拼起来给跳转链用。
 */
public final class RiskTestService {

    public static RiskService of(MeterRegistry registry, RiskRule... rules) {
        return ofVersion(registry, "testrules", rules);
    }

    public static RiskService ofVersion(MeterRegistry registry, String version, RiskRule... rules) {
        RiskRuleSource.Snapshot snapshot = new RiskRuleSource.Snapshot(
                rules.length == 0 ? List.of() : Arrays.asList(rules), version, System.currentTimeMillis());
        return new RiskService(RiskRuleSource.fixed(snapshot, registry), new RiskScorer(40), registry);
    }

    /** 生产默认那两条（rate_over 25 / ua_headless 20），给"评分改了分类但不改跳转结果"这类断言用。 */
    public static RiskService withDefaults(MeterRegistry registry, String headlessTokens) {
        return of(registry,
                new RiskRule(com.xingyan.shortlink.common.risk.RiskRuleType.RATE_OVER, List.of(), 25, 10),
                new RiskRule(com.xingyan.shortlink.common.risk.RiskRuleType.UA_HEADLESS,
                        List.of(headlessTokens.split(",")), 20, 20));
    }

    private RiskTestService() {
    }
}
