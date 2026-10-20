package com.xingyan.shortlink.common.risk;

/**
 * 一条已编译的风控规则（{@code xsl_base.risk_rule} 的一行，DESIGN 5.3/M4-03）。
 *
 * <p>{@code matchValue} 的含义按类型不同：{@code ua_headless} 是逗号分隔的 UA 子串，
 * {@code idc_cidr} 是逗号分隔的 IPv4 CIDR，另外两类不需要匹配值（存在即事实）。
 * 校验在管理面保存时做完，所以到这里不该再有非法值——但 jump 侧仍会对认不出的规则
 * 计数并跳过（{@code xsl_jump_risk_rule_unusable_total}），理由与路由规则那条同名指标一样：
 * <b>"静默跳过"必须可数</b>，否则一条坏规则等于没上评分。
 */
public record RiskRule(RiskRuleType type, java.util.List<String> matchValues, int score, int priority) {

    public RiskRule {
        matchValues = matchValues == null ? java.util.List.of() : java.util.List.copyOf(matchValues);
    }
}
