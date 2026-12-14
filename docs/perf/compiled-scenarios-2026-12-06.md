# Compiled S++ scenarios: end-to-end performance (2026-12-06)

The scenario variants use generated S++ code from the same SPP, APP and PHY inputs. The harness runs
the application JVM and PostgreSQL on separate CPU sets. The gated matrix checks for contention around each run.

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
  - For txnadd and GENAPP, the floor is the bare validation logic in memory,.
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

## Root causes and fixes

All fixes are in the generator or the runtime (the APP/PHY platform layer), one focused commit each.

| Commit (rebased) | Fix | Cause removed |
|---|---|---|
| 7719b9c | Textual identities bound to integral APP key columns as numbers | PG rejected `integer = varchar` in the row lock (correctness; needed for any PG run) |
| 1e805d5, f91007f | HikariCP pool for URL-named PHY JDBC resources. PHY `connectionPool` (default true) / `connectionPoolMaxSize` (default 32, `-Dspp.jdbc.pool.maxSize`). A data source constructed directly stays unpooled | One physical connection per transaction: TCP + auth on PG; at 64 callers PG ran out of connections |
| 2a43846 | No saga `DONE` row for readonly scenarios (template) | An extra write transaction on its own connection for every readonly call |
| c596c0d | Per-class traversal plans in `CurrentObjectContext` (ClassValue) | `getMethods()` + `setAccessible` per object per call |
| d09b249 | Quantum endpoint identity resolved once per execution | Re-resolved 2–3× per attribute |
| 9fe124e | APP row rewrite = `UPDATE`, then `INSERT` only if absent | `DELETE` + `INSERT` for every rewrite |
| 57fc553, 3e2d919 | Role-binding plans, class facts, scalar-getter skip, and precomputed role paths in `GeneratedRoleIdentityContextBinder` | The acctupd profile showed time in streams, `getSimpleName`, and reflective reads of every scalar getter |
| 3152b46 | Skip the empty quantum journal batch | H2 builds an `SQLException` for an empty `executeBatch` |

## Observations

- JDBC connection pooling avoids physical connection setup on each call and reduces connection exhaustion under load.
- Read-only paths avoid the scenario-completion write. The captured txnadd and GENAPP inquiry cases exercise in-memory logic.
- Remaining work in acctupd includes role binding, participant snapshot copying, JDBC statement parsing and row I/O.
- The PostgreSQL commit setting changes whether each transaction waits for its WAL flush.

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

Profiles:

- Pass `-Dprofstart="<asprof> -d 10 -e cpu -i 200us -o collapsed -f out.txt PID"` to `run.sh`. It starts async-profiler 4.2 after the global warm-up.
- `prof.py` summarises self and inclusive frames.

## Not measured

- **OPEX wallet/profile (opex2spp b42615f, Basic-executed path).** The wallet REST target harness (`target-adapter/WalletRestTargetTest`) registers an in-process QService `SequencerCluster` (`OqeClusters.register`) before `GeneratedApplicationDeployment.install(runtime, "opexApp")`. It also needs the pinned upstream oracle and the full qservice `spp-oqe` build (`run-wallet-rest.sh`). A Basic-only load harness for it did not fit the time box. Left for a follow-up.
- **XBOD deposit/lending.** Only the cobol2java difftest harness exists (per-program oracle comparison); there is no runnable load harness with a PHY/APP deployment. Not measured.
