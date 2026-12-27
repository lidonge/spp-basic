package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import com.servpp.service.ngr.LocalBlocks;
import com.servpp.service.ngr.LocalTx;
import com.servpp.service.ngr.QuantumStores;
import com.servpp.service.quantum.settlement.ProvisionCommand;
import com.servpp.service.quantum.settlement.ProvisionResponse;
import com.servpp.service.quantum.settlement.QuantumDefinition;
import com.servpp.service.quantum.settlement.QuantumSettlementService;
import com.servpp.service.quantum.settlement.SettlementCommand;
import com.servpp.service.quantum.settlement.SettlementKey;
import com.servpp.service.quantum.settlement.SettlementResponse;
import com.servpp.service.quantum.settlement.SettlementResponse.Operation;
import com.servpp.service.quantum.settlement.SettlementResponse.Outcome;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Test;

/**
 * Settlement keys of the contexts that settle on their own within one request: roots, NESTED frames, roots of a nested
 * entry of another serial, roots of inbound calls, roots in bound branches. Each settles under a key of its own; a
 * repeated request derives the same keys; the first settling context keeps the bare serial; a reversal (in process, or
 * rebuilt from the committed payload) names the key its original settled under.
 */
public class MultiRootSettleKeyShapesTest {
    private static final QuantumDefinition DEFINITION = new QuantumDefinition(QuantumDefinition.NumberType.LONG, "0", "1000000", 0);
    private static final Map<String, QuantumDefinition> DEFINITIONS = Map.of("Account.balance", DEFINITION,
            "a.amount", DEFINITION, "b.amount", DEFINITION, "c.amount", DEFINITION, "d.amount", DEFINITION);
    @org.junit.Rule public final JournalTestDatabase database = new JournalTestDatabase();
    private final ExecutorService pool = Executors.newFixedThreadPool(2);

    @After public void stop() {
        pool.shutdownNow();
        QuantumStores.clearLastContext();
    }

    static final class Recording implements QuantumSettlementService {
        final List<SettlementCommand> commands = Collections.synchronizedList(new ArrayList<>());
        public String name() { return "fake"; }
        public Set<Capability> capabilities() { return EnumSet.of(Capability.ONE_PHASE, Capability.PROVISIONING); }
        public SettlementResponse settle(SettlementCommand command) { return answer(command, Operation.SETTLE); }
        public SettlementResponse reverse(SettlementCommand command) { return answer(command, Operation.REVERSE); }
        public SettlementResponse query(SettlementKey key) { throw new UnsupportedOperationException(); }
        public ProvisionResponse provision(ProvisionCommand command) {
            return new ProvisionResponse(command.key(), command.definition(), command.expectedPhysicalInitialValue(), Outcome.SUCCESS);
        }
        private SettlementResponse answer(SettlementCommand command, Operation operation) {
            commands.add(command);
            return new SettlementResponse(command.key(), command.originalRequestKey(), operation, Outcome.SUCCESS,
                    Optional.of("receipt"), Optional.empty());
        }
        List<String> keys() { return commands.stream().map(command -> command.key().requestKey()).toList(); }
    }

    private static TransactionContext root() {
        return new TransactionContext(Map.of("accounting", TransactionMode.QUANTUM));
    }

    /** Books a transfer on the context's own boundary and settles it. */
    private static TransactionContext settle(SettlementQuantumAccessAdapter adapter, TransactionContext context, String from, String to) {
        QuantumEntanglementBoundary boundary = context.getQuantumEntanglementBoundary();
        BigDecimal change = BigDecimal.TEN, before = new BigDecimal("100");
        boundary.addRecord(new QuantumConservationRecord("g", "Account.balance", from, before, change.negate(), before.subtract(change)));
        boundary.addRecord(new QuantumConservationRecord("g", "Account.balance", to, before, change, before.add(change)));
        adapter.commit(context, boundary);
        return context;
    }

    private static SettlementQuantumAccessAdapter adapter(Recording service) {
        return new SettlementQuantumAccessAdapter(service, "commerce", DEFINITIONS, 0);
    }

    // ---- a context that does not settle takes no number ----

    /** Guard (green before and after): a context that settles nothing comes first; the only settling root keeps the bare serial. */
    @Test public void aNonSettlingContextFirstLeavesTheSettlingRootTheBareSerial() {
        Recording service = new Recording();
        var adapter = adapter(service);
        BusinessTraceContext.execute("REQ-IDLE", () -> {
            TransactionContext idle = root();
            adapter.commit(idle, idle.getQuantumEntanglementBoundary()); // no records: nothing nets, nothing is sent
            new TransactionContext(Map.of("orders", TransactionMode.LOCAL)); // a LOCAL block without quantum
            settle(adapter, root(), "A", "B");
            return null;
        });
        assertEquals(List.of("REQ-IDLE"), service.keys());
    }

    // ---- NESTED frames settle on their own ----

    private static JdbcDataSource h2() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:multi-root-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        return dataSource;
    }

    /** A NESTED block inside a root, both moving quantum through the generated block form. */
    private static List<String> nestedInRoot(String serial) {
        Recording service = new Recording();
        QuantumStores stores = new QuantumStores();
        stores.setQuantumAccessAdapter(adapter(service));
        var repository = h2();
        var a = new LocalTxNestedQuantumTest.Balance(100);
        var b = new LocalTxNestedQuantumTest.Balance(100);
        var c = new LocalTxNestedQuantumTest.Balance(100);
        var d = new LocalTxNestedQuantumTest.Balance(100);
        BusinessTraceContext.execute(serial, () -> {
            QuantumStores.with(stores, () -> LocalTxNestedQuantumTest.block(TransactionPropagation.REQUIRED, () -> LocalTx.begin(repository),
                    () -> LocalTxNestedQuantumTest.block(TransactionPropagation.NESTED, () -> LocalTx.begin(repository), null,
                            new LocalTxNestedQuantumTest.Leg("c.amount", c, -10), new LocalTxNestedQuantumTest.Leg("d.amount", d, 10)),
                    new LocalTxNestedQuantumTest.Leg("a.amount", a, -30), new LocalTxNestedQuantumTest.Leg("b.amount", b, 30)));
            return null;
        });
        return service.keys();
    }

    /** Red before the fix: the NESTED frame and its root both settle under the bare serial. */
    @Test public void aNestedFrameSettlesUnderAKeyOfItsOwn() {
        List<String> keys = nestedInRoot("REQ-N");
        assertEquals(2, keys.size());
        assertNotEquals(keys.get(0), keys.get(1));
        assertEquals("the first settling frame keeps the bare serial", "REQ-N", keys.get(0));
        assertEquals(keys, nestedInRoot("REQ-N"));
    }

    // ---- reversal: in process and rebuilt from the payload ----

    @Test public void aForwardSerialCannotTakeAnotherTransfersReversalReceipt() throws java.sql.SQLException {
        var store = new JdbcQuantumJournalStore(database.open());
        var journal = new JournalQuantumSettlement(store);
        var service = commandsTo(journal);
        var adapter = new SettlementQuantumAccessAdapter(service, "commerce", DEFINITIONS);
        var accounts = List.of("A", "B", "C", "D");
        for (String id : accounts) adapter.provisionObject(id, Map.of("Account.balance", 100));
        var first = BusinessTraceContext.execute("REQ", () -> settle(adapter, root(), "A", "B"));
        var second = BusinessTraceContext.execute("REQ:reversal", () -> settle(adapter, root(), "C", "D"));
        var boundary = first.getQuantumEntanglementBoundary();
        var reversal = adapter.command(Operation.REVERSE, first, boundary).orElseThrow();
        var forward = new SettlementKey("commerce", second.getSettleKey("commerce"));
        assertEquals(List.of(90, 110, 90, 110), balances(store, accounts));
        adapter.reverse(first, boundary);
        assertEquals(QuantumEntanglementBoundary.Status.ROLLED_BACK, boundary.getStatus());
        assertEquals(List.of(100, 100, 90, 110), balances(store, accounts));
        assertNotEquals(forward, reversal.key());
        assertEquals(Optional.of("REQ"), reversal.originalRequestKey());
        assertReceipt(store, journal.query(forward), QuantumEntanglementBoundary.Status.COMMITTED, "C", "D");
        assertReceipt(store, journal.query(reversal.key()), QuantumEntanglementBoundary.Status.ROLLED_BACK, "A", "B");
        assertEquals(Outcome.SUCCESS, journal.reverse(reversal).outcome());
        assertEquals(List.of(100, 100, 90, 110), balances(store, accounts));
    }

    private static QuantumSettlementService commandsTo(JournalQuantumSettlement journal) {
        // Use the command path. Passing the ledger directly would bypass settlement keys.
        return new QuantumSettlementService() {
            public String name() { return journal.name(); }
            public Set<Capability> capabilities() { return journal.capabilities(); }
            public ProvisionResponse provision(ProvisionCommand command) { return journal.provision(command); }
            public SettlementResponse settle(SettlementCommand command) { return journal.settle(command); }
            public SettlementResponse reverse(SettlementCommand command) { return journal.reverse(command); }
            public SettlementResponse query(SettlementKey key) { return journal.query(key); }
        };
    }

    @Test public void innerSettlementsFromABoundBranchAndTheRootBothBook() throws java.sql.SQLException {
        var store = new JdbcQuantumJournalStore(database.open());
        var adapter = new SettlementQuantumAccessAdapter(commandsTo(new JournalQuantumSettlement(store)), "commerce", DEFINITIONS);
        var accounts = List.of("A", "B");
        for (String id : accounts) adapter.provisionObject(id, Map.of("Account.balance", 100));
        Runnable transfer = () -> BusinessTraceContext.execute("INNER", () -> settle(adapter, root(), "A", "B"));
        BusinessTraceContext.execute("OUTER", () -> {
            BusinessTraceContext.bind(transfer).run();
            assertEquals(List.of(90, 110), balances(store, accounts));
            try {
                transfer.run();
            } catch (RuntimeException failure) {
                throw new AssertionError("second INNER settlement refused: " + failure.getMessage(), failure);
            }
            return null;
        });
        assertEquals("both INNER transfers must book", List.of(80, 120), balances(store, accounts));
    }

    @Test public void innerSettlementKeysFollowBindOrderAcrossAttempts() {
        var forward = innerKeys(false);
        assertEquals(forward, innerKeys(true));
        assertEquals("INNER", forward.get(2));
        assertEquals(3, new HashSet<>(forward).size());
    }

    private static List<String> innerKeys(boolean reverse) {
        return BusinessTraceContext.execute("OUTER", () -> {
            String[] keys = new String[3];
            Runnable first = BusinessTraceContext.bind(() -> keys[0] = innerKey());
            Runnable second = BusinessTraceContext.bind(() -> keys[1] = innerKey());
            if (reverse) second.run();
            first.run();
            keys[2] = innerKey();
            if (!reverse) second.run();
            return List.of(keys);
        });
    }

    private static String innerKey() {
        return BusinessTraceContext.execute("INNER", () -> root().getSettleKey("commerce"));
    }

    @Test public void nestedEntriesKeepSeparateKeysAcrossRetriesAndScheduling() {
        var first = nestedKeys(false);
        assertEquals(first, nestedKeys(false));
        assertEquals(first, nestedKeys(true));
        assertEquals("INNER#0>#0", first.get(0));
        assertEquals("INNER", first.get(1));
        assertEquals(first.toString(), first.size(), new HashSet<>(first).size());
    }

    private static List<String> nestedKeys(boolean reverse) {
        return BusinessTraceContext.execute("OUTER", () -> {
            String[] keys = new String[7];
            Runnable direct = BusinessTraceContext.bind(() -> keys[0] = innerKey());
            Runnable middle = BusinessTraceContext.bind(() -> BusinessTraceContext.execute("MIDDLE", () -> {
                keys[5] = innerKey();
                return null;
            }));
            if (reverse) middle.run();
            direct.run();
            keys[1] = innerKey();
            keys[2] = through("MIDDLE", true);
            keys[3] = through("OTHER", true);
            keys[4] = through("MIDDLE", false);
            if (!reverse) middle.run();
            keys[6] = through("MIDDLE", false);
            return List.of(keys);
        });
    }

    private static String through(String serial, boolean bound) {
        return BusinessTraceContext.execute(serial, () -> {
            if (!bound) return innerKey();
            String[] key = new String[1];
            BusinessTraceContext.bind(() -> key[0] = innerKey()).run();
            return key[0];
        });
    }

    @Test public void nestedTransfersBookIndependentlyAndReplayAndReverseByTheirOwnKey() throws Exception {
        var store = new JdbcQuantumJournalStore(database.open());
        var journal = new JournalQuantumSettlement(store);
        var adapter = new SettlementQuantumAccessAdapter(commandsTo(journal), "pay", DEFINITIONS);
        var accounts = List.of("A", "B");
        for (String id : accounts) adapter.provisionObject(id, Map.of("Account.balance", 100));
        var settled = new ArrayList<TransactionContext>();
        Runnable transfer = () -> BusinessTraceContext.execute("INNER",
                () -> settled.add(settle(adapter, root(), "A", "B")));
        BusinessTraceContext.execute("OUTER", () -> {
            BusinessTraceContext.bind(transfer).run();
            transfer.run();
            for (String serial : List.of("MIDDLE", "OTHER")) {
                BusinessTraceContext.execute(serial, () -> {
                    BusinessTraceContext.bind(transfer).run();
                    return null;
                });
            }
            return null;
        });
        assertEquals(List.of(60, 140), balances(store, accounts));
        var nested = settled.get(2);
        var original = adapter.command(Operation.SETTLE, nested, nested.getQuantumEntanglementBoundary()).orElseThrow();
        var replay = journal.settle(original);
        assertEquals(Outcome.SUCCESS, replay.outcome());
        assertEquals(journal.query(original.key()).receipt(), replay.receipt());
        assertEquals(List.of(60, 140), balances(store, accounts));

        var payload = QuantumBoundaryPayloadCodec.encode(nested).orElseThrow();
        var decoded = QuantumBoundaryPayloadCodec.decode(payload, new InMemoryQuantumJournalStore());
        var reversal = adapter.command(Operation.REVERSE, decoded.context(), decoded.boundary()).orElseThrow();
        assertEquals(Optional.of(original.key().requestKey()), reversal.originalRequestKey());
        assertEquals(original.key().requestKey() + ":reversal", reversal.key().requestKey());
        adapter.reverse(decoded.context(), decoded.boundary());
        assertEquals(Outcome.SUCCESS, journal.reverse(reversal).outcome());
        assertEquals(List.of(70, 130), balances(store, accounts));
    }

    private static List<Integer> balances(JdbcQuantumJournalStore store, List<String> accounts) {
        return accounts.stream().map(id -> store.findCurrentValue("Account.balance", id).orElseThrow().intValueExact()).toList();
    }

    private static void assertReceipt(JdbcQuantumJournalStore store, SettlementResponse response,
                                      QuantumEntanglementBoundary.Status status, String from, String to) {
        assertEquals(Outcome.SUCCESS, response.outcome());
        var entries = store.findByTransactionId(response.receipt().orElseThrow());
        assertEquals(List.of(from, to), entries.stream().map(QuantumJournalEntry::getObjectId).sorted().toList());
        for (var entry : entries) assertEquals(status, entry.getStatus());
    }

    /** Red before the fix: the reversal of the second root names the second root's key, not the first's. */
    @Test public void theReversalOfTheSecondRootNamesItsOwnKeyInProcess() {
        Recording service = new Recording();
        var adapter = adapter(service);
        BusinessTraceContext.execute("REQ-R", () -> {
            settle(adapter, root(), "A", "B");
            TransactionContext second = settle(adapter, root(), "C", "D");
            adapter.reverse(second, second.getQuantumEntanglementBoundary());
            return null;
        });
        SettlementCommand first = service.commands.get(0), secondSettle = service.commands.get(1), reversal = service.commands.get(2);
        assertNotEquals(first.key(), secondSettle.key());
        assertEquals(Optional.of(secondSettle.key().requestKey()), reversal.originalRequestKey());
        assertEquals(secondSettle.key().requestKey() + ":reversal", reversal.key().requestKey());
    }

    /** Red before the fix: rebuilt from its committed payload (another thread, no scope), the reversal still names the second key. */
    @Test public void theReversalOfTheSecondRootNamesItsOwnKeyFromThePayload() throws Exception {
        Recording service = new Recording();
        var adapter = adapter(service);
        String payload = BusinessTraceContext.execute("REQ-P", () -> {
            settle(adapter, root(), "A", "B");
            return QuantumBoundaryPayloadCodec.encode(settle(adapter, root(), "C", "D")).orElseThrow();
        });
        pool.submit(() -> {
            var decoded = QuantumBoundaryPayloadCodec.decode(payload, new InMemoryQuantumJournalStore());
            adapter.reverse(decoded.context(), decoded.boundary());
        }).get(5, TimeUnit.SECONDS);
        SettlementCommand secondSettle = service.commands.get(1), reversal = service.commands.get(2);
        assertNotEquals(service.commands.get(0).key(), secondSettle.key());
        assertEquals(Optional.of(secondSettle.key().requestKey()), reversal.originalRequestKey());
        assertEquals(secondSettle.key().requestKey() + ":reversal", reversal.key().requestKey());
    }

    /** Guard: the payload of the first (bare) root is exactly today's format; its reversal key is today's. */
    @Test public void theFirstRootsPayloadIsUnchanged() {
        Recording service = new Recording();
        var adapter = adapter(service);
        String payload = BusinessTraceContext.execute("REQ-F", () ->
                QuantumBoundaryPayloadCodec.encode(settle(adapter, root(), "A", "B")).orElseThrow());
        assertFalse("no new field when the key is the bare serial", payload.contains("settleKey"));
        var decoded = QuantumBoundaryPayloadCodec.decode(payload, new InMemoryQuantumJournalStore());
        adapter.reverse(decoded.context(), decoded.boundary());
        assertEquals("REQ-F:reversal", service.commands.get(1).key().requestKey());
        assertEquals(Optional.of("REQ-F"), service.commands.get(1).originalRequestKey());
    }

    /** Guard: a payload written before the key change (no key field) reverses under the keys it always had. */
    @Test public void anOldPayloadReversesUnderTodaysKeys() {
        String old = "{\"version\":1,\"transactionId\":\"tx-1\",\"traceId\":\"REQ-OLD\",\"serviceId\":\"accounting\","
                + "\"resourceIds\":[\"accounting\"],\"records\":["
                + "{\"groupId\":\"g\",\"attributeId\":\"Account.balance\",\"objectId\":\"A\",\"beforeValue\":100,\"deltaValue\":-10,\"afterValue\":90,\"minimum\":null,\"maximum\":null},"
                + "{\"groupId\":\"g\",\"attributeId\":\"Account.balance\",\"objectId\":\"B\",\"beforeValue\":100,\"deltaValue\":10,\"afterValue\":110,\"minimum\":null,\"maximum\":null}]}";
        Recording service = new Recording();
        var adapter = adapter(service);
        // even inside a request scope with numbers already drawn, the rebuilt reversal does not draw one
        BusinessTraceContext.execute("REQ-OLD", () -> {
            settle(adapter, root(), "X", "Y");
            var decoded = QuantumBoundaryPayloadCodec.decode(old, new InMemoryQuantumJournalStore());
            adapter.reverse(decoded.context(), decoded.boundary());
            return null;
        });
        SettlementCommand reversal = service.commands.get(1);
        assertEquals("REQ-OLD:reversal", reversal.key().requestKey());
        assertEquals(Optional.of("REQ-OLD"), reversal.originalRequestKey());
    }

    // ---- bound branches ----

    /** Two branches bound in order, each settling one root; {@code aFirst} decides which one settles first. */
    private List<String> branches(boolean aFirst) throws Exception {
        Recording service = new Recording();
        var adapter = adapter(service);
        String[] keys = new String[2];
        BusinessTraceContext.execute("REQ-B", () -> {
            var first = new CountDownLatch(1);
            Runnable a = BusinessTraceContext.bind(() -> {
                if (!aFirst) await(first);
                settle(adapter, root(), "A", "B");
                keys[0] = service.commands.get(service.commands.size() - 1).key().requestKey();
                if (aFirst) first.countDown();
            });
            Runnable b = BusinessTraceContext.bind(() -> {
                if (aFirst) await(first);
                settle(adapter, root(), "C", "D");
                keys[1] = service.commands.get(service.commands.size() - 1).key().requestKey();
                if (!aFirst) first.countDown();
            });
            try {
                Future<?> fa = pool.submit(a), fb = pool.submit(b);
                fa.get(5, TimeUnit.SECONDS);
                fb.get(5, TimeUnit.SECONDS);
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
            return null;
        });
        return List.of(keys);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    /** Red before the fix: roots of two bound branches differ, and do not depend on which one settles first. */
    @Test public void rootsOfTwoBranchesSettleApartWhateverTheOrder() throws Exception {
        List<String> aThenB = branches(true), bThenA = branches(false);
        assertNotEquals(aThenB.get(0), aThenB.get(1));
        assertEquals(aThenB, bThenA);
        assertFalse("a branch's first root is not the bare serial", aThenB.contains("REQ-B"));
    }

    // ---- the encoding never makes two requests share a key ----

    private static List<String> roots(String serial, int count) {
        Recording service = new Recording();
        var adapter = adapter(service);
        BusinessTraceContext.execute(serial, () -> {
            for (int i = 0; i < count; i++) settle(adapter, root(), "A" + i, "B" + i);
            return null;
        });
        return service.keys();
    }

    /** Red before the fix (the roots of one request share a key); the cross-request part holds before and after. */
    @Test public void keysOfDifferentSerialsAndMarkersNeverCollide() {
        List<String> serials = List.of("REQ-1", "REQ-1:reversal", "REQ-1:reversal:reversal", "REQ-11", "REQ-1#1", "REQ-1##1", "REQ-1\\#1", "REQ-1\\", "#", "#0", "\\");
        Set<String> all = new HashSet<>();
        for (String serial : serials) {
            List<String> keys = roots(serial, 3);
            assertEquals(serial, 3, new HashSet<>(keys).size());
            for (String key : keys) {
                assertTrue("key " + key + " of " + serial + " is taken", all.add(key));
                assertTrue(all.add(key + ":reversal"));
            }
        }
    }

    // ---- shapes of the nested-serial defect (green once both fixes are in) ----

    /** Red before the fix: two entries of one inner serial each settle a root. */
    @Test public void rootsOfTwoEntriesOfAnInnerSerialSettleApart() {
        Recording service = new Recording();
        var adapter = adapter(service);
        BusinessTraceContext.execute("OUTER", () -> {
            BusinessTraceContext.execute("INNER", () -> settle(adapter, root(), "A", "B"));
            BusinessTraceContext.execute("INNER", () -> settle(adapter, root(), "C", "D"));
            return null;
        });
        assertEquals("INNER", service.keys().get(0));
        assertNotEquals(service.keys().get(0), service.keys().get(1));
    }

    /** Red before the fix: two inbound calls of one request (entry markers #0 and #1) each settle a root. */
    @Test public void rootsOfTwoInboundCallsSettleApart() {
        Recording service = new Recording();
        var adapter = adapter(service);
        for (String entry : new String[] {"#0", "#1"})
            BusinessTraceContext.execute("invocation:" + entry, () ->
                    BusinessTraceContext.execute("REQ-IN", entry, () -> settle(adapter, root(), "A", "B")));
        assertEquals("REQ-IN", service.keys().get(0));
        assertNotEquals(service.keys().get(0), service.keys().get(1));
    }

    // ---- an over-long key is refused before anything is written ----

    private static final int COLUMN = 128;

    /** The local journal stores "namespace/key" (and its reversal) in a varchar(128): a key that does not fit is refused. */
    @Test public void aKeyThatDoesNotFitTheJournalIsRefusedExplicitly() {
        var store = new JdbcQuantumJournalStore(h2());
        var journal = new JournalQuantumSettlement(store);
        var adapter = new SettlementQuantumAccessAdapter(journal, "commerce", DEFINITIONS, 0);
        adapter.provisionObject("A", Map.of("Account.balance", 100));
        adapter.provisionObject("B", Map.of("Account.balance", 100));
        String fits = "F".repeat(COLUMN - "commerce/".length() - ":reversal".length());
        String tooLong = fits + "X";
        for (String serial : List.of(fits, tooLong)) {
            SettlementCommand command = BusinessTraceContext.execute(serial, () -> {
                TransactionContext context = root();
                QuantumEntanglementBoundary boundary = context.getQuantumEntanglementBoundary();
                boundary.addRecord(new QuantumConservationRecord("g", "Account.balance", "A", new BigDecimal("100"), new BigDecimal("-1"), new BigDecimal("99")));
                boundary.addRecord(new QuantumConservationRecord("g", "Account.balance", "B", new BigDecimal("100"), BigDecimal.ONE, new BigDecimal("101")));
                return adapter.command(Operation.SETTLE, context, boundary).orElseThrow();
            });
            SettlementResponse response = journal.settle(command);
            if (serial.equals(fits)) {
                assertEquals(Outcome.SUCCESS, response.outcome());
            } else {
                assertEquals(Outcome.BUSINESS_FAILED, response.outcome());
                assertEquals("SETTLEMENT_KEY_TOO_LONG", response.failureReason().orElseThrow().code());
                assertEquals(Outcome.NOT_RECEIVED, journal.query(command.key()).outcome());
            }
        }
    }
}
