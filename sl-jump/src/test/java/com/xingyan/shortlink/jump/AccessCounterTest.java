package com.xingyan.shortlink.jump;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 配额组件的降级语义：Redis 故障放行（可用性优先）、耗尽拒绝、键缺失按快照重建。
 * 这三分支此前无单测，是静默降级最集中的地方；用 mock 断言返回值与可观测计数。
 */
class AccessCounterTest {

    private StringRedisTemplate redis;
    private JdbcTemplate jdbc;
    private SimpleMeterRegistry registry;
    private AccessCounter counter;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        jdbc = mock(JdbcTemplate.class);
        registry = new SimpleMeterRegistry();
        counter = new AccessCounter(redis, jdbc, registry, 100);
    }

    private void redisReturns(Long value) {
        when(redis.execute(any(RedisScript.class), any(List.class), any(Object[].class))).thenReturn(value);
    }

    @Test
    void redisFailureFailsOpenAndCountsDegradedAllow() {
        when(redis.execute(any(RedisScript.class), any(List.class), any(Object[].class)))
                .thenThrow(new RuntimeException("redis down"));

        assertTrue(counter.tryConsume("c1", 50), "Redis 不可用时放行，配额组件不能拦停跳转");
        assertTrue(registry.counter("xsl_jump_access_counter_total", "result", "degraded_allow").count() > 0);
    }

    @Test
    void quotaExhaustedRejects() {
        redisReturns(-1L); // Lua: 配额耗尽

        assertFalse(counter.tryConsume("c2", 50));
    }

    @Test
    void missingKeyRebuildsFromSnapshotAndCounts() {
        // 第一次返回 -2（键缺失），重建后再返回正数
        when(redis.execute(any(RedisScript.class), any(List.class), any(Object[].class)))
                .thenReturn(-2L, 3L);
        when(jdbc.queryForList(anyString(), eq("c3")))
                .thenReturn(List.of(Map.of("access_used", 2, "access_used_at", java.time.LocalDateTime.now())));

        assertTrue(counter.tryConsume("c3", 10));
        assertTrue(registry.counter("xsl_jump_access_counter_total", "result", "rebuild").count() > 0);
        verify(jdbc).queryForList(anyString(), eq("c3"));
        // 播种 = limit(10) − used(2) − buffer(min(100, 8/4)=2) = 6
        var args = org.mockito.ArgumentCaptor.forClass(Object[].class);
        verify(redis, org.mockito.Mockito.times(2))
                .execute(any(RedisScript.class), any(List.class), args.capture());
        assertEquals("6", String.valueOf(args.getAllValues().get(1)[0]), "重建播种须按快照算，不能满额");
    }

    @Test
    void snapshotReadFailureSeedsFullLimit() {
        when(redis.execute(any(RedisScript.class), any(List.class), any(Object[].class)))
                .thenReturn(-2L, 5L);
        when(jdbc.queryForList(anyString(), eq("c4")))
                .thenThrow(new RuntimeException("db down"));

        assertTrue(counter.tryConsume("c4", 10), "快照读不到按满额播种，不让一次 DB 故障拒服");
        var args = org.mockito.ArgumentCaptor.forClass(Object[].class);
        verify(redis, org.mockito.Mockito.times(2))
                .execute(any(RedisScript.class), any(List.class), args.capture());
        assertEquals("10", String.valueOf(args.getAllValues().get(1)[0]), "快照读不到时播种值应为满额上限");
    }
}
