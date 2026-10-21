package com.xingyan.shortlink.consumer.stats;

import com.xingyan.shortlink.common.api.ApiResponse;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 看板只读统计：全部为 GET，只读 ClickHouse。
 *
 * <p>{@code /api/v1/stats} 由 nginx 直接反代到 consumer，不经网关 HMAC，浏览器侧不需要也不能放密钥；
 * 代价是聚合数字对所有能访问入口的人开放。
 *
 * <p>{@code /links/{code}} 的路径与 {@code click_count} 字段是 demo 与验收脚本读取的契约，不能改形状。
 */
@RestController
@RequestMapping("/api/v1/stats")
public class StatsController {

    private final StatsService stats;
    private final MeterRegistry registry;
    private final int defaultLimit;
    private final int maxLimit;

    public StatsController(StatsService stats, MeterRegistry registry,
                           @Value("${xsl.stats.list-limit:20}") int defaultLimit,
                           @Value("${xsl.stats.list-limit-max:200}") int maxLimit) {
        this.stats = stats;
        this.registry = registry;
        this.defaultLimit = defaultLimit;
        this.maxLimit = maxLimit;
    }

    /** 单链接汇总 + 时间序列，窗口左闭右开，粒度缺省时自动选择。 */
    @GetMapping("/links/{code}")
    public Map<String, Object> link(@PathVariable String code,
                                    @RequestParam(required = false) String from,
                                    @RequestParam(required = false) String to,
                                    @RequestParam(required = false) String granularity) {
        StatsWindow w = stats.resolveWindow(from, to, granularity);
        return timed("links", w, () -> ApiResponse.ok(stats.linkStats(code, w)));
    }

    /** 某租户在窗口内有点击的短码列表及四项计数。 */
    @GetMapping("/tenants/{tenantId}/links")
    public Map<String, Object> tenantLinks(@PathVariable String tenantId,
                                           @RequestParam(required = false) String from,
                                           @RequestParam(required = false) String to,
                                           @RequestParam(required = false) String granularity,
                                           @RequestParam(required = false, defaultValue = "-1") int limit,
                                           @RequestParam(required = false, defaultValue = "0") int offset) {
        long tenant = StatsService.requireTenant(tenantId);
        int size = limit < 0 ? defaultLimit : StatsService.clamp(limit, 1, maxLimit, "limit");
        int skip = StatsService.clamp(offset, 0, 100_000, "offset");
        StatsWindow w = stats.resolveWindow(from, to, granularity);
        return timed("tenant_links", w, () -> ApiResponse.ok(stats.tenantLinks(tenant, w, size, skip)));
    }

    @GetMapping("/tenants/{tenantId}/timeseries")
    public Map<String, Object> tenantTimeseries(@PathVariable String tenantId,
                                                 @RequestParam(required = false) String from,
                                                 @RequestParam(required = false) String to,
                                                 @RequestParam(required = false) String granularity) {
        long tenant = StatsService.requireTenant(tenantId);
        StatsWindow w = stats.resolveWindow(from, to, granularity);
        return timed("tenant_timeseries", w, () -> ApiResponse.ok(stats.tenantTimeseries(tenant, w)));
    }

    /** 渠道维度分布：点击、有效与频控计数；与时间序列是不同 GROUP BY 轴，各用独立接口。 */
    @GetMapping("/tenants/{tenantId}/channels")
    public Map<String, Object> tenantChannels(@PathVariable String tenantId,
                                              @RequestParam(required = false) String from,
                                              @RequestParam(required = false) String to,
                                              @RequestParam(required = false) String granularity) {
        long tenant = StatsService.requireTenant(tenantId);
        StatsWindow w = stats.resolveWindow(from, to, granularity);
        return timed("tenant_channels", w, () -> ApiResponse.ok(stats.tenantChannels(tenant, w)));
    }

    /** 活动维度趋势统计；转化档位当前恒为 available=false。 */
    @GetMapping("/campaigns/{campaignId}")
    public Map<String, Object> campaign(@PathVariable String campaignId,
                                        @RequestParam(required = false) String from,
                                        @RequestParam(required = false) String to,
                                        @RequestParam(required = false) String granularity) {
        StatsWindow w = stats.resolveWindow(from, to, granularity);
        return timed("campaign", w, () -> ApiResponse.ok(stats.campaignStats(campaignId, w)));
    }

    /**
     * 每次查询记一次计数与一次计时：xsl_stats_query_total{endpoint,result} 与 xsl_stats_seconds{endpoint,window}。
     * 失败同样计数，避免后端故障与无流量在指标上无法区分；开 histogram 桶以读取 P95。
     */
    private Map<String, Object> timed(String endpoint, StatsWindow w, Supplier<Map<String, Object>> call) {
        long started = System.nanoTime();
        String result = "backend_error";
        try {
            Map<String, Object> body = call.get();
            result = "ok";
            return body;
        } catch (StatsRequestException e) {
            result = "bad_request";
            throw e;
        } catch (StatsBackendException e) {
            throw e;
        } finally {
            registry.counter("xsl_stats_query_total", "endpoint", endpoint, "result", result).increment();
            Timer.builder("xsl_stats_seconds")
                    .tag("endpoint", endpoint)
                    .tag("window", w.granularity().key())
                    .publishPercentileHistogram()
                    .register(registry)
                    .record(Duration.ofNanos(System.nanoTime() - started));
        }
    }
}
