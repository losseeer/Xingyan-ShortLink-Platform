package com.xingyan.shortlink.common.admission;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class UrlAdmissionCheckerTest {

    private final UrlAdmissionChecker checker = new UrlAdmissionChecker(
            Set.of("mock.ticketsales.test", ".xystage.test"));

    @Test
    void acceptsWhitelistedHosts() {
        assertNull(checker.check("https://mock.ticketsales.test/detail"));
        assertNull(checker.check("https://ticket.a.xystage.test/show/1"));
        assertNull(checker.check("https://xystage.test/"));
        assertNull(checker.check("HTTPS://MOCK.TICKETSALES.TEST/p"));
    }

    @Test
    void rejectsNonHttpsAndMalformed() {
        assertNotNull(checker.check(null));
        assertNotNull(checker.check(" "));
        assertNotNull(checker.check("http://mock.ticketsales.test/p"));
        assertNotNull(checker.check("ftp://mock.ticketsales.test/p"));
        assertNotNull(checker.check("mock.ticketsales.test/p"));
        assertNotNull(checker.check("https:// bad host/"));
    }

    @Test
    void rejectsOutsideWhitelistAndTricks() {
        assertNotNull(checker.check("https://evil.test/p"));
        assertNotNull(checker.check("https://xystage.evil.test/p"));
        // userinfo 伪装：evil.com@good.test 实际目标是 good.test，但 M1 一律拒绝 userinfo
        assertNotNull(checker.check("https://evil.com@mock.ticketsales.test/p"));
        assertNotNull(checker.check("https://127.0.0.1/p"));
        assertNotNull(checker.check("https://localhost:8443/p"));
        assertNotNull(checker.check("https://mock.ticketsales.test:8443/p"));
        assertNotNull(checker.check("https:///p"));
    }

    @Test
    void rejectsReservedClickIdInOriginUrl() {
        // xy_click_id 是平台生成、写事件的对账键，origin_url 预置会让 URL 与事件键分裂、污染对账。
        assertNotNull(checker.check("https://mock.ticketsales.test/p?xy_click_id=forged"));
        assertNotNull(checker.check("https://mock.ticketsales.test/p?a=1&xy_click_id=forged#top"));
        // 百分号编码的键也要拦住，否则可绕过
        assertNotNull(checker.check("https://mock.ticketsales.test/p?xy%5Fclick%5Fid=forged"));
        // 普通参数不受影响
        assertNull(checker.check("https://mock.ticketsales.test/p?channel_id=7&xy_click_token=x"));
    }

    @Test
    void toleratesTrailingDotHost() {
        assertNull(checker.check("https://mock.ticketsales.test./p"));
    }
}
