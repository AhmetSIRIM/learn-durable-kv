package io.github.ahmetsirim.durablekv

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.zip.CRC32

/**
 * File layout: [watermark segId 4B][watermark offset 8B][entryCount 4B]
 * ([keyLen 4B][key][segId 4B][offset 8B])* [crc32 4B over all preceding].
 *
 * Unlike the record codec, EVERY failure here (missing, torn, corrupt)
 * maps to null instead of an exception: the snapshot is a cache of the
 * log, and the correct response to a broken cache is a full replay, not
 * an error. Losing a snapshot costs startup time, never data.
 *
 * Writes use the same commit pattern as compaction: tmp file, fsync,
 * atomic rename. A crash mid-write leaves a tmp the reader never looks at.
 */
object IndexSnapshotCodec {

    fun write(path: Path, snapshot: IndexSnapshot) {
        val body = encode(snapshot)
        val tmpPath = path.resolveSibling("${path.fileName}.tmp")
        FileChannel.open(
            tmpPath,
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
            StandardOpenOption.TRUNCATE_EXISTING,
        ).use { channel ->
            channel.write(ByteBuffer.wrap(body))
            channel.force(true)
        }
        Files.move(tmpPath, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    fun read(path: Path): IndexSnapshot? {
        if (!Files.exists(path)) return null
        val bytes = Files.readAllBytes(path)
        if (bytes.size < 4) return null
        val stored = ByteBuffer.wrap(bytes, bytes.size - 4, 4).int
        if (crc32Of(bytes, length = bytes.size - 4) != stored) return null
        return runCatching { decode(ByteBuffer.wrap(bytes, 0, bytes.size - 4)) }.getOrNull()
    }

    private fun encode(snapshot: IndexSnapshot): ByteArray {
        val entryBlobs = snapshot.entries.map { (key, position) ->
            val keyBytes = key.toByteArray()
            ByteBuffer.allocate(16 + keyBytes.size)
                .putInt(keyBytes.size)
                .put(keyBytes)
                .putInt(position.segmentId)
                .putLong(position.offset)
                .array()
        }
        val payload = ByteBuffer.allocate(16 + entryBlobs.sumOf { it.size })
            .putInt(snapshot.watermark.segmentId)
            .putLong(snapshot.watermark.offset)
            .putInt(entryBlobs.size)
        entryBlobs.forEach(payload::put)
        val body = payload.array()
        return ByteBuffer.allocate(body.size + 4)
            .put(body)
            .putInt(crc32Of(body, length = body.size))
            .array()
    }

    private fun decode(buffer: ByteBuffer): IndexSnapshot {
        val watermark = LogPosition(segmentId = buffer.int, offset = buffer.long)
        val entries = buildMap {
            repeat(buffer.int) {
                val keyBytes = ByteArray(buffer.int).also(buffer::get)
                put(String(keyBytes), LogPosition(segmentId = buffer.int, offset = buffer.long))
            }
        }
        return IndexSnapshot(entries, watermark)
    }

    private fun crc32Of(bytes: ByteArray, length: Int): Int =
        CRC32().apply { update(bytes, 0, length) }.value.toInt()
}
