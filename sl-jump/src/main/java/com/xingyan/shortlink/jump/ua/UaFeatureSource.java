package com.xingyan.shortlink.jump.ua;

import com.xingyan.shortlink.common.route.UaClassifier;
import com.xingyan.shortlink.common.route.UaContainer;
import com.xingyan.shortlink.common.route.UaDevice;
import com.xingyan.shortlink.common.route.UaFeature;
import com.xingyan.shortlink.common.route.UaFeatureContract;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * UA 特征表的快照源（DESIGN 6.2，M4-05）：让"这个串算哪个容器"变成一次运维动作，
 * 而不是改 yml → 重打镜像 → 重启两台 jump。
 *
 * <p>结构与 {@code RiskRuleSource} 同形（带 TTL 的内存快照 + last-known-good + 同一条失效广播），
 * 但**初值不是空表**：进程启动时先拿 {@code application.yml} 那份建好分类器，第一次读库成功才换掉。
 * 这条差别是刻意的——特征表读不到时若退回"空表"，所有流量都判成 {@code unknown}，
 * 动态路由会静默全走 default：症状是"微信流量为 0"，而看起来像运营问题。
 * 规则那边可以"没有规则就没有分数"，特征这边不能"没有特征就没有分类"。
 *
 * <p><b>"配错就起不来"这条约束没有取消，只是搬走了</b>（M2-32 原话依赖的是"特征随进程启动读进来"这个前提，
 * 热更新之后一天里可以改十次，启动时机不再覆盖变更）：
 * 写侧在 {@code UaFeatureService} 里整批校验，key 越出词汇表就 400 且库里一行不动；
 * 读侧遇到认不出的 key（库里可能躺着一条比当前枚举更老的数据）**跳过并计数**，
 * 因为跳转不能因为字典脏了就崩。新增一个类别仍然要动枚举，见 {@link UaFeatureContract}。
 *
 * <p>数据源<b>刻意不注册成 bean</b>（同 {@code DomainPolicy}/{@code RiskRuleSource}）：
 * Boot 的 {@code JdbcTemplateAutoConfiguration} 一见容器里有 {@code JdbcOperations} 就退让，
 * 分片主库那个 JdbcTemplate 反而会消失。连接超时 1.5s，字典库不可达不阻止启动。
 */
@Component
public class UaFeatureSource {

    private static final Logger log = LoggerFactory.getLogger(UaFeatureSource.class);
    private static final String SELECT =
            "SELECT dim, feature_key, tokens FROM " + UaFeatureContract.TABLE + " ORDER BY dim ASC, seq ASC";

    private final HikariDataSource ds;
    private final JdbcTemplate jdbc;
    private final long ttlMillis;
    private final MeterRegistry registry;

    private volatile UaClassifier current;
    private volatile long nextLoadAt;

    private final ReentrantLock refreshLock = new ReentrantLock();

    @Autowired
    public UaFeatureSource(@Value("${XSL_MYSQL_HOST:127.0.0.1}") String host,
                           @Value("${XSL_MYSQL_PORT:3307}") int port,
                           @Value("${XSL_MYSQL_USER:root}") String user,
                           @Value("${XSL_MYSQL_PASSWORD:}") String password,
                           @Value("${xsl.jump.ua.refresh-seconds:30}") int refreshSeconds,
                           UaClassifier ymlTable,
                           MeterRegistry registry) {
        this.registry = registry;
        this.current = ymlTable;
        this.ttlMillis = Math.max(1, refreshSeconds) * 1000L;
        HikariConfig cfg = new HikariConfig();
        cfg.setPoolName("xsl-ua-db");
        cfg.setJdbcUrl("jdbc:mysql://" + host + ":" + port + "/xsl_base"
                + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"
                + "&connectTimeout=2000&socketTimeout=3000");
        cfg.setUsername(user);
        cfg.setPassword(password);
        cfg.setMaximumPoolSize(2);
        cfg.setMinimumIdle(0);
        cfg.setConnectionTimeout(1500);
        cfg.setInitializationFailTimeout(-1);
        this.ds = new HikariDataSource(cfg);
        this.jdbc = new JdbcTemplate(ds);
        // contended 这一位在构造时就注册（值为 0 也要在 /actuator/prometheus 上读得到）：
        // 惰性注册会让"从没发生过"与"根本没埋点"长得一模一样，而 DESIGN 8.5 那条规矩要的是前者可分辨。
        registry.counter("xsl_jump_ua_snapshot_total", "result", "contended");
    }

    /** 测试用：给一个现成的 JdbcTemplate，跳过连接参数那一套；初值仍是 yml 那份。 */
    UaFeatureSource(JdbcTemplate jdbc, int refreshSeconds, UaClassifier initial, MeterRegistry registry) {
        this.ds = null;
        this.jdbc = jdbc;
        this.registry = registry;
        this.current = initial;
        this.ttlMillis = Math.max(1, refreshSeconds) * 1000L;
    }

    /** 测试用：一份永远不变的表，不建任何连接（{@code jdbc == null} 时 {@link #classifier()} 直接回它）。 */
    public static UaFeatureSource fixed(UaClassifier table, MeterRegistry registry) {
        UaFeatureSource s = new UaFeatureSource(null, 3600, table, registry);
        s.nextLoadAt = Long.MAX_VALUE;
        return s;
    }

    /**
     * 当前这份特征表。一次请求只该调一次并把它同时用于分类和 {@code feature_version}——
     * 取两次可能拿到不同版本，事件里记的就是"没参与这次判定的那一版"（{@code JumpChain} 按这个前提写）。
     */
    public UaClassifier classifier() {
        if (jdbc == null || System.currentTimeMillis() < nextLoadAt) {
            return current;
        }
        return reload();
    }

    /** 收到失效广播时调用：只把下次读取时间提前，不在订阅线程里查库（同 M3-02 那条经验）。 */
    public void invalidate() {
        nextLoadAt = 0L;
    }

    /**
     * 刷新只用一把**可跳过的锁**，不再把整个方法同步掉（M5-06，评审 F12）。
     *
     * <p>原来的 synchronized reload() 意味着：TTL 到点那一次（或收到广播那一次），
     * <b>有一个请求线程替全实例去查库，其余请求线程排在监视器上等它</b>。库正常时看不出来（几毫秒），
     * 库一慢就是一次全实例的延迟尖刺——本机把 MySQL 冻住实测，20 个并发请求会整批拖到驱动的
     * socketTimeout 那一档，而其中 19 个根本不需要等新快照。
     * <p>语义保持不变：读时刷新 + 广播加速，只是刷新的代价改由<b>抢到锁的那一次请求</b>付，
     * 别人宁可拿旧一分钟的规则继续判。观测位是 result="contended"：没有它，
     * "跳过刷新"与"刷新得很快"在指标上长得一样。它和"读不到沿用上一份"(stale) 分开计——
     * 后者是故障，前者是设计。
     */

    private UaClassifier reload() {
        if (System.currentTimeMillis() < nextLoadAt) {
            return current;
        }
        if (!refreshLock.tryLock()) {
            registry.counter("xsl_jump_ua_snapshot_total", "result", "contended").increment();
            return current;                        // 别人正在刷：旧快照够用，不在这里排队
        }
        try {
            return doReload();
        } finally {
            refreshLock.unlock();
        }
    }

    private synchronized UaClassifier doReload() {
        long now = System.currentTimeMillis();
        if (now < nextLoadAt) {
            return current;
        }
        nextLoadAt = now + ttlMillis;
        List<Row> rows;
        try {
            rows = jdbc.query(SELECT, (rs, i) -> new Row(rs.getString(1), rs.getString(2), rs.getString(3)));
        } catch (RuntimeException e) {
            registry.counter("xsl_jump_ua_snapshot_total", "result", "stale").increment();
            log.warn("[ua] 特征表读取失败，沿用上一份（fingerprint={}）：{}", current.fingerprint(), e.getMessage());
            return current;
        }
        UaClassifier next;
        try {
            next = compile(rows);
        } catch (RuntimeException e) {
            // 编译不出来就继续用旧的：宁可用旧特征判，也不要整条链路起不来
            registry.counter("xsl_jump_ua_snapshot_total", "result", "invalid").increment();
            log.warn("[ua] 特征表编译失败，沿用上一份（fingerprint={}）：{}", current.fingerprint(), e.getMessage());
            return current;
        }
        if (!next.fingerprint().equals(current.fingerprint())) {
            log.info("[ua] 特征表换版：{} → {}", current.fingerprint(), next.fingerprint());
        }
        current = next;
        return current;
    }

    private record Row(String dim, String key, String tokens) {
    }

    /**
     * 行 → 分类器。三条收口：认不出的 key 跳过并计数；同一 key 的多行把 token 并起来（库里只按
     * {@code (dim, seq)} 唯一，手工 SQL 写出的重复类别不该让字典失效）；某个 dim 编译完是空的
     * 就**整份不要**——半张表比旧表更糟，"设备全都判不出来"这种事在看板上没有痕迹。
     */
    private UaClassifier compile(List<Row> rows) {
        Map<String, List<UaFeature>> byDim = new LinkedHashMap<>();
        for (String dim : UaFeatureContract.DIMS) {
            byDim.put(dim, new ArrayList<>());
        }
        for (Row row : rows) {
            String dim = UaFeatureContract.dim(row.dim()).orElse(null);
            if (dim == null) {
                registry.counter("xsl_jump_ua_feature_unusable_total", "dim",
                        row.dim() == null ? "null" : row.dim().trim()).increment();
                continue;
            }
            String key = row.key() == null ? "" : row.key().trim().toLowerCase(Locale.ROOT);
            boolean known = dim.equals(UaFeatureContract.DIM_CONTAINER)
                    ? UaContainer.fromKey(key).isPresent()
                    : UaDevice.fromKey(key).isPresent();
            if (!known || row.tokens() == null || row.tokens().isBlank()) {
                registry.counter("xsl_jump_ua_feature_unusable_total", "dim", dim).increment();
                log.warn("[ua] 特征行不可用（{} / {}）：key 不在词汇表里或 tokens 为空，已跳过", dim, key);
                continue;
            }
            List<UaFeature> features = byDim.get(dim);
            List<String> tokens = split(row.tokens());
            int same = indexOfKey(features, key);
            if (same >= 0) {
                features.set(same, new UaFeature(key, merge(features.get(same).tokens(), tokens)));
            } else {
                features.add(new UaFeature(key, tokens));
            }
        }
        List<UaFeature> containers = byDim.get(UaFeatureContract.DIM_CONTAINER);
        List<UaFeature> devices = byDim.get(UaFeatureContract.DIM_DEVICE);
        if (containers.isEmpty() || devices.isEmpty()) {
            registry.counter("xsl_jump_ua_snapshot_total", "result", "empty").increment();
            log.warn("[ua] 特征表里 container={} device={} 条，某一边是空的——沿用上一份",
                    containers.size(), devices.size());
            return current;
        }
        registry.counter("xsl_jump_ua_snapshot_total", "result", "fresh").increment();
        return new UaClassifier(containers, devices);
    }

    private static int indexOfKey(List<UaFeature> features, String key) {
        for (int i = 0; i < features.size(); i++) {
            if (features.get(i).key().equals(key)) {
                return i;
            }
        }
        return -1;
    }

    private static List<String> merge(List<String> a, List<String> b) {
        Set<String> all = new LinkedHashSet<>(a);
        all.addAll(b);
        return new ArrayList<>(all);
    }

    private static List<String> split(String raw) {
        List<String> out = new ArrayList<>();
        for (String part : raw.split(",")) {
            String v = part.trim().toLowerCase(Locale.ROOT);
            if (!v.isEmpty()) {
                out.add(v);
            }
        }
        return out;
    }

    @PreDestroy
    void close() {
        if (ds != null) {
            ds.close();
        }
    }
}
