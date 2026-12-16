# PostgreSQL quantum journal upgrade

Before starting an application with the updated JDBC quantum journal, apply the
[migration](../appframe/src/main/resources/db/postgresql/quantum-journal-reversal-bounds.sql)
to each existing journal as its owner or a migration role with the required
`ALTER TABLE` privilege. Stop the application's journal writers for the upgrade.
For the default `public.quantum_journal` table, run this from the repository root.

```sh
PGOPTIONS='-c search_path=public' psql "$DATABASE_URL" -v ON_ERROR_STOP=1 \
  -f appframe/src/main/resources/db/postgresql/quantum-journal-reversal-bounds.sql
```

Use the application's schema in `search_path`. For a custom PHY `journalTable`,
replace `quantum_journal` in the statement with the configured table name. The
single `ALTER TABLE` can be run again safely. The JDBC store's existing schema
initialization can also add the columns when the application runs with the
required DDL permissions. New journals create both columns at initialization.

The migration adds nullable `minimum_value` and `maximum_value` columns with no
defaults or backfill. Existing rows and balances are preserved. A settlement
command that tries to reverse a journal entry without both original bounds
returns `BUSINESS_FAILED` with `ORIGINAL_BOUNDS_MISSING`. A recovery payload
that already contains the original bounds follows the existing recovery path.

Run the reversal and upgrade tests against a disposable PostgreSQL database.
The test role must be able to create schemas. Set the user and password with
`-Dspp.test.postgres.user` and `-Dspp.test.postgres.password` if needed.

```sh
mvn -pl appframe -am -Dsurefire.failIfNoSpecifiedTests=false   -Dtest='JournalQuantumSettlementTest,LocalTxStagedSettlementTest#spentReservationRejectsAutomaticReversalAndNotifiesRecovery+theCommittedQuantumStageIsReversedBeforeTheFailBlockRuns,QuantumStoreTransferTest#plainAndStagedTransfersRejectDistinctObjectsWithTheSameResolvedPosition'   -Dspp.test.postgres.url='jdbc:postgresql://host:port/db' test
```
