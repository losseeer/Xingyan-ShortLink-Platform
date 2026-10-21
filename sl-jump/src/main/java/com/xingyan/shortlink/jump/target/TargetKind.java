package com.xingyan.shortlink.jump.target;

import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/** 四类落地形态，取值与 {@code route_rule.target_type} 同一套串。 */
public enum TargetKind {

    /** 直接 302 到 H5（唯一不是中间页的那类）。 */
    H5("h5"),
    /** 中间页：JS 唤起 App，2.5s 内没有页面切换迹象就降级到兜底 H5。 */
    APP_SCHEME("app_scheme"),
    /** 中间页：服务端先取小程序链接再自动跳，取不到就展示引导。 */
    WX_URLLINK("wx_urllink"),
    /** 中间页：不自动跳，把落地地址做成按钮（需要先看清票种规则的场景）。 */
    INTERMEDIATE("intermediate");

    private static final Map<String, TargetKind> BY_KEY =
            Arrays.stream(values()).collect(Collectors.toMap(TargetKind::key, k -> k));

    private final String key;

    TargetKind(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }

    public boolean isPage() {
        return this != H5;
    }

    public static Optional<TargetKind> fromKey(String key) {
        return Optional.ofNullable(BY_KEY.get(key));
    }
}
