package io.github.ahmetsirim.durablekv

import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * A cap of 1 byte forces every append into its own segment (rotation
 * happens before any append once the active file is non-empty), so each
 * test controls exactly which records are sealed and which are active.
 *
 * The two "startup" tests pin the crash protocol: compaction.tmp is
 * garbage until the atomic rename to *.compacted, and from that commit
 * point on the swap must complete even if the process died mid-way.
 */
class SegmentedLogCompactionTest {

    @TempDir
    lateinit var dir: Path

    private val everyAppendRotates = 1L

    private fun segmentFiles() = dir.listDirectoryEntries("segment-*.log").sorted()

    @Test
    fun `compaction keeps only the latest sealed value per key`() {
        SegmentedLog(dir, everyAppendRotates).use { log ->
            log.append(LogRecord.Put("city", "v1"))
            log.append(LogRecord.Put("city", "v2"))
            log.append(LogRecord.Put("city", "v3"))
            log.append(LogRecord.Put("other", "o1"))
            log.append(LogRecord.Put("active", "x"))

            log.compact()

            log.replay().map { (_, record) -> record } shouldContainExactlyInAnyOrder listOf(
                LogRecord.Put("city", "v3"),
                LogRecord.Put("other", "o1"),
                LogRecord.Put("active", "x"),
            )
        }
    }

    @Test
    fun `compaction erases tombstoned keys entirely`() {
        SegmentedLog(dir, everyAppendRotates).use { log ->
            log.append(LogRecord.Put("city", "v1"))
            log.append(LogRecord.Tombstone("city"))
            log.append(LogRecord.Put("active", "x"))

            log.compact()

            log.replay().map { (_, record) -> record } shouldContainExactly listOf(
                LogRecord.Put("active", "x"),
            )
            log.replay().any { (_, record) -> record.key == "city" }.shouldBeFalse()
        }
    }

    @Test
    fun `compaction reclaims bytes and leaves the active segment untouched`() {
        SegmentedLog(dir, everyAppendRotates).use { log ->
            repeat(5) { round -> log.append(LogRecord.Put("counter", "round$round")) }
            log.append(LogRecord.Put("active", "x"))
            val activeBytesBefore = Files.size(segmentFiles().last())

            val result = log.compact()

            result.bytesAfter shouldBeLessThan result.bytesBefore
            result.segmentsCompacted shouldBe 5
            Files.size(segmentFiles().last()) shouldBe activeBytesBefore
        }
    }

    @Test
    fun `positions from replay stay valid after compaction`() {
        SegmentedLog(dir, everyAppendRotates).use { log ->
            repeat(5) { round -> log.append(LogRecord.Put("key$round", "value$round")) }

            log.compact()

            log.replay().forEach { (position, record) ->
                log.recordAt(position) shouldBe record
            }
        }
    }

    @Test
    fun `compaction with no sealed segments is a no-op`() {
        SegmentedLog(dir, maxSegmentBytes = 1024 * 1024).use { log ->
            log.append(LogRecord.Put("a", "1"))

            log.compact().segmentsCompacted shouldBe 0
        }
    }

    @Test
    fun `compacted data survives reopen`() {
        SegmentedLog(dir, everyAppendRotates).use { log ->
            log.append(LogRecord.Put("city", "v1"))
            log.append(LogRecord.Put("city", "v2"))
            log.append(LogRecord.Put("active", "x"))
            log.compact()
        }

        SegmentedLog(dir, everyAppendRotates).use { log ->
            log.replay().map { (_, record) -> record } shouldContainExactlyInAnyOrder listOf(
                LogRecord.Put("city", "v2"),
                LogRecord.Put("active", "x"),
            )
        }
    }

    @Test
    fun `startup discards a compaction tmp that never reached the commit point`() {
        SegmentedLog(dir, everyAppendRotates).use { log ->
            log.append(LogRecord.Put("a", "1"))
            log.append(LogRecord.Put("b", "2"))
        }
        Files.write(dir.resolve("compaction.tmp"), byteArrayOf(1, 2, 3))

        SegmentedLog(dir, everyAppendRotates).use { log ->
            log.replay().map { (_, record) -> record } shouldContainExactly listOf(
                LogRecord.Put("a", "1"),
                LogRecord.Put("b", "2"),
            )
        }
        Files.exists(dir.resolve("compaction.tmp")).shouldBeFalse()
    }

    @Test
    fun `startup finishes an interrupted compaction from the commit point`() {
        // Hand-built disk state exactly as a crash right after the commit
        // rename would leave it: merge output committed as *.compacted, old
        // sealed segments still present, active segment untouched.
        AppendOnlyLog(dir.resolve("segment-000001.log")).use { it.append(LogRecord.Put("old", "stale")) }
        AppendOnlyLog(dir.resolve("segment-000002.log")).use { it.append(LogRecord.Put("old", "fresh")) }
        AppendOnlyLog(dir.resolve("segment-000003.log")).use { it.append(LogRecord.Put("active", "x")) }
        AppendOnlyLog(dir.resolve("segment-000001.log.compacted")).use { it.append(LogRecord.Put("old", "fresh")) }

        SegmentedLog(dir, everyAppendRotates).use { log ->
            log.replay().map { (_, record) -> record } shouldContainExactly listOf(
                LogRecord.Put("old", "fresh"),
                LogRecord.Put("active", "x"),
            )
        }
        segmentFiles().map { it.name } shouldContainExactly listOf(
            "segment-000001.log",
            "segment-000003.log",
        )
    }
}
