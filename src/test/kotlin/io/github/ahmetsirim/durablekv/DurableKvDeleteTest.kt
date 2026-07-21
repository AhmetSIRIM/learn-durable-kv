package io.github.ahmetsirim.durablekv

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * The resurrection tests are the point of tombstones: without a persisted
 * "this key is gone" record, a delete would only live in the in-memory
 * index, and the next replay would happily bring the old value back from
 * the log.
 */
class DurableKvDeleteTest {

    @TempDir
    lateinit var dataDir: Path

    @Test
    fun `delete makes the key unreadable`() {
        DurableKv(dataDir).use { store ->
            store.put("city", "Bursa")
            store.delete("city")

            store.get("city").shouldBeNull()
        }
    }

    @Test
    fun `deleted key stays gone after reopen`() {
        DurableKv(dataDir).use { store ->
            store.put("city", "Bursa")
            store.delete("city")
        }

        DurableKv(dataDir).use { reopened ->
            reopened.get("city").shouldBeNull()
        }
    }

    @Test
    fun `delete survives even when the put lives in a sealed segment`() {
        DurableKv(dataDir, maxSegmentBytes = 64).use { store ->
            store.put("city", "Bursa")
            repeat(10) { index -> store.put("filler$index", "x") }
            store.delete("city")
        }

        DurableKv(dataDir, maxSegmentBytes = 64).use { reopened ->
            reopened.get("city").shouldBeNull()
        }
    }

    @Test
    fun `key can be written again after a delete`() {
        DurableKv(dataDir).use { store ->
            store.put("city", "Bursa")
            store.delete("city")
            store.put("city", "Istanbul")

            store.get("city") shouldBe "Istanbul"
        }

        DurableKv(dataDir).use { reopened ->
            reopened.get("city") shouldBe "Istanbul"
        }
    }

    @Test
    fun `deleting an absent key is a quiet no-op`() {
        DurableKv(dataDir).use { store ->
            store.delete("never-existed")

            store.get("never-existed").shouldBeNull()
        }
    }
}
