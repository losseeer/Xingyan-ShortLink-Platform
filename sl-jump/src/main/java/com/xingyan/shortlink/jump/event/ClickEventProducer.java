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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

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
    private final ReentrantLock replayLock = new ReentrantLock();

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

    /** 返回的 future 在"已确认投递"或"已回写 WAL"时完成；重放用它决定何时 ack。 */
    private CompletableFuture<Void> sendLine(String json, String key, boolean isReplay) {
        CompletableFuture<Void> done = new CompletableFuture<>();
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
                done.complete(null);
            });
        } catch (Exception e) {
            // send() 同步抛错：broker 元数据不可达或 max.block 超时
            if (isReplay) replayFailed.increment(); else toWal.increment();
            wal.append(json);
            done.complete(null);
        }
        return done;
    }

    @Scheduled(fixedDelayString = "${xsl.jump.wal-replay-ms:15000}", initialDelay = 5000)
    @EventListener(ApplicationReadyEvent.class)
    public void replayWal() {
        // 启动事件与定时任务会重叠：不加锁时一个线程会把另一个正在重放的 .replaying 改名、重复投递
        if (!replayLock.tryLock()) {
            return;
        }
        try {
            // 先把上次崩溃或上轮超时遗留的 .replaying 恢复成正式文件，避免那一段事件被永久遗忘
            wal.recover();
            replayFiles();
        } finally {
            replayLock.unlock();
        }
    }

    private void replayFiles() {
        for (Path f : wal.pendingFiles()) {
            List<String> lines = wal.take(f);
            List<CompletableFuture<Void>> pending = new ArrayList<>(lines.size());
            for (String line : lines) {
                pending.add(sendLine(line, replayKey(line), true));
            }
            try {
                // 等每条都"已投递或已回写 WAL"后才 ack；超时（broker 未确认）则不 ack，
                // 让 .replaying 留到下次 recover 重放——至多重复，由 event_id 幂等消化。
                CompletableFuture.allOf(pending.toArray(new CompletableFuture[0]))
                        .orTimeout(30, TimeUnit.SECONDS).join();
                wal.ack(f);
                log.info("[wal] 重放文件完成 {}（{} 行）", f.getFileName(), lines.size());
            } catch (Exception unconfirmed) {
                log.warn("[wal] 重放未在 30s 内确认，保留 {} 待下次重放", f.getFileName());
            }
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
