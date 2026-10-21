package com.xingyan.shortlink.common.risk;

import java.util.Optional;

/**
 * 一条 IPv4 CIDR，{@code idc_cidr} 规则的匹配单元。
 *
 * <p>只匹配 IPv4：IPv6 与解析失败的地址一律判为不匹配。
 */
public record IpRange(int network, int maskBits) {

    /** 解析 {@code a.b.c.d[/len]}，len 省略时按 /32；非法串返回 empty，由调用方计数并跳过。 */
    public static Optional<IpRange> parse(String text) {
        if (text == null) {
            return Optional.empty();
        }
        String s = text.trim();
        if (s.isEmpty()) {
            return Optional.empty();
        }
        int slash = s.indexOf('/');
        String host = slash < 0 ? s : s.substring(0, slash);
        int bits = 32;
        if (slash >= 0) {
            try {
                bits = Integer.parseInt(s.substring(slash + 1).trim());
            } catch (NumberFormatException e) {
                return Optional.empty();
            }
            if (bits < 0 || bits > 32) {
                return Optional.empty();
            }
        }
        Integer ip = ipv4(host);
        if (ip == null) {
            return Optional.empty();
        }
        int mask = bits == 0 ? 0 : (0xFFFFFFFF << (32 - bits));
        return Optional.of(new IpRange(ip & mask, bits));
    }

    public boolean contains(String address) {
        Integer ip = ipv4(address);
        if (ip == null) {
            return false;
        }
        int shift = 32 - maskBits;
        return maskBits == 32 ? ip == network : (ip >>> shift) == (network >>> shift);
    }

    private static Integer ipv4(String text) {
        if (text == null) {
            return null;
        }
        String s = text.trim();
        String[] parts = s.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        int out = 0;
        for (String p : parts) {
            if (p.isEmpty() || p.length() > 3) {
                return null;
            }
            int v;
            try {
                v = Integer.parseInt(p);
            } catch (NumberFormatException e) {
                return null;
            }
            if (v < 0 || v > 255) {
                return null;
            }
            out = (out << 8) | v;
        }
        return out;
    }
}
