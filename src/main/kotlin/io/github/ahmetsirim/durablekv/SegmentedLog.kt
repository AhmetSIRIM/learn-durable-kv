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
        // Crash-recovery for compaction, in this order: a tmp file never
        // reached the commit point, so it is garbage; a *.compacted file IS
        // the commit point, so the swap must be completed, not undone.
        Files.deleteIfExists(dir.resolve(COMPACTION_TMP))
        finishInterruptedCompaction()
        val existingIds = dir.listDirectoryEntries(SEGMENT_GLOB)
            .map { path -> path.name.removeSurrounding("segment-", ".log").toInt() }
        (existingIds.ifEmpty { listOf(1) }).forEach { id ->
            segments[id] = AppendOnlyLog(pathFor(id), syncMode)
        }
    }

    private fun finishInterruptedCompaction() {
        val committed = dir.listDirectoryEntries("$SEGMENT_GLOB.compacted").singleOrNull() ?: return
        val segmentPaths = dir.listDirectoryEntries(SEGMENT_GLOB).sorted()
        // Everything below the highest (active) segment is covered by the
        // committed merge output; delete, then reveal the output under its
        // real name. Both steps are idempotent, so a crash HERE just means
        // this method runs again on the next open.
        segmentPaths.dropLast(1).forEach(Files::delete)
        Files.move(committed, dir.resolve(committed.name.removeSuffix(".compacted")))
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

    /** The position the NEXT append will land at; a natural watermark. */
    fun currentPosition(): LogPosition = LogPosition(activeId, active.sizeBytes)

    // A stale or fabricated position (a snapshot outliving a compaction, a
    // watermark beyond a truncated tail) must be detectable, so callers can
    // fall back to a full replay instead of reading garbage.
    fun isValidPosition(position: LogPosition): Boolean =
        segments[position.segmentId]?.let { position.offset <= it.sizeBytes } ?: false

    fun replay(): List<Pair<LogPosition, LogRecord>> =
        segments.flatMap { (id, segment) ->
            segment.replay().map { (offset, record) -> LogPosition(id, offset) to record }
        }

    fun replayFrom(position: LogPosition): List<Pair<LogPosition, LogRecord>> =
        segments.tailMap(position.segmentId).flatMap { (id, segment) ->
            val startOffset = if (id == position.segmentId) position.offset else 0L
            segment.replayFrom(startOffset).map { (offset, record) -> LogPosition(id, offset) to record }
        }

    /**
     * Merges all SEALED segments into one, keeping only the latest record
     * per key and erasing tombstones outright (nothing older than the merge
     * output exists that could resurrect a deleted key). The active segment
     * is never touched.
     *
     * Crash protocol, in write order:
     *  1. survivors go to compaction.tmp (unsynced batch, one fsync at end)
     *  2. atomic rename tmp -> segment-NNNNNN.log.compacted: THE commit point
     *  3. delete old sealed files
     *  4. rename *.compacted to its final segment name
     * A crash before step 2 loses only the tmp file; a crash after it is
     * finished by finishInterruptedCompaction() on the next open.
     */
    fun compact(): CompactionResult {
        val sealedIds = segments.headMap(activeId).keys.toList()
        if (sealedIds.isEmpty()) {
            return CompactionResult(segmentsCompacted = 0, bytesBefore = 0, bytesAfter = 0)
        }
        val bytesBefore = sealedIds.sumOf { id -> segments.getValue(id).sizeBytes }

        val latestByKey = LinkedHashMap<String, LogRecord>()
        sealedIds.forEach { id ->
            segments.getValue(id).replay().forEach { (_, record) -> latestByKey[record.key] = record }
        }
        val survivors = latestByKey.values.filterIsInstance<LogRecord.Put>()

        val tmpPath = dir.resolve(COMPACTION_TMP)
        AppendOnlyLog(tmpPath, SyncMode.NEVER).use { output ->
            survivors.forEach(output::append)
            output.sync()
        }
        val targetId = sealedIds.first()
        val committedPath = dir.resolve("${pathFor(targetId).name}.compacted")
        Files.move(tmpPath, committedPath)

        sealedIds.forEach { id ->
            segments.remove(id)?.close()
            Files.delete(pathFor(id))
        }
        Files.move(committedPath, pathFor(targetId))
        segments[targetId] = AppendOnlyLog(pathFor(targetId), syncMode)

        return CompactionResult(
            segmentsCompacted = sealedIds.size,
            bytesBefore = bytesBefore,
            bytesAfter = segments.getValue(targetId).sizeBytes,
        )
    }

    // Only the active segment can be torn: sealed segments took their last
    // byte before rotation, and every append in them was individually
    // fsync'd before the next one started.
    fun recoverTornTail(): TailRecovery = active.recoverTornTail()

    override fun close() = segments.values.forEach(AppendOnlyLog::close)

    private companion object {
        const val SEGMENT_GLOB = "segment-*.log"
        const val COMPACTION_TMP = "compaction.tmp"
    }
}
