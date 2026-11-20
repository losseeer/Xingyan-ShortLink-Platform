package com.xingyan.shortlink.common.admission;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * origin_url / target_url 准入校验：强制 https、禁 userinfo、禁显式端口、禁 IP/localhost 字面量、
 * 域名白名单（精确域，或以 "." 开头的条目含其子域）。命中返回拒绝原因，通过返回 null。
 */
public final class UrlAdmissionChecker {

    private static final Pattern IPV4 = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");

    private final Set<String> allowedHosts;

    public UrlAdmissionChecker(Set<String> allowedHosts) {
        this.allowedHosts = allowedHosts.stream()
                .map(h -> h.toLowerCase(Locale.ROOT))
                .filter(h -> !h.isBlank())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /** @return null=通过；否则为拒绝原因 */
    public String check(String url) {
        if (url == null || url.isBlank()) {
            return "origin_url is required";
        }
        URI uri;
        try {
            uri = new URI(url.trim());
        } catch (URISyntaxException e) {
            return "origin_url is not a valid URI: " + e.getReason();
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"https".equals(scheme)) {
            return "scheme must be https";
        }
        if (uri.getUserInfo() != null) {
            return "userinfo in URL is forbidden";
        }
        // xy_click_id 是平台在跳转时生成、写入 ClickEvent 的对账键，属保留参数。
        // 若允许 origin_url 预置，跳转时 merger 会复用该值（见 AttributionParamMerger），
        // 外部即可注入固定 ID 污染对账；故在准入层一律拒绝。
        if (hasReservedClickId(uri.getRawQuery())) {
            return "xy_click_id is reserved and must not appear in origin_url";
        }
        if (uri.getPort() != -1) {
            return "explicit port is forbidden";
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (host.isEmpty()) {
            return "host is missing";
        }
        if (host.equals("localhost") || host.endsWith(".localhost") || IPV4.matcher(host).find() || host.startsWith("[")) {
            return "literal IP / localhost targets are forbidden";
        }
        if (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        if (matchesWhitelist(host)) {
            return null;
        }
        return "host not in admission whitelist: " + host;
    }

    private static boolean hasReservedClickId(String rawQuery) {
        if (rawQuery == null || rawQuery.isEmpty()) return false;
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            String key = eq < 0 ? pair : pair.substring(0, eq);
            if ("xy_click_id".equals(decode(key))) return true;
        }
        return false;
    }

    private static String decode(String s) {
        try {
            return java.net.URLDecoder.decode(s, java.nio.charset.StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return s;
        }
    }

    private boolean matchesWhitelist(String host) {
        for (String entry : allowedHosts) {
            if (entry.startsWith(".")) {
                if (host.equals(entry.substring(1)) || host.endsWith(entry)) {
                    return true;
                }
            } else if (host.equals(entry)) {
                return true;
            }
        }
        return false;
    }
}
