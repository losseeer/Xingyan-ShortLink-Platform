package com.xingyan.shortlink.common.route;

import java.util.List;

/**
 * UA 特征表的一条。
 *
 * @param key    词汇表取值，必须落在 {@link UaContainer} 或 {@link UaDevice} 的 key 上，
 *               同时是 {@code route_rule.condition_value} 与 {@code click_event.device_type/os} 的取值
 * @param tokens 在已转小写的 UA 中检索的子串，任一命中即算这条特征；条目之间按声明顺序取首个命中
 */
public record UaFeature(String key, List<String> tokens) {
}
