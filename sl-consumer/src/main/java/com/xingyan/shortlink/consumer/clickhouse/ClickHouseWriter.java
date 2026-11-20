package com.xingyan.shortlink.consumer.clickhouse;

import com.xingyan.shortlink.common.util.Strings;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xingyan.shortlink.common.event.ClickEvent;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * ClickHouse HTTP 接口写入（JSONEachRow，零额外驱动依赖）。
 * 幂等：ReplacingMergeTree ORDER BY (short_code, click_time, event_id) 消化 Kafka at-least-once 的重复投递。
 *
 * <p>批量语义：一批每行一条 JSONEachRow、单次 POST，服务端用 async_insert 把多个小插入合并成一个 part，
 * 避免每批各生成一个 part。
 *
 * <p>{@code wait_for_async_insert} 必须为 1：consumer 写入成功才提交 offset，
 * 若 POST 先返回、服务端后台再落盘，进程重启会让已提交 offset 的这段数据既不在 ClickHouse 也回不来。
 * 这里只优化 part 数量与合并开销，不改持久性语义。
 */
@Component
public class ClickHouseWriter {

    private static final Logger log = LoggerFactory.getLogger(ClickHouseWriter.class);
    private static final DateTimeFormatter CH_DT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper mapper = new ObjectMapper();
    private final String url;
    private final String insertUrl;
    private final String auth;
    private final String database;
    private final Duration postTimeout;
    private final Counter postsOk;
    private final Counter postsFailed;
    private final Counter rowsWritten;
    private final io.micrometer.core.instrument.Timer postTimer;

    /** 测试/运维用构造（不注册指标）。 */
    public ClickHouseWriter(String url, String user, String password, String database) {
        this(url, user, password, database, 10, "", new SimpleMeterRegistry());
    }

    @Autowired
    public ClickHouseWriter(@Value("${xsl.ch.url:http://localhost:8123/}") String url,
                            @Value("${xsl.ch.user:xsl_app}") String user,
                            @Value("${xsl.ch.password}") String password,
                            @Value("${xsl.ch.database:xsl}") String database,
                            @Value("${xsl.ch.post-timeout-seconds:10}") int postTimeoutSeconds,
                            @Value("${xsl.ch.insert-settings:async_insert=1&wait_for_async_insert=1&async_insert_busy_timeout_ms=200}")
                            String insertSettings,
                            MeterRegistry registry) {
        this.url = url;
        // URL 自带 query 时续接而不是丢弃：丢掉 insertSettings 等于同时关掉 async_insert 与
        // wait_for_async_insert，offset 会在服务端确认落盘之前提交。
        this.insertUrl = insertSettings.isBlank()
                ? url
                : url + (url.contains("?") ? (url.endsWith("?") || url.endsWith("&") ? "" : "&") : "?") + insertSettings;
        this.auth = "Basic " + java.util.Base64.getEncoder().encodeToString(
                (user + ":" + password).getBytes(StandardCharsets.UTF_8));
        this.database = database;
        this.postTimeout = Duration.ofSeconds(Math.max(postTimeoutSeconds, 1));
        this.postsOk = registry.counter("xsl_consumer_ch_posts_total", "result", "ok");
        this.postsFailed = registry.counter("xsl_consumer_ch_posts_total", "result", "fail");
        this.rowsWritten = registry.counter("xsl_consumer_ch_rows_total");
        this.postTimer = registry.timer("xsl_consumer_ch_post_seconds");
    }

    /** @return 本次 POST 写入的行数 */
    public int writeBatch(List<ClickEvent> events) throws IOException, InterruptedException {
        if (events.isEmpty()) return 0;
        StringBuilder body = new StringBuilder("INSERT INTO ").append(database)
                .append(".click_event FORMAT JSONEachRow ");
        for (ClickEvent e : events) {
            body.append(mapper.writeValueAsString(toRow(e))).append('\n');
        }
        long started = System.nanoTime();
        try {
            post(insertUrl, body.toString());
        } finally {
            postTimer.record(Duration.ofNanos(System.nanoTime() - started));
        }
        postsOk.increment();
        rowsWritten.increment(events.size());
        log.debug("[ch] 批量写入 {} 条（一次 POST）", events.size());
        return events.size();
    }

    /** 管理语句（ALTER DELETE 清理等，测试与运维用）。 */
    public void execute(String sql) throws IOException, InterruptedException {
        post(url, sql);
    }

    public long countByCode(String shortCode) throws IOException, InterruptedException {
        String sql = "SELECT count() FROM " + database + ".click_event FINAL WHERE short_code = '"
                + shortCode.replace("'", "") + "'";
        return Long.parseLong(scalar(sql));
    }

    /** 单值读（测试与运维用），与 countByCode 共用认证和超时路径。 */
    public String scalar(String sql) throws IOException, InterruptedException {
        return post(url, sql).trim();
    }

    /**
     * 多行读：JSONEachRow 逐行解析为列名 → 值的 Map 列表。
     * 传入的 SQL 不要自带 FORMAT，此处会追加，两处都写会产生重复 FORMAT。
     * 数值字段用 {@link #longOf} 取值。
     */
    public List<Map<String, Object>> rows(String sql) throws IOException, InterruptedException {
        String body = post(url, sql + " FORMAT JSONEachRow");
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (String line : body.split("\n")) {
            if (!line.isBlank()) {
                out.add(mapper.readValue(line, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {
                }));
            }
        }
        return out;
    }

    /** ClickHouse 默认把 UInt64 输出成 JSON 字符串（output_format_json_quote_64bit_integers 默认开启），
     * 普通整数是数字，两种形态都要能读，直接强转 Number 会失败。 */
    public static long longOf(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        return value == null ? 0L : Long.parseLong(value.toString().trim());
    }

    /** 配置里的库名，供调用方拼 SQL，避免业务代码重复硬编码。 */
    public String database() {
        return database;
    }

    private String post(String endpoint, String bodyStr) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(postTimeout)
                .header("Authorization", auth)
                .POST(HttpRequest.BodyPublishers.ofString(bodyStr, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> resp;
        try {
            resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        } catch (IOException | RuntimeException e) {
            postsFailed.increment();
            throw e;
        }
        if (resp.statusCode() != 200) {
            postsFailed.increment();
            throw new IOException("ClickHouse 查询失败 status=" + resp.statusCode() + " body=" + resp.body());
        }
        return resp.body();
    }

    private ObjectNode toRow(ClickEvent e) {
        ObjectNode n = mapper.createObjectNode();
        n.put("event_id", Strings.nullToEmpty(e.getEventId()));
        n.put("short_code", Strings.nullToEmpty(e.getShortCode()));
        n.put("click_id", Strings.nullToEmpty(e.getClickId()));
        n.put("click_time", CH_DT.format(Instant.ofEpochSecond(e.getClickTime())));
        n.put("ip_hash", Strings.nullToEmpty(e.getIpHash()));
        n.put("user_agent", Strings.nullToEmpty(e.getUserAgent()));
        n.put("referer", Strings.nullToEmpty(e.getReferer()));
        n.put("device_type", Strings.nullToEmpty(e.getDeviceType()));
        n.put("os", Strings.nullToEmpty(e.getOs()));
        n.put("province", Strings.nullToEmpty(e.getProvince()));
        n.put("city", Strings.nullToEmpty(e.getCity()));
        n.put("channel_id", Strings.nullToEmpty(e.getChannelId()));
        n.put("campaign_id", Strings.nullToEmpty(e.getCampaignId()));
        n.put("promoter_id", Strings.nullToEmpty(e.getPromoterId()));
        n.put("utm_params", Strings.nullToEmpty(e.getUtmParams()));
        n.put("risk_score", e.getRiskScore());
        n.put("is_bot", e.getIsBot());
        n.put("risk_flags", e.getRiskFlags());
        n.put("feature_version", Strings.nullToEmpty(e.getFeatureVersion()));
        n.put("tenant_id", e.getTenantId());
        return n;
    }

}
