package com.xingyan.shortlink.common.id;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.function.LongSupplier;

/**
 * 单机版雪花 ID（41bit 毫秒时间戳 + 10bit 节点 + 12bit 序列）。
 * 多实例要节点号互不相同：用 {@link #forInstance(String)} 从部署身份（如 {@code jump-1}/{@code jump-2}）算出来。
 *
 * <p>时钟回退用逻辑时钟消化：回拨量累计进 {@code clockOffset}，逻辑时间单调不倒退；
 * 同一毫秒序列耗尽时逻辑时间前进 1ms 而不是在锁内自旋等墙钟追平一个位于未来的时间戳。
 * 后者在 NTP 校正/宿主睡眠造成大幅回拨时会让 {@code nextId()} 一直占着锁，整条跳转链冻结。
 */
public class SnowflakeIdGenerator {

    private static final long EPOCH_MILLIS = 1704038400000L; // 2023-12-31T16:00:00Z（= 2024-01-01T00:00:00+08:00）
    private static final int NODE_BITS = 10;
    private static final int SEQUENCE_BITS = 12;
    private static final long MAX_SEQUENCE = (1L << SEQUENCE_BITS) - 1;

    private final long nodeId;
    private final LongSupplier clock;
    private long lastTimestamp = -1L;
    private long sequence = 0L;
    private long clockOffset = 0L;
    private volatile long rollbackCount = 0L;

    /** 节点号随机：只在没有稳定部署身份时使用（同机两个实例不该走这条路）。 */
    public SnowflakeIdGenerator() {
        this(new SecureRandom().nextInt(1 << NODE_BITS), System::currentTimeMillis);
    }

    /**
     * 节点号由实例名算出，重启与重新调度都不变。
     * 用 SHA-256 前两字节取低 10 位，不用 {@code String.hashCode()}：后者低位分布差，
     * jump-1/jump-2、instance-a/instance-b 这类只差尾号的相邻身份容易撞到同一个 nodeId，
     * 而节点号碰撞会让两个实例在同一毫秒生成完全相同的 ID（对账键重复）。
     */
    public static SnowflakeIdGenerator forInstance(String identity) {
        if (identity == null || identity.isBlank()) {
            return new SnowflakeIdGenerator();
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(identity.trim().getBytes(StandardCharsets.UTF_8));
            int nodeId = ((digest[0] & 0xFF) << 2 | (digest[1] & 0xFF) >> 6) & ((1 << NODE_BITS) - 1);
            return new SnowflakeIdGenerator(nodeId, System::currentTimeMillis);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是必需算法；拿不到就明确失败，不用 hashCode 悄悄退回低质量哈希
            throw new IllegalStateException("SHA-256 unavailable; cannot derive stable node id", e);
        }
    }

    public SnowflakeIdGenerator(int nodeId) {
        this(nodeId, System::currentTimeMillis);
    }

    /** 测试用：注入可控时钟以复现时钟回拨；生产路径都走 {@link System#currentTimeMillis()}。 */
    SnowflakeIdGenerator(int nodeId, LongSupplier clock) {
        if (nodeId < 0 || nodeId >= (1 << NODE_BITS)) {
            throw new IllegalArgumentException("nodeId out of range [0," + (1 << NODE_BITS) + ")");
        }
        this.nodeId = nodeId;
        this.clock = clock;
    }

    /** 累计时钟回拨次数。回拨不再冻结发号，但调用方看得见它发生过，不被伪装成"从未异常"。 */
    public long rollbackCount() {
        return rollbackCount;
    }

    public synchronized long nextId() {
        long now = clock.getAsLong() + clockOffset;
        if (now < lastTimestamp) {
            // 墙钟回拨：把整段回拨量计入偏移，逻辑时间停在 lastTimestamp 继续靠序列位发号；
            // 绝不自旋等墙钟追平 lastTimestamp（那个时间点位于"未来"，回拨越大堵得越久）。
            clockOffset += (lastTimestamp - now);
            now = lastTimestamp;
            rollbackCount++;
        }
        if (now == lastTimestamp) {
            sequence = (sequence + 1) & MAX_SEQUENCE;
            if (sequence == 0) {
                // 同一逻辑毫秒序列用尽：逻辑时间前进 1ms（偏移同步 +1），继续发号，无等待。
                clockOffset += 1;
                now = lastTimestamp + 1;
            }
        } else {
            sequence = 0;
        }
        lastTimestamp = now;
        return ((now - EPOCH_MILLIS) << (NODE_BITS + SEQUENCE_BITS)) | (nodeId << SEQUENCE_BITS) | sequence;
    }
}
