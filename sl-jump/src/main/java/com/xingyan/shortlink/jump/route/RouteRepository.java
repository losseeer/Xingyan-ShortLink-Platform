package com.xingyan.shortlink.jump.route;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.xingyan.shortlink.common.route.RouteCacheContract;
import com.xingyan.shortlink.common.route.RouteConfig;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * 跳转路由三级读取（DESIGN 5.2/8.1）：Caffeine(L1) → Redis sl:r:{code}(L2) → link_route 回源(L3)。
 * 空值标记 sl:r:nx:{code} 防穿透（布隆/Cuckoo 留 M2/M3，M1 以空值标记为唯一存在性负反馈）。
 * 回源写回用 Lua version 比较防旧值覆盖新值（DESIGN 8.4）。
 *
 * <p>M5-02 起回源那一次查询失败<b>不抛穿</b>：DB 不可达时这一击按未命中处理并计
 * {@code xsl_jump_route_lookup_total{level="error"}}，但<b>什么都不缓存</b>——既不写空值标记也不进 L1。
 * 差别是实打实的：缓存一个"查不到"会把一次数据库抖动升级成"这条链接 5 分钟内一直 404"，
 * 而它是活的。宁可让下一击再试一次。
 */
@Component
public class RouteRepository {

    private static final Logger log = LoggerFactory.getLogger(RouteRepository.class);
    private static final Duration NULL_MARK_TTL = Duration.ofMinutes(5);
    private static final Duration REDIS_TTL_BASE = Duration.ofHours(24);

    private static final RedisScript<Long> WRITE_BACK_IF_NEWER =
            new DefaultRedisScript<>(RouteCacheContract.SET_IF_NEWER_LUA, Long.class);

    private final StringRedisTemplate redis;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final Cache<String, Optional<RouteConfig>> local;
    private final Counter hitLocal;
    private final Counter hitRedis;
    private final Counter hitDb;
    private final Counter missNull;
    private final Counter evicted;
    private final Counter dbError;

    public RouteRepository(StringRedisTemplate redis,
                           JdbcTemplate jdbc,
                           ObjectMapper mapper,
                           MeterRegistry registry,
                           @Value("${xsl.jump.local-cache-size:10000}") int localSize,
                           @Value("${xsl.jump.local-cache-ttl-seconds:30}") long localTtl) {
        this.redis = redis;
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.local = Caffeine.newBuilder().maximumSize(localSize)
                .expireAfterWrite(Duration.ofSeconds(localTtl)).build();
        this.hitLocal = registry.counter("xsl_jump_route_lookup_total", "level", "local");
        this.hitRedis = registry.counter("xsl_jump_route_lookup_total", "level", "redis");
        this.hitDb = registry.counter("xsl_jump_route_lookup_total", "level", "db");
        this.missNull = registry.counter("xsl_jump_route_lookup_total", "level", "miss");
        this.evicted = registry.counter("xsl_jump_route_evict_total");
        this.dbError = registry.counter("xsl_jump_route_lookup_total", "level", "error");
        registry.gauge("xsl_jump_route_l1_size", local, Cache::estimatedSize);
    }

    /**
     * 收到失效广播后丢掉本地那一份（DESIGN 8.4，M3-02）。刻意<b>不</b>顺手删 L2：管理面发布前已经把
     * 新值写进 {@code sl:r:{code}}，这里再删一次只会把两个 jump 实例同时打回 DB 回源（自己造一次回源风暴）。
     * 计数留在这里，是为了让"亚秒收敛"有旁证可查——广播一条都没收到时，指标会诚实地一直不涨。
     */
    public void evictLocal(String code) {
        if (code == null || code.isBlank()) {
            return;
        }
        local.invalidate(code.trim());
        evicted.increment();
    }

    public Optional<RouteConfig> find(String code) {
        Optional<RouteConfig> cached = local.getIfPresent(code);
        if (cached != null) {
            hitLocal.increment();
            return cached;
        }
        Outcome outcome = load(code);
        if (outcome.cacheable()) {
            local.put(code, outcome.route());
        }
        return outcome.route();
    }

    /**
     * {@code cacheable=false} 只有一种来源：回源查询报错。那种"空"不是事实，是没查到——
     * 进了 L1 就把 1 秒的故障放大成 30 秒的 404（{@code xsl.jump.local-cache-ttl-seconds}）。
     */
    private record Outcome(Optional<RouteConfig> route, boolean cacheable) {

        static Outcome of(Optional<RouteConfig> route) {
            return new Outcome(route, true);
        }
    }

    private Outcome load(String code) {
        // Redis 读失败要当成"未命中"而不是让请求抛穿（DESIGN 8.3：Redis 挂 → Caffeine 兜底 + 回源直读，
        // 跳转成功率不跌零）。M2-11 之前只有写回侧做了保护，读侧靠 30s 的 L1 侥幸挡着。
        String json = null;
        boolean nullMarked = false;
        try {
            json = redis.opsForValue().get("sl:r:" + code);
            if (json == null) {
                nullMarked = Boolean.TRUE.equals(redis.hasKey("sl:r:nx:" + code));
            }
        } catch (Exception e) {
            log.warn("[jump] Redis 不可读，本次直连 DB 回源 code={}: {}", code, e.toString());
        }
        if (json != null) {
            hitRedis.increment();
            return Outcome.of(parse(json));
        }
        if (nullMarked) {
            hitRedis.increment();
            return Outcome.of(Optional.empty());
        }
        List<String> rows;
        try {
            rows = jdbc.queryForList(
                    "SELECT route_json FROM link_route WHERE short_code = ?", String.class, code);
        } catch (Exception e) {
            // 不写空值标记、不进 L1：见类注释。Redis 侧同样不动，恢复后下一击自然回源。
            dbError.increment();
            log.warn("[jump] 回源失败，本次按未命中处理且不缓存 code={}: {}", code, e.toString());
            return new Outcome(Optional.empty(), false);
        }
        if (rows.isEmpty()) {
            missNull.increment();
            try {
                redis.opsForValue().setIfAbsent("sl:r:nx:" + code, "1", NULL_MARK_TTL);
            } catch (Exception e) {
                log.warn("[jump] 空值标记写失败（本次仍按 404 处理） code={}", code);
            }
            return Outcome.of(Optional.empty());
        }
        hitDb.increment();
        String routeJson = rows.get(0);
        writeBackIfNewer(code, routeJson);
        return Outcome.of(parse(routeJson));
    }

    private void writeBackIfNewer(String code, String routeJson) {
        try {
            long version = mapper.readTree(routeJson).path("version").asLong(1);
            redis.execute(WRITE_BACK_IF_NEWER, List.of("sl:r:" + code),
                    routeJson, String.valueOf(version),
                    String.valueOf(REDIS_TTL_BASE.toSeconds()));
        } catch (Exception e) {
            log.warn("[jump] 路由写回缓存失败（不影响本次跳转） code={}", code, e);
        }
    }

    private Optional<RouteConfig> parse(String json) {
        try {
            return Optional.of(mapper.readValue(json, RouteConfig.class));
        } catch (Exception e) {
            log.error("[jump] route_json 解析失败: {}", json, e);
            return Optional.empty();
        }
    }
}
