package com.xingyan.shortlink.mock.order;

import java.time.LocalDateTime;

/**
 * mock 订单记录，只保留归因相关字段，不含金额、座位、场次等业务字段。
 *
 * @param orderId  调用方生成的订单号，同时充当幂等键
 * @param clickId  对账键，对应跳转 URL 上的 xy_click_id 参数
 */
public record MockOrder(String orderId, String clickId, String channelId, String campaignId,
                        String promoterId, LocalDateTime firstClickTime, LocalDateTime lastClickTime) {
}
