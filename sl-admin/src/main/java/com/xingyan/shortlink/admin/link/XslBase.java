package com.xingyan.shortlink.admin.link;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

/**
 * xsl_base 字典库（不分片，含 tenant/domain_pool/risk_rule）的连接配方，域名池与风险规则共用。
 * DataSource 刻意不注册为 bean：容器里出现 JdbcOperations 会让 Boot 放弃分片主库的 JdbcTemplate，
 * 管理面起不来；调用方各自 new JdbcTemplate(ds) 持有。
 * connectionTimeout 压到 1500ms，避免读字典失败时把请求拖满默认 30s；复制配方时勿丢这行。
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
        // 字典库暂不可达不阻止启动：连接失败交由首次读兜底
        cfg.setInitializationFailTimeout(-1);
        return new HikariDataSource(cfg);
    }
}
