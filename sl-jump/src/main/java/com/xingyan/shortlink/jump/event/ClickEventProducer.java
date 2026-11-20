package com.xingyan.shortlink.jump.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingyan.shortlink.common.event.ClickEvent;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.List;

/**
 * ClickEvent 投递：异步 send，分区键 {@code short_code}，失败落 WAL，不阻塞跳转响应。
 * 定时重放 WAL，投递语义 at-least-once，重复由 {@code event_id} 与 ClickHouse ReplacingMergeTree 去重。
 */
@Component
public class ClickEventProducer {

    private static final Logger log = LoggerFactory.getLogger(ClickEventProducer.class);

    private final KafkaTemplate<String, String> kafka;
    private final WalQueue wal;
    private final ObjectMapper mapper;
    private final String topic;
    private final Counter sent;
    private final Counter toWal;
    private final Counter replayed;
    private final Counter replayFailed;

    public ClickEventProducer(KafkaTemplate<String, String> kafka, WalQueue wal, ObjectMapper mapper,
                              MeterRegistry registry,
                              @Value("${xsl.jump.click-topic:shortlink-click}") String topic) {
        this.kafka = kafka;
        this.wal = wal;
        this.mapper = mapper;
        this.topic = topic;
        this.sent = registry.counter("xsl_jump_clickevent_total", "result", "sent");
        this.toWal = registry.counter("xsl_jump_clickevent_total", "result", "wal");
        this.replayed = registry.counter("xsl_jump_wal_replayed_total");
        this.replayFailed = registry.counter("xsl_jump_wal_replay_failed_total");
        registry.gauge("xsl_jump_wal_backlog_bytes", wal, WalQueue::backlogBytes);
    }

    public void publish(ClickEvent event) {
        String json;
        try {
            json = mapper.writeValueAsString(event);
        } catch (Exception e) {
            log.error("[click] ClickEvent 序列化失败 code={}", event.getShortCode(), e);
            toWal.increment();
            wal.append("{\"_serialize_error\":\"" + event.getEventId() + "\"}");
            return;
        }
        sendLine(json, event.getShortCode(), false);
    }

    private void sendLine(String json, String key, boolean isReplay) {
        try {
            kafka.send(new ProducerRecord<>(topic, key, json)).whenComplete((r, ex) -> {
                if (ex != null) {
                    if (isReplay) {
                        replayFailed.increment();
                    } else {
                        toWal.increment();
                    }
                    wal.append(json);
                } else {
                    (isReplay ? replayed : sent).increment();
                }
            });
        } catch (Exception e) {
            // send() 同步抛错：broker 元数据不可达或 max.block 超时
            if (isReplay) replayFailed.increment(); else toWal.increment();
            wal.append(json);
        }
    }

    @Scheduled(fixedDelayString = "${xsl.jump.wal-replay-ms:15000}", initialDelay = 5000)
    @EventListener(ApplicationReadyEvent.class)
    public void replayWal() {
        // 先把上次崩溃遗留的 .replaying 恢复成正式文件，避免那一段事件被永久遗忘
        wal.recover();
        for (Path f : wal.pendingFiles()) {
            List<String> lines = wal.take(f);
            for (String line : lines) {
                sendLine(line, replayKey(line), true);
            }
            // 所有行都已调度发送（成功/由回调各自处理，失败回调会重新 append 回 WAL）才确认删除。
            // take 与 ack 之间崩溃时残留的 .replaying 由下次 recover() 恢复，至多重复投递、由 event_id 幂等消化。
            wal.ack(f);
            log.info("[wal] 重放文件完成 {}（{} 行）", f.getFileName(), lines.size());
        }
    }

    private String replayKey(String json) {
        try {
            return mapper.readTree(json).path("short_code").asText("");
        } catch (Exception e) {
            return null;
        }
    }
}
