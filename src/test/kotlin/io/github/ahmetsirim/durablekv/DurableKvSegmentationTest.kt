package io.github.ahmetsirim.durablekv

import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries

/**
 * The store must not care where segment boundaries fall: every key stays
 * readable, overwrites keep winning, and reopen rebuilds the same view
 * regardless of how many files the log happens to occupy.
 */
class DurableKvSegmentationTest {

    @TempDir
    lateinit var dataDir: Path

    private val tinyCap = 64L

    @Test
    fun `data spanning many segments survives reopen`() {
        DurableKv(dataDir, maxSegmentBytes = tinyCap).use { store ->
            repeat(20) { index -> store.put("key$index", "value$index") }
        }

        dataDir.listDirectoryEntries("segment-*.log").size shouldBeGreaterThan 1
        DurableKv(dataDir, maxSegmentBytes = tinyCap).use { reopened ->
            repeat(20) { index ->
                reopened.get("key$index") shouldBe "value$index"
            }
        }
    }

    @Test
    fun `overwrites across segment boundaries keep the last write`() {
        DurableKv(dataDir, maxSegmentBytes = tinyCap).use { store ->
            repeat(20) { round -> store.put("counter", "round$round") }
        }

        DurableKv(dataDir, maxSegmentBytes = tinyCap).use { reopened ->
            reopened.get("counter") shouldBe "round19"
        }
    }
}
