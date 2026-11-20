package com.xingyan.shortlink.jump;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingyan.shortlink.common.attribution.AttributionParamMerger;
import com.xingyan.shortlink.common.event.ClickEvent;
import com.xingyan.shortlink.common.id.SnowflakeIdGenerator;
import com.xingyan.shortlink.common.risk.RiskContract;
import com.xingyan.shortlink.common.route.RouteConfig;
import com.xingyan.shortlink.common.route.UaClassifier;
import com.xingyan.shortlink.jump.ua.UaFeatureSource;
import com.xingyan.shortlink.jump.event.ClickEventProducer;
import com.xingyan.shortlink.jump.risk.ClientIdentity;
import com.xingyan.shortlink.jump.risk.RateLimiter;
import com.xingyan.shortlink.jump.risk.RiskScorer;
import com.xingyan.shortlink.jump.risk.RiskService;
import com.xingyan.shortlink.jump.route.RouteRepository;
import com.xingyan.shortlink.jump.target.IntermediatePage;
import com.xingyan.shortlink.jump.target.Target;
import com.xingyan.shortlink.jump.target.TargetKind;
import com.xingyan.shortlink.jump.target.UrlLinkProvider;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 跳转决策链：路由 → status/expire → UA 分类 → 频控 → access_limit 扣减 → 一级决策
 * → 归因拼接 → ClickEvent → 响应形态映射（与实际 resolve() 顺序一致）。
 *
 * 两个子类（{@link Direct302Resolver} / {@link DynamicRouteResolver}）由 {@code xsl.jump.mode}
 * 条件装配选一个，共用这一条链路：频控排在配额之前、被拦仍发事件、冷重建按快照播种这些口径
 * 只有一份实现，复制成两份就是埋一份会漂移的副本。
 *
 * 归因拼接只做一次：主落地地址拼上白名单参数与 {@code xy_click_id}，中间页里的其它 H5 引用
 * 一律复用这条已拼好的串，所以一次点击只有一个 click_id。{@code app_scheme} 的 scheme 不拼。
 */
abstract class JumpChain implements JumpResolver {

    private static final Logger log = LoggerFactory.getLogger(JumpChain.class);

    private final RouteRepository routes;
    private final AccessCounter accessCounter;
    private final RateLimiter rateLimiter;
    private final ClickEventProducer clickEvents;
    private final SnowflakeIdGenerator idGenerator;
    private final ObjectMapper mapper;
    private final MeterRegistry registry;
    private final UaFeatureSource features;
    private final UrlLinkProvider urlLinkProvider;
    private final RiskService risk;
    private final String ipSalt;

    protected JumpChain(RouteRepository routes,
                        AccessCounter accessCounter,
                        RateLimiter rateLimiter,
                        ClickEventProducer clickEvents,
                        SnowflakeIdGenerator idGenerator,
                        ObjectMapper mapper,
                        MeterRegistry registry,
                        UaFeatureSource features,
                        UrlLinkProvider urlLinkProvider,
                        RiskService risk,
                        String ipSalt) {
        this.routes = routes;
        this.accessCounter = accessCounter;
        this.rateLimiter = rateLimiter;
        this.clickEvents = clickEvents;
        this.idGenerator = idGenerator;
        this.mapper = mapper;
        this.registry = registry;
        this.features = features;
        this.urlLinkProvider = urlLinkProvider;
        this.risk = risk;
        this.ipSalt = ipSalt;
    }

    /** 唯一的变化点：这次点击去哪儿。返回的 Target 只描述目标，不描述响应形态。 */
    protected abstract Target chooseTarget(RouteConfig rc, UaClassifier.Profile profile);

    @Override
    public final JumpDecision resolve(String code, HttpServletRequest request) {
        Optional<RouteConfig> route = routes.find(code);
        if (route.isEmpty()) {
            return count(JumpDecision.of(HttpStatus.NOT_FOUND, "短链不存在或已删除"));
        }
        RouteConfig rc = route.get();
        if (rc.status() != 0) {
            return count(JumpDecision.of(HttpStatus.FORBIDDEN, "短链已停用或被封禁"));
        }
        if (rc.expireTime() != null && LocalDateTime.now().isAfter(rc.expireTime())) {
            return count(JumpDecision.of(HttpStatus.GONE, "短链已过期"));
        }

        String ip = ClientIdentity.ip(request);
        String ipHash = ClientIdentity.hash(ipSalt, ip);
        String userAgent = header(request, "User-Agent");
        // UA 分类与特征表快照各取一次，之后传给分支和事件：跳转路径是被测出的瓶颈，不该重复扫；
        // 判定用的表和写进 feature_version 的版本必须是同一份
        UaClassifier ua = features.classifier();
        UaClassifier.Profile profile = ua.classify(userAgent);
        RateLimiter.Decision limited = rateLimiter.check(code, ipHash, rc.rateLimitPerMinute());
        if (!limited.allowed()) {
            // 被拦的点击没有跳转目标，也就没有 URL 上的 xy_click_id。click_id 留空串而不是造一个：
            // "查不到订单"和"这一击没落到落地页"必须是两件事
            publish(buildEvent(code, rc, "", Long.toHexString(idGenerator.nextId()), ipHash, request, profile,
                    ua.fingerprint(), risk.evaluate(userAgent, header(request, "Referer"), ip, true)));
            return count(JumpDecision.rateLimited("访问过于频繁，请稍后再试", limited.retryAfterSeconds()));
        }

        if (rc.accessLimit() != null && !accessCounter.tryConsume(code, rc.accessLimit())) {
            // 配额耗尽与频控拦下一样是"一次真实发生的点击"，必须进事件流，否则这类流量在数据上凭空消失。
            // 但它不是被频控拦下（bit0），不污染 blocked_pv 口径：用独立的 bit4 标事实，click_id 同样留空
            // （没有跳转目标就没有 URL 上的对账键）。评分仍照常做，只是 rateLimited=false。
            ClickEvent denied = buildEvent(code, rc, "", Long.toHexString(idGenerator.nextId()), ipHash, request,
                    profile, ua.fingerprint(), risk.evaluate(userAgent, header(request, "Referer"), ip, false));
            denied.setRiskFlags(denied.getRiskFlags() | RiskContract.QUOTA_EXHAUSTED_BIT);
            publish(denied);
            return count(JumpDecision.of(HttpStatus.GONE, "短链访问次数已达上限"));
        }

        Target target = chooseTarget(rc, profile);
        Map<String, String> attrs = attribution(rc, request);
        AttributionParamMerger.Result merged =
                AttributionParamMerger.merge(target.landingForAttribution(), attrs, idGenerator);
        String urlLink = target.kind() == TargetKind.WX_URLLINK
                ? urlLinkProvider.create(target.path(), merged.url()) : null;
        // 评分在目标全部决定完之后才做，结果只进事件、不进响应：仅作标记，不参与跳转拦截决策
        publish(buildEvent(code, rc, merged.clickId(), merged.traceId(), ipHash, request, profile,
                ua.fingerprint(), risk.evaluate(userAgent, header(request, "Referer"), ip, false)));
        return count(deliver(target, merged.url(), urlLink));
    }

    /** 目标 → 响应形态。h5 走 302，其余三类都是 200 中间页（controller 会给它们加 no-store）。 */
    private JumpDecision deliver(Target target, String landing, String urlLink) {
        registry.counter("xsl_jump_route_target_total", "kind", target.kind().key()).increment();
        if (target.kind() == TargetKind.H5) {
            return JumpDecision.redirect(landing);
        }
        return JumpDecision.page(IntermediatePage.render(target, landing, target.schemeUrl(), urlLink));
    }

    /** 白名单归因参数：channel/campaign/promoter 取自路由，utm_* 从短链请求 query 透传。 */
    private static Map<String, String> attribution(RouteConfig rc, HttpServletRequest request) {
        Map<String, String> attrs = new LinkedHashMap<>();
        putIfPresent(attrs, "channel_id", rc.channelId());
        putIfPresent(attrs, "campaign_id", rc.campaignId());
        putIfPresent(attrs, "promoter_id", rc.promoterId());
        if (request != null) {
            request.getParameterMap().forEach((k, v) -> {
                if (k.startsWith("utm_") && v != null && v.length > 0 && !v[0].isBlank()) {
                    attrs.put(k, v[0]);
                }
            });
        }
        return attrs;
    }

    private void publish(ClickEvent event) {
        try {
            clickEvents.publish(event);
        } catch (Exception e) {
            // 事件发布失败不能被吞掉：302 照常返回但点击永久丢失，调用方与运维都无感知。
            // 通常 Producer 内部已吞异常转 WAL 不会走到这里；真到这里说明连兜底都失败，必须留堆栈。
            registry.counter("xsl_jump_clickevent_total", "result", "build_error").increment();
            log.error("[jump] ClickEvent 发布失败 code={} clickId={} eventId={}",
                    event.getShortCode(), event.getClickId(), event.getEventId(), e);
        }
    }

    private ClickEvent buildEvent(String code, RouteConfig rc, String clickId, String traceId, String ipHash,
                                  HttpServletRequest request, UaClassifier.Profile profile, String uaVersion,
                                  RiskScorer.Outcome outcome) {
        ClickEvent ev = new ClickEvent();
        ev.setEventId(UUID.randomUUID().toString());
        ev.setShortCode(code);
        ev.setClickId(clickId);
        ev.setClickTime(System.currentTimeMillis() / 1000);
        ev.setIpHash(ipHash);
        ev.setUserAgent(header(request, "User-Agent"));
        ev.setReferer(header(request, "Referer"));
        // device_type 落容器、os 落设备大类，词汇表与 route 条件值同源。
        // 认不出写 unknown 而不是空串：空串是"这列没填"，unknown 是"填了但认不出"；
        // 至于没带 UA 还是带了没匹配上，看 user_agent 是否为空
        ev.setDeviceType(profile.container().key());
        ev.setOs(profile.device().key());
        ev.setProvince("");
        ev.setCity("");
        ev.setChannelId(nullToEmpty(rc.channelId()));
        ev.setCampaignId(nullToEmpty(rc.campaignId()));
        ev.setPromoterId(nullToEmpty(rc.promoterId()));
        ev.setTraceId(traceId);
        ev.setUtmParams(utmParams(request));
        ev.setRiskScore(outcome.score());
        // risk_flags 是事实位、risk_score 只是加总，下游分类一律读位
        ev.setRiskFlags(outcome.flags());
        ev.setIsBot(outcome.bot() ? 1 : 0);
        // feature_version 带特征表与规则快照两段版本，否则"改过规则"在数据上和没改一样
        ev.setFeatureVersion("ua-" + uaVersion + "+rs-" + outcome.snapshotVersion());
        ev.setTenantId(rc.tenantId());
        return ev;
    }

    private String utmParams(HttpServletRequest request) {
        Map<String, String> utm = new LinkedHashMap<>();
        if (request != null) {
            request.getParameterMap().forEach((k, v) -> {
                if (k.startsWith("utm_") && v != null && v.length > 0 && !v[0].isBlank()) {
                    utm.put(k, v[0]);
                }
            });
        }
        try {
            return mapper.writeValueAsString(utm);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static void putIfPresent(Map<String, String> m, String key, String value) {
        if (value != null && !value.isBlank()) m.put(key, value);
    }

    private static String header(HttpServletRequest r, String name) {
        if (r == null) {
            return "";
        }
        String v = r.getHeader(name);
        return v == null ? "" : v;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private JumpDecision count(JumpDecision decision) {
        registry.counter("xsl_jump_requests_total", "outcome", decision.status().name().toLowerCase()).increment();
        return decision;
    }

    /** 子类埋点用：只有子类看得见的情况（比如规则命中但目标残缺）。 */
    protected final void counter(String name, String tag, String value) {
        registry.counter(name, tag, value).increment();
    }
}
