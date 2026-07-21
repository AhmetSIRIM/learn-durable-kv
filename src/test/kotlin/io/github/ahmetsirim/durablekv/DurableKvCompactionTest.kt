package io.github.ahmetsirim.durablekv

import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries

/**
 * Store-level compaction is mostly about the INDEX: compaction moves
 * records to new files and offsets, so every index entry for a moved key
 * is stale the moment the old files are deleted. Reads right after
 * compact() only work if the store re-points its index.
 */
class DurableKvCompactionTest {

    @TempDir
    lateinit var dataDir: Path

    private fun totalDiskBytes() =
        dataDir.listDirectoryEntries("segment-*.log").sumOf(Files::size)

    @Test
    fun `reads work immediately after compaction`() {
        DurableKv(dataDir, maxSegmentBytes = 1).use { store ->
            repeat(5) { round -> store.put("counter", "round$round") }
            store.put("stable", "value")

            store.compact()

            store.get("counter") shouldBe "round4"
            store.get("stable") shouldBe "value"
        }
    }

    @Test
    fun `compaction shrinks the store and survives reopen`() {
        DurableKv(dataDir, maxSegmentBytes = 1).use { store ->
            repeat(10) { round -> store.put("counter", "round$round") }
            store.put("doomed", "bytes")
            store.delete("doomed")
        }
        val bytesBefore = totalDiskBytes()

        DurableKv(dataDir, maxSegmentBytes = 1).use { store ->
            store.compact()
        }

        totalDiskBytes() shouldBeLessThan bytesBefore
        DurableKv(dataDir, maxSegmentBytes = 1).use { reopened ->
            reopened.get("counter") shouldBe "round9"
            reopened.get("doomed").shouldBeNull()
        }
    }
}
