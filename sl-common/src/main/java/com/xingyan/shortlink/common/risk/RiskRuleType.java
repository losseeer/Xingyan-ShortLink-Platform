package com.xingyan.shortlink.common.risk;

import java.util.Optional;

/**
 * 四类风控事实，每个类型固定占 {@code click_event.risk_flags} 的一位。
 *
 * <p>位是契约：改动会让 ClickHouse 里的历史行被按另一种方式解释，新增类型只能往后加位。
 * 统计口径读位不读分数。
 */
public enum RiskRuleType {

    /** 频控命中，分值取自规则表 */
    RATE_OVER("rate_over", 1),
    /** UA 中出现自动化或无头特征串 */
    UA_HEADLESS("ua_headless", 2),
    /** Referer 缺失或异常 */
    REFERER_ABSENT("referer_absent", 4),
    /** 客户端 IP 命中可配的 IDC/代理段 */
    IDC_CIDR("idc_cidr", 8);

    private final String key;
    private final int bit;

    RiskRuleType(String key, int bit) {
        this.key = key;
        this.bit = bit;
    }

    public String key() {
        return key;
    }

    public int bit() {
        return bit;
    }

    public static Optional<RiskRuleType> fromKey(String key) {
        if (key == null) {
            return Optional.empty();
        }
        String k = key.trim().toLowerCase(java.util.Locale.ROOT);
        for (RiskRuleType t : values()) {
            if (t.key.equals(k)) {
                return Optional.of(t);
            }
        }
        return Optional.empty();
    }
}
