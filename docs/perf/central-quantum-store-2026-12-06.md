# Central quantum store: JDBC floor, standard and pro editions, and the generated path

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
    controlled by the database durability setting.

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

Each blocking hand-off can add scheduling and wake-up time. A remote call adds hand-offs through the
client, HTTP server and store. H2's in-process path still pays for the MVStore commit.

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

The standard store pools connections and removes redundant statements and locks. The pro edition adds
group commit across transactions, in-memory balances, netting and the remote service.

The two generated variants:
- `gen-base` is origin/main before the fixes, running code generated by that version.
- `gen-new` is perf/central-store with all of the fixes merged, with CardDemo regenerated by the merged compiler.

## 5. Benchmark method and observations

The harness warms up each workload and runs both hot and spread positions. In the hot case every command
uses the same position. The spread case chooses positions uniformly at random. The harness checks that
transactions are balanced, the total is conserved, and each balance equals the seed plus journal deltas.
Separate CPU sets isolate the client, database and remote server. CPU and I/O samples help detect contention
between runs.

- Generated requests add hydration, snapshots and scenario bookkeeping around the settlement call.
- The JDBC floor and standard store serialize hot positions on row locks held across round trips. The pro
  committer can apply multiple commands to a hot position in memory and persist the batch in one transaction.
- For spread positions with few callers, the committer queue adds a hand-off and parallel JDBC connections
  can finish sooner. With more concurrent callers, the pro edition can amortize that hand-off and the commit.
- Remote mode uses HTTP/1.1 with `spp-qservice-logical/1` and adds network and scheduling work to each call.

## 6. Reproduce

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
