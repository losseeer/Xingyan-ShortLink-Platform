package com.xingyan.shortlink.jump.risk;

import com.xingyan.shortlink.common.risk.RiskContract;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * 判定依据变更的失效订阅。与路由失效广播同性质：尽力而为的加速器，丢了就退化成
 * {@code xsl.jump.{risk,ua}.refresh-seconds} 的 TTL 自愈，不进正确性链路，也不因订阅失败影响启动。
 *
 * 收到消息只把两份快照的下次读取时间提前，不在订阅线程里查库——回调跑在 Redis 客户端的监听线程上，
 * 慢 IO 会把后续消息一起堵死。
 *
 * 一条通道喂两张表是刻意的：通道语义是"判定依据变了，去重读字典"，载荷是常量 {@code reload}，
 * 不带"变的是哪张表"的判别位。代价只是另一张表多读一次，而它本来每隔 TTL 也要读。
 */
@Configuration
public class RiskEvictSubscription {

    @Bean
    public RedisMessageListenerContainer riskEvictContainer(StringRedisTemplate redis,
                                                             RiskRuleSource rules,
                                                             com.xingyan.shortlink.jump.ua.UaFeatureSource features) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(redis.getRequiredConnectionFactory());
        container.addMessageListener((MessageListener) (message, pattern) -> {
            rules.invalidate();
            features.invalidate();
        }, new ChannelTopic(RiskContract.EVICT_CHANNEL));
        return container;
    }
}
