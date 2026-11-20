package com.xingyan.shortlink.jump.ua;

import com.xingyan.shortlink.common.route.UaClassifier;
import com.xingyan.shortlink.common.route.UaContainer;
import com.xingyan.shortlink.common.route.UaDevice;
import com.xingyan.shortlink.common.route.UaFeature;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 脏行隔离：库里出现 feature_key='unknown' 时只跳过那一行并计数，不能让整份特征表刷新被丢弃、永久停在旧版本。
 * 根因是 compile 曾经用 fromKey().isPresent() 认下了 unknown（它是枚举里的兜底值），
 * 随后 UaClassifier 构造显式拒绝它抛异常，被 load() catch 吞掉后整表回退。
 */
class UaFeatureDirtyRowTest {

    @SuppressWarnings("unchecked")
    @Test
    void unknownKeyRowDoesNotDiscardWholeRefresh() throws Exception {
        // 5 行：container/wechat 合法、container/unknown 脏、device/ios 合法、device/unknown 脏
        String[][] raw = {
                {"container", "wechat", "micromessenger"},
                {"container", "unknown", "x"},
                {"device", "ios", "iphone"},
                {"device", "unknown", "x"},
        };
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(RowMapper.class))).thenAnswer(inv -> {
            RowMapper<?> mapper = inv.getArgument(1);
            java.util.List<Object> out = new java.util.ArrayList<>();
            for (int i = 0; i < raw.length; i++) {
                String[] r = raw[i];
                ResultSet rs = mock(ResultSet.class);
                when(rs.getString(1)).thenReturn(r[0]);
                when(rs.getString(2)).thenReturn(r[1]);
                when(rs.getString(3)).thenReturn(r[2]);
                out.add(mapper.mapRow(rs, i));
            }
            return out;
        });

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        UaClassifier initial = new UaClassifier(
                List.of(new UaFeature("qq", List.of("mqqbrowser"))),
                List.of(new UaFeature("android", List.of("android"))));
        UaFeatureSource source = new UaFeatureSource(jdbc, 3600, initial, registry);

        UaClassifier refreshed = source.load();

        assertNotSame(initial, refreshed, "有合法行时整表必须换版，不能被 unknown 脏行拖回旧版本");
        assertEquals(UaContainer.WECHAT,
                refreshed.classify("Mozilla/5.0 (iPhone) MicroMessenger/8.0.40").container());
        assertEquals(UaDevice.IOS,
                refreshed.classify("Mozilla/5.0 (iPhone) MicroMessenger/8.0.40").device());
        assertEquals(1.0, registry.counter("xsl_jump_ua_feature_unusable_total", "dim", "container").count(),
                "container 的 unknown 脏行被跳过并计数");
        assertEquals(1.0, registry.counter("xsl_jump_ua_feature_unusable_total", "dim", "device").count(),
                "device 的 unknown 脏行同样只影响自己那一行");
    }
}
