package io.github.ahmetsirim.durablekv

import java.io.DataInput
import java.io.EOFException
import java.nio.ByteBuffer
import java.util.zip.CRC32

/**
 * On-disk frame: [crc32: 4B] [type: 1B] [keyLength: 4B] [valueLength: 4B]
 * [key] [value]. A tombstone is type 1 with an empty value.
 *
 * The checksum covers everything after itself: the type byte and both
 * length fields included. If it covered only the payload, a torn write
 * inside a length field would make the reader consume garbage bytes as a
 * "record" and desynchronize from every frame after it, and a flipped type
 * bit would silently turn a put into a delete; with the header covered,
 * both tears are just a checksum mismatch at a known position.
 */
object RecordCodec {

    private const val TYPE_PUT: Byte = 0
    private const val TYPE_TOMBSTONE: Byte = 1

    fun encode(record: LogRecord): ByteArray {
        val keyBytes = record.key.toByteArray()
        val valueBytes = when (record) {
            is LogRecord.Put -> record.value.toByteArray()
            is LogRecord.Tombstone -> ByteArray(0)
        }
        val type = when (record) {
            is LogRecord.Put -> TYPE_PUT
            is LogRecord.Tombstone -> TYPE_TOMBSTONE
        }
        val checksummed = ByteBuffer.allocate(9 + keyBytes.size + valueBytes.size)
            .put(type)
            .putInt(keyBytes.size)
            .putInt(valueBytes.size)
            .put(keyBytes)
            .put(valueBytes)
            .array()
        return ByteBuffer.allocate(4 + checksummed.size)
            .putInt(crc32Of(checksummed))
            .put(checksummed)
            .array()
    }

    /**
     * Reads one frame from the current stream position. Returns null on a
     * clean end of stream (no bytes left), so callers can distinguish "log
     * ends here" from "log ends MID-record", which is what a torn write
     * looks like and surfaces as [TruncatedRecordException].
     */
    fun readFrom(input: DataInput): LogRecord? {
        val storedCrc = try {
            input.readInt()
        } catch (_: EOFException) {
            return null
        }
        try {
            val type = input.readByte()
            val keyLength = input.readInt()
            val valueLength = input.readInt()
            requireSaneLengths(keyLength, valueLength)
            val checksummed = ByteBuffer.allocate(9 + keyLength + valueLength)
                .put(type)
                .putInt(keyLength)
                .putInt(valueLength)
            val keyBytes = ByteArray(keyLength).also(input::readFully)
            val valueBytes = ByteArray(valueLength).also(input::readFully)
            checksummed.put(keyBytes).put(valueBytes)
            if (crc32Of(checksummed.array()) != storedCrc) {
                throw CorruptRecordException("checksum mismatch, record is torn or corrupted")
            }
            return when (type) {
                TYPE_PUT -> LogRecord.Put(String(keyBytes), String(valueBytes))
                TYPE_TOMBSTONE -> LogRecord.Tombstone(String(keyBytes))
                else -> throw CorruptRecordException("unknown record type $type with a valid checksum")
            }
        } catch (_: EOFException) {
            throw TruncatedRecordException("stream ended mid-record, torn write suspected")
        }
    }

    // A torn write inside a length field can decode as a huge or negative
    // number; failing fast here keeps the reader from allocating gigabytes
    // before the checksum would catch the same corruption.
    private fun requireSaneLengths(keyLength: Int, valueLength: Int) {
        if (keyLength < 0 || valueLength < 0) {
            throw CorruptRecordException("negative length ($keyLength/$valueLength), header is corrupted")
        }
    }

    private fun crc32Of(bytes: ByteArray): Int = CRC32().apply { update(bytes) }.value.toInt()
}
