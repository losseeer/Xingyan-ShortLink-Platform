package com.xingyan.shortlink.common.risk;

/**
 * 一条已编译的风控规则，对应 {@code xsl_base.risk_rule} 的一行。
 *
 * <p>{@code matchValue} 按类型解释：{@code ua_headless} 是逗号分隔的 UA 子串，
 * {@code idc_cidr} 是逗号分隔的 IPv4 CIDR，另外两类不需要匹配值。
 * 非法值由管理面在保存时拦下；jump 侧对认不出的规则计数并跳过。
 */
public record RiskRule(RiskRuleType type, java.util.List<String> matchValues, int score, int priority) {

    public RiskRule {
        matchValues = matchValues == null ? java.util.List.of() : java.util.List.copyOf(matchValues);
    }
}
