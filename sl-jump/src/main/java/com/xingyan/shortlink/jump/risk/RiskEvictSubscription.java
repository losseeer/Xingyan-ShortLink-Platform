package com.xingyan.shortlink.jump.risk;

import com.xingyan.shortlink.common.risk.RiskContract;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * 规则变更的失效订阅（M4-03，DESIGN 8.4）。与路由失效广播同性质：
 * <b>尽力而为的加速器</b>，丢了就退化成 {@code xsl.risk.refresh-seconds} 的 TTL 自愈，
 * 不进正确性链路、不因订阅失败而影响启动。
 *
 * <p>收到消息只做一件事：把下次读取时间提前。<b>不在订阅线程里查库</b>——那是 M3-02 那条
 * 经验（订阅回调跑在 Redis 客户端的监听线程上，慢 IO 会把后续消息一起堵死）。
 */
@Configuration
public class RiskEvictSubscription {

    @Bean
    public RedisMessageListenerContainer riskEvictContainer(StringRedisTemplate redis, RiskRuleSource rules) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(redis.getRequiredConnectionFactory());
        container.addMessageListener((MessageListener) (message, pattern) -> rules.invalidate(),
                new ChannelTopic(RiskContract.EVICT_CHANNEL));
        return container;
    }
}
