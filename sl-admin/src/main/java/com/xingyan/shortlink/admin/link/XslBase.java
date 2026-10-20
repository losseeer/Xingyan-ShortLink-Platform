package com.xingyan.shortlink.admin.link;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

/**
 * 连 {@code xsl_base} 字典库的那份连接配方（DESIGN 4.1：字典库不分片，与 tenant/domain_pool/risk_rule 同库）。
 *
 * <p><b>为什么不注册成 Spring bean</b>：Boot 的 {@code JdbcTemplateAutoConfiguration} 一看见容器里有
 * {@code JdbcOperations} 就退让，那样分片主库（ShardingSphere）的 JdbcTemplate 反而会消失，
 * 整个管理面起不来。所以这里只交出 DataSource，由调用方各自 {@code new JdbcTemplate(ds)} 持有。
 *
 * <p>为什么把配方抽出来而不是各写一份：{@code connectionTimeout} 从默认 30s 压到 1.5s 这条
 * 是 M3-10 用一次 30.3s 的活体测试换来的（默认值会把"读一次字典"变成把业务请求拖住 30 秒）。
 * 抄第二份的时候最容易漏的就是这一行，而漏了以后症状是"偶发变慢"，不是报错。
 */
public final class XslBase {

    private XslBase() {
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
        cfg.setConnectionTimeout(1500);
        // 字典库暂时不可达不该让管理面起不来：连接失败留给第一次读时兜底
        cfg.setInitializationFailTimeout(-1);
        return new HikariDataSource(cfg);
    }
}
