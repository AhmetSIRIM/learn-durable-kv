package io.github.ahmetsirim.durablekv

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries

/**
 * End-to-end crash story: a store whose log lost its tail must come up
 * cleanly, serve every surviving key, report the un-fsync'd one as absent,
 * and accept new writes. This is the user-visible durability contract.
 */
class DurableKvCrashRecoveryTest {

    @TempDir
    lateinit var dataDir: Path

    private val logPath get() = dataDir.listDirectoryEntries("segment-*.log").max()

    @Test
    fun `store opens after a torn write and serves the surviving keys`() {
        DurableKv(dataDir).use { store ->
            store.put("a", "1")
            store.put("b", "2")
        }
        val bytes = Files.readAllBytes(logPath)
        Files.write(logPath, bytes.copyOf(bytes.size - 3))

        DurableKv(dataDir).use { recovered ->
            recovered.get("a") shouldBe "1"
            recovered.get("b").shouldBeNull()
        }
    }

    @Test
    fun `recovered store accepts and persists new writes`() {
        DurableKv(dataDir).use { store ->
            store.put("a", "1")
            store.put("b", "2")
        }
        val bytes = Files.readAllBytes(logPath)
        Files.write(logPath, bytes.copyOf(bytes.size - 3))

        DurableKv(dataDir).use { recovered ->
            recovered.put("c", "3")
        }

        DurableKv(dataDir).use { reopened ->
            reopened.get("a") shouldBe "1"
            reopened.get("c") shouldBe "3"
        }
    }
}
