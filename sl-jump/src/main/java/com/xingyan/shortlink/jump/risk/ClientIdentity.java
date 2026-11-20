package com.xingyan.shortlink.jump.risk;

import jakarta.servlet.http.HttpServletRequest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/**
 * 客户端 IP 口径：只认 nginx 覆盖写入的 {@code X-Real-IP}（{@code $remote_addr}）。
 * {@code X-Forwarded-For} 首元素由客户端自控，不能作频控维度或 ip_hash 输入；
 * 仅在缺少 {@code X-Real-IP} 时兜底取末段（本机 nginx 追加的那一跳）。
 */
public final class ClientIdentity {

    private ClientIdentity() {
    }

    public static String ip(HttpServletRequest request) {
        if (request == null) {
            return "";
        }
        String real = request.getHeader("X-Real-IP");
        if (notBlank(real)) {
            return real.trim();
        }
        String xff = request.getHeader("X-Forwarded-For");
        if (notBlank(xff)) {
            String[] hops = xff.split(",", -1);
            String last = hops[hops.length - 1].trim();
            if (notBlank(last)) {
                return last;
            }
        }
        return request.getRemoteAddr() == null ? "" : request.getRemoteAddr();
    }

    /** 加盐 SHA-256 截断 16 位，脱敏存储；频控键与 {@code ClickEvent.ip_hash} 同源。 */
    public static String hash(String salt, String ip) {
        if (ip == null || ip.isBlank()) {
            return "";
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((salt + "|" + ip).getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().withoutPadding().encodeToString(digest).substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是平台必备算法：拿不到就不能静默返回空串——那会让所有 IP 共用 (code,"") 频控键、
            // 点击明细的脱敏列失效，而系统毫无感知。这里 fail-fast 把配置错误暴露出来。
            throw new IllegalStateException("SHA-256 unavailable; ip_hash cannot be computed safely", e);
        }
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
