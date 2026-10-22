package com.xingyan.shortlink.common.id;

import java.security.SecureRandom;

/**
 * 单机版雪花 ID（41bit 毫秒时间戳 + 10bit 节点 + 12bit 序列）。
 * 多实例要节点号互不相同：用 {@link #forInstance(String)} 从部署身份（如 {@code jump-1}/{@code jump-2}）算出来。
 * 时钟回退时停在已用过的时间戳上继续发号，由序列位消化，不追平也不拒绝发号。
 */
public class SnowflakeIdGenerator {

    private static final long EPOCH_MILLIS = 1704038400000L; // 2024-01-01T00:00:00Z
    private static final int NODE_BITS = 10;
    private static final int SEQUENCE_BITS = 12;
    private static final long MAX_SEQUENCE = (1L << SEQUENCE_BITS) - 1;

    private final long nodeId;
    private long lastTimestamp = -1L;
    private long sequence = 0L;

    /** 节点号随机：只在没有稳定部署身份时使用（同机两个实例不该走这条路）。 */
    public SnowflakeIdGenerator() {
        this(new SecureRandom().nextInt(1 << NODE_BITS));
    }

    /** 节点号由实例名算出，重启与重新调度都不变。 */
    public static SnowflakeIdGenerator forInstance(String identity) {
        if (identity == null || identity.isBlank()) {
            return new SnowflakeIdGenerator();
        }
        return new SnowflakeIdGenerator(identity.trim().hashCode() & ((1 << NODE_BITS) - 1));
    }

    public SnowflakeIdGenerator(int nodeId) {
        if (nodeId < 0 || nodeId >= (1 << NODE_BITS)) {
            throw new IllegalArgumentException("nodeId out of range [0," + (1 << NODE_BITS) + ")");
        }
        this.nodeId = nodeId;
    }

    public synchronized long nextId() {
        long now = System.currentTimeMillis();
        if (now < lastTimestamp) {
            // 宿主机睡眠或 Docker Desktop 校时会让时钟后退。追平要在锁内自旋到时钟回来（整条跳转链堵在这），
            // 拒绝发号会让每一次点击 500；留在上一个时间戳上靠序列位继续，是本机唯一不放大故障的做法。
            now = lastTimestamp;
        }
        if (now == lastTimestamp) {
            sequence = (sequence + 1) & MAX_SEQUENCE;
            if (sequence == 0) {
                now = waitUntil(lastTimestamp);
            }
        } else {
            sequence = 0;
        }
        lastTimestamp = now;
        return ((now - EPOCH_MILLIS) << (NODE_BITS + SEQUENCE_BITS)) | (nodeId << SEQUENCE_BITS) | sequence;
    }

    private long waitUntil(long timestampExclusiveUpperBound) {
        long now = System.currentTimeMillis();
        while (now <= timestampExclusiveUpperBound) {
            Thread.onSpinWait();
            now = System.currentTimeMillis();
        }
        return now;
    }
}
