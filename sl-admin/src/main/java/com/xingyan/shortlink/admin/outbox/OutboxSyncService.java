package com.xingyan.shortlink.admin.outbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingyan.shortlink.admin.route.RouteCachePublisher;
import com.xingyan.shortlink.common.redis.RedisLockContract;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * outbox 同步器：补偿管理面直写 link_route + 缓存的失败。缺行时 short_link 里链接正常、跳转却永久 404。
 *
 * 重放是安全的：每次应用都是 {@code UPDATE ... WHERE short_code=? AND version<?} 的条件写，缓存侧同一
 * version 守卫，所以整张表重放只会补齐 link_route，不会写回旧值。
 *
 * 缓存一律写当时最权威的那一份（事件比表旧时改用表里那份），任何情况下都不会拿旧事件覆盖缓存。
 */
@Component
public class OutboxSyncService {

    private static final Logger log = LoggerFactory.getLogger(OutboxSyncService.class);

    /** 一轮的落库结果；字段名与 {@code POST /internal/outbox/replay} 的响应一致。 */
    public record Summary(int scanned, int scannedDead, int applied, int inserted, int superseded, int failed,
                          int backlog, long oldestAgeSeconds) {
    }

    private record Event(long id, long tenantId, String code, String payloadJson, int retryCount, int status) {
    }

    /** 一份可写进缓存的路由快照：可能来自这条事件，也可能来自路由表里那份更高的。 */
    private record Snapshot(String json, long version) {
    }

    /**
     * applied = 路由表被这条事件推进；inserted = 路由表缺行，补上（连同归属索引）；
     * superseded = 表里已有不低于它的 version，事件作废，直接算投递完成。
     */
    private enum Outcome {APPLIED, INSERTED, SUPERSEDED}

    private static final RowMapper<Event> EVENT_ROW =
            (rs, i) -> new Event(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getInt(5), rs.getInt(6));

    /** 定时任务与手动重放共用一把锁：两者可能捞到同一批 status=0 事件并发投递。 */
    private static final String SYNC_LOCK_KEY = "sl:outbox:sync";
    /** 一轮最坏耗时的上界：batch 上限 5000、每条要写路由+发缓存广播，60s 足够；正常几秒完成即释放。 */
    private static final Duration SYNC_LOCK_TTL = Duration.ofSeconds(60);
    private static final RedisScript<Long> RELEASE_LOCK =
            new DefaultRedisScript<>(RedisLockContract.RELEASE_LUA, Long.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final RouteCachePublisher routeCache;
    private final MeterRegistry registry;
    private final StringRedisTemplate redis;
    private final boolean enabled;
    private final int batch;
    private final int maxRetry;

    /** 积压指标由常驻 AtomicLong 承载：Micrometer 对注册对象只持弱引用，每轮新建就等于没有指标。 */
    private final AtomicLong backlogPending = new AtomicLong();
    private final AtomicLong backlogFailed = new AtomicLong();
    private final AtomicLong oldestAgeSeconds = new AtomicLong();

    /** 活体测试用：不接 Redis，退化为无锁（测试单线程重放，不会与本进程定时任务并发）。 */
    public OutboxSyncService(JdbcTemplate jdbc,
                             ObjectMapper mapper,
                             RouteCachePublisher routeCache,
                             MeterRegistry registry,
                             boolean enabled,
                             int batch,
                             int maxRetry) {
        this(jdbc, mapper, routeCache, registry, null, enabled, batch, maxRetry);
    }

    @Autowired
    public OutboxSyncService(JdbcTemplate jdbc,
                             ObjectMapper mapper,
                             RouteCachePublisher routeCache,
                             MeterRegistry registry,
                             StringRedisTemplate redis,
                             @Value("${xsl.outbox-sync.enabled:true}") boolean enabled,
                             @Value("${xsl.outbox-sync.batch:500}") int batch,
                             @Value("${xsl.outbox-sync.max-retry:10}") int maxRetry) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.routeCache = routeCache;
        this.registry = registry;
        this.redis = redis;
        this.enabled = enabled;
        // 上限 5000：同步器上线前写下的事件全是 status=0，小批次会把新事件压在队尾
        this.batch = Math.max(1, Math.min(batch, 5000));
        this.maxRetry = Math.max(1, maxRetry);
        registry.gauge("xsl_outbox_backlog", Tags.of("status", "0"), backlogPending, AtomicLong::doubleValue);
        registry.gauge("xsl_outbox_backlog", Tags.of("status", "2"), backlogFailed, AtomicLong::doubleValue);
        registry.gauge("xsl_outbox_backlog_age_seconds", oldestAgeSeconds, AtomicLong::doubleValue);
    }

    @Scheduled(fixedDelayString = "${xsl.outbox-sync.interval-ms:5000}",
               initialDelayString = "${xsl.outbox-sync.initial-delay-ms:10000}")
    public void scheduled() {
        if (!enabled) {
            return;
        }
        Summary s = syncOnce(null);
        if (s.scanned() > 0) {
            log.info("[outbox] 一轮补偿 scanned={} 推进={} 补行={} 取代={} 失败={} 积压={} 最老={}s",
                    s.scanned(), s.applied(), s.inserted(), s.superseded(), s.failed(),
                    s.backlog(), s.oldestAgeSeconds());
        }
    }

    /** 定时任务与手动触发共用的那一份逻辑，不捞死信。 */
    public Summary syncOnce(String onlyCode) {
        return syncOnce(onlyCode, false);
    }

    /**
     * {@code onlyCode} 非空时只补偿这一条链接：扫描按 id 升序，大批积压时新事件要等好几轮，定点修是出口。
     *
     * {@code includeDead=true} 才扫 {@code status=2} 的死信。死信否则只能直接改库，比重放危险；
     * 放开重放是安全的，条件写只会让已被更高版本取代的死信算成 superseded。定时任务永远传 false。
     */
    public Summary syncOnce(String onlyCode, boolean includeDead) {
        // 定时任务与手动重放可能重叠：普通 SELECT 无锁时两者会捞到同一批 status=0 事件并发投递，
        // ensureTenantIndex 双插、markFailure 误把已投递成功的事件记失败。用 Redis 互斥把一轮串行化。
        String token = null;
        if (redis != null) {
            token = UUID.randomUUID().toString();
            if (!Boolean.TRUE.equals(redis.opsForValue()
                    .setIfAbsent(SYNC_LOCK_KEY, token, SYNC_LOCK_TTL))) {
                registry.counter("xsl_outbox_sync_total", "result", "skipped").increment();
                log.debug("[outbox] 另一轮同步正在执行，本轮跳过");
                return new Summary(0, 0, 0, 0, 0, 0, (int) backlogPending.get(), oldestAgeSeconds.get());
            }
        }
        try {
            return doSyncOnce(onlyCode, includeDead);
        } finally {
            // 只解自己那把：一轮跑超 60s 时锁已易主，无条件删会解掉后来者
            if (token != null) {
                redis.execute(RELEASE_LOCK, List.of(SYNC_LOCK_KEY), token);
            }
        }
    }

    private Summary doSyncOnce(String onlyCode, boolean includeDead) {
        String target = onlyCode == null ? null : onlyCode.trim();
        // status=2 的行 retry_count 已到顶：重放成功置 1，失败由 markFailure 原样退回 2
        String alive = includeDead ? "status IN (0, 2)" : "status = 0";
        String cols = "id, tenant_id, aggregate_id, payload_json, retry_count, status";
        List<Event> events = target == null || target.isEmpty()
                ? jdbc.query("SELECT " + cols + " FROM outbox WHERE " + alive
                        + " ORDER BY id LIMIT " + batch, EVENT_ROW)
                : jdbc.query("SELECT " + cols + " FROM outbox WHERE " + alive
                        + " AND aggregate_id = ? ORDER BY id LIMIT " + batch, EVENT_ROW, target);
        int scannedDead = includeDead ? (int) events.stream().filter(e -> e.status() == 2).count() : 0;
        int applied = 0;
        int inserted = 0;
        int superseded = 0;
        int failed = 0;
        for (Event e : events) {
            try {
                Outcome outcome = deliver(e);
                markDelivered(e);
                switch (outcome) {
                    case APPLIED -> applied++;
                    case INSERTED -> inserted++;
                    case SUPERSEDED -> superseded++;
                }
            } catch (Exception ex) {
                failed++;
                markFailure(e, ex);
            }
        }
        long pending = readBacklog();
        long age = readOldestAgeSeconds(pending);
        registry.counter("xsl_outbox_sync_total", "result", "applied").increment(applied);
        registry.counter("xsl_outbox_sync_total", "result", "inserted").increment(inserted);
        registry.counter("xsl_outbox_sync_total", "result", "superseded").increment(superseded);
        registry.counter("xsl_outbox_sync_total", "result", "failed").increment(failed);
        return new Summary(events.size(), scannedDead, applied, inserted, superseded, failed, (int) pending, age);
    }

    /**
     * 解析事件 → 条件写路由表 → 按权威值回写缓存并广播。
     * 抛出去就表示"这条还没补偿成功"，由调用方计入重试。
     */
    private Outcome deliver(Event e) throws Exception {
        JsonNode route = mapper.readTree(e.payloadJson()).path("route_json");
        long version = route.path("version").asLong(0);
        if (version <= 0) {
            throw new IllegalStateException("outbox payload 里没有可用的 route_json.version: id=" + e.id());
        }
        // payload 里的 route_json 是从 MySQL JSON 列读回的文本，重新序列化才与写缓存的那一份一致
        String routeJson = mapper.writeValueAsString(route);
        Outcome outcome;
        Snapshot authoritative;
        if (jdbc.update("UPDATE link_route SET route_json = CAST(? AS JSON), version = ? "
                + "WHERE short_code = ? AND version < ?", routeJson, version, e.code(), version) > 0) {
            outcome = Outcome.APPLIED;
            authoritative = new Snapshot(routeJson, version);
        } else {
            Snapshot stored = readRoute(e.code());
            if (stored == null) {
                jdbc.update("INSERT INTO link_route (short_code, route_json, version) VALUES (?, CAST(? AS JSON), ?)",
                        e.code(), routeJson, version);
                outcome = Outcome.INSERTED;
                authoritative = new Snapshot(routeJson, version);
            } else {
                outcome = Outcome.SUPERSEDED;
                authoritative = stored;
            }
        }
        // 索引成对补齐与 outcome 无关：创建时可能"路由写成了、索引没写成"，那种事件只会走 SUPERSEDED，
        // 只在 INSERTED 分支补就留一个永不收敛的半状态（跳转 302 正常、租户按码读自己的链接永远 404）。
        ensureTenantIndex(e.code(), e.tenantId());
        routeCache.publish(e.code(), authoritative.json(), authoritative.version());
        return outcome;
    }

    /** 表里那一行（可能比这条事件更新）；缺行返回 null。 */
    private Snapshot readRoute(String code) {
        List<Snapshot> rows = jdbc.query("SELECT route_json, version FROM link_route WHERE short_code = ?",
                (rs, i) -> new Snapshot(rs.getString(1), rs.getLong(2)), code);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 补行补的是两个：创建时那次失败是 {@code insertRouteAndIndex} 整段没跑完，归属索引行同样缺。
     * 只补 link_route 会得到"跳转能 302、按码反查归属却 404"的半状态。
     */
    private void ensureTenantIndex(String code, long tenantId) {
        List<Long> owners = jdbc.queryForList("SELECT tenant_id FROM code_tenant_index WHERE short_code = ?",
                Long.class, code);
        if (owners.isEmpty()) {
            jdbc.update("INSERT INTO code_tenant_index (short_code, tenant_id) VALUES (?, ?)", code, tenantId);
        }
    }

    private void markDelivered(Event e) {
        // WHERE 带这一行被扫出时的状态而不是写死 0：死信重放成功后也要能收到 1
        jdbc.update("UPDATE outbox SET status = 1 WHERE id = ? AND tenant_id = ? AND status = ?",
                e.id(), e.tenantId(), e.status());
    }

    /** 失败留在 0 等下一轮；到上限置 2 停掉自动重试，一条坏 payload 不该每五秒吃一遍整批额度。 */
    private void markFailure(Event e, Exception ex) {
        int retried = e.retryCount() + 1;
        int status = retried >= maxRetry ? 2 : 0;
        jdbc.update("UPDATE outbox SET status = ?, retry_count = ? WHERE id = ? AND tenant_id = ?",
                status, retried, e.id(), e.tenantId());
        if (status == 2) {
            log.error("[outbox] 补偿连续失败达上限，置为失败等人工处理 id={} code={} retry={}: {}",
                    e.id(), e.code(), retried, ex.toString());
        } else {
            log.warn("[outbox] 补偿失败，下一轮重试 id={} code={} retry={}: {}",
                    e.id(), e.code(), retried, ex.toString());
        }
    }

    /**
     * 两个 count 都走 {@code idx_status_create}，不带分片键会广播到各分库再归并；
     * outbox 是"每改一次配置多一行"的量级，这个成本可以接受。
     */
    private long readBacklog() {
        Long pending = jdbc.queryForObject("SELECT count(*) FROM outbox WHERE status = 0", Long.class);
        Long dead = jdbc.queryForObject("SELECT count(*) FROM outbox WHERE status = 2", Long.class);
        backlogPending.set(pending == null ? 0 : pending);
        backlogFailed.set(dead == null ? 0 : dead);
        return backlogPending.get();
    }

    private long readOldestAgeSeconds(long pending) {
        long age = 0;
        if (pending > 0) {
            Timestamp oldest = jdbc.queryForObject("SELECT MIN(create_time) FROM outbox WHERE status = 0",
                    Timestamp.class);
            if (oldest != null) {
                age = Math.max(0, Instant.now().getEpochSecond() - oldest.toInstant().getEpochSecond());
            }
        }
        oldestAgeSeconds.set(age);
        return age;
    }
}
