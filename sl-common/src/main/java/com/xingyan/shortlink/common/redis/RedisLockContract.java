package com.xingyan.shortlink.common.redis;

/**
 * 分布式占位锁的两端契约：值必须是本次持有者的标识，释放前比较值。
 * 持有者超过 TTL 时锁已易主，无条件 delete 会解掉别人的锁。
 */
public final class RedisLockContract {

    /** KEYS[1]=锁键，ARGV[1]=本次写入的值；值匹配才删，返回 1 表示确实是自己释放的。 */
    public static final String RELEASE_LUA = """
            if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end
            """;

    private RedisLockContract() {
    }
}
