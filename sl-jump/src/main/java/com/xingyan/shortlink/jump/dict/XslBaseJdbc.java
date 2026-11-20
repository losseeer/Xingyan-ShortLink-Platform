package com.xingyan.shortlink.jump.dict;

import com.xingyan.shortlink.common.db.XslBaseContract;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

/**
 * 数据面读 xsl_base 字典库的连接配方，规则快照与特征快照共用一份。
 * 配方参数集中在零依赖的 {@link XslBaseContract}，与管理面 admin.link.XslBase 共用同一份契约：
 * enforcer 禁止 sl-jump 依赖 sl-admin，故不直接引用 admin 的类，但也不再各抄一份连接串/超时。
 * DataSource 刻意不注册为 bean：容器里出现 JdbcOperations 会让 Boot 放弃分片主库的 JdbcTemplate。
 */
public final class XslBaseJdbc {

    private XslBaseJdbc() {
    }

    public static HikariDataSource open(String host, int port, String user, String password, String poolName) {
        HikariConfig cfg = new HikariConfig();
        cfg.setPoolName(poolName);
        cfg.setJdbcUrl(XslBaseContract.jdbcUrl(host, port));
        cfg.setUsername(user);
        cfg.setPassword(password);
        cfg.setMaximumPoolSize(XslBaseContract.MAX_POOL_SIZE);
        cfg.setMinimumIdle(XslBaseContract.MIN_IDLE);
        // 字典读慢不该把一次跳转拖住：Hikari 默认等连接要 30s，契约里压到 1500ms
        cfg.setConnectionTimeout(XslBaseContract.CONNECTION_TIMEOUT_MS);
        cfg.setInitializationFailTimeout(XslBaseContract.INITIALIZATION_FAIL_TIMEOUT);
        return new HikariDataSource(cfg);
    }
}
