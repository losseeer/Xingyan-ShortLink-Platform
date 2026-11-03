package com.xingyan.shortlink.consumer.stats;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
}
