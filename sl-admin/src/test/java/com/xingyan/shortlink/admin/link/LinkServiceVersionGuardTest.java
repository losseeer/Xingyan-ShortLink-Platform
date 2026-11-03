package com.xingyan.shortlink.admin.link;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.xingyan.shortlink.admin.route.RouteCachePublisher;
import com.xingyan.shortlink.admin.support.RedisTest;
import com.xingyan.shortlink.common.admission.UrlAdmissionChecker;
import com.xingyan.shortlink.common.error.ErrorCode;
import com.xingyan.shortlink.common.id.SnowflakeIdGenerator;
import com.xingyan.shortlink.admin.pool.ShortCodePoolService;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 并发 PATCH 同一条码时的版本分配（活体 MySQL/Redis）：版本号由条件写分配，不丢版、不重号，
 * 且 link_route 的 version 列与 route_json 里记的那版始终一致。
 */
class LinkServiceVersionGuardTest {

    private static final int NS = 9995;
    private static final long TENANT = 1001;
    private static final String OK_URL = "https://mock.ticketsales.test/show/1";

    private static LettuceConnectionFactory redisFactory;
    private static StringRedisTemplate redis;
    private static HikariDataSource ds;
    private static JdbcTemplate jdbc;
    private static ObjectMapper mapper;
    private static LinkService service;

    private final List<String> createdCodes = new ArrayList<>();

    @BeforeAll
    static void up() {
        assumeTrue(RedisTest.credentialsPresent("XSL_MYSQL_PASSWORD", "XSL_REDIS_PASSWORD"), "缺 XSL_MYSQL_PASSWORD/XSL_REDIS_PASSWORD（make verify 会从 .env 注入）");
        assumeTrue(infraUp());
        redisFactory = RedisTest.local();
        redisFactory.afterPropertiesSet();
        redis = new StringRedisTemplate(redisFactory);
        redis.afterPropertiesSet();
        HikariConfig cfg = new HikariConfig();
        cfg.setDriverClassName("org.apache.shardingsphere.driver.ShardingSphereDriver");
        cfg.setJdbcUrl("jdbc:shardingsphere:classpath:sharding.yaml?placeholder-type=environment");
        cfg.setMaximumPoolSize(10);
        ds = new HikariDataSource(cfg);
        jdbc = new JdbcTemplate(ds);
        mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        UrlAdmissionChecker checker = new UrlAdmissionChecker(Set.of("mock.ticketsales.test"));
        RouteRuleService ruleService = new RouteRuleService(jdbc, checker);
        service = new LinkService(redis, jdbc, new ShortCodePoolService(redis, jdbc, NS, 50, 0.2), checker,
                new SnowflakeIdGenerator(7), new LinkTxWriter(jdbc, mapper, ruleService), mapper, ruleService,
                new RouteCachePublisher(redis, new SimpleMeterRegistry()),
                new DomainPolicy(false, "127.0.0.1", 3307, "root", "", "xy1.test", 30, new SimpleMeterRegistry()));
    }

    @AfterAll
    static void down() {
        if (redisFactory != null) {
            redisFactory.destroy();
        }
        if (ds != null) {
            ds.close();
        }
    }

    @BeforeEach
    void clearPoolKeys() {
        assumeTrue(infraUp());
        redis.delete(List.of("sl:pool:" + NS, "sl:pool:" + NS + ":seen", "sl:pool:refill:lock:" + NS));
        jdbc.update("DELETE FROM short_code_pool WHERE namespace = ?", NS);
    }

    @AfterEach
    void removeCreated() {
        assumeTrue(infraUp());
        if (createdCodes.isEmpty()) {
            return;
        }
        String ph = String.join(",", createdCodes.stream().map(c -> "?").toList());
        Object[] args = createdCodes.toArray();
        jdbc.update("DELETE FROM short_link WHERE short_code IN (" + ph + ")", args);
        jdbc.update("DELETE FROM link_route WHERE short_code IN (" + ph + ")", args);
        jdbc.update("DELETE FROM code_tenant_index WHERE short_code IN (" + ph + ")", args);
        jdbc.update("DELETE FROM outbox WHERE aggregate_id IN (" + ph + ")", args);
        jdbc.update("DELETE FROM route_rule WHERE short_code IN (" + ph + ")", args);
        jdbc.update("DELETE FROM short_code_pool WHERE short_code IN (" + ph + ")", args);
        for (String code : createdCodes) {
            redis.delete(List.of("sl:r:" + code, "sl:code:" + code));
        }
        createdCodes.clear();
    }

    @Test
    void concurrentPatchesAdvanceVersionWithoutLosingOne() throws Exception {
        String code = service.create(TENANT, new CreateLinkRequest(OK_URL, "ch-wechat", "cp-guard", "p-9",
                null, null, null, null, null, null)).get("short_code").toString();
        createdCodes.add(code);
        long before = storedVersion(code);

        int writers = 4;
        CountDownLatch ready = new CountDownLatch(writers);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService exec = Executors.newFixedThreadPool(writers);
        try {
            List<Future<Long>> results = new ArrayList<>();
            for (int i = 0; i < writers; i++) {
                final int limit = 100 + i;
                results.add(exec.submit(() -> {
                    ready.countDown();
                    go.await(10, TimeUnit.SECONDS);
                    Object v = service.update(TENANT, code, new UpdateLinkRequest(null, null, null, limit))
                            .get("route_version");
                    return ((Number) v).longValue();
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            go.countDown();

            Set<Long> returned = new HashSet<>();
            for (Future<Long> f : results) {
                returned.add(f.get(30, TimeUnit.SECONDS));
            }
            assertEquals(writers, returned.size(), "每个写者拿到的版本必须互不相同");
            assertEquals(before + writers, storedVersion(code), "并发写不能丢版本");
            assertEquals(storedVersion(code), snapshotVersion(code), "version 列必须与 route_json 里记的那版一致");
        } finally {
            exec.shutdownNow();
        }
    }

    @Test
    void heldWriteLockRejectsWithoutTouchingAnything() {
        String code = service.create(TENANT, new CreateLinkRequest(OK_URL, "ch-wechat", "cp-guard", "p-9",
                null, null, null, null, null, null)).get("short_code").toString();
        createdCodes.add(code);
        long version = storedVersion(code);
        String limit = jdbc.queryForObject("SELECT rate_limit_per_minute FROM short_link "
                + "WHERE tenant_id = ? AND short_code = ?", String.class, TENANT, code);

        String lockKey = "sl:admin:route-write:" + code;
        redis.opsForValue().set(lockKey, "someone-else", java.time.Duration.ofSeconds(10));
        try {
            BizException thrown = assertThrows(BizException.class, () -> service.update(TENANT, code,
                    new UpdateLinkRequest(null, null, null, 777)));
            assertEquals(409, thrown.getStatus().value(), "占不到临界区锁就该拒绝，而不是改一半");
            assertEquals(ErrorCode.CONCURRENT_WRITE, thrown.getErrorCode(), "错误码要说清是并发写，不是内部错误");
        } finally {
            redis.delete(lockKey);
        }

        assertEquals(version, storedVersion(code), "被拒绝的请求不能推进版本");
        assertEquals(limit, jdbc.queryForObject("SELECT rate_limit_per_minute FROM short_link "
                + "WHERE tenant_id = ? AND short_code = ?", String.class, TENANT, code), "也不能改到元数据");
    }

    private long storedVersion(String code) {
        Long v = jdbc.queryForObject("SELECT version FROM link_route WHERE short_code = ?", Long.class, code);
        return v == null ? 0 : v;
    }

    private long snapshotVersion(String code) throws Exception {
        Map<String, Object> row = jdbc.queryForMap("SELECT route_json FROM link_route WHERE short_code = ?", code);
        JsonNode json = mapper.readTree(String.valueOf(row.get("route_json")));
        return json.path("version").asLong(-1);
    }

    private static boolean infraUp() {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", 3307), 1000);
        } catch (Exception e) {
            return false;
        }
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", 6380), 1000);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
