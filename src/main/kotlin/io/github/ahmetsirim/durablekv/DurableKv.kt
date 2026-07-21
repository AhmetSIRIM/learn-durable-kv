package io.github.ahmetsirim.durablekv

import java.io.Closeable
import java.nio.file.Path

/**
 * Bitcask-style store: all values live on disk, only the index lives in
 * memory. The index maps each key to the LogPosition (segment, offset) of
 * its LATEST record, so an overwrite is just a newer record plus an index
 * update; the old record becomes dead weight for compaction to reclaim in
 * a later milestone.
 *
 * put() appends (and fsyncs) BEFORE touching the index. If the process
 * dies between the two steps, the log holds a record the index never saw,
 * and replay-on-startup repairs exactly that: the log is the truth, the
 * index is a cache of it.
 */
class DurableKv(
    dataDir: Path,
    maxSegmentBytes: Long = DEFAULT_MAX_SEGMENT_BYTES,
) : Closeable {

    private val log = SegmentedLog(dataDir, maxSegmentBytes)
    private val index = HashMap<String, LogPosition>()

    init {
        // Recovery order matters: cut the torn tail FIRST, then rebuild the
        // index from what remains, so the index can never point into bytes
        // that recovery is about to discard.
        log.recoverTornTail()
        rebuildIndex()
    }

    private fun rebuildIndex() {
        index.clear()
        log.replay().forEach { (position, record) ->
            when (record) {
                is LogRecord.Put -> index[record.key] = position
                is LogRecord.Tombstone -> index.remove(record.key)
            }
        }
    }

    fun put(key: String, value: String) {
        val position = log.append(LogRecord.Put(key, value))
        index[key] = position
    }

    // Appends a tombstone even when the key is absent from the index: the
    // index only knows the CURRENT view, while sealed segments may hold an
    // older put that a future replay or compaction pass must see shadowed.
    fun delete(key: String) {
        log.append(LogRecord.Tombstone(key))
        index.remove(key)
    }

    fun get(key: String): String? =
        index[key]?.let { position ->
            val record = log.recordAt(position)
            check(record is LogRecord.Put) { "index invariant broken: ${record::class.simpleName} at $position" }
            record.value
        }

    // Compaction moves records to new files and offsets, so every index
    // entry for a sealed-segment key goes stale the moment the old files
    // are deleted; a full rebuild is the simplest correct answer. Bitcask
    // instead writes "hint files" during the merge to avoid the rescan.
    fun compact(): CompactionResult =
        log.compact().also { rebuildIndex() }

    override fun close() = log.close()

    companion object {
        // Small enough that a toy dataset still exercises rotation paths,
        // large enough that the REPL does not spray files around.
        const val DEFAULT_MAX_SEGMENT_BYTES = 4L * 1024 * 1024
    }
}
