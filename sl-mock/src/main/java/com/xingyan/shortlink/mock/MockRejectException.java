package com.xingyan.shortlink.mock;

import com.xingyan.shortlink.common.error.ErrorCode;
import org.springframework.http.HttpStatus;

/**
 * mock 侧拒收信号：由控制层翻成响应体，被拒数据不入台账或订单表。
 * 位于模块根包，回传与订单两条入口共用。
 */
public class MockRejectException extends RuntimeException {

    private final HttpStatus status;
    private final ErrorCode code;

    public MockRejectException(HttpStatus status, ErrorCode code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public ErrorCode code() {
        return code;
    }
}
