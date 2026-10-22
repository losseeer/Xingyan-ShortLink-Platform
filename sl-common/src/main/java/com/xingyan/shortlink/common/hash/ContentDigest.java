package com.xingyan.shortlink.common.hash;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 全站唯一的摘要出口：内容指纹、批次校验和、签名比较用的都是这里，别再各写一份 hex 循环。 */
public final class ContentDigest {

    private ContentDigest() {
    }

    /** 全串小写十六进制。 */
    public static String sha256Hex(byte[] data) {
        return hex("SHA-256", data == null ? new byte[0] : data);
    }

    public static String sha256Hex(String text) {
        return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }

    public static String sha1Hex(String text) {
        return hex("SHA-1", text.getBytes(StandardCharsets.UTF_8));
    }

    /** 前 4 字节的十六进制（8 个字符）：让「字典换没换版」在数据与日志里可读。 */
    public static String shortSha256(String content) {
        return sha256Hex(content).substring(0, 8);
    }

    public static String shortSha1(String content) {
        return sha1Hex(content).substring(0, 8);
    }

    private static String hex(String algorithm, byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(algorithm + " 不可用", e);
        }
    }
}
