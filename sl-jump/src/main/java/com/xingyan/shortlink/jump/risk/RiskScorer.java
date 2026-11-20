package com.xingyan.shortlink.jump.risk;

import com.xingyan.shortlink.common.risk.IpRange;
import com.xingyan.shortlink.common.risk.RiskContract;
import com.xingyan.shortlink.common.risk.RiskRule;
import com.xingyan.shortlink.common.risk.RiskRuleType;

import java.util.List;
import java.util.Locale;

/**
 * 行为评分。纯函数、不碰 IO，每条分支都能被单测覆盖。
 *
 * 位与分数是两件事：位回答"发生了什么事实"，分数只是这些事实的加总，用于展示与排序。
 * {@code is_bot} 看分数阈值，看板分类看位；反过来拿分数当"被拦下"是错的。
 *
 * bit0（被频控拦下）由本类按 {@code rateLimited} 参数无条件置位（见 evaluate 末段），与规则表的
 * {@code enabled}、分值都无关——那样改一行配置就能让"这一击被拦过"从数据里消失。
 * 规则表里的 rate_over 只决定这一事实贡献多少分，不决定事实位本身。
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
                // 超频判定已在频控环节完成，这里只算它贡献多少分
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
            flags |= RiskRuleType.RATE_OVER.bit();      // 事实位，与规则 enabled、分值无关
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

    /** CIDR 逐条现算不预编译：一次点击最多四段，解析成本可忽略，省掉热更新时的预编译状态。 */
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
