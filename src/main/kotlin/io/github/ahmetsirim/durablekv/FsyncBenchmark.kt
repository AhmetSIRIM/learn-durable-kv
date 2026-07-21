package io.github.ahmetsirim.durablekv

import java.nio.file.Files

/**
 * Directional micro-benchmark, deliberately not JMH: no dependency, no
 * harness magic, just wall-clock over enough records to dwarf JIT noise.
 * The gap it shows is orders of magnitude, so rigor beyond that would not
 * change the lesson.
 *
 * macOS gotcha worth knowing: FileChannel.force calls fsync(2), and Apple
 * documents that fsync alone does not force the drive's own cache to the
 * platter; that needs fcntl(F_FULLFSYNC), which the JDK does not issue.
 * So ALWAYS here means "OS page cache flushed to the drive", and the
 * drive's write cache is a second, smaller lie on top. Real databases on
 * macOS (like SQLite) expose F_FULLFSYNC as a separate, even slower knob.
 */
fun main() {
    val recordCount = 5_000
    val record = LogRecord.Put(key = "key", value = "x".repeat(100))

    println("appending $recordCount records of ${RecordCodec.encode(record).size} bytes each")
    println()
    println("| sync mode | total time | throughput |")
    println("|-----------|-----------:|-----------:|")
    SyncMode.entries.forEach { mode ->
        val logPath = Files.createTempDirectory("fsync-bench").resolve("bench.log")
        val startNanos = System.nanoTime()
        AppendOnlyLog(logPath, mode).use { log ->
            repeat(recordCount) { log.append(record) }
        }
        val elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000
        val opsPerSecond = recordCount * 1000L / elapsedMillis.coerceAtLeast(1)
        println("| $mode | $elapsedMillis ms | $opsPerSecond ops/s |")
    }
}
