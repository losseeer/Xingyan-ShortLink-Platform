package com.xingyan.shortlink.jump.dict;

import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.concurrent.locks.ReentrantLock;

/**
 * 读时刷新的字典快照：TTL 到点或被失效广播叫醒时，只有一个请求线程去查库，其余拿上一份立刻返回。
 * 下次读取时间在查询之前就被推到未来，所以后到的请求在 {@link #value()} 就短路，不排在这把锁上。
 * {@code result="contended"}（设计行为）与 {@code stale}（读库失败沿用上一份）分开计：
 * 混在一起就分不清「延迟没起来」是短路生效还是根本没触发刷新。
 */
public abstract class RefreshedSnapshot<T> {

    private final String metric;
    private final long ttlMillis;
    private final ReentrantLock refreshLock = new ReentrantLock();

    /** 子类用它读库；为 null 表示值已固定（测试注入的那条路）。 */
    protected final JdbcTemplate jdbc;
    protected final MeterRegistry registry;
    protected volatile T current;
    private volatile long nextLoadAt;

    protected RefreshedSnapshot(JdbcTemplate jdbc, MeterRegistry registry, int refreshSeconds, String metric, T initial) {
        this.jdbc = jdbc;
        this.registry = registry;
        this.metric = metric;
        this.ttlMillis = Math.max(1, refreshSeconds) * 1000L;
        this.current = initial;
        // 构造时就注册：值通常为 0 也要读得到，惰性注册会让"从没发生过"与"根本没埋点"同形
        registry.counter(metric, "result", "contended");
    }

    /** 当前这份值；到期时由抢到锁的那个调用线程刷新。{@code jdbc} 为 null 表示值已固定。 */
    protected T value() {
        if (jdbc == null || System.currentTimeMillis() < nextLoadAt) {
            return current;
        }
        if (!refreshLock.tryLock()) {
            registry.counter(metric, "result", "contended").increment();
            return current;
        }
        try {
            return refresh();
        } finally {
            refreshLock.unlock();
        }
    }

    /** 收到失效广播时调用：把下次读取时间提前到"现在"，不在订阅线程里做 IO。 */
    public void invalidate() {
        nextLoadAt = 0L;
    }

    /** 固定一份值并停止刷新（测试用）。 */
    protected void freeze(T value) {
        current = value;
        nextLoadAt = Long.MAX_VALUE;
    }

    /** 自己开的连接池随进程一起关；注入进来的外部 DataSource 归调用方管。 */
    @PreDestroy
    void close() {
        if (jdbc != null && jdbc.getDataSource() instanceof HikariDataSource ds) {
            ds.close();
        }
    }

    private synchronized T refresh() {
        long now = System.currentTimeMillis();
        if (now < nextLoadAt) {
            return current;                     // 已被别的线程刷过
        }
        nextLoadAt = now + ttlMillis;
        current = load();
        return current;
    }

    /** 读库并编译。读不到或编不出时返回 {@link #current()} 并自行计数，不许抛穿请求线程。 */
    protected abstract T load();
}
