package com.xingyan.shortlink.jump.event;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * ClickEvent 的本地磁盘队列：发送失败的 JSON 按天落 JSONL，只在失败后写。
 * 两阶段摘取：take 改名 .replaying、重放后 ack 才删；崩溃残留由 recover 在启动时恢复重新重放。
 * 重复投递由 ClickHouse 的 event_id 幂等消化。
 */
@Component
public class WalQueue {

    private static final Logger log = LoggerFactory.getLogger(WalQueue.class);
    private static final String LOG_SUFFIX = ".log";
    private static final String REPLAYING_SUFFIX = ".log.replaying";

    private final Path dir;

    public WalQueue(@Value("${xsl.jump.wal-dir:./data/jump-wal}") String dir) {
        this.dir = Path.of(dir);
    }

    public synchronized void append(String json) {
        try {
            Files.createDirectories(dir);
            Path f = today();
            if (!Files.exists(f)) {
                log.warn("[wal] 新建 WAL 文件 {}", f.getFileName());
            }
            Files.writeString(f, json + System.lineSeparator(),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            log.error("[wal] WAL 落盘失败，事件丢失: {}", json, e);
        }
    }

    /** 待重放文件（含当天）；只列正式 .log，正在重放的 .replaying 不算。 */
    public synchronized List<Path> pendingFiles() {
        if (!Files.isDirectory(dir)) return List.of();
        try (var s = Files.list(dir)) {
            return s.filter(p -> p.getFileName().toString().startsWith("click-event-")
                            && p.getFileName().toString().endsWith(LOG_SUFFIX))
                    .sorted().collect(Collectors.toList());
        } catch (IOException e) {
            log.error("[wal] 枚举 WAL 目录失败", e);
            return List.of();
        }
    }

    /**
     * 摘取一个文件：读出所有非空行，并把 {@code .log} 改名为 {@code .log.replaying}（不删除）。
     * 重放成功后调用方须 {@link #ack(Path)}；崩溃残留由 {@link #recover()} 在启动时恢复。
     */
    public synchronized List<String> take(Path file) {
        try {
            List<String> lines = Files.readAllLines(file);
            Files.move(file, replayingOf(file), StandardCopyOption.REPLACE_EXISTING);
            return lines.stream().filter(l -> !l.isBlank()).collect(Collectors.toList());
        } catch (IOException e) {
            log.error("[wal] WAL 文件摘取失败，跳过 {}", file, e);
            return List.of();
        }
    }

    /** 重放调度完成，删除 {@code .replaying}。失败回调会另行 append 回正式 .log，不受此删除影响。 */
    public synchronized void ack(Path originalLog) {
        Path replaying = replayingOf(originalLog);
        try {
            Files.deleteIfExists(replaying);
        } catch (IOException e) {
            log.error("[wal] WAL 确认删除失败 {}", replaying, e);
        }
    }

    /**
     * 启动时把上次崩溃遗留的 {@code .replaying} 恢复成正式 .log 重新参与重放。
     * 目标同名 .log 可能已在重放期间被新失败事件重建：此时追加合并而不是覆盖，否则那些新事件会丢。
     */
    public synchronized void recover() {
        if (!Files.isDirectory(dir)) return;
        try (var s = Files.list(dir)) {
            List<Path> stuck = s.filter(p -> p.getFileName().toString().endsWith(REPLAYING_SUFFIX))
                    .collect(Collectors.toList());
            for (Path p : stuck) {
                String name = p.getFileName().toString();
                Path restored = p.resolveSibling(name.substring(0, name.length() - ".replaying".length()));
                if (Files.exists(restored)) {
                    // 已有新写入的同名文件：把遗留内容并进去，不能 REPLACE_EXISTING 覆盖掉新事件
                    Files.writeString(restored, Files.readString(p), StandardOpenOption.APPEND);
                    Files.delete(p);
                } else {
                    Files.move(p, restored);
                }
                log.warn("[wal] 恢复上次崩溃遗留的重放文件 {} → {}", name, restored.getFileName());
            }
        } catch (IOException e) {
            log.error("[wal] WAL 恢复失败", e);
        }
    }

    private static Path replayingOf(Path log) {
        return log.resolveSibling(log.getFileName() + ".replaying");
    }

    private Path today() {
        return dir.resolve("click-event-" + LocalDate.now() + LOG_SUFFIX);
    }

    public long backlogBytes() {
        if (!Files.isDirectory(dir)) return 0;
        try (var s = Files.list(dir)) {
            return s.mapToLong(p -> {
                try {
                    return Files.size(p);
                } catch (IOException e) {
                    return 0L;
                }
            }).sum();
        } catch (IOException e) {
            log.error("[wal] 读 WAL 积压字节失败", e);
            return 0;
        }
    }
}
