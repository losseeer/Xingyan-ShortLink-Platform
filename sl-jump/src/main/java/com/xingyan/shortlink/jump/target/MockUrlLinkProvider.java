package com.xingyan.shortlink.jump.target;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * URL Link 的本地 mock。
 *
 * 返回确定性的假链接：同一 (页面路径, 落地地址) 永远同一个串，便于测试脚本断言；落地地址带着
 * {@code xy_click_id}，所以每次点击的 link 不同也同时可验。换真实实现只需提供另一个 {@link UrlLinkProvider} bean。
 */
@Component
@ConditionalOnProperty(name = "xsl.jump.urllink.provider", havingValue = "mock", matchIfMissing = true)
public class MockUrlLinkProvider implements UrlLinkProvider {

    @Override
    public String create(String pagePath, String landingUrl) {
        if (pagePath == null || pagePath.isBlank()) {
            // 校验已保证 wx_urllink 规则带 path；走到这里说明数据绕过校验写入
            return null;
        }
        return "https://wxaurl.cn/xsl-mock/" + fingerprint(pagePath + "|" + landingUrl);
    }

    private static String fingerprint(String raw) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(8);
            for (int i = 0; i < 4; i++) {
                hex.append(String.format("%02x", digest[i]));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 不可用", e);
        }
    }
}
