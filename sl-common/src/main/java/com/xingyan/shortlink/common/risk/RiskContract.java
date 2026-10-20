package com.xingyan.shortlink.common.risk;

/**
 * 风控规则快照的契约（M4-03，DESIGN 5.3/8.4）。
 *
 * <p>失效广播<b>刻意另开一条通道，不塞进 {@code xsl:route:evict} 用保留字区分</b>：
 * 保留字要有效，前提"短码不可能长这样"是别人可以改的东西（短码字符集现在不含下划线，
 * 但那是实现约束不是契约）；而多一个订阅者的代价只是同一个 Redis 上多一个 topic。
 * 订阅本身仍是尽力而为的加速器——丢了消息退化成 TTL 自愈，与 M3-02 那条路由广播同性质
 * （通道恢复要多久、不探测就断言会拿到假回归，那些实测在 M3-02/M3-09 已经量过）。
 */
public final class RiskContract {

    /** 规则变更的失效广播：载荷固定是 "reload"，jump 收到就把本地快照标记为过期。 */
    public static final String EVICT_CHANNEL = "xsl:risk:evict";
    public static final String EVICT_PAYLOAD = "reload";

    /** 字典库里的表名（不分片，与 tenant/domain_pool 同库）。 */
    public static final String TABLE = "risk_rule";

    /** 分数上限：UInt8 列放得下，但规则叠多了要封顶，别让一次误配把 risk_score 变成环。 */
    public static final int SCORE_CAP = 100;

    private RiskContract() {
    }
}
