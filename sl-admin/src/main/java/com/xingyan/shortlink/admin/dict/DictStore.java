package com.xingyan.shortlink.admin.dict;

import com.xingyan.shortlink.admin.link.BizException;
import com.xingyan.shortlink.admin.link.XslBase;
import com.xingyan.shortlink.common.error.ErrorCode;
import com.xingyan.shortlink.common.risk.RiskContract;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 全局字典整体替换的共用骨架：事务内重写 → 比对指纹 → 变了才广播 → 计数。
 * 两张字典（评分规则、UA 特征表）只有 SQL 与行形状不同，踩的坑一样：中途失败留半份、
 * 内容没变也广播、把 noop 和 applied 混成一个数。
 */
public final class DictStore {

    private static final Logger log = LoggerFactory.getLogger(DictStore.class);

    private final JdbcTemplate base;
    private final StringRedisTemplate redis;
    private final MeterRegistry registry;
    private final String metric;
    private final String tag;

    public DictStore(JdbcTemplate base, StringRedisTemplate redis, MeterRegistry registry, String metric, String tag) {
        this.base = base;
        this.redis = redis;
        this.registry = registry;
        this.metric = metric;
        this.tag = tag;
    }

    /**
     * 整体替换：事务内重写 → 比对指纹 → 变了才广播 → 计数。
     * {@code rowsKey} 是响应里放表内容的字段名；{@code fingerprint} 用来回答"这次提交到底改了没有"；
     * {@code writes} 收到的是事务里那份模板。
     */
    public Map<String, Object> replaceAll(String rowsKey, Function<List<Map<String, Object>>, String> fingerprint,
                                          Consumer<JdbcTemplate> writes, Supplier<List<Map<String, Object>>> lister,
                                          int submitted) {
        String before = fingerprint.apply(lister.get());
        XslBase.writeAtomically(base, writes);
        List<Map<String, Object>> after = lister.get();
        String now = fingerprint.apply(after);
        boolean changed = !now.equals(before);
        if (changed) {
            notifyChanged();
        }
        registry.counter(metric, "result", changed ? "applied" : "noop").increment();
        log.info("{} 整体替换：{} 行，version {} → {}，广播 {}", tag, submitted, before, now, changed ? "已发" : "无需发");
        return Map.of("changed", changed, rowsKey, after, "version", now);
    }

    /** 校验没过：整批拒绝（400），库里一行不动。两张字典同一个错误形状。 */
    public static BizException invalid(String message) {
        return new BizException(ErrorCode.VALIDATION_FAILED, HttpStatus.BAD_REQUEST, message);
    }

    /** 自己开的连接池随进程关闭；外部注入进来的模板归注入方管。 */
    public static void closeOwnPool(JdbcTemplate base) {
        if (base.getDataSource() instanceof HikariDataSource ds) {
            ds.close();
        }
    }

    /** 校验没过：库里一行未动，但这一位要能数出来。 */
    public void countRejected() {
        registry.counter(metric, "result", "rejected").increment();
    }

    /** 广播买到的是"下一击就用新快照"，不是"所有实例已更新"；它不在正确性链路上，丢了由 TTL 自愈。 */
    private void notifyChanged() {
        try {
            redis.convertAndSend(RiskContract.EVICT_CHANNEL, RiskContract.EVICT_PAYLOAD);
        } catch (RuntimeException e) {
            log.warn("{} 失效广播发送失败（内容已保存，jump 侧到 refresh-seconds 上限后自行刷新）：{}", tag, e.getMessage(), e);
        }
    }
}
