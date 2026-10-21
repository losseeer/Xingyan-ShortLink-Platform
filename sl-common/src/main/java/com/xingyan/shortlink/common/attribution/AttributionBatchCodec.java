package com.xingyan.shortlink.common.attribution;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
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
        sorted.sort(Comparator.comparing(AttributionStat::campaignId)
                .thenComparing(AttributionStat::channelId)
                .thenComparing(AttributionStat::minute));
        StringBuilder sb = new StringBuilder(sorted.size() * 48);
        for (int i = 0; i < sorted.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            AttributionStat s = sorted.get(i);
            sb.append(nz(s.campaignId())).append('|')
              .append(nz(s.channelId())).append('|')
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
     * 内容寻址的批次号：{@code xsl-{tenant}-{from}-{to}-{sha1 前 10 位}}。
     * id 带内容 hash 而不只用窗口：同一分钟桶会因迟到数据变全，纯窗口 id 会把更全的一版当重复丢掉；
     * 带内容后重投（内容没变）id 相同被幂等吸收，补投（内容变了）id 不同、走按桶覆盖更新。
     */
    public static String batchId(long tenantId, LocalDateTime from, LocalDateTime to, List<AttributionStat> items) {
        String hash = checksum(items);
        return "xsl-" + tenantId + "-" + from.format(WINDOW) + "-" + to.format(WINDOW) + "-" + hash.substring(0, 10);
    }

    public static String sha1Hex(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 unavailable", e);
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
