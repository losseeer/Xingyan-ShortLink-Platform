package com.xingyan.shortlink.common.db;

/**
 * xsl_base 字典库的连接契约，零依赖（不引 JDBC/Hikari，sl-common 保持无 Spring/无驱动依赖）。
 *
 * <p>管理面 sl-admin 与数据面 sl-jump 都要连同一份字典库（tenant / domain_pool / risk_rule / ua_feature），
 * 但 enforcer 禁止 jump 依赖 admin，于是两边各自 new 连接池。连接配方曾各抄一份，任何一侧改了超时/池大小
 * 都不会被编译器发现（admin 源码里"复制配方时勿丢这行"的注释就是证据）。把纯参数收在这里单点维护，
 * 两侧 open() 只负责按契约建池，消除复制漂移；运行期仍是各自的 DataSource，不注册为 bean，
 * 不会影响 Boot 的分片 JdbcTemplate 装配。
 */
public final class XslBaseContract {

    /** 字典库库名（不分片）。 */
    public static final String DATABASE = "xsl_base";

    /** JDBC URL 的查询串部分：SSL/时区/连接与 socket 超时，两侧必须逐字符一致。 */
    public static final String JDBC_PARAMS =
            "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"
                    + "&connectTimeout=2000&socketTimeout=3000";

    /** 字典读连接上限：只读两张小表，2 个足够；idle 归零避免长期占着连接。 */
    public static final int MAX_POOL_SIZE = 2;
    public static final int MIN_IDLE = 0;

    /** 等连接上限 1500ms：字典读慢不该把一次跳转/请求拖满 Hikari 默认 30s。 */
    public static final long CONNECTION_TIMEOUT_MS = 1500;

    /** 字典库暂不可达不阻止启动：连接失败交由首次读兜底。 */
    public static final long INITIALIZATION_FAIL_TIMEOUT = -1;

    /** 拼出字典库 JDBC URL，两侧 open() 共用，杜绝各拼一份产生漂移。 */
    public static String jdbcUrl(String host, int port) {
        return "jdbc:mysql://" + host + ":" + port + "/" + DATABASE + JDBC_PARAMS;
    }

    private XslBaseContract() {
    }
}
