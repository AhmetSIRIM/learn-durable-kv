# learn-durable-kv

A Bitcask-style append-only key-value store with a write-ahead log, crash
recovery, segment rotation, and compaction. Plain Kotlin/JVM, stdlib only.

> This is a `learn-` repo: the primary product is the git history, not the
> code. Read it PR by PR, commit by commit, like a guided tutorial.

## What this teaches

What "durability" mechanically means: append-before-apply, checksum-guarded
torn-write detection, fsync as the real durability boundary (and its
throughput cost), segment rotation, tombstones, compaction, and group commit
as the classic latency-vs-throughput lever. This is the mechanism behind
SQLite's WAL mode, Kafka's log, and every LSM store.

The mental model: the disk is a tape recorder, not a whiteboard. You never
edit in place; you append facts to the end of a log and rebuild the current
state from the tape. Durability is the moment the tape actually reaches the
platter (fsync), not the moment you pressed record (write).

## Suggested reading order

Each milestone is one PR stacked on the previous one. Merge and read them
top-down, in order:

1. Append-only log format: length-prefixed records, CRC32, replay-on-startup
2. Crash simulation: torn writes, checksum recovery, the fsync benchmark
3. Segment rotation: why one infinite log fails
4. Tombstones and compaction: deleting from an append-only world
5. Group commit: one fsync for many writers
6. Snapshot checkpointing: fast startup without full replay
7. Self-review and known limitations

## The cost of fsync

`./gradlew benchmarkFsync` appends 5000 records with and without fsync.
Sample run on an Apple-silicon MacBook SSD:

| sync mode | total time | throughput |
|-----------|-----------:|-----------:|
| ALWAYS (fsync per append) | ~20 s | ~250 ops/s |
| NEVER (OS page cache) | ~13 ms | ~385,000 ops/s |

Three orders of magnitude. Every durable system lives somewhere on this
line; group commit (milestone 5) is the classic way to claw throughput
back without giving up the guarantee.

## Trade-offs table

| Decision | Chosen | Alternative | Why |
|----------|--------|-------------|-----|
| Record framing | CRC32 over lengths + payload | CRC over payload only | A torn length field must fail the checksum, not desynchronize the reader |
| Durability boundary | fsync before append returns | OS page cache flushing | A returned offset is a receipt; the benchmark shows what this costs |
| Torn tail policy | Truncate from first bad record | Skip and scan forward | Variable-length frames cannot resync past a tear; unacked data breaks no promise |
| Index | All keys in memory, offsets to disk | Values in memory too | Bitcask's bet: bounded memory per key, values of any size |

## Scope

Bitcask level, deliberately NOT RocksDB level: no LSM trees, no leveled
compaction, no bloom filters. Those appear only in "deliberately left out"
notes. Torn writes are simulated deterministically in tests by corrupting
fixture bytes, never by killing real processes.

## References

- [Bitcask paper (Riak)](https://riak.com/assets/bitcask-intro.pdf)
- [SQLite WAL mode](https://www.sqlite.org/wal.html)
- [PostgreSQL WAL internals](https://www.postgresql.org/docs/current/wal-intro.html)
- [build-your-own-x](https://github.com/codecrafters-io/build-your-own-x)
