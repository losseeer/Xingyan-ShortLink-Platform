package com.xingyan.shortlink.consumer.push;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回看窗口的接缝下限（M5-01，外部评审 F1；纯单测，不碰 ClickHouse）。
 *
 * <p>为什么值得单独为一条 {@code Math.max} 写测试：这个缺陷的表现不在本机——窗口是
 * {@code [截断now-回看, 截断now)} 而轮次每 {@code interval} 跑一次，回看短于间隔时<b>每轮之间
 * 有分钟永远不进任何窗口</b>，平台侧看到的是"那几分钟没人点"。日志、指标、对账脚本三者都不会
 * 报错，因为它推出去的每一批都是对的，只是有些批次从来没被推过。
 *
 * <p>{@code +1} 那一分钟由 {@code fixedDelay} 的语义决定：它是"上一轮<b>跑完</b>再等 interval"，
 * 真实轮距 = interval + 取数耗时；正好等于间隔的话，慢一轮就把边界桶漏出去。
 */
class AttributionPushWindowTest {

    @Test
    void theHistoricalDefaultIsExactlyTheBug() {
        // 300000ms 间隔 + 回看 3：M3-03 到 M4 一直就是这么配的，2 个分钟桶永久漏推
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
        // interval ≥ 59 分钟时 60 分钟上限撑不住接缝。这一行不是"已经安全"，而是把残余风险钉在测试里：
        // 真要把间隔拉到小时级，改的应该是"分段水位/按分钟补推"那套（写在 ITER-M5 §6 的顺延项）。
        assertEquals(60, AttributionPushService.effectiveLookback(3_600_000, 1), "60 分钟封顶：下限压不进去");
    }
}
