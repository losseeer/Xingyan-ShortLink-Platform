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
 * <p>失败不再吞掉：解析失败与写库失败的事件原样转存 DLQ（{@link DeadLetterPublisher}），
 * 只有"事件已落 ClickHouse 或已落 DLQ"才提交 offset。写库失败走进程内 3 次重试，
 * 耗尽后整批判死信；死信投递本身失败则抛异常，让容器重投、不推进 offset。
 * 因此任一事件不会两条路都丢——这是 DESIGN §6.3/§8.3"恢复后一行不少"的兜底。
 */
@Component
public class ClickEventBatchListener {

    private static final Logger log = LoggerFactory.getLogger(ClickEventBatchListener.class);
    private static final String REASON_DESERIALIZE = "deserialize_error";
    private static final String REASON_CH_WRITE = "ch_write_failed";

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

        // 死信转存：写失败的整批 + 解析失败的单条，全部原样转存。
        // 任何一条转存失败都会抛异常 → 不 ack → 容器重投整批；绝不静默推进 offset。
        if (writeFailure != null) {
            log.error("[consume] ClickHouse 写入重试耗尽，整批 {} 条转死信（其中 {} 条解析失败）",
                    records.size(), poison.size(), writeFailure);
            for (ConsumerRecord<String, String> r : records) {
                deadLetters.publish(r, REASON_CH_WRITE);
                deadLettered.increment();
            }
        } else {
            for (ConsumerRecord<String, String> r : poison) {
                deadLetters.publish(r, REASON_DESERIALIZE);
                deadLettered.increment();
            }
            consumed.increment(batch.size());
        }
        ack.acknowledge();
    }
}
