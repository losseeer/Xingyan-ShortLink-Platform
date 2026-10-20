package com.xingyan.shortlink.common.risk;

import java.util.Optional;

/**
 * 四类风控事实（DESIGN 5.3 第 3 层，M4-03）。
 *
 * <p>每个类型固定占 {@code risk_flags} 的一位。<b>位是契约不是实现细节</b>：它一旦改动，
 * 已经写进 ClickHouse 的历史行就用另一种方式解释了（bit0 那 1 行是 M4-02 回填出来的），
 * 所以这里把位写死在枚举里，并让新增类型只能往后加位。
 *
 * <p>{@code blocked_pv / valid_pv / bot_pv} 三条公式读的是位而不是分数（6.4），
 * 拿分数当分类代号的旧写法为什么必须废掉，见 DESIGN 附录 A v2.17.0 那一行。
 */
public enum RiskRuleType {

    /** 第 2 层频控命中（这一条的分由规则表给，不再是 jump 里的常量） */
    RATE_OVER("rate_over", 1),
    /** UA 里出现自动化/无头特征串 */
    UA_HEADLESS("ua_headless", 2),
    /** Referer 缺失或异常 */
    REFERER_ABSENT("referer_absent", 4),
    /** 客户端 IP 命中 IDC/代理段（单机用一份可配 CIDR 表，不引 GeoIP） */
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
