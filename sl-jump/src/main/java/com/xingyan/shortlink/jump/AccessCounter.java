package com.xingyan.shortlink.jump;

import com.xingyan.shortlink.common.route.RouteCacheContract;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * access_limit 剩余次数原子扣减，键 {@code sl:cnt:{code}}，播种时带 {@code KEY_TTL_SECONDS} 秒 TTL。
 * Lua 返回 {@code -1} 表示配额耗尽，{@code -2} 表示键缺失、需要按快照重建。
 * 键不绑定路由版本，所以管理面改 access_limit 时必须删键（{@code LinkService.update} 已这么做）：
 * 下次点击按"快照已用 + 新上限"冷重建；只有删键失败才退到 TTL 到期重建。
 */
@Component
public class AccessCounter {

    private static final Logger log = LoggerFactory.getLogger(AccessCounter.class);
    private static final long SEEDED_BY_CALLER_MISSING = -2L;
    private static final int KEY_TTL_SECONDS = 3600;

    private static final RedisScript<Long> CONSUME = new DefaultRedisScript<>("""
            local v = redis.call('GET', KEYS[1])
            if not v then
              local seed = tonumber(ARGV[1])
              if seed < 0 then
                return -2
              end
              redis.call('SET', KEYS[1], seed, 'EX', tonumber(ARGV[2]))
              v = seed
            end
            local n = tonumber(v)
            if n <= 0 then
              return -1
            end
            return redis.call('DECR', KEYS[1])
            """, Long.class);

    private final StringRedisTemplate redis;
    private final JdbcTemplate jdbc;
    private final MeterRegistry registry;
    private final int rebuildBuffer;

    public AccessCounter(StringRedisTemplate redis,
                         JdbcTemplate jdbc,
                         MeterRegistry registry,
                         @Value("${xsl.jump.access-rebuild-buffer:100}") int rebuildBuffer) {
        this.redis = redis;
        this.jdbc = jdbc;
        this.registry = registry;
        this.rebuildBuffer = Math.max(rebuildBuffer, 0);
    }

    /** @return true 表示本次点击获准消耗一格配额 */
    public boolean tryConsume(String code, int accessLimit) {
        Long remain = execute(code, -1);
        if (remain == null) {
            return true;                       // Redis 不可用时放行：可用性优先，配额组件不能拦停跳转
        }
        if (remain == SEEDED_BY_CALLER_MISSING) {
            remain = execute(code, seedFromSnapshot(code, accessLimit));
            registry.counter("xsl_jump_access_counter_total", "result", "rebuild").increment();
        }
        return remain == null || remain >= 0;
    }

    private Long execute(String code, long seed) {
        try {
            return redis.execute(CONSUME, List.of(RouteCacheContract.accessCounterKey(code)),
                    String.valueOf(seed), String.valueOf(KEY_TTL_SECONDS));
        } catch (Exception e) {
            registry.counter("xsl_jump_access_counter_total", "result", "degraded_allow").increment();
            log.warn("[jump] 配额扣减不可用，本次放行 code={}: {}", code, e.toString(), e);
            return null;
        }
    }

    /**
     * 冷重建初值：{@code 上限 − 快照已用 − 缓冲}，下限 0。
     * 快照来自 {@code link_route.access_used}，由管理面周期性从 Redis 权威值回写。
     * 缓冲覆盖"已扣但还没进快照"的量，方向是宁可少放不可超放；
     * 小配额时再按剩余额度的 1/4 封顶，避免重建后直接拒服。
     */
    private int seedFromSnapshot(String code, int accessLimit) {
        Map<String, Object> row;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT access_used, access_used_at FROM link_route WHERE short_code = ?", code);
            row = rows.isEmpty() ? null : rows.get(0);
        } catch (Exception e) {
            log.warn("[jump] 读配额快照失败，按满额重建 code={}: {}", code, e.toString(), e);
            row = null;
        }
        if (row == null || row.get("access_used_at") == null) {
            return accessLimit;          // access_used_at 为 NULL 即从未消耗过配额（或快照读不到），按满额
        }
        int used = ((Number) row.get("access_used")).intValue();
        int remaining = Math.max(accessLimit - used, 0);
        int effectiveBuffer = Math.min(rebuildBuffer, remaining / 4);
        return Math.max(remaining - effectiveBuffer, 0);
    }
}
