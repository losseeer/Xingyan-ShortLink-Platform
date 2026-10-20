package com.xingyan.shortlink.jump.risk;

import com.xingyan.shortlink.common.risk.RiskContract;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * 判定依据变更的失效订阅（M4-03/M4-05，DESIGN 8.4）。与路由失效广播同性质：
 * <b>尽力而为的加速器</b>，丢了就退化成 {@code xsl.jump.{risk,ua}.refresh-seconds} 的 TTL 自愈，
 * 不进正确性链路、不因订阅失败而影响启动。
 *
 * <p>收到消息只做一件事：把两份快照的下次读取时间提前。<b>不在订阅线程里查库</b>——那是 M3-02 那条
 * 经验（订阅回调跑在 Redis 客户端的监听线程上，慢 IO 会把后续消息一起堵死）。
 *
 * <p><b>一条通道喂两张表是刻意的</b>（DESIGN 6.2 M4-05 那条）：通道的语义是"判定依据变了，去重读字典"，
 * 载荷是常量 {@code reload}，不带"变的是哪张表"这种判别位——加了判别位就退回 M4-03 避开的那个坑
 * （靠保留字区分两类消息）。多出来的代价只是另一张表也重读一次，而它本来每隔 TTL 也要读一次。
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
