package com.xingyan.shortlink.common.attribution;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回传契约的地基：发送端与接收端必须逐字符算出同一个 checksum 与 batch_id。
 * 钉住"什么会让 id 变、什么不会"，幂等与迟到覆盖都建立在这上面。
 */
class AttributionBatchCodecTest {

    private static final LocalDateTime M1 = LocalDateTime.of(2026, 10, 11, 12, 34, 0);
    private static final LocalDateTime M2 = LocalDateTime.of(2026, 10, 11, 12, 35, 0);
    private static final LocalDateTime FROM = LocalDateTime.of(2026, 10, 11, 12, 32, 0);
    private static final LocalDateTime TO = LocalDateTime.of(2026, 10, 11, 12, 36, 0);

    private static AttributionStat stat(String campaign, String channel, LocalDateTime minute,
                                        long pv, long uv, long valid, long bot) {
        return new AttributionStat(campaign, channel, minute, pv, uv, valid, bot);
    }

    @Test
    void itemsOrderDoesNotMatterButContentDoes() {
        List<AttributionStat> a = List.of(
                stat("cp-1", "ch-wechat", M2, 5, 4, 5, 0),
                stat("cp-1", "ch-douyin", M1, 9, 7, 8, 1));
        List<AttributionStat> b = List.of(
                stat("cp-1", "ch-douyin", M1, 9, 7, 8, 1),
                stat("cp-1", "ch-wechat", M2, 5, 4, 5, 0));
        assertEquals(AttributionBatchCodec.checksum(a), AttributionBatchCodec.checksum(b),
                "乱序不该变出另一个批次号——否则重投同一批内容会被判成新批次而重复计入");
        assertEquals(AttributionBatchCodec.batchId(1001, FROM, TO, a),
                AttributionBatchCodec.batchId(1001, FROM, TO, b));
    }

    @Test
    void everyValueThatShouldMatterChangesTheId() {
        List<AttributionStat> base = List.of(stat("cp-1", "ch-wechat", M1, 9, 7, 8, 1));
        String id = AttributionBatchCodec.batchId(1001, FROM, TO, base);
        assertNotEquals(id, AttributionBatchCodec.batchId(1001, FROM, TO,
                List.of(stat("cp-1", "ch-wechat", M1, 10, 7, 8, 1))), "pv 变必须变 id（迟到补全就是这一类）");
        assertNotEquals(id, AttributionBatchCodec.batchId(1001, FROM, TO,
                List.of(stat("cp-1", "ch-wechat", M1, 9, 7, 9, 1))), "valid_pv 同理");
        assertNotEquals(id, AttributionBatchCodec.batchId(1001, FROM, TO,
                List.of(stat("cp-2", "ch-wechat", M1, 9, 7, 8, 1))), "campaign 换了就是另一批事实");
        assertNotEquals(id, AttributionBatchCodec.batchId(1001, FROM, TO,
                List.of(stat("cp-1", "ch-wechat", M2, 9, 7, 8, 1))), "桶分钟换了就是另一批事实");
        assertNotEquals(id, AttributionBatchCodec.batchId(1002, FROM, TO, base), "租户不同同理");
    }

    @Test
    void queryWindowDriftDoesNotChangeIdWhenBucketContentIsSame() {
        // 同内容跨查询窗口右移必须同 id，否则幂等失效
        List<AttributionStat> base = List.of(stat("cp-1", "ch-wechat", M1, 9, 7, 8, 1));
        String round1 = AttributionBatchCodec.batchId(1001, FROM, TO, base);
        String round2 = AttributionBatchCodec.batchId(1001, FROM.plusMinutes(1), TO.plusMinutes(1), base);
        String round3 = AttributionBatchCodec.batchId(1001, FROM.plusMinutes(2), TO.plusMinutes(2), base);
        assertEquals(round1, round2, "查询窗口右移 1 分钟、桶内容不变 ⇒ 同 id");
        assertEquals(round1, round3, "右移 2 分钟同样同 id");

        // 迟到让桶变全：hash 变 ⇒ 新 id ⇒ 走按桶覆盖，而不是被幂等丢掉
        String fuller = AttributionBatchCodec.batchId(1001, FROM.plusMinutes(1), TO.plusMinutes(1),
                List.of(stat("cp-1", "ch-wechat", M1, 10, 7, 8, 1)));
        assertNotEquals(round1, fuller, "迟到补全后必须是新 id");
    }

    @Test
    void emptyItemsFallBackToQueryWindow() {
        // 空批没有桶边界，回退用调用方窗口；不同窗口得到不同 id（不是"稳定"，而是随窗口变）
        assertNotEquals(AttributionBatchCodec.batchId(1001, FROM, TO, List.of()),
                AttributionBatchCodec.batchId(1001, FROM.plusMinutes(1), TO.plusMinutes(1), List.of()));
        assertEquals("xsl-1001-202610111232-202610111236-" + AttributionBatchCodec.checksum(List.of()).substring(0, 10),
                AttributionBatchCodec.batchId(1001, FROM, TO, List.of()));
    }

    @Test
    void batchIdFitsTheColumnAndReadsWell() {
        String id = AttributionBatchCodec.batchId(1001, FROM, TO,
                List.of(stat("cp-1", "ch-wechat", M1, 9, 7, 8, 1)));
        // 首末桶取 items 自身 minute（此处只有 M1=12:34），不是查询窗口 12:32/12:36
        assertTrue(id.startsWith("xsl-1001-202610111234-202610111234-"), id);
        // batch_id 落在 VARCHAR(64) 列里，超长会在插入时被截断或报错
        assertTrue(id.length() <= 64, "batch_id 长度 " + id.length() + " 超出列宽 64");
    }

    @Test
    void checksumIsLowercaseSha1Hex() {
        String sum = AttributionBatchCodec.checksum(List.of(stat("cp", "ch", M1, 1, 1, 1, 0)));
        assertTrue(sum.matches("^[0-9a-f]{40}$"), sum);
    }

    @Test
    void canonicalUsesUtcEpochForMinutes() {
        // 分钟落成 UTC epoch 秒而非格式化串：时区或秒位差异会让同一个桶算出两个 id
        String canonical = AttributionBatchCodec.canonical(List.of(stat("cp", "ch", M1, 1, 1, 1, 0)));
        assertEquals("cp|ch|" + M1.toEpochSecond(java.time.ZoneOffset.UTC) + "|1|1|1|0", canonical);
    }

    @Test
    void emptyItemsStillProduceAStableDigest() {
        assertEquals(AttributionBatchCodec.checksum(List.of()), AttributionBatchCodec.checksum(List.of()));
        assertEquals("", AttributionBatchCodec.canonical(null));
    }
}
