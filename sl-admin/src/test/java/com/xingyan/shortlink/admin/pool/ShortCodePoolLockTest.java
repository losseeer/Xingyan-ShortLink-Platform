package com.xingyan.shortlink.admin.pool;

import com.xingyan.shortlink.admin.support.RedisTest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 补池锁的释放契约（活体 Redis）：只解自己那把。
 * 补池耗时超过锁 TTL 时锁已易主，无条件 delete 会把别人的锁删掉，两个实例就会同时灌池。
 */
class ShortCodePoolLockTest {

    private static final int NS = 9996;
    private static final String LOCK = "sl:pool:refill:lock:" + NS;

    private static LettuceConnectionFactory redisFactory;
    private static StringRedisTemplate redis;

    @BeforeAll
    static void up() {
        assumeTrue(RedisTest.credentialsPresent("XSL_REDIS_PASSWORD"), "缺 XSL_REDIS_PASSWORD（make verify 会从 .env 注入）");
        assumeTrue(redisUp());
        redisFactory = RedisTest.local();
        redisFactory.afterPropertiesSet();
        redis = new StringRedisTemplate(redisFactory);
        redis.afterPropertiesSet();
    }

    @AfterAll
    static void down() {
        if (redis != null) {
            redis.delete(List.of(LOCK));
        }
        if (redisFactory != null) {
            redisFactory.destroy();
        }
    }

    @Test
    void releaseDoesNotTouchAnotherHolderLock() {
        redis.opsForValue().set(LOCK, "owner-A", Duration.ofSeconds(60));
        Long released = redis.execute(ShortCodePoolService.RELEASE_LOCK, List.of(LOCK), "owner-B");
        assertEquals(0L, released, "不是自己写的值就不能删");
        assertEquals("owner-A", redis.opsForValue().get(LOCK));

        released = redis.execute(ShortCodePoolService.RELEASE_LOCK, List.of(LOCK), "owner-A");
        assertEquals(1L, released, "值匹配才释放");
        assertNull(redis.opsForValue().get(LOCK));
    }

    @Test
    void refillSkipsWhileAnotherInstanceHoldsTheLock() {
        redis.opsForValue().set(LOCK, "owner-A", Duration.ofSeconds(60));
        ShortCodePoolService pool = new ShortCodePoolService(redis, null, NS, 50, 0.2);

        assertEquals(0, pool.refill(), "抢不到锁就跳过，不进补池分支");
        assertEquals("owner-A", redis.opsForValue().get(LOCK), "跳过的一轮不能动别人的锁");

        Long ttl = redis.getExpire(LOCK);
        assertTrue(ttl != null && ttl > 0, "锁的 TTL 由持有者管，跳过方不得续期或清零");
        redis.delete(LOCK);
    }

    private static boolean redisUp() {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", 6380), 1000);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
