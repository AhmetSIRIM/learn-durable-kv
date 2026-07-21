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
class AppendOnlyLog(path: Path) : Closeable {

    private val file = RandomAccessFile(path.toFile(), "rw")
    private val channel = file.channel

    fun append(record: LogRecord): Long {
        val offset = channel.size()
        channel.write(ByteBuffer.wrap(RecordCodec.encode(record)), offset)
        // force(true) also flushes file metadata (size). force(false) is the
        // fdatasync analogue and can be cheaper, but a size that never hits
        // the disk can make the tail unreadable after a crash; correctness
        // first, the benchmark milestone quantifies what this costs.
        channel.force(true)
        return offset
    }

    fun recordAt(offset: Long): LogRecord {
        file.seek(offset)
        return RecordCodec.readFrom(file)
            ?: throw TruncatedRecordException("no record at offset $offset, log ends there")
    }

    fun replay(): List<Pair<Long, LogRecord>> = buildList {
        file.seek(0)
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
