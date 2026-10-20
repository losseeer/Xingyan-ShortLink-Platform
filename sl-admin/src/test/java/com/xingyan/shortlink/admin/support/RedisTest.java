package com.xingyan.shortlink.admin.support;

import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

/**
 * 活体测试用的本机 Redis 连接（M5-04：Redis 从免密改成 requirepass）。
 *
 * <p>为什么要收成一处：口令这件事散在 9 个测试文件里就会漂——有人忘了设就得到 NOAUTH，
 * 症状长得像"Redis 挂了"，而真正的原因是环境。测试统一走这里，
 * 缺口令的机器仍旧在 XSL_MYSQL_PASSWORD 那一步整体跳过（各测试自己的 assumeTrue），
 * 所以这里不需要再造一套跳过逻辑。
 */
public final class RedisTest {

    private RedisTest() {
    }

    /** compose 暴露在宿主 6380 上的 Redis（本机 Homebrew 占了 6379，见 deploy/compose/docker-compose.yml 的注释）。 */
    public static LettuceConnectionFactory local() {
        LettuceConnectionFactory f = new LettuceConnectionFactory("127.0.0.1", 6380);
        String password = System.getenv("XSL_REDIS_PASSWORD");
        if (password != null && !password.isBlank()) {
            f.setPassword(password);
        }
        return f;
    }
}
