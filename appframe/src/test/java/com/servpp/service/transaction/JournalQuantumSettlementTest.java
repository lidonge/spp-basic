package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.servpp.service.quantum.settlement.AmountTransfer;
import com.servpp.service.quantum.settlement.LogicalQuantumKey;
import com.servpp.service.quantum.settlement.ProvisionCommand;
import com.servpp.service.quantum.settlement.ProvisionResponse;
import com.servpp.service.quantum.settlement.QuantumDefinition;
import com.servpp.service.quantum.settlement.QuantumMutation;
import com.servpp.service.quantum.settlement.QuantumSettlementService.Capability;
import com.servpp.service.quantum.settlement.SettlementCommand;
import com.servpp.service.quantum.settlement.SettlementKey;
import com.servpp.service.quantum.settlement.SettlementResponse;
import com.servpp.service.quantum.settlement.SettlementResponse.Outcome;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

public class JournalQuantumSettlementTest {
    private static final QuantumDefinition DEFINITION =
            new QuantumDefinition(QuantumDefinition.NumberType.LONG, "-1000000", "1000000", 0);

    @Rule public final JournalTestDatabase database = new JournalTestDatabase();

    private JdbcQuantumJournalStore store;
    private JournalQuantumSettlement journal;

    @Before
    public void setUp() throws SQLException {
        store = new JdbcQuantumJournalStore(database.open());
        journal = new JournalQuantumSettlement("localQuantum", store);
        provision("A", "100");
        provision("B", "5");
    }

    private void provision(String object, String value) {
        ProvisionResponse response = journal.provision(
                new ProvisionCommand(new LogicalQuantumKey("ns", "Account.balance", object), DEFINITION, value));
        assertEquals(Outcome.SUCCESS, response.outcome());
    }

    private static QuantumMutation mutation(String object, String delta, QuantumMutation.Interval bounds) {
        return new QuantumMutation(new LogicalQuantumKey("ns", "Account.balance", object), DEFINITION, delta,
                Optional.ofNullable(bounds));
    }

    private static SettlementCommand command(String requestKey, String original, String delta,
                                             QuantumMutation.Interval bounds) {
        return new SettlementCommand(new SettlementKey("ns", requestKey), Optional.ofNullable(original), "res",
                SettlementCommand.AtomicGroupShape.NONE,
                List.of(mutation("A", "-" + delta, bounds), mutation("B", delta, null)));
    }

    private BigDecimal value(String object) {
        return store.findCurrentValue("Account.balance", object).orElseThrow();
    }

    @Test
    public void declaresTheJournalCapabilities() {
        assertEquals("localQuantum", journal.name());
        assertTrue(journal.capabilities().containsAll(List.of(Capability.ONE_PHASE,
                Capability.INVOCATION_BOUNDS, Capability.PROVISIONING, Capability.SHARED_LOCAL_TRANSACTION)));
        assertFalse(journal.capabilities().contains(Capability.TWO_PHASE));
        assertThrows(UnsupportedOperationException.class, () -> journal.reserve(command("r", null, "1", null)));
    }

    @Test
    public void settlesOnTheJournalAndRetriesIdempotently() {
        SettlementCommand settle = command("s1", null, "10", null);
        SettlementResponse first = journal.settle(settle);
        assertEquals(Outcome.SUCCESS, first.outcome());
        assertEquals(SettlementResponse.Operation.SETTLE, first.operation());
        assertEquals(0, value("A").compareTo(new BigDecimal("90")));
        assertEquals(0, value("B").compareTo(new BigDecimal("15")));
        assertEquals(2, store.findAll().size());

        SettlementResponse retry = journal.settle(settle);
        assertEquals(Outcome.SUCCESS, retry.outcome());
        assertEquals(first.receipt(), retry.receipt());
        assertEquals(2, store.findAll().size());
        assertEquals(0, value("A").compareTo(new BigDecimal("90")));

        SettlementResponse drift = journal.settle(command("s1", null, "11", null));
        assertEquals(Outcome.BUSINESS_FAILED, drift.outcome());
        assertEquals(0, value("A").compareTo(new BigDecimal("90")));
        assertEquals(Outcome.SUCCESS, journal.query(settle.key()).outcome());
        assertEquals(Outcome.NOT_RECEIVED, journal.query(new SettlementKey("ns", "never")).outcome());
    }

    @Test
    public void anExistingForwardReceiptCannotConfirmAReversal() {
        assertEquals(Outcome.SUCCESS, journal.settle(command("s1", null, "10", null)).outcome());
        // A pre-upgrade caller could have used this key for an unrelated forward payment.
        assertEquals(Outcome.SUCCESS, journal.settle(command("s1:reversal", null, "2", null)).outcome());
        var refused = journal.reverse(command("s1:reversal", "s1", "10", null));
        assertEquals(Outcome.BUSINESS_FAILED, refused.outcome());
        assertEquals("QUANTUM_REVERSAL_RETRY_MISMATCH", refused.failureReason().orElseThrow().code());
        assertEquals(88, value("A").intValueExact());
        assertEquals(17, value("B").intValueExact());
    }

    @Test
    public void legacyReversalWithoutOriginalFingerprintRefusesRetryWithoutChangingTheJournal() throws SQLException {
        assertEquals(Outcome.SUCCESS, journal.settle(command("s1", null, "10", null)).outcome());
        var reversal = command("s1:reversal", "s1", "10", null);
        assertEquals(Outcome.SUCCESS, journal.reverse(reversal).outcome());
        // Model a 26.12.5 receipt by clearing only the original transaction fingerprint.
        try (var connection = store.getDataSource().getConnection(); var sql = connection.createStatement()) {
            assertEquals(1, sql.executeUpdate("""
                    update quantum_journal set request_fingerprint = null
                    where transaction_id = 'ns/s1:reversal' and request_fingerprint is not null
                    """));
        }
        var before = journalRows();
        assertEquals(4, before.size());
        var reopened = new JournalQuantumSettlement(new JdbcQuantumJournalStore(store.getDataSource()));
        var refused = reopened.reverse(reversal);
        assertEquals(Outcome.BUSINESS_FAILED, refused.outcome());
        assertEquals("QUANTUM_REVERSAL_RETRY_MISMATCH", refused.failureReason().orElseThrow().code());
        assertTrue(refused.receipt().isEmpty());
        assertEquals(100, value("A").intValueExact());
        assertEquals(5, value("B").intValueExact());
        assertEquals(before, journalRows());
    }

    private List<List<Object>> journalRows() throws SQLException {
        var rows = new ArrayList<List<Object>>();
        try (var connection = store.getDataSource().getConnection(); var sql = connection.createStatement();
             var result = sql.executeQuery("select * from quantum_journal order by transaction_id, sequence_no")) {
            int columns = result.getMetaData().getColumnCount();
            while (result.next()) {
                var row = new ArrayList<Object>(columns);
                for (int column = 1; column <= columns; column++) row.add(result.getObject(column));
                rows.add(row);
            }
        }
        return rows;
    }

    @Test
    public void reversalReceiptBelongsToOneOriginalEvenForEqualPayments() {
        for (String key : List.of("s1", "s2"))
            assertEquals(Outcome.SUCCESS, journal.settle(command(key, null, "10", null)).outcome());
        var first = command("R", "s1", "10", null);
        assertEquals(Outcome.SUCCESS, journal.reverse(first).outcome());
        var reopened = new JournalQuantumSettlement(new JdbcQuantumJournalStore(store.getDataSource()));
        assertEquals(Outcome.SUCCESS, reopened.reverse(first).outcome());
        var refused = reopened.reverse(command("R", "s2", "10", null));
        assertEquals(Outcome.BUSINESS_FAILED, refused.outcome());
        assertEquals("QUANTUM_REVERSAL_RETRY_MISMATCH", refused.failureReason().orElseThrow().code());
        assertTrue(refused.receipt().isEmpty());
        assertEquals(90, value("A").intValueExact());
        assertEquals(15, value("B").intValueExact());
        assertEquals(6, store.findAll().size());
        assertEquals(Outcome.SUCCESS, reopened.reverse(command("R2", "s2", "10", null)).outcome());
        assertEquals(100, value("A").intValueExact());
        assertEquals(5, value("B").intValueExact());
    }

    @Test
    public void reversesWithForwardDeltasAndRetriesIdempotently() {
        journal.settle(command("s1", null, "10", null));
        SettlementCommand reversal = command("s1:reversal", "s1", "10", null);

        SettlementResponse reversed = journal.reverse(reversal);
        assertEquals(Outcome.SUCCESS, reversed.outcome());
        assertEquals(SettlementResponse.Operation.REVERSE, reversed.operation());
        assertEquals(Optional.of("s1"), reversed.originalRequestKey());
        assertEquals(0, value("A").compareTo(new BigDecimal("100")));
        assertEquals(0, value("B").compareTo(new BigDecimal("5")));
        int rows = store.findAll().size();

        assertEquals(Outcome.SUCCESS, journal.reverse(reversal).outcome());
        assertEquals(rows, store.findAll().size());
        assertEquals(0, value("A").compareTo(new BigDecimal("100")));
    }

    private static SettlementCommand pay(String id, String original, QuantumMutation.Interval floor) {
        return new SettlementCommand(new SettlementKey("ns", id), Optional.ofNullable(original), "res",
                SettlementCommand.AtomicGroupShape.NONE,
                List.of(mutation("A", "-10", null), mutation("B", "10", floor)));
    }

    @Test
    public void spentPayeeCannotBeOverdrawnEvenWhenRetryOmitsOriginalBounds() {
        var floor = new QuantumMutation.Interval("0", null);
        assertEquals(Outcome.SUCCESS, journal.settle(pay("pay", null, floor)).outcome());
        var spend = new SettlementCommand(new SettlementKey("ns", "spend"), Optional.empty(), "res",
                SettlementCommand.AtomicGroupShape.NONE,
                List.of(mutation("B", "-15", floor), mutation("A", "15", null)));
        assertEquals(Outcome.SUCCESS, journal.settle(spend).outcome());
        var reopened = new JournalQuantumSettlement(new JdbcQuantumJournalStore(store.getDataSource()));
        for (var reversal : List.of(pay("r", "pay", floor), pay("r2", "pay", null))) {
            var result = reopened.reverse(reversal);
            assertEquals(Outcome.BUSINESS_FAILED, result.outcome());
            assertEquals("QUANTUM_BOUND_REJECTED", result.failureReason().orElseThrow().code());
            assertEquals(0, value("A").compareTo(BigDecimal.valueOf(105)));
            assertEquals(0, value("B").signum());
            assertEquals(4, store.findAll().size());
        }
    }

    @Test
    public void originalScaledBindingAloneConstrainsTheReverseDebit() {
        var cents = new QuantumDefinition(QuantumDefinition.NumberType.LONG, "500", "100000", 2);
        var credit = new QuantumMutation(new LogicalQuantumKey("ns", "Account.balance", "B"), cents, "10");
        var pay = new SettlementCommand(new SettlementKey("ns", "scaled"), Optional.empty(), "res",
                SettlementCommand.AtomicGroupShape.NONE, List.of(mutation("A", "-10", null), credit));
        assertEquals(Outcome.SUCCESS, journal.settle(pay).outcome());
        store.seedCurrentValue("g", "Account.balance", "B", new BigDecimal("14.99"));
        var result = journal.reverse(pay("r", "scaled", null));
        assertEquals(Outcome.BUSINESS_FAILED, result.outcome());
        assertEquals("QUANTUM_BOUND_REJECTED", result.failureReason().orElseThrow().code());
        assertEquals(0, value("B").compareTo(new BigDecimal("14.99")));
    }

    @Test
    public void aRefusedReversalInASharedScopeLeavesNoPartialWrites() {
        // B starts below this invocation's floor. The original credit satisfies it, the reverse debit would not.
        var floor = new QuantumMutation.Interval("5.0000000000001", null);
        assertEquals(Outcome.SUCCESS, journal.settle(pay("pay", null, floor)).outcome());
        assertEquals(Outcome.BUSINESS_FAILED, journal.settle(pay("pay", null, null)).outcome());
        journal.executeInAccessScope(() ->
                assertEquals(Outcome.BUSINESS_FAILED, journal.reverse(pay("r", "pay", floor)).outcome()));
        assertEquals(0, value("A").compareTo(BigDecimal.valueOf(90)));
        assertEquals(0, value("B").compareTo(BigDecimal.valueOf(15)));
        assertEquals(2, store.findAll().size());
    }

    @Test
    public void upgradeCannotInventMissingBoundsForOldCommandRows() throws Exception {
        assertEquals(Outcome.SUCCESS, journal.settle(pay("old", null, null)).outcome());
        try (var connection = store.getDataSource().getConnection(); var sql = connection.createStatement()) {
            // Restore the pre-b27e9a07 schema while keeping the committed payment and positions.
            sql.execute("alter table quantum_journal drop column minimum_value");
            sql.execute("alter table quantum_journal drop column maximum_value");
            if (database.usesPostgres()) {
                try (var resource = getClass().getResourceAsStream("/db/postgresql/quantum-journal-reversal-bounds.sql")) {
                    String migration = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
                    sql.execute(migration);
                    sql.execute(migration);
                }
            }
        }
        var migratedStore = new JdbcQuantumJournalStore(store.getDataSource());
        var oldRows = migratedStore.findAll();
        assertEquals(2, oldRows.size());
        assertTrue(oldRows.stream().allMatch(row -> row.getMinimum() == null && row.getMaximum() == null));
        var migrated = new JournalQuantumSettlement(migratedStore);
        var result = migrated.reverse(pay("r-old", "old", null));
        assertEquals(Outcome.BUSINESS_FAILED, result.outcome());
        assertEquals("ORIGINAL_BOUNDS_MISSING", result.failureReason().orElseThrow().code());
        assertEquals(2, migratedStore.findAll().size());
        assertEquals(0, value("A").compareTo(BigDecimal.valueOf(90)));
        assertEquals(0, value("B").compareTo(BigDecimal.valueOf(15)));
        assertEquals(Outcome.SUCCESS, migrated.settle(pay("new", null, null)).outcome());
        assertEquals(Outcome.SUCCESS, migrated.reverse(pay("r-new", "new", null)).outcome());
        assertEquals(0, value("B").compareTo(BigDecimal.valueOf(15)));
    }

    @Test
    public void repeatedPositionsCheckTheFinalNetAgainstAllDeclaredLimits() {
        var original = new QuantumEntanglementBoundary("res", List.of("res"));
        // B received 10 then paid 5. A reverse intermediate of -5 is legal when the final balance is 0.
        original.addRecord(new QuantumConservationRecord("g", "Account.balance", "B", BigDecimal.ZERO,
                BigDecimal.TEN, BigDecimal.TEN, BigDecimal.ZERO, null));
        original.addRecord(new QuantumConservationRecord("g", "Account.balance", "B", BigDecimal.TEN,
                BigDecimal.valueOf(-5), BigDecimal.valueOf(5)));
        original.addRecord(new QuantumConservationRecord("g", "Account.balance", "A", BigDecimal.valueOf(105),
                BigDecimal.valueOf(-5), BigDecimal.valueOf(100)));
        original.markCommitted();
        var reversal = TransactionContext.reversal("r", null, List.of("res"), store);
        store.seedCurrentValue("g", "Account.balance", "B", BigDecimal.valueOf(4));
        assertThrows(QuantumBoundRejection.class, () -> store.reverseDeltas(reversal, original));
        assertTrue(store.findAll().isEmpty());
        store.seedCurrentValue("g", "Account.balance", "B", BigDecimal.valueOf(5));
        store.reverseDeltas(reversal, original);
        assertEquals(0, value("B").signum());
        assertEquals(0, value("A").compareTo(BigDecimal.valueOf(105)));
    }

    @Test
    public void reverseToTheDeclaredFloorOnce() {
        var floor = new QuantumMutation.Interval("5", null);
        assertEquals(Outcome.SUCCESS, journal.settle(pay("pay", null, floor)).outcome());
        var reverse = pay("r", "pay", floor);
        assertEquals(Outcome.SUCCESS, journal.reverse(reverse).outcome());
        assertEquals(Outcome.SUCCESS, journal.reverse(reverse).outcome());
        assertEquals(0, value("A").compareTo(BigDecimal.valueOf(100)));
        assertEquals(0, value("B").compareTo(BigDecimal.valueOf(5)));
        assertEquals(4, store.findAll().size());
    }

    @Test
    public void reversalOfAnUnknownOrDifferentOriginalFailsWithoutChange() {
        assertEquals(Outcome.BUSINESS_FAILED,
                journal.reverse(command("x:reversal", "x", "10", null)).outcome());
        journal.settle(command("s1", null, "10", null));
        SettlementResponse mismatch = journal.reverse(command("s1:reversal", "s1", "9", null));
        assertEquals(Outcome.BUSINESS_FAILED, mismatch.outcome());
        assertEquals(0, value("A").compareTo(new BigDecimal("90")));
        assertThrows(IllegalArgumentException.class, () -> journal.reverse(command("s2", null, "10", null)));
    }

    @Test
    public void invocationBoundsRejectAtomicallyAsBusinessFailure() {
        SettlementResponse rejected = journal.settle(command("b1", null, "150",
                new QuantumMutation.Interval("0", null)));
        assertEquals(Outcome.BUSINESS_FAILED, rejected.outcome());
        assertTrue(rejected.failureReason().orElseThrow().message().contains("Account.balance"));
        assertEquals(0, value("A").compareTo(new BigDecimal("100")));
        assertEquals(0, value("B").compareTo(new BigDecimal("5")));
        assertEquals(Outcome.NOT_RECEIVED, journal.query(new SettlementKey("ns", "b1")).outcome());

        assertEquals(Outcome.SUCCESS, journal.settle(command("b2", null, "50",
                new QuantumMutation.Interval("0", null))).outcome());
    }

    @Test
    public void settlementNeverAllocatesAQuantumImplicitly() {
        SettlementCommand missing = new SettlementCommand(new SettlementKey("ns", "m1"), Optional.empty(), "res",
                SettlementCommand.AtomicGroupShape.NONE,
                List.of(mutation("A", "-1", null), mutation("GHOST", "1", null)));
        SettlementResponse response = journal.settle(missing);
        assertEquals(Outcome.BUSINESS_FAILED, response.outcome());
        assertTrue("QUANTUM_NOT_PROVISIONED".equals(response.failureReason().orElseThrow().code()));
        assertEquals(0, value("A").compareTo(new BigDecimal("100")));
    }

    @Test
    public void provisioningIsIdempotentAndRejectsDrift() {
        LogicalQuantumKey key = new LogicalQuantumKey("ns", "Account.balance", "A");
        assertEquals(Outcome.SUCCESS, journal.provision(new ProvisionCommand(key, DEFINITION, "100")).outcome());
        assertEquals(Outcome.BUSINESS_FAILED, journal.provision(new ProvisionCommand(key, DEFINITION, "7")).outcome());
        assertEquals(0, value("A").compareTo(new BigDecimal("100")));
    }

    @Test
    public void inMemoryJournalOffersOnlyTheLedgerPath() {
        JournalQuantumSettlement memory = new JournalQuantumSettlement(new InMemoryQuantumJournalStore());
        assertFalse(memory.capabilities().contains(Capability.PROVISIONING));
        assertFalse(memory.capabilities().contains(Capability.INVOCATION_BOUNDS));
        assertThrows(UnsupportedOperationException.class, () -> memory.settle(command("s", null, "1", null)));
    }

    private static SettlementCommand deferred(String requestKey, String expression, String operand,
                                              QuantumMutation.Interval bounds) {
        var source = mutation("A", "0", bounds);
        var target = mutation("B", "0", null);
        var read = operand.equals("A") ? source : mutation(operand, "0", null);
        var mutations = read == source ? List.of(source, target) : List.of(source, target, read);
        var transfer = new AmountTransfer(source.key(), target.key(), expression, Map.of("balance", read.key()), Map.of());
        return new SettlementCommand(new SettlementKey("ns", requestKey), Optional.empty(), "res",
                SettlementCommand.AtomicGroupShape.NONE, mutations, List.of(transfer));
    }

    @Test
    public void deferredRetryReturnsTheSavedResultWithoutAnotherDebit() {
        var first = journal.settle(deferred("half", "$balance * 0.5", "A", null));
        assertEquals(Outcome.SUCCESS, first.outcome());
        assertEquals(first, new JournalQuantumSettlement(store).settle(deferred("half", "$balance * 0.5", "A", null)));
        assertEquals(0, value("A").compareTo(new BigDecimal("50")));
        assertEquals(0, value("B").compareTo(new BigDecimal("55")));
        assertEquals(2, store.findByTransactionId("ns/half").size());
    }

    @Test
    public void aDifferentExpressionWithTheSameResultIsAChangedPayload() {
        var first = journal.settle(deferred("zero-expr", "$balance * 0", "A", null));
        assertEquals(Outcome.SUCCESS, first.outcome());
        var drift = journal.settle(deferred("zero-expr", "$balance - $balance", "A", null));
        assertEquals("IDEMPOTENCY_PAYLOAD_MISMATCH", drift.failureReason().orElseThrow().code());
        assertEquals(first, journal.settle(deferred("zero-expr", "$balance * 0", "A", null)));
    }

    @Test
    public void aFixedRequestCannotReplayTheSameEvaluatedVector() {
        assertEquals(Outcome.SUCCESS, journal.settle(deferred("fixed", "$balance * 0.5", "A", null)).outcome());
        var drift = journal.settle(command("fixed", null, "50", null));
        assertEquals("IDEMPOTENCY_PAYLOAD_MISMATCH", drift.failureReason().orElseThrow().code());
        assertEquals(2, store.findByTransactionId("ns/fixed").size());
        assertEquals(0, value("A").compareTo(new BigDecimal("50")));
    }

    @Test
    public void migratedRowsUseTheOriginalDeltaComparison() throws Exception {
        var fixed = command("legacy-fixed", null, "10", null);
        var deferred = deferred("legacy-deferred", "$balance * 0.5", "A", null);
        var saved = journal.settle(fixed);
        assertEquals(Outcome.SUCCESS, saved.outcome());
        assertEquals(Outcome.SUCCESS, journal.settle(deferred).outcome());
        try (var connection = store.getDataSource().getConnection(); var sql = connection.createStatement()) {
            sql.execute("alter table quantum_journal drop column request_fingerprint");
            if (database.usesPostgres()) {
                try (var migration = getClass().getResourceAsStream(
                        "/db/postgresql/quantum-journal-request-fingerprint.sql")) {
                    String ddl = new String(migration.readAllBytes(), StandardCharsets.UTF_8);
                    sql.execute(ddl);
                    sql.execute(ddl);
                }
            }
        }
        var migrated = new JdbcQuantumJournalStore(store.getDataSource());
        var service = new JournalQuantumSettlement(migrated);
        assertEquals(4, migrated.findAll().size());
        assertTrue(migrated.findAll().stream().allMatch(row -> row.requestFingerprint() == null));
        assertEquals(saved, service.settle(fixed));
        assertEquals("IDEMPOTENCY_PAYLOAD_MISMATCH", service.settle(deferred).failureReason().orElseThrow().code());
        assertEquals(0, value("A").compareTo(new BigDecimal("45")));
        assertEquals(0, value("B").compareTo(new BigDecimal("60")));
    }

    @Test
    public void deferredZeroNetRetryKeepsTheSavedReceipt() {
        var command = deferred("net-zero", "$balance * 0.5", "A", null);
        var transfer = command.transfers().getFirst();
        var offset = new AmountTransfer(transfer.to(), transfer.from(), transfer.expr(), transfer.operands(), Map.of());
        var zeroNet = new SettlementCommand(command.key(), Optional.empty(), command.resourceName(), command.shape(),
                command.mutations(), List.of(transfer, offset));
        var first = journal.settle(zeroNet);
        assertEquals(Outcome.SUCCESS, first.outcome());
        assertEquals(first, journal.settle(zeroNet));
        assertEquals(0, value("A").compareTo(new BigDecimal("100")));
        assertEquals(0, value("B").compareTo(new BigDecimal("5")));
        assertEquals(2, store.findByTransactionId("ns/net-zero").size());
    }

    @Test
    public void deferredRetryMatchesReadOnlyOperandIdentityAndBounds() {
        provision("C", "10");
        provision("D", "10");
        var bounds = new QuantumMutation.Interval("0", null);
        var first = journal.settle(deferred("read", "$balance", "C", bounds));
        assertEquals(Outcome.SUCCESS, first.outcome());
        assertEquals(first, journal.settle(deferred("read", "$balance", "C", bounds)));
        assertEquals("IDEMPOTENCY_PAYLOAD_MISMATCH", journal.settle(deferred("read", "$balance", "D", bounds))
                .failureReason().orElseThrow().code());
        assertEquals("IDEMPOTENCY_PAYLOAD_MISMATCH", journal.settle(deferred("read", "$balance", "C", null))
                .failureReason().orElseThrow().code());
        assertEquals(0, value("C").compareTo(BigDecimal.TEN));
        assertEquals(0, value("A").compareTo(new BigDecimal("90")));
        assertEquals(3, store.findByTransactionId("ns/read").size());
    }

    @Test
    public void aRefusedDeferredCommandDoesNotJournalSuccessInASharedScope() {
        var refused = deferred("refused", "$balance * 0.5", "A", new QuantumMutation.Interval("60", null));
        journal.executeInAccessScope(() -> {
            for (int attempt = 0; attempt < 2; attempt++) {
                var result = journal.settle(refused);
                assertEquals("QUANTUM_BOUND_REJECTED", result.failureReason().orElseThrow().code());
            }
        });
        assertEquals(Outcome.NOT_RECEIVED, journal.query(refused.key()).outcome());
        assertEquals(100, value("A").intValueExact());
        assertEquals(5, value("B").intValueExact());
    }

    @Test
    public void concurrentDeferredRetriesReturnTheSameReceipt() throws Exception {
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> {
                start.await();
                return journal.settle(deferred("deferred-race", "$balance * 0.5", "A", null));
            });
            var second = executor.submit(() -> {
                start.await();
                return journal.settle(deferred("deferred-race", "$balance * 0.5", "A", null));
            });
            start.countDown();
            var saved = first.get(15, TimeUnit.SECONDS);
            assertEquals(Outcome.SUCCESS, saved.outcome());
            assertEquals(saved, second.get(15, TimeUnit.SECONDS));
        }
        assertEquals(0, value("A").compareTo(new BigDecimal("50")));
        assertEquals(0, value("B").compareTo(new BigDecimal("55")));
        assertEquals(2, store.findByTransactionId("ns/deferred-race").size());
    }

    @Test
    public void concurrentChangedPayloadOnDisjointPositionsReturnsMismatch() throws Exception {
        provision("C", "100");
        provision("D", "5");
        var a = deferred("collision", "$balance * 0.5", "A", null);
        var source = mutation("C", "0", null);
        var target = mutation("D", "0", null);
        var transfer = new AmountTransfer(source.key(), target.key(), "$balance * 0.5",
                Map.of("balance", source.key()), Map.of());
        var b = new SettlementCommand(a.key(), Optional.empty(), a.resourceName(), a.shape(),
                List.of(source, target), List.of(transfer));
        var insertRace = new CyclicBarrier(2);
        var racingStore = new JdbcQuantumJournalStore(store.getDataSource()) {
            @Override
            List<QuantumJournalEntry> appendSettlement(TransactionContext context, QuantumEntanglementBoundary boundary,
                                                       String fingerprint) {
                try {
                    insertRace.await(10, TimeUnit.SECONDS);
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
                return super.appendSettlement(context, boundary, fingerprint);
            }
        };
        var service = new JournalQuantumSettlement(racingStore);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var submitA = executor.submit(() -> service.settle(a));
            var submitB = executor.submit(() -> service.settle(b));
            var resultA = submitA.get(15, TimeUnit.SECONDS);
            var resultB = submitB.get(15, TimeUnit.SECONDS);
            boolean aWon = resultA.outcome() == Outcome.SUCCESS;
            assertEquals(Outcome.SUCCESS, (aWon ? resultA : resultB).outcome());
            assertEquals("IDEMPOTENCY_PAYLOAD_MISMATCH", (aWon ? resultB : resultA).failureReason().orElseThrow().code());
            assertEquals(aWon ? 50 : 100, value("A").intValueExact());
            assertEquals(aWon ? 100 : 50, value("C").intValueExact());
        }
        assertEquals(2, store.findByTransactionId("ns/collision").size());
    }

    @Test
    public void concurrentSameKeyCommandsSettleOnceAndBothSucceed() throws Exception {
        SettlementCommand settle = command("race", null, "7", null);
        SettlementResponse[] answers = new SettlementResponse[8];
        Thread[] threads = new Thread[answers.length];
        for (int t = 0; t < threads.length; t++) {
            int index = t;
            threads[t] = new Thread(() -> answers[index] = journal.settle(settle));
            threads[t].start();
        }
        for (Thread thread : threads) thread.join();
        for (SettlementResponse answer : answers) assertEquals(Outcome.SUCCESS, answer.outcome());
        assertEquals(0, value("A").compareTo(new BigDecimal("93")));
        assertEquals(0, value("B").compareTo(new BigDecimal("12")));
        assertEquals(2, store.findByTransactionId("ns/race").size());
    }

    @Test
    public void theConditionalWriteKeepsBoundsAndTheBeforeValueCheck() throws Exception {
        // The bound is a predicate of the single conditional UPDATE: a rejection changes nothing.
        SettlementResponse rejected = journal.settle(command("low", null, "101", new QuantumMutation.Interval("0", null)));
        assertEquals(Outcome.BUSINESS_FAILED, rejected.outcome());
        assertEquals("QUANTUM_BOUND_REJECTED", rejected.failureReason().orElseThrow().code());
        assertEquals(0, value("A").compareTo(new BigDecimal("100")));
        assertTrue(store.findByTransactionId("ns/low").isEmpty());
        // A position changed behind the journal: the write matches no row and the checked path reports it.
        QuantumEntanglementBoundary boundary = new QuantumEntanglementBoundary("res", List.of("res"));
        boundary.addRecord(new QuantumConservationRecord("g", "Account.balance", "A", new BigDecimal("99"),
                new BigDecimal("-1"), new BigDecimal("98")));
        boundary.addRecord(new QuantumConservationRecord("g", "Account.balance", "B", new BigDecimal("5"),
                new BigDecimal("1"), new BigDecimal("6")));
        boundary.markCommitted();
        IllegalStateException stale = assertThrows(IllegalStateException.class, () -> store.append(
                TransactionContext.reversal("stale", null, List.of("res"), store), boundary));
        assertTrue(String.valueOf(stale.getMessage()) + stale.getCause(),
                String.valueOf(stale.getCause() == null ? stale.getMessage() : stale.getCause().getMessage()).contains("does not match before value")
                        || stale.getMessage().contains("does not match before value"));
        assertEquals(0, value("A").compareTo(new BigDecimal("100")));
        assertEquals(0, value("B").compareTo(new BigDecimal("5")));
    }

    @Test public void overlongRetryIsRefusedEvenWhenItsOldReceiptStillExists() throws SQLException {
        var old = command("old", null, "10", null);
        assertEquals(Outcome.SUCCESS, journal.settle(old).outcome());
        var retry = command("x".repeat(117), null, "10", null);
        // Model a legacy receipt whose forward id fits but leaves no room for reversal.
        try (var connection = store.getDataSource().getConnection();
             var sql = connection.prepareStatement(
                     "update quantum_journal set transaction_id=?, request_fingerprint=? where transaction_id=?")) {
            sql.setString(1, "ns/" + retry.key().requestKey());
            sql.setString(2, SettlementRequestFingerprint.of(retry));
            sql.setString(3, "ns/old");
            assertEquals(2, sql.executeUpdate());
        }
        assertEquals(Outcome.SUCCESS, journal.query(retry.key()).outcome());
        var result = journal.settle(retry);
        assertEquals(Outcome.BUSINESS_FAILED, result.outcome());
        assertEquals("SETTLEMENT_KEY_TOO_LONG", result.failureReason().orElseThrow().code());
        assertEquals(Outcome.SUCCESS, journal.query(retry.key()).outcome());
        assertEquals(2, store.findAll().size());
        assertEquals(0, value("A").compareTo(BigDecimal.valueOf(90)));
        assertEquals(0, value("B").compareTo(BigDecimal.valueOf(15)));
    }
}
