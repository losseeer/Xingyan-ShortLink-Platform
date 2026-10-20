package com.xingyan.shortlink.admin.ua;

import com.xingyan.shortlink.common.api.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * UA 特征表接口（DESIGN 7.2，M4-05）。
 *
 * <p>与评分规则那组一样<b>不带 X-Tenant-Id</b>：特征表是全局字典，按租户各有一套
 * 会让"为什么这批流量认不出容器"变成一道要问四遍的题。它是运维动作，走直连 8030，
 * 不对看板开放（看板只反代 {@code /api/v1/stats/**}）。
 */
@RestController
@RequestMapping("/api/v1/ua")
public class UaFeatureController {

    private final UaFeatureService features;

    public UaFeatureController(UaFeatureService features) {
        this.features = features;
    }

    @GetMapping("/features")
    public Map<String, Object> list() {
        return ApiResponse.ok(Map.of("features", features.list()));
    }

    /** 整体替换：一次请求描述"以后应该是哪几行"，没提交的就是删掉（同路由规则、同评分规则）。 */
    @PutMapping("/features")
    public Map<String, Object> replace(@RequestBody Request req) {
        return ApiResponse.ok(features.replaceAll(req.features()));
    }

    public record Request(List<UaFeatureService.RowForm> features) {
    }
}
