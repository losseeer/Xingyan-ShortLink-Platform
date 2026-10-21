package com.xingyan.shortlink.consumer.stats;

import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * 看板查询的时间窗：左闭右开，粒度自动。
 *
 * <p>{@code from}/{@code to} 是重新格式化后的规范串（{@code yyyy-MM-dd HH:mm:ss}），不是调用方原样。
 * 这些串要拼进 ClickHouse SQL：先解析成时间对象再打回固定格式，杜绝向 SQL 注入任意字符串。
 *
 * <p>时钟口径：串里是点击侧的墙上时钟（应用容器 Asia/Shanghai）；ClickHouse 会话时区是 UTC，
 * {@code click_time} 存的就是该墙上时钟串，与 click_event 建表约定一致。
 *
 * @param granularity 分桶粒度，同时决定 ClickHouse 用哪个 toStartOfXxx
 */
public record StatsWindow(String from, String to, Granularity granularity, long spanSeconds) {

    public enum Granularity {
        MINUTE("minute", "toStartOfMinute"),
        HOUR("hour", "toStartOfHour"),
        DAY("day", "toStartOfDay");

        private final String key;
        private final String chFunction;

        Granularity(String key, String chFunction) {
            this.key = key;
            this.chFunction = chFunction;
        }

        public String key() {
            return key;
        }

        public String bucketFunction() {
            return chFunction;
        }

        /** 无法识别时返回 null，由调用方给 400，不在枚举内默认兜底。 */
        public static Granularity from(String raw) {
            if (raw == null || raw.isBlank()) {
                return null;
            }
            String v = raw.trim().toLowerCase(Locale.ROOT);
            for (Granularity g : values()) {
                if (g.key.equals(v)) {
                    return g;
                }
            }
            return null;
        }
    }

    /** 规范串之间比较用（如判断某分钟是否已关闭）。 */
    public static final DateTimeFormatter CANONICAL = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
}
