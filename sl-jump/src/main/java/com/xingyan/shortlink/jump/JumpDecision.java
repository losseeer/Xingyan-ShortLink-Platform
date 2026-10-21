package com.xingyan.shortlink.jump;

import org.springframework.http.HttpStatus;

/**
 * 跳转决议。三种形态由 {@code location}／{@code message}／{@code htmlBody} 哪个非空区分：
 * 302 带 Location，错误页带 message 由 controller 套极简模板，中间页带完整 HTML。
 *
 * @param retryAfterSeconds 频控命中时回 {@code Retry-After}（到本窗口结束的秒数），其余为 0 表示不发该头
 */
public record JumpDecision(HttpStatus status, String location, String message, int retryAfterSeconds, String htmlBody) {

    public static JumpDecision redirect(String location) {
        return new JumpDecision(HttpStatus.FOUND, location, null, 0, null);
    }

    public static JumpDecision of(HttpStatus status, String message) {
        return new JumpDecision(status, null, message, 0, null);
    }

    public static JumpDecision rateLimited(String message, int retryAfterSeconds) {
        return new JumpDecision(HttpStatus.TOO_MANY_REQUESTS, null, message, retryAfterSeconds, null);
    }

    /** 中间页：200 + 完整 HTML。 */
    public static JumpDecision page(String html) {
        return new JumpDecision(HttpStatus.OK, null, null, 0, html);
    }
}
