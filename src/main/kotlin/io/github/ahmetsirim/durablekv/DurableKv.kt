package io.github.ahmetsirim.durablekv

import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path

/**
 * Bitcask-style store: all values live on disk, only the index lives in
 * memory. The index maps each key to the log offset of its LATEST record,
 * so an overwrite is just a newer record plus an index update; the old
 * record becomes dead weight for compaction to reclaim in a later
 * milestone.
 *
 * put() appends (and fsyncs) BEFORE touching the index. If the process
 * dies between the two steps, the log holds a record the index never saw,
 * and replay-on-startup repairs exactly that: the log is the truth, the
 * index is a cache of it.
 */
class DurableKv(dataDir: Path) : Closeable {

    private val log = AppendOnlyLog(Files.createDirectories(dataDir).resolve("kv.log"))
    private val index = HashMap<String, Long>()

    init {
        // Recovery order matters: cut the torn tail FIRST, then rebuild the
        // index from what remains, so the index can never point into bytes
        // that recovery is about to discard.
        log.recoverTornTail()
        log.replay().forEach { (offset, record) -> index[record.key] = offset }
    }

    fun put(key: String, value: String) {
        val offset = log.append(LogRecord(key, value))
        index[key] = offset
    }

    fun get(key: String): String? =
        index[key]?.let { offset -> log.recordAt(offset).value }

    override fun close() = log.close()
}
