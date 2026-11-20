package com.xingyan.shortlink.common.attribution;

import com.xingyan.shortlink.common.util.Strings;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 归因回传的「规范化串 → checksum → batch_id」算法。放 sl-common 是因为发送端（sl-consumer）
 * 与接收端（sl-mock）必须逐字符算出同一个串，两侧实现一旦漂，接收端就把每个批次判成校验和不符而拒收。
 *
 * 三点是刻意的：① 排序键 (campaign, channel, minute) 即 checksum 顺序，顺序就是内容的一部分；
 * ② minute 用 UTC 偏移的 epoch 秒而非格式化串，避免时区/秒位省略造成假差异；
 * ③ 用 SHA-1 只为传输完整性（防数错、截断），身份与防篡改由 HMAC-SHA256 签名层负责。
 */
public final class AttributionBatchCodec {

    /** batch_id 里窗口两端用的可读格式（不含时区，纯格式化，因此两侧一致即可稳定）。 */
    private static final DateTimeFormatter WINDOW = DateTimeFormatter.ofPattern("yyyyMMddHHmm");

    private AttributionBatchCodec() {
    }

    /** 规范化 items：按 (campaign_id, channel_id, minute) 升序，每行 7 字段用 | 分隔，行间用 , 分隔。 */
    public static String canonical(List<AttributionStat> items) {
        List<AttributionStat> sorted = new ArrayList<>(items == null ? List.of() : items);
        // nullsFirst：脏数据里的 null 字段不能抛 NPE；与输出侧 nullToEmpty 口径一致
        sorted.sort(Comparator.comparing(AttributionStat::campaignId, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(AttributionStat::channelId, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(AttributionStat::minute, Comparator.nullsFirst(Comparator.naturalOrder())));
        StringBuilder sb = new StringBuilder(sorted.size() * 48);
        for (int i = 0; i < sorted.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            AttributionStat s = sorted.get(i);
            sb.append(Strings.nullToEmpty(s.campaignId())).append('|')
              .append(Strings.nullToEmpty(s.channelId())).append('|')
              .append(s.minute().toEpochSecond(ZoneOffset.UTC)).append('|')
              .append(s.pv()).append('|')
              .append(s.uv()).append('|')
              .append(s.validPv()).append('|')
              .append(s.botPv());
        }
        return sb.toString();
    }

    /** 校验和：sha1(canonical)，40 位小写 hex。 */
    public static String checksum(List<AttributionStat> items) {
        return sha1Hex(canonical(items));
    }

    /**
     * 内容寻址的批次号：{@code xsl-{tenant}-{首桶}-{末桶}-{sha1 前 10 位}}。
     * 首末桶取 items 的 minute 边界而非查询窗口——后者每轮右移会让同内容重投算出新 id、幂等失效。
     * 空批用调用方窗口兜底。
     */
    public static String batchId(long tenantId, LocalDateTime from, LocalDateTime to, List<AttributionStat> items) {
        String hash = checksum(items);
        LocalDateTime first = from;
        LocalDateTime last = to;
        if (items != null && !items.isEmpty()) {
            LocalDateTime min = null;
            LocalDateTime max = null;
            for (AttributionStat s : items) {
                LocalDateTime m = s == null ? null : s.minute();
                if (m == null) continue;
                if (min == null || m.isBefore(min)) min = m;
                if (max == null || m.isAfter(max)) max = m;
            }
            first = min != null ? min : from;
            last = max != null ? max : to;
        }
        return "xsl-" + tenantId + "-" + first.format(WINDOW) + "-" + last.format(WINDOW) + "-" + hash.substring(0, 10);
    }

    public static String sha1Hex(String text) {
        return com.xingyan.shortlink.common.hash.ContentDigest.sha1Hex(text);
    }
}
