package com.xingyan.shortlink.consumer.stats;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 入参白名单的落点：非法与越界都必须是 400 那一类异常。
 * 漏成 RuntimeException 会落到 Spring 默认 500，响应体也不再是 ApiResponse 信封。
 */
class StatsRequestGuardTest {

    @Test
    void tenantIdAtTheLongBoundaryIsAccepted() {
        assertEquals(Long.MAX_VALUE, StatsService.requireTenant("9223372036854775807"));
        assertEquals(1001L, StatsService.requireTenant(" 1001 "));
    }

    @Test
    void tenantIdOverflowIsARequestErrorNotANumberFormatException() {
        for (String raw : new String[]{"9999999999999999999", "9223372036854775808", "1001x", "", "   ", null}) {
            assertThrows(StatsRequestException.class, () -> StatsService.requireTenant(raw),
                    () -> raw + " 应当按 400 拒绝");
        }
    }

    @Test
    void pagingLimitsAreRangeChecked() {
        assertEquals(50, StatsService.clamp(50, 1, 200, "limit"));
        assertThrows(StatsRequestException.class, () -> StatsService.clamp(0, 1, 200, "limit"));
        assertThrows(StatsRequestException.class, () -> StatsService.clamp(201, 1, 200, "limit"));
    }

    @Test
    void onlyAnAbsentLimitFallsBackToTheDefault() {
        StatsService stats = mock(StatsService.class);
        StatsWindow w = new StatsWindow("2026-11-01 00:00:00", "2026-11-01 01:00:00",
                StatsWindow.Granularity.MINUTE, 3600);
        when(stats.resolveWindow(null, null, null)).thenReturn(w);
        StatsController c = new StatsController(stats, new SimpleMeterRegistry(), 20, 200);
        c.tenantLinks("1001", null, null, null, null, 0);
        verify(stats).tenantLinks(1001L, w, 20, 0);
        for (int bad : new int[]{-5, 0, 201}) {
            assertThrows(StatsRequestException.class, () -> c.tenantLinks("1001", null, null, null, bad, 0));
        }
    }
}
