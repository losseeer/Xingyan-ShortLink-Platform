package com.xingyan.shortlink.jump;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingyan.shortlink.common.id.SnowflakeIdGenerator;
import com.xingyan.shortlink.common.route.RouteConfig;
import com.xingyan.shortlink.common.route.RouteRule;
import com.xingyan.shortlink.common.route.UaClassifier;
import com.xingyan.shortlink.jump.ua.UaFeatureSource;
import com.xingyan.shortlink.jump.event.ClickEventProducer;
import com.xingyan.shortlink.jump.risk.RateLimiter;
import com.xingyan.shortlink.jump.risk.RiskService;
import com.xingyan.shortlink.jump.route.RouteRepository;
import com.xingyan.shortlink.jump.target.Target;
import com.xingyan.shortlink.jump.target.TargetKind;
import com.xingyan.shortlink.jump.target.UrlLinkProvider;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 一级决策（{@code xsl.jump.mode=dynamic}，默认）：按 {@code route_json.rules} 的 priority 升序取首条命中，
 * 全不命中则落 {@code origin_url}。
 *
 * 判定口径：{@code ua_container}/{@code device} 比 {@link UaClassifier} 出的 key，与事件里的
 * {@code device_type/os} 同一套串；{@code geo_province} 无地理库时恒不匹配；
 * {@code time_window} 判日期区间含首尾、以服务端时钟为准；{@code default} 恒真；未知维度一律不匹配。
 */
@Service
@ConditionalOnProperty(name = "xsl.jump.mode", havingValue = "dynamic", matchIfMissing = true)
public class DynamicRouteResolver extends JumpChain {

    private final Clock clock;

    @Autowired
    public DynamicRouteResolver(RouteRepository routes,
                                AccessCounter accessCounter,
                                RateLimiter rateLimiter,
                                ClickEventProducer clickEvents,
                                SnowflakeIdGenerator idGenerator,
                                ObjectMapper mapper,
                                MeterRegistry registry,
                                UaFeatureSource features,
                                UrlLinkProvider urlLinkProvider,
                                RiskService risk,
                                @Value("${xsl.jump.ip-salt:local-dev-salt}") String ipSalt) {
        this(routes, accessCounter, rateLimiter, clickEvents, idGenerator, mapper, registry,
                features, urlLinkProvider, risk, ipSalt, Clock.systemDefaultZone());
    }

    /** 注入固定 Clock 供测试：time_window 的边界判定不能依赖当天日期。 */
    DynamicRouteResolver(RouteRepository routes,
                         AccessCounter accessCounter,
                         RateLimiter rateLimiter,
                         ClickEventProducer clickEvents,
                         SnowflakeIdGenerator idGenerator,
                         ObjectMapper mapper,
                         MeterRegistry registry,
                         UaFeatureSource features,
                         UrlLinkProvider urlLinkProvider,
                         RiskService risk,
                         String ipSalt,
                         Clock clock) {
        super(routes, accessCounter, rateLimiter, clickEvents, idGenerator, mapper, registry,
                features, urlLinkProvider, risk, ipSalt);
        this.clock = clock;
    }

    @Override
    protected Target chooseTarget(RouteConfig rc, UaClassifier.Profile profile) {
        List<RouteRule> rules = rc.rulesOrEmpty();
        // 生效顺序由 priority 决定，快照里的数组顺序不保证：
        // 顺序错了不会报错，只会让某条规则永远轮不到、另一条提前生效。
        // default（unconditional）恒真，必须最后匹配：管理面只校验它的唯一性、不保证它的 priority 最大，
        // 若配了较小 priority 就会抢在条件规则前面，让整套 UA/设备/时间窗路由静默失效且无告警。
        // 这里在数据面把无条件规则强制排到末位，作为配置错误的兜底——无论快照怎么排都先条件后默认。
        if (rules.size() > 1) {
            rules = rules.stream()
                    .sorted(java.util.Comparator
                            .comparingInt((RouteRule r) -> r.unconditional() ? Integer.MAX_VALUE : r.priority())
                            .thenComparingInt(RouteRule::priority))
                    .toList();
        }
        for (RouteRule rule : rules) {
            if (!matches(rule, profile)) {
                continue;
            }
            Optional<Target> target = compile(rule);
            if (target.isPresent()) {
                return target.get();
            }
            // 命中但目标残缺：跳过这条继续找，而不是返回跳向空地址的响应
            counter("xsl_jump_route_rule_unusable_total", "type", nullToEmpty(rule.targetType()));
        }
        return Target.h5(rc.originUrl());
    }

    private boolean matches(RouteRule rule, UaClassifier.Profile profile) {
        return switch (nullToEmpty(rule.conditionType())) {
            case RouteRule.UA_CONTAINER -> valueMatches(rule, profile.container().key());
            case RouteRule.DEVICE -> valueMatches(rule, profile.device().key());
            case RouteRule.GEO_PROVINCE -> false;
            case RouteRule.TIME_WINDOW -> timeWindowMatches(rule);
            case RouteRule.DEFAULT -> true;
            default -> false;
        };
    }

    private static boolean valueMatches(RouteRule rule, String actual) {
        String value = nullToEmpty(rule.conditionValue()).toLowerCase(Locale.ROOT);
        return switch (nullToEmpty(rule.conditionOp())) {
            case "eq" -> actual.equals(value.trim());
            case "in" -> {
                for (String one : value.split(",")) {
                    if (one.trim().equals(actual)) {
                        yield true;
                    }
                }
                yield false;
            }
            default -> false;
        };
    }

    private boolean timeWindowMatches(RouteRule rule) {
        String[] bounds = splitRange(rule.conditionValue());
        if (bounds == null) {
            counter("xsl_jump_route_rule_unusable_total", "type", "time_window_format");
            return false;
        }
        try {
            LocalDate today = LocalDate.now(clock);
            return !today.isBefore(LocalDate.parse(bounds[0])) && !today.isAfter(LocalDate.parse(bounds[1]));
        } catch (RuntimeException e) {
            counter("xsl_jump_route_rule_unusable_total", "type", "time_window_format");
            return false;
        }
    }

    /** 值形如 {@code ["2026-09-20","2026-09-30"]}，时间区间塞在通用三元组的值里，不单独加列。 */
    private static String[] splitRange(String raw) {
        String trimmed = nullToEmpty(raw).trim();
        if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) {
            return null;
        }
        String[] parts = trimmed.substring(1, trimmed.length() - 1).split(",");
        if (parts.length != 2) {
            return null;
        }
        return new String[]{clean(parts[0]), clean(parts[1])};
    }

    private static String clean(String s) {
        return s.trim().replace("\"", "");
    }

    /**
     * 规则 → 目标。快照里的形状不完全可信，这里仍要逐字段判空：
     * 判不过返回 empty，由调用方跳过这条规则。
     */
    private static Optional<Target> compile(RouteRule rule) {
        Optional<TargetKind> kind = Target.kindOf(rule.targetType());
        if (kind.isEmpty()) {
            return Optional.empty();
        }
        String url = trimToNull(rule.targetUrl());
        String scheme = trimToNull(rule.schemeUrl());
        String fallback = trimToNull(rule.fallbackUrl());
        return switch (kind.get()) {
            case H5 -> url == null ? Optional.empty() : Optional.of(Target.h5(url));
            case INTERMEDIATE -> url == null ? Optional.empty()
                    : Optional.of(new Target(TargetKind.INTERMEDIATE, url, null, null, null));
            case APP_SCHEME -> scheme == null || fallback == null ? Optional.empty()
                    : Optional.of(new Target(TargetKind.APP_SCHEME, null, scheme, fallback, null));
            // wx_urllink：scheme_url 位存小程序 path，target_url 是取不到链接时的引导页
            case WX_URLLINK -> url == null || scheme == null ? Optional.empty()
                    : Optional.of(new Target(TargetKind.WX_URLLINK, url, null, null, scheme));
        };
    }

    private static String trimToNull(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        return s.trim();
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
