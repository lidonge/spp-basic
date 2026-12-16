package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;

import com.servpp.service.ngr.EmittedBlock;
import com.servpp.service.ngr.QuantumCall;
import com.servpp.service.ngr.QuantumStores;
import com.servpp.service.runtime.LocalDomainServices;

/**
 * The quantum store under a generated transfer (NGR LocalTx; formerly DefaultTransactionManagerTest, which drove the
 * stores through hand-written ScenarioTx participants). Each transfer is an emitted quantum-only LocalTx block whose
 * update books through {@link QuantumCall} as a generated quantum {@code $body} does; the stores are bound to the
 * thread with {@link QuantumStores#with}.
 */
public class QuantumStoreTransferTest {
    /** A request object with one quantum property. */
    static final class Balance {
        BigDecimal amount;
        Balance(long amount) { this.amount = BigDecimal.valueOf(amount); }
        int value() { return amount.intValue(); }
    }

    record Leg(String attribute, Balance balance, long delta) { }

    @Rule public final JournalTestDatabase database = new JournalTestDatabase();

    @After public void clear() { QuantumStores.clearLastContext(); }

    /** The generated quantum update moving {@code legs} in group "transfer" on resource "transfer". */
    static void transfer(QuantumStores stores, Leg... legs) {
        Object[] objects = new Object[legs.length];
        for (int i = 0; i < legs.length; i++) objects[i] = legs[i].balance();
        QuantumStores.with(stores, () -> EmittedBlock.quantumOnly(objects, "transfer", tx -> {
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
                q.book("transfer", legs[i].attribute(), null, balance, "amount", before.get(i), balance.amount, false,
                        v -> balance.amount = v);
            }
            q.conserve();
        }));
    }

    private static void debitCredit(QuantumStores stores, Balance source, Balance target, long amount) {
        transfer(stores, new Leg("source.amount", source, -amount), new Leg("target.amount", target, amount));
    }

    private static QuantumStores jdbc(JdbcQuantumJournalStore store) {
        QuantumStores stores = new QuantumStores();
        stores.setQuantumJournalStore(store);
        return stores;
    }

    @Test
    public void plainAndStagedTransfersRejectDistinctObjectsWithTheSameResolvedPosition() throws SQLException {
        var store = new JdbcQuantumJournalStore(database.open());
        store.seedCurrentValue("transfer", "Account.amount", "A", BigDecimal.TEN);
        var stores = jdbc(store);
        var from = new Balance(10);
        var to = new Balance(10);
        for (var amount : List.of(BigDecimal.ONE, BigDecimal.ZERO)) {
            var plain = assertThrows(IllegalStateException.class, () -> QuantumStores.with(stores,
                    () -> EmittedBlock.quantumOnly(new Object[]{from, to}, "transfer",
                            tx -> QuantumCall.requireDistinct("Account.amount", "A", "Account.amount", "A"))));
            var staged = assertThrows(IllegalStateException.class, () -> QuantumStores.with(stores,
                    () -> EmittedBlock.quantumOnly(new Object[]{from, to}, "transfer", tx -> {
                        var call = QuantumCall.open(tx).aggregate();
                        for (var b : List.of(from, to))
                            call.add("transfer", "Account.amount", "A", b, "amount", () -> b.amount,
                                    v -> b.amount = v, false, false, false);
                        call.lockPositions();
                        call.stage(new com.servpp.calc.CalcBudget(100, 10), amount,
                                call.position(from, "amount"), 10, 0, call.position(to, "amount"), 10, 0);
                    })));
            assertTrue(plain.getMessage().contains("QUANTUM_SELF_TRANSFER"));
            assertEquals(plain.getMessage(), staged.getMessage());
            assertEquals(10, from.value());
            assertEquals(10, to.value());
            assertEquals(10, store.findCurrentValue("Account.amount", "A").orElseThrow().intValueExact());
            assertTrue(store.findAll().isEmpty());
        }
    }

    @Test
    public void aggregateRejectsAnAliasWithoutAnotherMovement() throws SQLException {
        var store = new JdbcQuantumJournalStore(database.open());
        store.seedCurrentValue("transfer", "Account.amount", "A", BigDecimal.TEN);
        var stores = jdbc(store);
        var from = new Balance(10);
        var alias = new Balance(10);
        for (boolean staged : List.of(false, true)) {
            for (var amount : List.of(BigDecimal.ZERO, BigDecimal.ONE)) {
                var failure = assertThrows(IllegalStateException.class, () -> QuantumStores.with(stores,
                        () -> EmittedBlock.quantumOnly(new Object[]{from, alias}, "transfer", tx -> {
                            var call = QuantumCall.open(tx).aggregate();
                            for (var b : List.of(from, alias))
                                call.add("transfer", "Account.amount", "A", b, "amount", () -> b.amount,
                                        v -> b.amount = v, false, false, false);
                            call.lockPositions();
                            var debit = call.position(from, "amount");
                            var credit = call.position(alias, "amount");
                            if (staged) {
                                call.stageLeg(new com.servpp.calc.CalcBudget(100, 10), amount, debit, 10, 0, credit, 10, 0);
                                call.applyStaged();
                            } else {
                                assertFalse(call.netLeg(amount, debit, credit));
                            }
                            call.bookPositions();
                            call.conserve();
                        })));
                assertTrue(failure.getMessage().contains("QUANTUM_SELF_TRANSFER"));
                assertEquals(10, store.findCurrentValue("Account.amount", "A").orElseThrow().intValueExact());
                assertTrue(store.findAll().isEmpty());
            }
        }
    }

    @Test
    public void stagedGroupNetsAliasesAndAnIntermediatePositionWithoutJournalNoise() throws SQLException {
        var store = new JdbcQuantumJournalStore(database.open());
        var stores = jdbc(store);
        var a = new Balance(10);
        var alias = new Balance(10);
        var b = new Balance(0);
        var c = new Balance(0);
        QuantumStores.with(stores, () -> EmittedBlock.quantumOnly(new Object[]{a, alias, b, c}, "transfer", tx -> {
            var call = QuantumCall.open(tx).aggregate();
            for (var balance : List.of(a, alias, b, c)) {
                String key = balance == b ? "B" : balance == c ? "C" : "A";
                call.add("transfer", "Account.amount", key, balance, "amount", () -> balance.amount,
                        v -> balance.amount = v, false, false, false);
            }
            call.lockPositions();
            var budget = new com.servpp.calc.CalcBudget(100, 10);
            var source = call.position(a, "amount");
            var middle = call.position(b, "amount");
            call.stageLeg(budget, BigDecimal.ONE, source, 10, 0, call.position(alias, "amount"), 10, 0);
            call.stageLeg(budget, BigDecimal.ONE, source, 10, 0, middle, 10, 0);
            call.stageLeg(budget, BigDecimal.ONE, middle, 10, 0, call.position(c, "amount"), 10, 0);
            call.applyStaged();
            call.bookPositions();
            call.conserve();
        }));
        assertEquals(9, a.value());
        assertEquals(9, alias.value());
        assertEquals(0, b.value());
        assertEquals(1, c.value());
        assertEquals(2, store.findAll().size());
    }

    @Test
    public void oneObjectReceivesAllBoundsFromOverlappingCollections() throws SQLException {
        assertAliasedFloor(true, true);
    }

    @Test
    public void distinctObjectsForTheSamePositionKeepBothBounds() throws SQLException {
        assertAliasedFloor(false, false);
    }

    public static final class BalanceRole extends com.servpp.service.ngr.TestModel {
        private BigDecimal available;
        public BigDecimal getAvailable() { return available; }
        public void setAvailable(BigDecimal value) { available = value; }
    }

    @Test
    public void boundsFollowOnePerformerIntoRolesWithRenamedFields() throws SQLException {
        var source = new BalanceRole();
        source.setAvailable(BigDecimal.valueOf(6));
        var bounds = List.of(
                new QuantumInvocationBounds.Bound(List.of(source), "available", 0, 8, null),
                new QuantumInvocationBounds.Bound(source, "available", 5, 20, null));
        var projection = new LocalDomainServices.RoleArgument(Projection.class, BalanceRole.class, Map.of("cash", "available"));
        var arguments = new Object[]{source, source};
        var roles = new LocalDomainServices.RoleArgument[]{projection, projection};
        QuantumStores.with(jdbc(new JdbcQuantumJournalStore(database.open())),
                () -> EmittedBlock.quantumOnly(arguments, "transfer",
                        tx -> QuantumInvocationBounds.execute(bounds,
                                () -> LocalDomainServices.withRoleArguments(arguments, roles, views -> {
                                    for (Object view : views) {
                                        var interval = QuantumInvocationBounds.find(view, "cash");
                                        assertNotNull(interval);
                                        assertEquals(5, interval.minimum());
                                        assertEquals(8, interval.maximum());
                                    }
                                }))));
    }

    public static final class Projection extends com.servpp.service.ngr.TestModel {
        private BigDecimal cash;
        public BigDecimal getCash() { return cash; }
        public void setCash(BigDecimal value) { cash = value; }
    }

    private void assertAliasedFloor(boolean sameObject, boolean collections) throws SQLException {
        var store = new JdbcQuantumJournalStore(database.open());
        store.seedCurrentValue("transfer", "Account.amount", "A", BigDecimal.valueOf(6));
        store.seedCurrentValue("transfer", "Account.amount", "B", BigDecimal.ZERO);
        var stores = jdbc(store);
        var source = new Balance(6);
        var alias = sameObject ? source : new Balance(6);
        var target = new Balance(0);
        Object firstPath = collections ? List.of(source) : source;
        Object secondPath = collections ? new Balance[]{alias} : alias;
        var loose = new QuantumInvocationBounds.Bound(firstPath, "amount", 0, 20, null);
        var tight = new QuantumInvocationBounds.Bound(secondPath, "amount", 5, 8, null);
        for (var declarations : List.of(List.of(loose, tight), List.of(tight, loose))) {
            assertThrows(QuantumBoundRejection.class, () -> QuantumStores.with(stores,
                    () -> EmittedBlock.quantumOnly(new Object[]{firstPath, secondPath, target}, "transfer",
                            tx -> QuantumInvocationBounds.execute(declarations, () -> {
                                var call = QuantumCall.open(tx).aggregate();
                                for (var balance : List.of(source, alias, target)) {
                                    call.add("transfer", "Account.amount", balance == target ? "B" : "A",
                                            balance, "amount", () -> balance.amount, v -> balance.amount = v,
                                            false, false, collections);
                                }
                                call.lockPositions();
                                call.stageLeg(new com.servpp.calc.CalcBudget(100, 10), BigDecimal.valueOf(2),
                                        call.position(source, "amount"), 10, 0, call.position(target, "amount"), 10, 0);
                                call.applyStaged();
                                call.bookPositions();
                                call.conserve();
                            }))));
            assertEquals(6, source.value());
            assertEquals(6, alias.value());
            assertEquals(0, target.value());
            assertEquals(6, store.findCurrentValue("Account.amount", "A").orElseThrow().intValueExact());
            assertEquals(0, store.findCurrentValue("Account.amount", "B").orElseThrow().intValueExact());
            assertTrue(store.findAll().isEmpty());
        }
    }

    @Test
    public void balancedTransferCommitsAndRecordsDeltas() {
        QuantumStores stores = new QuantumStores();
        Balance source = new Balance(100), target = new Balance(20);
        debitCredit(stores, source, target, 30);
        assertEquals(70, source.value());
        assertEquals(50, target.value());
        QuantumEntanglementBoundary boundary = QuantumStores.lastContext().getQuantumEntanglementBoundary();
        assertEquals(QuantumEntanglementBoundary.Status.COMMITTED, boundary.getStatus());
        List<QuantumConservationRecord> records = boundary.getRecords();
        assertEquals(2, records.size());
        assertEquals("transfer", records.get(0).getGroupId());
        assertEquals("source.amount", records.get(0).getAttributeId());
        assertEquals(100, records.get(0).getBeforeValue().intValue());
        assertEquals(-30, records.get(0).getDeltaValue().intValue());
        assertEquals(70, records.get(0).getAfterValue().intValue());
        assertEquals("target.amount", records.get(1).getAttributeId());
        assertEquals(30, records.get(1).getDeltaValue().intValue());
    }

    @Test
    public void committedBoundaryPersistsFrameworkJournalEntries() {
        QuantumStores stores = new QuantumStores();
        debitCredit(stores, new Balance(100), new Balance(20), 30);
        TransactionContext context = QuantumStores.lastContext();
        List<QuantumJournalEntry> journals = stores.getQuantumJournalStore().findByTransactionId(context.getId());
        assertEquals(2, journals.size());
        assertEquals(context.getQuantumEntanglementBoundary().getServiceId(), journals.get(0).getBoundaryServiceId());
        assertEquals(QuantumEntanglementBoundary.Status.COMMITTED, journals.get(0).getStatus());
        assertEquals("transfer", journals.get(0).getGroupId());
        assertEquals("source.amount", journals.get(0).getAttributeId());
        assertEquals(-30, journals.get(0).getDeltaValue().intValue());
        assertEquals(1, journals.get(1).getSequence());
        assertEquals("target.amount", journals.get(1).getAttributeId());
        assertEquals(30, journals.get(1).getDeltaValue().intValue());
    }

    @Test
    public void unbalancedTransferIsRejectedAndRestoresTheRequestObjects() {
        QuantumStores stores = new QuantumStores();
        Balance source = new Balance(100), target = new Balance(20);
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> transfer(stores,
                new Leg("source.amount", source, -30), new Leg("target.amount", target, 25)));
        assertTrue(error.getMessage(), error.getMessage().contains("not conserved"));
        assertEquals(100, source.value());
        assertEquals(20, target.value());
        TransactionContext context = QuantumStores.lastContext();
        assertEquals(0, stores.getQuantumJournalStore().findByTransactionId(context.getId()).size());
    }

    /**
     * A transfer always has two endpoints: the compiler rejects a quantum resource with fewer than two quantum
     * attributes (lang AppSemanticsTest "must declare at least two distinct quantum attributes"), and the emitted
     * {@code $q.conserve()} rejects a group that booked only one position, restoring the request object.
     */
    @Test
    public void oneSidedTransferIsRejectedAndRestoresTheRequestObject() {
        QuantumStores stores = new QuantumStores();
        Balance source = new Balance(100);
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> transfer(stores, new Leg("source.amount", source, -30)));
        assertEquals("quantum group transfer must contain at least two quantum attributes", error.getMessage());
        assertEquals(100, source.value());
        TransactionContext context = QuantumStores.lastContext();
        assertEquals(0, stores.getQuantumJournalStore().findByTransactionId(context.getId()).size());
    }

    @Test
    public void sagaLogRecorderCapturesTheLastBoundary() {
        InMemorySagaLogStore log = new InMemorySagaLogStore();
        debitCredit(new QuantumStores(), new Balance(100), new Balance(20), 30);
        SagaLogEntry entry = new SagaLogRecorder(log).append("REQ-SAGA-1", "transferScenario", "DONE", "transfer completed");
        assertEquals(List.of(entry), log.findAll());
        assertEquals("REQ-SAGA-1", entry.globalSerialNumber());
        assertEquals("transferScenario", entry.serviceName());
        assertEquals("DONE", entry.status());
        TransactionContext context = QuantumStores.lastContext();
        assertEquals(context.getId(), entry.transactionId());
        assertNotNull(entry.quantumBoundaryServiceId());
        assertEquals(context.getQuantumEntanglementBoundary().getServiceId(), entry.quantumBoundaryServiceId());
    }

    @Test
    public void committedBoundaryPayloadReversesExactlyOnce() {
        JdbcQuantumJournalStore store = new JdbcQuantumJournalStore(h2DataSource());
        QuantumStores stores = jdbc(store);
        store.seedCurrentValue("transfer", "source.amount", BigDecimal.valueOf(100));
        store.seedCurrentValue("transfer", "target.amount", BigDecimal.ZERO);
        BusinessTraceContext.execute("GSN-QUANTUM-REVERSAL-1", () -> {
            debitCredit(stores, new Balance(0), new Balance(0), 30);
            return null;
        });
        String payload = QuantumBoundaries.committedPayload().orElseThrow();
        String originalTransactionId = QuantumStores.lastContext().getId();

        QuantumBoundaries.reverseCommitted(stores, payload, null);
        QuantumBoundaries.reverseCommitted(stores, payload, null);

        assertEquals(BigDecimal.valueOf(100).setScale(12), store.findCurrentValue("source.amount").orElseThrow());
        assertEquals(BigDecimal.ZERO.setScale(12), store.findCurrentValue("target.amount").orElseThrow());
        assertEquals(2, store.findByTransactionId(originalTransactionId).size());
        List<QuantumJournalEntry> reversalEntries = store.findByTransactionId(originalTransactionId + ":reversal");
        assertEquals(2, reversalEntries.size());
        assertEquals(QuantumEntanglementBoundary.Status.ROLLED_BACK, reversalEntries.get(0).getStatus());
        assertEquals(30, reversalEntries.get(0).getDeltaValue().intValue());
        assertEquals(-30, reversalEntries.get(1).getDeltaValue().intValue());
    }

    @Test
    public void inMemoryJournalStoreIgnoresDuplicateTransactionAppend() {
        QuantumStores stores = new QuantumStores();
        debitCredit(stores, new Balance(100), new Balance(20), 30);
        TransactionContext context = QuantumStores.lastContext();
        stores.getQuantumJournalStore().append(context, context.getQuantumEntanglementBoundary());
        List<QuantumJournalEntry> journals = stores.getQuantumJournalStore().findByTransactionId(context.getId());
        assertEquals(2, journals.size());
        assertEquals("source.amount", journals.get(0).getAttributeId());
        assertEquals("target.amount", journals.get(1).getAttributeId());
    }

    @Test
    public void inMemoryJournalStoreRejectsIdempotencyKeyReuseWithDifferentBoundary() {
        QuantumStores stores = new QuantumStores();
        debitCredit(stores, new Balance(100), new Balance(20), 30);
        TransactionContext context = QuantumStores.lastContext();
        QuantumEntanglementBoundary conflicting = new QuantumEntanglementBoundary(
                "different-boundary", context.getQuantumEntanglementBoundary().getResourceIds());
        for (QuantumConservationRecord record : context.getQuantumEntanglementBoundary().getRecords())
            conflicting.addRecord(record);
        conflicting.markCommitted();
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> stores.getQuantumJournalStore().append(context, conflicting));
        assertTrue(error.getMessage().contains("reused an idempotency key with different boundary or conservation records"));
        assertEquals(2, stores.getQuantumJournalStore().findByTransactionId(context.getId()).size());
    }

    @Test
    public void jdbcJournalStorePersistsJournalAndCurrentValuesInLocalDatabase() {
        JdbcQuantumJournalStore store = new JdbcQuantumJournalStore(h2DataSource());
        debitCredit(jdbc(store), new Balance(100), new Balance(20), 30);
        TransactionContext context = QuantumStores.lastContext();
        String boundaryId = context.getQuantumEntanglementBoundary().getServiceId();
        List<QuantumJournalEntry> journals = store.findByTransactionId(context.getId());
        assertEquals(2, journals.size());
        assertEquals(boundaryId, journals.get(0).getBoundaryServiceId());
        assertEquals(QuantumEntanglementBoundary.Status.COMMITTED, journals.get(0).getStatus());
        List<QuantumJournalEntry> allJournals = store.findAll();
        assertEquals(2, allJournals.size());
        assertEquals(context.getId(), allJournals.get(0).getTransactionId());
        assertEquals(0, allJournals.get(0).getSequence());
        assertEquals("source.amount", allJournals.get(0).getAttributeId());
        assertEquals(1, allJournals.get(1).getSequence());
        assertEquals("target.amount", allJournals.get(1).getAttributeId());
        assertEquals(70, store.findCurrentValue("source.amount").orElseThrow().intValue());
        assertEquals(50, store.findCurrentValue("target.amount").orElseThrow().intValue());
        List<QuantumAttributeValue> currentValues = store.findCurrentValues();
        assertEquals(2, currentValues.size());
        assertEquals("source.amount", currentValues.get(0).attributeId());
        assertEquals(JdbcQuantumJournalStore.DEFAULT_OBJECT_ID, currentValues.get(0).objectId());
        assertEquals(boundaryId, currentValues.get(0).boundaryServiceId());
        assertEquals(context.getId(), currentValues.get(0).transactionId());
        assertEquals(70, currentValues.get(0).currentValue().intValue());
        assertEquals("target.amount", currentValues.get(1).attributeId());
        assertEquals(50, currentValues.get(1).currentValue().intValue());
    }

    @Test
    public void jdbcJournalStoreStoresCurrentValuesByAttributeAndObjectId() {
        JdbcQuantumJournalStore store = new JdbcQuantumJournalStore(h2DataSource());
        store.seedCurrentValue("inventoryAccounting", "Inventory.availableQty", "store-a|sku-1", BigDecimal.valueOf(20));
        store.seedCurrentValue("inventoryAccounting", "Inventory.availableQty", "store-b|sku-1", BigDecimal.valueOf(7));
        store.seedCurrentValue("inventoryAccounting", "Inventory.availableQty", BigDecimal.valueOf(99));
        assertEquals(20, store.findCurrentValue("Inventory.availableQty", "store-a|sku-1").orElseThrow().intValue());
        assertEquals(7, store.findCurrentValue("Inventory.availableQty", "store-b|sku-1").orElseThrow().intValue());
        assertEquals(99, store.findCurrentValue("Inventory.availableQty").orElseThrow().intValue());
        List<QuantumAttributeValue> currentValues = store.findCurrentValues();
        assertEquals(3, currentValues.size());
        assertEquals(JdbcQuantumJournalStore.DEFAULT_OBJECT_ID, currentValues.get(0).objectId());
        assertEquals("store-a|sku-1", currentValues.get(1).objectId());
        assertEquals("store-b|sku-1", currentValues.get(2).objectId());
    }

    @Test
    public void jdbcJournalStoreIgnoresDuplicateTransactionAppend() {
        JdbcQuantumJournalStore store = new JdbcQuantumJournalStore(h2DataSource());
        debitCredit(jdbc(store), new Balance(100), new Balance(20), 30);
        TransactionContext context = QuantumStores.lastContext();
        store.append(context, context.getQuantumEntanglementBoundary());
        assertEquals(2, store.findByTransactionId(context.getId()).size());
        assertEquals(70, store.findCurrentValue("source.amount").orElseThrow().intValue());
        assertEquals(50, store.findCurrentValue("target.amount").orElseThrow().intValue());
    }

    @Test
    public void jdbcJournalStoreRejectsIdempotencyKeyReuseWithDifferentConservationRecords() {
        JdbcQuantumJournalStore store = new JdbcQuantumJournalStore(h2DataSource());
        debitCredit(jdbc(store), new Balance(100), new Balance(20), 30);
        TransactionContext context = QuantumStores.lastContext();
        QuantumEntanglementBoundary conflicting = new QuantumEntanglementBoundary(
                context.getQuantumEntanglementBoundary().getServiceId(), context.getQuantumEntanglementBoundary().getResourceIds());
        conflicting.addRecord(new QuantumConservationRecord("transfer", "source.amount", JdbcQuantumJournalStore.DEFAULT_OBJECT_ID,
                BigDecimal.valueOf(100), BigDecimal.valueOf(-40), BigDecimal.valueOf(60)));
        conflicting.addRecord(new QuantumConservationRecord("transfer", "target.amount", JdbcQuantumJournalStore.DEFAULT_OBJECT_ID,
                BigDecimal.valueOf(20), BigDecimal.valueOf(40), BigDecimal.valueOf(60)));
        conflicting.markCommitted();
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> store.append(context, conflicting));
        assertTrue(error.getMessage().contains("reused an idempotency key with different boundary or conservation records"));
        assertEquals(2, store.findByTransactionId(context.getId()).size());
        assertEquals(70, store.findCurrentValue("source.amount").orElseThrow().intValue());
        assertEquals(50, store.findCurrentValue("target.amount").orElseThrow().intValue());
    }

    /** The update reads the stored values under lock before it moves them: a stale request value never settles. */
    @Test
    public void jdbcTransferLoadsCurrentValuesBeforeTheUpdateMutatesObjects() {
        JdbcQuantumJournalStore store = new JdbcQuantumJournalStore(h2DataSource());
        store.seedCurrentValue("transfer", "source.amount", BigDecimal.valueOf(100));
        store.seedCurrentValue("transfer", "target.amount", BigDecimal.valueOf(20));
        Balance source = new Balance(1), target = new Balance(2);
        debitCredit(jdbc(store), source, target, 30);
        assertEquals(70, source.value());
        assertEquals(50, target.value());
        assertEquals(70, store.findCurrentValue("source.amount").orElseThrow().intValue());
        assertEquals(50, store.findCurrentValue("target.amount").orElseThrow().intValue());
    }

    private static JdbcDataSource h2DataSource() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:quantum-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        return dataSource;
    }
}
