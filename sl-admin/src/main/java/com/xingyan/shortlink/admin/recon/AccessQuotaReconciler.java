package com.xingyan.shortlink.admin.recon;

import com.xingyan.shortlink.common.route.RouteCacheContract;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * access_limit 对账：Redis Lua 扣减是权威值，本任务把它镜像进 {@code link_route.access_used}，
 * 让 Redis 丢数据时 jump 能按"上限 − 已用 − 缓冲"重建，而不是重新播种成满额。
 *
 * 放在管理面，数据面继续只写 Redis、不写业务表。快照用独立列而非 {@code route_json} 字段：
 * {@code route_json} 带 version、是缓存契约，每分钟一次的写会击穿 L1/L2。
 */
@Component
public class AccessQuotaReconciler {

    private static final Logger log = LoggerFactory.getLogger(AccessQuotaReconciler.class);

    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redis;
    private final MeterRegistry registry;
    private final boolean enabled;
    private final int chunk;

    public AccessQuotaReconciler(JdbcTemplate jdbc,
                                 StringRedisTemplate redis,
                                 MeterRegistry registry,
                                 @Value("${xsl.quota-reconcile.enabled:true}") boolean enabled,
                                 @Value("${xsl.quota-reconcile.chunk:500}") int chunk) {
        this.jdbc = jdbc;
        this.redis = redis;
        this.registry = registry;
        this.enabled = enabled;
        this.chunk = Math.max(chunk, 1);
    }

    /** 一轮对账的落库结果，供验收脚本断言。 */
    public record Summary(int tracked, int updated, int unchanged, int noKey) {
    }

    @Scheduled(fixedDelayString = "${xsl.quota-reconcile.interval-ms:60000}",
               initialDelayString = "${xsl.quota-reconcile.initial-delay-ms:20000}")
    public void scheduled() {
        if (!enabled) {
            return;
        }
        Summary s = reconcileOnce();
        if (s.updated() > 0) {
            log.info("[quota] 对账完成 tracked={} 回写={} 未变={} 无键={}", s.tracked(), s.updated(), s.unchanged(), s.noKey());
        }
    }

    public Summary reconcileOnce() {
        List<Object[]> targets = jdbc.query(
                "SELECT short_code, access_limit FROM short_link WHERE access_limit IS NOT NULL",
                (rs, i) -> new Object[]{rs.getString(1), rs.getInt(2)});
        int updated = 0;
        int unchanged = 0;
        int noKey = 0;
        for (int from = 0; from < targets.size(); from += chunk) {
            List<Object[]> part = targets.subList(from, Math.min(from + chunk, targets.size()));
            List<String> keys = new ArrayList<>(part.size());
            for (Object[] row : part) {
                keys.add(RouteCacheContract.accessCounterKey(String.valueOf(row[0])));
            }
            List<String> remains = redis.opsForValue().multiGet(keys);
            if (remains == null) {
                remains = List.of();
            }
            for (int i = 0; i < part.size(); i++) {
                String code = (String) part.get(i)[0];
                int limit = (Integer) part.get(i)[1];
                String raw = i < remains.size() ? remains.get(i) : null;
                Integer remain = parseRemain(raw);
                if (remain == null) {
                    // 键还没被创建（链接没被点过）、已被清走，或值读不出数：
                    // 这几种都算"没有可用的权威值"，保留上一次快照。按 0 写会把已耗配额复活成满额。
                    noKey++;
                    continue;
                }
                int used = Math.max(limit - remain, 0);
                int n = jdbc.update("UPDATE link_route SET access_used = ?, access_used_at = NOW() "
                        + "WHERE short_code = ? AND access_used <> ?", used, code, used);
                if (n > 0) {
                    updated++;
                } else {
                    unchanged++;
                }
            }
        }
        registry.counter("xsl_quota_reconcile_total", "result", "updated").increment(updated);
        registry.counter("xsl_quota_reconcile_total", "result", "unchanged").increment(unchanged);
        registry.counter("xsl_quota_reconcile_total", "result", "no_key").increment(noKey);
        registry.gauge("xsl_quota_reconcile_tracked", targets.size());
        return new Summary(targets.size(), updated, unchanged, noKey);
    }

    private static Integer parseRemain(String s) {
        if (s == null) {
            return null;
        }
        try {
            return Integer.valueOf(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
