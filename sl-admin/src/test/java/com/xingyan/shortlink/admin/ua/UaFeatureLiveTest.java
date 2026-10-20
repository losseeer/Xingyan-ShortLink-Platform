package com.xingyan.shortlink.admin.ua;

import com.xingyan.shortlink.admin.link.BizException;
import com.xingyan.shortlink.common.error.ErrorCode;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import com.xingyan.shortlink.admin.support.RedisTest;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * UA 特征表的写侧与校验（M4-05，DESIGN 6.2）。活体：连本机 xsl_base（缺口令或库不可达则跳过）。
 *
 * <p>这一格迁移把"配错就起不来"换成了"配错就存不进"，所以<b>校验器就是全部护栏</b>：
 * jump 侧对认不出的 key 只会"计数 + 跳过"，一条 {@code feature_key=instgrma} 落库之后的表现是
 * "这一类流量全变成 unknown"，接口上全是绿的。那种失败必须拦在写入之前，
 * 而且报错要指到点上（"不在词汇表里"后面必须跟着可用值，否则运维只能来问人）。
 */
class UaFeatureLiveTest {

    private static JdbcTemplate jdbc;
    private static UaFeatureService service;
    private List<UaFeatureService.RowForm> seedForms;

    @BeforeEach
    void up() {
        String password = System.getenv("XSL_MYSQL_PASSWORD");
        assumeTrue(password != null && !password.isBlank(), "缺 XSL_MYSQL_PASSWORD（make verify 会从 .env 注入）");
        assumeTrue(portOpen(), "MySQL 3307 不可达");
        if (service == null) {
            HikariDataSource ds = com.xingyan.shortlink.admin.link.XslBase.open(
                    "127.0.0.1", 3307, "root", password, "xsl-ua-feature-test");
            ds.setConnectionTimeout(4000);
            jdbc = new JdbcTemplate(ds);
            LettuceConnectionFactory cf = RedisTest.local();
            cf.afterPropertiesSet();
            StringRedisTemplate redis = new StringRedisTemplate(cf);
            redis.afterPropertiesSet();
            service = new UaFeatureService(jdbc, redis, new SimpleMeterRegistry());
        }
        Integer n = jdbc.queryForObject("SELECT count(*) FROM information_schema.tables"
                + " WHERE table_schema='xsl_base' AND table_name='ua_feature'", Integer.class);
        assumeTrue(n != null && n == 1, "ua_feature 还没建（先 make db-init）");
        seedForms = toForms(service.list());
    }

    private static boolean portOpen() {
        try (java.net.Socket s = new java.net.Socket()) {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", 3307), 800);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @AfterEach
    void restore() {
        if (service != null && seedForms != null) {
            service.replaceAll(seedForms);
        }
    }

    @Test
    void seedCarriesTheShippedYmlTable() {
        List<Map<String, Object>> rows = service.list();
        assertEquals(8, rows.size(), "种子里 5 个容器 + 3 类设备：这一份必须与 application.yml 逐条对得上，"
                + "否则「读库成功」反而让判定变严或变松");
        assertEquals(5, count(rows, "container"));
        assertEquals(3, count(rows, "device"));
        assertTrue(rows.stream().allMatch(r -> !"unknown".equals(r.get("key"))),
                "unknown 是兜底值，不该由表来指定");
    }

    @Test
    void invalidBatchesAreRejectedWholeBatchAndNothingIsWritten() {
        int before = service.list().size();
        assertMessageContains(List.of(row("browser", 10, "wechat", "micromessenger")), "dim 'browser' 不认识");
        assertMessageContains(List.of(row("container", 10, "instagram", "instagram")), "不在词汇表里");
        assertMessageContains(List.of(row("container", 10, "ios", "iphone")), "不在词汇表里",
                "词汇表按维度分开：ios 是 device 的合法值，放进 container 维度同样是配错");
        assertMessageContains(List.of(row("container", 10, "unknown", "x")), "兜底值");
        assertMessageContains(List.of(row("container", 10, "wechat", "  ")), "至少一个 token");
        assertMessageContains(List.of(row("container", 10, "wechat", "micromessenger"),
                row("container", 10, "douyin", "douyin")), "seq 10 用了两次");
        assertMessageContains(List.of(row("container", 10, "wechat", "micromessenger"),
                row("container", 20, "wechat", "weixin")), "出现两次");
        assertMessageContains(devicesOnly(), "里没有 container 维度");
        assertMessageContains(List.of(), "不能整体置空");
        assertEquals(before, service.list().size(), "任一行非法就整批不落库（半张特征表是最难查的状态）");
    }

    @Test
    void replaceAddsRemovesAndReportsChangedOnlyWhenContentMoved() {
        List<UaFeatureService.RowForm> tweaked = seedForms.stream()
                .map(f -> f.key().equals("alipay")
                        ? new UaFeatureService.RowForm(f.dim(), f.seq(), f.key(), f.tokens() + ",xsl-e2e-flag")
                        : f)
                .toList();
        assertEquals(true, service.replaceAll(tweaked).get("changed"),
                "加了一段 token 就该报 changed=true（并触发一次失效广播，jump 侧下一击就用新表）");
        assertTrue(tokensOf("alipay").contains("xsl-e2e-flag"));

        assertEquals(false, service.replaceAll(tweaked).get("changed"),
                "重复提交同一份不该报 changed=true——否则每次保存都白刷两台的快照");

        List<UaFeatureService.RowForm> withoutWeibo = tweaked.stream()
                .filter(f -> !f.key().equals("weibo")).toList();
        Map<String, Object> removed = service.replaceAll(withoutWeibo);
        assertEquals(true, removed.get("changed"), "整体替换的语义包含删除：没提交的那一行要真的走掉");
        assertEquals(-1, seqOf("weibo"), "weibo 那一行应当已被删除——去掉一个类别就是不再提交它，没有 DELETE 端点");
        assertNotEquals(null, removed.get("version"));
    }

    private int seqOf(String key) {
        return service.list().stream().filter(r -> key.equals(r.get("key")))
                .map(r -> ((Number) r.get("seq")).intValue()).findFirst().orElse(-1);
    }

    private String tokensOf(String key) {
        return service.list().stream().filter(r -> key.equals(r.get("key")))
                .map(r -> (String) r.get("tokens")).findFirst().orElse("");
    }

    private static int count(List<Map<String, Object>> rows, String dim) {
        return (int) rows.stream().filter(r -> dim.equals(r.get("dim"))).count();
    }

    /** 只提交 device 维度那几行：那会把 container 维度整体清空，必须挡住（空表＝所有流量判 unknown）。 */
    private List<UaFeatureService.RowForm> devicesOnly() {
        return seedForms.stream().filter(f -> f.dim().equals("device")).toList();
    }

    private static List<UaFeatureService.RowForm> toForms(List<Map<String, Object>> rows) {
        return rows.stream().map(r -> new UaFeatureService.RowForm((String) r.get("dim"),
                ((Number) r.get("seq")).intValue(), (String) r.get("key"), (String) r.get("tokens"))).toList();
    }

    private static UaFeatureService.RowForm row(String dim, int seq, String key, String tokens) {
        return new UaFeatureService.RowForm(dim, seq, key, tokens);
    }

    private void assertMessageContains(List<UaFeatureService.RowForm> rows, String fragment) {
        assertMessageContains(rows, fragment, null);
    }

    private void assertMessageContains(List<UaFeatureService.RowForm> rows, String fragment, String why) {
        BizException e = assertThrows(BizException.class, () -> service.replaceAll(rows), why);
        assertEquals(ErrorCode.VALIDATION_FAILED, e.getErrorCode(), "必须是 400 那一类，不是 500");
        assertTrue(e.getMessage().contains(fragment), "报错要指到点上，实际：" + e.getMessage());
    }
}
