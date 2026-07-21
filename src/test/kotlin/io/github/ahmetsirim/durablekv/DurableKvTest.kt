package io.github.ahmetsirim.durablekv

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/**
 * Store-level behavior. The close-and-reopen tests are the heart of the
 * milestone: a fresh DurableKv instance knows nothing except what it can
 * rebuild from the log, so "get after reopen" proves the index rebuild
 * and the append-before-apply ordering actually work.
 */
class DurableKvTest {

    @TempDir
    lateinit var dataDir: Path

    @Test
    fun `put then get returns the value`() {
        DurableKv(dataDir).use { store ->
            store.put("city", "Bursa")

            store.get("city") shouldBe "Bursa"
        }
    }

    @Test
    fun `get of an unknown key is null`() {
        DurableKv(dataDir).use { store ->
            store.get("missing").shouldBeNull()
        }
    }

    @Test
    fun `last write wins for the same key`() {
        DurableKv(dataDir).use { store ->
            store.put("city", "Bursa")
            store.put("city", "Istanbul")

            store.get("city") shouldBe "Istanbul"
        }
    }

    @Test
    fun `values survive close and reopen`() {
        DurableKv(dataDir).use { store ->
            store.put("a", "1")
            store.put("b", "2")
        }

        DurableKv(dataDir).use { reopened ->
            reopened.get("a") shouldBe "1"
            reopened.get("b") shouldBe "2"
        }
    }

    @Test
    fun `replay applies overwrites in log order so last write wins after reopen`() {
        DurableKv(dataDir).use { store ->
            store.put("city", "Bursa")
            store.put("city", "Istanbul")
        }

        DurableKv(dataDir).use { reopened ->
            reopened.get("city") shouldBe "Istanbul"
        }
    }
}
