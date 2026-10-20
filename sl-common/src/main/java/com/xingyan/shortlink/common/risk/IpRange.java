package com.xingyan.shortlink.common.risk;

import java.util.Optional;

/**
 * 一条 IPv4 CIDR（DESIGN 5.3 第 3 层 {@code idc_cidr} 的匹配单元，M4-03）。
 *
 * <p>个人项目不引 GeoIP/代理库（几十 MB 依赖 + 数据源合规问题），改由一份可配的 CIDR 表判
 * "这个来源像不像机房/代理出口"。本地能用的就是测试段与内网段，所以这条能力的<b>真实价值
 * 在于它是可配的</b>，而不是在于本机样本能判准——验收里也照这个口径断言（改表 → 判定跟着变）。
 *
 * <p>非 IPv4（含 IPv6）一律不匹配：宁可少判一个 bot，也不要把解析失败当成命中。
 */
public record IpRange(int network, int maskBits) {

    /** 解析 {@code a.b.c.d[/len]}；len 省略时按 /32。非法串返回 empty，由调用方计数并跳过。 */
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
