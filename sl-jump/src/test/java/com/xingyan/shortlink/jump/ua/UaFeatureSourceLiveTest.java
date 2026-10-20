package com.xingyan.shortlink.jump.ua;

import com.xingyan.shortlink.common.route.UaClassifier;
import com.xingyan.shortlink.common.route.UaContainer;
import com.xingyan.shortlink.common.route.UaDevice;
import com.xingyan.shortlink.common.route.UaFeature;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 特征表快照源（M4-05，DESIGN 6.2）。活体：本机 xsl_base 不可达或缺口令则跳过。
 *
 * <p>这一格的全部风险都在"改了没生效"这一类，而它在接口上不出声：
 * ① 加一个 token 后<b>不重启</b>就要能判出来（否则这一格等于没做，"月度更新"还是要发版）；
 * ② 版本必须跟着变（否则 {@code feature_version} 只是装饰，事后查不到"这批点击是哪版特征判的"）；
 * ③ 认不出的 key 要跳过并计数，而不是让整份表作废；
 * ④ 某一边空了要<b>沿用上一份</b>——半张表比旧表糟，"设备全都判不出来"在看板上没有痕迹。
 *
 * <p>测试会短暂改动 {@code xsl_base.ua_feature}（加一段 token、删掉一个维度）。此时部署中的 jump
 * 实例也可能读到：①③ 与它们的行为一致（本来就是同一段代码），④ 让它们沿用旧表——
 * 这正是这条断言要证明的事，所以不会造成误判。每个用例都在 {@code finally} 里把种子放回。
 */
class UaFeatureSourceLiveTest {

    /** 种子表就是 05-ua-feature.sql 那 8 行；这里写死一份用于复原，免得复原又依赖被测的那张表。 */
    private static final String[][] SEED = {
            {"container", "10", "wechat", "micromessenger"},
            {"container", "20", "douyin", "douyin,aweme"},
            {"container", "30", "qq", "qq/,mqqbrowser,qqbrowser"},
            {"container", "40", "weibo", "__weibo,weibo"},
            {"container", "50", "alipay", "alipayclient"},
            {"device", "10", "ios", "iphone,ipad,ipod"},
            {"device", "20", "android", "android"},
            {"device", "30", "desktop", "windows nt,macintosh,x11,linux"},
    };
    /** 只在测试里出现的新串：真实 UA 里没有它，所以"判出来了"只可能来自这次改动。 */
    private static final String NEW_TOKEN = "xsl-e2e-flag";
    private static final String PROBE_UA = "Mozilla/5.0 (Linux; Android 13) " + NEW_TOKEN + "/1.0";

    private static JdbcTemplate jdbc;
    private SimpleMeterRegistry registry;
    private UaFeatureSource source;

    @BeforeAll
    static void connect() {
        String password = System.getenv("XSL_MYSQL_PASSWORD");
        assumeTrue(password != null && !password.isBlank(), "缺 XSL_MYSQL_PASSWORD（make verify 会从 .env 注入）");
        com.zaxxer.hikari.HikariConfig cfg = new com.zaxxer.hikari.HikariConfig();
        cfg.setPoolName("xsl-ua-source-test");
        cfg.setJdbcUrl("jdbc:mysql://127.0.0.1:3307/xsl_base"
                + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai");
        cfg.setUsername("root");
        cfg.setPassword(password);
        cfg.setMaximumPoolSize(2);
        cfg.setConnectionTimeout(4000);
        cfg.setInitializationFailTimeout(-1);
        jdbc = new JdbcTemplate(new com.zaxxer.hikari.HikariDataSource(cfg));
    }

    @BeforeEach
    void up() {
        assumeTrue(jdbc != null);
        Integer n = jdbc.queryForObject("SELECT count(*) FROM information_schema.tables"
                + " WHERE table_schema='xsl_base' AND table_name='ua_feature'", Integer.class);
        assumeTrue(n != null && n == 1, "ua_feature 还没建（先 make db-init）");
        registry = new SimpleMeterRegistry();
        // 初值是"yml 那份"：一张最小但合法的表，用来证明"读库成功之前也能判"
        UaClassifier fromYml = new UaClassifier(
                List.of(new UaFeature("wechat", List.of("micromessenger"))),
                List.of(new UaFeature("android", List.of("android"))));
        source = new UaFeatureSource(jdbc, 3600, fromYml, registry);   // TTL 给长：本文件测的是 invalidate()
    }

    @AfterEach
    void restore() {
        if (jdbc != null) {
            restoreSeed();
        }
    }

    private void restoreSeed() {
        jdbc.update("DELETE FROM ua_feature");
        for (String[] row : SEED) {
            jdbc.update("INSERT INTO ua_feature (dim, seq, feature_key, tokens) VALUES (?,?,?,?)",
                    row[0], Integer.parseInt(row[1]), row[2], row[3]);
        }
        source.invalidate();
    }

    @Test
    void readsSeededTableAndCountsTheRead() {
        UaClassifier ua = source.classifier();
        assertEquals(UaContainer.WECHAT, ua.container("MicroMessenger/8.0.40"));
        assertEquals(UaDevice.IOS, ua.device("iPhone; CPU iPhone OS 16_6"));
        assertEquals(1.0, registry.get("xsl_jump_ua_snapshot_total").tag("result", "fresh").counter().count(),
                "读到必须留痕：没读过的表与读不到的表在指标上要能分开");
        assertNotEquals("00000000", ua.fingerprint());
    }

    @Test
    void newTokenTakesEffectWithoutRestartAndBumpsTheVersion() {
        String v0 = source.classifier().fingerprint();
        assertEquals(UaContainer.UNKNOWN, source.classifier().container(PROBE_UA),
                "改之前这个串谁也认不出——所以改完之后认出它，只可能是这次改动的效果");

        jdbc.update("UPDATE ua_feature SET tokens = CONCAT(tokens, ',', ?) WHERE dim = 'container' AND feature_key = 'alipay'",
                NEW_TOKEN);
        assertEquals(v0, source.classifier().fingerprint(),
                "没收到失效广播前 TTL 内还是旧表（否则每请求查库，跳转路径多一次往返）");

        source.invalidate();
        UaClassifier ua = source.classifier();
        assertEquals(UaContainer.ALIPAY, ua.container(PROBE_UA), "加一段 token 不该要重启和重打镜像");
        assertNotEquals(v0, ua.fingerprint(), "表换了版本却没换指纹，feature_version 就是装饰");
        assertEquals(UaDevice.ANDROID, ua.device(PROBE_UA), "另一边的判定不该被这次改动带跑");
    }

    @Test
    void unknownKeyIsSkippedAndCounted() {
        String v0 = source.classifier().fingerprint();
        jdbc.update("INSERT INTO ua_feature (dim, seq, feature_key, tokens) VALUES ('container', 900, 'instagram', 'instagram')");
        source.invalidate();
        UaClassifier ua = source.classifier();
        assertEquals(UaContainer.WECHAT, ua.container("MicroMessenger/8.0.40"),
                "认不出的那一行只能被跳过，不能让整份表作废");
        assertEquals(v0, ua.fingerprint(),
                "跳过之后编译结果与改动前逐字节相同——否则事后看 feature_version 会以为换过一次特征");
        assertEquals(1.0, registry.get("xsl_jump_ua_feature_unusable_total").tag("dim", "container").counter().count(),
                "静默跳过必须可数（沿用 M2-36 那条路由规则的做法）");
    }

    @Test
    void emptiedDimensionKeepsTheWholePreviousTable() {
        UaClassifier before = source.classifier();
        assertEquals(UaDevice.DESKTOP, before.device("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7)"));
        try {
            jdbc.update("DELETE FROM ua_feature WHERE dim = 'device'");
            source.invalidate();
            assertSame(before, source.classifier(),
                    "一边空了就整份沿用旧的：装下半张表会让那个维度全都判 unknown，而动态路由会静默全走 default");
            assertEquals(1.0, registry.get("xsl_jump_ua_snapshot_total").tag("result", "empty").counter().count());
        } finally {
            restoreSeed();
        }
        assertEquals(UaDevice.DESKTOP, source.classifier().device("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7)"),
                "复原后必须马上又能判——留痕不能只停在指标上");
    }
}
