package com.xingyan.shortlink.admin.link;

import com.xingyan.shortlink.common.util.Strings;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingyan.shortlink.admin.pool.ShortCodePoolService;
import com.xingyan.shortlink.admin.route.RouteCachePublisher;
import com.xingyan.shortlink.common.route.RouteConfig;
import com.xingyan.shortlink.common.route.RouteRule;
import com.xingyan.shortlink.common.admission.UrlAdmissionChecker;
import com.xingyan.shortlink.common.error.ErrorCode;
import com.xingyan.shortlink.common.id.SnowflakeIdGenerator;
import com.xingyan.shortlink.common.redis.RedisLockContract;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * 短链生成/查询/更新。
 * 一致性：short_link+outbox 同一本地事务（tenant_id 轴，见 LinkTxWriter）；
 * link_route+code_tenant_index（short_code 轴）在主事务提交后同步补写，
 * 失败留在 outbox(status=0) 由 OutboxSyncService 补偿重放。
 * 短码唯一性：Redis SETNX 第一道防线，code_tenant_index/link_route 主键兜底。
 */
@Service
public class LinkService {

    private static final Logger log = LoggerFactory.getLogger(LinkService.class);
    private static final Pattern CODE_PATTERN = Pattern.compile("^[0-9a-zA-Z]{4,12}$");
    private static final Set<String> RESERVED_WORDS =
            Set.of("api", "admin", "s", "health", "static", "login", "logout", "internal", "stats", "metrics", "assets", "www", "favicon");
    /** 创建时的路由版本，link_route 的 INSERT 与缓存发布必须取同一个值。 */
    private static final long INITIAL_ROUTE_VERSION = 1;
    private static final int MAX_CODE_RETRIES = 3;
    /** 并发 PATCH 同一条码时条件写会落空，重读版本重算快照的尝试次数上限；用尽仍冲突就报 409。 */
    private static final int ROUTE_VERSION_ATTEMPTS = 8;
    /** 同一条码的路由写入临界区：TTL 覆盖一次事务写 + 缓存发布，等待上限覆盖几个连续 PATCH。 */
    private static final String ROUTE_LOCK_PREFIX = "sl:admin:route-write:";
    private static final Duration ROUTE_LOCK_TTL = Duration.ofSeconds(10);
    private static final int ROUTE_LOCK_TRIES = 20;
    private static final RedisScript<Long> RELEASE_LOCK =
            new DefaultRedisScript<>(RedisLockContract.RELEASE_LUA, Long.class);

    private final StringRedisTemplate redis;
    private final JdbcTemplate jdbc;
    private final ShortCodePoolService pool;
    private final UrlAdmissionChecker admission;
    private final SnowflakeIdGenerator idGenerator;
    private final LinkTxWriter txWriter;
    private final ObjectMapper mapper;
    private final DomainPolicy domains;
    private final RouteRuleService ruleService;
    private final RouteCachePublisher routeCache;

    public LinkService(StringRedisTemplate redis,
                       JdbcTemplate jdbc,
                       ShortCodePoolService pool,
                       UrlAdmissionChecker admission,
                       SnowflakeIdGenerator idGenerator,
                       LinkTxWriter txWriter,
                       ObjectMapper mapper,
                       RouteRuleService ruleService,
                       RouteCachePublisher routeCache,
                       DomainPolicy domains) {
        this.redis = redis;
        this.jdbc = jdbc;
        this.pool = pool;
        this.admission = admission;
        this.idGenerator = idGenerator;
        this.txWriter = txWriter;
        this.mapper = mapper;
        this.ruleService = ruleService;
        this.routeCache = routeCache;
        this.domains = domains;
    }

    public Map<String, Object> create(long tenantId, CreateLinkRequest req) {
        String reject = admission.check(req.originUrl());
        if (reject != null) {
            throw new BizException(ErrorCode.URL_NOT_ALLOWED, HttpStatus.BAD_REQUEST, reject);
        }
        int redirectType = req.redirectType() == null ? 1 : req.redirectType();
        if (redirectType != 1) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST,
                    "M1 supports redirect_type=1 (302) only");
        }
        if (Strings.isBlank(req.channelId()) || Strings.isBlank(req.campaignId())) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST,
                    "channel_id and campaign_id are required");
        }
        if (req.accessLimit() != null && req.accessLimit() <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST,
                    "access_limit must be positive");
        }
        validateRateLimit(req.rateLimitPerMinute());
        if (req.expireTime() != null && req.expireTime().isBefore(LocalDateTime.now())) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST,
                    "expire_time must be in the future");
        }

        // 规则先校验+编译再占码：非法即 400 且不留 Redis 占码与池码；编译结果同时进 route_json 与 route_rule
        List<RouteRule> compiledRules = ruleService.validateAndCompile(req.rules());
        long id = idGenerator.nextId();
        String code = allocateCode(req.shortCode(), id);
        RouteConfig snapshot = new RouteConfig(req.originUrl(), tenantId, redirectType,
                req.expireTime(), req.accessLimit(), 0, 1,
                req.channelId(), req.campaignId(), req.promoterId(), req.rateLimitPerMinute(),
                compiledRules.isEmpty() ? null : compiledRules);
        String routeJson = writeJson(snapshot);

        try {
            txWriter.createCommitted(id, code, req, tenantId, routeJson, compiledRules);
        } catch (RuntimeException e) {
            releaseCodeClaim(code, id);
            throw e;
        }
        // 路由直写只是加速：链接与 outbox 行在同一事务里已提交，这里失败由补偿链路在下一轮收敛。
        // 上抛会让租户收到 500 而链接其实已经建成，带同一幂等键重试会用一个新池码再建一条同 URL 的链接。
        try {
            insertRouteAndIndex(code, tenantId, routeJson);
            routeCache.publish(code, routeJson, INITIAL_ROUTE_VERSION);
            consumeFromPool(code);
        } catch (RuntimeException e) {
            log.error("[link] 路由直写失败，outbox 待补偿 code={} tenant={}", code, tenantId, e);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", String.valueOf(id));
        data.put("short_code", code);
        data.put("short_url", shortUrl(code));
        data.put("origin_url", req.originUrl());
        data.put("tenant_id", tenantId);
        data.put("channel_id", req.channelId());
        data.put("campaign_id", req.campaignId());
        data.put("promoter_id", req.promoterId());
        data.put("expire_time", req.expireTime());
        data.put("access_limit", req.accessLimit());
        data.put("rate_limit_per_minute", req.rateLimitPerMinute());
        data.put("rules", compiledRules);
        data.put("status", 0);
        return data;
    }

    public Map<String, Object> get(long tenantId, String code) {
        requireOwnership(tenantId, code);
        Map<String, Object> row = new LinkedHashMap<>(jdbc.queryForMap(
                "SELECT id, short_code, origin_url, channel_id, campaign_id, promoter_id, "
                        + "redirect_type, expire_time, access_limit, rate_limit_per_minute, status, create_time "
                        + "FROM short_link WHERE tenant_id = ? AND short_code = ?", tenantId, code));
        row.put("id", String.valueOf(row.get("id")));
        row.put("short_url", shortUrl(code));
        row.put("rules", ruleService.load(tenantId, code));
        return row;
    }

    public Map<String, Object> update(long tenantId, String code, UpdateLinkRequest req) {
        requireOwnership(tenantId, code);
        if (req.status() != null && (req.status() < 0 || req.status() > 3)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST,
                    "status must be in [0,3]");
        }
        if (req.accessLimit() != null && req.accessLimit() <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST,
                    "access_limit must be positive");
        }
        validateRateLimit(req.rateLimitPerMinute());
        if (req.expireTime() != null && req.expireTime().isBefore(LocalDateTime.now())) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST,
                    "expire_time must be in the future");
        }
        RouteSnapshot applied = commitRoute(code, v -> mergedMeta(tenantId, code, req, v),
                snapshot -> txWriter.updateCommitted(tenantId, code, snapshot.config().expireTime(),
                        snapshot.config().accessLimit(), snapshot.config().status(),
                        snapshot.config().rateLimitPerMinute(), snapshot.routeJson()));
        RouteConfig now = applied.config();

        // 配额键存的是按旧上限播种的"剩余次数"：变更后必须删键，让下次点击按快照已用+新上限冷重建，
        // 否则调小上限会让已消耗配额被"复活"、链接超额访问。
        if (req.accessLimit() != null) {
            try {
                redis.delete(com.xingyan.shortlink.common.route.RouteCacheContract.accessCounterKey(code));
            } catch (RuntimeException e) {
                // DB 已提交，不能因 Redis 抖动把本次 PATCH 变成 500；键没删掉就退到原 TTL 到期后重建
                log.warn("[link] 配额键删除失败，等待 TTL 自然失效 code={}", code, e);
            }
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("short_code", code);
        data.put("expire_time", now.expireTime());
        data.put("access_limit", now.accessLimit());
        data.put("rate_limit_per_minute", now.rateLimitPerMinute());
        data.put("status", now.status());
        data.put("route_version", applied.version());
        return data;
    }

    /**
     * 整体替换规则并重新编译快照：行式真源与编译产物同事务更新，再同步 link_route 与缓存，
     * 与 PATCH 元数据走同一条发布路径（version 递增）。
     */
    public Map<String, Object> updateRules(long tenantId, String code, List<RouteRule> incoming) {
        requireOwnership(tenantId, code);
        List<RouteRule> compiled = ruleService.validateAndCompile(incoming);
        RouteSnapshot applied = commitRoute(code, v -> withRules(tenantId, code, compiled, v),
                snapshot -> txWriter.rulesReplaced(tenantId, code, compiled, snapshot.routeJson()));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("short_code", code);
        data.put("rules", compiled);
        data.put("route_version", applied.version());
        return data;
    }

    /** 归属反查：code_tenant_index 命中且租户一致才放行 */
    void requireOwnership(long tenantId, String code) {
        List<Long> owners = jdbc.queryForList(
                "SELECT tenant_id FROM code_tenant_index WHERE short_code = ?", Long.class, code);
        if (owners.isEmpty()) {
            throw new BizException(ErrorCode.LINK_NOT_FOUND, HttpStatus.NOT_FOUND, "short code not found: " + code);
        }
        if (owners.get(0) != tenantId) {
            throw new BizException(ErrorCode.LINK_FORBIDDEN, HttpStatus.FORBIDDEN,
                    "code belongs to another tenant");
        }
    }

    private String allocateCode(String custom, long token) {
        if (Strings.notBlank(custom)) {
            String code = custom.trim();
            if (!CODE_PATTERN.matcher(code).matches()) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST,
                        "custom short_code must match ^[0-9a-zA-Z]{4,12}$");
            }
            if (RESERVED_WORDS.contains(code.toLowerCase(Locale.ROOT))) {
                throw new BizException(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST,
                        "short_code is reserved: " + code);
            }
            if (codeExistsInDb(code) || !claimCode(code, token)) {
                throw new BizException(ErrorCode.SHORT_CODE_TAKEN, HttpStatus.CONFLICT,
                        "custom short code already used: " + code);
            }
            return code;
        }
        for (int attempt = 0; attempt < MAX_CODE_RETRIES; attempt++) {
            String code = pool.lease(1).get(0);
            if (!codeExistsInDb(code) && claimCode(code, token)) {
                return code;
            }
            log.warn("[link] 池码已被占用，重新租用 attempt={} code={}", attempt + 1, code);
        }
        throw new BizException(ErrorCode.SHORT_CODE_TAKEN, HttpStatus.CONFLICT, "cannot allocate a free code");
    }

    private boolean codeExistsInDb(String code) {
        return !jdbc.queryForList("SELECT 1 FROM code_tenant_index WHERE short_code = ?", Integer.class, code).isEmpty();
    }

    private boolean claimCode(String code, long token) {
        // 带 TTL：进程在占码之后、提交之前崩溃时，这个键不该永久把该自定义码锁成 409
        return Boolean.TRUE.equals(redis.opsForValue()
                .setIfAbsent("sl:code:" + code, Long.toString(token), Duration.ofMinutes(5)));
    }

    private void releaseCodeClaim(String code, long token) {
        redis.execute(RELEASE_LOCK, List.of("sl:code:" + code), Long.toString(token));
    }

    /** route 与 index 同在 short_code 分片轴，同库完成 */
    private void insertRouteAndIndex(String code, long tenantId, String routeJson) {
        jdbc.update("INSERT INTO link_route (short_code, route_json, version) VALUES (?, CAST(? AS JSON), ?)",
                code, routeJson, INITIAL_ROUTE_VERSION);
        jdbc.update("INSERT INTO code_tenant_index (short_code, tenant_id) VALUES (?, ?)", code, tenantId);
    }

    private void consumeFromPool(String code) {
        jdbc.update("UPDATE short_code_pool SET status = 2 WHERE short_code = ? AND status = 1", code);
    }

    /** 一次路由快照写入的结果：占到的版本、编译出的配置与其 JSON 形态。 */
    private record RouteSnapshot(long version, RouteConfig config, String routeJson) {
    }

    private static final String SELECT_META =
            "SELECT origin_url, redirect_type, expire_time, access_limit, rate_limit_per_minute, status, "
                    + "channel_id, campaign_id, promoter_id FROM short_link WHERE tenant_id = ? AND short_code = ?";

    /** PATCH 的快照：给出的字段用请求值，其余取库里当时的值；已有规则原样带进新快照。 */
    private RouteConfig mergedMeta(long tenantId, String code, UpdateLinkRequest req, long version) {
        Map<String, Object> current = jdbc.queryForMap(SELECT_META, tenantId, code);
        List<RouteRule> existing = ruleService.load(tenantId, code);
        return new RouteConfig((String) current.get("origin_url"), tenantId,
                ((Number) current.get("redirect_type")).intValue(),
                req.expireTime() != null ? req.expireTime() : toLocalDateTime(current.get("expire_time")),
                req.accessLimit() != null ? req.accessLimit() : toInteger(current.get("access_limit")),
                req.status() != null ? req.status() : ((Number) current.get("status")).intValue(),
                version,
                (String) current.get("channel_id"), (String) current.get("campaign_id"),
                (String) current.get("promoter_id"),
                req.rateLimitPerMinute() != null ? req.rateLimitPerMinute()
                        : toInteger(current.get("rate_limit_per_minute")),
                existing.isEmpty() ? null : existing);
    }

    /** 规则整体替换的快照：元数据全部取库里当时的值，只换 rules。 */
    private RouteConfig withRules(long tenantId, String code, List<RouteRule> compiled, long version) {
        Map<String, Object> current = jdbc.queryForMap(SELECT_META, tenantId, code);
        return new RouteConfig((String) current.get("origin_url"), tenantId,
                ((Number) current.get("redirect_type")).intValue(),
                toLocalDateTime(current.get("expire_time")), toInteger(current.get("access_limit")),
                ((Number) current.get("status")).intValue(), version,
                (String) current.get("channel_id"), (String) current.get("campaign_id"),
                (String) current.get("promoter_id"), toInteger(current.get("rate_limit_per_minute")),
                compiled.isEmpty() ? null : compiled);
    }

    /** 占锁最多再等 20×50ms：临界区是一次事务写加一次缓存发布，等得起；等不到就交给调用方重试。 */
    private boolean acquireRouteLock(String lockKey, String token) {
        for (int i = 0; i < ROUTE_LOCK_TRIES; i++) {
            if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(lockKey, token, ROUTE_LOCK_TTL))) {
                return true;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /**
     * 版本由条件写分配：读出当前 version，带 `version = 读到的那版` 更新到下一版。
     * 并发改同一条码时后写的落空，重读版本、用新版重算快照再试，最多 {@value #ROUTE_VERSION_ATTEMPTS} 次。
     * link_route 缺行时不直写，由 outbox 同步器补行。
     *
     * 同一条码的这段临界区先抢 Redis 占位锁：拿不到锁时在任何写入之前就返回 409，
     * 避免出现"告诉调用方没改成、实际 short_link 与 outbox 已落库"的中间态。
     * 读元数据与编译快照也在锁内做，否则两个 PATCH 改不同字段时会各拿自己锁外读到的旧值互相盖掉。
     */
    private RouteSnapshot commitRoute(String code, Function<Long, RouteConfig> configFor,
                                      Consumer<RouteSnapshot> committed) {
        String lockKey = ROUTE_LOCK_PREFIX + code;
        String token = ROUTE_LOCK_PREFIX + UUID.randomUUID();
        if (!acquireRouteLock(lockKey, token)) {
            throw new BizException(ErrorCode.CONCURRENT_WRITE, HttpStatus.CONFLICT,
                    "另一个请求正在修改 " + code + "，稍后重试");
        }
        try {
            for (int attempt = 1; ; attempt++) {
                List<Long> stored = jdbc.queryForList("SELECT version FROM link_route WHERE short_code = ?",
                        Long.class, code);
                Long expected = stored.isEmpty() ? null : stored.get(0);
                long version = expected == null ? 1 : expected + 1;
                RouteConfig config = configFor.apply(version);
                RouteSnapshot applied = new RouteSnapshot(version, config, writeJson(config));
                committed.accept(applied);
                if (expected == null || jdbc.update("UPDATE link_route SET route_json = CAST(? AS JSON), version = ? "
                        + "WHERE short_code = ? AND version = ?", applied.routeJson(), version, code, expected) > 0) {
                    routeCache.publish(code, applied.routeJson(), version);
                    return applied;
                }
                if (attempt >= ROUTE_VERSION_ATTEMPTS) {
                    throw new BizException(ErrorCode.CONCURRENT_WRITE, HttpStatus.CONFLICT,
                            "同一条短链被并发修改，" + ROUTE_VERSION_ATTEMPTS + " 次都没抢到写入权: " + code);
                }
            }
        } finally {
            redis.execute(RELEASE_LOCK, List.of(lockKey), token);
        }
    }

    private String shortUrl(String code) {
        // 生效域只影响新建链接；短码与域名不绑定，存量码在任意域都能跳
        return "https://" + domains.effective() + "/" + code;
    }


    /** 频控阈值：null 表示用跳转侧全局默认，给了必须是正数。 */
    private static void validateRateLimit(Integer rateLimitPerMinute) {
        if (rateLimitPerMinute != null && rateLimitPerMinute <= 0) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST,
                    "rate_limit_per_minute must be positive");
        }
    }

    private static LocalDateTime toLocalDateTime(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Timestamp ts) {
            return ts.toLocalDateTime();
        }
        if (value instanceof LocalDateTime dt) {
            return dt;
        }
        throw new IllegalStateException("unexpected expire_time type: " + value.getClass());
    }

    private static Integer toInteger(Object value) {
        return value == null ? null : ((Number) value).intValue();
    }

    private String writeJson(RouteConfig snapshot) {
        try {
            return mapper.writeValueAsString(snapshot);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("route_json serialization failed", e);
        }
    }
}
