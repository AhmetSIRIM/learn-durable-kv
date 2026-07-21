package io.github.ahmetsirim.durablekv

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * Exercises the file-backed log through real files in a temp directory.
 * Every test that closes and reopens the log is a durability statement:
 * whatever the assertion sees after reopen is what would survive a crash
 * (given the fsync on every append).
 */
class AppendOnlyLogTest {

    @TempDir
    lateinit var tempDir: Path

    private val logPath get() = tempDir.resolve("kv.log")

    @Test
    fun `append returns the offset the record starts at`() {
        AppendOnlyLog(logPath).use { log ->
            val first = log.append(LogRecord.Put("a", "1"))
            val second = log.append(LogRecord.Put("b", "2"))

            first shouldBe 0L
            log.recordAt(second) shouldBe LogRecord.Put("b", "2")
        }
    }

    @Test
    fun `recordAt reads back the record appended at that offset`() {
        AppendOnlyLog(logPath).use { log ->
            val offset = log.append(LogRecord.Put("user:1", "Ahmet"))
            log.append(LogRecord.Put("user:2", "Someone"))

            log.recordAt(offset) shouldBe LogRecord.Put("user:1", "Ahmet")
        }
    }

    @Test
    fun `replay yields all records with offsets in append order`() {
        AppendOnlyLog(logPath).use { log ->
            val offsetA = log.append(LogRecord.Put("a", "1"))
            val offsetB = log.append(LogRecord.Put("b", "2"))

            log.replay() shouldBe listOf(
                offsetA to LogRecord.Put("a", "1"),
                offsetB to LogRecord.Put("b", "2"),
            )
        }
    }

    @Test
    fun `replay of an empty log is empty`() {
        AppendOnlyLog(logPath).use { log ->
            log.replay().shouldBeEmpty()
        }
    }

    @Test
    fun `replayFrom starts at the given offset`() {
        AppendOnlyLog(logPath).use { log ->
            log.append(LogRecord.Put("a", "1"))
            val offsetB = log.append(LogRecord.Put("b", "2"))
            log.append(LogRecord.Put("c", "3"))

            log.replayFrom(offsetB).map { (_, record) -> record } shouldBe listOf(
                LogRecord.Put("b", "2"),
                LogRecord.Put("c", "3"),
            )
        }
    }

    @Test
    fun `replayFrom the end of the log is empty`() {
        AppendOnlyLog(logPath).use { log ->
            log.append(LogRecord.Put("a", "1"))

            log.replayFrom(log.sizeBytes).shouldBeEmpty()
        }
    }

    @Test
    fun `reopening continues appending after existing records`() {
        AppendOnlyLog(logPath).use { log ->
            log.append(LogRecord.Put("a", "1"))
        }

        AppendOnlyLog(logPath).use { log ->
            log.append(LogRecord.Put("b", "2"))

            log.replay().map { (_, record) -> record } shouldBe listOf(
                LogRecord.Put("a", "1"),
                LogRecord.Put("b", "2"),
            )
        }
    }
}
