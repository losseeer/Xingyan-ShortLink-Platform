package com.xingyan.shortlink.common.route;

/**
 * 一条路由规则，服务端一级决策的单位。
 *
 * <p>存储双轨：行式真源是 MySQL {@code route_rule}（管理面逐条校验与冲突检查），
 * 编译产物进 {@code link_route.route_json.rules} 并按时序求值。数据面不回查 {@code route_rule}。
 *
 * <p>{@code time_window} 的 {@code conditionValue} 存 JSON 数组串（如 {@code ["2026-09-20","2026-09-30"]}），
 * 配合 {@code condition_op=between}：条件列是通用的 (type, op, value) 三元组，不按维度单独加列。
 *
 * @param conditionType ua_container / device / geo_province / time_window / default
 * @param conditionOp   eq / in / between / any
 * @param targetType    h5 / app_scheme / wx_urllink / intermediate
 */
public record RouteRule(
        int priority,
        String conditionType,
        String conditionOp,
        String conditionValue,
        String targetType,
        String targetUrl,
        String schemeUrl,
        String fallbackUrl) {

    public static final String UA_CONTAINER = "ua_container";
    public static final String DEVICE = "device";
    public static final String GEO_PROVINCE = "geo_province";
    public static final String TIME_WINDOW = "time_window";
    public static final String DEFAULT = "default";

    public static final String T_H5 = "h5";
    public static final String T_APP_SCHEME = "app_scheme";
    public static final String T_WX_URLLINK = "wx_urllink";
    public static final String T_INTERMEDIATE = "intermediate";

    /**
     * 是否无条件规则。不能命名为 {@code isDefault()}：Jackson 会把 {@code isXxx()} 当作派生属性，
     * 快照里会凭空多出一个 {@code default} 键。
     */
    public boolean unconditional() {
        return DEFAULT.equals(conditionType);
    }
}
