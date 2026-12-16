package com.xingyan.shortlink.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingyan.shortlink.common.event.ClickEvent;
import com.xingyan.shortlink.consumer.clickhouse.ClickHouseWriter;
import com.xingyan.shortlink.consumer.deadletter.DeadLetterPublisher;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 批量消费 → ClickHouse：写成功才提交 offset，重复由 event_id + ReplacingMergeTree 幂等消化。
 *
 * <p>失败分两类，处置相反：解析失败是不可重试的毒消息，原样转存 DLQ（{@link DeadLetterPublisher}）
 * 后跳过、照常提交 offset；写库失败是可恢复故障，进程内重试 3 次后抛异常——不 ack、不进 DLQ，
 * 让容器退避重投，CH 恢复后整批写成功再提交，这是 DESIGN §8.3"恢复后一行不少"的兜底。
 * 写库失败不转 DLQ 是刻意的：CH 侧的失败批次没有回灌路径，转存等于丢。
 */
@Component
public class ClickEventBatchListener {

    private static final Logger log = LoggerFactory.getLogger(ClickEventBatchListener.class);
    private static final String REASON_DESERIALIZE = "deserialize_error";

    private final ClickHouseWriter writer;
    private final ObjectMapper mapper;
    private final DeadLetterPublisher deadLetters;
    private final Counter consumed;
    private final Counter dropped;
    private final Counter deadLettered;

    @Autowired
    public ClickEventBatchListener(ClickHouseWriter writer, ObjectMapper mapper, MeterRegistry registry,
                                   DeadLetterPublisher deadLetters) {
        this.writer = writer;
        this.mapper = mapper;
        this.deadLetters = deadLetters;
        this.consumed = registry.counter("xsl_consumer_events_written_total");
        this.dropped = registry.counter("xsl_consumer_events_dropped_total");
        this.deadLettered = registry.counter("xsl_consumer_events_dead_lettered_total");
    }

    /** 活体测试用：该场景全是合法事件、写库成功，死信路径不应触发；真触发就明确失败而非静默。 */
    public ClickEventBatchListener(ClickHouseWriter writer, ObjectMapper mapper, MeterRegistry registry) {
        this(writer, mapper, registry, new DeadLetterPublisher.NoOp());
    }

    @KafkaListener(topics = "${xsl.stats.click-topic:shortlink-click}",
            groupId = "${spring.kafka.consumer.group-id:sl-consumer}",
            batch = "true")
    public void onBatch(List<ConsumerRecord<String, String>> records, Acknowledgment ack) throws Exception {
        // 解析：坏消息不阻断整批，攒进死信列表；能解析的进 batch。
        List<ClickEvent> batch = new ArrayList<>(records.size());
        List<ConsumerRecord<String, String>> poison = new ArrayList<>();
        for (ConsumerRecord<String, String> r : records) {
            try {
                batch.add(mapper.readValue(r.value(), ClickEvent.class));
            } catch (Exception e) {
                dropped.increment();
                log.error("[consume] 事件解析失败 partition={} offset={} reason={}",
                        r.partition(), r.offset(), e.toString());
                poison.add(r);
            }
        }

        // 写 ClickHouse：进程内 3 次重试；写成功才把这批的 offset 提交。
        Exception writeFailure = null;
        if (!batch.isEmpty()) {
            for (int attempt = 1; attempt <= 3; attempt++) {
                try {
                    writer.writeBatch(batch);
                    writeFailure = null;
                    break;
                } catch (Exception e) {
                    writeFailure = e;
                    if (attempt < 3) {
                        Thread.sleep(500L * attempt);
                    }
                }
            }
        }

        // ClickHouse 是"可恢复故障"：不 ack、转 DLQ 也没用（没有回灌路径），直接抛出让容器无限退避重试。
        // CH 恢复后整批写成功再提交 offset，对应 DESIGN 8.3「恢复后一行不少」。
        if (writeFailure != null) {
            log.error("[consume] ClickHouse 写入重试耗尽，整批 {} 条不提交 offset，等待重试", records.size(), writeFailure);
            throw writeFailure;
        }
        // 只有解析失败的毒消息进 DLQ：它们重试也不会成功，转存后跳过，避免堵住分区。
        for (ConsumerRecord<String, String> r : poison) {
            deadLetters.publish(r, REASON_DESERIALIZE);
            deadLettered.increment();
        }
        consumed.increment(batch.size());
        ack.acknowledge();
    }
}
