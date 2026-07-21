package io.github.ahmetsirim.durablekv

/**
 * Deletion in an append-only world cannot remove bytes; it can only add a
 * newer fact: "this key is gone". That fact is the tombstone. It shadows
 * every earlier put during replay, and compaction later drops both the
 * tombstone and the puts it shadows.
 */
sealed interface LogRecord {

    val key: String

    data class Put(override val key: String, val value: String) : LogRecord

    data class Tombstone(override val key: String) : LogRecord
}
