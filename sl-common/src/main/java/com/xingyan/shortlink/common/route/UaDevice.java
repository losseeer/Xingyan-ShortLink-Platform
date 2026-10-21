package com.xingyan.shortlink.common.route;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 设备大类。
 *
 * <p>{@link #key()} 同时是 {@code click_event.os} 的取值与 {@code route_rule} 里 {@code device}
 * 条件的值，词汇表约束同 {@link UaContainer}。列名与语义有错位：容器落 {@code device_type}，
 * 设备落 {@code os}。
 */
public enum UaDevice {

    IOS("ios"),
    ANDROID("android"),
    DESKTOP("desktop"),
    UNKNOWN("unknown");

    private static final Map<String, UaDevice> BY_KEY =
            Arrays.stream(values()).collect(Collectors.toMap(d -> d.key, d -> d));

    private final String key;

    UaDevice(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }

    public static Optional<UaDevice> fromKey(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_KEY.get(raw.trim().toLowerCase(Locale.ROOT)));
    }

    public static boolean isKnown(String raw) {
        return fromKey(raw).filter(d -> d != UNKNOWN).isPresent();
    }
}
