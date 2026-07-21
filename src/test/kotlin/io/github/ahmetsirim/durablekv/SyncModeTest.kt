package io.github.ahmetsirim.durablekv

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * Covers the sync-mode PLUMBING only. The actual difference between the
 * modes (whether bytes survive a power cut) is invisible to an in-process
 * test: every write lands in the OS page cache and reads back fine with or
 * without fsync, and truncating file bytes simulates a torn write, not a
 * lost page cache. The honest evidence for what fsync buys and costs is
 * the crash-recovery suite plus the benchmark's throughput numbers.
 */
class SyncModeTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `unsynced log still round-trips records through append and replay`() {
        val logPath = tempDir.resolve("kv.log")

        AppendOnlyLog(logPath, SyncMode.NEVER).use { log ->
            log.append(LogRecord.Put("a", "1"))
            log.append(LogRecord.Put("b", "2"))
        }

        AppendOnlyLog(logPath).use { log ->
            log.replay().map { (_, record) -> record } shouldBe listOf(
                LogRecord.Put("a", "1"),
                LogRecord.Put("b", "2"),
            )
        }
    }
}
