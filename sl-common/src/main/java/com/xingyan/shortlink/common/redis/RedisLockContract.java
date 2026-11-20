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

    /**
     * KEYS[1]=键，ARGV[1]=期望的当前值，ARGV[2]=新值，ARGV[3]=新 TTL 秒。
     * 仅当当前值仍是期望值时才替换并续期，返回 1；否则 0。
     * 幂等中间件用它写执行结果：执行超过 IN_PROGRESS_TTL 时占位已易主，旧请求不能覆盖新请求的结果。
     */
    public static final String REPLACE_IF_CURRENT_LUA = """
            if redis.call('get', KEYS[1]) == ARGV[1] then
              redis.call('set', KEYS[1], ARGV[2], 'EX', ARGV[3])
              return 1
            else
              return 0
            end
            """;

    /**
     * KEYS[1]=键，ARGV[1]=期望的当前值，ARGV[2]=TTL 秒。值仍是自己时才续期，返回 1；否则 0。
     * 幂等中间件的看门狗用它保活执行中标记：长请求执行期间不让占位过期，杜绝第二个请求重复执行。
     */
    public static final String RENEW_LUA = """
            if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('expire', KEYS[1], ARGV[2]) else return 0 end
            """;

    private RedisLockContract() {
    }
}
