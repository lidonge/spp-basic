package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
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
import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.runtime.FailureClassification;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;

/**
 * A push-group member bound to QService runs and commits there on its own: a local failure of the block cannot undo
 * it. When the block also made other updates, the failure reverses what it can (rollback = reverse transfers) and the
 * outcome is reported UNKNOWN / RECOVERY_REQUIRED, never REVERSED or ROLLED_BACK. A push alone followed by a failing
 * check keeps its earlier result.
 */
public class HostedPushReversalTest {
    /** The flags TxEmit writes for a quantum update call ({@link LocalBlocks#QUANTUM_UPDATE} and metadata bits). */
    private static final int QUANTUM_CALL = 42;

    private static final Service TRANSFER = service("reserveStock"), SAVE = service("saveReservation");

    private static Service service(String name) {
        return new Service() {
            public String getName() { return name; }
            public Object execute(Object... args) { return null; }
        };
    }

    /** A push-group member; bound, its body stands for the QService command (runs counts the commands). */
    static final class Push implements Service, HostedPushBinding.GeneratedService {
        final String name; final boolean bound; int runs;
        Push(String name, boolean bound) { this.name = name; this.bound = bound; }
        public String getName() { return name; }
        public Object execute(Object... args) { return null; }
        public boolean hasHostedPushBinding() { return bound; }
    }

    /** An atomic update without quantum positions (a hand-written caller's ordinary update). */
    static final class Ordinary implements Service, com.servpp.service.runtime.GeneratedServiceKindProvider {
        int runs;
        public String getName() { return "bumpQueue"; }
        public Object execute(Object... args) { return null; }
        public com.servpp.service.runtime.GeneratedServiceKind getGeneratedServiceKind() {
            return com.servpp.service.runtime.GeneratedServiceKind.ATOMIC_UPDATE;
        }
    }

    public static class Stock { int available = 10, reserved; }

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
                settled.add(command);
                return answer(command, SettlementResponse.Operation.SETTLE, settleOutcome);
            }
            public SettlementResponse reverse(SettlementCommand command) {
                reversed.add(command);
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

    private JdbcQuantumJournalStore journal;

    private QuantumStores jdbcStores(int available) throws SQLException {
        journal = new JdbcQuantumJournalStore(database.open(), "journal", "quantum_values", "text");
        journal.seedCurrentValue("inventory", "Stock.available", BigDecimal.valueOf(available));
        journal.seedCurrentValue("inventory", "Stock.reserved", BigDecimal.ZERO);
        QuantumStores stores = new QuantumStores();
        stores.setQuantumJournalStore(journal);
        return stores;
    }

    // ------------------------------------------------------------------------------------------- emitted shapes

    /** The body of the transfer update T: Stock.available -> Stock.reserved : 2, the bound on available (if any). */
    private static void transferBody(LocalTx tx, Stock stock, BigDecimal availableMinimum) {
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
        List<QuantumInvocationBounds.Bound> bounds = availableMinimum == null ? List.of()
                : List.of(new QuantumInvocationBounds.Bound(stock, "available", availableMinimum, null, null));
        QuantumInvocationBounds.execute(bounds, () -> q.book("inventory", "Stock.available", null, stock, "available",
                BigDecimal.valueOf(availableBefore), BigDecimal.valueOf(stock.available), false, v -> stock.available = v.intValue()));
        q.book("inventory", "Stock.reserved", null, stock, "reserved", BigDecimal.valueOf(reservedBefore),
                BigDecimal.valueOf(stock.reserved), false, v -> stock.reserved = v.intValue());
        q.conserve();
    }

    private static void transfer(LocalBlocks.Quantum q, LocalTx tx, Stock stock, BigDecimal availableMinimum) {
        q.call(TRANSFER, QUANTUM_CALL, null, () -> transferBody(tx, stock, availableMinimum));
    }

    private static void push(LocalBlocks.Quantum q, Push member) {
        q.call(member, QUANTUM_CALL, null, () -> member.runs++);
    }

    /** A push member QService refuses with a business code (the client's rejectCurrent): it did not run. */
    private static void refusedPush(LocalBlocks.Quantum q, Push member) {
        q.call(member, QUANTUM_CALL, null, () -> SourceTransactionBoundary.rejectCurrent("SOLD_OUT"));
    }

    interface FrameBody { void run(LocalTx tx, LocalBlocks.Quantum q); }

    /** The failure the last {@link #frame} failed with, before its rollback ran. */
    private static Throwable frameFailure;

    /** The emitted quantum block: its LocalTx and quantum frame, commit or fail as TxEmit writes them. */
    private static void frame(FrameBody body) {
        try (LocalTx tx = LocalBlocks.quantumTx();
             LocalBlocks.Quantum q = LocalBlocks.quantum(tx, TransactionMode.QUANTUM, new String[]{"ledger"})) {
            try {
                body.run(tx, q);
                SourceTransactionBoundary.assertCommittable();
                q.commit();
                tx.commit();
            } catch (SQLException | RuntimeException | Error failure) {
                frameFailure = failure;
                tx.fail(failure);
                q.fail(failure);
                throw failure;
            }
        } catch (SQLException sql) { throw new IllegalStateException(sql); }
    }

    /** A collection checkpoint of the frame whose rollback throws. */
    private static void failingRing(LocalBlocks.Quantum q) {
        Map<Object, spp.lib.Rollback> rings = q.context().getOrCreateAttribute(
                com.servpp.service.ngr.QuantumGraph.class.getName() + ".rings", java.util.IdentityHashMap::new);
        rings.put(new Object(), commit -> { throw new IllegalStateException("RING_ROLLBACK_FAILED"); });
    }

    /** A NESTED block inside the caller (its own frame, committed inside the caller). */
    private static void nested(FrameBody body) {
        try (LocalTx tx = LocalBlocks.quantumTx();
             LocalBlocks.Quantum q = LocalBlocks.quantum(tx, TransactionPropagation.NESTED, TransactionMode.QUANTUM, new String[]{"ledger"})) {
            try {
                body.run(tx, q);
                q.commit();
                tx.commit();
            } catch (SQLException | RuntimeException | Error failure) {
                tx.fail(failure);
                q.fail(failure);
                throw failure;
            }
        } catch (SQLException sql) { throw new IllegalStateException(sql); }
    }

    private static LocalBlocks.Stage quantumStage(Service[] updates, FrameBody body) {
        return new LocalBlocks.Stage(TransactionMode.QUANTUM, updates, () -> frame(body));
    }

    private static LocalBlocks.Stage failingStage() {
        return new LocalBlocks.Stage(TransactionMode.AT, new Service[]{SAVE}, () -> {
            var failure = new IllegalStateException("RESERVATION_SAVE_FAILED");
            TransactionFailureHandling.recordOrigin(failure, "saveReservation", "records", "EXECUTION");
            throw failure;
        });
    }

    /** A business check after the calls failed (generated: rejectCurrent). */
    private static void failingCheck() { SourceTransactionBoundary.rejectCurrent("CHECK_FAILED"); }

    // ------------------------------------------------------------------------------------------- scenario harness

    private record Result(TransactionFailureHandlingTest.FailureInfo info, RuntimeException failure, long visited) { }

    /**
     * Runs {@code transaction} as a scenario with a fail block (TransactionFailureHandling): the participant is
     * changed inside the transaction, so it is back at 3 only when the failure counted as recovered.
     */
    private Result scenario(QuantumStores stores, String trace, Runnable transaction) {
        var result = new TransactionFailureHandlingTest.ResultInfo();
        var tally = new TransactionFailureHandlingTest.Tally();
        tally.setVisited(3L);
        RuntimeException[] thrown = {null};
        try {
            QuantumStores.with(stores, () -> BusinessTraceContext.execute(trace, () -> {
                TransactionFailureHandling.execute(result, tally, new Object[]{tally}, () -> {
                    tally.setVisited(4L);
                    try { transaction.run(); }
                    catch (RuntimeException failure) { thrown[0] = failure; throw failure; }
                }, () -> { });
                return null;
            }));
        } catch (RuntimeException unrecovered) {
            assertEquals(thrown[0], unrecovered);
        }
        assertTrue("the transaction failed", thrown[0] != null);
        return new Result(result.getFailure(), thrown[0], tally.getVisited());
    }

    private static void staged(LocalBlocks.Stage... stages) {
        LocalBlocks.staged(TransactionPropagation.REQUIRED, new Object[0], stages);
    }

    private static void block(FrameBody body) {
        LocalBlocks.localPlan(TransactionMode.QUANTUM, new Object[0], () -> frame(body));
    }

    private static boolean notReversedTrace(String trace, String service) {
        return SagaLogManager.getStore().findAll().stream().anyMatch(entry -> trace.equals(entry.globalSerialNumber())
                && "RECOVERY_REQUIRED".equals(entry.status()) && entry.message() != null
                && entry.message().startsWith("HOSTED_PUSH_NOT_REVERSED") && entry.message().contains(service));
    }

    private static void assertRecoveryRequired(Result result) {
        assertEquals("UNKNOWN", result.info().getTransactionOutcome());
        assertEquals("RECOVERY_REQUIRED", result.info().getRecoveryStatus());
        assertEquals(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(result.failure()));
        assertEquals("the participants keep the transaction's values (the push took effect)", 4L, result.visited());
    }

    // ------------------------------------------------------------------------------------------- red (T1-T5f)

    /** T1: staged [P, T] stage, a later AT stage fails: T is reversed, P stays, UNKNOWN / RECOVERY_REQUIRED. */
    @Test
    public void aLaterStageFailureAfterAStageWithACommittedPushIsRecoveryRequired() {
        var place = new Push("place", true);
        var stock = new Stock();
        var result = scenario(settlementStores(), "TRACE-HP-1", () -> staged(
                quantumStage(new Service[]{place, TRANSFER}, (tx, q) -> { push(q, place); transfer(q, tx, stock, null); }),
                failingStage()));
        assertEquals("RESERVATION_SAVE_FAILED", result.failure().getMessage());
        assertEquals("T settled and was reversed", 1, settled.size());
        assertEquals(1, reversed.size());
        assertEquals(List.of("-2", "2"), reversed.get(0).mutations().stream().map(m -> m.delta()).toList());
        assertEquals("P ran once and is not undone", 1, place.runs);
        assertRecoveryRequired(result);
        assertTrue(notReversedTrace("TRACE-HP-1", "place"));
    }

    /** T2: a staged stage of P alone, a later AT stage fails: UNKNOWN because of HOSTED_PUSH_NOT_REVERSED. */
    @Test
    public void aLaterStageFailureAfterAPushOnlyStageNamesTheUnreversedPush() {
        var place = new Push("place", true);
        var result = scenario(settlementStores(), "TRACE-HP-2", () -> staged(
                quantumStage(new Service[]{place}, (tx, q) -> push(q, place)), failingStage()));
        assertEquals("RESERVATION_SAVE_FAILED", result.failure().getMessage());
        assertEquals(1, place.runs);
        assertRecoveryRequired(result);
        assertTrue(notReversedTrace("TRACE-HP-2", "place"));
        assertFalse(result.info().getSuppressedCodes().toString(),
                result.info().getSuppressedCodes().contains("QUANTUM_REVERSAL_EVIDENCE_REQUIRED"));
    }

    /** T3a: same frame [P, T] on the local JDBC journal, T refused by its bound when the frame settles. */
    @Test
    public void aBoundRefusalOfATransferAfterACommittedPushIsRecoveryRequiredOnTheLocalJournal() throws SQLException {
        var place = new Push("place", true);
        var stock = new Stock();
        var stores = jdbcStores(1);
        var result = scenario(stores, "TRACE-HP-3A", () -> block((tx, q) -> {
            push(q, place);
            transfer(q, tx, stock, BigDecimal.ZERO);
        }));
        assertEquals(1, place.runs);
        assertEquals(1, journal.findCurrentValue("Stock.available").orElseThrow().intValueExact());
        assertRecoveryRequired(result);
        assertTrue(notReversedTrace("TRACE-HP-3A", "place"));
    }

    /** T3b: same frame [P, T] through the settlement adapter, T refused (a definitive rollback mark): UNKNOWN. */
    @Test
    public void aDefinitiveSettlementRefusalAfterACommittedPushIsRecoveryRequired() {
        settleOutcome = Outcome.BUSINESS_FAILED;
        var place = new Push("place", true);
        var stock = new Stock();
        var result = scenario(settlementStores(), "TRACE-HP-3B", () -> block((tx, q) -> {
            push(q, place);
            transfer(q, tx, stock, null);
        }));
        assertTrue(result.failure() instanceof QuantumServiceOutcomeException);
        assertEquals(1, settled.size());
        assertEquals(1, place.runs);
        assertRecoveryRequired(result);
    }

    /** T4: same frame [P1, P2], P2 refused with a business code: P1 stays, UNKNOWN. */
    @Test
    public void aRefusedSecondPushAfterACommittedOneIsRecoveryRequired() throws SQLException {
        var place = new Push("place", true);
        var release = new Push("release", true);
        var result = scenario(jdbcStores(10), "TRACE-HP-4", () -> block((tx, q) -> {
            push(q, place);
            refusedPush(q, release);
        }));
        assertEquals(1, place.runs);
        assertEquals(0, release.runs);
        assertRecoveryRequired(result);
        assertTrue(notReversedTrace("TRACE-HP-4", "place"));
    }

    /** T5e: P commits in a NESTED child frame, the caller's frame has T, then the caller fails: UNKNOWN. */
    @Test
    public void aCallerFailureAfterANestedCommittedPushIsRecoveryRequired() throws SQLException {
        var place = new Push("place", true);
        var stock = new Stock();
        var result = scenario(jdbcStores(10), "TRACE-HP-5E", () -> block((tx, q) -> {
            transfer(q, tx, stock, null);
            nested((childTx, child) -> push(child, place));
            throw new IllegalStateException("CALLER_FAILED");
        }));
        assertEquals("CALLER_FAILED", result.failure().getMessage());
        assertEquals(1, place.runs);
        assertRecoveryRequired(result);
        assertTrue(notReversedTrace("TRACE-HP-5E", "place"));
    }

    /** T5f: [ordinary update U, P, failing check] in one frame of a hand-written caller (single): UNKNOWN. */
    @Test
    public void aFailingCheckAfterAnOrdinaryUpdateAndACommittedPushIsRecoveryRequired() throws SQLException {
        var place = new Push("place", true);
        var bump = new Ordinary();
        var result = scenario(jdbcStores(10), "TRACE-HP-5F", () -> block((tx, q) -> {
            LocalBlocks.single(bump, null, false, () -> bump.runs++);
            LocalBlocks.single(place, null, true, () -> place.runs++);
            failingCheck();
        }));
        assertEquals(1, bump.runs);
        assertEquals(1, place.runs);
        assertRecoveryRequired(result);
        assertTrue(notReversedTrace("TRACE-HP-5F", "place"));
    }

    @Test
    public void nestedRejectionCannotHideAnUnreversedPush() throws SQLException {
        assertUnreversedChild(TransactionPropagation.NESTED);
    }

    @Test
    public void independentRejectionCannotHideAnUnreversedPush() throws SQLException {
        assertUnreversedChild(TransactionPropagation.REQUIRES_NEW);
    }

    private void assertUnreversedChild(TransactionPropagation propagation) throws SQLException {
        var place = new Push("place", true);
        var bump = new Ordinary();
        var stores = jdbcStores(10);
        FrameBody body = (tx, q) -> {
            LocalBlocks.single(bump, null, false, () -> bump.runs++);
            LocalBlocks.single(place, null, true, () -> place.runs++);
            failingCheck();
        };
        Runnable child = propagation == TransactionPropagation.NESTED ? () -> nested(body) : () -> frame(body);
        var failure = assertThrows(BusinessTransactionRejection.class, () -> BusinessChecks.executeScenario(() ->
                QuantumStores.with(stores, () -> block((outerTx, outer) ->
                        LocalBlocks.localPlan(propagation, TransactionMode.QUANTUM, new Object[0], child)))));
        assertEquals("CHECK_FAILED", failure.getMessage());
        assertEquals(1, place.runs);
        assertEquals(0, failure.getSuppressed().length);
        assertEquals(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
        assertEquals(FailureClassification.Kind.OUTCOME_UNKNOWN, FailureClassification.classify(failure));
    }

    /** T5h: P, then prepared ordinary updates run by LocalBlocks.parallel in the same frame, then a failing check. */
    @Test
    public void aFailingCheckAfterACommittedPushAndParallelUpdatesIsRecoveryRequired() throws SQLException {
        var place = new Push("place", true);
        var bump = new Ordinary();
        var result = scenario(jdbcStores(10), "TRACE-HP-5H", () -> block((tx, q) -> {
            push(q, place);
            LocalBlocks.parallel(q, new LocalBlocks.Update(bump, new Object[0], null, () -> bump.runs++));
            failingCheck();
        }));
        assertEquals(1, bump.runs);
        assertEquals(1, place.runs);
        assertRecoveryRequired(result);
        assertTrue(notReversedTrace("TRACE-HP-5H", "place"));
    }

    /** T5i: the frame's rollback throws after P and another update committed: the push is still reported. */
    @Test
    public void aThrowingRollbackStillReportsTheCommittedPush() throws SQLException {
        var place = new Push("place", true);
        var bump = new Ordinary();
        frameFailure = null;
        var result = scenario(jdbcStores(10), "TRACE-HP-5I", () -> block((tx, q) -> {
            LocalBlocks.single(bump, null, false, () -> bump.runs++);
            push(q, place);
            failingRing(q);
            failingCheck();
        }));
        assertEquals("RING_ROLLBACK_FAILED", result.failure().getMessage());
        assertTrue("the frame failed with the check", frameFailure != null && frameFailure != result.failure());
        assertEquals(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(frameFailure));
        assertRecoveryRequired(result);
        assertTrue(notReversedTrace("TRACE-HP-5I", "place"));
    }

    // ------------------------------------------------------------------------------------------- unchanged (T5a-d, T5g)

    /**
     * T5a: P alone, then a failing check, one frame on the local JDBC journal (as a generated PHY): a frame whose
     * only update is the push keeps its earlier result.
     */
    @Test
    public void aFailingCheckAfterAPushAloneKeepsTodaysResult() throws SQLException {
        var place = new Push("place", true);
        var result = scenario(jdbcStores(10), "TRACE-HP-5A", () -> block((tx, q) -> {
            push(q, place);
            failingCheck();
        }));
        assertEquals(1, place.runs);
        assertEquals("ROLLED_BACK", result.info().getTransactionOutcome());
        assertEquals("ROLLED_BACK", result.info().getRecoveryStatus());
        assertEquals("the participants are restored", 3L, result.visited());
        assertFalse(notReversedTrace("TRACE-HP-5A", "place"));
    }

    /** T5b: T then P, P refused (did not run): nothing of the push to report, today's result. */
    @Test
    public void aRefusedPushAfterATransferKeepsTodaysResult() throws SQLException {
        var place = new Push("place", true);
        var stock = new Stock();
        var result = scenario(jdbcStores(10), "TRACE-HP-5B", () -> block((tx, q) -> {
            transfer(q, tx, stock, null);
            refusedPush(q, place);
        }));
        assertEquals(0, place.runs);
        assertEquals("ROLLED_BACK", result.info().getTransactionOutcome());
        assertEquals("ROLLED_BACK", result.info().getRecoveryStatus());
        assertEquals(3L, result.visited());
        assertEquals("T never settled", 10, journal.findCurrentValue("Stock.available").orElseThrow().intValueExact());
    }

    /** T5c: an unbound push member runs locally like any update: fully reversed, REVERSED as before. */
    @Test
    public void anUnboundPushMemberIsReversedLikeAnyUpdate() {
        var place = new Push("place", false);
        var stock = new Stock();
        var result = scenario(settlementStores(), "TRACE-HP-5C", () -> staged(
                quantumStage(new Service[]{place, TRANSFER}, (tx, q) -> { push(q, place); transfer(q, tx, stock, null); }),
                failingStage()));
        assertEquals(1, reversed.size());
        assertEquals("REVERSED", result.info().getRecoveryStatus());
        assertEquals(3L, result.visited());
        assertFalse(notReversedTrace("TRACE-HP-5C", "place"));
    }

    /** T5d: the client recorded P's own outcome UNKNOWN (in doubt): still UNKNOWN. */
    @Test
    public void aPushInDoubtStaysUnknown() throws SQLException {
        var place = new Push("place", true);
        var stock = new Stock();
        var result = scenario(jdbcStores(10), "TRACE-HP-5D", () -> block((tx, q) -> {
            transfer(q, tx, stock, null);
            q.call(place, QUANTUM_CALL, null, () -> {
                var doubt = new IllegalStateException("PUSH_IO_AFTER_SEND");
                TransactionOutcomes.record(doubt, TransactionOutcomes.Outcome.UNKNOWN);
                throw doubt;
            });
        }));
        assertEquals("PUSH_IO_AFTER_SEND", result.failure().getMessage());
        assertRecoveryRequired(result);
    }

    /**
     * T5g: P commits in a NESTED block whose caller has no quantum frame, then the caller fails: there is no caller
     * frame to carry the push, so the result stays as it was before this change.
     */
    @Test
    public void aNestedPushUnderACallerWithoutAQuantumFrameKeepsTodaysResult() throws SQLException {
        var place = new Push("place", true);
        var result = scenario(jdbcStores(10), "TRACE-HP-5G", () ->
                LocalBlocks.localPlan(TransactionMode.QUANTUM, new Object[0], () -> {
                    nested((tx, q) -> push(q, place));
                    throw new IllegalStateException("CALLER_FAILED");
                }));
        assertEquals(1, place.runs);
        // The nested block's own journal transaction committed and nothing measured the caller's end: already UNKNOWN.
        assertEquals("UNKNOWN", result.info().getTransactionOutcome());
        assertEquals("RECOVERY_REQUIRED", result.info().getRecoveryStatus());
        assertEquals(4L, result.visited());
    }
}
