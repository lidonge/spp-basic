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
            q.book("inventory", "Stock.reserved", null, stock, "reserved", BigDecimal.valueOf(reservedBefore),
                    BigDecimal.valueOf(stock.reserved), false, v -> stock.reserved = v.intValue());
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

    /**
     * Was TransactionFailureHandlingTest.sourcePlanActuallyReversesCommittedQuantumBeforeEnteringFail: with the local
     * JDBC journal, the committed quantum stage is reversed in the store before the fail block runs.
     */
    @Test
    public void theCommittedQuantumStageIsReversedBeforeTheFailBlockRuns() {
        var source = new com.servpp.service.jdbc.DriverManagerJdbcDataSource("org.h2.Driver",
                "jdbc:h2:mem:staged_fail_reversal_" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var store = new JdbcQuantumJournalStore(source, "journal", "quantum_values", "text");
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
}
