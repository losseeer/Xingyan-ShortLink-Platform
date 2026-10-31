package com.xingyan.shortlink.consumer.push;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回看窗口的接缝下限（纯单测，不碰 ClickHouse）。
 * 窗口是 [now-回看, now)，轮次每 interval 跑一次：回看短于间隔时，两轮之间的分钟永远不进任何窗口，
 * 平台只看到"那几分钟没人点"，而每批本身都对。+1 是因为 fixedDelay 是"上一轮跑完再等 interval"，慢一轮就漏边界桶。
 */
class AttributionPushWindowTest {

    @Test
    void theHistoricalDefaultIsExactlyTheBug() {
        // 间隔 300000ms + 回看 3 ⇒ 两个分钟桶永久漏推
        assertEquals(6, AttributionPushService.effectiveLookback(300_000, 3));
        // 配置本来就宽松（≥ 间隔 + 1）时不许把它调小——只抬不压
        assertEquals(10, AttributionPushService.effectiveLookback(300_000, 10));
        assertEquals(6, AttributionPushService.effectiveLookback(300_000, 6), "刚好达标的不改，改口会让日志噪音");
    }

    @Test
    void oneMinuteSlackCoversTheFixedDelayDrift() {
        assertEquals(3, AttributionPushService.effectiveLookback(120_000, 1), "2 分钟一轮至少要回看 3 个分钟");
        assertEquals(2, AttributionPushService.effectiveLookback(60_000, 1),
                "间隔=1 分钟时回看 1 看似首尾相接，但一轮跑慢就漏——下限给到 2");
    }

    @Test
    void weirdInputsNeverCollapseToZeroOrNegatives() {
        // 分母为 0 / 负数会把 intervalMinutes 算成 0，那等于回到"没有下限"
        assertEquals(2, AttributionPushService.effectiveLookback(0, 1));
        assertEquals(2, AttributionPushService.effectiveLookback(-1000, 0));
        assertTrue(AttributionPushService.effectiveLookback(60_000, 999) <= 60, "上限 60 是原来就有的行为，别悄悄放开");
    }

    @Test
    void capBitesAndLeavesAKnownHole() {
        // interval ≥ 59 分钟时 60 分钟上限撑不住接缝，这是已知的残余缺口，钉在此处而非宣称已安全；
        // 真要拉到小时级得改分段水位/按分钟补推。
        assertEquals(60, AttributionPushService.effectiveLookback(3_600_000, 1), "60 分钟封顶：下限压不进去");
    }
}
