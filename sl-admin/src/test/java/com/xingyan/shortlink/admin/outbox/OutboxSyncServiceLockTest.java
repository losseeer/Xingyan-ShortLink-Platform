package com.xingyan.shortlink.admin.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingyan.shortlink.admin.route.RouteCachePublisher;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 锁语义：定时任务与手动重放并发时只有一方捞事件，另一方跳过；释放只解自己那把。
 * 用 mock Redis/Jdbc 验证，不依赖真实中间件。
 */
class OutboxSyncServiceLockTest {

    private StringRedisTemplate redis;
    private ValueOperations<String, String> valueOps;
    private JdbcTemplate jdbc;
    private SimpleMeterRegistry registry;
    private OutboxSyncService service;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        jdbc = mock(JdbcTemplate.class);
        registry = new SimpleMeterRegistry();
        RouteCachePublisher cache = mock(RouteCachePublisher.class);
        service = new OutboxSyncService(jdbc, new ObjectMapper(), cache, registry, redis, true, 500, 10);
    }

    @Test
    void lockBusySkipsWithoutScanning() {
        when(valueOps.setIfAbsent(eq("sl:outbox:sync"), any(String.class), any(Duration.class))).thenReturn(false);

        var s = service.syncOnce(null, false);

        assertEquals(0, s.scanned(), "拿不到锁不捞事件，避免与另一轮并发投递同一批");
        verify(jdbc, never()).query(any(String.class), any(org.springframework.jdbc.core.RowMapper.class));
        assertEquals(1.0, registry.counter("xsl_outbox_sync_total", "result", "skipped").count());
        verify(redis, never()).execute(any(), any(List.class), any(Object[].class));
    }

    @Test
    void lockAcquiredScansAndReleasesOwnToken() {
        when(valueOps.setIfAbsent(eq("sl:outbox:sync"), any(String.class), any(Duration.class))).thenReturn(true);
        // 让 query 返回空事件，避免走 deliver；readBacklog 的两个 count 返回 0
        when(jdbc.query(any(String.class), any(org.springframework.jdbc.core.RowMapper.class)))
                .thenReturn(java.util.List.of());
        when(jdbc.queryForObject(any(String.class), eq(Long.class))).thenReturn(0L);

        var s = service.syncOnce(null, false);

        assertEquals(0, s.scanned());
        // 释放时必须用 setIfAbsent 写入的那把 token，否则会解掉别人的锁（或解不掉自己的）
        var granted = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(valueOps).setIfAbsent(eq("sl:outbox:sync"), granted.capture(), any(Duration.class));
        var released = org.mockito.ArgumentCaptor.forClass(Object[].class);
        verify(redis).execute(any(), eq(List.of("sl:outbox:sync")), released.capture());
        assertEquals(granted.getValue(), String.valueOf(released.getValue()[0]));
    }
}
