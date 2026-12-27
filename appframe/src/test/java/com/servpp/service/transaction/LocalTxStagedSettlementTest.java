package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.servpp.service.Service;
import com.servpp.service.ngr.LocalBlocks;
import com.servpp.service.ngr.LocalTx;
import com.servpp.service.ngr.QuantumCall;
import com.servpp.service.ngr.QuantumStores;
import com.servpp.service.quantum.settlement.ProvisionCommand;
import com.servpp.service.quantum.settlement.ProvisionResponse;
import com.servpp.service.quantum.settlement.QuantumDefinition;
import com.servpp.service.quantum.settlement.QuantumSettlementService;
import com.servpp.service.quantum.settlement.SettlementCommand;
import com.servpp.service.quantum.settlement.SettlementKey;
import com.servpp.service.quantum.settlement.SettlementResponse;
import com.servpp.service.quantum.settlement.SettlementResponse.Outcome;
import com.servpp.service.repository.JdbcMembers;
import com.servpp.service.repository.TestRepository;
import com.servpp.service.runtime.AppDdlCatalog;
import com.servpp.service.runtime.FailureClassification;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;

/**
 * A block of a quantum update and ordinary updates in its generated staged form (NGR LocalTx b2-2,
 * {@link LocalBlocks#staged}, quantum stage first): the quantum stage settles through the settlement service before the
 * ordinary stage runs, and a failure of the ordinary stage reverses the settled boundary (rollback = reverse transfers).
 * Ported from SourceTransactionQuantumServiceTest and TransactionFailureHandlingTest, which drove the same stages
 * through hand-written ScenarioStages plans.
 */
public class LocalTxStagedSettlementTest {
    private static final Service RESERVE = service("reserveStock"), SAVE = service("saveReservation");

    private static Service service(String name) {
        return new Service() {
            public String getName() { return name; }
            public Object execute(Object... args) { return null; }
        };
    }

    public static class Stock {
        int available = 10, reserved;
    }

    private final List<String> events = new ArrayList<>();
    private final List<SettlementCommand> settled = new ArrayList<>();
    private final List<SettlementCommand> reversed = new ArrayList<>();
    private Outcome settleOutcome = Outcome.SUCCESS;

    @Rule public final JournalTestDatabase database = new JournalTestDatabase();

    @After public void clear() { QuantumStores.clearLastContext(); }

    private QuantumStores settlementStores() {
        QuantumDefinition definition = new QuantumDefinition(QuantumDefinition.NumberType.LONG, "0", "1000", 0);
        QuantumSettlementService service = new QuantumSettlementService() {
            public String name() { return "ledger"; }
            public Set<Capability> capabilities() { return EnumSet.of(Capability.ONE_PHASE); }
            public SettlementResponse settle(SettlementCommand command) {
                events.add("settle"); settled.add(command);
                return answer(command, SettlementResponse.Operation.SETTLE, settleOutcome);
            }
            public SettlementResponse reverse(SettlementCommand command) {
                events.add("reverse"); reversed.add(command);
                return answer(command, SettlementResponse.Operation.REVERSE, Outcome.SUCCESS);
            }
            public SettlementResponse query(SettlementKey key) { throw new UnsupportedOperationException(); }
            public ProvisionResponse provision(ProvisionCommand command) { throw new UnsupportedOperationException(); }
            private SettlementResponse answer(SettlementCommand command, SettlementResponse.Operation operation, Outcome outcome) {
                return new SettlementResponse(command.key(), command.originalRequestKey(), operation, outcome, Optional.of("1"),
                        outcome == Outcome.BUSINESS_FAILED ? Optional.of(SettlementResponse.FailureReason.of("LOWER_BOUND", "below"))
                                : Optional.empty());
            }
        };
        QuantumStores stores = new QuantumStores();
        stores.setQuantumAccessAdapter(new SettlementQuantumAccessAdapter(service, "ns",
                Map.of("Stock.available", definition, "Stock.reserved", definition)));
        return stores;
    }

    /** The emitted quantum stage: its own LocalTx and quantum frame; the update books its two positions (QuantumCall). */
    private static LocalBlocks.Stage quantumStage(Stock stock) {
        return quantumStage(stock, List.of());
    }

    private static LocalBlocks.Stage quantumStage(Stock stock, List<QuantumInvocationBounds.Bound> bounds) {
        return new LocalBlocks.Stage(TransactionMode.QUANTUM, new Service[]{RESERVE}, () -> stageBlock(TransactionMode.QUANTUM, tx -> {
            QuantumCall q = QuantumCall.open(tx);
            if (q.syncs()) {
                BigDecimal available = q.current("Stock.available", null, BigDecimal.valueOf(stock.available));
                BigDecimal reserved = q.current("Stock.reserved", null, BigDecimal.valueOf(stock.reserved));
                if (available != null) stock.available = available.intValue();
                if (reserved != null) stock.reserved = reserved.intValue();
            }
            int availableBefore = stock.available, reservedBefore = stock.reserved;
            q.restoreOnRollback(() -> { stock.available = availableBefore; stock.reserved = reservedBefore; });
            stock.available -= 2; stock.reserved += 2;
            q.applied();
            q.requireApplied();
            q.book("inventory", "Stock.available", null, stock, "available", BigDecimal.valueOf(availableBefore),
                    BigDecimal.valueOf(stock.available), false, v -> stock.available = v.intValue());
            QuantumInvocationBounds.execute(bounds, () -> q.book("inventory", "Stock.reserved", null, stock, "reserved", BigDecimal.valueOf(reservedBefore),
                    BigDecimal.valueOf(stock.reserved), false, v -> stock.reserved = v.intValue()));
            q.conserve();
        }));
    }

    /** The emitted ordinary stage running {@code body} (its updates' $body calls). */
    private static LocalBlocks.Stage ordinaryStage(Runnable body) {
        return new LocalBlocks.Stage(TransactionMode.AT, new Service[]{SAVE}, () -> stageBlock(TransactionMode.AT, tx -> body.run()));
    }

    interface StageBody { void run(LocalTx tx) throws SQLException; }

    private static void stageBlock(TransactionMode mode, StageBody body) {
        try (LocalTx tx = LocalBlocks.quantumTx();
             LocalBlocks.Quantum q = mode == TransactionMode.QUANTUM ? LocalBlocks.quantum(tx, mode, new String[]{"ledger"}) : null) {
            try {
                body.run(tx);
                SourceTransactionBoundary.assertCommittable();
                if (q != null) q.commit();
                tx.commit();
            } catch (SQLException | RuntimeException | Error failure) {
                tx.fail(failure);
                if (q != null) q.fail(failure);
                throw failure;
            }
        } catch (SQLException sql) { throw new IllegalStateException(sql); }
    }

    private void run(QuantumStores stores, String trace, LocalBlocks.Stage... stages) {
        QuantumStores.with(stores, () -> BusinessTraceContext.execute(trace, () -> {
            LocalBlocks.staged(TransactionPropagation.REQUIRED, new Object[0], stages);
            return null;
        }));
    }

    private LocalBlocks.Stage ordinary(boolean fails) {
        return ordinaryStage(() -> {
            events.add("ordinary");
            if (fails) throw new IllegalStateException("RESERVATION_SAVE_FAILED");
        });
    }

    @Test
    public void quantumSettlesThroughTheServiceBeforeTheOrdinaryWrites() {
        run(settlementStores(), "TRACE-QS-1", quantumStage(new Stock()), ordinary(false));
        assertEquals(List.of("settle", "ordinary"), events);
        assertEquals(SettlementCommand.AtomicGroupShape.NONE, settled.get(0).shape());
        assertEquals("TRACE-QS-1", settled.get(0).key().requestKey());
        assertEquals(List.of("Stock.available", "Stock.reserved"),
                settled.get(0).mutations().stream().map(m -> m.key().attributeId()).toList());
        assertEquals(List.of("-2", "2"), settled.get(0).mutations().stream().map(m -> m.delta()).toList());
    }

    @Test
    public void aLaterStageFailureReversesTheSettledBoundaryThroughTheService() {
        var failure = assertThrows(IllegalStateException.class,
                () -> run(settlementStores(), "TRACE-QS-2", quantumStage(new Stock()), ordinary(true)));
        assertEquals("RESERVATION_SAVE_FAILED", failure.getMessage());
        assertEquals(List.of("settle", "ordinary", "reverse"), events);
        assertEquals("TRACE-QS-2:reversal", reversed.get(0).key().requestKey());
        assertEquals(Optional.of("TRACE-QS-2"), reversed.get(0).originalRequestKey());
        assertEquals(List.of("-2", "2"), reversed.get(0).mutations().stream().map(m -> m.delta()).toList());
        assertTrue(TransactionOutcomes.outcome(failure) != TransactionOutcomes.Outcome.UNKNOWN);
    }

    /** A generated update with a LocalTx body: its repository writes record row images in a SAGA stage. */
    private static final class LocalUpdate implements Service, com.servpp.service.ngr.LocalTxBody {
        public String getName() { return "saveReservationRow"; }
        public Object execute(Object... args) { return null; }
        public void $bodyOf(LocalTx tx, Object[] arguments) { }
    }

    private int reservations(javax.sql.DataSource dataSource) throws SQLException {
        try (var connection = dataSource.getConnection(); var rows = connection.createStatement().executeQuery(
                "select count(*) from spp_object_snapshot where object_type = 'Reservation'")) {
            rows.next();
            return rows.getInt(1);
        }
    }

    @Test
    public void aLaterSagaStageFailureReversesTheQuantumStageAndRestoresTheCommittedLocalStage() throws Exception {
        // A SAGA block of a quantum update and local writes: the quantum stage settles, the local SAGA stage
        // commits its insert, a later SAGA stage fails: reverse transfers for the quantum stage, the inserted row is
        // deleted again by automatic technical compensation, and the outcome is a clean rollback.
        var h2 = new org.h2.jdbcx.JdbcDataSource();
        h2.setURL("jdbc:h2:mem:saga-mix-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var repository = new com.servpp.service.repository.JdbcObjectRepository(new com.servpp.service.repository.JdbcObjectSnapshotStore(h2, value -> {
            try { return json.writeValueAsString(value); } catch (Exception failure) { throw new IllegalStateException(failure); }
        }), json);
        var update = new LocalUpdate();
        var local = new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{update}, () -> {
            try (LocalTx tx = LocalTx.begin(h2)) {
                var writes = repository.on(tx.connection());
                Map<String, Object> row = new java.util.LinkedHashMap<>(Map.of("id", "R1", "qty", 2));
                com.servpp.service.ngr.SagaStageImages.beforeWrite(tx, update, writes, "Reservation", "R1", row);
                writes.insert("Reservation", "R1", row);
                events.add("local");
                tx.commit();
            } catch (SQLException sql) { throw new IllegalStateException(sql); }
        });
        var later = new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{SAVE}, () -> {
            events.add("later");
            throw new IllegalStateException("LATER_SAGA_STAGE_FAILED");
        });
        var failure = assertThrows(IllegalStateException.class,
                () -> run(settlementStores(), "TRACE-QS-9", quantumStage(new Stock()), local, later));
        assertEquals("LATER_SAGA_STAGE_FAILED", failure.getMessage());
        assertEquals(List.of("settle", "local", "later", "reverse"), events);
        assertEquals(List.of("-2", "2"), reversed.get(0).mutations().stream().map(m -> m.delta()).toList());
        assertEquals("the committed local stage is compensated", 0, reservations(h2));
        assertEquals(0, failure.getSuppressed().length);
        assertEquals(TransactionOutcomes.Outcome.ROLLED_BACK, TransactionOutcomes.outcome(failure));
    }

    /** A generated LOCAL update whose repository is on {@code source} (the staged block holds one LocalTx there). */
    private static final class SharedUpdate implements Service, com.servpp.service.ngr.LocalTxBody,
            com.servpp.service.repository.RepositoryWriteRuleProvider {
        private final javax.sql.DataSource source;
        SharedUpdate(javax.sql.DataSource source) { this.source = source; }
        public String getName() { return "saveReservationLocal"; }
        public Object execute(Object... args) { return null; }
        public void $bodyOf(LocalTx tx, Object[] arguments) { }
        public Set<String> repositoryFootprint(Object[] arguments) { return Set.of(); }
        public void configureRepositoryWrites(Supplier<com.servpp.service.repository.ObjectRepository> repository) { }
        public Object getRepositoryTransactionResource() { return source; }
    }

    /** The emitted LOCAL stage: one insert of Reservation R1 on {@code h2}. */
    private LocalBlocks.Stage localInsert(javax.sql.DataSource h2) {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var repository = new com.servpp.service.repository.JdbcObjectRepository(new com.servpp.service.repository.JdbcObjectSnapshotStore(h2, value -> {
            try { return json.writeValueAsString(value); } catch (Exception failure) { throw new IllegalStateException(failure); }
        }), json);
        return new LocalBlocks.Stage(TransactionMode.LOCAL, new Service[]{new SharedUpdate(h2)}, () -> {
            try (LocalTx tx = LocalTx.begin(h2)) {
                repository.on(tx.connection()).insert("Reservation", "R1", new java.util.LinkedHashMap<>(Map.of("id", "R1", "qty", 2)));
                events.add("local");
                tx.commit();
            } catch (SQLException sql) { throw new IllegalStateException(sql); }
        });
    }

    private static javax.sql.DataSource h2(String name) {
        var h2 = new org.h2.jdbcx.JdbcDataSource();
        h2.setURL("jdbc:h2:mem:" + name + "-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        return h2;
    }

    @Test
    public void aQuantumAndLocalMixRollsBackTheLocalStageAndReversesTheQuantumStage() throws Exception {
        // ngr-staged-mixed: the LOCAL stage runs after the quantum stage but does not commit on its own; a later stage
        // fails: reverse transfers for the quantum stage, the LOCAL insert is rolled back (it was never committed),
        // and the outcome is a clean rollback (was COMMITTED_STAGE_COMPENSATION_REQUIRED / UNKNOWN).
        var h2 = h2("local-mix");
        int[] visible = {-1};
        var later = new LocalBlocks.Stage(TransactionMode.AT, new Service[]{SAVE}, () -> {
            events.add("later");
            try { visible[0] = reservations(h2); } catch (SQLException sql) { throw new IllegalStateException(sql); }
            throw new IllegalStateException("LATER_STAGE_FAILED");
        });
        var failure = assertThrows(IllegalStateException.class,
                () -> run(settlementStores(), "TRACE-QS-10", quantumStage(new Stock()), localInsert(h2), later));
        assertEquals("LATER_STAGE_FAILED", failure.getMessage());
        assertEquals(List.of("settle", "local", "later", "reverse"), events);
        assertEquals("the LOCAL write is not committed before the block ends", 0, visible[0]);
        assertEquals(0, reservations(h2));
        assertEquals(0, failure.getSuppressed().length);
        assertEquals(TransactionOutcomes.Outcome.ROLLED_BACK, TransactionOutcomes.outcome(failure));
    }

    @Test
    public void aQuantumAndLocalMixCommitsTheLocalStageAfterTheSettlement() throws Exception {
        var h2 = h2("local-mix-ok");
        run(settlementStores(), "TRACE-QS-11", quantumStage(new Stock()), localInsert(h2));
        assertEquals(List.of("settle", "local"), events);
        assertEquals(1, reservations(h2));
        assertTrue(reversed.isEmpty());
    }

    /** The generated if-block of ordinary updates runs inside the ordinary stage, after the settlement. */
    private LocalBlocks.Stage conditional(boolean taken, boolean fails) {
        return ordinaryStage(() -> {
            events.add("ordinary");
            if (taken) {
                events.add("conditional");
                if (fails) throw new IllegalStateException("CONDITIONAL_WRITE_FAILED");
            }
        });
    }

    @Test
    public void aConditionalBlockOfTheBoundaryRunsAfterTheQuantumSettlementAndTheOrdinaryWrites() {
        run(settlementStores(), "TRACE-QS-4", quantumStage(new Stock()), conditional(true, false));
        assertEquals(List.of("settle", "ordinary", "conditional"), events);
    }

    @Test
    public void aConditionalBlockThatIsNotTakenWritesNothing() {
        run(settlementStores(), "TRACE-QS-5", quantumStage(new Stock()), conditional(false, false));
        assertEquals(List.of("settle", "ordinary"), events);
    }

    @Test
    public void aFailingConditionalBlockReversesTheSettledBoundary() {
        var failure = assertThrows(IllegalStateException.class,
                () -> run(settlementStores(), "TRACE-QS-6", quantumStage(new Stock()), conditional(true, true)));
        assertEquals("CONDITIONAL_WRITE_FAILED", failure.getMessage());
        assertEquals(List.of("settle", "ordinary", "conditional", "reverse"), events);
    }

    /** Also aFirstStageRefusalIsACleanRollbackInEveryMode: a refused settlement is a clean rollback before any write. */
    @Test
    public void aBoundRejectionFromTheServicePrecedesTheOrdinaryWritesAndIsACleanRollback() {
        settleOutcome = Outcome.BUSINESS_FAILED;
        var failure = assertThrows(QuantumServiceOutcomeException.class,
                () -> run(settlementStores(), "TRACE-QS-3", quantumStage(new Stock()), ordinary(false)));
        assertEquals(Outcome.BUSINESS_FAILED, failure.getOutcome());
        assertEquals(List.of("settle"), events);
        assertEquals(TransactionOutcomes.Outcome.ROLLED_BACK, TransactionOutcomes.outcome(failure));
    }

    /** A calculation writing ordinary, globally keyed members and their owner links on one connection. */
    private LocalBlocks.Stage addMembers(QuantumStores stores, String... ownerAndKey) throws SQLException {
        var source = database.open();
        stores.setQuantumStores(new JdbcQuantumJournalStore(source), stores.getQuantumAccessAdapter());
        try (var connection = source.getConnection(); var sql = connection.createStatement()) {
            sql.execute("create table \"BLOCKS\" (\"CODE\" varchar(40) primary key, spp_version bigint not null)");
            sql.execute("create table links (owner_key varchar(40), member_key varchar(40), sort_key varchar(40),"
                    + " ordinal bigint generated by default as identity, primary key(owner_key, member_key))");
        }
        var schema = new java.util.Properties();
        schema.setProperty("tables", "blocks");
        schema.setProperty("table.blocks.businessType", "Block");
        schema.setProperty("table.blocks.primaryKeys", "code");
        schema.setProperty("table.blocks.columns", "code");
        schema.setProperty("table.blocks.column.code.type", "VARCHAR");
        var table = TestRepository.tables(AppDdlCatalog.fromProperties(schema)).get("Block");
        return new LocalBlocks.Stage(TransactionMode.SAGA, new Service[0], () -> {
            try (LocalTx tx = LocalTx.begin(source)) {
                for (int i = 0; i < ownerAndKey.length; i += 2) {
                    var members = new JdbcMembers<Map<String, String>>(table, "links", ownerAndKey[i],
                            m -> m.get("code"), m -> m.get("code"), List.of(), (m, b) -> {}, List.of("links"), null, true);
                    JdbcMembers.change(members, Map.of("code", ownerAndKey[i + 1]), true, null, null, null);
                }
                tx.commit();
            } catch (SQLException sql) { throw new IllegalStateException(sql); }
        });
    }

    private static List<String> rows(QuantumStores stores, String query) throws SQLException {
        var source = ((JdbcQuantumJournalStore) stores.getQuantumJournalStore()).getDataSource();
        try (var connection = source.getConnection(); var sql = connection.createStatement();
             var result = sql.executeQuery(query)) {
            List<String> rows = new ArrayList<>();
            while (result.next()) rows.add(result.getString(1));
            return rows;
        }
    }

    @Test
    public void aDefinitiveSettleRefusalCannotHideAnEarlierCompensationConflict() throws SQLException {
        settleOutcome = Outcome.BUSINESS_FAILED;
        var stores = settlementStores();
        var saga = addMembers(stores, "shelf", "X");
        var quantum = quantumStage(new Stock());
        var refuse = new LocalBlocks.Stage(TransactionMode.QUANTUM, quantum.updates(), () -> {
            var source = ((JdbcQuantumJournalStore) stores.getQuantumJournalStore()).getDataSource();
            try (var connection = source.getConnection(); var sql = connection.createStatement()) {
                assertEquals(1, sql.executeUpdate("update \"BLOCKS\" set spp_version = 42 where \"CODE\" = 'X'"));
            } catch (SQLException sql) { throw new IllegalStateException(sql); }
            quantum.body().run();
        });
        var failure = assertThrows(QuantumServiceOutcomeException.class, () -> run(stores, "failed-stage", saga, refuse));
        assertEquals(Outcome.BUSINESS_FAILED, failure.getOutcome());
        assertEquals(List.of("settle"), events);
        assertTrue(java.util.Arrays.stream(failure.getSuppressed()).anyMatch(
                cause -> cause.getMessage().startsWith("SAGA_COMPENSATION_CONFLICT: Block:X")));
        assertEquals(List.of("42"), rows(stores, "select spp_version from \"BLOCKS\" where \"CODE\" = 'X'"));
        assertEquals(List.of("X"), rows(stores, "select member_key from links where owner_key = 'shelf'"));
        assertEquals(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
        assertEquals(FailureClassification.Kind.OUTCOME_UNKNOWN, FailureClassification.classify(failure));
        var result = new TransactionFailureHandlingTest.ResultInfo();
        assertEquals(failure, assertThrows(QuantumServiceOutcomeException.class, () ->
                TransactionFailureHandling.execute(result, new TransactionFailureHandlingTest.Agreement(),
                        () -> { throw failure; }, () -> {})));
        assertEquals("RECOVERY_REQUIRED", result.getFailure().getRecoveryStatus());
        assertEquals(Boolean.FALSE, result.getHandled());
    }

    @Test
    public void compensationSeparatesColonsInOwnerAndMemberKeys() throws SQLException {
        var stores = settlementStores();
        var saga = addMembers(stores, "A", "B:C", "A:B", "C");
        var later = ordinaryStage(() -> {
            try {
                assertEquals(List.of("B:C", "C"), rows(stores, "select \"CODE\" from \"BLOCKS\" order by \"CODE\""));
                assertEquals(List.of("B:C"), rows(stores, "select member_key from links where owner_key = 'A'"));
                assertEquals(List.of("C"), rows(stores, "select member_key from links where owner_key = 'A:B'"));
            } catch (SQLException sql) { throw new IllegalStateException(sql); }
            throw new IllegalStateException("LATER_STAGE");
        });
        var failure = assertThrows(IllegalStateException.class, () -> run(stores, "two-shelves", saga, later));
        assertEquals("LATER_STAGE", failure.getMessage());
        assertEquals(0, failure.getSuppressed().length);
        assertEquals(TransactionOutcomes.Outcome.ROLLED_BACK, TransactionOutcomes.outcome(failure));
        assertEquals(List.of(), rows(stores, "select \"CODE\" from \"BLOCKS\""));
        assertEquals(List.of(), rows(stores, "select member_key from links where owner_key = 'A'"));
        assertEquals(List.of(), rows(stores, "select member_key from links where owner_key = 'A:B'"));
    }

    @Test
    public void spentReservationRejectsAutomaticReversalAndNotifiesRecovery() throws SQLException {
        var store = new JdbcQuantumJournalStore(database.open(), "journal", "quantum_values", "text");
        store.seedCurrentValue("inventory", "Stock.available", BigDecimal.TEN);
        store.seedCurrentValue("inventory", "Stock.reserved", BigDecimal.ZERO);
        var stores = new QuantumStores();
        stores.setQuantumJournalStore(store);
        var stock = new Stock();
        var bounded = quantumStage(stock, List.of(new QuantumInvocationBounds.Bound(stock, "reserved",
                BigDecimal.ZERO, null, null)));
        var failure = assertThrows(IllegalStateException.class, () -> run(stores, "TRACE-SPENT", bounded, ordinaryStage(() -> {
            var spent = new QuantumEntanglementBoundary("spend", List.of("ledger"));
            spent.addRecord(new QuantumConservationRecord("inventory", "Stock.reserved", BigDecimal.TWO,
                    BigDecimal.TWO.negate(), BigDecimal.ZERO));
            spent.addRecord(new QuantumConservationRecord("inventory", "Stock.used", BigDecimal.ZERO,
                    BigDecimal.TWO, BigDecimal.TWO));
            spent.markCommitted();
            SourceTransactionBoundary.executeStage(TransactionMode.QUANTUM, () ->
                    store.append(TransactionContext.reversal("spend", null, List.of("ledger"), store), spent));
            assertEquals(0, store.findCurrentValue("Stock.reserved").orElseThrow().signum());
            throw new IllegalStateException("RESERVATION_SAVE_FAILED");
        })));
        assertEquals("RESERVATION_SAVE_FAILED", failure.getMessage());
        assertEquals(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
        assertTrue(java.util.Arrays.stream(failure.getSuppressed()).anyMatch(QuantumBoundRejection.class::isInstance));
        assertTrue(SagaLogManager.getStore().findAll().stream().anyMatch(entry ->
                "TRACE-SPENT".equals(entry.globalSerialNumber()) && "RECOVERY_REQUIRED".equals(entry.status())
                        && entry.recoveryPayload() != null));
        assertEquals(8, store.findCurrentValue("Stock.available").orElseThrow().intValueExact());
        assertEquals(0, store.findCurrentValue("Stock.reserved").orElseThrow().signum());
        assertEquals(2, store.findCurrentValue("Stock.used").orElseThrow().intValueExact());
        assertEquals(4, store.findAll().size());
    }

    /**
     * Was TransactionFailureHandlingTest.sourcePlanActuallyReversesCommittedQuantumBeforeEnteringFail: with the local
     * JDBC journal, the committed quantum stage is reversed in the store before the fail block runs.
     */
    @Test
    public void theCommittedQuantumStageIsReversedBeforeTheFailBlockRuns() throws SQLException {
        var store = new JdbcQuantumJournalStore(database.open(), "journal", "quantum_values", "text");
        store.seedCurrentValue("inventory", "Stock.available", BigDecimal.TEN);
        store.seedCurrentValue("inventory", "Stock.reserved", BigDecimal.ZERO);
        QuantumStores stores = new QuantumStores();
        stores.setQuantumJournalStore(store);
        Supplier<BigDecimal> available = () -> store.findCurrentValue("Stock.available").orElseThrow();
        var result = new TransactionFailureHandlingTest.ResultInfo();
        TransactionFailureHandling.execute(result, new TransactionFailureHandlingTest.Agreement(),
                () -> run(stores, "TRACE-FAIL-1", quantumStage(new Stock()), new LocalBlocks.Stage(TransactionMode.AT,
                        new Service[]{SAVE}, () -> stageBlock(TransactionMode.AT, tx -> {
                            assertEquals(0, new BigDecimal("8").compareTo(available.get()));
                            // the emitted call site records the failing update (TxEmit recordOrigin)
                            var failure = new IllegalStateException("RESERVATION_SAVE_FAILED");
                            TransactionFailureHandling.recordOrigin(failure, "saveReservation", "records", "EXECUTION");
                            throw failure;
                        }))),
                () -> {
                    assertEquals("REVERSED", result.getFailure().getRecoveryStatus());
                    assertEquals("saveReservation", result.getFailure().getServiceName());
                    assertEquals(0, BigDecimal.TEN.compareTo(available.get()));
                    assertEquals(0, BigDecimal.ZERO.compareTo(store.findCurrentValue("Stock.reserved").orElseThrow()));
                });
        assertTrue(result.getHandled());
    }

    /**
     * native-fail-restore C10: the same reversed staged plan (RecoveryStatus REVERSED) puts the
     * scenario participants back to their values at transaction entry before the fail block runs.
     */
    @Test
    public void aReversedStagedPlanRestoresTheParticipantsBeforeTheFailBlockRuns() throws SQLException {
        var store = new JdbcQuantumJournalStore(database.open(), "journal", "quantum_values", "text");
        store.seedCurrentValue("inventory", "Stock.available", BigDecimal.TEN);
        store.seedCurrentValue("inventory", "Stock.reserved", BigDecimal.ZERO);
        QuantumStores stores = new QuantumStores();
        stores.setQuantumJournalStore(store);
        Supplier<BigDecimal> available = () -> store.findCurrentValue("Stock.available").orElseThrow();
        var result = new TransactionFailureHandlingTest.ResultInfo();
        var tally = new TransactionFailureHandlingTest.Tally();
        tally.setVisited(3L);
        TransactionFailureHandling.execute(result, tally, new Object[]{tally},
                () -> run(stores, "TRACE-FAIL-1", quantumStage(new Stock()), new LocalBlocks.Stage(TransactionMode.AT,
                        new Service[]{SAVE}, () -> stageBlock(TransactionMode.AT, tx -> {
                            assertEquals(0, new BigDecimal("8").compareTo(available.get()));
                            tally.setVisited(4L);
                            // the emitted call site records the failing update (TxEmit recordOrigin)
                            var failure = new IllegalStateException("RESERVATION_SAVE_FAILED");
                            TransactionFailureHandling.recordOrigin(failure, "saveReservation", "records", "EXECUTION");
                            throw failure;
                        }))),
                () -> {
                    assertEquals("REVERSED", result.getFailure().getRecoveryStatus());
                    assertEquals(Long.valueOf(3), tally.getVisited());
                    assertEquals("saveReservation", result.getFailure().getServiceName());
                    assertEquals(0, BigDecimal.TEN.compareTo(available.get()));
                    assertEquals(0, BigDecimal.ZERO.compareTo(store.findCurrentValue("Stock.reserved").orElseThrow()));
                });
        assertTrue(result.getHandled());
    }
}
