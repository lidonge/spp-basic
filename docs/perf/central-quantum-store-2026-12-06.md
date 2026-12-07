# Central quantum store: estimate, floor, standard and pro editions, generated path (2026-12-06)

**Hardware for every number in this document:**
- 2× AMD EPYC 7571 (Zen 1, 2018, 2.2 GHz), 128 threads, 128 GB RAM, JDK 25, Linux 6.8.
- Generated rows are fully generated S++ (SPP+APP+compiler), with no hand-written server code.

**Databases:**
- **H2** 2.2.224, in-memory (`jdbc:h2:mem:…;DB_CLOSE_DELAY=-1`), running in the caller's JVM.
- **PostgreSQL 16.14** (docker `postgres:16-alpine`, bridge network).
  - Fixed settings: `fsync=on`, `commit_delay=0`, `wal_sync_method=fdatasync`, `shared_buffers=2GB`.
  - Every figure is labelled with its durability setting:
    - **default** is `synchronous_commit=on`, PostgreSQL's out-of-the-box setting.
    - **relaxed** is `synchronous_commit=off`.
  - Durability in S++: quantum state is made durable by in-memory multi-space replication. S++ does not require a WAL
    flush per transaction; that is a database setting. Both settings are shown so readers who keep the database
    default know what to expect.

**Status of the numbers.** Every table is labelled **dev** or **final**.
- **Dev** runs were made on a shared machine, with load average 25–75 from unrelated jobs.
  - The client was pinned to NUMA node 4 (`taskset -c 32-39,96-103`) and the remote server to node 5 (`40-47`).
  - Every block of results records its `uptime`.
- **Final** runs are serialised on a quiet machine (load < 10).
  - The load is recorded for each window.
  - A window that ran under contention is discarded and run again.

## 1. The model

Settlement is a technical service. In centralized mode there is **one** quantum store for all domains, so a
cross-domain transfer is local to that store. There are two editions:

| Edition | Where | What it is |
|---|---|---|
| standard (open) | Basic: `JournalQuantumSettlement` over `JdbcQuantumJournalStore` | Settles inside the caller's JDBC transaction.<br>Locks the positions, does one idempotency lookup, writes one journal batch, then one conditional `UPDATE` per position.<br>Pooled connections. |
| pro (closed) | private `spp-central-store-pro`: `GroupCommitQuantumSettlement` | One committer thread with in-memory authoritative balances.<br>Group commit across transactions, up to 512 commands per database transaction.<br>In-batch netting.<br>Array writes on PostgreSQL (`unnest`).<br>Same tables and journal layout as the standard store. |

Both editions implement the same `QuantumSettlementService` SPI. `EditionParityTest` in the pro repository checks
that both give the same answers and balances over 3000 random commands. The commands include retries, payload
mismatches, reversals and bound rejections. The test also covers concurrent conservation and restart idempotency.

The remote mode (b) is a distributed deployment, so it lives on the closed side. `CentralQuantumServer` puts either
edition behind the `spp-qservice-logical/1` protocol. Callers in another JVM reach it through Basic's
`QServiceQuantumSettlement` client.

## 2. What one transfer costs (estimate first)

The minimal statement set for one 2-leg transfer command:

| Step | Statement | Round trips |
|---|---|---|
| Lock the positions in a fixed order | `SELECT … FOR UPDATE`, one per position | 2 |
| Check bounds and conservation | in memory | 0 |
| Append to the journal | one batched `INSERT` (the journal primary key is the idempotency receipt) | 1 |
| Update the balances | one batched `UPDATE` | 1 |
| Commit | `COMMIT` | 1 |

That is 5–6 synchronous round trips.

**First estimate:**
- H2: about 2–5 µs per statement, so 15–30 µs per command.
- PostgreSQL: 30–60 µs per round trip, so about 0.3 ms per command before any commit wait.

**Measured on this machine:** one JDBC round trip costs **100–150 µs**.
- `SELECT 1` takes 102 µs, and ICMP to the container takes 83–160 µs.
- The cause is the Zen 1 C2 idle state, with about 400 µs exit latency, combined with the `schedutil` governor.
- Every blocking hand-off between threads or processes pays a wake-up. This dominates any design that waits for one
  round trip at a time, and it is why a single remote caller sees about 5 ms: client thread, HTTP server thread,
  committer thread and database, each with a wake-up.

**Corrected estimate:** 6 × ~150 µs ≈ **0.9 ms** per 2-leg command on PostgreSQL relaxed.

The hand-written floor measures 1.0 ms, so the corrected estimate holds. On H2 the floor measures 40–60 µs, 2–3× above
the first estimate; the difference is the MVStore commit path.

## 3. The hand-written floor

`Bench.Floor` in `scripts/perf/central-store/Bench.java` is plain Java. It uses the same JDBC drivers, tables and DDL
as `JdbcQuantumJournalStore`. Each caller holds one connection and, for each command:
1. locks the positions with `SELECT … FOR UPDATE` in sorted order;
2. writes the journal as one batched insert, with the primary key as the receipt;
3. updates the balances as one batch;
4. commits.

This is the best that any design can do when it keeps authoritative balances in the database and locks rows for each
command.

**Dev floor results** (`floor-dev1`, 126 points, every conservation check passed, load 25–75):

| DB | Legs | Hot, 1 caller | Spread, 1 caller | Spread, peak (callers) |
|---|---|---|---|---|
| H2 | 2 | 20.4k | 13.8k | 33.9k (64) |
| H2 | 4 | 7.9k | 3.0k | 14.9k (4) |
| H2 | 6 | 5.7k | 3.5k | 9.0k (8) |
| PG relaxed | 2 | 870 (p50 1.0 ms) | 745 | 14.9k (32) |
| PG relaxed | 4 | 517 | — | 8.1k |
| PG relaxed | 6 | 190–410 | — | 6.2k |
| PG default | 2 | ~200 (p50 4.4–4.7 ms) | ~200 | 7.4k (64) |

Hot positions are serialised by row locks held across several round trips. In this design the hot-position limit is
roughly 1 / (round trips × RTT).

## 4. The generated path: before and after

The workload is the accepted CardDemo services, invoked through `LocalGeneratedServiceRuntime` exactly as the front
end invokes them:
- **2 legs:** `carddemo.settleBillPayment` (COBIL00C, 1 transfer).
- **6 legs:** `carddemo.postCardTransaction` (CBTRN02C, 3 non-zero transfers plus 1 zero transfer, 8 positions).

The business `.spp` is unchanged; it is read-only.

**Profile of the generated path before the fixes** (async-profiler 4.1, itimer and wall mode):
1. There was no connection pool. Every transaction opened a JDBC connection through `DriverManager`, and the saga DONE
   trace opened a second one.
2. Statements were redundant: each position was locked twice, idempotency was looked up twice (once before the
   transaction and once inside it), and statements were re-prepared on every call.
3. `CurrentObjectContext` walked the object graph by reflection on every request.

**Fixes, all generic Basic runtime fixes:**

| Fix | Commit / branch |
|---|---|
| HikariCP pool for PHY-configured resources | perf/compiled-scenarios |
| No saga DONE row for read-only scenarios | perf/compiled-scenarios |
| Cached traversal plans and identity memo | perf/compiled-scenarios |
| Update-then-insert APP rows | perf/compiled-scenarios |
| One conditional `UPDATE … where current_value = ? [and bounds]` per position instead of verify-then-update | perf/central-store 1dc4604 |
| One idempotency lookup per settle command, inside the transaction after the positions are locked | perf/central-store 1dc4604 |

The open store is meant to be normally efficient: pooled, with no redundant statements and no double locks. It is not
deliberately slow. The pro edition differs through group commit across transactions, in-memory balances, netting, a
pipelined journal and the remote service.

**Dev, 2 legs (`gen-dev1`):**
- "base" is origin/main before the fixes.
- "new" is the fixes as measured before the merge with perf/compiled-scenarios: an equivalent pool, an accessor cache
  and the conditional UPDATE.

| DB | Distribution | Callers | Floor | Generated base | Generated new | new / floor |
|---|---|---|---|---|---|---|
| H2 | hot | 1 | 20.4k | 1.5k | 2.7k | 0.13 |
| H2 | spread | 64 | 33.9k | 12.9k | 17.6k | 0.52 |
| PG relaxed | hot | 1 | 870 | 22 | 471 | 0.54 |
| PG relaxed | spread | 1 | 745 | 19 | 369 | 0.50 |
| PG relaxed | spread | 16 | 12.0k | 290 | 7.6k | 0.63 |
| PG relaxed | spread | 64 | 14.1k | 329 | 10.2k | 0.72 |

Before the fixes, generated was about 8–10× below the floor on H2 and about 50× below it on PostgreSQL. After the
fixes it is within 1.4–2× of the floor on PostgreSQL with spread positions. A single H2 caller is still about 7×
below the floor, and that gap is the generated scenario machinery around the settlement (hydration, snapshot,
saga). The settlement part is the 6.6–7.3k of the standard SPI below.

## 5. Standard vs pro edition (settlement SPI in process, and remote)

**Dev, 2 legs (`ed-dev1`, partial: the dev sweep was stopped to yield the machine):**

| DB | Distribution | Callers | Floor | Standard SPI | Pro SPI |
|---|---|---|---|---|---|
| H2 | hot | 1 | 20.4k | 7.3k | 10k |
| H2 | hot | 16 | 6.6k | 5.1k | 27k |
| H2 | spread | 64 | 33.9k | 26.6k | — |
| PG relaxed | hot, 4 legs | 16 | — | 287 | 4.1k |
| PG relaxed | spread | 64 | 14.1k | 6.8k | 8.1k |

Hot positions are where the pro edition differs. The standard store and the floor serialise on row locks held across
round trips. The pro committer applies a batch of commands to a hot position in memory and writes them in one
transaction. With spread positions on PostgreSQL, the dev pro numbers were limited by a single PostgreSQL backend (one
committer connection at about 76% of a core) on a shared machine. The final runs settle this.

**Remote mode (b), dev, PG relaxed, 2 legs, spread.** These numbers predate the last pro committer fixes and are run
again in the final set.
- Standard: about 140–180 for 1 caller, 4.2–5.5k for 16 callers, 4.4k for 64 callers.
- Pro: 1.7k for 64 callers.
- With one caller, the round-trip and wake-up cost dominates (section 2).

## 6. Final results

**Status:** pending. The final serialised runs go on a quiet machine, using the merged code.

The runs are made in this order, and each window records its load:
1. floor
2. standard SPI
3. pro SPI
4. generated base and new
5. remote standard and pro

The tables cover:
- H2, PG default and PG relaxed;
- 2, 4 and 6 legs (generated: 2 and 6);
- hot and spread positions;
- 1, 2, 4, 8, 16, 32 and 64 callers;
- throughput with p50, p99 and p999;
- a conservation check after every point.

<!-- FINAL TABLES: floor | standard SPI | pro SPI | generated base | generated new | remote standard | remote pro -->

## 7. Headline numbers

Pending the final runs. Every headline carries the hardware line and the database settings.

## 8. Reproduce

Requirements:
- Basic built with `mvn install`.
- A PostgreSQL 16 container with the `cqs` user, and the databases `cqs` (SPI and floor) and `cqsgen` (generated).
- The CardDemo S++ sources from carddemo2spp (`spp/`).

```bash
export BASIC=$PWD M2=$HOME/.m2/repository WORK=$PWD/cqs-work CARDDEMO_SPP=../carddemo2spp/spp \
       PG_URL=jdbc:postgresql://<pg-host>:5432/cqsgen PG_USER=cqs PG_PASS=cqs PG_CONTAINER=cqs-pg16
scripts/perf/central-store/run.sh build                 # generate CardDemo for H2 and PG, compile the harness
scripts/perf/central-store/run.sh sweep floor floor     # hand-written floor
scripts/perf/central-store/run.sh sweep spi standard    # open standard store through the settlement SPI
LEGS="2 6" scripts/perf/central-store/run.sh sweep gen generated
EXTRA_CP=<pro classes> scripts/perf/central-store/run.sh sweep spi pro pro   # closed edition, if licensed
```

- `DBS` defaults to `h2 pgr pgd`:
  - `pgr` sets `synchronous_commit=off` (relaxed);
  - `pgd` sets `synchronous_commit=on` (default).
- Each point prints one tab-separated `BENCH` line with these fields: `impl db legs dist callers ops tps p50 p99 p999
  max errors conservation load1`, latencies in µs.
- The conservation check verifies three things:
  - total value equals the seeded value;
  - no transaction is unbalanced;
  - for every position, seed + journal deltas = balance.
- The harness loads the closed edition by reflection (`editionClass=`). After the distributed split merges, it selects
  the edition through the `QuantumStoreAdapterFactory` ServiceLoader instead.
