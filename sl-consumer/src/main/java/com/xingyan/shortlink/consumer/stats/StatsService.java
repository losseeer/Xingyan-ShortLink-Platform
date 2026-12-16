package com.xingyan.shortlink.consumer.stats;

import com.xingyan.shortlink.consumer.clickhouse.ClickHouseWriter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 看板只读统计，全部读 click_event 明细 + FINAL，不读 click_stat_minute：
 * 聚合表没有"被频控拦下"这一档，而渠道视图必须有第三档。
 *
 * 入参在白名单内解析后重新格式化才进 SQL：ClickHouse 走 HTTP 拼文本，没有参数化可用。
 */
@Service
public class StatsService {

    /** 短码形态 1–32 位：下限 1 拒绝空串，上限 32 兼容历史/自定义码（实际生成的是 7 位）。 */
    private static final Pattern CODE = Pattern.compile("^[0-9a-zA-Z]{1,32}$");
    /** 活动/渠道/推广者 id：允许点、下划线、冒号、连字符。 */
    private static final Pattern ID = Pattern.compile("^[0-9a-zA-Z_.:-]{1,64}$");
    private static final Pattern TENANT = Pattern.compile("^[0-9]{1,19}$");

    private static final DateTimeFormatter CANONICAL = StatsWindow.CANONICAL;
    private static final List<DateTimeFormatter> TIME_FORMS = List.of(
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
            DateTimeFormatter.ISO_LOCAL_DATE_TIME,
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"));

    /**
     * 分类只读 risk_flags 的位与 is_bot，不读 risk_score：分数是多个来源叠加的量，
     * 拿它做区间判断会随规则分值静默换含义。
     *
     * 一条既被拦下又被判成 bot 的点击同时计入 blocked_pv 与 bot_pv。
     * 但配额耗尽（bit4）既不计入 valid_pv 也不计入 blocked_pv，故三者之和可能小于 pv。
     */
    // 掩码引用位契约常量；比较用 != 0 而非 = 1，位值调整后不会静默算错。
    // valid_pv 同时排除 bit0（频控拦住）与 bit4（配额耗尽拦住）：两者都是被拒，不是有效访问。
    private static final int RATE_OVER_BIT = com.xingyan.shortlink.common.risk.RiskRuleType.RATE_OVER.bit();
    private static final int QUOTA_BIT = com.xingyan.shortlink.common.risk.RiskContract.QUOTA_EXHAUSTED_BIT;

    private static final String AGG = "count() AS pv, uniqExact(ip_hash) AS uv, "
            + "countIf(is_bot = 0 AND bitAnd(risk_flags, " + RATE_OVER_BIT + " + " + QUOTA_BIT + ") = 0) AS valid_pv, "
            + "countIf(bitAnd(risk_flags, " + RATE_OVER_BIT + ") != 0) AS blocked_pv, countIf(is_bot = 1) AS bot_pv";

    private final ClickHouseWriter clickHouse;
    private final int defaultWindowHours;
    private final int maxWindowDays;

    public StatsService(ClickHouseWriter clickHouse,
                        @Value("${xsl.stats.default-window-hours:24}") int defaultWindowHours,
                        @Value("${xsl.stats.max-window-days:31}") int maxWindowDays) {
        this.clickHouse = clickHouse;
        this.defaultWindowHours = Math.max(1, defaultWindowHours);
        this.maxWindowDays = Math.max(1, maxWindowDays);
    }

    // ---------------------------------------------------------------- 窗口

    /**
     * 解析窗口：缺省最近 default-window-hours 小时，左闭右开；
     * 粒度不给就按区间长度自动（<=2h 分钟、<=7d 小时、更长天）。
     */
    public StatsWindow resolveWindow(String fromRaw, String toRaw, String granularityRaw) {
        LocalDateTime to = parseTime(toRaw, "to");
        if (to == null) {
            to = LocalDateTime.now();
        }
        LocalDateTime from = parseTime(fromRaw, "from");
        if (from == null) {
            from = to.minusHours(defaultWindowHours);
        }
        if (!from.isBefore(to)) {
            throw new StatsRequestException("from 必须早于 to（窗口左闭右开）");
        }
        Duration span = Duration.between(from, to);
        if (span.compareTo(Duration.ofDays(maxWindowDays)) > 0) {
            throw new StatsRequestException("窗口最长 " + maxWindowDays + " 天，当前 "
                    + span.toDays() + " 天 " + span.toHoursPart() + " 小时");
        }
        StatsWindow.Granularity g = StatsWindow.Granularity.from(granularityRaw);
        if (g == null && granularityRaw != null && !granularityRaw.isBlank()) {
            throw new StatsRequestException("granularity 只能是 minute|hour|day");
        }
        if (g == null) {
            g = span.compareTo(Duration.ofHours(2)) <= 0 ? StatsWindow.Granularity.MINUTE
                    : span.compareTo(Duration.ofDays(7)) <= 0 ? StatsWindow.Granularity.HOUR : StatsWindow.Granularity.DAY;
        }
        String f = from.format(CANONICAL);
        String t = to.format(CANONICAL);
        return new StatsWindow(f, t, g, span.getSeconds());
    }

    private static LocalDateTime parseTime(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String v = raw.trim();
        for (DateTimeFormatter fmt : TIME_FORMS) {
            try {
                return LocalDateTime.parse(v, fmt);
            } catch (DateTimeParseException ignored) {
                // 依次尝试多种格式，全失败才在循环结束后统一报错
            }
        }
        throw new StatsRequestException(field + " 时间格式不对（要 'YYYY-MM-DD HH:MM:SS' 或 ISO）");
    }

    // ---------------------------------------------------------------- 五条查询

    /** 单链接：汇总 + 时间序列。 */
    public Map<String, Object> linkStats(String rawCode, StatsWindow w) {
        long started = System.nanoTime();
        String code = require(rawCode, CODE, "short_code");
        String where = "short_code = '" + code + "' AND " + window(w);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("short_code", code);
        data.putAll(envelope(w));
        Map<String, Object> totals = totals(where);
        data.put("click_count", num(totals, "pv"));        // 兼容字段，语义等同 pv，不可换口径
        data.put("totals", totals);
        data.put("series", series(where, w));
        data.put("meta", meta(started));
        return data;
    }

    /** 租户的"有点击的短码"列表；origin_url、status、expire 在 MySQL，不在这里。 */
    public Map<String, Object> tenantLinks(long tenantId, StatsWindow w, int limit, int offset) {
        long started = System.nanoTime();
        String where = "tenant_id = " + tenantId + " AND " + window(w) + " AND short_code != ''";
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tenant_id", tenantId);
        data.putAll(envelope(w));
        data.put("totals", totals(where));
        List<Map<String, Object>> rows = rows("SELECT short_code, any(campaign_id) AS campaign_id, "
                + "any(channel_id) AS channel_id, any(promoter_id) AS promoter_id, " + AGG
                + ", max(click_time) AS last_click_time FROM " + table() + " FINAL WHERE " + where
                + " GROUP BY short_code ORDER BY pv DESC LIMIT " + limit + " OFFSET " + offset);
        List<Map<String, Object>> links = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("short_code", str(r, "short_code"));
            one.put("campaign_id", str(r, "campaign_id"));
            one.put("channel_id", str(r, "channel_id"));
            one.put("promoter_id", str(r, "promoter_id"));
            one.put("pv", num(r, "pv"));
            one.put("uv", num(r, "uv"));
            one.put("valid_pv", num(r, "valid_pv"));
            one.put("blocked_pv", num(r, "blocked_pv"));
            one.put("bot_pv", num(r, "bot_pv"));
            one.put("last_click_time", iso(str(r, "last_click_time")));
            links.add(one);
        }
        data.put("links", links);
        // 只给 returned/has_more：总数要多扫一遍窗口，翻页不需要它
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("limit", limit);
        page.put("offset", offset);
        page.put("returned", links.size());
        page.put("has_more", links.size() == limit);
        data.put("page", page);
        data.put("meta", meta(started));
        return data;
    }

    /** 租户的时间序列。与渠道分布不是同一条 GROUP BY 轴，所以是独立的一条接口。 */
    public Map<String, Object> tenantTimeseries(long tenantId, StatsWindow w) {
        long started = System.nanoTime();
        String where = "tenant_id = " + tenantId + " AND " + window(w);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tenant_id", tenantId);
        data.putAll(envelope(w));
        data.put("totals", totals(where));
        data.put("series", series(where, w));
        data.put("meta", meta(started));
        return data;
    }

    /** 渠道分布 + 容器分布。转化那一档不出。 */
    public Map<String, Object> tenantChannels(long tenantId, StatsWindow w) {
        long started = System.nanoTime();
        String where = "tenant_id = " + tenantId + " AND " + window(w);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tenant_id", tenantId);
        data.putAll(envelope(w));
        data.put("totals", totals(where));
        data.put("channels", dimension(where, "channel_id"));
        // uv 是 uniqExact，不能由分组值相加得出，所以容器维度单开一条查询
        List<Map<String, Object>> containers = new ArrayList<>();
        for (Map<String, Object> r : rows("SELECT device_type, count() AS pv, "
                + "countIf(bitAnd(risk_flags, " + RATE_OVER_BIT + ") != 0) AS blocked_pv FROM " + table() + " FINAL WHERE " + where
                + " GROUP BY device_type ORDER BY pv DESC")) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("device_type", str(r, "device_type"));
            one.put("pv", num(r, "pv"));
            one.put("blocked_pv", num(r, "blocked_pv"));
            containers.add(one);
        }
        data.put("containers", containers);
        data.put("conversion", notAvailable());
        data.put("meta", meta(started));
        return data;
    }

    /** 活动趋势：汇总 + 时间序列 + 该活动下的渠道分布。 */
    public Map<String, Object> campaignStats(String rawCampaignId, StatsWindow w) {
        long started = System.nanoTime();
        String campaignId = require(rawCampaignId, ID, "campaign_id");
        String where = "campaign_id = '" + campaignId + "' AND " + window(w);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("campaign_id", campaignId);
        data.putAll(envelope(w));
        data.put("totals", totals(where));
        data.put("series", series(where, w));
        data.put("channels", dimension(where, "channel_id"));
        data.put("conversion", notAvailable());
        data.put("meta", meta(started));
        return data;
    }

    // ---------------------------------------------------------------- 公共片段

    private String table() {
        return clickHouse.database() + ".click_event";
    }

    private String window(StatsWindow w) {
        return "click_time >= '" + w.from() + "' AND click_time < '" + w.to() + "'";
    }

    private Map<String, Object> envelope(StatsWindow w) {
        Map<String, Object> window = new LinkedHashMap<>();
        window.put("from", iso(w.from()));
        window.put("to", iso(w.to()));
        window.put("granularity", w.granularity().key());
        window.put("span_seconds", w.spanSeconds());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("window", window);
        out.put("source", "clickhouse:click_event FINAL");
        return out;
    }

    /** 本轮取数耗时，在返回前统计：外部脚本掐表量到的是含 HTTP 与序列化的总时长，两者都要留着才对得上。 */
    private static Map<String, Object> meta(long startedNanos) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("query_millis", (System.nanoTime() - startedNanos) / 1_000_000);
        return meta;
    }

    private Map<String, Object> totals(String where) {
        List<Map<String, Object>> rows = rows("SELECT " + AGG + ", min(click_time) AS first_click_time, "
                + "max(click_time) AS last_click_time FROM " + table() + " FINAL WHERE " + where);
        Map<String, Object> out = new LinkedHashMap<>();
        if (rows.isEmpty()) {
            out.put("pv", 0L);
            out.put("uv", 0L);
            out.put("valid_pv", 0L);
            out.put("blocked_pv", 0L);
            out.put("bot_pv", 0L);
            return out;
        }
        Map<String, Object> r = rows.get(0);
        out.put("pv", num(r, "pv"));
        out.put("uv", num(r, "uv"));
        out.put("valid_pv", num(r, "valid_pv"));
        out.put("blocked_pv", num(r, "blocked_pv"));
        out.put("bot_pv", num(r, "bot_pv"));
        out.put("first_click_time", iso(str(r, "first_click_time")));
        out.put("last_click_time", iso(str(r, "last_click_time")));
        return out;
    }

    private List<Map<String, Object>> series(String where, StatsWindow w) {
        String bucket = w.granularity().bucketFunction() + "(click_time)";
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows("SELECT " + bucket + " AS bucket, " + AGG + " FROM " + table()
                + " FINAL WHERE " + where + " GROUP BY bucket ORDER BY bucket")) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("bucket", iso(str(r, "bucket")));
            one.put("pv", num(r, "pv"));
            one.put("uv", num(r, "uv"));
            one.put("valid_pv", num(r, "valid_pv"));
            one.put("blocked_pv", num(r, "blocked_pv"));
            one.put("bot_pv", num(r, "bot_pv"));
            out.add(one);
        }
        return out;
    }

    private List<Map<String, Object>> dimension(String where, String column) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows("SELECT " + column + ", " + AGG + " FROM " + table()
                + " FINAL WHERE " + where + " GROUP BY " + column + " ORDER BY pv DESC")) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put(column, str(r, column));
            one.put("pv", num(r, "pv"));
            one.put("uv", num(r, "uv"));
            one.put("valid_pv", num(r, "valid_pv"));
            one.put("blocked_pv", num(r, "blocked_pv"));
            one.put("bot_pv", num(r, "bot_pv"));
            out.add(one);
        }
        return out;
    }

    private Map<String, Object> notAvailable() {
        Map<String, Object> conversion = new LinkedHashMap<>();
        conversion.put("available", false);
        conversion.put("reason", "ClickHouse 里没有订单数据（假订单在 MySQL xsl_mock.mock_order）；"
                + "跨源现读会让转化率随两个源的延迟自己变化，所以留空");
        return conversion;
    }

    private List<Map<String, Object>> rows(String sql) {
        try {
            return clickHouse.rows(sql);
        } catch (java.io.IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new StatsBackendException("ClickHouse 查询失败: " + e.getMessage(), e);
        }
    }

    // ---------------------------------------------------------------- 入参把关

    static long requireTenant(String raw) {
        if (raw == null || !TENANT.matcher(raw.trim()).matches()) {
            throw new StatsRequestException("tenant_id 必须是数字");
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw new StatsRequestException("tenant_id 超出范围（最大 9223372036854775807）");
        }
    }

    static int clamp(int value, int min, int max, String field) {
        if (value < min || value > max) {
            throw new StatsRequestException(field + " 必须在 " + min + "–" + max + " 之间");
        }
        return value;
    }

    private static String require(String raw, Pattern pattern, String field) {
        String v = raw == null ? "" : raw.trim();
        if (!pattern.matcher(v).matches()) {
            throw new StatsRequestException(field + " 不合法（只允许 " + pattern + "）");
        }
        return v;
    }

    private static String str(Map<String, Object> row, String key) {
        Object v = row.get(key);
        return v == null ? "" : v.toString();
    }

    private static long num(Map<String, Object> row, String key) {
        return ClickHouseWriter.longOf(row.get(key));
    }

    /** ClickHouse 回来的时间是空格形式，对外统一成 ISO。 */
    private static String iso(String raw) {
        if (raw == null || raw.isBlank() || raw.startsWith("1970")) {
            return null;
        }
        return raw.replace(' ', 'T');
    }
}
