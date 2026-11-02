package com.xingyan.shortlink.jump.support;

import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

/**
 * 活体测试用的本机 Redis 连接：口令取自 XSL_REDIS_PASSWORD（Redis 启用了 requirepass）。
 *
 * <p>收成一处是因为口令散在多个测试文件里会漂：漏设就得到 NOAUTH，看起来像 Redis 挂了，
 * 真正的原因是环境。缺口令的机器由各测试自己的 assumeTrue 整体跳过，这里不再造一套跳过逻辑。
 */
public final class RedisTest {

    private RedisTest() {
    }

    /** 活体测试的凭据前提：口令只从环境变量来（make verify 会 include .env 并 export），缺口令时端口可达也连不上。 */
    public static boolean credentialsPresent(String... keys) {
        for (String key : keys) {
            String v = System.getenv(key);
            if (v == null || v.isBlank()) {
                return false;
            }
        }
        return true;
    }

    /** compose 暴露在宿主 6380 上的 Redis（6379 留给本机 Homebrew）。 */
    public static LettuceConnectionFactory local() {
        LettuceConnectionFactory f = new LettuceConnectionFactory("127.0.0.1", 6380);
        String password = System.getenv("XSL_REDIS_PASSWORD");
        if (password != null && !password.isBlank()) {
            f.setPassword(password);
        }
        return f;
    }
}
