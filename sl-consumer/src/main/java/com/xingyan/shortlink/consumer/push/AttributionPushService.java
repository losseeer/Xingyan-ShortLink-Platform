package com.xingyan.shortlink.consumer.push;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingyan.shortlink.common.attribution.AttributionBatchCodec;
import com.xingyan.shortlink.common.attribution.AttributionStat;
import com.xingyan.shortlink.common.security.HmacSigner;
import com.xingyan.shortlink.consumer.clickhouse.ClickHouseWriter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * 归因回传：把分钟桶的点击事实推给宣发数据平台（本机是 sl-mock 等价实现）。
 *
 * 取明细表 {@code click_event FINAL} 而不是聚合表：聚合表没有 valid_pv，且靠 async_insert 后台合并，
 * part 未合并时读它本身带重复/缺失风险，而推给外部平台的必须是能当对账基准的那份数。
 * 代价是每轮扫一遍窗口明细，{@code queryMillis} 就是量这个代价的。
 *
 * batch_id 由内容决定（{@link AttributionBatchCodec#batchId}）：同一分钟的数会因迟到而变全，
 * 纯窗口 id 会把更全的那一版当重复丢掉。
 *
 * 不重试、不维护水位：失败就等下一轮，回看窗口内同批内容算出同一个 id，由接收端幂等吸收。
 * 因此这里没有需要持久化的游标，代价是迟到超过回看窗口的点击不进回传。
 */
@Component
public class AttributionPushService {

    private static final Logger log = LoggerFactory.getLogger(AttributionPushService.class);
    private static final DateTimeFormatter CH_TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public record Summary(int tenants, int items, int sent, int duplicated, int rejected, int skipped, int errors,
                          long queryMillis, String windowFrom, String windowTo) {
    }

    private final ClickHouseWriter clickHouse;
    private final ObjectMapper mapper;
    private final MeterRegistry registry;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    private final boolean enabled;
    private final int lookbackMinutes;
    private final String endpoint;
    private final String apiKey;
    private final long pushTenantId;
    private final Duration timeout;

    public AttributionPushService(ClickHouseWriter clickHouse,
                                  ObjectMapper mapper,
                                  MeterRegistry registry,
                                  @Value("${xsl.push.enabled:true}") boolean enabled,
                                  @Value("${xsl.push.interval-ms:300000}") int intervalMs,
                                  @Value("${xsl.push.lookback-minutes:6}") int lookbackMinutes,
                                  @Value("${xsl.push.endpoint:}") String endpoint,
                                  @Value("${xsl.push.api-key:}") String apiKey,
                                  @Value("${xsl.push.tenant-id:1001}") long tenantId,
                                  @Value("${xsl.push.timeout-ms:5000}") int timeoutMs) {
        this.clickHouse = clickHouse;
        this.mapper = mapper;
        this.registry = registry;
        this.enabled = enabled;
        this.lookbackMinutes = effectiveLookback(intervalMs, lookbackMinutes);
        if (this.lookbackMinutes != Math.max(1, Math.min(lookbackMinutes, 60))) {
            log.warn("[push] 回看下限生效：配置 xsl.push.lookback-minutes={} 撑不住 interval={}ms，按 {} 分钟回看。"
                            + "窗口是 [截断now-回看, 截断now) 而轮次每 {} 分钟跑一次，回看短于间隔就每轮之间有分钟"
                            + "永远不进任何窗口——那种缺口在日志和对账里都长得像「没人点的分钟」",
                    lookbackMinutes, intervalMs, this.lookbackMinutes, Math.round(intervalMs / 60000.0));
        }
        this.endpoint = endpoint == null ? "" : endpoint.trim();
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.pushTenantId = tenantId;
        this.timeout = Duration.ofMillis(Math.max(timeoutMs, 500));
    }

    /**
     * 回看窗口下限：至少「间隔分钟 + 1」，让相邻两轮首尾相接。
     *
     * {@code +1} 那一分钟不是凑数：{@code fixedDelay} 是"上一轮跑完再等 interval"，真实轮距是
     * interval + 取数耗时，少这一分钟，慢的那一轮会漏掉边界上的分钟。上限仍是 60；
     * interval ≥ 59 分钟时这个下限压不进回看窗口，那属于配置本身要改。
     */
    static int effectiveLookback(int intervalMs, int configured) {
        int intervalMinutes = Math.max(1, (int) Math.ceil(Math.max(intervalMs, 1) / 60000.0));
        return Math.max(1, Math.min(Math.max(configured, intervalMinutes + 1), 60));
    }

    /** 定时与手动触发（{@code POST /internal/attribution/push}）共用这一份逻辑。 */
    @Scheduled(fixedDelayString = "${xsl.push.interval-ms:300000}",
               initialDelayString = "${xsl.push.initial-delay-ms:30000}")
    public void scheduled() {
        if (!enabled) {
            return;
        }
        Summary s = pushOnce();
        if (s.items() > 0 || s.errors() > 0) {
            log.info("[push] 窗口 [{}, {}) tenants={} items={} 新收={} 重复={} 拒收={} 跳过={} 失败={} 取数={}ms",
                    s.windowFrom(), s.windowTo(), s.tenants(), s.items(),
                    s.sent(), s.duplicated(), s.rejected(), s.skipped(), s.errors(), s.queryMillis());
        }
    }

    public Summary pushOnce() {
        // 只推已经关闭的分钟：now 那一分钟还没写完，推它会得到一个必然偏小的数
        LocalDateTime to = LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES);
        LocalDateTime from = to.minusMinutes(lookbackMinutes);
        Map<Long, List<AttributionStat>> byTenant;
        long started = System.nanoTime();
        try {
            byTenant = aggregate(from, to);
        } catch (Exception e) {
            log.error("[push] 取数失败，窗口 [{}, {}) 本轮放弃（下一轮窗口右移：仍落在回看范围内的分钟由按桶覆盖补投，"
                    + "跌出范围的不会补）: {}", from, to, e.toString());
            count("error", 1);
            return new Summary(0, 0, 0, 0, 0, 0, 1, 0, from.toString(), to.toString());
        }
        long queryMillis = Duration.ofNanos(System.nanoTime() - started).toMillis();

        int sent = 0;
        int duplicated = 0;
        int rejected = 0;
        int skipped = 0;
        int errors = 0;
        int items = 0;
        for (Map.Entry<Long, List<AttributionStat>> e : byTenant.entrySet()) {
            items += e.getValue().size();
            switch (deliver(from, to, e.getKey(), e.getValue())) {
                case SENT -> sent++;
                case DUPLICATED -> duplicated++;
                case REJECTED -> rejected++;
                case SKIPPED -> skipped++;
                case ERROR -> errors++;
            }
        }
        registry.counter("xsl_push_items_total").increment(items);
        registry.timer("xsl_push_seconds").record(Duration.ofNanos(System.nanoTime() - started));
        return new Summary(byTenant.size(), items, sent, duplicated, rejected, skipped, errors,
                queryMillis, from.toString(), to.toString());
    }

    /**
     * SENT/DUPLICATED/REJECTED 说的是对端怎么回，SKIPPED 是本机决定不推，ERROR 是没送到。
     * 混在一起会让开发库里那些不在推送身份内的租户每轮冒出一个"对端拒收"的假信号。
     */
    private enum Result {SENT, DUPLICATED, REJECTED, SKIPPED, ERROR}

    private Result deliver(LocalDateTime from, LocalDateTime to, long tenant, List<AttributionStat> stats) {
        if (endpoint.isBlank() || apiKey.isBlank()) {
            log.warn("[push] 没配 xsl.push.endpoint / api-key，回传未启用（本轮 tenant={} 未投递）", tenant);
            return Result.ERROR;
        }
        if (tenant != pushTenantId) {
            // 本部署只配一把 key、一个租户；越界的批次宁可不推，也不带一个对端无法对齐身份的租户号出去
            log.info("[push] 租户 {} 不在本部署的推送身份内（只推 {}），这一批跳过 items={}",
                    tenant, pushTenantId, stats.size());
            count("skipped", 1);
            return Result.SKIPPED;
        }
        String batchId = AttributionBatchCodec.batchId(tenant, from, to, stats);
        String checksum = AttributionBatchCodec.checksum(stats);
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("batch_id", batchId);
        envelope.put("tenant_id", tenant);
        envelope.put("from", from);
        envelope.put("to", to);
        envelope.put("checksum", checksum);
        envelope.put("items", stats);
        byte[] body;
        try {
            // body 只生成一次：签名要覆盖发出去的那串字节
            body = mapper.writeValueAsBytes(envelope);
        } catch (Exception e) {
            log.error("[push] batch 序列化失败 tenant={}: {}", tenant, e.toString(), e);
            count("error", 1);
            return Result.ERROR;
        }
        long ts = System.currentTimeMillis();
        String nonce = UUID.randomUUID().toString();
        String path = URI.create(endpoint).getPath();
        String signature = HmacSigner.sign(apiKey,
                HmacSigner.canonical("POST", path, ts, nonce, body));
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .header(HmacSigner.HEADER_API_KEY, apiKey)
                    .header(HmacSigner.HEADER_TIMESTAMP, String.valueOf(ts))
                    .header(HmacSigner.HEADER_NONCE, nonce)
                    .header(HmacSigner.HEADER_SIGNATURE, signature)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            int status = resp.statusCode();
            if (status == 200) {
                boolean dup;
                try {
                    dup = mapper.readTree(resp.body()).path("data").path("duplicated").asBoolean(false);
                } catch (Exception unparsable) {
                    // 2xx 却读不出 duplicated 位：计 error。默认当"新收"会让幂等吸收在台账里隐身；
                    // 响应体不是 JSON 或信封里没有 data.duplicated 时走到这里。
                    count("error", 1);
                    return Result.ERROR;
                }
                count(dup ? "duplicated" : "sent", 1);
                log.debug("[push] 投递成功 batch_id={} duplicated={}", batchId, dup);
                return dup ? Result.DUPLICATED : Result.SENT;
            }
            if (status == 400 || status == 401 || status == 403) {
                // 对端明确说这批有问题（校验和、签名、租户身份）：重投同一批内容不会有不同结果，
                // 所以照计 rejected，让它在指标上露头
                count("rejected", 1);
                log.warn("[push] 对端拒收 batch_id={} status={} body={}", batchId, status, brief(resp.body()));
                return Result.REJECTED;
            }
            count("error", 1);
            log.warn("[push] 投递失败 batch_id={} status={} body={}", batchId, status, brief(resp.body()));
            return Result.ERROR;
        } catch (Exception e) {
            count("error", 1);
            log.warn("[push] 投递异常 batch_id={}: {}", batchId, e.toString(), e);
            return Result.ERROR;
        }
    }

    /** 窗口内按 (tenant, campaign, channel, minute) 聚合；空活动的点击不进回传（宣发平台按活动归因）。 */
    private Map<Long, List<AttributionStat>> aggregate(LocalDateTime from, LocalDateTime to) throws Exception {
        String sql = "SELECT tenant_id, campaign_id, channel_id, toStartOfMinute(click_time) AS minute,"
                + " count() AS pv, uniqExact(ip_hash) AS uv,"
                // valid_pv 排除 bit0（频控）与 bit4（配额耗尽）：被拒的点击不是有效访问
                + " countIf(is_bot = 0 AND bitAnd(risk_flags, "
                + com.xingyan.shortlink.common.risk.RiskRuleType.RATE_OVER.bit()
                + " + " + com.xingyan.shortlink.common.risk.RiskContract.QUOTA_EXHAUSTED_BIT
                + ") = 0) AS valid_pv, countIf(is_bot = 1) AS bot_pv"
                + " FROM " + clickHouse.database() + ".click_event FINAL"
                + " WHERE click_time >= '" + CH_TS.format(from) + "' AND click_time < '" + CH_TS.format(to) + "'"
                + " AND campaign_id != ''"
                + " GROUP BY tenant_id, campaign_id, channel_id, minute"
                + " ORDER BY tenant_id, minute, campaign_id, channel_id";
        Map<Long, List<AttributionStat>> byTenant = new TreeMap<>();
        for (Map<String, Object> row : clickHouse.rows(sql)) {
            AttributionStat stat = new AttributionStat(
                    String.valueOf(row.getOrDefault("campaign_id", "")),
                    String.valueOf(row.getOrDefault("channel_id", "")),
                    parseMinute(String.valueOf(row.get("minute"))),
                    ClickHouseWriter.longOf(row.get("pv")),
                    ClickHouseWriter.longOf(row.get("uv")),
                    ClickHouseWriter.longOf(row.get("valid_pv")),
                    ClickHouseWriter.longOf(row.get("bot_pv")));
            byTenant.computeIfAbsent(ClickHouseWriter.longOf(row.get("tenant_id")), k -> new ArrayList<>()).add(stat);
        }
        return byTenant;
    }

    /** ClickHouse 的 DateTime 串是 "yyyy-MM-dd HH:mm:ss"，两侧同一个形状才算得出同一个 hash。 */
    private static LocalDateTime parseMinute(String raw) {
        return LocalDateTime.parse(raw.trim().replace(' ', 'T'));
    }

    private void count(String result, int n) {
        registry.counter("xsl_push_total", "result", result).increment(n);
    }

    private static String brief(String body) {
        if (body == null) {
            return "";
        }
        String flat = body.replaceAll("\\s+", " ").trim();
        return flat.length() <= 200 ? flat : flat.substring(0, 200) + "…";
    }
}
