package com.xingyan.shortlink.common.route;

import java.time.LocalDateTime;
import java.util.List;

/**
 * {@code link_route.route_json} 快照：管理面唯一写源（编译产物），数据面唯一读取源。
 * status/expire/access 冗余进快照，跳转侧无需回查元数据表。
 *
 * @param accessLimit         总可访问次数上限，null 表示不限
 * @param rateLimitPerMinute  同一客户端 IP 每分钟可点阈值，null 或非正表示使用 jump 的全局默认
 * @param rules               一级路由规则，已按 priority 升序编译；null 或空表示无规则，直接 302 到 originUrl
 */
public record RouteConfig(
        String originUrl,
        long tenantId,
        int redirectType,
        LocalDateTime expireTime,
        Integer accessLimit,
        int status,
        long version,
        String channelId,
        String campaignId,
        String promoterId,
        Integer rateLimitPerMinute,
        List<RouteRule> rules) {

    /** route_json 可能不带 rules 字段，这里统一归一为空表。 */
    public List<RouteRule> rulesOrEmpty() {
        return rules == null ? List.of() : rules;
    }
}
