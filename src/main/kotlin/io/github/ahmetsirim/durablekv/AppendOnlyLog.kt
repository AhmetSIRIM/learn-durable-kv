package io.github.ahmetsirim.durablekv

import java.io.Closeable
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Path

/**
 * A single append-only log file. Records are only ever written to the end;
 * nothing is updated in place. Durability boundary: append() returns only
 * after fsync (FileChannel.force), so a returned offset means "this record
 * survives a power cut", not just "this record is in the OS page cache".
 *
 * Not thread-safe by design at this milestone; a single-writer discipline
 * keeps the durability story readable. Concurrent writers arrive with group
 * commit in a later milestone.
 */
class AppendOnlyLog(
    path: Path,
    private val syncMode: SyncMode = SyncMode.ALWAYS,
) : Closeable {

    private val file = RandomAccessFile(path.toFile(), "rw")
    private val channel = file.channel
    private val groupCommitter = GroupCommitter(channel)
    private val appendLock = Any()

    val sizeBytes: Long get() = channel.size()

    val flushCount: Long get() = groupCommitter.flushCount

    fun append(record: LogRecord): Long {
        val frame = RecordCodec.encode(record)
        // Reservation and write happen atomically so concurrent appenders
        // (GROUP mode) can never interleave frames; the fsync itself stays
        // OUTSIDE the lock, otherwise group commit would have nothing to
        // batch because everyone would serialize on the disk anyway.
        val offset = synchronized(appendLock) {
            val offset = channel.size()
            channel.write(ByteBuffer.wrap(frame), offset)
            offset
        }
        when (syncMode) {
            // force(true) also flushes file metadata (size). force(false) is
            // the fdatasync analogue and can be cheaper, but a size that
            // never hits the disk can make the tail unreadable after a
            // crash; correctness first, the benchmark quantifies the cost.
            SyncMode.ALWAYS -> channel.force(true)
            SyncMode.GROUP -> groupCommitter.awaitDurable(offset + frame.size)
            SyncMode.NEVER -> Unit
        }
        return offset
    }

    /**
     * Scans from the start and truncates the file after the last record
     * that reads back clean. Everything from the FIRST bad byte onward is
     * discarded, even if intact records follow it: variable-length framing
     * has no way to resync past a tear, and those records were never
     * acknowledged as durable anyway (their fsync cannot have returned
     * before an earlier one's bytes hit the disk).
     *
     * Truncating (not just ignoring) matters because append() writes at the
     * file's end; leaving a torn tail in place would bury garbage between
     * valid records and poison every later replay.
     */
    fun recoverTornTail(): TailRecovery {
        file.seek(0)
        var lastGoodOffset = 0L
        try {
            while (RecordCodec.readFrom(file) != null) {
                lastGoodOffset = file.filePointer
            }
        } catch (_: LogReadException) {
            // The tail is torn or corrupt; fall through and cut it off.
        }
        val discardedBytes = file.length() - lastGoodOffset
        if (discardedBytes > 0) {
            file.setLength(lastGoodOffset)
            channel.force(true)
        }
        return TailRecovery(lastGoodOffset, discardedBytes)
    }

    // For callers that batch writes with SyncMode.NEVER and want ONE
    // durability point at the end (compaction does exactly this).
    fun sync() {
        channel.force(true)
    }

    fun recordAt(offset: Long): LogRecord {
        file.seek(offset)
        return RecordCodec.readFrom(file)
            ?: throw TruncatedRecordException("no record at offset $offset, log ends there")
    }

    fun replay(): List<Pair<Long, LogRecord>> = replayFrom(0)

    // startOffset must be a record boundary; anything else desynchronizes
    // the reader, which is why watermarks are only ever taken from
    // filePointer positions the codec itself produced.
    fun replayFrom(startOffset: Long): List<Pair<Long, LogRecord>> = buildList {
        file.seek(startOffset)
        while (true) {
            val offset = file.filePointer
            val record = RecordCodec.readFrom(file) ?: break
            add(offset to record)
        }
    }

    override fun close() {
        channel.close()
        file.close()
    }
}
