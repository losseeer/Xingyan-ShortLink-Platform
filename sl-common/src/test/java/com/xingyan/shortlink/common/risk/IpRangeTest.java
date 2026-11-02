package com.xingyan.shortlink.common.risk;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CIDR 前缀边界。`/0` 与 `/32` 都容易写错：Java 的移位距离按 0x1f 取模，
 * {@code x >>> 32} 等于 {@code x >>> 0}，所以 `/0` 必须显式判真，不能靠移位比较兜住。
 */
class IpRangeTest {

    @Test
    void slashZeroMatchesEveryIpv4() {
        IpRange all = IpRange.parse("0.0.0.0/0").orElseThrow();
        assertTrue(all.contains("10.0.0.1"));
        assertTrue(all.contains("203.0.113.7"));
        assertTrue(all.contains("0.0.0.0"));
        assertFalse(all.contains("::1"), "IPv6 不参与匹配");
    }

    @Test
    void slash32AndBareAddressMatchExactlyOneHost() {
        IpRange one = IpRange.parse("10.0.0.7/32").orElseThrow();
        assertTrue(one.contains("10.0.0.7"));
        assertFalse(one.contains("10.0.0.8"));

        IpRange bare = IpRange.parse("10.0.0.7").orElseThrow();
        assertEquals(32, bare.maskBits(), "省略长度按 /32");
        assertEquals(one.network(), bare.network());
        assertTrue(bare.contains("10.0.0.7"));
        assertFalse(bare.contains("10.0.0.8"));
    }

    @Test
    void prefixMasksOffTheHostPart() {
        IpRange eight = IpRange.parse("10.99.88.77/8").orElseThrow();
        assertEquals(IpRange.parse("10.0.0.0/8").orElseThrow().network(), eight.network(), "网络号要按前缀抹掉主机位");
        assertTrue(eight.contains("10.1.1.1"));
        assertFalse(eight.contains("11.0.0.1"));

        IpRange twelve = IpRange.parse("172.16.0.0/12").orElseThrow();
        assertTrue(twelve.contains("172.31.255.255"));
        assertFalse(twelve.contains("172.32.0.1"));

        IpRange twentyFour = IpRange.parse("192.168.7.0/24").orElseThrow();
        assertTrue(twentyFour.contains("192.168.7.255"));
        assertFalse(twentyFour.contains("192.168.8.0"));
    }

    @Test
    void malformedInputParsesToEmpty() {
        for (String bad : new String[]{null, "", "   ", "10.0.0.0/33", "10.0.0.0/-1", "10.0.0.0/x",
                "10.0.0.256", "10.0.0", "10.0.0.1.2", "10.0.0.", ".0.0.1", "abcd::/8", "10.0.0.1/8/8"}) {
            assertEquals(0, IpRange.parse(bad).map(IpRange::maskBits).orElse(0), () -> bad + " 应当解析失败");
        }
    }

    @Test
    void containsRejectsUnparsableAddress() {
        IpRange range = IpRange.parse("10.0.0.0/8").orElseThrow();
        assertFalse(range.contains(null));
        assertFalse(range.contains(""));
        assertFalse(range.contains("10.0.0"));
        assertFalse(range.contains("2001:db8::1"));
    }
}
