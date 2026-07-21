package io.github.ahmetsirim.durablekv

import java.nio.channels.FileChannel
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Leader-based group commit. Every writer that arrives while a flush is in
 * flight parks on the condition instead of issuing its own fsync; whoever
 * finds no flush running becomes the leader and forces the channel ONCE
 * for every byte written so far, then wakes the whole batch.
 *
 * The leader reads the flush target (channel size) BEFORE dropping the
 * lock, so it can only promise bytes that were fully written; bytes that
 * land during the fsync are simply carried by the next leader.
 *
 * This is the same lever as PostgreSQL's commit_delay and Kafka's
 * acks=all batching, minus the timeout: batches form purely from natural
 * contention, so a lone writer degenerates to fsync-per-append.
 */
class GroupCommitter(private val channel: FileChannel) {

    private val lock = ReentrantLock()
    private val flushCompleted = lock.newCondition()
    private var flushInFlight = false
    private var durableUpTo = 0L

    var flushCount = 0L
        private set

    fun awaitDurable(endOffset: Long) {
        lock.withLock {
            while (durableUpTo < endOffset) {
                if (flushInFlight) {
                    flushCompleted.await()
                } else {
                    leadOneFlush()
                }
            }
        }
    }

    // Called with the lock held; releases it around the fsync so the next
    // batch can keep appending (and parking) while the disk works.
    private fun leadOneFlush() {
        flushInFlight = true
        val flushTarget = channel.size()
        lock.unlock()
        try {
            channel.force(true)
        } finally {
            lock.lock()
        }
        durableUpTo = maxOf(durableUpTo, flushTarget)
        flushCount += 1
        flushInFlight = false
        flushCompleted.signalAll()
    }
}
