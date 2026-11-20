package com.xingyan.shortlink.common.route;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 钉住跨模块 Redis 键的格式：写方 sl-admin 与读方 sl-jump 都从 RouteCacheContract 取键，
 * 前缀一旦漂移，L2 会永久 miss 打爆 DB、配额对账会读到错键——而且没有编译期告警。
 */
class RouteCacheContractTest {

    @Test
    void keysHaveStablePrefixes() {
        assertEquals("sl:r:abcd123", RouteCacheContract.routeKey("abcd123"));
        assertEquals("sl:r:nx:abcd123", RouteCacheContract.nullMarkKey("abcd123"));
        assertEquals("sl:cnt:abcd123", RouteCacheContract.accessCounterKey("abcd123"));
    }

    @Test
    void evictChannelAndLuaAreStable() {
        assertEquals("xsl:route:evict", RouteCacheContract.EVICT_CHANNEL);
        org.junit.jupiter.api.Assertions.assertTrue(
                RouteCacheContract.SET_IF_NEWER_LUA.contains("redis.call('GET', KEYS[1])"));
    }
}
