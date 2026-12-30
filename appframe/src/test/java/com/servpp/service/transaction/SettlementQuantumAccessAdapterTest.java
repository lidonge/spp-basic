package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.servpp.service.quantum.settlement.ProvisionCommand;
import com.servpp.service.runtime.FailureClassification;
import com.servpp.service.quantum.settlement.ProvisionResponse;
import com.servpp.service.quantum.settlement.QuantumDefinition;
import com.servpp.service.quantum.settlement.QuantumMutation;
import com.servpp.service.quantum.settlement.QuantumSettlementService;
import com.servpp.service.quantum.settlement.SettlementCommand;
import com.servpp.service.quantum.settlement.SettlementCommand.AtomicGroupShape;
import com.servpp.service.quantum.settlement.SettlementKey;
import com.servpp.service.quantum.settlement.SettlementResponse;
import com.servpp.service.quantum.settlement.SettlementResponse.Operation;
import com.servpp.service.quantum.settlement.SettlementResponse.Outcome;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.junit.Test;
import com.servpp.service.quantum.settlement.LogicalQuantumKey;

public class SettlementQuantumAccessAdapterTest {
    private static final QuantumDefinition DEFINITION =
            new QuantumDefinition(QuantumDefinition.NumberType.LONG, "0", "1000000", 0);
    private static final Map<String, QuantumDefinition> DEFINITIONS = Map.of(
            "Account.balance", DEFINITION, "Order.balance", DEFINITION, "Inventory.quantity", DEFINITION);

    /** Records every command and answers with the scripted outcomes (the last one repeats). */
    private static class FakeService implements QuantumSettlementService {
        final List<SettlementCommand> commands = new ArrayList<>();
        final List<Outcome> outcomes;
        Function<SettlementCommand, SettlementKey> echoKey = SettlementCommand::key;
        /** When set, a NOT_RECEIVED answer carries this failure code (e.g. COORDINATOR_RETIRED). */
        String notReceivedCode;
        /** When set, the n-th send's NOT_RECEIVED answer (last repeats) carries codes[n]; null = no code. */
        List<String> notReceivedCodes;

        FakeService(Outcome... outcomes) {
            this.outcomes = List.of(outcomes);
        }

        public String name() { return "fake"; }
        public Set<Capability> capabilities() { return EnumSet.of(Capability.ONE_PHASE, Capability.PROVISIONING); }

        public SettlementResponse settle(SettlementCommand command) { return answer(command, Operation.SETTLE); }
        public SettlementResponse reverse(SettlementCommand command) { return answer(command, Operation.REVERSE); }
        final List<SettlementKey> queried = new ArrayList<>();
        List<Outcome> queryOutcomes;

        public SettlementResponse query(SettlementKey key) {
            if (queryOutcomes == null) throw new UnsupportedOperationException();
            queried.add(key);
            Outcome outcome = queryOutcomes.get(Math.min(queried.size(), queryOutcomes.size()) - 1);
            return new SettlementResponse(key, Optional.empty(), Operation.QUERY, outcome,
                    outcome == Outcome.NOT_RECEIVED ? Optional.empty() : Optional.of("receipt"),
                    outcome == Outcome.BUSINESS_FAILED
                            ? Optional.of(SettlementResponse.FailureReason.of("LOWER_BOUND", "queried"))
                            : Optional.empty());
        }

        public ProvisionResponse provision(ProvisionCommand command) {
            return new ProvisionResponse(command.key(), command.definition(),
                    command.expectedPhysicalInitialValue(), Outcome.SUCCESS);
        }

        private SettlementResponse answer(SettlementCommand command, Operation operation) {
            commands.add(command);
            Outcome outcome = outcomes.get(Math.min(commands.size(), outcomes.size()) - 1);
            return new SettlementResponse(echoKey.apply(command), command.originalRequestKey(), operation, outcome,
                    Optional.of("receipt"), outcome == Outcome.BUSINESS_FAILED ? Optional.of(SettlementResponse.FailureReason.of("LOWER_BOUND", "bound"))
                            : outcome == Outcome.NOT_RECEIVED && notReceivedCodes != null
                            ? Optional.ofNullable(notReceivedCodes.get(Math.min(commands.size(), notReceivedCodes.size()) - 1))
                                    .map(code -> SettlementResponse.FailureReason.of(code, "scripted"))
                            : outcome == Outcome.NOT_RECEIVED && notReceivedCode != null
                            ? Optional.of(SettlementResponse.FailureReason.of(notReceivedCode, "answered by the service")) : Optional.empty());
        }
    }

    private static QuantumEntanglementBoundary boundary(QuantumConservationRecord... records) {
        QuantumEntanglementBoundary boundary = new QuantumEntanglementBoundary("accounting", List.of("accounting"));
        for (QuantumConservationRecord record : records) boundary.addRecord(record);
        return boundary;
    }

    private static QuantumConservationRecord record(String attribute, String object, String delta) {
        BigDecimal change = new BigDecimal(delta);
        BigDecimal before = new BigDecimal("100");
        return new QuantumConservationRecord("g", attribute, object, before, change, before.add(change));
    }

    private static TransactionContext context() {
        return BusinessTraceContext.execute("TRACE-1",
                () -> new TransactionContext(Map.of("globalQuantum", TransactionMode.QUANTUM)));
    }

    private static SettlementQuantumAccessAdapter adapter(QuantumSettlementService service, int retries) {
        return new SettlementQuantumAccessAdapter(service, "commerce", DEFINITIONS, retries);
    }

    @Test
    public void netsRecordsDropsZeroNetAndDerivesTheShape() {
        FakeService service = new FakeService(Outcome.SUCCESS);
        QuantumEntanglementBoundary boundary = boundary(
                record("Account.balance", "A", "-10"), record("Order.balance", "B", "15"),
                record("Order.balance", "B", "-5"), record("Inventory.quantity", "C", "0"),
                record("Inventory.quantity", "D", "3"), record("Inventory.quantity", "D", "-3"));

        adapter(service, 0).commit(context(), boundary);

        SettlementCommand command = service.commands.get(0);
        assertEquals(new SettlementKey("commerce", "TRACE-1"), command.key());
        assertEquals(Optional.empty(), command.originalRequestKey());
        assertEquals("accounting", command.resourceName());
        assertEquals(AtomicGroupShape.NONE, command.shape());
        assertEquals(2, command.mutations().size());
        assertEquals("-10", command.mutations().get(0).delta());
        assertEquals("10", command.mutations().get(1).delta());
        assertEquals(DEFINITION, command.mutations().get(0).definition());
        assertEquals(QuantumEntanglementBoundary.Status.COMMITTED, boundary.getStatus());
    }

    @Test
    public void commandsCarryTheTechnicalAccountNumberAskedOncePerPosition() {
        Map<LogicalQuantumKey, Integer> asked = new java.util.HashMap<>();
        FakeService service = new FakeService(Outcome.SUCCESS) {
            @Override public long accountNumber(LogicalQuantumKey key, QuantumDefinition definition) {
                asked.merge(key, 1, Integer::sum);
                return key.objectId().equals("A") ? 7 : key.objectId().equals("B") ? 0 : -1;
            }
        };
        var adapter = adapter(service, 0);
        for (int i = 0; i < 3; i++) adapter.commit(context(), boundary(record("Account.balance", "A", "-10"),
                record("Order.balance", "B", "6"), record("Inventory.quantity", "C", "4")));

        var mutations = service.commands.get(2).mutations();
        assertEquals(7L, mutations.get(0).accountNo());
        assertEquals(0L, mutations.get(1).accountNo());
        assertEquals(-1L, mutations.get(2).accountNo());
        // a known number is carried, never asked again; a position without one is asked again later
        assertEquals(Integer.valueOf(1), asked.get(new LogicalQuantumKey("commerce", "Account.balance", "A")));
        assertEquals(Integer.valueOf(1), asked.get(new LogicalQuantumKey("commerce", "Order.balance", "B")));
        assertEquals(Integer.valueOf(3), asked.get(new LogicalQuantumKey("commerce", "Inventory.quantity", "C")));
    }

    /** A store whose handles carry a generation: a command with a handle of another generation is refused, applied nowhere. */
    private static final class GenerationService extends FakeService {
        int generation = 1;
        int staleUntil = 0; // answer stale this many times regardless of the numbers (a store that rotates again)
        int asked;
        final List<Long> seenNumbers = new ArrayList<>();

        GenerationService() { super(Outcome.SUCCESS); }

        long handleOf(LogicalQuantumKey key) { return ((long) generation << 8) + (key.objectId().equals("A") ? 1 : 2); }

        @Override public long accountNumber(LogicalQuantumKey key, QuantumDefinition definition) {
            asked++;
            return handleOf(key);
        }

        @Override public SettlementResponse settle(SettlementCommand command) {
            commands.add(command);
            command.mutations().forEach(m -> seenNumbers.add(m.accountNo()));
            boolean stale = staleUntil > 0 || command.mutations().stream().anyMatch(
                    m -> m.accountNo() >= 0 && m.accountNo() != handleOf(m.key()));
            if (staleUntil > 0) staleUntil--;
            return new SettlementResponse(command.key(), command.originalRequestKey(), Operation.SETTLE,
                    stale ? Outcome.NOT_RECEIVED : Outcome.SUCCESS, stale ? Optional.empty() : Optional.of("receipt"),
                    stale ? Optional.of(SettlementResponse.FailureReason.of("STALE_ACCOUNT_HANDLE", "old generation"))
                            : Optional.empty());
        }
    }

    @Test
    public void aStaleHandleIsFetchedAgainAndTheCommandResentOnceUnderTheSameKey() {
        GenerationService service = new GenerationService();
        var adapter = adapter(service, 0);
        adapter.commit(context(), boundary(record("Account.balance", "A", "-10"), record("Order.balance", "B", "10")));
        assertEquals(2, service.asked);
        service.generation = 2; // the store restarted: every cached handle is of an earlier generation
        adapter.commit(context(), boundary(record("Account.balance", "A", "-10"), record("Order.balance", "B", "10")));

        // second commit: first send with the cached (stale) numbers, one refusal, resent with the fresh numbers
        assertEquals(3, service.commands.size());
        assertEquals(4, service.asked); // exactly one refetch per position
        assertEquals(service.commands.get(1).key(), service.commands.get(2).key());
        assertEquals(service.commands.get(1).mutations().stream().map(QuantumMutation::delta).toList(),
                service.commands.get(2).mutations().stream().map(QuantumMutation::delta).toList());
        assertEquals(service.handleOf(new LogicalQuantumKey("commerce", "Account.balance", "A")),
                service.commands.get(2).mutations().get(0).accountNo());
        // the new numbers are cached: the next command sends them at once
        adapter.commit(context(), boundary(record("Account.balance", "A", "-10"), record("Order.balance", "B", "10")));
        assertEquals(4, service.commands.size());
        assertEquals(4, service.asked);
    }

    @Test
    public void aSecondStaleRefusalIsNotRetriedAgain() {
        GenerationService service = new GenerationService();
        var adapter = adapter(service, 0);
        adapter.commit(context(), boundary(record("Account.balance", "A", "-10"), record("Order.balance", "B", "10")));
        service.generation = 2;
        service.staleUntil = 5; // stale on every answer, whatever the numbers
        int before = service.commands.size();
        QuantumServiceOutcomeException failure = assertThrows(QuantumServiceOutcomeException.class,
                () -> adapter.commit(context(), boundary(record("Account.balance", "A", "-10"),
                        record("Order.balance", "B", "10"))));
        assertTrue(failure.getMessage(), failure.getMessage().contains("STALE_ACCOUNT_HANDLE"));
        assertEquals("one send, one resend, never a third", before + 2, service.commands.size());
        assertEquals("exactly two answers were consumed", 3, service.staleUntil);
    }

    @Test
    public void aStoreWithoutAccountNumbersKeepsTheKeyAlone() {
        FakeService service = new FakeService(Outcome.SUCCESS);
        adapter(service, 0).commit(context(), boundary(record("Account.balance", "A", "-10"), record("Order.balance", "B", "10")));
        assertTrue(service.commands.get(0).mutations().stream().allMatch(mutation -> mutation.accountNo() == -1));
    }

    @Test
    public void forwardCommandCarriesTheTimeTheKeyWasMinted() throws Exception {
        long before = TransactionContext.epochMicros();
        TransactionContext context = context();
        long after = TransactionContext.epochMicros();
        FakeService service = new FakeService(Outcome.SUCCESS);
        adapter(service, 0).commit(context, boundary(record("Account.balance", "A", "-10"), record("Order.balance", "B", "10")));

        long time = service.commands.get(0).requestTimeMicros().orElseThrow();
        assertTrue(time >= before && time <= after);
    }

    @Test
    public void aRetryOfTheSameKeyResendsTheOriginalRequestTime() throws Exception {
        TransactionContext context = context();
        long minted = context.requestTimeMicros().orElseThrow();
        FakeService service = new FakeService(Outcome.NOT_RECEIVED, Outcome.NOT_RECEIVED, Outcome.SUCCESS);
        Thread.sleep(15);
        adapter(service, 2).commit(context, boundary(record("Account.balance", "A", "-10"), record("Order.balance", "B", "10")));

        assertEquals(3, service.commands.size());
        for (SettlementCommand command : service.commands) {
            assertEquals(new SettlementKey("commerce", "TRACE-1"), command.key());
            assertEquals(minted, command.requestTimeMicros().orElseThrow());
        }
    }

    @Test
    public void reversalSendsNoRequestTime() {
        FakeService service = new FakeService(Outcome.SUCCESS);
        adapter(service, 0).reverse(context(), boundary(
                record("Account.balance", "A", "-10"), record("Order.balance", "B", "10")));
        assertTrue(service.commands.get(0).requestTimeMicros().isEmpty());
    }

    @Test
    public void derivesTheManyShapes() {
        FakeService split = new FakeService(Outcome.SUCCESS);
        adapter(split, 0).commit(context(), boundary(record("Account.balance", "A", "-10"),
                record("Order.balance", "B", "6"), record("Inventory.quantity", "C", "4")));
        assertEquals(AtomicGroupShape.ONE_TO_MANY, split.commands.get(0).shape());

        FakeService merge = new FakeService(Outcome.SUCCESS);
        adapter(merge, 0).commit(context(), boundary(record("Account.balance", "A", "-6"),
                record("Account.balance", "B", "-4"), record("Order.balance", "C", "10")));
        assertEquals(AtomicGroupShape.MANY_TO_ONE, merge.commands.get(0).shape());

        FakeService netted = new FakeService(Outcome.SUCCESS);
        adapter(netted, 0).commit(context(), boundary(record("Account.balance", "A", "-6"),
                record("Account.balance", "B", "-4"), record("Order.balance", "C", "9"),
                record("Order.balance", "D", "1")));
        assertEquals(AtomicGroupShape.NETTED, netted.commands.get(0).shape());
    }

    @Test
    public void reversalUsesANewKeyAndTheOriginalKeyWithForwardDeltas() {
        FakeService service = new FakeService(Outcome.SUCCESS);
        QuantumEntanglementBoundary boundary = boundary(
                record("Account.balance", "A", "-10"), record("Order.balance", "B", "10"));

        adapter(service, 0).reverse(context(), boundary);

        SettlementCommand command = service.commands.get(0);
        assertEquals("TRACE-1:reversal", command.key().requestKey());
        assertEquals(Optional.of("TRACE-1"), command.originalRequestKey());
        assertEquals("-10", command.mutations().get(0).delta());
        assertEquals(QuantumEntanglementBoundary.Status.ROLLED_BACK, boundary.getStatus());
    }

    @Test
    public void nothingToSettleSucceedsWithoutCallingTheService() {
        FakeService service = new FakeService(Outcome.UNKNOWN);
        QuantumEntanglementBoundary boundary = boundary(
                record("Account.balance", "A", "5"), record("Account.balance", "A", "-5"));
        adapter(service, 0).commit(context(), boundary);
        assertTrue(service.commands.isEmpty());
        assertEquals(QuantumEntanglementBoundary.Status.COMMITTED, boundary.getStatus());
    }

    @Test
    public void rejectsUnbalancedSingleOrUndefinedBoundaries() {
        FakeService service = new FakeService(Outcome.SUCCESS);
        assertThrows(IllegalStateException.class, () -> adapter(service, 0).commit(context(),
                boundary(record("Account.balance", "A", "-10"), record("Order.balance", "B", "9"))));
        assertThrows(IllegalStateException.class, () -> adapter(service, 0).commit(context(),
                boundary(record("Account.balance", "A", "-10"))));
        assertThrows(IllegalStateException.class, () -> adapter(service, 0).commit(context(),
                boundary(record("Unknown.balance", "A", "-10"), record("Order.balance", "B", "10"))));
        assertTrue(service.commands.isEmpty());
    }

    @Test
    public void nonSuccessOutcomesAreRecordedRaisedAndLeaveTheBoundaryOpen() {
        for (Outcome outcome : List.of(Outcome.BUSINESS_FAILED, Outcome.NOT_RECEIVED, Outcome.UNKNOWN)) {
            FakeService service = new FakeService(outcome);
            QuantumEntanglementBoundary boundary = boundary(
                    record("Account.balance", "A", "-10"), record("Order.balance", "B", "10"));
            SettlementQuantumAccessAdapter adapter = adapter(service, 0);

            QuantumServiceOutcomeException failure = assertThrows(QuantumServiceOutcomeException.class,
                    () -> adapter.commit(context(), boundary));

            assertEquals(outcome, failure.getOutcome());
            assertEquals(QuantumEntanglementBoundary.Status.OPEN, boundary.getStatus());
            assertEquals(failure.getOutcome(), boundary.getQuantumServiceOutcome());
            adapter.rollback(context(), boundary);
            assertEquals(QuantumEntanglementBoundary.Status.OPEN, boundary.getStatus());
        }
    }

    @Test
    public void businessFailureCarriesTheReason() {
        QuantumServiceOutcomeException failure = assertThrows(QuantumServiceOutcomeException.class,
                () -> adapter(new FakeService(Outcome.BUSINESS_FAILED), 0).commit(context(),
                        boundary(record("Account.balance", "A", "-10"), record("Order.balance", "B", "10"))));
        assertTrue(failure.getMessage(), failure.getMessage().contains("bound"));
    }

    @Test
    public void notReceivedRetriesUnderTheSameKeyThenSucceeds() {
        FakeService service = new FakeService(Outcome.NOT_RECEIVED, Outcome.NOT_RECEIVED, Outcome.SUCCESS);
        QuantumEntanglementBoundary boundary = boundary(
                record("Account.balance", "A", "-10"), record("Order.balance", "B", "10"));

        adapter(service, 2).commit(context(), boundary);

        assertEquals(3, service.commands.size());
        assertSame(service.commands.get(0), service.commands.get(2));
        assertEquals(QuantumEntanglementBoundary.Status.COMMITTED, boundary.getStatus());
    }

    @Test
    public void notReceivedWithoutRetriesKeepsTheExistingBehaviour() {
        FakeService service = new FakeService(Outcome.NOT_RECEIVED);
        assertThrows(QuantumServiceOutcomeException.class, () -> adapter(service, 0).commit(context(),
                boundary(record("Account.balance", "A", "-10"), record("Order.balance", "B", "10"))));
        assertEquals(1, service.commands.size());
        FakeService exhausted = new FakeService(Outcome.NOT_RECEIVED);
        assertThrows(QuantumServiceOutcomeException.class, () -> adapter(exhausted, 1).commit(context(),
                boundary(record("Account.balance", "A", "-10"), record("Order.balance", "B", "10"))));
        assertEquals(2, exhausted.commands.size());
    }

    @Test
    public void serviceFailureAndIdentityMismatchAreUnknown() {
        QuantumSettlementService failing = new FakeService(Outcome.SUCCESS) {
            public SettlementResponse settle(SettlementCommand command) { throw new IllegalStateException("down"); }
        };
        QuantumEntanglementBoundary boundary = boundary(
                record("Account.balance", "A", "-10"), record("Order.balance", "B", "10"));
        QuantumServiceOutcomeException failure = assertThrows(QuantumServiceOutcomeException.class,
                () -> adapter(failing, 3).commit(context(), boundary));
        assertEquals(com.servpp.service.quantum.settlement.SettlementResponse.Outcome.UNKNOWN, failure.getOutcome());
        assertEquals(com.servpp.service.quantum.settlement.SettlementResponse.Outcome.UNKNOWN, boundary.getQuantumServiceOutcome());

        FakeService mismatch = new FakeService(Outcome.SUCCESS);
        mismatch.echoKey = command -> new SettlementKey("commerce", "OTHER");
        QuantumEntanglementBoundary other = boundary(
                record("Account.balance", "A", "-10"), record("Order.balance", "B", "10"));
        assertEquals(com.servpp.service.quantum.settlement.SettlementResponse.Outcome.UNKNOWN, assertThrows(
                QuantumServiceOutcomeException.class, () -> adapter(mismatch, 0).commit(context(), other)).getOutcome());
        assertEquals(QuantumEntanglementBoundary.Status.OPEN, other.getStatus());
    }

    @Test
    public void unknownIsQueriedUnderTheSameKeyAndNeverResent() {
        for (Outcome durable : List.of(Outcome.SUCCESS, Outcome.BUSINESS_FAILED)) {
            FakeService service = new FakeService(Outcome.UNKNOWN);
            service.queryOutcomes = List.of(durable);
            QuantumEntanglementBoundary boundary = boundary(
                    record("Account.balance", "A", "-10"), record("Order.balance", "B", "10"));
            if (durable == Outcome.SUCCESS) {
                adapter(service, 3).commit(context(), boundary);
                assertEquals(QuantumEntanglementBoundary.Status.COMMITTED, boundary.getStatus());
            } else {
                QuantumServiceOutcomeException failure = assertThrows(QuantumServiceOutcomeException.class,
                        () -> adapter(service, 3).commit(context(), boundary));
                assertEquals(com.servpp.service.quantum.settlement.SettlementResponse.Outcome.BUSINESS_FAILED, failure.getOutcome());
                assertTrue(failure.getMessage(), failure.getMessage().contains("LOWER_BOUND"));
            }
            assertEquals(1, service.commands.size());
            assertEquals(List.of(service.commands.get(0).key()), service.queried);
        }
    }

    @Test
    public void unknownThatStaysUnknownIsNotResentAndNotReceivedFromTheQueryAllowsTheSameKeyRetry() {
        FakeService stuck = new FakeService(Outcome.UNKNOWN);
        stuck.queryOutcomes = List.of(Outcome.UNKNOWN);
        QuantumServiceOutcomeException failure = assertThrows(QuantumServiceOutcomeException.class,
                () -> adapter(stuck, 3).commit(context(), boundary(
                        record("Account.balance", "A", "-10"), record("Order.balance", "B", "10"))));
        assertEquals(com.servpp.service.quantum.settlement.SettlementResponse.Outcome.UNKNOWN, failure.getOutcome());
        assertEquals(1, stuck.commands.size());

        FakeService lost = new FakeService(Outcome.UNKNOWN, Outcome.SUCCESS);
        lost.queryOutcomes = List.of(Outcome.NOT_RECEIVED);
        QuantumEntanglementBoundary boundary = boundary(
                record("Account.balance", "A", "-10"), record("Order.balance", "B", "10"));
        adapter(lost, 1).commit(context(), boundary);
        assertEquals(2, lost.commands.size());
        assertSame(lost.commands.get(0), lost.commands.get(1));
        assertEquals(1, lost.queried.size());
        assertEquals(QuantumEntanglementBoundary.Status.COMMITTED, boundary.getStatus());

        FakeService noRetry = new FakeService(Outcome.UNKNOWN);
        noRetry.queryOutcomes = List.of(Outcome.NOT_RECEIVED);
        QuantumServiceOutcomeException notReceived = assertThrows(QuantumServiceOutcomeException.class,
                () -> adapter(noRetry, 0).commit(context(), boundary(
                        record("Account.balance", "A", "-10"), record("Order.balance", "B", "10"))));
        assertEquals(com.servpp.service.quantum.settlement.SettlementResponse.Outcome.NOT_RECEIVED, notReceived.getOutcome());
        assertEquals(1, noRetry.commands.size());
    }

    private static FakeService retiredService() {
        FakeService service = new FakeService(Outcome.NOT_RECEIVED);
        service.notReceivedCode = "COORDINATOR_RETIRED";
        return service;
    }

    private static TransactionContext contextWithoutSerial() {
        return new TransactionContext(Map.of("globalQuantum", TransactionMode.QUANTUM));
    }

    private static QuantumEntanglementBoundary pair() {
        return boundary(record("Account.balance", "A", "-10"), record("Order.balance", "B", "10"));
    }

    /**
     * Without a business serial the settle key is the random id of the context: a fresh context would resend under a new
     * key, so a retired coordinator's answer (which may follow an applied transfer) must end in doubt, never as a
     * retryable NOT_RECEIVED.
     */
    @Test
    public void retiredAnswerWithARandomContextKeyEndsAsUnknown() {
        FakeService service = retiredService();
        TransactionContext context = contextWithoutSerial();
        QuantumEntanglementBoundary boundary = pair();
        QuantumServiceOutcomeException failure = assertThrows(QuantumServiceOutcomeException.class,
                () -> TransactionOutcomes.observe(() -> adapter(service, 1).commit(context, boundary)));
        assertEquals(2, service.commands.size());
        assertEquals("the in-call resend keeps the key", service.commands.get(0).key(), service.commands.get(1).key());
        assertEquals(com.servpp.service.quantum.settlement.SettlementResponse.Outcome.UNKNOWN, failure.getOutcome());
        assertEquals(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
        assertEquals(FailureClassification.Kind.OUTCOME_UNKNOWN, FailureClassification.classify(failure));
        assertFalse(failure.getMessage(), failure.getMessage().startsWith("QUANTUM_SETTLEMENT_NOT_RECEIVED"));
        assertTrue(failure.getMessage(), failure.getMessage().contains("COORDINATOR_RETIRED"));
        assertEquals(com.servpp.service.quantum.settlement.SettlementResponse.Outcome.UNKNOWN, boundary.getQuantumServiceOutcome());
    }

    /** With a business serial the key is stable: the retired answer stays a retryable NOT_RECEIVED and a fresh context resends it. */
    @Test
    public void retiredAnswerWithASerialStaysRetryableUnderTheSameKey() {
        FakeService service = retiredService();
        QuantumServiceOutcomeException failure = assertThrows(QuantumServiceOutcomeException.class,
                () -> TransactionOutcomes.observe(() -> adapter(service, 1).commit(context(), pair())));
        assertEquals(Outcome.NOT_RECEIVED, failure.getOutcome());
        assertNotEquals(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
        assertEquals(FailureClassification.Kind.INFRA_UNAVAILABLE, FailureClassification.classify(failure));
        FakeService next = new FakeService(Outcome.SUCCESS);
        adapter(next, 0).commit(context(), pair());
        assertEquals(new SettlementKey("commerce", "TRACE-1"), service.commands.get(0).key());
        assertEquals(service.commands.get(0).key(), next.commands.get(0).key());
    }

    private static FakeService mixed(String... codes) {
        FakeService service = new FakeService(Outcome.NOT_RECEIVED);
        service.notReceivedCodes = java.util.Arrays.asList(codes);
        return service;
    }

    private void assertEndsUnknown(FakeService service, int retries) {
        QuantumEntanglementBoundary boundary = pair();
        QuantumServiceOutcomeException failure = assertThrows(QuantumServiceOutcomeException.class,
                () -> TransactionOutcomes.observe(() -> adapter(service, retries).commit(contextWithoutSerial(), boundary)));
        assertEquals(com.servpp.service.quantum.settlement.SettlementResponse.Outcome.UNKNOWN, failure.getOutcome());
        assertEquals(FailureClassification.Kind.OUTCOME_UNKNOWN, FailureClassification.classify(failure));
        assertFalse(failure.getMessage(), failure.getMessage().startsWith("QUANTUM_SETTLEMENT_NOT_RECEIVED"));
    }

    private void assertEndsRetryable(FakeService service, int retries) {
        QuantumServiceOutcomeException failure = assertThrows(QuantumServiceOutcomeException.class,
                () -> TransactionOutcomes.observe(() -> adapter(service, retries).commit(context(), pair())));
        assertEquals(Outcome.NOT_RECEIVED, failure.getOutcome());
        assertNotEquals(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
    }

    @Test
    public void retiredThenPlainNotReceivedWithoutASerialEndsAsUnknown() {
        FakeService service = mixed("COORDINATOR_RETIRED", null);
        assertEndsUnknown(service, 1);
        assertEquals(2, service.commands.size());
    }

    @Test
    public void retiredThenStaleHandleWithoutASerialEndsAsUnknown() {
        assertEndsUnknown(mixed("COORDINATOR_RETIRED", "STALE_ACCOUNT_HANDLE", "STALE_ACCOUNT_HANDLE"), 1);
    }

    @Test
    public void retiredThenPlainNotReceivedWithASerialStaysRetryable() {
        assertEndsRetryable(mixed("COORDINATOR_RETIRED", null), 1);
    }

    @Test
    public void retiredThenStaleHandleWithASerialStaysRetryable() {
        assertEndsRetryable(mixed("COORDINATOR_RETIRED", "STALE_ACCOUNT_HANDLE", "STALE_ACCOUNT_HANDLE"), 1);
    }

    @Test
    public void warningCountsTheSendsAfterAStaleRefetchAndSaysUnknownWithoutASerial() {
        java.util.logging.Logger logger = java.util.logging.Logger.getLogger(SettlementQuantumAccessAdapter.class.getName());
        List<String> warnings = new ArrayList<>();
        java.util.logging.Handler handler = new java.util.logging.Handler() {
            public void publish(java.util.logging.LogRecord r) {
                if (r.getLevel() == java.util.logging.Level.WARNING) warnings.add(r.getMessage());
            }
            public void flush() { }
            public void close() { }
        };
        logger.addHandler(handler);
        try {
            FakeService service = mixed("COORDINATOR_RETIRED", "STALE_ACCOUNT_HANDLE", "STALE_ACCOUNT_HANDLE");
            assertEndsUnknown(service, 1);
            assertEquals(3, service.commands.size());
            assertEquals(warnings.toString(), 1, warnings.size());
            assertTrue(warnings.get(0), warnings.get(0).contains("after 3 send(s)"));
            assertTrue(warnings.get(0), warnings.get(0).contains("unknown"));
            assertFalse(warnings.get(0), warnings.get(0).contains("retry only with the same key"));
        } finally {
            logger.removeHandler(handler);
        }
    }

    /** A retired answer followed by a success on the in-call resend is a success under any key. */
    @Test
    public void retiredAnswerThenSuccessOnTheResendSucceedsWithoutASerial() {
        FakeService service = new FakeService(Outcome.NOT_RECEIVED, Outcome.SUCCESS);
        service.notReceivedCode = "COORDINATOR_RETIRED";
        QuantumEntanglementBoundary boundary = pair();
        adapter(service, 1).commit(contextWithoutSerial(), boundary);
        assertEquals(QuantumEntanglementBoundary.Status.COMMITTED, boundary.getStatus());
    }

    /** The wording for a retired coordinator does not claim that nothing was applied, and a distinct WARNING is logged. */
    @Test
    public void retiredAnswerSaysRetrySameKeyAndLogsAWarningAfterTheRetries() {
        java.util.logging.Logger logger = java.util.logging.Logger.getLogger(SettlementQuantumAccessAdapter.class.getName());
        List<java.util.logging.LogRecord> records = new ArrayList<>();
        java.util.logging.Handler handler = new java.util.logging.Handler() {
            public void publish(java.util.logging.LogRecord record) { records.add(record); }
            public void flush() { }
            public void close() { }
        };
        logger.addHandler(handler);
        try {
            FakeService service = retiredService();
            QuantumServiceOutcomeException failure = assertThrows(QuantumServiceOutcomeException.class,
                    () -> adapter(service, 2).commit(context(), pair()));
            assertTrue(failure.getMessage(), failure.getMessage().contains("not completed here; retry with the same key"));
            assertFalse(failure.getMessage(), failure.getMessage().contains("nothing was applied"));
            List<String> warnings = records.stream().filter(r -> r.getLevel() == java.util.logging.Level.WARNING)
                    .map(java.util.logging.LogRecord::getMessage)
                    .filter(m -> m.contains("COORDINATOR_RETIRED")).toList();
            assertEquals(String.valueOf(records), 1, warnings.size());
            assertTrue(warnings.get(0), warnings.get(0).contains("TRACE-1"));
            assertEquals("logged once, after the retries: " + service.commands.size(), 3, service.commands.size());
        } finally {
            logger.removeHandler(handler);
        }
    }

    /** A REVERSE answered COORDINATOR_RETIRED resends its key (original + ":reversal") unchanged and ends as retryable infrastructure. */
    @Test
    public void reverseAnsweredRetiredResendsTheReversalKeyAndIsRetryableInfrastructure() {
        FakeService service = retiredService();
        QuantumServiceOutcomeException failure = assertThrows(QuantumServiceOutcomeException.class,
                () -> TransactionOutcomes.observe(() -> adapter(service, 2).reverse(context(), pair())));
        assertEquals(3, service.commands.size());
        for (SettlementCommand command : service.commands) {
            assertEquals(new SettlementKey("commerce", "TRACE-1" + TransactionContext.REVERSAL_SUFFIX), command.key());
            assertEquals(Optional.of("TRACE-1"), command.originalRequestKey());
        }
        assertEquals(Outcome.NOT_RECEIVED, failure.getOutcome());
        assertEquals(FailureClassification.Kind.INFRA_UNAVAILABLE, FailureClassification.classify(failure));
        assertNotEquals(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
        assertTrue(failure.getMessage(), failure.getMessage().contains("not completed here; retry with the same key"));
    }

    @Test
    public void reverseRetiredThenSuccessUsesTheSameReversalKey() {
        FakeService service = new FakeService(Outcome.NOT_RECEIVED, Outcome.SUCCESS);
        service.notReceivedCode = "COORDINATOR_RETIRED";
        adapter(service, 1).reverse(context(), pair());
        assertEquals(2, service.commands.size());
        assertEquals(service.commands.get(0).key(), service.commands.get(1).key());
        assertEquals("TRACE-1:reversal", service.commands.get(1).key().requestKey());
    }

    @Test
    public void provisionsOnlyDefinedAttributesAfterValidatingTheWholeRequest() {
        FakeService service = new FakeService(Outcome.SUCCESS);
        SettlementQuantumAccessAdapter adapter = adapter(service, 0);
        List<ProvisionResponse> responses = adapter.provisionObject("OBJ-1",
                Map.of("Account.balance", new BigDecimal("12.0")));
        assertEquals(1, responses.size());
        assertEquals("12", responses.get(0).physicalInitialValue());
        assertThrows(IllegalArgumentException.class, () -> adapter.provisionObject("OBJ-2",
                Map.of("Account.balance", "1", "Unknown.balance", "1")));
    }

    @Test
    public void exposesTheServiceCapabilities() {
        assertFalse(adapter(new FakeService(Outcome.SUCCESS), 0).supportsInvocationBounds());
        assertTrue(SettlementQuantumAccessAdapter.journal(new JdbcQuantumJournalStore(source()))
                .supportsInvocationBounds());
        assertFalse(SettlementQuantumAccessAdapter.journal(new InMemoryQuantumJournalStore())
                .supportsInvocationBounds());
    }

    @Test
    public void journalLedgerPathKeepsTheBoundRejectionAndIdempotentRetry() {
        JdbcQuantumJournalStore store = new JdbcQuantumJournalStore(source());
        SettlementQuantumAccessAdapter adapter = SettlementQuantumAccessAdapter.journal(store);
        TransactionContext context = new TransactionContext(
                Map.of("ledger", TransactionMode.LOCAL), store);
        QuantumEntanglementBoundary boundary = context.getQuantumEntanglementBoundary();
        boundary.addRecord(new QuantumConservationRecord("g", "Account.balance", "A",
                BigDecimal.ZERO, new BigDecimal("-5"), new BigDecimal("-5"), BigDecimal.ZERO, null));
        boundary.addRecord(new QuantumConservationRecord("g", "Order.balance", "B",
                BigDecimal.ZERO, new BigDecimal("5"), new BigDecimal("5")));

        assertThrows(QuantumBoundRejection.class, () -> adapter.executeInAccessScope(
                () -> adapter.commit(context, boundary)));
        assertTrue(store.findByTransactionId(context.getId()).isEmpty());
    }

    private static javax.sql.DataSource source() {
        org.h2.jdbcx.JdbcDataSource source = new org.h2.jdbcx.JdbcDataSource();
        source.setURL("jdbc:h2:mem:bridge_" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        return source;
    }
}
