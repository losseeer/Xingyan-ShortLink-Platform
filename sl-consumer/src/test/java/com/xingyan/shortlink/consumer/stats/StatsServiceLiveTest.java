package com.xingyan.shortlink.consumer.stats;

import com.xingyan.shortlink.common.event.ClickEvent;
import com.xingyan.shortlink.consumer.clickhouse.ClickHouseWriter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 看板四条只读查询的活体验收（compose ClickHouse @8123，不可达则跳过）。
 *
 * 自己插一批形状已知的点击（13 行、13 个不同 ip_hash），要求四条查询报出同一批已知的数，
 * 即"看板与直查一致"在服务层的版本。
 *
 * 埋三行分数与位不一致的样本：公式改读位后只有这种行才测得出东西，全一致时两套公式给同一个数就成了自证。
 * 期望值手算硬编码、不用 SQL 反推，否则两边引用同一条式子测不出公式错。
 *
 * 用私有租户数字而非 seed 的 1001：本机 CH 有历史演示数据，按 1001 查出的聚合值不是确定数。
 */
class StatsServiceLiveTest {

    private static final DateTimeFormatter F = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final long TENANT = 910_000_000L + Math.abs(System.nanoTime() % 1000);
    private static final String CODE = "st" + Long.toString(Math.abs(System.nanoTime() % 100_000_000L), 36);
    private static final String CAMPAIGN = "cp-stats-" + CODE;
    private static final String CHANNEL = "ch-stats-" + CODE;

    private static ClickHouseWriter ch;
    private static StatsService stats;

    @BeforeAll
    static void up() throws Exception {
        assumeTrue(portOpen(), "ClickHouse 8123 不可达");
        // 同 ClickPipelineLiveTest：缺口令要跳过，别拿空串去连出一条 403 假故障
        String password = System.getenv("XSL_CH_PASSWORD");
        assumeTrue(password != null && !password.isBlank(), "缺 XSL_CH_PASSWORD（make verify 会从 .env 注入）");
        ch = new ClickHouseWriter("http://localhost:8123/", "xsl_app", password, "xsl");
        stats = new StatsService(ch, 24, 31);

        long now = System.currentTimeMillis() / 1000;
        // 六类形状，逐行是 (flags, score, is_bot)，容器 device_type 单独给；前 6 行落在上一分钟，后 6 行在这一分钟：
        //   0-5  干净        flags=0 score=0  bot=0 wechat
        //   6-7  被频控拦下  flags=1 score=25 bot=0 wechat
        //   8    拦下但零分  flags=1 score=0  bot=0 wechat   ← 公式若还读分数，这一行会被算成 valid
        //   9-10 高分没被拦  flags=2 score=50 bot=0 wechat   ← 公式若还读分数，这两行会被算成 blocked
        //   11   疑似刷量    flags=6 score=40 bot=1 unknown
        //   12   又拦又刷    flags=7 score=65 bot=1 unknown  ← 同时进 blocked 与 bot 两档
        List<ClickEvent> events = new ArrayList<>();
        int[][] shapes = {
                {0, 0, 0}, {0, 0, 0}, {0, 0, 0}, {0, 0, 0}, {0, 0, 0}, {0, 0, 0},
                {1, 25, 0}, {1, 25, 0}, {1, 0, 0}, {2, 50, 0}, {2, 50, 0}, {6, 40, 1}, {7, 65, 1},
        };
        for (int i = 0; i < shapes.length; i++) {
            events.add(event(i, i < 6 ? now - 90 : now, shapes[i][1], shapes[i][0], shapes[i][2],
                    i <= 10 ? "wechat" : "unknown"));
        }
        ch.writeBatch(events);

        // 等这批真的可见：async_insert 已 wait=1，但"POST 返回"与"FINAL 读得到"之间仍有毫秒级窗口，不等会拿到随机结果
        String from = F.format(LocalDateTime.now().minusSeconds(900));
        String to = F.format(LocalDateTime.now().plusSeconds(120));
        for (int i = 0; i < 20; i++) {
            if (directCount(from, to) == 13L) {
                return;
            }
            Thread.sleep(500);
        }
        assertEquals(13L, directCount(from, to), "写入后 10s 内直查应该能数到 13 行");
    }

    @AfterAll
    static void clean() {
        if (ch != null && portOpen()) {
            try {
                ch.execute("ALTER TABLE xsl.click_event DELETE WHERE short_code = '" + CODE + "'");
            } catch (Exception ignored) {
                // 收尾失败不该把测试判红；隔离串本身不会污染别人的查询
            }
        }
    }

    private static boolean portOpen() {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", 8123), 800);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static ClickEvent event(int i, long ts, int riskScore, int riskFlags, int isBot, String deviceType) {
        ClickEvent e = new ClickEvent();
        e.setEventId(UUID.randomUUID().toString());
        e.setShortCode(CODE);
        e.setClickId("c-stats-" + i + "-" + CODE);
        e.setClickTime(ts);
        e.setIpHash("stats-ip-" + CODE + "-" + i);
        e.setUserAgent("Mozilla/5.0 (stats-live-test)");
        e.setReferer("");
        e.setDeviceType(deviceType);
        e.setOs("desktop");
        e.setProvince("");
        e.setCity("");
        e.setChannelId(CHANNEL);
        e.setCampaignId(CAMPAIGN);
        e.setPromoterId("pr-stats");
        e.setUtmParams("{}");
        e.setRiskScore(riskScore);
        e.setRiskFlags(riskFlags);
        e.setIsBot(isBot);
        // 判定依据的版本也要有值：只测公式，给一个固定串（真实链路里它是 ua-…+rs-…）
        e.setFeatureVersion("ua-statslive+rs-statslive");
        e.setTenantId(TENANT);
        return e;
    }

    /** 与四条接口无关的一条直查：用来确认"数据已经能读到"，再开始断言服务给的数。 */
    private static long directCount(String from, String to) throws IOException, InterruptedException {
        return ClickHouseWriter.longOf(ch.scalar("SELECT count() FROM xsl.click_event FINAL WHERE short_code = '"
                + CODE + "' AND click_time >= '" + from + "' AND click_time < '" + to + "'"));
    }

    private static StatsWindow minuteWindow() {
        return stats.resolveWindow(F.format(LocalDateTime.now().minusMinutes(15)),
                F.format(LocalDateTime.now().plusMinutes(2)), "minute");
    }

    private static long num(Map<?, ?> row, String key) {
        return ClickHouseWriter.longOf(row.get(key));
    }

    private static String str(Map<?, ?> row, String key) {
        Object v = row.get(key);
        return v == null ? "" : v.toString();
    }

    @SuppressWarnings("unchecked")
    private static Map<?, ?> child(Map<String, Object> data, String key) {
        return (Map<?, ?>) data.get(key);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<?, ?>> list(Map<String, Object> data, String key) {
        return (List<Map<?, ?>>) data.get(key);
    }

    @Test
    void totalsMatchTheKnownShapeOfWhatWasWritten() throws Exception {
        Map<String, Object> data = stats.linkStats(CODE, minuteWindow());
        Map<?, ?> totals = child(data, "totals");
        assertEquals(13L, num(totals, "pv"), "pv 就是写进去的 13 击");
        assertEquals(8L, num(totals, "valid_pv"), "valid_pv = is_bot=0 且没有 bit0：6 击干净 + 2 击高分但没被拦（旧公式这里会是 7）");
        assertEquals(4L, num(totals, "blocked_pv"), "blocked_pv = bit0=1 的四行（旧公式这里会是 5，因为两行 score=50 也被算进来）");
        assertEquals(2L, num(totals, "bot_pv"), "bot_pv = is_bot=1：这一格起它不再恒 0，恒 0 才是需要解释的状态");
        assertEquals(13L, num(totals, "uv"), "十三个不同 ip_hash ⇒ uv 精确等于 13");
        // valid+blocked+bot 大于 pv：flags=7 那行同时落在 blocked 与 bot（valid 已排除它）；
        // 钉住这关系，页面就不会被画成"相加等于总数"的漏斗。
        assertEquals(14L, num(totals, "valid_pv") + num(totals, "blocked_pv") + num(totals, "bot_pv"),
                "valid+blocked+bot 应比 pv 多 1（那一行又拦又刷）");
        // 自检样本有无区分力：把按分数的旧公式代回同一批数据，必须给出不一样，否则这些数字两套公式都成立等于没测。
        long legacyBlocked = ClickHouseWriter.longOf(ch.scalar(
                "SELECT countIf(risk_score >= 25) FROM xsl.click_event FINAL WHERE short_code = '" + CODE + "'"));
        long legacyValid = ClickHouseWriter.longOf(ch.scalar(
                "SELECT countIf(is_bot = 0 AND risk_score < 25) FROM xsl.click_event FINAL WHERE short_code = '" + CODE + "'"));
        assertEquals(6L, legacyBlocked, "旧公式会把三行高分但没被拦的都算成被拦（两行 score=50 加那行 score=40 的 bot）"
                + "——新公式只数 bit0，报 4；差这两颗才说明位是真的在参与判定");
        assertEquals(7L, legacyValid, "旧公式该漏掉那行 score=0 而被拦的（新公式 8）");
        assertEquals(num(totals, "pv"), num(data, "click_count"), "click_count 是兼容字段，语义必须继续等于 pv");
    }

    @Test
    void seriesSplitsByMinuteAndAddsUpToTheTotal() {
        List<Map<?, ?>> series = list(stats.linkStats(CODE, minuteWindow()), "series");
        assertEquals(2, series.size(), "6 击在上一分钟、7 击在这一分钟 ⇒ 两个桶");
        long sum = 0;
        for (Map<?, ?> bucket : series) {
            String label = str(bucket, "bucket");
            assertTrue(label.contains("T"), "桶标签出去是 ISO 形式（空格形式会伪装成解析错）: " + label);
            sum += num(bucket, "pv");
        }
        assertEquals(13L, sum, "时间序列各桶相加要等于汇总——不然看板两栏会显示两个不同的数");
    }

    @Test
    void tenantLinkListCarriesTheCodeWithItsFourTiers() {
        Map<String, Object> data = stats.tenantLinks(TENANT, minuteWindow(), 20, 0);
        List<Map<?, ?>> links = list(data, "links");
        assertEquals(1, links.size(), "这个私有租户在本窗口里只有这一条码");
        Map<?, ?> one = links.get(0);
        assertEquals(CODE, str(one, "short_code"));
        assertEquals(CAMPAIGN, str(one, "campaign_id"));
        assertEquals(CHANNEL, str(one, "channel_id"));
        assertEquals(13L, num(one, "pv"));
        assertEquals(8L, num(one, "valid_pv"));
        assertEquals(4L, num(one, "blocked_pv"));
        assertEquals(2L, num(one, "bot_pv"));
        Map<?, ?> page = child(data, "page");
        assertEquals(1L, num(page, "returned"));
        assertFalse(Boolean.TRUE.equals(page.get("has_more")), "1 条 < limit ⇒ 没有下一页");
        // 来源写进响应里，"与直查一致"这句才有可复核的对象（是这张表，不是另一张）
        assertEquals("clickhouse:click_event FINAL", str(data, "source"));
    }

    @Test
    void channelFunnelTiersAndContainerSplitAreBothPresent() {
        Map<String, Object> data = stats.tenantChannels(TENANT, minuteWindow());
        List<Map<?, ?>> channels = list(data, "channels");
        assertEquals(1, channels.size());
        assertEquals(13L, num(channels.get(0), "pv"));
        assertEquals(8L, num(channels.get(0), "valid_pv"));
        assertEquals(4L, num(channels.get(0), "blocked_pv"));
        List<Map<?, ?>> containers = list(data, "containers");
        assertEquals(2, containers.size(), "wechat / unknown 两类容器都要出现");
        long wechat = 0;
        for (Map<?, ?> c : containers) {
            if ("wechat".equals(str(c, "device_type"))) {
                wechat = num(c, "pv");
            }
        }
        assertEquals(11L, wechat, "容器计数来自 device_type 词汇表（M2-32 那套三处共用的串）");
        long wechatBlocked = 0;
        for (Map<?, ?> c : containers) {
            if ("wechat".equals(str(c, "device_type"))) {
                wechatBlocked = num(c, "blocked_pv");
            }
        }
        assertEquals(3L, wechatBlocked, "容器维度的 blocked 也按位读：wechat 那 11 行里只有三行有 bit0"
                + "（旧公式会在这里报 4，因为两行 score=50 同样落在 wechat 上）");
        assertFalse(Boolean.TRUE.equals(child(data, "conversion").get("available")),
                "转化那一档本期就是没接：页面要显示「未接入」而不是画一个 0");
    }

    @Test
    void tenantTimeseriesIsTheOneThatCarriesBuckets() {
        // 走势要单独一条接口：渠道接口 GROUP BY 的是渠道不是时间桶，给不了时间序列
        Map<String, Object> data = stats.tenantTimeseries(TENANT, minuteWindow());
        assertEquals(13L, num(child(data, "totals"), "pv"));
        List<Map<?, ?>> series = list(data, "series");
        assertEquals(2, series.size(), "跨两分钟 ⇒ 两个桶");
        long sum = 0;
        for (Map<?, ?> b : series) {
            sum += num(b, "pv");
        }
        assertEquals(13L, sum, "桶相加要等于汇总");
    }

    @Test
    void campaignTrendAndLinkViewAgreeOnTheSameNumbers() {
        StatsWindow w = minuteWindow();
        Map<String, Object> campaign = stats.campaignStats(CAMPAIGN, w);
        Map<String, Object> link = stats.linkStats(CODE, w);
        assertEquals(num(child(campaign, "totals"), "pv"), num(child(link, "totals"), "pv"),
                "同一批点击从两个入口进来必须给同一个数——否则看板两页自相矛盾");
        assertEquals(2, list(campaign, "series").size());
        assertEquals(1, list(campaign, "channels").size());
        assertFalse(Boolean.TRUE.equals(child(campaign, "conversion").get("available")));
    }

    @Test
    void emptyWindowIsZerosRatherThanAnError() {
        StatsWindow w = stats.resolveWindow("2019-01-01 00:00:00", "2019-01-02 00:00:00", "day");
        Map<String, Object> data = stats.linkStats(CODE, w);
        assertEquals(0L, num(child(data, "totals"), "pv"), "空窗口是 0，不是异常");
        assertTrue(list(data, "series").isEmpty());
        assertTrue(list(stats.tenantLinks(TENANT, w, 20, 0), "links").isEmpty(),
                "列表页在空窗口要给空数组（页面显示空态）——后端故障与「没人点过」必须是两件事");
    }

    @Test
    void invalidIdsAndWindowsAreRejectedBeforeAnyQuery() {
        StatsWindow w = minuteWindow();
        assertThrows(StatsRequestException.class, () -> stats.linkStats("bad code", w));
        assertThrows(StatsRequestException.class, () -> stats.linkStats(CODE + "'", w));
        assertThrows(StatsRequestException.class, () -> stats.campaignStats("cp; DROP TABLE x", w));
        assertThrows(StatsRequestException.class,
                () -> stats.resolveWindow("2026-10-11 12:00:00", "2026-10-11 11:00:00", null));
    }
}
