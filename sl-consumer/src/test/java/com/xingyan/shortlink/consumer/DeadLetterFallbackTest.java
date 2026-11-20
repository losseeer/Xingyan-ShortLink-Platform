package com.xingyan.shortlink.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingyan.shortlink.common.event.ClickEvent;
import com.xingyan.shortlink.consumer.clickhouse.ClickHouseWriter;
import com.xingyan.shortlink.consumer.deadletter.DeadLetterPublisher;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.Acknowledgment;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 死信兜底的行为契约：任何事件要么进 ClickHouse、要么进 DLQ；两者都失败时绝不提交 offset。
 * 用假 DeadLetterPublisher 记录调用，避免依赖真实 broker。
 */
class DeadLetterFallbackTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicInteger acked = new AtomicInteger();
    private final Acknowledgment ack = acked::incrementAndGet;

    private static class FakeDlq extends DeadLetterPublisher {
        final AtomicInteger calls = new AtomicInteger();
        boolean fail = false;
        String lastReason;

        @Override
        public void publish(ConsumerRecord<String, ?> record, String reason) {
            lastReason = reason;
            if (fail) {
                throw new IllegalStateException("broker down");
            }
            calls.incrementAndGet();
        }
    }

    private static class StubWriter extends ClickHouseWriter {
        boolean fail = false;
        int writeCalls = 0;

        StubWriter() {
            super("http://localhost:8123/", "u", "p", "xsl");
        }

        @Override
        public int writeBatch(List<ClickEvent> events) throws java.io.IOException, InterruptedException {
            writeCalls++;
            if (fail) {
                throw new java.io.IOException("CH down");
            }
            return events.size();
        }
    }

    private ClickEvent goodEvent() {
        ClickEvent e = new ClickEvent();
        e.setEventId("evt-1");
        e.setShortCode("abc1234");
        e.setClickId("c1");
        return e;
    }

    private ConsumerRecord<String, String> goodRecord(int offset) throws Exception {
        return new ConsumerRecord<>("shortlink-click", 0, offset, "abc1234", mapper.writeValueAsString(goodEvent()));
    }

    @BeforeEach
    void reset() {
        acked.set(0);
    }

    @Test
    void allWrittenAcksWithoutDeadLetter() throws Exception {
        FakeDlq dlq = new FakeDlq();
        StubWriter writer = new StubWriter();
        var listener = new ClickEventBatchListener(writer, mapper, new SimpleMeterRegistry(), dlq);

        listener.onBatch(List.of(goodRecord(0), goodRecord(1)), ack);

        assertEquals(0, dlq.calls.get());
        assertEquals(1, acked.get(), "写库成功后必须提交 offset");
    }

    @Test
    void chWriteFailureDeadLettersWholeBatchThenAcks() throws Exception {
        FakeDlq dlq = new FakeDlq();
        StubWriter writer = new StubWriter();
        writer.fail = true;
        var listener = new ClickEventBatchListener(writer, mapper, new SimpleMeterRegistry(), dlq);

        listener.onBatch(List.of(goodRecord(0), goodRecord(1)), ack);

        assertEquals(3, writer.writeCalls, "应先重试 3 次");
        assertEquals(2, dlq.calls.get(), "整批 2 条都转死信");
        assertEquals("ch_write_failed", dlq.lastReason);
        assertEquals(1, acked.get(), "死信落盘成功后才可提交 offset");
    }

    @Test
    void deadLetterFailureDoesNotAckSoContainerRetries() throws Exception {
        FakeDlq dlq = new FakeDlq();
        dlq.fail = true;
        StubWriter writer = new StubWriter();
        writer.fail = true;
        var listener = new ClickEventBatchListener(writer, mapper, new SimpleMeterRegistry(), dlq);

        assertThrows(IllegalStateException.class,
                () -> listener.onBatch(List.of(goodRecord(0)), ack),
                "写库与死信都失败时必须抛异常，让容器重投");
        assertEquals(0, acked.get(), "死信失败时绝不提交 offset");
    }

    @Test
    void poisonRecordIsDeadLetteredNotDropped() throws Exception {
        FakeDlq dlq = new FakeDlq();
        StubWriter writer = new StubWriter();
        var listener = new ClickEventBatchListener(writer, mapper, new SimpleMeterRegistry(), dlq);
        ConsumerRecord<String, String> poison =
                new ConsumerRecord<>("shortlink-click", 0, 7, "k", "{not json");

        listener.onBatch(List.of(poison, goodRecord(8)), ack);

        assertEquals(1, dlq.calls.get(), "解析失败的单条转死信，不再静默丢弃");
        assertEquals("deserialize_error", dlq.lastReason);
        assertEquals(1, writer.writeCalls, "合法事件照常写库");
        assertEquals(1, acked.get());
        assertTrue(dlq.calls.get() > 0);
        assertFalse(writer.fail);
    }
}
