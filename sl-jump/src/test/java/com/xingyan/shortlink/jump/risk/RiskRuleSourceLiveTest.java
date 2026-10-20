package com.xingyan.shortlink.jump.risk;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 规则快照源（M4-03，DESIGN 5.3/8.4）。活体：本机 xsl_base 不可达或缺口令则跳过。
 *
 * <p>这里验的是三件"错了不会报错"的事：
 * ① 表改了以后<b>要</b>换版本（不换就等于规则从来没生效）；
 * ② 认不出的 rule_type 要<b>计数并跳过</b>而不是让整份快照作废；
 * ③ 一次读取要留下 {@code xsl_jump_risk_snapshot_total{result="fresh"}} 这个痕迹——
 * 没有它，"jump 到底有没有在读规则表"只能靠猜（M3-02 定的规矩：写下的指标必须被读到过）。
 *
 * <p>测试期间库里会短暂出现一行 {@code bogus_type}。此时<b>部署中的 jump 实例也会读到它</b>，
 * 行为与这里断言的一致：跳过 + 计数，不影响任何一条真实判定（这正是"跳过而不是炸"的意义）。
 */
class RiskRuleSourceLiveTest {

    private static JdbcTemplate jdbc;
    private SimpleMeterRegistry registry;
    private RiskRuleSource source;

    @BeforeAll
    static void connect() {
        String password = System.getenv("XSL_MYSQL_PASSWORD");
        assumeTrue(password != null && !password.isBlank(), "缺 XSL_MYSQL_PASSWORD（make verify 会从 .env 注入）");
        HikariConfig cfg = new HikariConfig();
        cfg.setPoolName("xsl-risk-source-test");
        cfg.setJdbcUrl("jdbc:mysql://127.0.0.1:3307/xsl_base"
                + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai");
        cfg.setUsername("root");
        cfg.setPassword(password);
        cfg.setMaximumPoolSize(2);
        cfg.setConnectionTimeout(4000);
        cfg.setInitializationFailTimeout(-1);
        HikariDataSource ds = new HikariDataSource(cfg);
        jdbc = new JdbcTemplate(ds);
    }

    @BeforeEach
    void up() {
        assumeTrue(jdbc != null);
        Integer n = jdbc.queryForObject("SELECT count(*) FROM information_schema.tables"
                + " WHERE table_schema='xsl_base' AND table_name='risk_rule'", Integer.class);
        assumeTrue(n != null && n == 1, "risk_rule 还没建（先 make db-init）");
        registry = new SimpleMeterRegistry();
        source = new RiskRuleSource(jdbc, 3600, registry);     // TTL 给长：本文件测的是 invalidate()，不是过期
    }

    @AfterEach
    void restore() {
        if (jdbc == null) {
            return;
        }
        jdbc.update("DELETE FROM risk_rule WHERE rule_type = 'bogus_type'");
        jdbc.update("UPDATE risk_rule SET score = 20 WHERE rule_type = 'ua_headless'");
        source.invalidate();
    }

    @Test
    void readsOnlyEnabledRulesAndCountsTheRead() {
        RiskRuleSource.Snapshot s = source.snapshot();
        assertEquals(2, s.rules().size(), "种子里只有 rate_over 与 ua_headless 是启用的");
        assertNotEquals("none", s.version());
        assertEquals(1.0, registry.get("xsl_jump_risk_snapshot_total").tag("result", "fresh").counter().count(),
                "读到必须留痕：没被读过的规则表与读不到的规则表在指标上要能分开");
    }

    @Test
    void invalidatePicksUpAChangedScore() {
        String v0 = source.snapshot().version();
        jdbc.update("UPDATE risk_rule SET score = 22 WHERE rule_type = 'ua_headless'");
        assertEquals(v0, source.snapshot().version(), "没收到失效广播前，TTL 内就该还是旧快照（否则每请求查库）");
        source.invalidate();
        RiskRuleSource.Snapshot s = source.snapshot();
        assertNotEquals(v0, s.version(), "invalidate 之后必须换新版本");
        assertEquals(22, s.rules().stream().filter(r -> r.type().key().equals("ua_headless"))
                .findFirst().orElseThrow().score());
    }

    @Test
    void unknownRuleTypeIsSkippedAndCounted() {
        int before = source.snapshot().rules().size();
        jdbc.update("INSERT INTO risk_rule (rule_type, match_value, score, priority, enabled)"
                + " VALUES ('bogus_type', '', 5, 900, 1)");
        source.invalidate();
        RiskRuleSource.Snapshot s = source.snapshot();
        assertEquals(before, s.rules().size(), "认不出的类型只能被跳过，不能让整份快照作废");
        assertEquals(1.0, registry.get("xsl_jump_risk_rule_unusable_total").tag("type", "bogus_type").counter().count());
        assertTrue(s.version().length() == 8, "版本仍是同一套短哈希，不会因为跳过了东西就变成空");
    }
}
