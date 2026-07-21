package io.github.ahmetsirim.durablekv

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries

/**
 * Rotation tests use a tiny size cap so a handful of appends spans several
 * segment files; the interesting assertions are about WHICH file bytes
 * land in and that reads never notice the boundaries.
 */
class SegmentedLogTest {

    @TempDir
    lateinit var dir: Path

    private val tinyCap = 64L

    private fun segmentFiles() = dir.listDirectoryEntries("segment-*.log").sorted()

    @Test
    fun `rotates to a new segment file once the active one reaches the cap`() {
        SegmentedLog(dir, maxSegmentBytes = tinyCap).use { log ->
            repeat(10) { index -> log.append(LogRecord.Put("key$index", "value$index")) }
        }

        segmentFiles().size shouldBeGreaterThan 1
    }

    @Test
    fun `single small append stays in one segment`() {
        SegmentedLog(dir, maxSegmentBytes = 1024 * 1024).use { log ->
            log.append(LogRecord.Put("a", "1"))
        }

        segmentFiles() shouldHaveSize 1
    }

    @Test
    fun `records stay readable across rotation`() {
        SegmentedLog(dir, maxSegmentBytes = tinyCap).use { log ->
            val positions = (0 until 10).map { index ->
                log.append(LogRecord.Put("key$index", "value$index"))
            }

            positions.forEachIndexed { index, position ->
                log.recordAt(position) shouldBe LogRecord.Put("key$index", "value$index")
            }
        }
    }

    @Test
    fun `replay walks all segments in append order`() {
        val appended = SegmentedLog(dir, maxSegmentBytes = tinyCap).use { log ->
            (0 until 10).map { index ->
                LogRecord.Put("key$index", "value$index").also(log::append)
            }
        }

        SegmentedLog(dir, maxSegmentBytes = tinyCap).use { log ->
            log.replay().map { (_, record) -> record } shouldBe appended
        }
    }

    @Test
    fun `reopening resumes the highest segment instead of creating a new one`() {
        SegmentedLog(dir, maxSegmentBytes = tinyCap).use { log ->
            repeat(10) { index -> log.append(LogRecord.Put("key$index", "value$index")) }
        }
        val filesBefore = segmentFiles()

        SegmentedLog(dir, maxSegmentBytes = tinyCap).use { log ->
            log.append(LogRecord.Put("late", "arrival"))
        }

        segmentFiles() shouldBe filesBefore
    }

    @Test
    fun `sealed segments never grow after rotation`() {
        SegmentedLog(dir, maxSegmentBytes = tinyCap).use { log ->
            repeat(3) { index -> log.append(LogRecord.Put("key$index", "value$index")) }
            val firstSegmentSize = Files.size(segmentFiles().first())

            repeat(7) { index -> log.append(LogRecord.Put("more$index", "value$index")) }

            Files.size(segmentFiles().first()) shouldBe firstSegmentSize
        }
    }

    @Test
    fun `replayFrom a mid-log position walks only the records after it`() {
        SegmentedLog(dir, maxSegmentBytes = tinyCap).use { log ->
            repeat(6) { index -> log.append(LogRecord.Put("early$index", "x")) }
            val watermark = log.currentPosition()
            repeat(4) { index -> log.append(LogRecord.Put("late$index", "x")) }

            log.replayFrom(watermark).map { (_, record) -> record } shouldBe
                (0 until 4).map { LogRecord.Put("late$it", "x") }
        }
    }

    @Test
    fun `replayFrom the current position is empty`() {
        SegmentedLog(dir, maxSegmentBytes = tinyCap).use { log ->
            repeat(6) { index -> log.append(LogRecord.Put("key$index", "x")) }

            log.replayFrom(log.currentPosition()).shouldBeEmpty()
        }
    }

    @Test
    fun `positions below the current watermark are valid and beyond it are not`() {
        SegmentedLog(dir, maxSegmentBytes = tinyCap).use { log ->
            repeat(6) { index -> log.append(LogRecord.Put("key$index", "x")) }
            val watermark = log.currentPosition()

            log.isValidPosition(watermark) shouldBe true
            log.isValidPosition(LogPosition(watermark.segmentId, watermark.offset + 1)) shouldBe false
            log.isValidPosition(LogPosition(watermark.segmentId + 99, 0)) shouldBe false
        }
    }

    @Test
    fun `recovers a torn tail in the active segment`() {
        SegmentedLog(dir, maxSegmentBytes = tinyCap).use { log ->
            repeat(10) { index -> log.append(LogRecord.Put("key$index", "value$index")) }
        }
        val activeSegment = segmentFiles().last()
        val bytes = Files.readAllBytes(activeSegment)
        Files.write(activeSegment, bytes.copyOf(bytes.size - 3))

        SegmentedLog(dir, maxSegmentBytes = tinyCap).use { log ->
            log.recoverTornTail().discardedBytes shouldBeGreaterThan 0L

            val survivors = log.replay().map { (_, record) -> record }
            survivors shouldBe (0 until 9).map { LogRecord.Put("key$it", "value$it") }
        }
    }
}
