package com.xingyan.shortlink.admin.link;

import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 生效域名来自 xsl_base.domain_pool（字典库）。
 * 走独立 JDBC 连接而不经过 ShardingSphere：xsl_base 不分片；DataSource 刻意不注册为 bean，原因见 XslBase。
 * 读表失败退回 base-domain 环境变量并计数（result=fallback），静默退回会掩盖切换未生效。
 */
@Component
public class DomainPolicy {

    private static final Logger log = LoggerFactory.getLogger(DomainPolicy.class);
    // 平手按 domain ASC 定死：weight 相同时生效域不能是随机值，否则切换不可审计
    private static final String SELECT =
            "SELECT domain FROM domain_pool WHERE status = 0 ORDER BY weight DESC, domain ASC LIMIT 1";

    private final HikariDataSource ds;          // xsl.domain-pool.enabled=false 时为 null
    private final JdbcTemplate jdbc;
    private final String fallbackDomain;
    private final long ttlMillis;
    private final MeterRegistry registry;

    private volatile String cached;
    private volatile long cachedAt;

    public DomainPolicy(@Value("${xsl.domain-pool.enabled:true}") boolean enabled,
                        @Value("${XSL_MYSQL_HOST:127.0.0.1}") String host,
                        @Value("${XSL_MYSQL_PORT:3307}") int port,
                        @Value("${XSL_MYSQL_USER:root}") String user,
                        @Value("${XSL_MYSQL_PASSWORD:}") String password,
                        @Value("${xsl.link.base-domain:xy1.test}") String fallbackDomain,
                        @Value("${xsl.domain-pool.refresh-seconds:30}") int refreshSeconds,
                        MeterRegistry registry) {
        this.fallbackDomain = fallbackDomain;
        this.ttlMillis = Math.max(1, refreshSeconds) * 1000L;
        this.registry = registry;
        this.cached = fallbackDomain;                    // 初值用兜底域：首次读表前也要能出码
        this.cachedAt = 0L;
        if (!enabled) {
            this.ds = null;
            this.jdbc = null;
            log.info("[domain] 选域池已关闭（XSL_DOMAIN_POOL=false），生效域固定为 {}", fallbackDomain);
            return;
        }
        // 连接配方见 XslBase，与风险规则处共用
        this.ds = XslBase.open(host, port, user, password, "xsl-base-db");
        this.jdbc = new JdbcTemplate(ds);
    }

    /** 当前生效域；TTL 内用缓存。仅创建链接路径调用，跳转侧不读库。 */
    public String effective() {
        if (jdbc == null) {
            count("disabled");
            return fallbackDomain;
        }
        long now = System.currentTimeMillis();
        if (now - cachedAt < ttlMillis && cached != null) {
            count("pool");
            return cached;
        }
        try {
            List<String> rows = jdbc.queryForList(SELECT, String.class);
            if (rows.isEmpty()) {
                // 无任何可用域（全被封禁）：照旧兜底，但计数记 empty_pool 保持可见
                count("empty_pool");
                log.warn("[domain] domain_pool 里没有 status=0 的域，退回配置的生效域 {}（该切域或补池了）", fallbackDomain);
                touch(fallbackDomain);
                return fallbackDomain;
            }
            String picked = rows.get(0);
            if (!picked.equals(cached)) {
                log.info("[domain] 生效域切换：{} → {}", cached, picked);
            }
            count("pool");
            touch(picked);
            return picked;
        } catch (RuntimeException e) {
            count("fallback");
            log.warn("[domain] 读 domain_pool 失败，沿用上一次的值 {}：{}", cached, e.getMessage(), e);
            return cached == null ? fallbackDomain : cached;
        }
    }

    /** 清掉时间戳，让下一次 effective() 强制读表。当前只有活体测试用它；生产路径靠 refresh-seconds TTL 收敛。 */
    public void invalidate() {
        cachedAt = 0L;
    }

    private void touch(String domain) {
        this.cached = domain;
        this.cachedAt = System.currentTimeMillis();
    }

    private void count(String result) {
        registry.counter("xsl_domain_pool_total", "result", result).increment();
    }

    @PreDestroy
    void close() {
        if (ds != null) {
            ds.close();
        }
    }
}
