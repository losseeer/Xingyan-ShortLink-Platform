package com.xingyan.shortlink.consumer.stats;

import com.xingyan.shortlink.common.api.ApiResponse;
import com.xingyan.shortlink.common.error.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/**
 * 看板只读接口的错误映射。
 *
 * <p>400 对应参数错误（窗口倒置、id 非法、limit 越界），页面可直接展示消息；
 * 503 对应 ClickHouse 不可读，页面须区分"数据源不可用"与"窗口内无点击"，
 * 因此两者必须用不同的 HTTP 状态与 code。
 *
 * <p>响应统一走 {@link ApiResponse} 信封，不另造错误形状。
 */
@RestControllerAdvice(assignableTypes = StatsController.class)
public class StatsExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(StatsExceptionHandler.class);
    /** 503 对外固定文案：ClickHouse 的原始响应体可能含库表名/版本/查询片段，不能透传到浏览器。 */
    private static final String BACKEND_MESSAGE = "统计数据源暂时不可用";

    @ExceptionHandler(StatsRequestException.class)
    public ResponseEntity<Map<String, Object>> onBadRequest(StatsRequestException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(ErrorCode.VALIDATION_FAILED, e.getMessage()));
    }

    @ExceptionHandler(StatsBackendException.class)
    public ResponseEntity<Map<String, Object>> onBackendDown(StatsBackendException e) {
        // 详情只写服务端日志（含 CH 原始响应，带完整堆栈），对外一律固定文案，避免信息泄露。
        log.error("[stats] ClickHouse 不可用，返回 503: {}", e.getMessage(), e);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiResponse.error(ErrorCode.INTERNAL_ERROR, BACKEND_MESSAGE));
    }
}
