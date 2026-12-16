package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Test;

import com.servpp.service.ngr.LocalBlocks;
import com.servpp.service.ngr.LocalTx;
import com.servpp.service.ngr.QuantumCall;
import com.servpp.service.ngr.QuantumStores;

/**
 * NGR LocalTx (ngr-b4): a NESTED block that moves quantum, in its generated form
 * ({@code LocalBlocks.quantum(tx, TransactionPropagation.NESTED, mode, resources)}). It opens a quantum frame of its
 * own inside the caller's savepoint: it conserves and settles on its own, its failure reverses only its transfers, and
 * after it committed a failure of the caller undoes it too (journal rows with the caller's JDBC transaction, a journal
 * outside it by reverse transfers).
 */
public class LocalTxNestedQuantumTest {
    static final class Balance {
        BigDecimal amount;
        Balance(long amount) { this.amount = BigDecimal.valueOf(amount); }
        int value() { return amount.intValue(); }
    }

    record Leg(String attribute, Balance balance, long delta) { }

    interface Opener { LocalTx open() throws SQLException; }

    @After public void clear() { QuantumStores.clearLastContext(); }

    /** The emitted block of {@code propagation} whose generated quantum update moves {@code legs} in group "transfer". */
    static void block(TransactionPropagation propagation, Opener opener, Runnable inside, Leg... legs) {
        Object[] objects = new Object[legs.length];
        for (int i = 0; i < legs.length; i++) objects[i] = legs[i].balance();
        LocalBlocks.localPlan(propagation, TransactionMode.LOCAL, objects, () -> {
            try (LocalTx tx = opener.open();
                 LocalBlocks.Quantum q = LocalBlocks.quantum(tx, propagation, TransactionMode.LOCAL, new String[]{"transfer"})) {
                try {
                    q.call(null, LocalBlocks.QUANTUM_UPDATE, null, () -> book(tx, legs));
                    if (inside != null) inside.run();
                    SourceTransactionBoundary.assertCommittable();
                    q.commit();
                    tx.commit();
                } catch (SQLException | RuntimeException | Error failure) {
                    tx.fail(failure);
                    q.fail(failure);
                    throw failure;
                }
            } catch (SQLException failure) {
                throw new IllegalStateException("Cannot execute repository transaction", failure);
            }
        });
    }

    /** The body of a generated quantum update (as QuantumStoreTransferTest#transfer). */
    private static void book(LocalTx tx, Leg... legs) {
        QuantumCall q = QuantumCall.open(tx);
        if (q.syncs()) for (Leg leg : legs) {
            BigDecimal value = q.current(leg.attribute(), null, leg.balance().amount);
            if (value != null) leg.balance().amount = value;
        }
        List<BigDecimal> before = new ArrayList<>();
        for (Leg leg : legs) before.add(leg.balance().amount);
        q.restoreOnRollback(() -> { for (int i = 0; i < legs.length; i++) legs[i].balance().amount = before.get(i); });
        for (Leg leg : legs) leg.balance().amount = leg.balance().amount.add(BigDecimal.valueOf(leg.delta()));
        q.applied();
        q.requireApplied();
        for (int i = 0; i < legs.length; i++) {
            Balance balance = legs[i].balance();
            q.book("transfer", legs[i].attribute(), null, balance, "amount", before.get(i), balance.amount, false, v -> balance.amount = v);
        }
        q.conserve();
    }

    private static Leg[] move(String from, Balance source, String to, Balance target, long amount) {
        return new Leg[]{new Leg(from, source, -amount), new Leg(to, target, amount)};
    }

    private static JdbcDataSource h2() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:nested-quantum-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        return dataSource;
    }

    private static JdbcQuantumJournalStore seeded(QuantumStores stores) {
        JdbcQuantumJournalStore store = new JdbcQuantumJournalStore(h2());
        for (String attribute : List.of("a.amount", "b.amount", "c.amount", "d.amount"))
            store.seedCurrentValue("transfer", attribute, BigDecimal.valueOf(100));
        stores.setQuantumJournalStore(store);
        return store;
    }

    private static int current(JdbcQuantumJournalStore store, String attribute) {
        return store.findCurrentValue(attribute).orElseThrow().intValue();
    }

    @Test
    public void nestedFailureReversesOnlyItsOwnTransfers() {
        QuantumStores stores = new QuantumStores();
        JdbcQuantumJournalStore store = seeded(stores);
        Balance a = new Balance(100), b = new Balance(100), c = new Balance(100), d = new Balance(100);
        QuantumStores.with(stores, () -> block(TransactionPropagation.REQUIRED, LocalBlocks::quantumTx, () -> {
            var failure = assertThrows(IllegalStateException.class, () -> block(TransactionPropagation.NESTED, LocalBlocks::quantumTx,
                    () -> { throw new IllegalStateException("NESTED"); }, move("c.amount", c, "d.amount", d, 10)));
            assertEquals("NESTED", failure.getMessage());
        }, move("a.amount", a, "b.amount", b, 30)));
        assertEquals(70, current(store, "a.amount"));
        assertEquals(130, current(store, "b.amount"));
        assertEquals("the failed nested block moved nothing", 100, current(store, "c.amount"));
        assertEquals(100, current(store, "d.amount"));
        assertEquals("its request objects are restored", 100, c.value());
    }

    @Test
    public void committedNestedBlockRollsBackWithItsCaller() {
        QuantumStores stores = new QuantumStores();
        JdbcQuantumJournalStore store = seeded(stores);
        Balance a = new Balance(100), b = new Balance(100), c = new Balance(100), d = new Balance(100);
        var failure = assertThrows(IllegalStateException.class, () -> QuantumStores.with(stores, () ->
                block(TransactionPropagation.REQUIRED, LocalBlocks::quantumTx, () -> {
                    block(TransactionPropagation.NESTED, LocalBlocks::quantumTx, null, move("c.amount", c, "d.amount", d, 10));
                    assertEquals(90, c.value());
                    throw new IllegalStateException("OUTER");
                }, move("a.amount", a, "b.amount", b, 30))));
        assertEquals("OUTER", failure.getMessage());
        for (String attribute : List.of("a.amount", "b.amount", "c.amount", "d.amount"))
            assertEquals(attribute, 100, current(store, attribute));
        assertEquals("the nested restores were handed to the caller", 100, c.value());
        assertEquals(100, a.value());
    }

    @Test
    public void nestedAndCallerCommitTogether() {
        QuantumStores stores = new QuantumStores();
        JdbcQuantumJournalStore store = seeded(stores);
        Balance a = new Balance(100), b = new Balance(100), c = new Balance(100), d = new Balance(100);
        QuantumStores.with(stores, () -> block(TransactionPropagation.REQUIRED, LocalBlocks::quantumTx,
                () -> block(TransactionPropagation.NESTED, LocalBlocks::quantumTx, null, move("c.amount", c, "d.amount", d, 10)),
                move("a.amount", a, "b.amount", b, 30)));
        assertEquals(70, current(store, "a.amount"));
        assertEquals(130, current(store, "b.amount"));
        assertEquals(90, current(store, "c.amount"));
        assertEquals(110, current(store, "d.amount"));
    }

    @Test
    public void settlementOutsideTheCallersTransactionIsReversedByReverseTransfers() {
        // In-memory journal: the nested settlement is applied at once; the caller's JDBC transaction cannot hold it.
        QuantumStores stores = new QuantumStores();
        DataSource repository = h2();
        Balance a = new Balance(100), b = new Balance(100), c = new Balance(100), d = new Balance(100);
        String[] nested = {null};
        var failure = assertThrows(IllegalStateException.class, () -> QuantumStores.with(stores, () ->
                block(TransactionPropagation.REQUIRED, () -> LocalTx.begin(repository), () -> {
                    block(TransactionPropagation.NESTED, () -> LocalTx.begin(repository), () -> nested[0] = QuantumStores.lastContext().getId(),
                            move("c.amount", c, "d.amount", d, 10));
                    throw new IllegalStateException("OUTER");
                }, move("a.amount", a, "b.amount", b, 30))));
        assertEquals("OUTER", failure.getMessage());
        assertEquals(2, stores.getQuantumJournalStore().findByTransactionId(nested[0]).size());
        List<QuantumJournalEntry> reversal = stores.getQuantumJournalStore().findByTransactionId(nested[0] + ":reversal");
        assertEquals(2, reversal.size());
        assertEquals(10, reversal.get(0).getDeltaValue().intValue());
        assertEquals(-10, reversal.get(1).getDeltaValue().intValue());
        assertEquals(100, c.value());
    }

    @Test
    public void refusalOfExternalNestedReversalRetainsEvidenceForRecovery() {
        QuantumStores stores = new QuantumStores();
        stores.setQuantumAccessAdapter(new QuantumAccessAdapter() {
            public void commit(TransactionContext context, QuantumEntanglementBoundary boundary) {
                boundary.markCommitted();
            }

            public void reverse(TransactionContext context, QuantumEntanglementBoundary boundary) {
                throw new QuantumServiceOutcomeException(
                        com.servpp.service.quantum.settlement.SettlementResponse.Outcome.BUSINESS_FAILED, "LOWER_BOUND");
            }
        });
        DataSource repository = h2();
        String[] nested = {null};
        var failure = assertThrows(IllegalStateException.class, () -> QuantumStores.with(stores, () ->
                block(TransactionPropagation.REQUIRED, () -> LocalTx.begin(repository), () -> {
                    block(TransactionPropagation.NESTED, () -> LocalTx.begin(repository),
                            () -> nested[0] = QuantumStores.lastContext().getId(),
                            move("c.amount", new Balance(10), "d.amount", new Balance(0), 10));
                    throw new IllegalStateException("OUTER");
                }, move("a.amount", new Balance(30), "b.amount", new Balance(0), 30))));
        assertEquals("OUTER", failure.getMessage());
        assertEquals(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
        assertTrue(SagaLogManager.getStore().findAll().stream().anyMatch(entry ->
                "RECOVERY_REQUIRED".equals(entry.status()) && "LOWER_BOUND".equals(entry.message())
                        && entry.recoveryPayload().contains(nested[0])));
    }

    @Test
    public void nestedBlockConservesOnItsOwn() {
        QuantumStores stores = new QuantumStores();
        seeded(stores);
        Balance a = new Balance(0), b = new Balance(0), c = new Balance(0);
        // The caller's debit is not balanced by the nested credit: each block that can roll back alone must conserve.
        var failure = assertThrows(IllegalStateException.class, () -> QuantumStores.with(stores, () ->
                block(TransactionPropagation.REQUIRED, LocalBlocks::quantumTx,
                        () -> block(TransactionPropagation.NESTED, LocalBlocks::quantumTx, null, new Leg("c.amount", c, 30), new Leg("b.amount", b, -30 + 30)),
                        new Leg("a.amount", a, -30), new Leg("b.amount", b, 0))));
        assertTrue(failure.getMessage(), failure.getMessage().contains("conserved"));
    }
}
