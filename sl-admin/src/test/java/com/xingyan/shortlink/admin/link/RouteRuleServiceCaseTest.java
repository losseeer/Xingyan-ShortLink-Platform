package com.xingyan.shortlink.admin.link;

import com.xingyan.shortlink.common.admission.UrlAdmissionChecker;
import com.xingyan.shortlink.common.error.ErrorCode;
import com.xingyan.shortlink.common.route.RouteRule;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 落库前的大小写收口：写侧 validateOne 用 lower() 只做校验，读侧 DynamicRouteResolver 是字面 switch。
 * 存的若还是原样大小写，规则会被 200 接受却永不命中。
 */
class RouteRuleServiceCaseTest {

    private static final String OK_URL = "https://mock.ticketsales.test/show/1";

    private final RouteRuleService service = new RouteRuleService(null,
            new UrlAdmissionChecker(Set.of("mock.ticketsales.test")));

    @Test
    void normalisesConditionTypeAndOpBeforeReturning() {
        List<RouteRule> compiled = service.validateAndCompile(List.of(h5(1, "Device", "EQ", "ios")));

        assertEquals(RouteRule.DEVICE, compiled.get(0).conditionType());
        assertEquals("eq", compiled.get(0).conditionOp());
    }

    @Test
    void acceptsDefaultRuleInAnyCaseAsUnconditional() {
        List<RouteRule> compiled = service.validateAndCompile(
                List.of(new RouteRule(1, "DEFAULT", "ANY", null, RouteRule.T_H5, OK_URL, null, null)));

        assertEquals(RouteRule.DEFAULT, compiled.get(0).conditionType());
        assertTrue(compiled.get(0).unconditional());
    }

    @Test
    void caseVariantsCollideAsTheSameCondition() {
        var e = assertThrows(BizException.class, () -> service.validateAndCompile(
                List.of(h5(1, "Device", "EQ", "ios"), h5(2, "device", "eq", "ios"))));

        assertEquals(ErrorCode.VALIDATION_FAILED, e.getErrorCode());
        assertEquals(HttpStatus.BAD_REQUEST, e.getStatus());
        assertTrue(e.getMessage().contains("duplicated condition"), e.getMessage());
    }

    private static RouteRule h5(int priority, String type, String op, String value) {
        return new RouteRule(priority, type, op, value, RouteRule.T_H5, OK_URL, null, null);
    }
}
