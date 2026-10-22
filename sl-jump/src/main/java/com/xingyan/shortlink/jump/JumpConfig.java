package com.xingyan.shortlink.jump;

import com.xingyan.shortlink.common.id.SnowflakeIdGenerator;
import com.xingyan.shortlink.common.route.UaClassifier;
import com.xingyan.shortlink.common.route.UaFeature;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.util.List;

@Configuration
@EnableScheduling
@EnableConfigurationProperties(JumpConfig.UaProperties.class)
public class JumpConfig {

    /** xy_click_id 生成：节点号由部署身份算出（compose 给 jump-1/jump-2），重启后仍互不相同；没有身份才回落到随机。 */
    @Bean
    SnowflakeIdGenerator snowflakeIdGenerator(@Value("${XSL_INSTANCE:}") String instance) {
        return SnowflakeIdGenerator.forInstance(instance);
    }

    /**
     * UA 特征表只在 {@code application.yml} 里配一份，代码不留默认值，
     * 否则改配置不生效且启动日志看不出来。
     */
    @ConfigurationProperties(prefix = "xsl.jump.ua")
    public record UaProperties(List<UaFeature> containers, List<UaFeature> devices) {
    }

    @Bean
    UaClassifier uaClassifier(UaProperties props) {
        // key 在词汇表内、token 非空、不重复由 UaClassifier 构造时校验：
        // 配错就让服务起不来，而不是上线后路由规则静默不命中
        return new UaClassifier(props.containers(), props.devices());
    }

    /** 行为评分判定阈值；规则内容在 xsl_base.risk_rule，不在配置里。 */
    @Bean
    com.xingyan.shortlink.jump.risk.RiskScorer riskScorer(
            @org.springframework.beans.factory.annotation.Value("${xsl.jump.risk.is-bot-threshold:40}") int isBotThreshold) {
        return new com.xingyan.shortlink.jump.risk.RiskScorer(isBotThreshold);
    }
}
