package com.xingyan.shortlink.common.db;

/** xsl_base 字典库的连接契约：admin 与 jump 共用，避免两边各抄一份连接参数产生漂移。零依赖，不引 JDBC。 */
public final class XslBaseContract {

    /** 字典库库名（不分片）。 */
    public static final String DATABASE = "xsl_base";

    /** JDBC URL 的查询串部分：SSL/时区/连接与 socket 超时，两侧必须逐字符一致。 */
    public static final String JDBC_PARAMS =
            "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"
                    + "&connectTimeout=2000&socketTimeout=3000";

    /** 字典读连接池上限；idle 归零。 */
    public static final int MAX_POOL_SIZE = 2;
    public static final int MIN_IDLE = 0;

    /** 等连接上限 1500ms，避免字典读慢拖满 Hikari 默认 30s。 */
    public static final long CONNECTION_TIMEOUT_MS = 1500;

    /** 字典库暂不可达不阻止启动。 */
    public static final long INITIALIZATION_FAIL_TIMEOUT = -1;

    /** 拼字典库 JDBC URL。 */
    public static String jdbcUrl(String host, int port) {
        return "jdbc:mysql://" + host + ":" + port + "/" + DATABASE + JDBC_PARAMS;
    }

    private XslBaseContract() {
    }
}
