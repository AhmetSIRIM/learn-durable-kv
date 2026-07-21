package io.github.ahmetsirim.durablekv

/**
 * The in-memory index frozen at a moment, plus the watermark: the log
 * position the NEXT record after this snapshot would land at. Startup
 * loads the entries and replays only from the watermark onward.
 */
data class IndexSnapshot(
    val entries: Map<String, LogPosition>,
    val watermark: LogPosition,
)
