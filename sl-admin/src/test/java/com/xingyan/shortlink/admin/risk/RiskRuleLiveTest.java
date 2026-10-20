package com.xingyan.shortlink.admin.risk;

import com.xingyan.shortlink.common.error.ErrorCode;
import com.xingyan.shortlink.admin.link.BizException;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import com.xingyan.shortlink.admin.support.RedisTest;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 规则表真源与校验（M4-03，DESIGN 5.3/6.2 双轨）。活体：连本机 xsl_base（缺口令或库不可达则跳过）。
 *
 * <p>为什么值得为一张四行的字典库写活体测试：校验器是这条链上<b>唯一</b>的护栏——jump 侧对非法规则
 * 只会"计数 + 跳过"，所以一条非法值一旦落库，表现是"这条规则从此没生效"，看板上只是某个计数偏小，
 * 谁都不会报错。那种失败只能在写入前挡住。
 */
class RiskRuleLiveTest {

    private static JdbcTemplate jdbc;
    private static RiskRuleService service;
    private List<Map<String, Object>> seed;

    @BeforeEach
    void up() {
        String password = System.getenv("XSL_MYSQL_PASSWORD");
        assumeTrue(password != null && !password.isBlank(), "缺 XSL_MYSQL_PASSWORD（make verify 会从 .env 注入）");
        assumeTrue(portOpen(), "MySQL 3307 不可达");
        if (service == null) {
            HikariDataSource ds = com.xingyan.shortlink.admin.link.XslBase.open(
                    "127.0.0.1", 3307, "root", password, "xsl-risk-rule-test");
            ds.setConnectionTimeout(4000);
            jdbc = new JdbcTemplate(ds);
            LettuceConnectionFactory cf = RedisTest.local();
            cf.afterPropertiesSet();
            StringRedisTemplate redis = new StringRedisTemplate(cf);
            redis.afterPropertiesSet();
            service = new RiskRuleService(jdbc, redis, new SimpleMeterRegistry());
        }
        seed = service.list();
    }

    private static boolean portOpen() {
        try (java.net.Socket s = new java.net.Socket()) {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", 3307), 800);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @AfterEach
    void restore() {
        if (service == null || seed == null) {
            return;
        }
        List<RiskRuleService.RuleForm> back = seed.stream()
                .map(r -> new RiskRuleService.RuleForm((String) r.get("type"), (String) r.get("match_value"),
                        ((Number) r.get("score")).intValue(), ((Number) r.get("priority")).intValue(),
                        ((Number) r.get("enabled")).intValue(), (String) r.get("remark")))
                .toList();
        service.replaceAll(back);
    }

    @Test
    void seedHasTheFourTypesWithTwoEnabledByDefault() {
        Map<String, Integer> byType = enabledByType();
        assertEquals(4, byType.size(), "四类事实都该有一行：删掉一行等于那条规则从此不可能生效");
        assertEquals(1, byType.get("rate_over"));
        assertEquals(1, byType.get("ua_headless"));
        assertEquals(0, byType.get("referer_absent"), "默认关：理由写在 DESIGN 5.3 与种子注释里（无 Referer 会成片误伤）");
        assertEquals(0, byType.get("idc_cidr"), "默认关：本机的 docker 网段就在样例段里，开着会把全部测试流量判成机房");
    }

    @Test
    void invalidRulesAreRejectedWholeBatchAndNothingIsWritten() {
        int before = service.list().size();
        assertMessageContains(List.of(form("no_such_type", "", 20, 10, 1)), "不认识");
        assertMessageContains(List.of(form("ua_headless", "", 20, 20, 1)), "匹配值");
        assertMessageContains(List.of(form("ua_headless", "a", 101, 20, 1)), "0–100");
        assertMessageContains(List.of(form("idc_cidr", "10.0.0.0/33", 30, 40, 1)), "CIDR");
        assertMessageContains(List.of(form("rate_over", "", 25, 10, 1), form("rate_over", "", 10, 20, 1)), "出现两次");
        assertMessageContains(List.of(), "不能整体置空");
        assertEquals(before, service.list().size(), "任一条非法就整批不落库（半套规则是最难查的状态）");
    }

    @Test
    void changeIsReportedAsChangedAndSameSubmitIsNoop() {
        List<RiskRuleService.RuleForm> tweaked = seed.stream()
                .map(r -> new RiskRuleService.RuleForm((String) r.get("type"), (String) r.get("match_value"),
                        "ua_headless".equals(r.get("type")) ? 21 : ((Number) r.get("score")).intValue(),
                        ((Number) r.get("priority")).intValue(), ((Number) r.get("enabled")).intValue(),
                        (String) r.get("remark")))
                .toList();
        Map<String, Object> first = service.replaceAll(tweaked);
        assertEquals(true, first.get("changed"), "改了分值就该报 changed=true（并触发一次失效广播）");
        assertEquals(21, scoreOf("ua_headless"));

        Map<String, Object> second = service.replaceAll(tweaked);
        assertEquals(false, second.get("changed"),
                "重复提交同一份规则不该报 changed=true——否则每次保存都白刷两个实例的快照");
        assertNotEquals(null, second.get("version"));
    }

    private int scoreOf(String type) {
        return service.list().stream().filter(r -> type.equals(r.get("type")))
                .map(r -> ((Number) r.get("score")).intValue()).findFirst().orElse(-1);
    }

    private Map<String, Integer> enabledByType() {
        Map<String, Integer> out = new java.util.LinkedHashMap<>();
        for (Map<String, Object> r : service.list()) {
            out.put((String) r.get("type"), ((Number) r.get("enabled")).intValue());
        }
        return out;
    }

    private static RiskRuleService.RuleForm form(String type, String match, int score, int priority, int enabled) {
        return new RiskRuleService.RuleForm(type, match, score, priority, enabled, "test");
    }

    private void assertMessageContains(List<RiskRuleService.RuleForm> rules, String fragment) {
        BizException e = assertThrows(BizException.class, () -> service.replaceAll(rules));
        assertEquals(ErrorCode.VALIDATION_FAILED, e.getErrorCode(), "必须是 400 那一类，不是 500");
        assertTrue(e.getMessage().contains(fragment), "报错要指到点上，实际：" + e.getMessage());
    }
}
