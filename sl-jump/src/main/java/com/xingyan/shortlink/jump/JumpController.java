package com.xingyan.shortlink.jump;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;

/**
 * 跳转入口：{@code /s/{code}} 与裸 {@code /{code}} 同义；
 * 404/410/403 返回极简 HTML 落地页。
 */
@RestController
public class JumpController {

    private final JumpResolver resolver;

    public JumpController(JumpResolver resolver) {
        this.resolver = resolver;
    }

    @GetMapping({"/s/{code}", "/{code:[A-Za-z0-9]+}"})
    public ResponseEntity<String> jump(@PathVariable String code, HttpServletRequest request) {
        JumpDecision decision = resolver.resolve(code, request);
        if (decision.status() == HttpStatus.FOUND) {
            return ResponseEntity.status(HttpStatus.FOUND)
                    .location(URI.create(decision.location()))
                    .<String>build();
        }
        if (decision.htmlBody() != null) {
            // 中间页带的是本次点击的归因参数，缓存会把 A 的 click_id 发给 B
            return ResponseEntity.status(decision.status())
                    .contentType(MediaType.TEXT_HTML)
                    .cacheControl(CacheControl.noStore())
                    .body(decision.htmlBody());
        }
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(decision.status())
                .contentType(MediaType.TEXT_HTML);
        if (decision.retryAfterSeconds() > 0) {
            builder = builder.header(HttpHeaders.RETRY_AFTER, String.valueOf(decision.retryAfterSeconds()));
        }
        return builder.body(landingPage(decision));
    }

    private static String landingPage(JumpDecision decision) {
        return "<!DOCTYPE html><html><body style='font-family:sans-serif;text-align:center;padding-top:20vh'>"
                + "<h2>" + decision.status().value() + "</h2><p>" + escape(decision.message()) + "</p></body></html>";
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
