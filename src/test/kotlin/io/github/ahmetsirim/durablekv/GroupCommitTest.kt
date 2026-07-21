package io.github.ahmetsirim.durablekv

import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/**
 * Group commit is only observable from two angles inside one process:
 * correctness under real thread contention (no interleaved or lost
 * frames) and the flush counter (fewer fsyncs than appends proves that
 * writers actually shared durability points). The latency/throughput
 * angle lives in the benchmark.
 */
class GroupCommitTest {

    @TempDir
    lateinit var tempDir: Path

    private val logPath get() = tempDir.resolve("kv.log")

    private fun hammer(threadCount: Int, appendsPerThread: Int, log: AppendOnlyLog) {
        val startGate = CountDownLatch(1)
        val workers = (0 until threadCount).map { threadIndex ->
            thread {
                startGate.await()
                repeat(appendsPerThread) { appendIndex ->
                    log.append(LogRecord.Put("t$threadIndex-a$appendIndex", "v"))
                }
            }
        }
        startGate.countDown()
        workers.forEach(Thread::join)
    }

    @Test
    fun `concurrent appends produce a log with every record intact`() {
        val threadCount = 8
        val appendsPerThread = 50

        AppendOnlyLog(logPath, SyncMode.GROUP).use { log ->
            hammer(threadCount, appendsPerThread, log)
        }

        AppendOnlyLog(logPath).use { log ->
            val replayed = log.replay().map { (_, record) -> record }
            replayed shouldContainExactlyInAnyOrder (0 until threadCount).flatMap { threadIndex ->
                (0 until appendsPerThread).map { appendIndex ->
                    LogRecord.Put("t$threadIndex-a$appendIndex", "v")
                }
            }
        }
    }

    @Test
    fun `contending writers share fsyncs instead of paying one each`() {
        val totalAppends = 8 * 50

        AppendOnlyLog(logPath, SyncMode.GROUP).use { log ->
            hammer(threadCount = 8, appendsPerThread = 50, log = log)

            log.flushCount shouldBeGreaterThan 0L
            log.flushCount shouldBeLessThan totalAppends.toLong()
        }
    }

    @Test
    fun `single-threaded group mode still round-trips`() {
        AppendOnlyLog(logPath, SyncMode.GROUP).use { log ->
            log.append(LogRecord.Put("a", "1"))
            log.append(LogRecord.Put("b", "2"))
        }

        AppendOnlyLog(logPath).use { log ->
            log.replay().map { (_, record) -> record } shouldBe listOf(
                LogRecord.Put("a", "1"),
                LogRecord.Put("b", "2"),
            )
        }
    }
}
