package com.xingyan.shortlink.admin.link;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.xingyan.shortlink.admin.pool.ShortCodePoolService;
import com.xingyan.shortlink.admin.route.RouteCachePublisher;
import com.xingyan.shortlink.common.admission.UrlAdmissionChecker;
import com.xingyan.shortlink.common.id.SnowflakeIdGenerator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LinkServiceCodeClaimTest {

    private static final String KEY = "sl:code:claimtest1";

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ValueOperations<String, String> ops = mock(ValueOperations.class);
    private final LinkTxWriter txWriter = mock(LinkTxWriter.class);
    private LinkService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        RouteRuleService rules = mock(RouteRuleService.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(eq(KEY), anyString(), any(Duration.class))).thenReturn(true);
        when(rules.validateAndCompile(any())).thenReturn(List.of());
        service = new LinkService(redis, mock(JdbcTemplate.class), mock(ShortCodePoolService.class),
                new UrlAdmissionChecker(Set.of("mock.ticketsales.test")), new SnowflakeIdGenerator(3),
                txWriter, new ObjectMapper().registerModule(new JavaTimeModule()), rules,
                mock(RouteCachePublisher.class), mock(DomainPolicy.class));
    }

    @Test
    void failedCreateReleasesTheClaimWithTheTokenItWrote() {
        RuntimeException boom = new IllegalStateException("transaction failed");
        doThrow(boom).when(txWriter)
                .createCommitted(anyLong(), anyString(), any(), anyLong(), anyString(), anyList());
        CreateLinkRequest req = new CreateLinkRequest("https://mock.ticketsales.test/show/1",
                "c-claim", "p-claim", "pr-1", "claimtest1", null, null, 1, null, null);

        assertSame(boom, assertThrows(IllegalStateException.class, () -> service.create(1001L, req)));

        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(ops).setIfAbsent(eq(KEY), token.capture(), eq(Duration.ofMinutes(5)));
        verify(redis).execute(any(RedisScript.class), eq(List.of(KEY)), eq(token.getValue()));
        verify(redis, never()).delete(anyString());
    }
}