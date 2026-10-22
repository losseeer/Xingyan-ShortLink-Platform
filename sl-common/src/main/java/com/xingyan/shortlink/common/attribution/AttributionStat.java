package com.xingyan.shortlink.common.attribution;

import java.time.LocalDateTime;

/**
 * 归因回传里的一行分钟桶。
 *
 * 刻意不带 tenant_id：租户身份在 batch 信封上，接收端与"这把 key 属于哪个租户"对齐后才收；
 * 每行都带就等于给接收方一个可被伪造后越权的字段。
 *
 * @param campaignId 活动 ID（发送端按非空 campaign 过滤，这里不会出现空串）
 * @param channelId  渠道 ID
 * @param minute     分钟桶起点（秒位恒为 0）
 * @param pv         该桶点击数
 * @param uv         去重访客数（明细侧 uniqExact 精确去重）
 * @param validPv    非 bot 且未被频控拦下：{@code is_bot = 0 AND bitAnd(risk_flags, 1) = 0}
 * @param botPv      疑似刷量：{@code is_bot = 1}
 */
public record AttributionStat(String campaignId, String channelId, LocalDateTime minute,
                              long pv, long uv, long validPv, long botPv) {
}
