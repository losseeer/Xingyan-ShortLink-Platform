package com.xingyan.shortlink.consumer.deadletter;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 死信投递：把没写进 ClickHouse 的事件按原始 ConsumerRecord 原样转存到 DLQ topic，
 * 保留原 topic/partition/offset 供人工或脚本重放。
 *
 * <p>可靠性口径：同步等待 broker 确认（最多 5s，acks=all）。只有确认落盘才返回成功，
 * 否则抛异常让 listener 不提交 offset——死信本身失败时绝不推进主 topic 的 offset，
 * 这样事件要么在 ClickHouse、要么在 DLQ，不会两条路都丢。
 */
@Component
public class DeadLetterPublisher {

    private static final Logger log = LoggerFactory.getLogger(DeadLetterPublisher.class);
    private static final long SEND_TIMEOUT_SECONDS = 5;

    static final String HEADER_ORIGIN_TOPIC = "x-dlq-origin-topic";
    static final String HEADER_ORIGIN_PARTITION = "x-dlq-origin-partition";
    static final String HEADER_ORIGIN_OFFSET = "x-dlq-origin-offset";
    static final String HEADER_REASON = "x-dlq-reason";

    private final KafkaTemplate<String, String> kafka;
    private final String topic;
    private final Counter published;
    private final Counter failed;

    /** 供无 broker 的测试构造用：任何转存调用都明确失败，不静默吞掉。 */
    protected DeadLetterPublisher() {
        this.kafka = null;
        this.topic = "";
        this.published = null;
        this.failed = null;
    }

    public DeadLetterPublisher(@Qualifier("dlqKafkaTemplate") KafkaTemplate<String, String> kafka,
                               @Value("${xsl.stats.click-dlq-topic:shortlink-click-dlq}") String topic,
                               MeterRegistry registry) {
        this.kafka = kafka;
        this.topic = topic;
        this.published = registry.counter("xsl_consumer_dlq_published_total");
        this.failed = registry.counter("xsl_consumer_dlq_failed_total");
    }

    /** 原样转存一条失败记录。成功返回；失败抛异常（调用方据此不 ack）。 */
    public void publish(ConsumerRecord<String, ?> record, String reason)
            throws ExecutionException, InterruptedException, TimeoutException {
        String value = record.value() == null ? null : String.valueOf(record.value());
        ProducerRecord<String, String> dlq = new ProducerRecord<>(topic, record.key(), value);
        dlq.headers().add(new RecordHeader(HEADER_ORIGIN_TOPIC,
                nullToEmpty(record.topic()).getBytes(StandardCharsets.UTF_8)));
        dlq.headers().add(new RecordHeader(HEADER_ORIGIN_PARTITION,
                String.valueOf(record.partition()).getBytes(StandardCharsets.UTF_8)));
        dlq.headers().add(new RecordHeader(HEADER_ORIGIN_OFFSET,
                String.valueOf(record.offset()).getBytes(StandardCharsets.UTF_8)));
        dlq.headers().add(new RecordHeader(HEADER_REASON,
                nullToEmpty(reason).getBytes(StandardCharsets.UTF_8)));
        try {
            kafka.send(dlq).get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            published.increment();
            log.warn("[dlq] 事件转存死信 topic={} origin={}:{}:{} reason={}",
                    topic, record.topic(), record.partition(), record.offset(), reason);
        } catch (ExecutionException | InterruptedException | TimeoutException e) {
            failed.increment();
            log.error("[dlq] 死信投递失败 topic={} origin={}:{}:{}（不提交 offset，整批重投）",
                    topic, record.topic(), record.partition(), record.offset(), e);
            throw e;
        }
    }

    public String topic() {
        return topic;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    /** 死信路径不该触发的测试场景用：一旦被调用就抛错，暴露"以为没失败其实失败了"的假设。 */
    public static final class NoOp extends DeadLetterPublisher {
        @Override
        public void publish(ConsumerRecord<String, ?> record, String reason) {
            throw new IllegalStateException("死信路径不该在此测试中触发，却收到一条失败事件: " + reason);
        }
    }
}
