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
 * 风控规则接口。规则是全局字典（与 {@code xsl_base.tenant}/{@code domain_pool} 同级），因此不读 X-Tenant-Id。
 *
 * 挂在 {@code /internal/**}：nginx 没有这一前缀的 location（裸 `/` 交给 jump，jump 无此路由），网关也只护
 * {@code /api/}，所以入口只有 compose 网络内与宿主 127.0.0.1:8030——改一次全局字典不该是租户能力。
 */
@RestController
@RequestMapping("/internal/risk")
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
