package com.xingyan.shortlink.consumer.deadletter;

import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

import java.util.HashMap;
import java.util.Map;

/**
 * 死信投递专用 producer。与事件流共用一个 broker，但独立建工厂：
 * ① 键/值用 StringSerializer（死信原样保存原始 value，不做 ClickEvent 反序列化）；
 * ② acks=all，配合 DeadLetterPublisher 的同步等待，确保"死信落盘成功才提交主 topic 的 offset"。
 *
 * <p>单独声明而非复用自动配置的 kafkaTemplate：那个 bean 是 KafkaTemplate&lt;Object,Object&gt;，
 * 泛型不匹配，且死信的可靠性口径（同步确认）不该影响主链路的异步 producer。
 */
@Configuration
public class DeadLetterProducerConfig {

    @Bean
    @Qualifier("dlqKafkaTemplate")
    public KafkaTemplate<String, String> dlqKafkaTemplate(
            @Value("${spring.kafka.bootstrap-servers:localhost:9094}") String bootstrapServers) {
        Map<String, Object> props = new HashMap<>();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        props.put(ProducerConfig.ACKS_CONFIG, "all");
        return new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(props));
    }

    /**
     * 监听容器错误处理：ClickHouse 写入失败抛出的异常在此无限退避重试，不提交 offset、不跳过。
     * Spring 默认 10 次后跳过并提交 offset——长停机时会丢数据，与 DESIGN 8.3 冲突。
     * 指数退避封顶 60s，避免空转打爆 CH。
     */
    @Bean
    public DefaultErrorHandler kafkaRetryHandler() {
        Logger log = LoggerFactory.getLogger(DeadLetterProducerConfig.class);
        ExponentialBackOff backOff = new ExponentialBackOff(1000L, 2.0);
        backOff.setMaxInterval(60_000L);
        backOff.setMaxAttempts(Integer.MAX_VALUE);
        DefaultErrorHandler handler = new DefaultErrorHandler((record, ex) ->
                log.error("[consume] 重试期间仍失败（无限重试中，offset 不推进）", ex), backOff);
        handler.setAckAfterHandle(false);
        return handler;
    }
}
