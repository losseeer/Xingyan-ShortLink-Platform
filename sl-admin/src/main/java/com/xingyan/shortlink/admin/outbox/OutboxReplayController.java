package com.xingyan.shortlink.admin.outbox;

import com.xingyan.shortlink.common.api.ApiResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * outbox 手动补偿接口，与定时任务同一份逻辑。
 * 刻意放在 /api/ 前缀之外：网关与 nginx 只路由 /api/**，不经租户 HMAC、对外域名不可达，
 * 内部属性由网络拓扑保证而非命名约定，因此不单独配凭据。
 */
@RestController
public class OutboxReplayController {

    private final OutboxSyncService syncService;

    public OutboxReplayController(OutboxSyncService syncService) {
        this.syncService = syncService;
    }

    /**
     * ?short_code=xxx 只补该链接，不带则整轮补偿，与定时任务同逻辑。
     * ?includeDead=true 才捞 status=2 死信，默认关闭：死信此前已失败过，
     * 自动重放会让坏 payload 反复占批次额度，必须由人工点名开启。
     */
    @PostMapping("/internal/outbox/replay")
    public Map<String, Object> replay(@RequestParam(name = "short_code", required = false) String shortCode,
                                      @RequestParam(name = "includeDead", defaultValue = "false") boolean includeDead) {
        OutboxSyncService.Summary s = syncService.syncOnce(shortCode, includeDead);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("scanned", s.scanned());
        data.put("scanned_dead", s.scannedDead());
        data.put("include_dead", includeDead);
        data.put("applied", s.applied());
        data.put("inserted", s.inserted());
        data.put("superseded", s.superseded());
        data.put("failed", s.failed());
        data.put("backlog", s.backlog());
        data.put("oldest_age_seconds", s.oldestAgeSeconds());
        return ApiResponse.ok(data);
    }
}
