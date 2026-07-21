package io.github.ahmetsirim.durablekv

/**
 * Where the durability boundary sits for each append.
 *
 * ALWAYS: force (fsync) before append returns; a returned offset is a
 * durability receipt. NEVER: leave flushing to the OS page cache; a crash
 * can lose every write since the last flush, in exchange for orders of
 * magnitude more throughput (the benchmark makes the gap concrete).
 * GROUP: same receipt as ALWAYS, but contending writers share one fsync
 * per batch instead of paying one each; only pays off with concurrency.
 */
enum class SyncMode { ALWAYS, NEVER, GROUP }
