package com.xingyan.shortlink.admin.support;

import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

/**
 * 活体测试统一使用的本机 Redis 连接：口令只从环境变量 {@code XSL_REDIS_PASSWORD} 读取，
 * 缺失时按免密连接。端口可达性仍由各测试自己的 assumeTrue 判，这里只给凭据前提。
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
