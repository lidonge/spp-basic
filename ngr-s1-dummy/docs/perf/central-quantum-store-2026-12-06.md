# Central quantum store: estimate, floor, standard and pro editions, generated path (2026-12-06)

**Hardware for every number in this document:** 2× AMD EPYC 7571 (Zen 1, 2018, 2.2 GHz), 128 threads, 128 GB RAM,
JDK 25, Linux 6.8.

**What is generated:** the generated rows (`gen-base`, `gen-new`) are fully generated S++ (SPP+APP+compiler) with no
hand-written server code. The accepted CardDemo services run through the generated runtime exactly as the front end
calls them. The other rows drive the settlement layer directly with plain Java callers:
- `floor`: hand-written JDBC, the reference;
- `spi-*`: the settlement SPI in process;
- `remote-*`: the central quantum service over HTTP.

**Databases:**
- **H2** 2.2.224, in-memory, in the caller's JVM.
- **PostgreSQL 16.14** (docker `postgres:16-alpine`; the container is pinned to 4 cores / 8 threads, CPUs
  56-59,120-123).
  - Settings: `fsync=on`, `commit_delay=0`, `wal_sync_method=fdatasync`, `shared_buffers=2GB`.
  - Every PostgreSQL figure is labelled with its durability setting:
    - **default**: `synchronous_commit=on`, PostgreSQL's out-of-the-box setting;
    - **relaxed**: `synchronous_commit=off`.
  - In S++, quantum durability is in-memory multi-space replication. Waiting for a WAL flush on every transaction is
    a database setting, not an S++ requirement. Both settings are shown so that readers who keep the database
    default know what to expect.

**Status:** all tables in sections 5–7 and the appendix are **final**. Section 8 keeps the earlier dev numbers for
history.

## 1. Model and editions

Settlement is a technical service. In centralized mode there is **one** quantum store for all domains, so a
cross-domain transfer is local to that store.

| Edition | Where | What it is |
|---|---|---|
| standard (open) | Basic: `JournalQuantumSettlement` over `JdbcQuantumJournalStore` | Settles inside the caller's JDBC transaction: locks the positions, does one idempotency lookup, writes one journal batch, and issues one conditional `UPDATE` per position. Connections are pooled. |
| pro (closed) | private `spp-central-store-pro`, `GroupCommitQuantumSettlement` | One committer thread with in-memory authoritative balances. Group commit across transactions (up to 512 commands per database transaction), in-batch netting, array writes on PostgreSQL (`unnest`). Same tables and journal layout as the standard store. |

Both editions implement `QuantumSettlementService`. `EditionParityTest` in the pro repository checks three things:
- the two editions give the same answers and balances over 3000 random commands (retries, payload mismatches,
  reversals, bound rejects);
- conservation holds under 16 concurrent threads, on both hot and spread positions;
- idempotency survives a restart.

All 4 tests pass against the merged Basic.

**Remote mode (b)** is a distributed deployment, so it stays on the closed side.
- `CentralQuantumServer` serves either edition over `spp-qservice-logical/1`. Callers in another JVM use Basic's
  `QServiceQuantumSettlement` client.
- The server moves to `spp-distributed` once the split merges.
- Until then, the harness loads the closed edition by reflection (`editionClass=`). After the split, the edition is
  selected through the `QuantumStoreAdapterFactory` ServiceLoader as an external ONE_PHASE store
  (`supports("centralStorePro")`).

## 2. What one transfer costs (estimate first)

The minimal statement set for one 2-leg transfer:

| Step | Statement | Round trips |
|---|---|---|
| Lock the positions in a fixed order | `SELECT … FOR UPDATE`, one per position | 2 |
| Check bounds and conservation | in memory | 0 |
| Append to the journal | one batched `INSERT` (the journal primary key is the idempotency receipt) | 1 |
| Update the balances | one batched `UPDATE` | 1 |
| Commit | `COMMIT` | 1 |

That is 5–6 synchronous round trips per command.

**First estimate:**
- H2: 2–5 µs per statement, so 15–30 µs per command.
- PostgreSQL: 30–60 µs per round trip, so about 0.3 ms per command.

**Measured on this machine:** one JDBC round trip costs **100–150 µs**.
- `SELECT 1` takes 102 µs, and ICMP to the container takes 83–160 µs.
- The cause is the Zen 1 C2 idle state (about 400 µs exit latency) together with the `schedutil` governor. Every
  blocking hand-off between threads or processes pays a wake-up.
- This is also why a single remote caller sees about 4–5 ms. One call wakes the client thread, the HTTP server
  thread, the committer thread and the database in turn.

**Corrected estimate:** 6 × ~150 µs ≈ **0.9 ms**.
- The final floor on PostgreSQL relaxed measures 0.87–0.90 ms p50, which matches.
- On H2 the floor measures 44–51 µs, about 2× the first estimate. The extra cost is the MVStore commit path.

## 3. The hand-written floor

`Bench.Floor` (`scripts/perf/central-store/Bench.java`) is plain Java. It uses the same JDBC drivers, tables and DDL
as `JdbcQuantumJournalStore`. Each caller holds one connection, and for each command it:
1. locks the positions in sorted order;
2. inserts the journal rows as one batch, with the primary key as the receipt;
3. updates the balances as one batch;
4. commits.

This is the best a design can do when the authoritative balances live in the database and every command takes its
own row locks. A hot position is serialised behind row locks that are held across several round trips.

## 4. The generated path: profile and fixes

**Workload:** the accepted CardDemo services. The business `.spp` is unchanged (read-only).
- **2 legs:** `carddemo.settleBillPayment` (COBIL00C, 1 transfer).
- **"6 legs":** `carddemo.postCardTransaction` (CBTRN02C, 4 transfers over 8 positions, one of the transfers zero).
  This is heavier than the 6-position command used by the floor and SPI rows.

**Profile before the fixes** (async-profiler 4.1, itimer and wall mode):
1. There was no connection pool. Every transaction opened a JDBC connection, and the saga DONE trace opened a second
   one.
2. Statements were redundant:
   - each position was locked twice;
   - idempotency was looked up twice, once before the transaction and once inside it;
   - every statement was re-prepared on every call.
3. Every request walked the object graph by reflection.

**Fixes.** All of these are generic Basic runtime fixes:

| Fix | Branch / commit |
|---|---|
| HikariCP pool for PHY-configured resources | perf/compiled-scenarios |
| No saga DONE row for read-only scenarios | perf/compiled-scenarios |
| Cached traversal plans and identity memo | perf/compiled-scenarios |
| Update-then-insert APP rows; skip an empty journal batch | perf/compiled-scenarios |
| One conditional `UPDATE … where current_value = ? [and bounds]` per position instead of verify-then-update | perf/central-store 1dc4604 |
| One idempotency lookup per settle command, inside the transaction after the positions are locked | perf/central-store 1dc4604 |

The open store is meant to be normally efficient: pooled, with no redundant statements and no double locks. It is
not deliberately slow. The pro edition differs through group commit across transactions, in-memory balances,
netting and the remote service.

The two generated variants:
- `gen-base` is origin/main before the fixes, running code generated by that version.
- `gen-new` is perf/central-store with all of the fixes merged, with CardDemo regenerated by the merged compiler.

## 5. Final run conditions

**Machine and placement:**
- Runs were serialised on NUMA nodes 6/7, which were reserved by a machine-wide perf window. All other jobs were pinned
  to `0-47,64-111`.
- Client JVM: `48-55,112-119`. PostgreSQL container: `56-59,120-123`. Remote server JVM: `60-63,124-127`.

**Points:**
- Warm-up and measurement per point:
  - floor and SPI: 4 s warm-up, then 5 s measured;
  - generated: 8 s warm-up, then 6 s measured;
  - remote: 3 s warm-up, then 5 s measured.
- 10,000 accounts and 10,000 legs. "hot" means every command uses account 0 and leg 0; "spread" means uniform random.

**Conservation** is checked after every point:
- the total equals the seeded total;
- no transaction is unbalanced;
- seed + journal deltas = balance for every position.

**All 610 points passed with 0 errors.**

**Gate:**
- Before each window:
  - a 5 s `mpstat` sample of the reserved CPUs must show under 8% busy;
  - an `iostat -dx nvme0n1` and `pidstat -d` sample is recorded, because the PostgreSQL data shares the NVMe with
    other jobs.
- After each window, the same sample is taken again. The window is repeated if it shows contention; no window needed
  a repeat.
- The default (`synchronous_commit=on`) windows ran last. Each also required NVMe %util under 20%, waiting up to
  30 minutes if needed. Every default window passed, at 5.6–10.7%.
- The relaxed windows record NVMe util as it was measured. Some of them began or ended during other jobs' I/O bursts
  of 50–83% util. Relaxed commits do not wait for the WAL flush.

## 6. Final results: summary

All figures are tps; p50 is in ms.

### 6.1 Generated path, before and after (CardDemo, fully generated)

| DB | Command | Distribution | Callers | gen-base | gen-new | gen-new / gen-base | floor | gen-new / floor |
|---|---|---|---|---|---|---|---|---|
| H2 | bill payment (2) | spread | 1 | 2,037 (p50 0.44) | 4,079 (p50 0.23) | 2.0× | 18,069 | 0.23 |
| H2 | bill payment (2) | spread | 64 | 9,131 | 15,639 | 1.7× | 28,552 | 0.55 |
| H2 | bill payment (2) | hot | 1 | 2,183 | 3,808 | 1.7× | 21,180 | 0.18 |
| PG relaxed | bill payment (2) | spread | 1 | 24 (p50 39.8) | 588 (p50 1.61) | 24× | 1,098 | 0.54 |
| PG relaxed | bill payment (2) | spread | 16 | 178 | 6,247 | 35× | 8,713 | 0.72 |
| PG relaxed | bill payment (2) | spread | 64 | 179 | 6,442 | 36× | 6,965 | 0.92 |
| PG relaxed | bill payment (2) | hot | 1 | 24 | 498 | 21× | 1,126 | 0.44 |
| PG relaxed | card posting (8 pos.) | spread | 64 | 156 | 1,382 | 8.9× | 3,090 (6 pos.) | — |
| PG relaxed | card posting (8 pos.) | spread | 16 | 159 | 2,147 | 13.5× | 3,594 (6 pos.) | — |
| PG default | bill payment (2) | spread | 1 | 19 (p50 50.8) | 180 (p50 5.45) | 9.5× | 236 | 0.76 |
| PG default | bill payment (2) | spread | 64 | 173 | 3,300 | 19× | 5,919 | 0.56 |

**The gap, told before and after:**
- Before the fixes, the generated path was about 9–10× below the floor on H2 with a single caller, and 39–46× below it on PostgreSQL
  relaxed (single caller 24 vs 1,098; 64 callers 179 vs 6,965).
- After the fixes, generated bill payment on PostgreSQL relaxed reaches 0.54 of the floor with one caller and 0.92
  with 64 callers.
- The remaining single-caller gap is fixed per-request work in the generated scenario around the settlement:
  request hydration, snapshot and saga bookkeeping. It shows most on H2, where the floor itself takes only about
  50 µs.

### 6.2 Standard vs pro edition (settlement SPI, in process)

| DB | Legs | Distribution | Callers | floor | standard | pro | pro / standard |
|---|---|---|---|---|---|---|---|
| H2 | 2 | hot | 16 | 6,441 | 4,284 | 30,638 | 7.2× |
| H2 | 6 | hot | 64 | 2,219 | 1,645 | 13,798 | 8.4× |
| H2 | 2 | spread | 64 | 28,552 | 27,540 | 14,496 | 0.53× |
| PG relaxed | 2 | hot | 64 | 570 | 366 | 17,334 (p50 3.3) | 47× |
| PG relaxed | 6 | hot | 64 | 193 | 157 | 7,929 | 50× |
| PG relaxed | 2 | spread | 1 | 1,098 | 831 | 921 | 1.1× |
| PG relaxed | 2 | spread | 64 | 6,965 | 5,212 | 10,941 | 2.1× |
| PG relaxed | 6 | spread | 64 | 3,090 | 2,238 | 4,205 | 1.9× |
| PG default | 2 | hot | 64 | 202 | 182 | 7,012 | 39× |
| PG default | 2 | spread | 64 | 5,919 | 4,957 | 5,981 | 1.2× |

**Reading the table:**
- **Standard vs floor.** Over all 21 points of each case, the standard store reaches this fraction of the floor:

  | Case | Median | Range |
  |---|---|---|
  | PG relaxed | 0.76 | 0.63–0.89 |
  | PG default | 0.85–0.86 | 0.59–0.98 |
  | H2 | 0.67–0.84 | 0.33–1.03 |

  The lowest ratios are on H2 hot with 4–8 callers. The difference is two extra statements per command that the floor
  does not issue: the idempotency lookup, and one conditional `UPDATE` per position instead of a single batch. For a
  2-leg command that is about 7 round trips against the floor's 5–6. This is a normally efficient open implementation.
- **Hot positions.** The floor and the standard store serialise on row locks held across round trips. The pro
  committer applies a whole batch to a hot position in memory and writes it in one transaction, so it scales with
  callers: PostgreSQL relaxed hot goes from 922 tps with 1 caller to 17,334 with 64.
- **Spread positions.** Group commit beats the floor once there are enough concurrent callers. On PostgreSQL relaxed
  the crossover is at about 32 callers (8,085 vs 7,886). At 64 callers pro is 1.6× the floor (10,941 vs 6,965).
- **Where pro is slower.**
  - With few callers on spread positions, a single committer thread is slower than parallel connections, and every
    command pays one extra hand-off.
  - In-process H2 spread is the same case: H2 commits in about 50 µs, so the queue costs more than it saves there.

### 6.3 Remote mode (b): central quantum service in another JVM

This is the closed edition, running over HTTP/1.1 with `spp-qservice-logical/1`.

| DB | Legs | Distribution | Callers | remote standard | remote pro | in-process pro |
|---|---|---|---|---|---|---|
| PG relaxed | 2 | hot | 64 | 353 | 12,759 (p50 4.5) | 17,334 |
| PG relaxed | 2 | spread | 64 | 4,830 | 8,905 | 10,941 |
| PG relaxed | 6 | hot | 64 | 144 | 6,285 | 7,929 |
| PG relaxed | 2 | spread | 1 | 203 (p50 4.8) | 234 (p50 4.1) | 921 |
| PG default | 2 | hot | 64 | 159 | 4,545 | 7,012 |

A single remote caller costs 4–5 ms. That is the round-trip and wake-up cost from section 2, not the store.

## 7. Headline numbers (publishable)

Every headline must be quoted together with:
- the hardware line: 2× AMD EPYC 7571 (Zen 1, 2018, 2.2 GHz), 128 threads, 128 GB RAM, JDK 25, Linux 6.8;
- the database line: PostgreSQL 16.14 in docker, 4 cores, `fsync=on`, and `synchronous_commit` as stated.

1. **Fully generated CardDemo bill payment** (S++ SPP+APP+compiler, no hand-written server code), PostgreSQL
   relaxed (`synchronous_commit=off`):
   - **6,442 tps** with 64 callers, 0.92 of the hand-written JDBC floor;
   - **36×** the pre-fix generated path (179 tps).
2. The same at PostgreSQL default (`synchronous_commit=on`): **3,300 tps** with 64 callers, 19× the pre-fix 173 tps.
3. **Open standard central store** (S++ Community): median 0.76 of the hand-written floor at PostgreSQL relaxed and
   0.85 at default. With 64 callers at PostgreSQL relaxed it reaches 5,212 tps on spread accounts.
4. **S++ Enterprise central store** (group commit), on **one hot account with 64 callers:**
   - **17,334 tps** at PostgreSQL relaxed (p50 3.3 ms), 30× the hand-written floor and 47× the open store;
   - **7,012 tps** at PostgreSQL default, 35× the floor.
5. S++ Enterprise remote central quantum service (another JVM, HTTP): **12,759 tps** on one hot account with
   64 callers, PostgreSQL relaxed.
6. Conservation was verified after every one of the 610 final points. Every point had zero errors.

## 8. Dev history (not publishable)

The earlier dev runs were made on a shared machine with load 25–75, before the merge with perf/compiled-scenarios.
They told the same story:
- The generated path started 8–10× below the floor on H2 and about 50× below it on PostgreSQL. An early figure of
  60–70× came from under-warmed JIT and was withdrawn.
- A stand-in pool plus the conditional `UPDATE` lifted PostgreSQL relaxed with 64 callers from 329 to 10.2k tps.
- The pro committer was tuned against the dev runs. Three changes mattered:
  - Positions are preloaded, and each batch fetches what it needs with IN-list loads instead of per-key selects.
  - The per-batch receipt query is gone. The journal primary key is now the idempotency guard: a failing single job
    is retried with a lookup.
  - Writes use PostgreSQL `unnest` arrays instead of `executeBatch`.

Raw dev results stay on the build host.

## 9. Reproduce

Prerequisites:
- Basic built with `mvn install`.
- PostgreSQL 16 with a `cqs` user and two databases: `cqs` (floor and SPI) and `cqsgen` (generated).
- carddemo2spp `spp/` at b66d236.

```bash
export BASIC=$PWD M2=$HOME/.m2/repository WORK=$PWD/cqs-final CARDDEMO_SPP=../carddemo2spp/spp \
       PG_URL=jdbc:postgresql://<pg-host>:5432/cqsgen PG_USER=cqs PG_PASS=cqs PG_CONTAINER=<container> \
       CLIENT_CPUS=48-55,112-119
R=scripts/perf/central-store/run.sh
$R build                                              # generate CardDemo (H2 + PG PHY), compile the harness
WARM=4 SECS=5 $R sweep floor final-floor              # hand-written floor
WARM=4 SECS=5 $R sweep spi final-spi standard         # open standard store, settlement SPI
WARM=4 SECS=5 EXTRA_CP=<pro classes> $R sweep spi final-spi pro      # closed edition, if licensed
LEGS="2 6" WARM=8 SECS=6 $R sweep gen final-gennew    # generated CardDemo
```

Options:
- `DBS` defaults to `h2 pgr pgd`. `pgr` sets `synchronous_commit=off` and `pgd` sets `synchronous_commit=on` (through
  `ALTER SYSTEM` and `pg_reload_conf()`).
- `gen-base` is the same `gen` sweep run on origin/main from before the fixes, with CardDemo generated by that
  version.
- The remote mode is in the closed repository (`bench/Remote.java`). It starts `CentralQuantumServer` pinned with
  `server_cpus=` for every point.

Output format: each point prints one tab-separated `BENCH` line with the fields
`impl db legs dist callers ops tps p50 p99 p999 max errors conservation load1`, with latencies in µs.

## Appendix A. Final windows

Raw final data: `central-quantum-store-2026-12-06/` (BENCH TSVs, gate log). All windows below passed the pre-run gate (reserved CPUs under 8% busy, and for PostgreSQL default also NVMe util
under 20%) and the post-run gate. The second and third columns are the gate samples.

| Window | Start-end | Pre-run: reserved CPU busy / NVMe util / load1 | Post-run: reserved CPU busy / NVMe util / load1 |
|---|---|---|---|
| floor-h2 | 11:13-11:20 | 4.1% / 79.16% / 16.33 | 2.3% / 20.82% / 23.04 |
| std-pgd | 11:20-11:28 | 3.3% / 8.94% / 18.87 | 4.5% / 14.60% / 19.78 |
| std-h2 | 11:28-11:35 | 3.3% / 13.32% / 18.50 | 2.5% / 9.70% / 16.81 |
| pro-h2 | 11:36-11:43 | 4.3% / 9.10% / 15.95 | 3.1% / 12.06% / 17.74 |
| genbase-h2 | 11:43-11:50 | 3.2% / 11.60% / 18.40 | 2.9% / 81.50% / 22.70 |
| gennew-h2 | 11:51-11:58 | 3.7% / 56.76% / 21.81 | 1.9% / 7.60% / 10.95 |
| floor-pgr | 11:58-12:06 | 1.6% / 6.82% / 10.31 | 2.1% / 6.30% / 21.84 |
| std-pgr | 12:06-12:13 | 1.9% / 6.98% / 20.57 | 2.5% / 82.14% / 17.83 |
| pro-pgr | 12:14-12:21 | 2.2% / 83.08% / 18.16 | 1.7% / 6.86% / 4.94 |
| genbase-pgr | 12:22-12:29 | 3.0% / 9.96% / 8.97 | 1.7% / 6.96% / 17.14 |
| gennew-pgr | 12:29-12:37 | 1.5% / 6.98% / 16.38 | 2.4% / 64.60% / 18.68 |
| remstd-pgr | 12:37-12:40 | 2.2% / 53.38% / 17.58 | 0.5% / 52.04% / 14.71 |
| rempro-pgr | 12:41-12:44 | 1.0% / 70.86% / 13.77 | 1.0% / 6.98% / 8.19 |
| floor-pgd | 12:44-12:51 | 1.0% / 6.90% / 7.31 | 1.3% / 6.90% / 11.73 |
| pro-pgd | 12:52-12:59 | 1.3% / 5.60% / 11.19 | 1.1% / 6.22% / 3.80 |
| genbase-pgd | 12:59-13:07 | 1.1% / 7.50% / 3.74 | 3.0% / 7.14% / 18.80 |
| gennew-pgd | 13:07-13:15 | 1.0% / 7.04% / 17.77 | 3.6% / 9.62% / 13.74 |
| remstd-pgd | 13:15-13:18 | 4.8% / 10.72% / 12.10 | 0.4% / 7.48% / 12.23 |
| rempro-pgd | 13:18-13:21 | 2.1% / 7.56% / 10.66 | 0.4% / 6.06% / 7.67 |

## Appendix B. All final points

Throughput in tps, with p50 / p99 / p999 in ms. Hardware and database lines as above. Generated "6 legs" is card posting (8 positions).

**H2, 2 legs, hot** — tps (p50 / p99 / p999 ms)

| callers | floor | spi-standard | spi-pro | gen-base | gen-new |
|---|---|---|---|---|---|
| 1 | 21,180 (0.04 / 0.1 / 0.1) | 13,649 (0.07 / 0.1 / 0.2) | 14,353 (0.06 / 0.1 / 0.1) | 2,183 (0.42 / 0.7 / 1.1) | 3,808 (0.25 / 0.4 / 0.9) |
| 2 | 17,276 (0.05 / 0.4 / 15.6) | 11,233 (0.17 / 0.3 / 0.4) | 17,205 (0.10 / 0.2 / 0.2) | 2,888 (0.63 / 1.2 / 14.2) | 5,285 (0.35 / 0.5 / 0.9) |
| 4 | 14,148 (0.07 / 0.8 / 64.2) | 5,325 (0.60 / 4.3 / 12.1) | 21,642 (0.16 / 0.3 / 0.4) | 1,122 (3.52 / 4.0 / 16.9) | 2,301 (1.70 / 1.9 / 3.0) |
| 8 | 6,745 (0.59 / 7.6 / 15.2) | 4,493 (0.68 / 10.0 / 247.5) | 26,378 (0.26 / 0.5 / 0.8) | 1,098 (7.24 / 8.5 / 21.7) | 2,138 (3.72 / 3.9 / 17.8) |
| 16 | 6,441 (1.77 / 10.8 / 18.5) | 4,284 (2.70 / 16.6 / 26.5) | 30,638 (0.49 / 0.7 / 1.0) | 1,068 (14.27 / 29.6 / 37.7) | 2,036 (5.40 / 50.7 / 275.8) |
| 32 | 5,952 (3.65 / 25.8 / 42.6) | 4,400 (4.91 / 34.4 / 53.6) | 30,612 (0.81 / 2.1 / 3.3) | 1,072 (18.36 / 236.5 / 420.6) | 2,066 (10.85 / 68.7 / 104.5) |
| 64 | 4,994 (8.58 / 62.1 / 99.5) | 3,779 (11.75 / 79.1 / 118.8) | 27,250 (1.99 / 4.1 / 77.6) | 1,037 (42.34 / 288.6 / 450.1) | 1,909 (27.85 / 98.2 / 149.9) |

**H2, 2 legs, spread** — tps (p50 / p99 / p999 ms)

| callers | floor | spi-standard | spi-pro | gen-base | gen-new |
|---|---|---|---|---|---|
| 1 | 18,069 (0.05 / 0.1 / 0.1) | 11,244 (0.08 / 0.2 / 0.2) | 11,886 (0.08 / 0.1 / 0.2) | 2,037 (0.44 / 0.7 / 1.1) | 4,079 (0.23 / 0.3 / 0.4) |
| 2 | 21,441 (0.08 / 0.1 / 0.2) | 16,644 (0.11 / 0.2 / 0.2) | 15,371 (0.12 / 0.2 / 0.2) | 3,849 (0.49 / 0.9 / 1.5) | 6,736 (0.27 / 0.5 / 0.8) |
| 4 | 33,439 (0.11 / 0.2 / 0.3) | 24,206 (0.15 / 0.2 / 0.4) | 16,137 (0.23 / 0.3 / 0.4) | 6,013 (0.62 / 0.8 / 23.6) | 10,426 (0.36 / 0.6 / 0.9) |
| 8 | 34,990 (0.12 / 2.4 / 8.5) | 29,843 (0.16 / 2.4 / 6.7) | 15,627 (0.48 / 0.7 / 0.9) | 9,268 (0.76 / 2.9 / 27.0) | 15,832 (0.40 / 2.6 / 8.8) |
| 16 | 21,997 (0.24 / 8.7 / 18.1) | 18,477 (0.35 / 8.7 / 17.4) | 15,521 (1.00 / 1.6 / 2.5) | 10,046 (1.16 / 8.1 / 38.0) | 15,712 (0.54 / 8.8 / 55.3) |
| 32 | 29,055 (0.18 / 10.7 / 45.8) | 27,793 (0.24 / 10.7 / 53.6) | 14,872 (2.13 / 3.3 / 70.1) | 10,586 (1.44 / 20.0 / 45.0) | 16,130 (0.64 / 14.0 / 78.9) |
| 64 | 28,552 (0.21 / 23.8 / 55.4) | 27,540 (0.28 / 23.0 / 54.8) | 14,496 (4.42 / 7.9 / 70.9) | 9,131 (3.57 / 46.8 / 75.9) | 15,639 (2.64 / 19.8 / 61.4) |

**H2, 4 legs, hot** — tps (p50 / p99 / p999 ms)

| callers | floor | spi-standard | spi-pro |
|---|---|---|---|
| 1 | 11,628 (0.08 / 0.1 / 0.2) | 7,513 (0.12 / 0.2 / 0.2) | 8,439 (0.11 / 0.2 / 0.2) |
| 2 | 8,710 (0.11 / 1.2 / 22.9) | 6,899 (0.26 / 0.4 / 0.6) | 9,332 (0.18 / 0.4 / 0.7) |
| 4 | 8,935 (0.10 / 0.2 / 36.4) | 2,983 (1.00 / 6.7 / 21.2) | 12,221 (0.29 / 0.6 / 0.8) |
| 8 | 4,240 (0.24 / 67.3 / 195.6) | 2,775 (1.09 / 8.0 / 323.6) | 15,367 (0.48 / 0.7 / 3.3) |
| 16 | 3,972 (2.50 / 20.7 / 35.4) | 2,636 (5.14 / 21.6 / 32.7) | 16,825 (0.84 / 1.4 / 1.9) |
| 32 | 3,793 (5.96 / 37.2 / 58.3) | 2,724 (8.27 / 51.5 / 76.5) | 14,533 (2.00 / 3.6 / 6.2) |
| 64 | 3,153 (13.41 / 98.1 / 151.1) | 2,324 (18.75 / 128.0 / 204.6) | 19,771 (3.42 / 5.1 / 99.2) |

**H2, 4 legs, spread** — tps (p50 / p99 / p999 ms)

| callers | floor | spi-standard | spi-pro |
|---|---|---|---|
| 1 | 8,851 (0.10 / 0.2 / 0.2) | 6,379 (0.14 / 0.2 / 0.2) | 7,199 (0.13 / 0.2 / 0.2) |
| 2 | 11,828 (0.15 / 0.3 / 0.4) | 9,445 (0.20 / 0.3 / 0.4) | 7,667 (0.24 / 0.4 / 0.5) |
| 4 | 16,166 (0.21 / 0.4 / 4.5) | 12,608 (0.27 / 0.5 / 2.8) | 7,322 (0.48 / 0.9 / 3.8) |
| 8 | 14,142 (0.25 / 5.0 / 12.8) | 14,532 (0.29 / 4.6 / 11.1) | 7,343 (0.99 / 1.4 / 8.9) |
| 16 | 9,811 (0.51 / 13.3 / 34.7) | 9,965 (0.62 / 11.3 / 35.8) | 7,738 (1.97 / 3.1 / 59.4) |
| 32 | 12,690 (0.53 / 17.4 / 53.2) | 12,909 (0.56 / 17.0 / 53.0) | 7,756 (4.02 / 6.7 / 78.6) |
| 64 | 13,348 (2.39 / 34.8 / 74.9) | 12,890 (2.47 / 37.7 / 65.6) | 7,610 (8.08 / 23.5 / 68.4) |

**H2, 6 legs, hot** — tps (p50 / p99 / p999 ms)

| callers | floor | spi-standard | spi-pro | gen-base | gen-new |
|---|---|---|---|---|---|
| 1 | 7,593 (0.12 / 0.2 / 0.2) | 5,507 (0.17 / 0.3 / 0.4) | 6,613 (0.14 / 0.3 / 0.4) | 662 (1.35 / 2.6 / 18.6) | 1,374 (0.64 / 1.2 / 3.8) |
| 2 | 6,002 (0.15 / 0.9 / 36.9) | 4,757 (0.37 / 0.6 / 1.1) | 6,394 (0.27 / 0.4 / 1.3) | 803 (2.41 / 4.0 / 14.6) | 1,478 (1.26 / 3.2 / 5.4) |
| 4 | 6,320 (0.15 / 0.3 / 31.6) | 2,135 (1.41 / 6.4 / 13.1) | 9,612 (0.40 / 0.5 / 0.6) | 328 (12.01 / 12.6 / 32.9) | 701 (6.25 / 9.7 / 28.9) |
| 8 | 4,193 (0.19 / 33.9 / 333.7) | 2,053 (1.50 / 13.6 / 394.6) | 10,865 (0.67 / 1.0 / 8.3) | 325 (24.45 / 42.4 / 43.3) | 613 (9.50 / 41.1 / 54.4) |
| 16 | 2,399 (2.46 / 42.1 / 462.2) | 1,919 (1.56 / 61.6 / 1624.4) | 13,065 (1.18 / 1.5 / 3.8) | 318 (27.67 / 491.5 / 2848.9) | 595 (11.54 / 156.6 / 8052.0) |
| 32 | 2,648 (8.59 / 54.8 / 84.0) | 1,968 (11.57 / 70.5 / 103.1) | 12,660 (2.32 / 4.2 / 107.9) | 305 (28.39 / 1147.0 / 8968.4) | 575 (13.50 / 243.3 / 9159.8) |
| 64 | 2,219 (19.55 / 142.5 / 213.9) | 1,645 (26.30 / 194.7 / 305.5) | 13,798 (4.53 / 8.6 / 123.9) | 285 (38.16 / 9025.1 / 11037.1) | 556 (72.80 / 1051.6 / 4027.3) |

**H2, 6 legs, spread** — tps (p50 / p99 / p999 ms)

| callers | floor | spi-standard | spi-pro | gen-base | gen-new |
|---|---|---|---|---|---|
| 1 | 5,895 (0.15 / 0.3 / 0.3) | 3,942 (0.23 / 0.4 / 0.7) | 5,338 (0.17 / 0.3 / 0.4) | 595 (1.53 / 4.2 / 21.6) | 1,257 (0.69 / 1.2 / 8.6) |
| 2 | 7,547 (0.25 / 0.3 / 0.4) | 5,292 (0.34 / 0.5 / 0.6) | 5,401 (0.32 / 0.7 / 0.9) | 1,312 (1.43 / 1.9 / 18.5) | 2,338 (0.78 / 1.4 / 2.1) |
| 4 | 10,577 (0.31 / 2.6 / 5.0) | 8,020 (0.41 / 2.8 / 5.1) | 5,322 (0.71 / 1.1 / 2.8) | 2,009 (1.81 / 2.9 / 20.0) | 3,619 (1.01 / 1.9 / 39.7) |
| 8 | 8,959 (0.45 / 7.0 / 15.3) | 8,309 (0.46 / 7.1 / 21.8) | 5,063 (1.42 / 2.0 / 12.5) | 2,978 (2.44 / 9.1 / 20.7) | 4,901 (1.14 / 7.6 / 49.3) |
| 16 | 6,582 (0.78 / 16.0 / 43.0) | 5,222 (1.18 / 18.1 / 49.6) | 5,511 (2.77 / 4.3 / 72.7) | 3,041 (4.00 / 21.9 / 31.0) | 4,249 (2.38 / 17.0 / 59.4) |
| 32 | 8,231 (2.45 / 23.7 / 60.4) | 6,909 (2.73 / 26.1 / 66.4) | 5,448 (5.61 / 12.0 / 77.7) | 2,663 (9.42 / 42.9 / 57.9) | 4,782 (3.95 / 39.6 / 67.7) |
| 64 | 8,866 (3.61 / 47.8 / 79.2) | 7,624 (4.92 / 49.5 / 78.3) | 5,581 (12.00 / 28.3 / 67.7) | 2,509 (21.14 / 86.8 / 119.1) | 4,675 (11.38 / 64.0 / 82.2) |

**PG relaxed (synchronous_commit=off), 2 legs, hot** — tps (p50 / p99 / p999 ms)

| callers | floor | spi-standard | spi-pro | gen-base | gen-new | remote-standard | remote-pro |
|---|---|---|---|---|---|---|---|
| 1 | 1,126 (0.87 / 1.1 / 1.8) | 850 (1.17 / 2.1 / 3.3) | 922 (1.07 / 1.4 / 2.4) | 24 (41.28 / 58.1 / 58.7) | 498 (2.08 / 2.9 / 5.3) | 214 (4.55 / 7.6 / 14.4) | 224 (4.21 / 7.4 / 19.5) |
| 2 | 748 (2.76 / 3.3 / 4.3) | 573 (3.49 / 4.3 / 4.8) | 1,128 (1.74 / 2.2 / 4.5) | 51 (36.43 / 56.5 / 65.5) | 491 (4.06 / 5.5 / 10.3) | — | — |
| 4 | 660 (6.07 / 6.9 / 11.9) | 589 (6.78 / 8.9 / 10.1) | 2,058 (1.91 / 2.4 / 4.1) | 100 (39.25 / 50.0 / 60.2) | 551 (7.54 / 9.5 / 12.0) | 425 (9.03 / 21.3 / 68.8) | 1,736 (2.24 / 3.6 / 13.6) |
| 8 | 736 (11.01 / 14.5 / 17.6) | 508 (15.95 / 20.6 / 24.2) | 3,922 (2.00 / 2.6 / 6.7) | 137 (58.39 / 71.1 / 86.1) | 435 (18.39 / 21.0 / 26.7) | — | — |
| 16 | 693 (13.94 / 153.5 / 1156.2) | 440 (22.77 / 196.4 / 2286.0) | 6,988 (2.30 / 3.0 / 7.4) | 134 (124.13 / 166.9 / 176.5) | 440 (32.52 / 137.3 / 385.4) | 401 (43.30 / 168.6 / 207.0) | 6,751 (2.25 / 3.5 / 16.1) |
| 32 | 605 (16.95 / 322.7 / 460.3) | 383 (31.54 / 251.8 / 4375.7) | 11,807 (3.01 / 4.1 / 8.5) | 131 (269.69 / 571.4 / 845.2) | 328 (53.32 / 808.1 / 10557.2) | — | — |
| 64 | 570 (77.27 / 515.2 / 695.3) | 366 (128.13 / 715.8 / 1029.7) | 17,334 (3.32 / 6.8 / 20.1) | 126 (332.88 / 2532.2 / 3686.3) | 332 (156.34 / 764.7 / 7685.5) | 353 (122.79 / 895.7 / 1396.3) | 12,759 (4.49 / 10.7 / 73.6) |

**PG relaxed (synchronous_commit=off), 2 legs, spread** — tps (p50 / p99 / p999 ms)

| callers | floor | spi-standard | spi-pro | gen-base | gen-new | remote-standard | remote-pro |
|---|---|---|---|---|---|---|---|
| 1 | 1,098 (0.90 / 1.1 / 1.6) | 831 (1.19 / 2.0 / 2.5) | 921 (1.06 / 1.4 / 2.7) | 24 (39.75 / 64.9 / 68.2) | 588 (1.61 / 2.9 / 5.9) | 203 (4.78 / 7.6 / 14.4) | 234 (4.15 / 6.7 / 18.9) |
| 2 | 2,087 (0.95 / 1.1 / 1.8) | 1,631 (1.21 / 1.5 / 2.4) | 1,145 (1.71 / 2.1 / 3.5) | 54 (35.77 / 53.2 / 61.4) | 1,079 (1.76 / 2.7 / 3.1) | — | — |
| 4 | 4,057 (0.97 / 1.2 / 1.5) | 2,992 (1.31 / 1.6 / 2.3) | 1,853 (2.13 / 2.8 / 6.4) | 103 (38.95 / 48.1 / 52.9) | 2,381 (1.64 / 2.5 / 3.0) | 1,577 (2.37 / 4.0 / 8.8) | 1,599 (2.44 / 3.6 / 22.5) |
| 8 | 7,007 (1.13 / 1.4 / 1.9) | 5,351 (1.48 / 1.7 / 2.6) | 3,170 (2.49 / 3.0 / 5.9) | 166 (48.11 / 57.1 / 62.2) | 4,407 (1.78 / 2.1 / 4.3) | — | — |
| 16 | 8,713 (1.76 / 3.0 / 3.6) | 7,030 (2.20 / 3.5 / 5.1) | 5,221 (3.11 / 4.0 / 17.5) | 178 (89.66 / 110.1 / 117.2) | 6,247 (2.49 / 3.6 / 5.2) | 5,542 (2.74 / 5.5 / 16.4) | 5,741 (2.66 / 3.8 / 25.4) |
| 32 | 7,886 (3.95 / 6.8 / 9.0) | 6,232 (5.04 / 7.5 / 12.4) | 8,085 (4.36 / 6.0 / 22.1) | 181 (177.22 / 217.6 / 299.6) | 6,273 (5.01 / 7.7 / 9.9) | — | — |
| 64 | 6,965 (8.42 / 21.9 / 30.3) | 5,212 (12.04 / 21.5 / 29.0) | 10,941 (5.41 / 11.2 / 23.9) | 179 (358.13 / 396.1 / 412.2) | 6,442 (9.85 / 20.4 / 28.8) | 4,830 (12.34 / 32.5 / 83.4) | 8,905 (6.86 / 13.0 / 63.0) |

**PG relaxed (synchronous_commit=off), 4 legs, hot** — tps (p50 / p99 / p999 ms)

| callers | floor | spi-standard | spi-pro |
|---|---|---|---|
| 1 | 707 (1.39 / 1.7 / 3.2) | 523 (1.87 / 2.6 / 3.8) | 890 (1.11 / 1.5 / 2.3) |
| 2 | 526 (3.59 / 5.7 / 7.2) | 331 (6.27 / 7.0 / 9.4) | 1,020 (1.95 / 2.5 / 3.7) |
| 4 | 446 (9.29 / 10.7 / 17.4) | 300 (13.52 / 14.5 / 15.5) | 1,822 (2.17 / 2.6 / 3.8) |
| 8 | 382 (21.29 / 32.8 / 44.8) | 287 (27.80 / 58.2 / 80.2) | 3,138 (2.48 / 3.7 / 7.1) |
| 16 | 320 (29.87 / 262.5 / 4225.2) | 252 (38.00 / 289.5 / 4479.4) | 5,262 (3.07 / 4.0 / 6.7) |
| 32 | 270 (40.08 / 455.9 / 6820.9) | 228 (47.78 / 659.7 / 7314.2) | 7,587 (4.65 / 6.9 / 14.6) |
| 64 | 321 (144.29 / 877.0 / 1304.6) | 259 (194.33 / 898.0 / 1520.8) | 11,220 (5.16 / 10.6 / 87.7) |

**PG relaxed (synchronous_commit=off), 4 legs, spread** — tps (p50 / p99 / p999 ms)

| callers | floor | spi-standard | spi-pro |
|---|---|---|---|
| 1 | 688 (1.43 / 2.0 / 3.9) | 497 (1.97 / 2.9 / 4.8) | 845 (1.15 / 1.5 / 2.1) |
| 2 | 1,314 (1.52 / 1.8 / 2.6) | 951 (2.09 / 2.5 / 4.2) | 1,011 (1.96 / 2.4 / 3.6) |
| 4 | 2,537 (1.55 / 1.9 / 2.5) | 1,800 (2.18 / 2.6 / 3.8) | 1,624 (2.42 / 3.2 / 4.3) |
| 8 | 4,216 (1.87 / 2.3 / 3.3) | 3,246 (2.44 / 2.8 / 4.6) | 2,529 (3.08 / 4.7 / 7.4) |
| 16 | 5,161 (3.03 / 4.6 / 5.6) | 4,129 (3.78 / 5.8 / 9.3) | 3,955 (3.98 / 6.0 / 9.8) |
| 32 | 4,786 (6.55 / 10.8 / 13.9) | 3,787 (8.36 / 12.0 / 16.4) | 5,177 (6.76 / 10.9 / 17.6) |
| 64 | 4,179 (14.30 / 34.0 / 43.1) | 3,158 (19.81 / 34.5 / 45.3) | 6,343 (9.19 / 18.8 / 84.2) |

**PG relaxed (synchronous_commit=off), 6 legs, hot** — tps (p50 / p99 / p999 ms)

| callers | floor | spi-standard | spi-pro | gen-base | gen-new | remote-standard | remote-pro |
|---|---|---|---|---|---|---|---|
| 1 | 549 (1.81 / 2.1 / 3.0) | 373 (2.65 / 3.3 / 4.9) | 840 (1.17 / 1.4 / 2.6) | 21 (46.93 / 65.8 / 68.5) | 166 (6.33 / 11.2 / 21.3) | 131 (7.74 / 12.3 / 19.5) | 210 (4.54 / 7.6 / 15.9) |
| 2 | 304 (6.96 / 7.8 / 24.2) | 231 (8.83 / 10.0 / 15.7) | 956 (2.05 / 2.5 / 4.2) | 44 (42.83 / 71.4 / 73.5) | 176 (11.81 / 16.1 / 18.8) | — | — |
| 4 | 284 (14.58 / 16.3 / 18.5) | 233 (17.70 / 22.9 / 27.4) | 1,666 (2.37 / 2.9 / 3.6) | 69 (56.01 / 78.5 / 85.9) | 142 (28.37 / 35.9 / 40.6) | 175 (22.95 / 29.3 / 35.0) | 1,641 (2.37 / 3.4 / 4.9) |
| 8 | 265 (28.59 / 80.9 / 118.2) | 206 (34.56 / 123.0 / 178.6) | 2,974 (2.66 / 3.2 / 4.7) | 68 (112.02 / 190.3 / 250.7) | 143 (56.94 / 72.2 / 101.4) | — | — |
| 16 | 220 (40.97 / 720.5 / 6972.8) | 167 (52.48 / 467.3 / 7338.8) | 4,195 (3.78 / 5.5 / 17.0) | 70 (234.66 / 358.9 / 388.9) | 137 (93.22 / 497.0 / 2308.2) | 168 (96.05 / 107.6 / 111.9) | 4,081 (3.82 / 5.2 / 48.0) |
| 32 | 200 (48.24 / 895.3 / 8385.8) | 163 (56.77 / 548.5 / 4845.3) | 6,130 (5.72 / 7.7 / 11.2) | 71 (453.35 / 580.5 / 595.8) | 103 (167.03 / 3906.1 / 13383.5) | — | — |
| 64 | 193 (47.58 / 6207.4 / 7068.3) | 157 (58.70 / 769.3 / 8227.2) | 7,929 (7.31 / 15.3 / 90.2) | 67 (1046.50 / 1782.8 / 1801.7) | 101 (476.67 / 1306.7 / 10493.2) | 144 (345.27 / 2479.4 / 3150.6) | 6,285 (9.60 / 19.6 / 116.9) |

**PG relaxed (synchronous_commit=off), 6 legs, spread** — tps (p50 / p99 / p999 ms)

| callers | floor | spi-standard | spi-pro | gen-base | gen-new | remote-standard | remote-pro |
|---|---|---|---|---|---|---|---|
| 1 | 513 (1.92 / 2.3 / 3.3) | 378 (2.69 / 3.3 / 6.2) | 812 (1.22 / 1.6 / 2.4) | 20 (49.09 / 64.6 / 74.9) | 171 (6.28 / 10.6 / 17.7) | 106 (9.34 / 13.3 / 17.9) | 224 (4.12 / 6.9 / 13.5) |
| 2 | 950 (2.11 / 2.5 / 3.4) | 737 (2.69 / 3.1 / 5.1) | 873 (2.25 / 2.7 / 3.9) | 44 (43.04 / 61.0 / 64.1) | 403 (4.64 / 8.4 / 10.9) | — | — |
| 4 | 1,799 (2.17 / 2.6 / 3.8) | 1,321 (3.00 / 3.5 / 5.3) | 1,389 (2.82 / 3.9 / 5.4) | 86 (45.97 / 58.6 / 63.3) | 832 (4.70 / 6.5 / 8.0) | 862 (4.47 / 7.4 / 12.6) | 1,529 (2.57 / 3.8 / 5.7) |
| 8 | 3,045 (2.60 / 3.2 / 6.2) | 2,368 (3.35 / 3.8 / 5.8) | 2,456 (3.23 / 3.9 / 4.7) | 143 (55.69 / 65.9 / 69.8) | 1,483 (5.27 / 6.1 / 9.7) | — | — |
| 16 | 3,594 (4.35 / 6.5 / 7.8) | 2,904 (5.32 / 8.4 / 10.4) | 3,146 (5.04 / 6.1 / 17.9) | 159 (100.23 / 118.6 / 127.7) | 2,147 (7.35 / 10.2 / 13.8) | 2,537 (6.16 / 9.4 / 14.2) | 2,674 (5.95 / 7.3 / 28.6) |
| 32 | 3,408 (9.21 / 15.4 / 18.8) | 2,695 (11.82 / 16.6 / 22.5) | 3,697 (9.46 / 13.3 / 28.3) | 157 (204.03 / 244.0 / 262.6) | 2,120 (14.88 / 22.1 / 30.9) | — | — |
| 64 | 3,090 (19.40 / 45.6 / 59.7) | 2,238 (28.19 / 47.5 / 60.0) | 4,205 (13.74 / 29.8 / 88.2) | 156 (409.20 / 454.6 / 477.2) | 1,382 (39.53 / 167.1 / 203.5) | 2,091 (29.75 / 55.1 / 87.5) | 3,223 (19.59 / 29.7 / 59.2) |

**PG default (synchronous_commit=on), 2 legs, hot** — tps (p50 / p99 / p999 ms)

| callers | floor | spi-standard | spi-pro | gen-base | gen-new | remote-standard | remote-pro |
|---|---|---|---|---|---|---|---|
| 1 | 226 (4.26 / 9.2 / 10.7) | 195 (5.04 / 10.4 / 13.1) | 209 (4.76 / 9.7 / 11.1) | 19 (51.08 / 68.3 / 72.4) | 183 (5.31 / 11.9 / 17.4) | 111 (8.73 / 15.5 / 24.8) | 116 (8.39 / 14.9 / 30.3) |
| 2 | 227 (8.33 / 16.4 / 20.6) | 209 (9.14 / 16.3 / 18.7) | 227 (8.83 / 15.1 / 17.6) | 45 (42.35 / 63.7 / 73.9) | 210 (9.07 / 16.1 / 19.4) | — | — |
| 4 | 223 (17.10 / 31.3 / 46.4) | 191 (19.58 / 33.2 / 47.7) | 440 (8.97 / 16.3 / 22.3) | 86 (45.31 / 61.0 / 67.3) | 202 (19.33 / 27.5 / 33.3) | 177 (16.84 / 145.5 / 354.2) | 440 (8.44 / 17.0 / 25.3) |
| 8 | 224 (28.52 / 137.8 / 189.0) | 190 (42.07 / 83.4 / 128.1) | 845 (9.30 / 16.5 / 78.6) | 95 (83.16 / 131.2 / 183.6) | 193 (40.93 / 59.0 / 70.8) | — | — |
| 16 | 211 (41.57 / 551.6 / 4984.3) | 191 (46.32 / 685.2 / 3397.8) | 1,621 (10.14 / 16.9 / 18.7) | 95 (181.74 / 253.1 / 280.8) | 183 (79.82 / 271.0 / 403.8) | 173 (17.29 / 1495.9 / 2135.0) | 1,466 (10.34 / 19.0 / 35.2) |
| 32 | 212 (126.21 / 492.1 / 689.0) | 174 (61.89 / 1724.4 / 3563.8) | 3,330 (10.18 / 18.8 / 59.4) | 92 (423.61 / 569.0 / 724.4) | 171 (100.91 / 1561.2 / 9740.3) | — | — |
| 64 | 202 (212.22 / 1463.0 / 1998.9) | 182 (232.11 / 1421.5 / 2045.0) | 7,012 (8.62 / 19.9 / 74.2) | 90 (766.88 / 2081.0 / 2586.3) | 169 (300.08 / 3359.4 / 8691.8) | 159 (167.73 / 2555.8 / 3084.3) | 4,545 (13.99 / 23.6 / 60.0) |

**PG default (synchronous_commit=on), 2 legs, spread** — tps (p50 / p99 / p999 ms)

| callers | floor | spi-standard | spi-pro | gen-base | gen-new | remote-standard | remote-pro |
|---|---|---|---|---|---|---|---|
| 1 | 236 (4.20 / 8.8 / 12.0) | 201 (4.78 / 10.5 / 13.5) | 197 (4.85 / 10.2 / 12.4) | 19 (50.83 / 73.0 / 79.7) | 180 (5.45 / 10.4 / 18.9) | 109 (8.79 / 15.9 / 22.6) | 122 (7.75 / 15.0 / 23.2) |
| 2 | 361 (5.26 / 9.2 / 12.6) | 329 (5.46 / 12.6 / 17.4) | 210 (9.08 / 16.6 / 19.1) | 44 (43.06 / 60.5 / 61.6) | 345 (5.41 / 12.0 / 13.5) | — | — |
| 4 | 707 (5.31 / 11.5 / 13.0) | 671 (5.55 / 11.8 / 17.2) | 447 (8.95 / 15.8 / 20.9) | 88 (44.60 / 56.9 / 61.3) | 646 (5.40 / 11.8 / 14.3) | 503 (7.74 / 12.8 / 15.7) | 371 (10.46 / 18.0 / 23.6) |
| 8 | 1,420 (5.27 / 12.0 / 13.8) | 1,366 (5.39 / 12.0 / 15.5) | 791 (9.96 / 16.8 / 19.0) | 149 (53.17 / 65.7 / 75.4) | 1,281 (5.46 / 12.3 / 15.0) | — | — |
| 16 | 2,690 (5.47 / 11.7 / 74.4) | 2,628 (5.56 / 12.4 / 17.4) | 1,301 (11.96 / 18.9 / 22.4) | 174 (91.34 / 113.8 / 120.7) | 2,774 (5.34 / 11.9 / 15.2) | 2,061 (7.98 / 15.1 / 21.7) | 1,429 (10.93 / 18.6 / 29.9) |
| 32 | 5,006 (5.68 / 13.6 / 62.4) | 3,657 (8.97 / 15.7 / 20.6) | 2,843 (10.42 / 22.4 / 68.2) | 178 (178.06 / 243.3 / 311.9) | 3,214 (9.50 / 19.5 / 30.9) | — | — |
| 64 | 5,919 (10.52 / 20.4 / 68.7) | 4,957 (12.77 / 23.1 / 29.3) | 5,981 (8.65 / 25.5 / 80.0) | 173 (365.28 / 473.5 / 510.5) | 3,300 (10.41 / 86.0 / 122.6) | 4,311 (14.46 / 28.0 / 36.8) | 3,595 (17.80 / 27.3 / 42.5) |

**PG default (synchronous_commit=on), 4 legs, hot** — tps (p50 / p99 / p999 ms)

| callers | floor | spi-standard | spi-pro |
|---|---|---|---|
| 1 | 202 (4.95 / 10.0 / 11.3) | 162 (5.89 / 12.1 / 15.2) | 198 (4.84 / 9.3 / 26.1) |
| 2 | 213 (8.88 / 15.6 / 16.3) | 178 (10.76 / 18.5 / 22.0) | 213 (9.19 / 15.9 / 26.1) |
| 4 | 182 (21.45 / 37.2 / 55.1) | 157 (24.53 / 38.1 / 46.3) | 410 (9.56 / 16.8 / 19.9) |
| 8 | 176 (34.15 / 169.9 / 276.5) | 152 (51.74 / 110.0 / 150.1) | 766 (10.38 / 18.8 / 89.7) |
| 16 | 167 (46.57 / 1321.9 / 6069.2) | 149 (55.70 / 941.9 / 3748.9) | 1,317 (11.68 / 18.5 / 34.8) |
| 32 | 157 (53.25 / 1680.0 / 7369.4) | 144 (67.43 / 2258.3 / 7352.2) | 2,630 (13.72 / 21.0 / 80.5) |
| 64 | 165 (288.00 / 1505.6 / 3162.3) | 137 (355.04 / 1796.1 / 2179.1) | 6,010 (8.87 / 25.3 / 67.4) |

**PG default (synchronous_commit=on), 4 legs, spread** — tps (p50 / p99 / p999 ms)

| callers | floor | spi-standard | spi-pro |
|---|---|---|---|
| 1 | 178 (5.43 / 11.2 / 12.2) | 174 (5.42 / 11.0 / 15.4) | 190 (5.03 / 11.5 / 23.9) |
| 2 | 348 (5.38 / 11.7 / 14.4) | 293 (6.41 / 12.7 / 17.9) | 204 (9.50 / 15.9 / 16.5) |
| 4 | 555 (7.08 / 13.7 / 21.4) | 536 (7.81 / 13.7 / 20.1) | 399 (10.02 / 16.7 / 75.9) |
| 8 | 1,366 (5.32 / 10.0 / 78.1) | 1,232 (5.52 / 12.6 / 23.5) | 801 (9.05 / 18.1 / 26.1) |
| 16 | 2,737 (5.37 / 12.0 / 59.5) | 1,782 (8.89 / 17.0 / 25.4) | 1,153 (13.64 / 26.2 / 77.2) |
| 32 | 3,348 (9.37 / 17.0 / 76.3) | 3,034 (10.01 / 19.2 / 27.1) | 2,403 (12.58 / 26.5 / 80.3) |
| 64 | 3,951 (15.84 / 30.1 / 83.0) | 3,119 (19.98 / 38.1 / 78.2) | 4,491 (12.14 / 31.8 / 85.5) |

**PG default (synchronous_commit=on), 6 legs, hot** — tps (p50 / p99 / p999 ms)

| callers | floor | spi-standard | spi-pro | gen-base | gen-new | remote-standard | remote-pro |
|---|---|---|---|---|---|---|---|
| 1 | 176 (5.79 / 9.7 / 12.9) | 145 (6.58 / 12.5 / 18.8) | 185 (5.15 / 10.9 / 15.0) | 18 (54.51 / 84.2 / 89.6) | 96 (10.38 / 20.0 / 47.7) | 82 (12.00 / 19.4 / 21.1) | 122 (7.99 / 13.7 / 16.1) |
| 2 | 182 (10.76 / 18.0 / 19.7) | 161 (12.10 / 18.6 / 24.1) | 204 (9.37 / 16.4 / 24.4) | 39 (49.62 / 70.5 / 71.4) | 103 (19.32 / 26.6 / 29.9) | — | — |
| 4 | 155 (25.03 / 37.9 / 102.7) | 126 (30.42 / 43.2 / 45.1) | 397 (9.95 / 19.8 / 24.2) | 53 (72.76 / 110.9 / 125.1) | 99 (40.08 / 53.0 / 59.5) | 110 (35.98 / 51.6 / 94.3) | 374 (10.49 / 18.0 / 43.8) |
| 8 | 151 (38.41 / 284.1 / 605.7) | 125 (63.33 / 136.1 / 186.3) | 695 (11.09 / 18.0 / 59.8) | 50 (163.07 / 344.7 / 420.4) | 99 (81.23 / 101.2 / 188.4) | — | — |
| 16 | 133 (51.79 / 846.6 / 6683.5) | 120 (72.17 / 2468.2 / 4838.6) | 1,208 (12.80 / 20.7 / 78.9) | 51 (386.55 / 636.8 / 739.8) | 95 (158.51 / 430.1 / 960.5) | 109 (147.03 / 173.9 / 181.6) | 1,246 (12.63 / 20.6 / 47.1) |
| 32 | 131 (57.77 / 1102.1 / 8042.9) | 114 (77.71 / 1969.6 / 8460.5) | 2,244 (15.64 / 25.0 / 83.8) | 49 (837.46 / 1569.8 / 1592.3) | 83 (211.54 / 2234.2 / 9681.6) | — | — |
| 64 | 133 (74.23 / 3212.0 / 5148.2) | 111 (84.45 / 4155.9 / 5634.6) | 5,038 (10.31 / 34.1 / 97.0) | 49 (131.35 / 3473.1 / 3624.5) | 81 (571.57 / 3286.6 / 8819.2) | 102 (592.87 / 2694.3 / 3678.2) | 2,918 (22.80 / 30.7 / 35.3) |

**PG default (synchronous_commit=on), 6 legs, spread** — tps (p50 / p99 / p999 ms)

| callers | floor | spi-standard | spi-pro | gen-base | gen-new | remote-standard | remote-pro |
|---|---|---|---|---|---|---|---|
| 1 | 154 (6.43 / 10.3 / 13.9) | 137 (7.14 / 14.2 / 33.5) | 201 (4.88 / 10.1 / 12.2) | 17 (57.36 / 84.3 / 87.6) | 97 (10.47 / 21.8 / 49.8) | 73 (13.50 / 19.1 / 21.7) | 123 (7.98 / 13.6 / 32.3) |
| 2 | 317 (6.20 / 12.2 / 14.0) | 248 (7.80 / 13.8 / 15.4) | 156 (11.34 / 24.6 / 33.9) | 40 (48.95 / 65.2 / 74.8) | 191 (10.32 / 16.4 / 17.9) | — | — |
| 4 | 513 (7.78 / 14.6 / 17.6) | 434 (8.48 / 16.7 / 20.8) | 387 (10.21 / 18.3 / 25.4) | 75 (52.19 / 71.2 / 74.4) | 377 (10.64 / 17.3 / 22.2) | 361 (10.76 / 17.3 / 20.0) | 385 (9.50 / 17.9 / 40.3) |
| 8 | 1,297 (5.45 / 11.9 / 60.1) | 770 (9.07 / 20.5 / 23.5) | 736 (10.95 / 17.8 / 20.9) | 129 (61.75 / 73.3 / 78.0) | 802 (10.35 / 16.2 / 18.6) | — | — |
| 16 | 1,891 (8.46 / 15.7 / 66.0) | 1,644 (9.14 / 17.3 / 26.4) | 1,235 (11.26 / 23.0 / 28.6) | 155 (103.70 / 123.4 / 140.4) | 1,318 (12.26 / 18.8 / 26.1) | 1,611 (8.91 / 17.9 / 23.8) | 1,018 (16.41 / 23.3 / 49.9) |
| 32 | 2,840 (10.44 / 20.8 / 87.0) | 2,405 (13.19 / 21.6 / 26.6) | 2,197 (15.05 / 25.0 / 30.6) | 158 (202.84 / 268.5 / 301.4) | 1,947 (16.38 / 25.1 / 31.2) | — | — |
| 64 | 2,953 (20.66 / 46.0 / 91.3) | 2,317 (27.36 / 50.0 / 62.4) | 3,455 (16.57 / 35.8 / 41.6) | 156 (407.33 / 509.2 / 545.1) | 1,936 (31.16 / 89.6 / 126.0) | 2,191 (29.11 / 50.6 / 66.3) | 2,350 (26.50 / 51.3 / 55.4) |
