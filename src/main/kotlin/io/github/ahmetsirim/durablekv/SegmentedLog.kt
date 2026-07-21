package io.github.ahmetsirim.durablekv

import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path
import java.util.TreeMap
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * The log split into size-bounded segment files. Only the highest-numbered
 * segment (the active one) is ever appended to; rotation seals it and opens
 * the next. Sealed segments are immutable, which is what makes compaction
 * (a later milestone) safe to run while the store keeps serving.
 *
 * Why not one infinite file: replay time and recovery scan grow without
 * bound, dead (overwritten) values can never be reclaimed because the one
 * file is always live, and file size limits eventually apply. Segments turn
 * "the log" into units that can be scanned, compacted, and deleted
 * independently.
 *
 * Every segment stays open for reads. That spends one file handle per
 * segment, fine at this scale; compaction later keeps the count bounded.
 */
class SegmentedLog(
    private val dir: Path,
    private val maxSegmentBytes: Long,
    private val syncMode: SyncMode = SyncMode.ALWAYS,
) : Closeable {

    private val segments = TreeMap<Int, AppendOnlyLog>()

    init {
        Files.createDirectories(dir)
        val existingIds = dir.listDirectoryEntries("segment-*.log")
            .map { path -> path.name.removeSurrounding("segment-", ".log").toInt() }
        (existingIds.ifEmpty { listOf(1) }).forEach { id ->
            segments[id] = AppendOnlyLog(pathFor(id), syncMode)
        }
    }

    private val activeId get() = segments.lastKey()

    private val active get() = segments.getValue(activeId)

    private fun pathFor(id: Int) = dir.resolve("segment-%06d.log".format(id))

    fun append(record: LogRecord): LogPosition {
        // Rotate BEFORE the append that would overshoot, so the cap is a
        // soft limit: a segment may end slightly under it, never far over.
        if (active.sizeBytes >= maxSegmentBytes) {
            segments[activeId + 1] = AppendOnlyLog(pathFor(activeId + 1), syncMode)
        }
        return LogPosition(activeId, active.append(record))
    }

    fun recordAt(position: LogPosition): LogRecord =
        segments.getValue(position.segmentId).recordAt(position.offset)

    fun replay(): List<Pair<LogPosition, LogRecord>> =
        segments.flatMap { (id, segment) ->
            segment.replay().map { (offset, record) -> LogPosition(id, offset) to record }
        }

    // Only the active segment can be torn: sealed segments took their last
    // byte before rotation, and every append in them was individually
    // fsync'd before the next one started.
    fun recoverTornTail(): TailRecovery = active.recoverTornTail()

    override fun close() = segments.values.forEach(AppendOnlyLog::close)
}
