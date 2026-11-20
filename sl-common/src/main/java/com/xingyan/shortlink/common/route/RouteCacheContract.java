package com.xingyan.shortlink.common.route;

/**
 * 路由缓存的两端契约：写方 sl-admin，读方 sl-jump。
 * 通道名与 Lua 必须逐字符一致，故收在零依赖的 sl-common 单点维护。
 */
public final class RouteCacheContract {

    /**
     * 缓存失效广播通道，载荷就是短码字符串，订阅方只做本地剔除。
     * 尽力而为、不持久化：丢消息退化为 L1 的 30s TTL，正确性由 {@link #SET_IF_NEWER_LUA} 保住。
     */
    public static final String EVICT_CHANNEL = "xsl:route:evict";

    /**
     * 只允许把缓存变得更新：当前值的 version 不低于待写 version 时返回 0、不动缓存。
     * KEYS[1]=sl:r:{code}，ARGV[1]=route_json，ARGV[2]=version，ARGV[3]=TTL 秒。
     */
    public static final String SET_IF_NEWER_LUA = """
            local cur = redis.call('GET', KEYS[1])
            if cur then
              local ok, obj = pcall(cjson.decode, cur)
              if ok and obj and tonumber(obj.version) and tonumber(obj.version) >= tonumber(ARGV[2]) then
                return 0
              end
            end
            redis.call('SET', KEYS[1], ARGV[1], 'EX', tonumber(ARGV[3]))
            return 1
            """;

    /** 路由缓存 L2 键。写方（sl-admin 发布）与读方（sl-jump 三级读）必须算出同一个键。 */
    public static String routeKey(String code) {
        return "sl:r:" + code;
    }

    /** 空值标记键：回源确认"查无此码"时写入，防缓存穿透。 */
    public static String nullMarkKey(String code) {
        return "sl:r:nx:" + code;
    }

    /** access_limit 剩余配额键：数据面扣减与管理面对账读到的是同一把键。 */
    public static String accessCounterKey(String code) {
        return "sl:cnt:" + code;
    }

    private RouteCacheContract() {
    }
}
