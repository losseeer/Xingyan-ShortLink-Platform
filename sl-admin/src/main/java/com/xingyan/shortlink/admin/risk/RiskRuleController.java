package com.xingyan.shortlink.admin.risk;

import com.xingyan.shortlink.common.api.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 风控规则接口（DESIGN 7.2 的管理面那一族，M4-03）。
 *
 * <p>刻意<b>不带 X-Tenant-Id</b>：规则是全局字典（跟 {@code xsl_base.tenant}/{@code domain_pool} 一个级别），
 * 按租户各有一套评分规则会把"为什么我的流量里 bot 多"变成一道要问四遍的题。
 * 因此这一组端点是运维动作，走直连 8030 或经网关的管理面路径，不对看板开放
 * （看板只反代 {@code /api/v1/stats/**}，见 7.2）。
 */
@RestController
@RequestMapping("/api/v1/risk")
public class RiskRuleController {

    private final RiskRuleService rules;

    public RiskRuleController(RiskRuleService rules) {
        this.rules = rules;
    }

    @GetMapping("/rules")
    public Map<String, Object> list() {
        return ApiResponse.ok(Map.of("rules", rules.list()));
    }

    /** 整体替换（与 {@code PUT /links/{code}/rules} 同一语义：一次请求描述"以后应该是哪几条"）。 */
    @PutMapping("/rules")
    public Map<String, Object> replace(@RequestBody Request req) {
        return ApiResponse.ok(rules.replaceAll(req.rules()));
    }

    public record Request(List<RiskRuleService.RuleForm> rules) {
    }
}
