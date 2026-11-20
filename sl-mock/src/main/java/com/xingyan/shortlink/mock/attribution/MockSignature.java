package com.xingyan.shortlink.mock.attribution;

import com.xingyan.shortlink.common.util.Strings;

import com.xingyan.shortlink.common.security.HmacSigner;

/**
 * 回传请求的签名核验，独立成类便于逐条单测覆盖。
 * 不做 nonce 去重缓存（同批重投由 batch_id 幂等吸收）；nonce 仍须非空并参与签名串，不是可省略的字段。
 */
public final class MockSignature {

    public record Result(boolean ok, String reason) {

        static Result pass() {
            return new Result(true, "");
        }

        static Result fail(String reason) {
            return new Result(false, reason);
        }
    }

    private MockSignature() {
    }

    public static Result verify(String expectedKey, String apiKey, String timestamp, String nonce,
                                String signature, String method, String path, byte[] body, long nowMillis) {
        if (Strings.isBlank(apiKey) || Strings.isBlank(timestamp) || Strings.isBlank(nonce) || Strings.isBlank(signature)) {
            return Result.fail("缺少签名头");
        }
        long ts;
        try {
            ts = Long.parseLong(timestamp.trim());
        } catch (NumberFormatException e) {
            return Result.fail("时间戳格式不对");
        }
        if (!HmacSigner.timestampInWindow(ts, nowMillis)) {
            return Result.fail("时间戳越出 5 分钟窗口");
        }
        // 本契约里 api key 同时充当 HMAC 密钥，因此先比 key 再验签（与发送端 AttributionPushService 一致）
        if (!expectedKey.equals(apiKey.trim())) {
            return Result.fail("api key 不匹配");
        }
        String canonical = HmacSigner.canonical(method, path, ts, nonce, body);
        if (!HmacSigner.verify(expectedKey, canonical, signature)) {
            return Result.fail("签名不匹配");
        }
        return Result.pass();
    }

}
