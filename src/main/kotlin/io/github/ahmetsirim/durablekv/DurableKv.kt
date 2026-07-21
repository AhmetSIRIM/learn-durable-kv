package io.github.ahmetsirim.durablekv

import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path

/**
 * Bitcask-style store: all values live on disk, only the index lives in
 * memory. The index maps each key to the LogPosition (segment, offset) of
 * its LATEST record, so an overwrite is just a newer record plus an index
 * update; the old record becomes dead weight for compaction to reclaim.
 *
 * put() appends (and fsyncs) BEFORE touching the index. If the process
 * dies between the two steps, the log holds a record the index never saw,
 * and replay-on-startup repairs exactly that: the log is the truth, the
 * index is a cache of it.
 *
 * The snapshot is a cache of that cache: startup loads it and replays
 * only the log tail past its watermark, instead of the whole history.
 */
class DurableKv(
    dataDir: Path,
    maxSegmentBytes: Long = DEFAULT_MAX_SEGMENT_BYTES,
    private val checkpointEveryPuts: Int = DEFAULT_CHECKPOINT_EVERY_PUTS,
) : Closeable {

    private val log = SegmentedLog(dataDir, maxSegmentBytes)
    private val index = HashMap<String, LogPosition>()
    private val snapshotPath = dataDir.resolve(SNAPSHOT_FILE_NAME)
    private var putsSinceCheckpoint = 0

    var startupReplayCount = 0
        private set

    init {
        // Recovery order matters: cut the torn tail FIRST, then rebuild the
        // index from what remains, so the index can never point into bytes
        // that recovery is about to discard.
        log.recoverTornTail()
        val snapshot = IndexSnapshotCodec.read(snapshotPath)
        if (snapshot != null && log.isValidPosition(snapshot.watermark)) {
            index.putAll(snapshot.entries)
            replayInto(log.replayFrom(snapshot.watermark))
        } else {
            replayInto(log.replay())
        }
    }

    // Only startup calls this; the counter is the observable proof of what
    // the snapshot saved (tail-only versus full-history replay).
    private fun replayInto(records: List<Pair<LogPosition, LogRecord>>) {
        records.forEach { (position, record) -> applyToIndex(position, record) }
        startupReplayCount = records.size
    }

    private fun applyToIndex(position: LogPosition, record: LogRecord) {
        when (record) {
            is LogRecord.Put -> index[record.key] = position
            is LogRecord.Tombstone -> index.remove(record.key)
        }
    }

    fun put(key: String, value: String) {
        val position = log.append(LogRecord.Put(key, value))
        index[key] = position
        putsSinceCheckpoint += 1
        if (putsSinceCheckpoint >= checkpointEveryPuts) {
            checkpoint()
        }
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

    // The watermark is taken AFTER the entries are frozen in the same
    // single-threaded flow, so every record at or past it is exactly the
    // set the entries have not seen.
    fun checkpoint() {
        IndexSnapshotCodec.write(snapshotPath, IndexSnapshot(index.toMap(), log.currentPosition()))
        putsSinceCheckpoint = 0
    }

    // Compaction moves records to new files and offsets, which would turn
    // the snapshot into poison (stale positions with a still-valid
    // watermark). Deleting it FIRST keeps the crash ordering safe: at
    // every point, whatever snapshot exists reflects only un-compacted
    // history, and the worst case is a full replay.
    fun compact(): CompactionResult {
        Files.deleteIfExists(snapshotPath)
        return log.compact().also { rebuildIndex() }
    }

    private fun rebuildIndex() {
        index.clear()
        log.replay().forEach { (position, record) -> applyToIndex(position, record) }
    }

    override fun close() = log.close()

    companion object {
        // Small enough that a toy dataset still exercises rotation paths,
        // large enough that the REPL does not spray files around.
        const val DEFAULT_MAX_SEGMENT_BYTES = 4L * 1024 * 1024

        const val DEFAULT_CHECKPOINT_EVERY_PUTS = 10_000

        const val SNAPSHOT_FILE_NAME = "index.snapshot"
    }
}
