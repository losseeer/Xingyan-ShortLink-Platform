package com.xingyan.shortlink.jump.event;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** WAL 队列的落盘/枚举/摘取语义：失败事件先落盘、重放时整文件摘走、空行不计入。 */
class WalQueueTest {

    @TempDir
    Path dir;

    @Test
    void appendThenPendingThenTakeRoundTrip() throws IOException {
        WalQueue wal = new WalQueue(dir.toString());
        assertTrue(wal.pendingFiles().isEmpty(), "初始无待重放文件");

        wal.append("{\"event_id\":\"e1\"}");
        wal.append("{\"event_id\":\"e2\"}");
        List<Path> pending = wal.pendingFiles();
        assertEquals(1, pending.size());
        assertTrue(wal.backlogBytes() > 0, "落盘后积压字节数应可见");

        List<String> lines = wal.take(pending.get(0));
        assertEquals(List.of("{\"event_id\":\"e1\"}", "{\"event_id\":\"e2\"}"), lines);
        assertTrue(wal.pendingFiles().isEmpty(), "take 后文件被摘走");
        assertEquals(0, wal.backlogBytes());
    }

    @Test
    void takeIgnoresBlankLines() throws IOException {
        WalQueue wal = new WalQueue(dir.toString());
        Path f = dir.resolve("click-event-2026-01-01.log");
        Files.writeString(f, "a\n\n  \nb\n");
        assertEquals(List.of("a", "b"), wal.take(f), "空行/纯空格行不计入重放");
    }

    @Test
    void onlyClickEventLogsAreConsideredPending() throws IOException {
        WalQueue wal = new WalQueue(dir.toString());
        Files.writeString(dir.resolve("click-event-2026-01-01.log"), "x\n");
        Files.writeString(dir.resolve("other-file.log"), "y\n");
        assertEquals(1, wal.pendingFiles().size(), "非 WAL 命名文件不参与重放");
    }
}
