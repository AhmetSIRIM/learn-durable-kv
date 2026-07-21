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
7. Self-review and known limitations ([docs/self-review.md](docs/self-review.md))

A seventh implementation milestone (shipping log records to a follower
over a socket, WAL as replication) was planned as a stretch goal and cut;
the self-review sketches the lesson it would have carried.

## Running it

```
./gradlew run                    # REPL on ./data (set/get/del/compact/checkpoint/quit)
./gradlew run --args=/some/dir   # REPL on another data dir
./gradlew test                   # the whole suite
./gradlew benchmarkFsync         # milestone 2 numbers on your machine
./gradlew benchmarkGroupCommit   # milestone 5 numbers on your machine
```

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

## What group commit buys

`./gradlew benchmarkGroupCommit`, 960 appends split across writer
threads, same machine:

| sync mode | writers | throughput | avg append latency | fsyncs |
|-----------|--------:|-----------:|-------------------:|-------:|
| ALWAYS | 1 | ~250 ops/s | 4.0 ms | 960 |
| ALWAYS | 16 | ~250 ops/s | 58.0 ms | 960 |
| GROUP | 1 | ~250 ops/s | 4.0 ms | 960 |
| GROUP | 16 | ~1,800 ops/s | 8.6 ms | 133 |

Read it row by row: fsync-per-append flatlines at the disk's flush rate
no matter how many writers pile up, and their latency explodes from
queueing. Group commit lets 16 writers share 133 fsyncs: 7x the
throughput, while per-append latency only doubles, because a batch can
never complete faster than the single disk flush it rides on. Batches
form purely from contention, which is why the 1-writer rows are
identical.

## Compaction strategies, in prose only

This repo compacts the simplest possible way: merge ALL sealed segments
into one, stop-the-world. Real engines choose between two families:

**Size-tiered** (Bitcask merge, Cassandra STCS, early LSM stores) waits
until several segments of similar size exist, then merges them into one
bigger segment. Cheap writes (each byte is rewritten only a few times),
but reads may have to consult many overlapping segments, and a merge
temporarily needs the disk space of both generations.

**Leveled** (LevelDB, RocksDB, Cassandra LCS) organizes data into levels
with non-overlapping key ranges within each level and merges small slices
continuously. Reads touch at most one segment per level and space
overhead stays small, but every byte gets rewritten roughly once per
level: write amplification is the bill.

The trade is write amplification (leveled pays) versus read fan-out and
space amplification (size-tiered pays). This repo needs neither: one
in-memory index over all keys means reads never fan out across segments,
which is exactly the pressure that pushes LSM designs toward leveling.
None of this is implemented here, and that is deliberate; Bitcask-level
scope caps the repo.

## Trade-offs table

| Decision | Chosen | Alternative | Why |
|----------|--------|-------------|-----|
| Record framing | CRC32 over type + lengths + payload | CRC over payload only | A torn length or type must fail the checksum, not change meaning |
| Durability boundary | fsync before append returns | OS page cache flushing | A returned offset is a receipt; the benchmark shows what this costs |
| Torn tail policy | Truncate from first bad record | Skip and scan forward | Variable-length frames cannot resync past a tear; unacked data breaks no promise |
| Index | All keys in memory, offsets to disk | Values in memory too | Bitcask's bet: bounded memory per key, values of any size |
| Delete | Tombstone record | In-place removal | Append-only files cannot remove bytes; a delete is a newer fact, not an edit |
| Compaction commit | Atomic rename of the merge output | Manifest/journal of file states | One rename is the whole commit point; crash recovery is two idempotent steps |
| Compaction scope | All sealed segments, stop-the-world | Partial/concurrent merges | Full-scope merges may erase tombstones outright; partial ones must retain them (see gc_grace) |
| Group commit | Leader flushes for the batch, no timer | commit_delay style timers | Batches form from natural contention; a lone writer never waits on a clock |
| Startup cost | Snapshot + tail replay | Full replay every start | Replay work is bounded by write rate since last checkpoint, not by history size |
| Snapshot failures | Every failure reads as null, full replay | Fail hard on corrupt snapshot | The snapshot is a cache; a broken cache is a miss, not an incident |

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
