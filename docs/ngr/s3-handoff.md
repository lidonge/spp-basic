# S3 (repository DAO) handoff

Branch `ngr/s3`. Stage 1 is accepted: generated `<Entity>Table extends TableOps` plus `<Domain>Tables`; `JdbcAppDdlObjectTableReader/Writer` are deleted. Gates: bank-deposit 90 and petstore 73 green; reactor `mvn install` green (appframe 835 tests).

## Build rules
Epyc clone `~/sppj/work/ngr-s3`, private maven repo `~/sppj/work/m2-s3` (`-Dmaven.repo.local`). Scripts `~/sppj/work/s3-scripts/{sync,gate}.sh` (the gate script runs `clean`; without it stale generated sources hide generator changes).

## Stage 2 state
1. Transitional, per S7b: the old runtime still loads `META-INF/spp/repo-tables.list` via `TableRegistry.load()` and dies with it. `RepoEmit.applicationRepositoryStatements(domains, basePackage, dataSourceExpr, repoExpr)` is the hook S7 emits into `<App>Application` (creates every domain's tables, `useTables`). Tell S7b when the `JdbcObjectRepository` constructor changes.
2. Done for fixed shapes: each table emits `SELECTS` (by key, by key for update, all rows) rendered at generation time. Predicate query shapes still render once per shape at run time (cached): possible follow-up.
3. Done: `RepositoryDdl` renders `DDL`/`DDL_POSTGRES` per table; `TableOps.createTables` runs them. `JdbcAppDdlSchemaManager` moved to appframe tests (fixture).
4. Done: tables emit typed readers/writers for every other domain's class with the same name (`createView`, `rv<k>_<i>`/`wv<k>_<i>`); Jackson `factsOf`/`populateForeign` removed. `TableOps.factOf(Map)` keeps the Map-fact path. Association columns that hold the APP-only identity of the associated type (`holder_accountrowid`, `trial_buyer_accountrowid`) are emitted (`nestedPlatformKey`): stage 1 had left them unread.
5. Done: `foreignPlatformKey` decides at generation time; `isPlatformKey` removed.
6. Reads done: services emit `$SPP_HYDRATION_RULES` and `$SPP_READS` plans (typed key readers, typed member writers) and call `RepositoryReads.hydrate` first in the body (`{{repositoryReadStatement}}`). `RepositoryHydratingServiceProxy` now only holds the rule records plus `directRepository`; the proxy machinery lives in the test fixture `TestHydratingProxy`. Writes: see "Writes (S3-writes)" below.
7. Storage identity accessor (asked by S1): every native model implements `StorageIdentified` (`RepoEmit.modelIdentityTemplate`), a private field `RepositoryParticipantSnapshots` keeps equal to `objectIdentity(model, ownType)` (synced on every baseline change, checkpoint restore and scope exit). Generated tables and key readers use `m.sppStorageIdentity()`; S1 switches its quantum prologue to `RepoEmit.storageIdentity(var)`.

## Coverage of the stage-1 deleted tests
`sdk-tools/basic-cli/.../GeneratedRepositoryTablesTest` generates one S++/APP sample, compiles it and runs the repository on the generated tables on H2 (no `TestRepository`).

## Gate results (e0c9d469 on ngr/main 548072c8)
Full reactor `mvn install` green; petstore 73, bank-deposit 90; `.spp` diff empty. GENAPP 842/842, CardDemo 3481/3481, medusa 66/39 (the same 39 failures as the 12-11 baseline). Spring and TS outputs for petstore and bank-deposit byte-identical to ngr/main. Bench (`RepositoryReadBench`, `-Ds3.bench=true`, ABAB vs ngr/main, relative only): repository find by key faster, keyed-read scenario not slower (long runs: s3 min 17.0-17.2 us vs base 18.2-21.3 us). OPEX: in-repo `scripts/verify-opex-r2.sh` 14 cases / 58 commands match (s2-fok-rejection = recorded difference, as before). The 82-suite release harness (2783 checkpoints) cannot run on current Basic: its pinned opex.spp (basic 998e991) fails the A-369 syntax at opex.spp:134 before any S3 code runs. Unported from the stage-1 tests: the remote-adapter physical variant, and "no email in the snapshot payload" (needs the APP queryService reference-only mode).

## Test-only generic code
`appframe/src/test/.../TestRepository` builds `TableOps` from ad hoc catalogs for the repository tests. Remove it when item 6 lands and those tests go through the generator.

## Writes (S3-writes, branch ngr/s3-writes)
Generated services no longer build `RepositoryWriteRule` lists. `RepoWriteEmit` (lang) emits typed writes per rule: object id from typed getter chains, typed key canonicalisation, `insert`/`insertIfAbsent`/`save`/`delete`/`updateFromRead`/`compareAndSet`, version baselines and checks, blank-key constants, argument projection and owned-role writes. Entry points in appframe: `RepositoryWrites` (open, target, members, key, id, storageIdentity, performer, sameIdentity, nextVersion, baseline, `Seed`/`SeedProvider`); generated per service: `repositoryFootprint(Object[])` (used by `DefaultTransactionManager`) and `repositorySeeds()` (used only by the test runner `SppTestRun.given`). Stored-fact projection is `StoredFacts` driven by generated `TableOps` overrides (`excludedFacts`, `snapshotFacts`, `queried`, `platformKeyed`, `objectKeyed`, `referenceKeys`, `keyFacts`). Deleted: `RepositoryWriteSession`, `RepositoryWriteRule`, `ParticipantStorageFacts`, `ParticipantStorageKeys`, `ParticipantRolePersistence` (RoleEmit no longer emits `ownedRolePersistenceStatement`). The old session/rule/key resolver survive only as appframe test fixtures (`TestWriteSession`, `TestWriteRule`, `TestStorageKeys`).
