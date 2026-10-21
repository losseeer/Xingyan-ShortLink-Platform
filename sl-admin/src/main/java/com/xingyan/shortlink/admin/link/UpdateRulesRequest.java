package com.xingyan.shortlink.admin.link;

import com.xingyan.shortlink.common.route.RouteRule;

import java.util.List;

/**
 * PUT /api/v1/links/{code}/rules：整体替换规则。
 * 规则集合是有顺序语义的整体（priority 冲突、default 唯一），逐条 patch 的合并语义难以预测。
 */
public record UpdateRulesRequest(List<RouteRule> rules) {
}
