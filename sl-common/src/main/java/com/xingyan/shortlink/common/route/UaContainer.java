package com.xingyan.shortlink.common.route;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 已知容器：本项目只区分有限的几个容器，不引第三方 UA 解析库。
 * 覆盖面有限，识别不出落 {@link #UNKNOWN}，由 default 规则兜底。
 *
 * <p>{@link #key()} 是三处共用的词汇表：{@code route_rule.condition_value}、
 * {@code click_event.device_type} 与 UA 特征表的 key，改取值必须三处同步。
 * key 用业务名（如 {@code wechat}），UA 串本身（{@code micromessenger}）只出现在特征表的 tokens 里。
 */
public enum UaContainer {

    WECHAT("wechat"),
    DOUYIN("douyin"),
    QQ("qq"),
    WEIBO("weibo"),
    ALIPAY("alipay"),
    UNKNOWN("unknown");

    private static final Map<String, UaContainer> BY_KEY =
            Arrays.stream(values()).collect(Collectors.toMap(c -> c.key, c -> c));

    private final String key;

    UaContainer(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }

    public static Optional<UaContainer> fromKey(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_KEY.get(raw.trim().toLowerCase(Locale.ROOT)));
    }

    public static boolean isKnown(String raw) {
        return fromKey(raw).filter(c -> c != UNKNOWN).isPresent();
    }
}
