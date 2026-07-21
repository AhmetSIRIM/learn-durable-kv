# Self-review and known limitations

A staff-engineer pass over this codebase: what is weak, what would get
refactored, and which edge cases are knowingly unhandled. Items are
ordered by how much they would matter in production, not by effort.

## Durability holes that remain

**No directory fsync, anywhere.** Creating a segment file, renaming the
compaction output, renaming a snapshot, deleting a snapshot: on some
filesystems none of these are durable until the PARENT DIRECTORY is
fsync'd. The nastiest consequence hides in `DurableKv.compact()`: the
snapshot delete could be undone by a crash (the directory entry
resurrects), leaving a stale snapshot whose watermark still validates
against the compacted segment layout. That is precisely the
wrong-reads scenario the delete-first ordering exists to prevent. The
fix is small (open the directory, force it after each metadata
operation) but platform-fiddly, which is why real engines wrap it in a
utility and test it per filesystem.

**macOS fsync does not flush the drive cache.** `FileChannel.force`
issues fsync(2); Apple documents that reaching the platter needs
fcntl(F_FULLFSYNC), which the JDK never issues. Every durability claim
in this repo is therefore "OS page cache flushed", one lie weaker than
advertised on Macs. SQLite exposes this as a separate pragma; a
production JVM store would need JNI/Panama to match it.

**Group commit close is unguarded.** Closing an `AppendOnlyLog` while a
leader is inside `force()` races the channel close against the flush.
Tests join all writers first, so it never fires there. A drain step in
`close()` (grab the lock, wait for `flushInFlight` to clear) is the
missing five lines.

## Robustness gaps

**Positive-but-absurd lengths pass the sanity check.** The codec
rejects negative lengths, but a corrupt-yet-positive 1.5 GB keyLength
allocates before the checksum can veto it. The check should compare
against a configured max record size; the CRC catches the corruption
either way, just potentially after an OOM.

**No cross-process lock on the data directory.** Two `DurableKv`
instances on the same dir interleave appends and corrupt the log.
Bitcask ships a lockfile for exactly this; one `FileLock` on a
sentinel file would do.

**`recordAt` trusts its position.** A caller handing it a non-boundary
offset gets a checksum exception at best, a garbage record at worst.
Positions only ever come from replay/append in this codebase, but the
API surface does not enforce that; an opaque `Position` type with a
non-public constructor would.

**Startup replay materializes a List.** `replay()` returns the full
history as a list, so startup memory spikes with history size even
though the point of milestone 6 was to bound startup COST. A
`Sequence`-based replay (with careful handle lifetime) is the honest
refactor.

## Design debt

- **String keys and values.** Real Bitcask is byte-oriented; String
  round-trips silently normalize invalid UTF-8, so binary payloads are
  unrepresentable. The codec already works in bytes internally, the
  API just refuses to admit it.
- **No format version header** in segments or snapshots. Milestone 4
  already broke compatibility once; a version byte costs nothing and
  the absence is felt immediately in any migration story.
- **`Int` segment ids** and `%06d` filenames overflow together at a
  million segments. Absurd here, embarrassing in production.
- **REPL loop is untestable by construction.** The parse function is
  covered, but the loop's wiring (OK/nil output contract) is not; an
  injectable in/out pair would make it a five-line test.

## Testing gaps

- Corruption tests flip hand-picked bytes; a property-based sweep
  (flip EVERY byte position in a fixture, assert recovery never
  resurrects unacknowledged data and never loses acknowledged data)
  would close the gap between examples and a proof sketch.
- The group-commit test asserts batching happened, but nothing pins
  the ORDERING guarantee under contention (offsets returned must be
  disjoint and monotonic per the file).
- Benchmarks are directional mains, not CI-guarded regressions.

## Deliberately cut scope

- **Milestone 7 (replication over a socket)** was the stretch goal and
  was cut per the plan's own rule; the WAL-shipping lesson remains
  untaught here. The one-paragraph version: the same log that makes
  crash recovery possible makes followers possible, ship the records
  and replay them elsewhere.
- **LSM machinery** (memtables, SSTables, bloom filters, leveled
  compaction): out of scope by design; the README contrasts the
  compaction families in prose.
- **Hint files, concurrent compaction, incremental snapshots**: each
  noted in its milestone's PR.

## What holds up well

The layering survived every milestone unchanged: codec under log under
segments under store, each testable alone, each milestone touching
mostly one layer. The three uses of the tmp-fsync-rename commit
pattern (compaction, snapshot write, and recovery's truncate) are the
repo's most transferable habit.
