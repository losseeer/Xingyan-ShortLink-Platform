package com.xingyan.shortlink.consumer.push;

import com.xingyan.shortlink.common.api.ApiResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 手动触发一轮归因回传，供验收与对账脚本即时取数，不必等默认 5 分钟一轮。
 *
 * <p>路径不在 {@code /api/} 前缀下：网关与 nginx 只路由 {@code /api/**} 与数据面两条，
 * 因此它不经租户 HMAC，也不从对外域名可达。响应含 {@code queryMillis}，用于观测每轮取数开销。
 */
@RestController
public class AttributionPushController {

    private final AttributionPushService pushService;

    public AttributionPushController(AttributionPushService pushService) {
        this.pushService = pushService;
    }

    @PostMapping("/internal/attribution/push")
    public Map<String, Object> push() {
        AttributionPushService.Summary s = pushService.pushOnce();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("window_from", s.windowFrom());
        data.put("window_to", s.windowTo());
        data.put("tenants", s.tenants());
        data.put("items", s.items());
        data.put("sent", s.sent());
        data.put("duplicated", s.duplicated());
        data.put("rejected", s.rejected());
        data.put("skipped", s.skipped());
        data.put("errors", s.errors());
        data.put("query_millis", s.queryMillis());
        return ApiResponse.ok(data);
    }
}
