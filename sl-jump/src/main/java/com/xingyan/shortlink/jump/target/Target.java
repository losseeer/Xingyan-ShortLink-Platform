package com.xingyan.shortlink.jump.target;

import java.util.Locale;
import java.util.Optional;

/**
 * 一级决策的产物（四类 target）。
 *
 * 只描述"去哪儿"，不描述"怎么回"：翻成 302 还是 200 中间页由 {@code JumpChain} 那层决定，
 * 决策本身可脱离 HTTP 形态单测。
 *
 * @param url         H5 落地地址（h5/intermediate/wx_urllink 用；取规则的 target_url 或兜底的 origin_url）
 * @param schemeUrl   app_scheme 的 {@code scheme://…}，原样下发、不拼归因
 * @param fallbackUrl app_scheme 唤不起时的 H5 兜底（已拼好归因）
 * @param path        wx_urllink 的小程序页面路径（mock provider 的输入）
 */
public record Target(TargetKind kind, String url, String schemeUrl, String fallbackUrl, String path) {

    public static Target h5(String url) {
        return new Target(TargetKind.H5, url, null, null, null);
    }

    /** 枚举里是 {@code h5/app_scheme/wx_urllink/intermediate}，快照里存的是同一套小写串。 */
    public static Optional<TargetKind> kindOf(String raw) {
        return raw == null ? Optional.empty() : TargetKind.fromKey(raw.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * 归因参数拼到哪条地址上，一次点击只拼一次。
     * app_scheme 的"落地"就是它的兜底 H5；scheme 本身不带归因。
     */
    public String landingForAttribution() {
        return kind == TargetKind.APP_SCHEME ? fallbackUrl : url;
    }
}
