package com.xingyan.shortlink.jump.risk;

import com.xingyan.shortlink.common.risk.IpRange;
import com.xingyan.shortlink.common.risk.RiskContract;
import com.xingyan.shortlink.common.risk.RiskRule;
import com.xingyan.shortlink.common.risk.RiskRuleType;

import java.util.List;
import java.util.Locale;

/**
 * 行为评分（DESIGN 5.3 第 3 层，M4-04）。纯函数、不碰 IO，所以它能被单测覆盖到每一条分支。
 *
 * <p><b>位与分数是两件事</b>（6.4 的整段论证）：位回答"发生了什么事实"，分数只是这些事实的加总，
 * 用于展示与排序。判定 {@code is_bot} 看分数阈值（那是配置项），而看板分类看位——
 * 反过来（拿 {@code score >= 25} 当"被拦下"）就是本期在拆的那个隐式前提。
 *
 * <p><b>bit0 不归本类管</b>：被频控拦下是第 2 层的事实，{@link JumpChain} 直接置位。
 * 如果它由规则表的 {@code enabled} 决定，那么改一行配置就能让"这一击被拦过"这件事从数据里消失，
 * 那是最坏的静默——所以规则表只管超频贡献多少分，不管这个事实存不存在。
 */
public final class RiskScorer {

    /** 一次评分的结果。{@code snapshotVersion} 要落库：没有它，改了规则与没改规则长得一样。 */
    public record Outcome(int score, int flags, boolean bot, String snapshotVersion) {
    }

    private final int isBotThreshold;

    public RiskScorer(int isBotThreshold) {
        this.isBotThreshold = isBotThreshold;
    }

    public Outcome evaluate(RiskRuleSource.Snapshot snapshot, String userAgent, String referer,
                            String ip, boolean rateLimited) {
        int score = 0;
        int flags = 0;
        String ua = userAgent == null ? "" : userAgent.toLowerCase(Locale.ROOT);
        for (RiskRule rule : snapshot.rules()) {
            boolean hit = switch (rule.type()) {
                // 超频：判定在第 2 层已经做完了，这里只负责"它值多少分"
                case RATE_OVER -> rateLimited;
                case UA_HEADLESS -> containsAny(ua, rule.matchValues());
                case REFERER_ABSENT -> referer == null || referer.isBlank();
                case IDC_CIDR -> inAnyCidr(ip, rule);
            };
            if (!hit) {
                continue;
            }
            flags |= rule.type().bit();
            score += rule.score();
        }
        if (rateLimited) {
            flags |= RiskRuleType.RATE_OVER.bit();      // 事实位，与 enabled/分数无关
        }
        int capped = Math.min(score, RiskContract.SCORE_CAP);
        return new Outcome(capped, flags, capped >= isBotThreshold, snapshot.version());
    }

    private static boolean containsAny(String haystack, List<String> tokens) {
        for (String t : tokens) {
            if (!t.isEmpty() && haystack.contains(t)) {
                return true;
            }
        }
        return false;
    }

    /**
     * CIDR 逐条现算而不预先编译：一条链接一次点击最多四段，解析成本可以忽略，
     * 而"快照换来换去都要预编译"会让规则热更新多一处会写错的地方（M4-05 的实测数字支持这个判断）。
     */
    private static boolean inAnyCidr(String ip, RiskRule rule) {
        if (ip == null || ip.isBlank()) {
            return false;
        }
        for (String c : rule.matchValues()) {
            IpRange range = IpRange.parse(c).orElse(null);
            if (range != null && range.contains(ip)) {
                return true;
            }
        }
        return false;
    }
}
