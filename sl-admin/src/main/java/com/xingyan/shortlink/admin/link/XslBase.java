package com.xingyan.shortlink.admin.link;

import com.xingyan.shortlink.common.db.XslBaseContract;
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
 * 连接配方（库名/超时/池大小）由零依赖的 {@link XslBaseContract} 单点维护，与数据面 XslBaseJdbc 共用，
 * 避免各抄一份后任一侧漂移；connectionTimeout=1500ms 避免读字典失败时把请求拖满默认 30s。
 */
public final class XslBase {

    private XslBase() {
    }

    public static HikariDataSource open(String host, int port, String user, String password, String poolName) {
        HikariConfig cfg = new HikariConfig();
        cfg.setPoolName(poolName);
        cfg.setJdbcUrl(XslBaseContract.jdbcUrl(host, port));
        cfg.setUsername(user);
        cfg.setPassword(password);
        cfg.setMaximumPoolSize(XslBaseContract.MAX_POOL_SIZE);
        cfg.setMinimumIdle(XslBaseContract.MIN_IDLE);
        cfg.setConnectionTimeout(XslBaseContract.CONNECTION_TIMEOUT_MS);
        cfg.setInitializationFailTimeout(XslBaseContract.INITIALIZATION_FAIL_TIMEOUT);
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
