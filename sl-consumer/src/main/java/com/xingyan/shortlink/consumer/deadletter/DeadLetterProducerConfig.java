package com.xingyan.shortlink.consumer.deadletter;

import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;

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
}
