package com.xingyan.shortlink.common.id;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnowflakeIdGeneratorTest {

    private static long nodeOf(long id) {
        return (id >> 12) & 0x3FF; // node 位在 bit12..21
    }

    @Test
    void forInstanceIsStableAndHashCollidingIdentitiesGetDifferentNodes() {
        long a1 = nodeOf(SnowflakeIdGenerator.forInstance("jump-1").nextId());
        long a2 = nodeOf(SnowflakeIdGenerator.forInstance("jump-1").nextId());
        assertEquals(a1, a2, "同一身份重启后节点号必须不变");

        // "Aa"/"BB" 的 String.hashCode 相同（都是 2112）：旧实现会撞同一 nodeId，SHA-256 必须分开。
        assertTrue("Aa".hashCode() == "BB".hashCode(), "前提：这组身份 hashCode 碰撞");
        long aa = nodeOf(SnowflakeIdGenerator.forInstance("Aa").nextId());
        long bb = nodeOf(SnowflakeIdGenerator.forInstance("BB").nextId());
        assertTrue(aa != bb, "hashCode 碰撞的身份必须得到不同节点号");
    }

    @Test
    void nodeRangeValidated() {
        assertThrows(IllegalArgumentException.class, () -> new SnowflakeIdGenerator(1024));
        assertThrows(IllegalArgumentException.class, () -> new SnowflakeIdGenerator(-1));
    }

    @Test
    void monotonicWithinGenerator() {
        var gen = new SnowflakeIdGenerator(7);
        long prev = -1;
        for (int i = 0; i < 10_000; i++) {
            long id = gen.nextId();
            assertTrue(id > prev, "ids must strictly increase");
            prev = id;
        }
    }

    @Test
    void sequenceOverflowStillUnique() {
        var gen = new SnowflakeIdGenerator(1);
        Set<Long> ids = new HashSet<>();
        for (int i = 0; i < 100_000; i++) {
            assertTrue(ids.add(gen.nextId()), "duplicate id at index " + i);
        }
    }

    @Test
    void largeClockRollbackNeverSpinsAndKeepsMonotonic() {
        // 固定时钟下大幅回拨，逻辑时钟仍要在有限步内发完且严格单调，不能自旋卡死
        long[] now = {1_710_000_000_000L};
        var gen = new SnowflakeIdGenerator(3, () -> now[0]);
        Set<Long> ids = new HashSet<>();
        long prev = -1;
        for (int i = 0; i < 10; i++) {
            long id = gen.nextId();
            assertTrue(ids.add(id));
            prev = id;
        }
        now[0] -= 5 * 60 * 1000L; // 回拨 5 分钟
        // 再发 9000 个：跨过 4096 序列边界，必然触发序列耗尽分支
        for (int i = 0; i < 9_000; i++) {
            long id = gen.nextId();
            assertTrue(id > prev, "回拨后 id 仍须严格递增");
            assertTrue(ids.add(id), "回拨后不得重复");
            prev = id;
        }
        assertEquals(1, gen.rollbackCount(), "回拨次数须可见，不能伪装成从未发生");
    }

    @Test
    void sequenceExhaustionOnFrozenClockAdvancesWithoutWaiting() {
        // 墙钟完全停住，连发 5000 个（>4096）：逻辑时钟应前进，不能原地自旋。
        long frozen = 1_710_000_000_000L;
        var gen = new SnowflakeIdGenerator(5, () -> frozen);
        Set<Long> ids = new HashSet<>();
        long prev = -1;
        for (int i = 0; i < 5_000; i++) {
            long id = gen.nextId();
            assertTrue(id > prev, "冻结时钟下序列耗尽后 id 仍须递增");
            assertTrue(ids.add(id));
            prev = id;
        }
        assertEquals(0, gen.rollbackCount(), "时钟未回拨则回拨计数为 0");
    }

    @Test
    void concurrentSameGeneratorNoDuplicates() throws Exception {
        var gen = new SnowflakeIdGenerator(42);
        int threads = 8, perThread = 50_000;
        Set<Long> pool = ConcurrentHashMap.newKeySet();
        ExecutorService es = Executors.newFixedThreadPool(threads);
        var start = new CountDownLatch(1);
        for (int t = 0; t < threads; t++) {
            es.submit(() -> {
                try {
                    start.await();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                for (int i = 0; i < perThread; i++) {
                    pool.add(gen.nextId());
                }
            });
        }
        start.countDown();
        es.shutdown();
        assertTrue(es.awaitTermination(60, TimeUnit.SECONDS));
        assertEquals((long) threads * perThread, pool.size());
    }
}
