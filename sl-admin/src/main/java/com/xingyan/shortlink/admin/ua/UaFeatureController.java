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
 * UA 特征表接口。与评分规则一样不读 X-Tenant-Id：特征表是全局字典。
 * 可达面与 {@code /internal/risk/rules} 相同——只在 compose 网络内与宿主 127.0.0.1:8030，租户经网关到不了。
 */
@RestController
@RequestMapping("/internal/ua")
public class UaFeatureController {

    private final UaFeatureService features;

    public UaFeatureController(UaFeatureService features) {
        this.features = features;
    }

    @GetMapping("/features")
    public Map<String, Object> list() {
        return ApiResponse.ok(Map.of("features", features.list()));
    }

    /** 整体替换：一次请求提交全量目标行，未提交的删除（与路由规则、评分规则同语义）。 */
    @PutMapping("/features")
    public Map<String, Object> replace(@RequestBody Request req) {
        return ApiResponse.ok(features.replaceAll(req.features()));
    }

    public record Request(List<UaFeatureService.RowForm> features) {
    }
}
