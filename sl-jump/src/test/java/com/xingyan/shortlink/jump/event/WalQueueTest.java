package com.xingyan.shortlink.jump.event;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** WAL 两阶段摘取语义：take 改名不删除、ack 才删、崩溃残留由 recover 恢复。 */
class WalQueueTest {

    @TempDir
    Path dir;

    @Test
    void appendThenTakeThenAckRoundTrip() throws IOException {
        WalQueue wal = new WalQueue(dir.toString());
        assertTrue(wal.pendingFiles().isEmpty());

        wal.append("{\"event_id\":\"e1\"}");
        wal.append("{\"event_id\":\"e2\"}");
        List<Path> pending = wal.pendingFiles();
        assertEquals(1, pending.size());
        assertTrue(wal.backlogBytes() > 0);

        Path f = pending.get(0);
        assertEquals(List.of("{\"event_id\":\"e1\"}", "{\"event_id\":\"e2\"}"), wal.take(f));
        // take 后文件进入 .replaying，不再是待重放文件，但还没删
        assertTrue(wal.pendingFiles().isEmpty());
        assertTrue(Files.exists(dir.resolve(f.getFileName() + ".replaying")), "take 只改名，崩溃后可恢复");

        wal.ack(f);
        assertTrue(!Files.exists(dir.resolve(f.getFileName() + ".replaying")), "ack 后才真正删除");
        assertEquals(0, wal.backlogBytes());
    }

    @Test
    void recoverRestoresCrashedReplayingFile() throws IOException {
        WalQueue wal = new WalQueue(dir.toString());
        Path log = dir.resolve("click-event-2026-01-01.log");
        Path replaying = dir.resolve("click-event-2026-01-01.log.replaying");
        Files.writeString(log, "a\n");
        wal.take(log); // 模拟重放中崩溃：文件停在 .replaying，还没 ack
        assertTrue(Files.exists(replaying));

        wal.recover();
        assertTrue(Files.exists(log), "崩溃残留必须恢复成正式文件重新重放");
        assertTrue(!Files.exists(replaying));
        assertEquals(1, wal.pendingFiles().size());
        assertEquals(List.of("a"), wal.take(log));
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
