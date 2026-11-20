package com.xingyan.shortlink.common.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 租户 API 请求的 HMAC-SHA256 签名。
 * 规范化串：METHOD \n path \n timestamp-millis \n nonce \n sha256hex(body)，密钥为 tenant.api_key。
 */
public final class HmacSigner {

    /** 时间戳容许的时钟偏差，超出即判为重放。 */
    public static final long TIMESTAMP_WINDOW_MILLIS = 5 * 60 * 1000L;
    public static final String HEADER_API_KEY = "X-Api-Key";
    public static final String HEADER_TIMESTAMP = "X-Timestamp";
    public static final String HEADER_NONCE = "X-Nonce";
    public static final String HEADER_SIGNATURE = "X-Signature";
    public static final String HEADER_TENANT_ID = "X-Tenant-Id";

    private HmacSigner() {
    }

    public static String canonical(String method, String path, long timestampMillis, String nonce, byte[] body) {
        return method.toUpperCase() + "\n" + path + "\n" + timestampMillis + "\n" + nonce + "\n" + sha256Hex(body);
    }

    public static String sign(String secret, String canonical) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }

    /** 待验签串按小写归一；比较走定长时间，避免逐字节时序泄露。 */
    public static boolean verify(String secret, String canonical, String signature) {
        byte[] expected = sign(secret, canonical).getBytes(StandardCharsets.UTF_8);
        byte[] actual = signature == null ? new byte[0] : signature.toLowerCase().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, actual);
    }

    public static String sha256Hex(byte[] data) {
        return com.xingyan.shortlink.common.hash.ContentDigest.sha256Hex(data);
    }

    public static boolean timestampInWindow(long timestampMillis, long nowMillis) {
        // 不用 Math.abs(now - ts)：ts 是请求头可控的任意 long，相减可能溢出，
        // Math.abs(Long.MIN_VALUE) 仍是负数，会让越窗请求通过新鲜度校验（HmacAuthFilter / MockSignature 同受此害）。
        // subtractExact 检测到溢出直接拒绝；未溢出时 abs 安全（仅差值为 Long.MIN 时仍为负，判越窗，正确）。
        try {
            return Math.abs(Math.subtractExact(timestampMillis, nowMillis)) <= TIMESTAMP_WINDOW_MILLIS;
        } catch (ArithmeticException overflow) {
            return false;
        }
    }
}
