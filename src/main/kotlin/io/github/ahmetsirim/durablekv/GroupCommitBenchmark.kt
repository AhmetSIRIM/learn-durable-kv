package io.github.ahmetsirim.durablekv

import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Measures the trade group commit actually buys: throughput scales with
 * writer count because contending writers share fsyncs, while each
 * individual append still waits about one fsync's worth of latency (a
 * batch cannot complete faster than the disk flush it rides on). Same
 * directional-not-JMH caveat as FsyncBenchmark.
 */
fun main() {
    val totalAppends = 960
    val record = LogRecord.Put(key = "key", value = "x".repeat(100))

    println("$totalAppends appends split across writer threads, per cell")
    println()
    println("| sync mode | writers | total time | throughput | avg append latency | fsyncs |")
    println("|-----------|--------:|-----------:|-----------:|-------------------:|-------:|")
    listOf(SyncMode.ALWAYS, SyncMode.GROUP).forEach { mode ->
        listOf(1, 4, 16).forEach { writerCount ->
            val logPath = Files.createTempDirectory("group-bench").resolve("bench.log")
            val appendsPerWriter = totalAppends / writerCount
            val latencyNanosTotal = AtomicLong()
            val startGate = CountDownLatch(1)

            AppendOnlyLog(logPath, mode).use { log ->
                val writers = (0 until writerCount).map {
                    thread {
                        startGate.await()
                        repeat(appendsPerWriter) {
                            val startNanos = System.nanoTime()
                            log.append(record)
                            latencyNanosTotal.addAndGet(System.nanoTime() - startNanos)
                        }
                    }
                }
                val wallStartNanos = System.nanoTime()
                startGate.countDown()
                writers.forEach(Thread::join)
                val wallMillis = (System.nanoTime() - wallStartNanos) / 1_000_000
                val opsPerSecond = totalAppends * 1000L / wallMillis.coerceAtLeast(1)
                val avgLatencyMillis = latencyNanosTotal.get() / totalAppends / 1_000_000.0
                val fsyncs = if (mode == SyncMode.GROUP) log.flushCount.toString() else "$totalAppends"
                println(
                    "| $mode | $writerCount | $wallMillis ms | $opsPerSecond ops/s | " +
                        "%.1f ms | $fsyncs |".format(avgLatencyMillis)
                )
            }
        }
    }
}
