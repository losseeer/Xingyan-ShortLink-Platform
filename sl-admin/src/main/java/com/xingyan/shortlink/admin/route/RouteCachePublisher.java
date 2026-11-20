package com.xingyan.shortlink.admin.route;

import com.xingyan.shortlink.common.route.RouteCacheContract;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.List;

/**
 * 路由缓存回写 + 失效广播。管理面两条发布路径——{@code LinkService} 直写与 {@code OutboxSyncService} 补偿——
 * 都从这里出去，改完配置后各 jump 实例靠广播收敛，30s 本地 TTL 只是丢广播时的兜底。
 *
 * 两个动作失败处理不同：缓存条件写失败需向上抛出（直写路径留下 status=0 事件，同步器会重试）；
 * 广播失败不抛出——数据已在 link_route 与 L2，为一条通知把已成功的写判成失败只会让补偿链路反复重放。
 */
@Component
public class RouteCachePublisher {

    private static final Logger log = LoggerFactory.getLogger(RouteCachePublisher.class);
    private static final Duration TTL_BASE = Duration.ofHours(24);
    private static final int TTL_JITTER_MINUTES = 120;

    private static final RedisScript<Long> SET_IF_NEWER =
            new DefaultRedisScript<>(RouteCacheContract.SET_IF_NEWER_LUA, Long.class);

    private final StringRedisTemplate redis;
    private final MeterRegistry registry;
    private final SecureRandom random = new SecureRandom();

    public RouteCachePublisher(StringRedisTemplate redis, MeterRegistry registry) {
        this.redis = redis;
        this.registry = registry;
    }

    /**
     * 按 version 守卫写 L2（只允许变得更新），写动了才广播让各实例清 L1。
     * TTL 带随机抖动：同批创建或同一轮补偿的链接若同时过期，会同时击穿到 DB。
     *
     * @return 缓存是否真的变了。false（被守卫挡下或值本就相同）时不广播——
     *         重放积压时多数事件属此类，为它们各发一条通知只会让各实例清一遍无用缓存。
     */
    public boolean publish(String code, String routeJson, long version) {
        Duration ttl = TTL_BASE.plusMinutes(random.nextInt(TTL_JITTER_MINUTES));
        Long written = redis.execute(SET_IF_NEWER, List.of(RouteCacheContract.routeKey(code)), routeJson,
                String.valueOf(version),
                String.valueOf(ttl.toSeconds()));
        if (written == null || written == 0L) {
            registry.counter("xsl_route_cache_write_total", "result", "kept").increment();
            return false;
        }
        registry.counter("xsl_route_cache_write_total", "result", "written").increment();
        evict(code);
        return true;
    }

    private void evict(String code) {
        try {
            redis.convertAndSend(RouteCacheContract.EVICT_CHANNEL, code);
            registry.counter("xsl_route_evict_total", "result", "sent").increment();
        } catch (Exception e) {
            registry.counter("xsl_route_evict_total", "result", "error").increment();
            log.warn("[route] 失效广播发送失败，各 jump 实例最坏等一次本地缓存 TTL 自愈 code={}: {}", code, e);
        }
    }
}
