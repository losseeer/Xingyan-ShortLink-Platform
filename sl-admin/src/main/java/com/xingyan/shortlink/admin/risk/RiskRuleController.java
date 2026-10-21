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
 * 风控规则接口。
 *
 * 刻意不带 X-Tenant-Id：规则是全局字典（与 {@code xsl_base.tenant}/{@code domain_pool} 同级），不分租户。
 * 这组端点是运维动作，走直连 8030 或经网关的管理面路径，不对看板开放
 * （看板只反代 {@code /api/v1/stats/**}）。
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

    /** 整体替换：一次请求提交全量目标规则，与 {@code PUT /links/{code}/rules} 同语义。 */
    @PutMapping("/rules")
    public Map<String, Object> replace(@RequestBody Request req) {
        return ApiResponse.ok(rules.replaceAll(req.rules()));
    }

    public record Request(List<RiskRuleService.RuleForm> rules) {
    }
}
