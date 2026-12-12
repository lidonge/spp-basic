# S3 (repository DAO) handoff

Branch `ngr/s3`. Stage 1 is accepted: generated `<Entity>Table extends TableOps` plus `<Domain>Tables`; `JdbcAppDdlObjectTableReader/Writer` are deleted. Gates: bank-deposit 90 and petstore 73 green; reactor `mvn install` green (appframe 835 tests).

## Build rules
Epyc clone `~/sppj/work/ngr-s3`, private maven repo `~/sppj/work/m2-s3` (`-Dmaven.repo.local`). Scripts `~/sppj/work/s3-scripts/{sync,gate}.sh` (the gate script runs `clean`; without it stale generated sources hide generator changes).

## Stage 2 open items, in coordinator order
1. Remove `META-INF/spp/repo-tables.list` (written in `RepositoryTableGenerator.generate`) and `TableRegistry.load()` (read in `LocalGeneratedServiceRuntime.applyCatalogAppDdlSchemas`, `useTables(...)`). `<App>Application` (S7, AppWiringEmit) must `new <Domain>Tables().tables()` and call `JdbcObjectRepository.useTables(...)`. Needs the S7 owner.
2. `TableOps.rows/rowsWhere/selectSql` assemble SQL per call (cached by shape). Emit one constant per query shape from the generated rules instead.
3. `JdbcAppDdlSchemaManager.ensureTables(catalog)` creates tables from the catalog. Emit DDL constants into the generated table classes.
4. `JdbcObjectRepository.populateForeign` and `TableOps.factsOf` use Jackson for models of another class than the table's model (another domain's view of the same business type). Replace with S4's SppModel `convert()`.
5. Generated code asks `TableOps.isPlatformKey(type, column)` at run time for owners in another domain's catalog (`RepositoryTableGenerator.keyTest`). Decide it at generation time (needs the merged catalog across domains).
6. `RepositoryHydratingServiceProxy`, `RepositoryWriteSession`, the rule providers (`getRepositoryHydrationRules`, `RepositoryWriteRule`) and `RepositoryParticipantSnapshots` still drive hydration and writes by metadata and reflection. Emit hydration and write-session code into the services against the C0 `TxEmit`/`LocalTx` contract, then delete them.

## Not yet run
dm-run.sh (credit card, CardDemo, GENAPP), OPEX `run.sh all` and `run-combined.sh` (2783 = 2728 exact + 55 classified), Spring/TS parity, PostgreSQL.

## Test-only generic code
`appframe/src/test/.../TestRepository` builds `TableOps` from ad hoc catalogs for the repository tests. Remove it when item 6 lands and those tests go through the generator.
