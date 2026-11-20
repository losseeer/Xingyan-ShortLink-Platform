package com.xingyan.shortlink.common.db;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 钉住字典库连接契约：admin 与 jump 都从这里取参数，任何漂移都会让两边连到不同库/不同超时。 */
class XslBaseContractTest {

    @Test
    void jdbcUrlHasDatabaseAndTimeouts() {
        String url = XslBaseContract.jdbcUrl("mysql", 3306);
        assertEquals("jdbc:mysql://mysql:3306/xsl_base"
                + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"
                + "&connectTimeout=2000&socketTimeout=3000", url);
    }

    @Test
    void poolAndTimeoutAreBounded() {
        assertEquals(2, XslBaseContract.MAX_POOL_SIZE);
        assertEquals(0, XslBaseContract.MIN_IDLE);
        assertEquals(1500L, XslBaseContract.CONNECTION_TIMEOUT_MS);
        assertTrue(XslBaseContract.INITIALIZATION_FAIL_TIMEOUT < 0, "字典库不可达不该阻止启动");
    }
}
