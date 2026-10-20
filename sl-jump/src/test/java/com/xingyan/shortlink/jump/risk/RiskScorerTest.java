package com.xingyan.shortlink.jump.risk;

import com.xingyan.shortlink.common.risk.RiskRule;
import com.xingyan.shortlink.common.risk.RiskRuleType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 评分求值（M4-04，DESIGN 5.3 第 3 层）。纯函数所以每条分支都能钉住——
 * 特别是那两条"看起来理所当然、其实决定看板含义"的：
 * 位与分数各管各的（分数不参与分类），以及 bit0 不归规则表管。
 */
class RiskScorerTest {

    private static final RiskRule RATE = new RiskRule(RiskRuleType.RATE_OVER, List.of(), 25, 10);
    private static final RiskRule UA = new RiskRule(RiskRuleType.UA_HEADLESS,
            List.of("headlesschrome", "curl/", "python-requests"), 20, 20);
    private static final RiskRule REF = new RiskRule(RiskRuleType.REFERER_ABSENT, List.of(), 20, 30);
    private static final RiskRule IDC = new RiskRule(RiskRuleType.IDC_CIDR,
            List.of("10.0.0.0/8", "192.168.0.0/16"), 30, 40);

    private final RiskScorer scorer = new RiskScorer(40);

    private RiskRuleSource.Snapshot snap(RiskRule... rules) {
        return new RiskRuleSource.Snapshot(List.of(rules), "v-test", System.currentTimeMillis());
    }

    private RiskScorer.Outcome eval(String ua, String referer, String ip, boolean limited, RiskRule... rules) {
        return scorer.evaluate(snap(rules.length == 0 ? new RiskRule[]{RATE} : rules), ua, referer, ip, limited);
    }

    @Test
    void cleanClickScoresZeroAndNoFlags() {
        RiskScorer.Outcome o = eval("Mozilla/5.0 (iPhone CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15"
                        + " (KHTML, like Gecko) Mobile/15E148 MicroMessenger/8.0.40",
                "https://weibo.com/", "203.0.113.9", false, UA);
        assertEquals(0, o.score());
        assertEquals(0, o.flags());
        assertFalse(o.bot());
    }

    @Test
    void headlessUaSetsBit1AndAddsItsScore() {
        RiskScorer.Outcome o = eval("Mozilla/5.0 (Linux) HeadlessChrome/120.0.0.0", "https://x/", "1.2.3.4", false, UA);
        assertEquals(20, o.score());
        assertEquals(RiskRuleType.UA_HEADLESS.bit(), o.flags());
        assertFalse(o.bot(), "单一条 UA 特征不该判 bot（阈值 40）");
    }

    @Test
    void twoHitsTogetherCrossTheThreshold() {
        RiskScorer.Outcome o = eval("curl/8.4.0", "", "1.2.3.4", false, UA, REF);
        assertEquals(40, o.score());
        assertEquals(RiskRuleType.UA_HEADLESS.bit() | RiskRuleType.REFERER_ABSENT.bit(), o.flags());
        assertTrue(o.bot(), "两条各 20 分到 40 才算 bot：阈值是配置的，不靠单条规则");
    }

    @Test
    void rateLimitedSetsBit0EvenWhenTheRuleIsDisabled() {
        // 只给 ua_headless 一条规则（等于运维把 rate_over 关掉/删了），被拦的那一击仍必须留下"被拦过"这个事实
        RiskScorer.Outcome o = eval("Mozilla/5.0 (Macintosh; Intel Mac OS X)", "https://x/", "1.2.3.4", true, UA);
        assertEquals(RiskRuleType.RATE_OVER.bit(), o.flags(), "bit0 是第 2 层的事实，不由规则表 enabled 决定");
        assertEquals(0, o.score(), "规则被关掉时它不再贡献分——但那位该照旧在");
    }

    @Test
    void rateOverRuleAddsItsConfiguredScore() {
        RiskScorer.Outcome o = eval("Mozilla/5.0 (Macintosh)", "https://x/", "1.2.3.4", true, RATE, UA);
        assertEquals(25, o.score());
        assertEquals(RiskRuleType.RATE_OVER.bit(), o.flags());
    }

    @Test
    void idcCidrMatchesByNetworkNotByString() {
        RiskScorer.Outcome inside = eval("Mozilla/5.0", "https://x/", "10.24.7.9", false, IDC);
        assertEquals(RiskRuleType.IDC_CIDR.bit(), inside.flags());
        assertEquals(30, inside.score());
        RiskScorer.Outcome outside = eval("Mozilla/5.0", "https://x/", "172.16.9.9", false, IDC);
        assertEquals(0, outside.flags(), "没列进 CIDR 段的地址不能被判命中（172.16/12 不在样例段里就是不在）");
        RiskScorer.Outcome ipv6 = eval("Mozilla/5.0", "https://x/", "fe80::1", false, IDC);
        assertEquals(0, ipv6.flags(), "非 IPv4 一律不匹配：宁可少判，不把解析失败当命中");
    }

    @Test
    void scoreIsCappedAndBitsAccumulateIndependently() {
        RiskScorer.Outcome o = eval("curl/8", "", "10.0.0.1", true, RATE, UA, REF, IDC);
        assertEquals(4 | 2 | 8 | 1, o.flags(), "四条事实全中");
        assertEquals(95, o.score());
        assertTrue(o.bot());
    }

    @Test
    void capKeepsUInt8FromWrapping() {
        RiskRule huge = new RiskRule(RiskRuleType.UA_HEADLESS, List.of("curl/"), 90, 20);
        RiskRule alsoHuge = new RiskRule(RiskRuleType.REFERER_ABSENT, List.of(), 90, 30);
        RiskScorer.Outcome o = scorer.evaluate(snap(huge, alsoHuge), "curl/8", "", "1.1.1.1", false);
        assertEquals(100, o.score(), "封顶 100：不封的话 180 写进 UInt8 会回绕成 180-256 的怪值");
    }

    @Test
    void snapshotVersionTravelsWithTheOutcome() {
        RiskScorer.Outcome o = eval("Mozilla/5.0", "https://x/", "1.1.1.1", false, UA);
        assertEquals("v-test", o.snapshotVersion(), "落库的 feature_version 必须来自实际生效的那份快照");
    }
}
