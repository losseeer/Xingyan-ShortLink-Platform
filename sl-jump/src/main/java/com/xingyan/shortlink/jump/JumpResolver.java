package com.xingyan.shortlink.jump;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 一次点击的决议入口。实现按 {@code xsl.jump.mode} 条件装配选一：
 * {@link Direct302Resolver}（永远 302）或 {@link DynamicRouteResolver}（默认，按 {@code route_json.rules} 做一级决策）。
 */
public interface JumpResolver {

    JumpDecision resolve(String code, HttpServletRequest request);
}
