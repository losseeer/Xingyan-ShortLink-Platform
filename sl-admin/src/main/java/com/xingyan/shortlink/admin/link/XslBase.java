package com.xingyan.shortlink.admin.link;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.function.Consumer;

/**
 * xsl_base 字典库（不分片，含 tenant/domain_pool/risk_rule/ua_feature）的连接配方，域名池与两张字典共用。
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

    /**
     * 把一段写放进同一个事务。整体替换要么全进去要么一行不进：
     * 半新半旧的字典会被 jump 编译成一套没人打算用的规则或特征，而且读侧无从察觉。
     * 拿不到 DataSource（注入的是现成模板）时退回直写，语义与不包事务时一致。
     * 没走到 commit 就退出时不显式回滚：连接归还 Hikari 池时由池复位 autoCommit 并回滚未提交事务。
     */
    public static void writeAtomically(JdbcTemplate base, Consumer<JdbcTemplate> writes) {
        DataSource ds = base.getDataSource();
        if (ds == null) {
            writes.accept(base);
            return;
        }
        try (Connection c = ds.getConnection()) {
            c.setAutoCommit(false);
            writes.accept(new JdbcTemplate(new SingleConnectionDataSource(c, true)));
            c.commit();
        } catch (SQLException e) {
            throw new IllegalStateException("xsl_base 整体替换失败", e);
        }
    }
}
