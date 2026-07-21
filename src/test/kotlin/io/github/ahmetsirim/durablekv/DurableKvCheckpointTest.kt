package io.github.ahmetsirim.durablekv

import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * startupReplayCount is the milestone's proof: it counts the records the
 * store had to re-read from the log while opening. Without a snapshot it
 * equals the whole history; with one, only the tail past the watermark.
 */
class DurableKvCheckpointTest {

    @TempDir
    lateinit var dataDir: Path

    private val snapshotPath get() = dataDir.resolve("index.snapshot")

    @Test
    fun `startup replays only the tail past the checkpoint`() {
        DurableKv(dataDir).use { store ->
            repeat(10) { index -> store.put("key$index", "value$index") }
            store.checkpoint()
            repeat(3) { index -> store.put("late$index", "value$index") }
        }

        DurableKv(dataDir).use { reopened ->
            reopened.startupReplayCount shouldBe 3
            reopened.get("key0") shouldBe "value0"
            reopened.get("key9") shouldBe "value9"
            reopened.get("late2") shouldBe "value2"
        }
    }

    @Test
    fun `corrupt snapshot falls back to a full replay`() {
        DurableKv(dataDir).use { store ->
            repeat(10) { index -> store.put("key$index", "value$index") }
            store.checkpoint()
            repeat(3) { index -> store.put("late$index", "value$index") }
        }
        val bytes = Files.readAllBytes(snapshotPath)
        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 0xFF).toByte()
        Files.write(snapshotPath, bytes)

        DurableKv(dataDir).use { reopened ->
            reopened.startupReplayCount shouldBe 13
            reopened.get("key5") shouldBe "value5"
            reopened.get("late0") shouldBe "value0"
        }
    }

    @Test
    fun `deletes after a checkpoint win over the snapshot on reopen`() {
        DurableKv(dataDir).use { store ->
            store.put("city", "Bursa")
            store.checkpoint()
            store.delete("city")
        }

        DurableKv(dataDir).use { reopened ->
            reopened.get("city").shouldBeNull()
        }
    }

    @Test
    fun `puts are checkpointed automatically every N puts`() {
        DurableKv(dataDir, checkpointEveryPuts = 5).use { store ->
            repeat(4) { index -> store.put("key$index", "x") }
            Files.exists(snapshotPath) shouldBe false

            store.put("key4", "x")
            Files.exists(snapshotPath).shouldBeTrue()
        }
    }

    @Test
    fun `compaction removes the snapshot it would poison`() {
        DurableKv(dataDir, maxSegmentBytes = 1).use { store ->
            repeat(6) { round -> store.put("counter", "round$round") }
            store.checkpoint()

            store.compact()

            Files.exists(snapshotPath) shouldBe false
        }

        DurableKv(dataDir, maxSegmentBytes = 1).use { reopened ->
            reopened.get("counter") shouldBe "round5"
        }
    }

    @Test
    fun `checkpoint of an empty store is harmless`() {
        DurableKv(dataDir).use { store ->
            store.checkpoint()
        }

        DurableKv(dataDir).use { reopened ->
            reopened.startupReplayCount shouldBe 0
            reopened.get("anything").shouldBeNull()
        }
    }
}
