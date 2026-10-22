package com.xingyan.shortlink.jump.dict;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

/**
 * 数据面读 xsl_base 字典库的连接配方，规则快照与特征快照共用一份。
 * 配方与管理面 {@code admin.link.XslBase} 形状相同但各留一份：enforcer 禁止 sl-jump 依赖 sl-admin，
 * 而 sl-common 不带 JDBC/Hikari 依赖。DataSource 刻意不注册为 bean：容器里出现 JdbcOperations
 * 会让 Boot 放弃分片主库的 JdbcTemplate。
 */
public final class XslBaseJdbc {

    private XslBaseJdbc() {
    }

    public static HikariDataSource open(String host, int port, String user, String password, String poolName) {
        HikariConfig cfg = new HikariConfig();
        cfg.setPoolName(poolName);
        cfg.setJdbcUrl("jdbc:mysql://" + host + ":" + port + "/xsl_base"
                + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"
                + "&connectTimeout=2000&socketTimeout=3000");
        cfg.setUsername(user);
        cfg.setPassword(password);
        cfg.setMaximumPoolSize(2);
        cfg.setMinimumIdle(0);
        // 字典读慢不该把一次跳转拖住：Hikari 默认等连接要 30s
        cfg.setConnectionTimeout(1500);
        // 字典库暂不可达不阻止启动：连接失败交由首次读兜底
        cfg.setInitializationFailTimeout(-1);
        return new HikariDataSource(cfg);
    }
}
