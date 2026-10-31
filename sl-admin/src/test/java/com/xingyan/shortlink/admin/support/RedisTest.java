package com.xingyan.shortlink.admin.support;

import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

/**
 * 活体测试统一使用的本机 Redis 连接：口令只从环境变量 {@code XSL_REDIS_PASSWORD} 读取，
 * 缺失时按免密连接。跳过边界在各测试自己的 assumeTrue 里，这里不再造一套。
 */
public final class RedisTest {

    private RedisTest() {
    }

    /** compose 暴露在宿主 6380 上的 Redis（6379 被本机其他服务占用，见 deploy/compose/docker-compose.yml）。 */
    public static LettuceConnectionFactory local() {
        LettuceConnectionFactory f = new LettuceConnectionFactory("127.0.0.1", 6380);
        String password = System.getenv("XSL_REDIS_PASSWORD");
        if (password != null && !password.isBlank()) {
            f.setPassword(password);
        }
        return f;
    }
}
