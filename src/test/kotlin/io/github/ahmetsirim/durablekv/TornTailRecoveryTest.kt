package io.github.ahmetsirim.durablekv

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * Torn writes are simulated DETERMINISTICALLY: records are written and
 * fsync'd normally, then the file bytes are truncated or flipped directly,
 * which is byte-identical to what a power cut mid-write leaves behind.
 * No processes are killed; the tests stay reproducible on every run.
 */
class TornTailRecoveryTest {

    @TempDir
    lateinit var tempDir: Path

    private val logPath get() = tempDir.resolve("kv.log")

    private fun writeRecords(vararg records: LogRecord) {
        AppendOnlyLog(logPath).use { log -> records.forEach(log::append) }
    }

    private fun chopBytes(count: Int) {
        val bytes = Files.readAllBytes(logPath)
        Files.write(logPath, bytes.copyOf(bytes.size - count))
    }

    private fun flipByteAt(position: Int) {
        val bytes = Files.readAllBytes(logPath)
        bytes[position] = (bytes[position].toInt() xor 0xFF).toByte()
        Files.write(logPath, bytes)
    }

    @Test
    fun `discards a record whose tail was torn off`() {
        writeRecords(LogRecord.Put("a", "1"), LogRecord.Put("b", "2"))
        chopBytes(3)

        AppendOnlyLog(logPath).use { log ->
            val recovery = log.recoverTornTail()

            recovery.discardedBytes shouldBe (RecordCodec.encode(LogRecord.Put("b", "2")).size - 3).toLong()
            log.replay().map { (_, record) -> record } shouldBe listOf(LogRecord.Put("a", "1"))
        }
    }

    @Test
    fun `discards a corrupted last record via checksum mismatch`() {
        writeRecords(LogRecord.Put("a", "1"), LogRecord.Put("b", "2"))
        flipByteAt(Files.size(logPath).toInt() - 1)

        AppendOnlyLog(logPath).use { log ->
            log.recoverTornTail()

            log.replay().map { (_, record) -> record } shouldBe listOf(LogRecord.Put("a", "1"))
        }
    }

    @Test
    fun `truncates the file so recovered log accepts fresh appends`() {
        writeRecords(LogRecord.Put("a", "1"), LogRecord.Put("b", "2"))
        chopBytes(2)
        val goodPrefixSize = RecordCodec.encode(LogRecord.Put("a", "1")).size.toLong()

        AppendOnlyLog(logPath).use { log ->
            log.recoverTornTail()
            log.append(LogRecord.Put("c", "3"))
        }

        AppendOnlyLog(logPath).use { log ->
            log.recoverTornTail().discardedBytes shouldBe 0L
            log.replay().map { (_, record) -> record } shouldBe listOf(
                LogRecord.Put("a", "1"),
                LogRecord.Put("c", "3"),
            )
        }
        Files.size(logPath) shouldBe goodPrefixSize + RecordCodec.encode(LogRecord.Put("c", "3")).size
    }

    @Test
    fun `discards everything from the first corrupt record onward`() {
        writeRecords(LogRecord.Put("a", "1"), LogRecord.Put("b", "2"), LogRecord.Put("c", "3"))
        val firstFrameSize = RecordCodec.encode(LogRecord.Put("a", "1")).size
        // Flip a byte inside record b; record c after it is intact but
        // unreachable, variable-length framing cannot resync past a tear.
        flipByteAt(firstFrameSize + 5)

        AppendOnlyLog(logPath).use { log ->
            log.recoverTornTail()

            log.replay().map { (_, record) -> record } shouldBe listOf(LogRecord.Put("a", "1"))
        }
    }

    @Test
    fun `handles a tail shorter than one checksum`() {
        writeRecords(LogRecord.Put("a", "1"))
        val bytes = Files.readAllBytes(logPath)
        Files.write(logPath, bytes + byteArrayOf(1, 2))

        AppendOnlyLog(logPath).use { log ->
            log.recoverTornTail().discardedBytes shouldBe 2L

            log.replay().map { (_, record) -> record } shouldBe listOf(LogRecord.Put("a", "1"))
        }
    }

    @Test
    fun `clean log recovers zero bytes`() {
        writeRecords(LogRecord.Put("a", "1"), LogRecord.Put("b", "2"))

        AppendOnlyLog(logPath).use { log ->
            log.recoverTornTail() shouldBe TailRecovery(lastGoodOffset = Files.size(logPath), discardedBytes = 0L)
        }
    }
}
