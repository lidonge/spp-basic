# Compiled S++ scenarios: end-to-end performance (2026-12-06)

> **Hardware (applies to every number in this document):** 2× AMD EPYC 7571 (Zen 1, 2018, 2.2 GHz), 128 threads, 128 GB RAM, JDK 25, Linux 6.8; fully generated S++ (SPP+APP+compiler), no hand-written server code.

Placement:

- The benchmark JVM is pinned to NUMA node 6 (CPUs 48-55,112-119) and runs with `-Xms4g -Xmx4g -XX:+UseParallelGC`.
- The PostgreSQL container is pinned to node 7 (CPUs 56-63,120-127).
- Nodes 6-7 were reserved for the measurement window.
- Each individual run starts only when nodes 6-7 are below 8 % busy, sampled over 3 s.
- A run is repeated if nodes 6-7 are busy right after it. In the final set, 5 runs were discarded this way and repeated.
- GENAPP runs were gated before each run only.
- The remaining baseline is an unrelated resident process at about 0.2 cores.
- Every sample is kept in the raw log.

Databases:

- **H2 2.2.224**: in-memory, embedded in the same JVM, named database with `DB_CLOSE_DELAY=-1`.
- **PostgreSQL 16.14**: `postgres:16-alpine` in Docker, reached over loopback TCP. Settings: `shared_buffers=1GB`, `max_connections=300`, `fsync=on`, `full_page_writes=on`, `wal_sync_method=fdatasync`, WAL on local consumer NVMe.
  - Each PG table is labelled **synchronous_commit=on** or **synchronous_commit=off**.
  - The commit wait under `synchronous_commit=on` is a database durability setting, not an S++ requirement. S++ quantum durability is provided by in-memory multi-space replication, not by a per-transaction fsync.

## Workloads

These are the public COBOL/CICS demos, translated to S++. All of them are fully generated.

| Workload | Legacy program | What one call does |
|---|---|---|
| **billpay** | CardDemo COBIL00C | reads the account and card cross-reference; pays the full balance (quantum transfer: journal + positions); writes the transaction record |
| **posting** | CardDemo CBTRN02C | validates the card, account, limits and expiry; posts the amount (quantum); updates the category balance; writes the transaction |
| **acctupd** | CardDemo COACTUPC | locks the account and customer rows; compares the old, new and current images; rewrites both rows |
| **txnadd** | CardDemo COTRN02C (confirm path) | field, format and date validation, routing, result message. The captured case does no DB I/O, so it measures the pure scenario-runtime cost |
| **gaadd / gainq** | GENAPP LGAPOL01 / LGIPOL01 | policy add / inquire. GENAPP storage is still the migration adapter (in-memory), so these numbers isolate the scenario runtime; no PG run |

Variants:

- **floor**: hand-written plain Java (JDBC + HikariCP) doing the same reads and writes in one transaction per call. It uses the same DDL (`floor_*` tables) and the same transfer arithmetic. It is the raw lower bound for that I/O.
  - For txnadd and GENAPP, the floor is the bare validation logic in memory, at about 0.1 µs.
- **before**: Basic `main` b7dae28; generator and runtime as merged.
- **after**: branch `perf/compiled-scenarios` at b90bb82. The commits are listed below; the same commits are rebased onto 5eb57a3 as `perf/compiled-scenarios-rebased`.

The `.spp`/`.app`/`.phy` inputs are identical across variants and were not modified; only the generator and runtime differ.

Correctness gates:

- Every run first replays the captured difftest request through the generated code and checks the output against the captured legacy response (`VERIFY … match`).
- The difftests were rerun after every optimisation and after regeneration: COBIL00C 80/0, COTRN02C 112/0, COACTUPC 142/0, CBTRN02C 76/0, LGAPOL01 29/0, LGIPOL01 28/0, LGACUS01 32/0, LGICUS01 77/0, LGUPOL01 28/0.
- The results are identical before and after.

Method:

- Closed loop with N callers (1 / 4 / 16 / 64), each issuing calls back to back.
- 8 s global warm-up, then for each caller count 3 s warm-up and 8 s measured.
- Throughput = Σ ops / measured time.
- Latency comes from a per-thread ring of up to 1 M samples (p50 / p99 / p99.9).
- In CardDemo, each caller owns 16 accounts and alternates between two images, so the measurement is not dominated by contention on a single row.

## Root causes (async-profiler 4.2, cpu, 200 µs interval) and fixes

All fixes are in the generator or the runtime (the APP/PHY platform layer), one focused commit each.

| Commit (rebased) | Fix | Cause removed |
|---|---|---|
| 7719b9c | Textual identities bound to integral APP key columns as numbers | PG rejected `integer = varchar` in the row lock (correctness; needed for any PG run) |
| 1e805d5, f91007f | HikariCP pool for URL-named PHY JDBC resources. PHY `connectionPool` (default true) / `connectionPoolMaxSize` (default 32, `-Dspp.jdbc.pool.maxSize`). A data source constructed directly stays unpooled | One physical connection per transaction: TCP + auth on PG; at 64 callers PG ran out of connections |
| 2a43846 | No saga `DONE` row for readonly scenarios (template) | An extra write transaction on its own connection for every readonly call |
| c596c0d | Per-class traversal plans in `CurrentObjectContext` (ClassValue) | `getMethods()` + `setAccessible` per object per call |
| d09b249 | Quantum endpoint identity resolved once per execution | Re-resolved 2–3× per attribute |
| 9fe124e | APP row rewrite = `UPDATE`, then `INSERT` only if absent | `DELETE` + `INSERT` for every rewrite |
| 57fc553, 3e2d919 | Role-binding plans, class facts, scalar-getter skip, and precomputed role paths in `GeneratedRoleIdentityContextBinder` | About 30 % of acctupd CPU: streams, `getSimpleName`, and reflective reads of every scalar getter |
| 3152b46 | Skip the empty quantum journal batch | H2 builds an `SQLException` for an empty `executeBatch` |

Remaining profile (acctupd, H2, after):

- role binding: ~15 %
- H2 statement parsing: ~9 % (`QUERY_CACHE_SIZE` is a PHY URL setting)
- participant snapshot copy through Jackson: ~4 %
- the row reads and writes themselves

These are the next candidates.

## Summary

*2× AMD EPYC 7571 (Zen 1, 2018, 2.2 GHz), 128 threads, 128 GB RAM, JDK 25, Linux 6.8; fully generated S++ (SPP+APP+compiler), no hand-written server code. Databases: H2 2.2.224 in-memory; PostgreSQL 16.14 with fsync=on, run once with synchronous_commit=on and once with synchronous_commit=off (both labelled).*

How to read the table:

- p50 is at 1 caller; throughput is at 16 callers.
- "mem" means the floor is in-memory logic only (no DB I/O), so no ratio is given.
- "floor ÷ after" is how many times the hand-written raw floor out-runs the generated code; 1.0× means parity.

| workload | DB | p50 @1 floor | p50 @1 before | p50 @1 after | ops/s @16 floor | ops/s @16 before | ops/s @16 after | after ÷ before @16 | floor ÷ after @16 |
|---|---|---|---|---|---|---|---|---|---|
| billpay | H2 | 52 µs | 536 µs | 255 µs | 25,532 | 11,633 | 26,834 | ×2.3 | 1.0× |
| billpay | PG16 sync_commit=on | 4.7 ms | 92.2 ms | 7.3 ms | 1,505 | 198 | 1,619 | ×8.2 | 0.9× |
| billpay | PG16 sync_commit=off | 1.6 ms | 77.5 ms | 3.3 ms | 8,202 | 198 | 4,264 | ×21.5 | 1.9× |
| posting | H2 | 133 µs | 1.3 ms | 578 µs | 6,403 | 4,110 | 7,479 | ×1.8 | 0.9× |
| posting | PG16 sync_commit=on | 7.8 ms | 73.1 ms | 13.7 ms | 1,439 | 212 | 948 | ×4.5 | 1.5× |
| posting | PG16 sync_commit=off | 3.9 ms | 63.2 ms | 10.0 ms | 3,348 | 210 | 1,417 | ×6.7 | 2.4× |
| acctupd | H2 | 41 µs | 2.5 ms | 1.1 ms | 62,416 | 2,235 | 8,087 | ×3.6 | 7.7× |
| acctupd | PG16 sync_commit=on | 5.0 ms | 108.1 ms | 12.9 ms | 2,244 | 158 | 1,075 | ×6.8 | 2.1× |
| acctupd | PG16 sync_commit=off | 1.6 ms | 80.7 ms | 8.0 ms | 7,890 | 194 | 1,918 | ×9.9 | 4.1× |
| txnadd | H2 | mem | 198 µs | 46 µs | mem | 22,354 | 65,514 | ×2.9 | — |
| txnadd | PG16 sync_commit=on | mem | 78.1 ms | 45 µs | mem | 211 | 73,601 | ×348.8 | — |
| txnadd | PG16 sync_commit=off | mem | 60.9 ms | 42 µs | mem | 251 | 115,054 | ×458.4 | — |
| gaadd | H2 | mem | 158 µs | 17 µs | mem | 18,453 | 187,087 | ×10.1 | — |
| gainq | H2 | mem | 82 µs | 7.6 µs | mem | 37,598 | 383,406 | ×10.2 | — |

Notes:

- **PG before**: the old runtime opened a new physical PG connection for every transaction, plus a separate one for the saga `DONE` row. That cost about 60–100 ms per call, whatever the `synchronous_commit` setting. At 64 callers it exhausted connections, which shows up as the errors in the detailed tables.
- **txnadd and GENAPP inquire on PG after**: these are readonly scenarios, so they no longer touch the DB at all.
- **acctupd on H2**: the remaining gap to the floor is CPU in the runtime (see the remaining profile above). On PG the I/O dominates and the gap shrinks to 2–4×.
- **posting, PG synchronous_commit=off, after**: the first run gave p50 35 ms at 1 caller and 56 ms at 4 callers. It was rerun twice in a reserved slot with CPU and disk gates (`iostat -x`, `pidstat -d`): 10.0 ms and 10.5 ms at 1 caller, 9.7 ms and 10.0 ms at 4 callers, with nodes 6-7 below 6 % busy.
  - The first result did not reproduce. The table uses the gated rerun.
  - The CPU gate for the original run was clean; the disk was not sampled then.
  - During the reruns, another agent's test JVM was writing 67–87 MB/s to the same NVMe, so the slow first run is attributed to shared-disk interference that was not recorded at the time; the cause cannot be confirmed.
- **billpay, PG synchronous_commit=on, after**: the first run reported 1 harness error. A benchmark operation reused the position id of the captured difftest case (`00000000001/1`) that the VERIFY step had already settled. The harness sequence now starts at 1 000 000; the cell was rerun with 0 errors and the table uses that rerun.
- **Latency samples for PG before**: at roughly 10 ops/s, a single-caller PG before run has only about 128 samples in 8 s, so its p99.9 is essentially the maximum.

## Detailed results

*Every table: 2× AMD EPYC 7571 (Zen 1, 2018, 2.2 GHz), 128 threads, 128 GB RAM, JDK 25, Linux 6.8; fully generated S++ (SPP+APP+compiler), no hand-written server code. JVM on node 6, PG on node 7. PG: PostgreSQL 16.14 (Docker, loopback), shared_buffers=1GB, max_connections=300, fsync=on, full_page_writes=on, wal_sync_method=fdatasync; synchronous_commit as labelled in each heading.*

#### billpay — H2 2.2.224 in-memory

| callers | variant | ops/s | p50 | p99 | p99.9 | errors |
|---|---|---|---|---|---|---|
| 1 | floor | 17,883 | 52 µs | 92 µs | 140 µs | 0 |
| 1 | before | 1,835 | 536 µs | 779 µs | 1.56 ms | 0 |
| 1 | after | 3,787 | 255 µs | 401 µs | 610 µs | 0 |
| 4 | floor | 34,861 | 101 µs | 186 µs | 2.21 ms | 0 |
| 4 | before | 6,179 | 611 µs | 980 µs | 9.53 ms | 0 |
| 4 | after | 12,920 | 296 µs | 423 µs | 857 µs | 0 |
| 16 | floor | 25,532 | 201 µs | 6.66 ms | 17.22 ms | 0 |
| 16 | before | 11,633 | 1.09 ms | 5.65 ms | 12.85 ms | 0 |
| 16 | after | 26,834 | 454 µs | 4.67 ms | 12.59 ms | 0 |
| 64 | floor | 29,359 | 160 µs | 29.33 ms | 71.42 ms | 0 |
| 64 | before | 12,421 | 1.27 ms | 58.31 ms | 100.97 ms | 0 |
| 64 | after | 23,328 | 1.62 ms | 14.58 ms | 25.72 ms | 0 |

Ratios (callers: floor÷generated throughput before → after; generated speed-up): 1: 9.7× → 4.7×, ×2.1; 4: 5.6× → 2.7×, ×2.1; 16: 2.2× → 1.0×, ×2.3; 64: 2.4× → 1.3×, ×1.9

#### billpay — PostgreSQL 16.14, synchronous_commit=on, fsync=on

| callers | variant | ops/s | p50 | p99 | p99.9 | errors |
|---|---|---|---|---|---|---|
| 1 | floor | 197 | 4.72 ms | 12.19 ms | 14.81 ms | 0 |
| 1 | before | 10 | 92.15 ms | 173.88 ms | 875.13 ms | 0 |
| 1 | after | 130 | 7.29 ms | 15.20 ms | 22.91 ms | 0 |
| 4 | floor | 652 | 5.44 ms | 13.72 ms | 28.03 ms | 0 |
| 4 | before | 43 | 87.65 ms | 155.71 ms | 749.00 ms | 0 |
| 4 | after | 441 | 8.52 ms | 17.71 ms | 27.79 ms | 0 |
| 16 | floor | 1,505 | 9.98 ms | 20.24 ms | 30.94 ms | 0 |
| 16 | before | 198 | 79.45 ms | 107.95 ms | 119.17 ms | 0 |
| 16 | after | 1,619 | 9.18 ms | 19.98 ms | 40.67 ms | 0 |
| 64 | floor | 2,877 | 11.81 ms | 227.75 ms | 427.99 ms | 0 |
| 64 | before | 231 | 270.20 ms | 419.02 ms | 467.67 ms | 64 |
| 64 | after | 2,854 | 17.17 ms | 89.02 ms | 157.20 ms | 0 |

Ratios (callers: floor÷generated throughput before → after; generated speed-up): 1: 19.7× → 1.5×, ×13.0; 4: 15.2× → 1.5×, ×10.3; 16: 7.6× → 0.9×, ×8.2; 64: 12.5× → 1.0×, ×12.4

#### billpay — PostgreSQL 16.14, synchronous_commit=off, fsync=on

| callers | variant | ops/s | p50 | p99 | p99.9 | errors |
|---|---|---|---|---|---|---|
| 1 | floor | 589 | 1.64 ms | 2.59 ms | 4.38 ms | 0 |
| 1 | before | 13 | 77.50 ms | 95.51 ms | 143.44 ms | 0 |
| 1 | after | 300 | 3.27 ms | 5.17 ms | 7.36 ms | 0 |
| 4 | floor | 2,759 | 1.42 ms | 1.95 ms | 2.54 ms | 0 |
| 4 | before | 63 | 63.39 ms | 83.54 ms | 92.51 ms | 0 |
| 4 | after | 1,274 | 3.10 ms | 4.63 ms | 7.54 ms | 0 |
| 16 | floor | 8,202 | 1.91 ms | 2.65 ms | 4.09 ms | 0 |
| 16 | before | 198 | 77.54 ms | 151.24 ms | 203.28 ms | 0 |
| 16 | after | 4,264 | 3.65 ms | 5.89 ms | 28.81 ms | 0 |
| 64 | floor | 8,157 | 2.59 ms | 109.92 ms | 241.89 ms | 0 |
| 64 | before | 233 | 266.38 ms | 374.05 ms | 406.78 ms | 64 |
| 64 | after | 4,699 | 11.85 ms | 35.90 ms | 100.71 ms | 0 |

Ratios (callers: floor÷generated throughput before → after; generated speed-up): 1: 45.3× → 2.0×, ×23.1; 4: 43.8× → 2.2×, ×20.2; 16: 41.4× → 1.9×, ×21.5; 64: 35.0× → 1.7×, ×20.2

#### posting — H2 2.2.224 in-memory

| callers | variant | ops/s | p50 | p99 | p99.9 | errors |
|---|---|---|---|---|---|---|
| 1 | floor | 6,998 | 133 µs | 204 µs | 412 µs | 0 |
| 1 | before | 726 | 1.26 ms | 2.29 ms | 8.85 ms | 0 |
| 1 | after | 1,581 | 578 µs | 948 µs | 1.12 ms | 0 |
| 4 | floor | 11,217 | 260 µs | 2.61 ms | 5.05 ms | 0 |
| 4 | before | 2,584 | 1.48 ms | 2.52 ms | 9.18 ms | 0 |
| 4 | after | 4,897 | 754 µs | 1.90 ms | 12.22 ms | 0 |
| 16 | floor | 6,403 | 782 µs | 17.42 ms | 45.58 ms | 0 |
| 16 | before | 4,110 | 3.32 ms | 11.79 ms | 19.04 ms | 0 |
| 16 | after | 7,479 | 1.29 ms | 11.78 ms | 20.95 ms | 0 |
| 64 | floor | 6,650 | 2.43 ms | 155.08 ms | 1118.01 ms | 0 |
| 64 | before | 3,656 | 12.63 ms | 73.74 ms | 144.70 ms | 0 |
| 64 | after | 7,150 | 7.29 ms | 31.23 ms | 109.61 ms | 0 |

Ratios (callers: floor÷generated throughput before → after; generated speed-up): 1: 9.6× → 4.4×, ×2.2; 4: 4.3× → 2.3×, ×1.9; 16: 1.6× → 0.9×, ×1.8; 64: 1.8× → 0.9×, ×2.0

#### posting — PostgreSQL 16.14, synchronous_commit=on, fsync=on

| callers | variant | ops/s | p50 | p99 | p99.9 | errors |
|---|---|---|---|---|---|---|
| 1 | floor | 122 | 7.81 ms | 14.95 ms | 17.49 ms | 0 |
| 1 | before | 14 | 73.10 ms | 94.77 ms | 103.70 ms | 0 |
| 1 | after | 72 | 13.68 ms | 20.94 ms | 26.22 ms | 0 |
| 4 | floor | 367 | 9.70 ms | 20.42 ms | 106.90 ms | 0 |
| 4 | before | 61 | 64.94 ms | 89.17 ms | 104.87 ms | 0 |
| 4 | after | 250 | 15.78 ms | 27.27 ms | 40.18 ms | 0 |
| 16 | floor | 1,439 | 9.88 ms | 23.12 ms | 91.71 ms | 0 |
| 16 | before | 212 | 73.65 ms | 117.30 ms | 144.94 ms | 0 |
| 16 | after | 948 | 16.33 ms | 29.59 ms | 69.18 ms | 0 |
| 64 | floor | 2,447 | 12.36 ms | 250.02 ms | 437.73 ms | 0 |
| 64 | before | 269 | 226.35 ms | 418.02 ms | 479.76 ms | 0 |
| 64 | after | 1,448 | 40.97 ms | 146.73 ms | 246.85 ms | 0 |

Ratios (callers: floor÷generated throughput before → after; generated speed-up): 1: 8.7× → 1.7×, ×5.1; 4: 6.0× → 1.5×, ×4.1; 16: 6.8× → 1.5×, ×4.5; 64: 9.1× → 1.7×, ×5.4

#### posting — PostgreSQL 16.14, synchronous_commit=off, fsync=on

| callers | variant | ops/s | p50 | p99 | p99.9 | errors |
|---|---|---|---|---|---|---|
| 1 | floor | 242 | 3.88 ms | 6.21 ms | 7.36 ms | 0 |
| 1 | before | 16 | 63.24 ms | 83.30 ms | 83.45 ms | 0 |
| 1 | after | 98 | 10.00 ms | 14.24 ms | 34.39 ms | 0 |
| 4 | floor | 1,075 | 3.61 ms | 5.88 ms | 7.48 ms | 0 |
| 4 | before | 67 | 58.54 ms | 86.47 ms | 94.53 ms | 0 |
| 4 | after | 406 | 9.73 ms | 14.13 ms | 33.78 ms | 0 |
| 16 | floor | 3,348 | 4.67 ms | 7.49 ms | 20.03 ms | 0 |
| 16 | before | 210 | 70.02 ms | 145.90 ms | 206.77 ms | 0 |
| 16 | after | 1,417 | 11.23 ms | 15.00 ms | 46.77 ms | 0 |
| 64 | floor | 3,597 | 6.84 ms | 176.89 ms | 351.79 ms | 0 |
| 64 | before | 298 | 214.24 ms | 285.26 ms | 329.12 ms | 0 |
| 64 | after | 1,526 | 38.76 ms | 113.34 ms | 135.24 ms | 0 |

Ratios (callers: floor÷generated throughput before → after; generated speed-up): 1: 15.1× → 2.5×, ×6.1; 4: 16.0× → 2.6×, ×6.1; 16: 15.9× → 2.4×, ×6.7; 64: 12.1× → 2.4×, ×5.1

#### acctupd — H2 2.2.224 in-memory

| callers | variant | ops/s | p50 | p99 | p99.9 | errors |
|---|---|---|---|---|---|---|
| 1 | floor | 24,472 | 41 µs | 66 µs | 110 µs | 0 |
| 1 | before | 350 | 2.53 ms | 5.48 ms | 19.94 ms | 0 |
| 1 | after | 953 | 1.06 ms | 1.45 ms | 2.27 ms | 0 |
| 4 | floor | 54,771 | 69 µs | 111 µs | 148 µs | 0 |
| 4 | before | 1,436 | 2.51 ms | 6.05 ms | 9.26 ms | 0 |
| 4 | after | 3,283 | 1.15 ms | 2.06 ms | 5.52 ms | 0 |
| 16 | floor | 62,416 | 108 µs | 4.32 ms | 8.52 ms | 0 |
| 16 | before | 2,235 | 5.75 ms | 25.17 ms | 51.12 ms | 0 |
| 16 | after | 8,087 | 1.85 ms | 6.18 ms | 11.36 ms | 0 |
| 64 | floor | 69,621 | 129 µs | 12.63 ms | 25.55 ms | 0 |
| 64 | before | 2,410 | 15.61 ms | 139.88 ms | 208.15 ms | 0 |
| 64 | after | 7,173 | 6.50 ms | 41.78 ms | 69.84 ms | 0 |

Ratios (callers: floor÷generated throughput before → after; generated speed-up): 1: 69.9× → 25.7×, ×2.7; 4: 38.1× → 16.7×, ×2.3; 16: 27.9× → 7.7×, ×3.6; 64: 28.9× → 9.7×, ×3.0

#### acctupd — PostgreSQL 16.14, synchronous_commit=on, fsync=on

| callers | variant | ops/s | p50 | p99 | p99.9 | errors |
|---|---|---|---|---|---|---|
| 1 | floor | 159 | 5.02 ms | 14.38 ms | 33.89 ms | 0 |
| 1 | before | 9 | 108.14 ms | 140.71 ms | 176.35 ms | 0 |
| 1 | after | 76 | 12.91 ms | 23.17 ms | 36.54 ms | 0 |
| 4 | floor | 474 | 7.61 ms | 18.66 ms | 29.17 ms | 0 |
| 4 | before | 35 | 110.24 ms | 199.27 ms | 230.96 ms | 0 |
| 4 | after | 289 | 13.41 ms | 24.59 ms | 33.84 ms | 0 |
| 16 | floor | 2,244 | 5.89 ms | 16.51 ms | 34.82 ms | 0 |
| 16 | before | 158 | 100.08 ms | 135.28 ms | 146.03 ms | 0 |
| 16 | after | 1,075 | 14.07 ms | 25.84 ms | 130.72 ms | 0 |
| 64 | floor | 4,127 | 7.81 ms | 214.21 ms | 436.99 ms | 0 |
| 64 | before | 203 | 313.78 ms | 399.89 ms | 429.17 ms | 64 |
| 64 | after | 1,405 | 35.69 ms | 162.83 ms | 329.17 ms | 0 |

Ratios (callers: floor÷generated throughput before → after; generated speed-up): 1: 17.7× → 2.1×, ×8.4; 4: 13.5× → 1.6×, ×8.3; 16: 14.2× → 2.1×, ×6.8; 64: 20.3× → 2.9×, ×6.9

#### acctupd — PostgreSQL 16.14, synchronous_commit=off, fsync=on

| callers | variant | ops/s | p50 | p99 | p99.9 | errors |
|---|---|---|---|---|---|---|
| 1 | floor | 575 | 1.62 ms | 2.46 ms | 2.86 ms | 0 |
| 1 | before | 12 | 80.73 ms | 118.55 ms | 119.18 ms | 0 |
| 1 | after | 122 | 7.97 ms | 11.55 ms | 28.36 ms | 0 |
| 4 | floor | 2,614 | 1.50 ms | 2.26 ms | 2.60 ms | 0 |
| 4 | before | 57 | 67.74 ms | 99.47 ms | 147.23 ms | 0 |
| 4 | after | 541 | 7.22 ms | 10.75 ms | 25.80 ms | 0 |
| 16 | floor | 7,890 | 2.02 ms | 2.60 ms | 3.12 ms | 0 |
| 16 | before | 194 | 81.72 ms | 115.57 ms | 127.13 ms | 0 |
| 16 | after | 1,918 | 8.31 ms | 11.28 ms | 39.38 ms | 0 |
| 64 | floor | 7,988 | 2.59 ms | 139.97 ms | 393.76 ms | 0 |
| 64 | before | 206 | 308.45 ms | 391.82 ms | 437.35 ms | 64 |
| 64 | after | 2,617 | 22.74 ms | 54.37 ms | 143.56 ms | 0 |

Ratios (callers: floor÷generated throughput before → after; generated speed-up): 1: 47.9× → 4.7×, ×10.2; 4: 45.9× → 4.8×, ×9.5; 16: 40.7× → 4.1×, ×9.9; 64: 38.8× → 3.1×, ×12.7

#### txnadd — H2 2.2.224 in-memory

| callers | variant | ops/s | p50 | p99 | p99.9 | errors |
|---|---|---|---|---|---|---|
| 1 | before | 4,799 | 198 µs | 356 µs | 578 µs | 0 |
| 1 | after | 20,006 | 46 µs | 103 µs | 166 µs | 0 |
| 4 | before | 14,168 | 265 µs | 446 µs | 716 µs | 0 |
| 4 | after | 45,160 | 85 µs | 180 µs | 344 µs | 0 |
| 16 | before | 22,354 | 412 µs | 6.74 ms | 16.89 ms | 0 |
| 16 | after | 65,514 | 188 µs | 1.36 ms | 2.94 ms | 0 |
| 64 | before | 19,407 | 510 µs | 27.89 ms | 61.69 ms | 0 |
| 64 | after | 53,816 | 188 µs | 24.73 ms | 40.51 ms | 0 |

The floor is in-memory validation (about 0.1 µs), with no DB I/O; the generated numbers are the scenario-runtime cost.

Ratios (callers: floor÷generated throughput before → after; generated speed-up): 1: gen speed-up ×4.2; 4: gen speed-up ×3.2; 16: gen speed-up ×2.9; 64: gen speed-up ×2.8

#### txnadd — PostgreSQL 16.14, synchronous_commit=on, fsync=on

| callers | variant | ops/s | p50 | p99 | p99.9 | errors |
|---|---|---|---|---|---|---|
| 1 | before | 13 | 78.06 ms | 96.90 ms | 99.87 ms | 0 |
| 1 | after | 20,246 | 45 µs | 111 µs | 188 µs | 0 |
| 4 | before | 63 | 63.34 ms | 84.52 ms | 91.81 ms | 0 |
| 4 | after | 54,501 | 65 µs | 196 µs | 342 µs | 0 |
| 16 | before | 211 | 74.38 ms | 107.55 ms | 121.27 ms | 0 |
| 16 | after | 73,601 | 170 µs | 753 µs | 1.41 ms | 0 |
| 64 | before | 266 | 235.78 ms | 326.80 ms | 355.29 ms | 64 |
| 64 | after | 76,770 | 128 µs | 27.32 ms | 45.40 ms | 0 |

The floor is in-memory validation (about 0.1 µs), with no DB I/O; the generated numbers are the scenario-runtime cost.

Ratios (callers: floor÷generated throughput before → after; generated speed-up): 1: gen speed-up ×1557.4; 4: gen speed-up ×865.1; 16: gen speed-up ×348.8; 64: gen speed-up ×288.6

#### txnadd — PostgreSQL 16.14, synchronous_commit=off, fsync=on

| callers | variant | ops/s | p50 | p99 | p99.9 | errors |
|---|---|---|---|---|---|---|
| 1 | before | 17 | 60.89 ms | 72.89 ms | 77.90 ms | 5 |
| 1 | after | 22,277 | 42 µs | 90 µs | 148 µs | 0 |
| 4 | before | 90 | 43.42 ms | 63.64 ms | 77.24 ms | 5 |
| 4 | after | 64,163 | 60 µs | 101 µs | 304 µs | 0 |
| 16 | before | 251 | 58.87 ms | 100.47 ms | 138.84 ms | 5 |
| 16 | after | 115,054 | 129 µs | 526 µs | 796 µs | 0 |
| 64 | before | 290 | 222.40 ms | 252.36 ms | 260.39 ms | 69 |
| 64 | after | 97,286 | 114 µs | 22.95 ms | 35.23 ms | 0 |

The floor is in-memory validation (about 0.1 µs), with no DB I/O; the generated numbers are the scenario-runtime cost.

Ratios (callers: floor÷generated throughput before → after; generated speed-up): 1: gen speed-up ×1310.4; 4: gen speed-up ×712.9; 16: gen speed-up ×458.4; 64: gen speed-up ×335.5

#### gaadd — H2 2.2.224 in-memory

| callers | variant | ops/s | p50 | p99 | p99.9 | errors |
|---|---|---|---|---|---|---|
| 1 | before | 5,917 | 158 µs | 231 µs | 294 µs | 0 |
| 1 | after | 52,527 | 17 µs | 38 µs | 195 µs | 0 |
| 4 | before | 14,811 | 254 µs | 429 µs | 559 µs | 0 |
| 4 | after | 141,303 | 25 µs | 49 µs | 436 µs | 0 |
| 16 | before | 18,453 | 388 µs | 7.03 ms | 23.62 ms | 0 |
| 16 | after | 187,087 | 54 µs | 519 µs | 1.23 ms | 0 |
| 64 | before | 17,074 | 456 µs | 31.15 ms | 64.85 ms | 0 |
| 64 | after | 142,259 | 40 µs | 11.20 ms | 19.87 ms | 0 |

The floor is in-memory validation (about 0.1 µs), with no DB I/O; the generated numbers are the scenario-runtime cost.

Ratios (callers: floor÷generated throughput before → after; generated speed-up): 1: gen speed-up ×8.9; 4: gen speed-up ×9.5; 16: gen speed-up ×10.1; 64: gen speed-up ×8.3

#### gainq — H2 2.2.224 in-memory

| callers | variant | ops/s | p50 | p99 | p99.9 | errors |
|---|---|---|---|---|---|---|
| 1 | before | 11,336 | 82 µs | 150 µs | 202 µs | 0 |
| 1 | after | 122,896 | 7.6 µs | 16 µs | 30 µs | 0 |
| 4 | before | 29,666 | 125 µs | 250 µs | 401 µs | 0 |
| 4 | after | 298,828 | 12 µs | 28 µs | 413 µs | 0 |
| 16 | before | 37,598 | 181 µs | 4.59 ms | 18.94 ms | 0 |
| 16 | after | 383,406 | 23 µs | 294 µs | 1.17 ms | 0 |
| 64 | before | 34,269 | 207 µs | 21.76 ms | 52.69 ms | 0 |
| 64 | after | 293,072 | 18 µs | 7.28 ms | 15.32 ms | 0 |

The floor is in-memory validation (about 0.1 µs), with no DB I/O; the generated numbers are the scenario-runtime cost.

Ratios (callers: floor÷generated throughput before → after; generated speed-up): 1: gen speed-up ×10.8; 4: gen speed-up ×10.1; 16: gen speed-up ×10.2; 64: gen speed-up ×8.6


## Reproduce

The harness is in `scripts/perf/compiled-scenarios/`:

- `CdBench.java`: CardDemo driver (gen / floor), VERIFY, latency rings.
- `Floor.java`: hand-written JDBC floor.
- `GenericBench.java`: GENAPP driver.
- `run.sh`, `matrix.sh`, `idle.sh`, `busy.py`, `diskgate.sh`, `fin.sh`: drivers and gates.

```bash
# 1. CardDemo and GENAPP sample repos (public). Generate with the CLI under test, then run the difftests
export BASIC_CLI_JAR=$PWD/sdk-tools/basic-cli/target/spp-basic-cli-1.0-SNAPSHOT.jar
(cd carddemo && bash tools/build-spp.sh && for p in COBIL00C COTRN02C COACTUPC CBTRN02C; do python3 tools/difftest.py $p /tmp/$p.json; done)
(cd genapp && bash tools/build-spp.sh && for p in LGAPOL01 LGIPOL01 LGACUS01 LGICUS01 LGUPOL01; do python3 tools/difftest.py --program $p --output /tmp/$p.json; done)
# 2. PostgreSQL 16 (for the PG runs, the CardDemo PHY localJdbc datasourceUrl points here)
docker run -d --name perfcs-pg16 --cpuset-cpus 56-63,120-127 -p 127.0.0.1:55432:5432 \
  -e POSTGRES_USER=perfcs -e POSTGRES_PASSWORD=perfcs -e POSTGRES_DB=carddemo postgres:16-alpine \
  -c max_connections=300 -c shared_buffers=1GB
docker exec perfcs-pg16 psql -U perfcs -d carddemo -c "alter system set synchronous_commit=off" -c "select pg_reload_conf()"   # for the 'off' rows
# 3. Compile the harness against a generated tree and run one cell
scripts/perf/compiled-scenarios/build.sh <carddemo>/.pilot-scratch/generated
CLIJAR=<cli jar> scripts/perf/compiled-scenarios/run.sh <generated dir> billpay gen h2 -Dthreads=1,4,16,64 -Dsecs=8 -Dwarm=3 -Dglobalwarm=8
# 4. The full gated matrix (floor / before / after x H2 / PG on / PG off, plus GENAPP)
scripts/perf/compiled-scenarios/fin.sh
```

Paths in the scripts follow the measurement host layout (`~/sppj/perfcs/...`); adjust them to your checkout.

The raw results, with every gate sample (busy %, load, iostat), are in `compiled-scenarios-2026-12-06-raw/`, filtered to result and gate lines:

- `final.txt`: the matrix
- `rerun-pgon-after.txt`: the billpay rerun
- `cell-rerun.txt`: the posting/PG-off rerun, with disk gates

Profiles:

- Pass `-Dprofstart="<asprof> -d 10 -e cpu -i 200us -o collapsed -f out.txt PID"` to `run.sh`. It starts async-profiler 4.2 after the global warm-up.
- `prof.py` summarises self and inclusive frames.

## Not measured

- **OPEX wallet/profile (opex2spp b42615f, Basic-executed path).** The wallet REST target harness (`target-adapter/WalletRestTargetTest`) registers an in-process QService `SequencerCluster` (`OqeClusters.register`) before `GeneratedApplicationDeployment.install(runtime, "opexApp")`. It also needs the pinned upstream oracle and the full qservice `spp-oqe` build (`run-wallet-rest.sh`). A Basic-only load harness for it did not fit the time box. Left for a follow-up.
- **XBOD deposit/lending.** Only the cobol2java difftest harness exists (per-program oracle comparison); there is no runnable load harness with a PHY/APP deployment. Not measured.
