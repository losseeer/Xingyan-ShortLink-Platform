package com.xingyan.shortlink.common.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HmacSignerTest {

    private static final String SECRET = "xy-key-alice-001";

    @Test
    void signAndVerifyRoundTrip() {
        String canonical = HmacSigner.canonical("POST", "/api/v1/links", 1767225600000L, "n-1", "{\"a\":1}".getBytes());
        String signature = HmacSigner.sign(SECRET, canonical);
        assertTrue(HmacSigner.verify(SECRET, canonical, signature));
        assertEquals(64, signature.length());
    }

    @Test
    void oneByteTamperFailsVerification() {
        String canonical = HmacSigner.canonical("POST", "/api/v1/links", 1767225600000L, "n-1", "{\"a\":1}".getBytes());
        String signature = HmacSigner.sign(SECRET, canonical);
        String flipped = (signature.charAt(0) == 'a' ? 'b' : 'a') + signature.substring(1);
        assertFalse(HmacSigner.verify(SECRET, canonical, flipped));
        assertFalse(HmacSigner.verify(SECRET, canonical.toUpperCase(), signature));
        assertFalse(HmacSigner.verify("other-secret", canonical, signature));
    }

    @Test
    void emptyBodyIsStableSha256OfEmptyString() {
        assertEquals(HmacSigner.sha256Hex(new byte[0]), HmacSigner.sha256Hex(null));
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", HmacSigner.sha256Hex(null));
    }

    @Test
    void timestampWindowAllowsClockSkewBothSides() {
        long now = 1_000_000_000_000L;
        assertTrue(HmacSigner.timestampInWindow(now - HmacSigner.TIMESTAMP_WINDOW_MILLIS, now));
        assertTrue(HmacSigner.timestampInWindow(now + HmacSigner.TIMESTAMP_WINDOW_MILLIS, now));
        assertFalse(HmacSigner.timestampInWindow(now - HmacSigner.TIMESTAMP_WINDOW_MILLIS - 1, now));
        assertFalse(HmacSigner.timestampInWindow(now + HmacSigner.TIMESTAMP_WINDOW_MILLIS + 1, now));
    }

    @Test
    void extremeTimestampsCannotBypassWindowByOverflow() {
        // 回归：X-Timestamp 是请求头可控的任意 long。Long.MIN_VALUE 时旧的 Math.abs(now-ts) 会溢出成负数，
        // 让"<= 窗口"判真、绕过 5 分钟新鲜度窗口。新实现对任意极值都判越窗。
        long now = 1_700_000_000_000L;
        assertFalse(HmacSigner.timestampInWindow(Long.MIN_VALUE, now));
        assertFalse(HmacSigner.timestampInWindow(Long.MAX_VALUE, now));
        // 差值恰为 Long.MIN_VALUE（不溢出，但 abs 仍为负）：必须判越窗
        assertFalse(HmacSigner.timestampInWindow(Long.MIN_VALUE + now, now));
        // 靠近极值的"合法近邻"必须仍然判在窗口内（差 1ms，不溢出）
        assertTrue(HmacSigner.timestampInWindow(Long.MIN_VALUE, Long.MIN_VALUE + 1));
        assertFalse(HmacSigner.timestampInWindow(Long.MAX_VALUE, Long.MIN_VALUE));
        // 相差刚好等于窗口的极值边界：溢出必拒，不溢出则按窗口判定
        assertTrue(HmacSigner.timestampInWindow(Long.MAX_VALUE, Long.MAX_VALUE));
    }
}
