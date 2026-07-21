package io.github.ahmetsirim.durablekv

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.io.DataInputStream

/**
 * Tests the on-disk record framing in isolation, byte-level, with no file
 * involved. Corruption is simulated by flipping or dropping bytes in the
 * encoded frame, which is exactly how a torn write looks to a reader.
 */
class RecordCodecTest {

    @Test
    fun `encode then read round-trips a record`() {
        val original = LogRecord(key = "user:42", value = "Ahmet")

        val decoded = RecordCodec.readFrom(streamOf(RecordCodec.encode(original)))

        decoded shouldBe original
    }

    @Test
    fun `read returns null at clean end of stream`() {
        val decoded = RecordCodec.readFrom(streamOf(ByteArray(0)))

        decoded.shouldBeNull()
    }

    @Test
    fun `round-trips empty value`() {
        val original = LogRecord(key = "k", value = "")

        val decoded = RecordCodec.readFrom(streamOf(RecordCodec.encode(original)))

        decoded shouldBe original
    }

    @Test
    fun `round-trips multi-byte utf8 content`() {
        val original = LogRecord(key = "şehir", value = "İstanbul 🏙")

        val decoded = RecordCodec.readFrom(streamOf(RecordCodec.encode(original)))

        decoded shouldBe original
    }

    @Test
    fun `flipped payload byte fails the checksum`() {
        val frame = RecordCodec.encode(LogRecord(key = "k", value = "value"))
        frame[frame.size - 1] = (frame[frame.size - 1].toInt() xor 0xFF).toByte()

        shouldThrow<CorruptRecordException> {
            RecordCodec.readFrom(streamOf(frame))
        }
    }

    @Test
    fun `flipped length byte fails the checksum instead of misreading`() {
        val frame = RecordCodec.encode(LogRecord(key = "key", value = "value"))
        // Byte 4 is the first byte of keyLength; the checksum must cover it,
        // otherwise a torn length field sends the reader off the rails.
        frame[4] = (frame[4].toInt() xor 0x01).toByte()

        shouldThrow<LogReadException> {
            RecordCodec.readFrom(streamOf(frame))
        }
    }

    @Test
    fun `frame cut mid-payload reports truncation`() {
        val frame = RecordCodec.encode(LogRecord(key = "key", value = "value"))
        val truncated = frame.copyOf(frame.size - 2)

        shouldThrow<TruncatedRecordException> {
            RecordCodec.readFrom(streamOf(truncated))
        }
    }

    @Test
    fun `frame cut mid-header reports truncation`() {
        val frame = RecordCodec.encode(LogRecord(key = "key", value = "value"))
        val truncated = frame.copyOf(6)

        shouldThrow<TruncatedRecordException> {
            RecordCodec.readFrom(streamOf(truncated))
        }
    }

    private fun streamOf(bytes: ByteArray) = DataInputStream(bytes.inputStream())
}
