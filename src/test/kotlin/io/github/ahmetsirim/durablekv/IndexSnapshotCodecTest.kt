package io.github.ahmetsirim.durablekv

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * A snapshot is a CACHE of the log, never the truth, so its codec has one
 * unusual property: every failure mode maps to null, and null means "do a
 * full replay". Corruption in the log is an incident; corruption in the
 * snapshot is a cache miss.
 */
class IndexSnapshotCodecTest {

    @TempDir
    lateinit var dir: Path

    private val snapshotPath get() = dir.resolve("index.snapshot")

    private val sample = IndexSnapshot(
        entries = mapOf(
            "city" to LogPosition(segmentId = 1, offset = 0),
            "user:42" to LogPosition(segmentId = 3, offset = 128),
        ),
        watermark = LogPosition(segmentId = 3, offset = 256),
    )

    @Test
    fun `write then read round-trips`() {
        IndexSnapshotCodec.write(snapshotPath, sample)

        IndexSnapshotCodec.read(snapshotPath) shouldBe sample
    }

    @Test
    fun `round-trips an empty index`() {
        val empty = IndexSnapshot(entries = emptyMap(), watermark = LogPosition(1, 0))

        IndexSnapshotCodec.write(snapshotPath, empty)

        IndexSnapshotCodec.read(snapshotPath) shouldBe empty
    }

    @Test
    fun `missing file reads as null`() {
        IndexSnapshotCodec.read(snapshotPath).shouldBeNull()
    }

    @Test
    fun `flipped byte reads as null`() {
        IndexSnapshotCodec.write(snapshotPath, sample)
        val bytes = Files.readAllBytes(snapshotPath)
        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 0xFF).toByte()
        Files.write(snapshotPath, bytes)

        IndexSnapshotCodec.read(snapshotPath).shouldBeNull()
    }

    @Test
    fun `truncated file reads as null`() {
        IndexSnapshotCodec.write(snapshotPath, sample)
        val bytes = Files.readAllBytes(snapshotPath)
        Files.write(snapshotPath, bytes.copyOf(bytes.size - 5))

        IndexSnapshotCodec.read(snapshotPath).shouldBeNull()
    }

    @Test
    fun `write leaves no tmp file behind`() {
        IndexSnapshotCodec.write(snapshotPath, sample)

        Files.exists(dir.resolve("index.snapshot.tmp")) shouldBe false
    }
}
