package com.xingyan.shortlink.jump;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingyan.shortlink.common.id.SnowflakeIdGenerator;
import com.xingyan.shortlink.common.route.RouteConfig;
import com.xingyan.shortlink.common.route.RouteRule;
import com.xingyan.shortlink.common.route.UaClassifier;
import com.xingyan.shortlink.common.route.UaFeature;
import com.xingyan.shortlink.jump.event.ClickEventProducer;
import com.xingyan.shortlink.jump.event.WalQueue;
import com.xingyan.shortlink.jump.risk.RateLimiter;
import com.xingyan.shortlink.jump.route.RouteRepository;
import com.xingyan.shortlink.jump.target.MockUrlLinkProvider;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class Direct302ResolverTest {

    private RouteRepository routes;
    private AccessCounter counter;
    private RateLimiter rateLimiter;
    private KafkaTemplate<String, String> kafka;
    private Direct302Resolver resolver;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setup() {
        routes = mock(RouteRepository.class);
        counter = mock(AccessCounter.class);
        rateLimiter = mock(RateLimiter.class);
        kafka = mock(KafkaTemplate.class);
        when(kafka.send(any(ProducerRecord.class)))
                .thenAnswer(inv -> new CompletableFuture<org.springframework.kafka.support.SendResult<String, String>>() {
                });
        allowAll(60);
        WalQueue wal = new WalQueue("/tmp/xsl-jump-test-wal");
        ObjectMapper mapper = new ObjectMapper()
                .setPropertyNamingStrategy(com.fasterxml.jackson.databind.PropertyNamingStrategies.SNAKE_CASE);
        ClickEventProducer producer = new ClickEventProducer(kafka, wal, mapper,
                new SimpleMeterRegistry(), "shortlink-click");
        // 本文件只验证分类结果进了事件，只挂最小特征表；真实 UA 样本的判定由 UaFeatureTableTest 对着 shipped 表验
        UaClassifier uaClassifier = new UaClassifier(
                List.of(new UaFeature("wechat", List.of("micromessenger"))),
                List.of(new UaFeature("ios", List.of("iphone"))));
        io.micrometer.core.instrument.simple.SimpleMeterRegistry riskReg = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        // 规则表在单测里不连库：给一份固定快照（生产默认那两条），评分分支由 RiskScorerTest 对着快照测
        resolver = new Direct302Resolver(routes, counter, rateLimiter, producer, new SnowflakeIdGenerator(),
                mapper, new SimpleMeterRegistry(), com.xingyan.shortlink.jump.ua.UaFeatureSource.fixed(
                        uaClassifier, new SimpleMeterRegistry()), new MockUrlLinkProvider(),
                com.xingyan.shortlink.jump.risk.RiskTestService.withDefaults(riskReg, "headlesschrome,curl/"),
                "test-salt");
    }

    private void allowAll(int limit) {
        when(rateLimiter.check(any(), any(), any()))
                .thenReturn(new RateLimiter.Decision(true, 1, limit, 0, false));
    }

    private void block(int retryAfter) {
        when(rateLimiter.check(any(), any(), any()))
                .thenReturn(new RateLimiter.Decision(false, 61, 60, retryAfter, false));
    }

    private RouteConfig rc(Integer status, LocalDateTime expire, Integer limit) {
        return rc(status, expire, limit, null);
    }

    private RouteConfig rc(Integer status, LocalDateTime expire, Integer limit, Integer rateLimit) {
        return new RouteConfig("https://mock.ticketsales.test/show/1", 1001, 1,
                expire, limit, status == null ? 0 : status, 1, "ch-9", "cm-9", null, rateLimit, null);
    }

    @Test
    void normalRouteRedirects302() {
        when(routes.find("abcd123")).thenReturn(Optional.of(rc(0, null, null)));
        var d = resolver.resolve("abcd123", null);
        assertEquals(HttpStatus.FOUND, d.status());
        assertTrue(d.location().startsWith("https://mock.ticketsales.test/show/1?"));
        assertTrue(d.location().contains("xy_click_id=c"));
        assertTrue(d.location().contains("channel_id=ch-9"));
    }

    @Test
    void utmPassthroughAndNoOverride() {
        when(routes.find("utm0001")).thenReturn(Optional.of(new RouteConfig(
                "https://mock.ticketsales.test/show/1?utm_source=orig", 1001, 1,
                null, null, 0, 1, null, null, null, null, null)));
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addParameter("utm_source", "injected");
        req.addParameter("utm_medium", "sms");
        req.addParameter("evil_param", "x");
        var d = resolver.resolve("utm0001", req);
        // utm_source 已存在于目标 query → 禁覆盖；utm_medium 追加；非白名单丢弃
        assertTrue(d.location().contains("utm_source=orig"));
        assertTrue(d.location().contains("&utm_medium=sms"));
        assertTrue(!d.location().contains("evil_param"));
    }

    @Test
    void unknownCode404() {
        when(routes.find("nosuch1")).thenReturn(Optional.empty());
        assertEquals(HttpStatus.NOT_FOUND, resolver.resolve("nosuch1", null).status());
    }

    @Test
    void disabledOrBanned403() {
        when(routes.find("off0001")).thenReturn(Optional.of(rc(1, null, null)));
        assertEquals(HttpStatus.FORBIDDEN, resolver.resolve("off0001", null).status());
        when(routes.find("ban0001")).thenReturn(Optional.of(rc(2, null, null)));
        assertEquals(HttpStatus.FORBIDDEN, resolver.resolve("ban0001", null).status());
    }

    @Test
    void expired410() {
        when(routes.find("exp0001")).thenReturn(Optional.of(rc(0, LocalDateTime.now().minusSeconds(1), null)));
        assertEquals(HttpStatus.GONE, resolver.resolve("exp0001", null).status());
    }

    @Test
    void futureExpireStillRedirects() {
        when(routes.find("fut0001")).thenReturn(Optional.of(rc(0, LocalDateTime.now().plusDays(1), null)));
        assertEquals(HttpStatus.FOUND, resolver.resolve("fut0001", null).status());
    }

    @Test
    void accessLimitExceeded410StillPublishesDistinguishableEvent() throws Exception {
        when(routes.find("lim00001")).thenReturn(Optional.of(rc(0, null, 100)));
        when(counter.tryConsume("lim00001", 100)).thenReturn(false);
        assertEquals(HttpStatus.GONE, resolver.resolve("lim00001", null).status());

        var cap = org.mockito.ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafka).send(cap.capture());
        String ev = String.valueOf(cap.getValue().value());
        // 配额耗尽也要进事件流，否则这类点击在 ClickHouse 里凭空消失、看板无法观测
        int flags = new ObjectMapper().readTree(ev).path("risk_flags").asInt();
        assertTrue((flags & com.xingyan.shortlink.common.risk.RiskContract.QUOTA_EXHAUSTED_BIT) != 0,
                ev + "：配额耗尽必须置 bit4");
        assertTrue((flags & 1) == 0, ev + "：不得占用 bit0（被频控拦下，会污染 blocked_pv）");
        assertTrue(ev.contains("\"click_id\":\"\""), ev); // 没有跳转目标就没有对账键

        when(counter.tryConsume("lim00001", 100)).thenReturn(true);
        assertEquals(HttpStatus.FOUND, resolver.resolve("lim00001", null).status());
    }

    /** 频控排在配额之前：命中频控就不该再消耗配额，否则刷量能把链接配额耗尽。 */
    @Test
    void rateLimitedReturns429AndDoesNotConsumeQuota() {
        when(routes.find("rl00001")).thenReturn(Optional.of(rc(0, null, 100)));
        block(37);
        var d = resolver.resolve("rl00001", null);
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, d.status());
        assertEquals(37, d.retryAfterSeconds());
        verify(counter, never()).tryConsume(any(), org.mockito.ArgumentMatchers.anyInt());
    }

    /** 被拦下的点击仍要进事件流，否则流量在数据上只是凭空消失，看不到被拦掉的那部分。 */
    @Test
    void rateLimitedClickStillPublishesEvent() {
        when(routes.find("rl00002")).thenReturn(Optional.of(rc(0, null, null)));
        block(12);
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, resolver.resolve("rl00002", null).status());
        var cap = org.mockito.ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafka).send(cap.capture());
        String ev = String.valueOf(cap.getValue().value());
        assertTrue(ev.contains("\"risk_score\":25"), ev);
        // 判定依据的版本从被拦这一击也要带上
        assertTrue(ev.contains("\"feature_version\":\"ua-"), ev);
        // 被拦的点击没有跳转目标，也就没有 xy_click_id：留空串而不是现场生成一个，
        // 生成的 id 会让对账以为这一击到过落地页
        assertTrue(ev.contains("\"click_id\":\"\""), ev);
    }

    /** 链接级阈值必须原样传给频控（全局阈值对推给十万人的链接会误伤正常流量）。 */
    @Test
    void perLinkRateLimitReachesTheLimiter() {
        when(routes.find("rl00003")).thenReturn(Optional.of(rc(0, null, null, 5000)));
        resolver.resolve("rl00003", null);
        verify(rateLimiter).check(org.mockito.ArgumentMatchers.eq("rl00003"), any(),
                org.mockito.ArgumentMatchers.eq(5000));
    }

    /**
     * UA 分类要落进事件的 device_type 与 os。未识别记为 unknown 而不是空串：
     * 空串是这列没填，unknown 是填了但认不出。
     */
    @Test
    void clickEventCarriesUaClassification() {
        when(routes.find("ua00001")).thenReturn(Optional.of(rc(0, null, null)));
        MockHttpServletRequest wechatIphone = new MockHttpServletRequest();
        wechatIphone.addHeader("User-Agent", "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) MicroMessenger/8.0.40");
        resolver.resolve("ua00001", wechatIphone);

        when(routes.find("ua00002")).thenReturn(Optional.of(rc(0, null, null)));
        resolver.resolve("ua00002", null);

        var captor = org.mockito.ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafka, times(2)).send(captor.capture());
        String identified = String.valueOf(captor.getAllValues().get(0).value());
        assertTrue(identified.contains("\"device_type\":\"wechat\""), identified);
        assertTrue(identified.contains("\"os\":\"ios\""), identified);
        // 正常跳转的点击必须带对账键，值就是 Location 上的 xy_click_id
        assertTrue(identified.contains("\"click_id\":\"c"), identified);
        String noUa = String.valueOf(captor.getAllValues().get(1).value());
        assertTrue(noUa.contains("\"device_type\":\"unknown\""), noUa);
        assertTrue(noUa.contains("\"os\":\"unknown\""), noUa);
    }

    /** direct302 下即使快照里带着 app_scheme 规则也一律 302，绝不返回 200 中间页；活体链路验同一件事。 */
    @Test
    void directModeIgnoresRulesAndNeverRendersPage() {
        var withRules = new RouteConfig("https://mock.ticketsales.test/show/1", 1001, 1, null, null, 0, 1,
                "ch-9", "cm-9", null, null, List.of(new RouteRule(1, RouteRule.UA_CONTAINER, "eq", "wechat",
                RouteRule.T_APP_SCHEME, null, "xyapp://open/order", "https://mock.ticketsales.test/dl")));
        when(routes.find("rule0001")).thenReturn(Optional.of(withRules));
        MockHttpServletRequest wechatIphone = new MockHttpServletRequest();
        wechatIphone.addHeader("User-Agent", "Mozilla/5.0 (iPhone) MicroMessenger/8.0.40");

        var d = resolver.resolve("rule0001", wechatIphone);
        assertEquals(HttpStatus.FOUND, d.status());
        assertNull(d.htmlBody(), "direct302 形态不产出中间页");
        assertTrue(d.location().startsWith("https://mock.ticketsales.test/show/1?"), d.location());
    }
}
