package com.xingyan.shortlink.common.risk;

/**
 * 风控规则快照的通道与存储契约。
 *
 * <p>失效广播刻意与路由通道 {@code xsl:route:evict} 分开，不靠短码保留字区分：
 * 短码字符集是可调的实现约束，不是契约。订阅是尽力而为的加速器，丢消息退化为 TTL 自愈。
 */
public final class RiskContract {

    /** 规则变更的失效广播，载荷固定为 {@code reload}；jump 收到即把本地快照标记为过期。 */
    public static final String EVICT_CHANNEL = "xsl:risk:evict";
    public static final String EVICT_PAYLOAD = "reload";

    /** 字典库中的表名（不分片，与 tenant/domain_pool 同库）。 */
    public static final String TABLE = "risk_rule";

    /** 规则分累加上限：列是 UInt8 放得下，但封顶可避免误配让 risk_score 回绕。 */
    public static final int SCORE_CAP = 100;

    private RiskContract() {
    }
}
