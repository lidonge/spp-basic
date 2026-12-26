package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.Scenario;
import com.servpp.service.quantum.settlement.ProvisionCommand;
import com.servpp.service.quantum.settlement.ProvisionResponse;
import com.servpp.service.quantum.settlement.QuantumDefinition;
import com.servpp.service.quantum.settlement.QuantumSettlementService;
import com.servpp.service.quantum.settlement.SettlementCommand;
import com.servpp.service.quantum.settlement.SettlementKey;
import com.servpp.service.quantum.settlement.SettlementResponse;
import com.servpp.service.quantum.settlement.SettlementResponse.Operation;
import com.servpp.service.quantum.settlement.SettlementResponse.Outcome;
import com.servpp.service.runtime.FailureClassification;
import com.servpp.service.runtime.HttpRouteServer;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.junit.Test;

/**
 * A settlement whose command may have been applied, and whose query under the same key cannot say, is an UNKNOWN
 * outcome: it is reported to {@link TransactionOutcomes}, so the classifier answers {@code 503 SPP_OUTCOME_UNKNOWN}
 * (retry with the same request key) instead of a business rejection (400) or an infrastructure failure where nothing
 * took effect (503 SPP_INFRA_UNAVAILABLE). A definitive refusal keeps its definitive rollback.
 */
public class SettlementOutcomeUnknownRecordTest {
    private static final QuantumDefinition DEF = new QuantumDefinition(QuantumDefinition.NumberType.LONG, "0", "1000000", 0);
    private static final Map<String, QuantumDefinition> DEFS = Map.of("Account.balance", DEF, "Order.balance", DEF);

    /** A settlement service whose command and query answers are given per test. */
    private static QuantumSettlementService service(Function<SettlementCommand, SettlementResponse> settle,
                                                    Function<SettlementCommand, SettlementResponse> reverse,
                                                    Function<SettlementKey, SettlementResponse> query) {
        return new QuantumSettlementService() {
            @Override public String name() { return "probe"; }
            @Override public Set<Capability> capabilities() { return EnumSet.of(Capability.ONE_PHASE); }
            @Override public SettlementResponse settle(SettlementCommand command) { return settle.apply(command); }
            @Override public SettlementResponse reverse(SettlementCommand command) { return reverse.apply(command); }
            @Override public SettlementResponse query(SettlementKey key) { return query.apply(key); }
            @Override public ProvisionResponse provision(ProvisionCommand command) { throw new UnsupportedOperationException(); }
        };
    }

    private static Function<SettlementCommand, SettlementResponse> throwing(RuntimeException failure) {
        return command -> { throw failure; };
    }

    private static Function<SettlementCommand, SettlementResponse> answering(Operation operation, Outcome outcome) {
        return command -> new SettlementResponse(command.key(), command.originalRequestKey(), operation, outcome,
                Optional.empty(), outcome == Outcome.BUSINESS_FAILED
                        ? Optional.of(SettlementResponse.FailureReason.of("LIMIT", "refused")) : Optional.empty());
    }

    private static Function<SettlementKey, SettlementResponse> queryAnswering(Outcome outcome) {
        return key -> new SettlementResponse(key, Optional.empty(), Operation.QUERY, outcome, Optional.empty(), Optional.empty());
    }

    /** A command the test does not expect to be sent. */
    private static final Function<SettlementCommand, SettlementResponse> NEVER =
            command -> { throw new AssertionError("unexpected command " + command.key()); };

    private static final Function<SettlementKey, SettlementResponse> QUERY_FAILS =
            key -> { throw new IllegalStateException("query transport failed"); };

    private static QuantumEntanglementBoundary boundary() {
        var boundary = new QuantumEntanglementBoundary("accounting", List.of("accounting"));
        boundary.addRecord(new QuantumConservationRecord("g", "Account.balance", "A", new BigDecimal(100), new BigDecimal(-10), new BigDecimal(90)));
        boundary.addRecord(new QuantumConservationRecord("g", "Order.balance", "B", new BigDecimal(100), new BigDecimal(10), new BigDecimal(110)));
        return boundary;
    }

    private static TransactionContext context() {
        return BusinessTraceContext.execute("T-" + System.nanoTime(),
                () -> new TransactionContext(Map.of("globalQuantum", TransactionMode.QUANTUM)));
    }

    private static QuantumServiceOutcomeException commit(QuantumSettlementService service) {
        var adapter = new SettlementQuantumAccessAdapter(service, "commerce", DEFS, 0);
        var context = context();
        var boundary = boundary();
        return assertThrows(QuantumServiceOutcomeException.class,
                () -> TransactionOutcomes.observe(() -> adapter.commit(context, boundary)));
    }

    private static QuantumServiceOutcomeException reverse(QuantumSettlementService service) {
        var adapter = new SettlementQuantumAccessAdapter(service, "commerce", DEFS, 0);
        var context = context();
        var boundary = boundary();
        return assertThrows(QuantumServiceOutcomeException.class,
                () -> TransactionOutcomes.observe(() -> adapter.reverse(context, boundary)));
    }

    private static void assertOutcomeUnknown(QuantumServiceOutcomeException failure) {
        assertEquals(Outcome.UNKNOWN, failure.getOutcome());
        assertEquals("the command may have been applied", TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
        assertEquals(FailureClassification.Kind.OUTCOME_UNKNOWN, FailureClassification.classify(failure));
    }

    private void assertSettleShapeIsUnknown(RuntimeException shape) {
        var failure = commit(service(throwing(shape), throwing(shape), QUERY_FAILS));
        assertSame(shape, failure.getCause());
        assertOutcomeUnknown(failure);
    }

    // R-B1..R-B4: the four E1 shapes thrown by settle; the query fails too.
    @Test public void rB1LogicalReplyNotJsonIsOutcomeUnknown() {
        assertSettleShapeIsUnknown(new IllegalStateException("QService logical HTTP I/O failed.", new JsonParseException(null, "bad")));
    }

    @Test public void rB2LegacyReplyNotJsonIsOutcomeUnknown() {
        assertSettleShapeIsUnknown(new IllegalStateException("Quantum service response is not valid JSON.", new JsonParseException(null, "bad")));
    }

    @Test public void rB3PushReplyNotJsonIsOutcomeUnknown() {
        assertSettleShapeIsUnknown(new IllegalStateException("QService push I/O failed", new JsonParseException(null, "bad")));
    }

    @Test public void rB4TimeoutAfterSendIsOutcomeUnknown() {
        assertSettleShapeIsUnknown(new IllegalStateException("QService logical HTTP I/O failed.", new java.net.SocketTimeoutException("t")));
    }

    // R-B5: the logical shape, an UNKNOWN reply without a cause, in both directions.
    @Test public void rB5UnknownReplyAndUnknownQueryIsOutcomeUnknownInBothDirections() {
        var settled = commit(service(answering(Operation.SETTLE, Outcome.UNKNOWN), NEVER,
                queryAnswering(Outcome.UNKNOWN)));
        assertEquals(null, settled.getCause());
        assertOutcomeUnknown(settled);
        var reversed = reverse(service(NEVER, answering(Operation.REVERSE, Outcome.UNKNOWN),
                queryAnswering(Outcome.UNKNOWN)));
        assertOutcomeUnknown(reversed);
    }

    // K-B1: the query answers SUCCESS: no exception, the boundary is marked.
    @Test public void kB1AnsweredQueryCompletesTheSettlement() {
        var adapter = new SettlementQuantumAccessAdapter(service(throwing(new IllegalStateException("lost reply")),
                NEVER, queryAnswering(Outcome.SUCCESS)), "commerce", DEFS, 0);
        var boundary = boundary();
        TransactionOutcomes.observe(() -> adapter.commit(context(), boundary));
        assertEquals(Outcome.SUCCESS, boundary.getQuantumServiceOutcome());
    }

    /**
     * K-B2 (rewritten): the settle send got no usable answer and only the query under its key said NOT_RECEIVED. The
     * query is read-only and does not seal the key: the unanswered send may still arrive and be applied. Not a safe
     * retry (never SPP_INFRA_UNAVAILABLE) and not a rejection: an unknown outcome.
     */
    @Test public void kB2QueryDerivedNotReceivedIsAnUnknownOutcome() {
        var failure = commit(service(throwing(new IllegalStateException("lost reply")), NEVER,
                queryAnswering(Outcome.NOT_RECEIVED)));
        assertEquals(Outcome.NOT_RECEIVED, failure.getOutcome());
        assertFalse(failure.getMessage(), failure.getMessage().startsWith("QUANTUM_SETTLEMENT_NOT_RECEIVED"));
        assertEquals(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
        assertEquals(FailureClassification.Kind.OUTCOME_UNKNOWN, FailureClassification.classify(failure));
    }

    /** R2-B1c: the settle reply itself was UNKNOWN and the query answered NOT_RECEIVED: the same unknown outcome. */
    @Test public void anUnknownSettleReplyWhoseQuerySaysNotReceivedIsAnUnknownOutcome() {
        var failure = commit(service(answering(Operation.SETTLE, Outcome.UNKNOWN), NEVER,
                queryAnswering(Outcome.NOT_RECEIVED)));
        assertEquals(Outcome.NOT_RECEIVED, failure.getOutcome());
        assertEquals(FailureClassification.Kind.OUTCOME_UNKNOWN, FailureClassification.classify(failure));
    }

    /**
     * R2-B1d: an earlier send of this command was never answered (its query said NOT_RECEIVED); the last resend was
     * answered NOT_RECEIVED directly. The earlier send may still arrive: an unknown outcome, not a safe retry.
     */
    @Test public void anUnansweredEarlierSendKeepsTheOutcomeUnknownEvenIfTheLastSendIsAnsweredNotReceived() {
        var sends = new java.util.concurrent.atomic.AtomicInteger();
        Function<SettlementCommand, SettlementResponse> lostThenNotReceived = command -> {
            if (sends.getAndIncrement() == 0) throw new IllegalStateException("lost reply");
            return answering(Operation.SETTLE, Outcome.NOT_RECEIVED).apply(command);
        };
        var adapter = new SettlementQuantumAccessAdapter(service(lostThenNotReceived, NEVER,
                queryAnswering(Outcome.NOT_RECEIVED)), "commerce", DEFS, 1);
        var failure = assertThrows(QuantumServiceOutcomeException.class,
                () -> TransactionOutcomes.observe(() -> adapter.commit(context(), boundary())));
        assertEquals(2, sends.get());
        assertEquals(Outcome.NOT_RECEIVED, failure.getOutcome());
        assertEquals(FailureClassification.Kind.OUTCOME_UNKNOWN, FailureClassification.classify(failure));
    }

    /**
     * R2-B1: the service answered NOT_RECEIVED directly to every SETTLE send (no execution fact, SettlementResponse
     * contract) and the retries are used up: nothing was applied and a retry is safe, so SPP_INFRA_UNAVAILABLE.
     */
    @Test public void aSettleAnsweredNotReceivedDirectlyIsSafeToRetry() {
        for (int retries : new int[] {0, 1}) {
            var sends = new java.util.concurrent.atomic.AtomicInteger();
            Function<SettlementCommand, SettlementResponse> notReceived = command -> {
                sends.incrementAndGet();
                return answering(Operation.SETTLE, Outcome.NOT_RECEIVED).apply(command);
            };
            var adapter = new SettlementQuantumAccessAdapter(service(notReceived, NEVER,
                    key -> { throw new AssertionError("a direct answer is never queried"); }), "commerce", DEFS, retries);
            var failure = assertThrows(QuantumServiceOutcomeException.class,
                    () -> TransactionOutcomes.observe(() -> adapter.commit(context(), boundary())));
            assertEquals(retries + 1, sends.get());
            assertEquals(Outcome.NOT_RECEIVED, failure.getOutcome());
            assertTrue(failure.getMessage(), failure.getMessage().startsWith("QUANTUM_SETTLEMENT_NOT_RECEIVED: "));
            assertNotEquals(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
            assertEquals(FailureClassification.Kind.INFRA_UNAVAILABLE, FailureClassification.classify(failure));
        }
    }

    /**
     * K2-6: a REVERSE answered NOT_RECEIVED is not "nothing took effect" (the original transfer still stands): no code
     * prefix, not an infrastructure failure. LocalBlocks reports the main failure as UNKNOWN in that recovery shape.
     */
    @Test public void aReverseAnsweredNotReceivedIsNotSafeToRetry() {
        var failure = reverse(service(NEVER, answering(Operation.REVERSE, Outcome.NOT_RECEIVED), QUERY_FAILS));
        assertEquals(Outcome.NOT_RECEIVED, failure.getOutcome());
        assertFalse(failure.getMessage(), failure.getMessage().contains("QUANTUM_SETTLEMENT_NOT_RECEIVED"));
        assertEquals(FailureClassification.Kind.INTERNAL_FAILURE, FailureClassification.classify(failure));
    }

    // K-B3: a definitive business refusal of the settle command is a rollback.
    @Test public void kB3BusinessFailedSettleIsRolledBack() {
        var failure = commit(service(answering(Operation.SETTLE, Outcome.BUSINESS_FAILED), NEVER,
                queryAnswering(Outcome.UNKNOWN)));
        assertEquals(TransactionOutcomes.Outcome.ROLLED_BACK, TransactionOutcomes.outcome(failure));
    }

    // K-B4: a refusal already marked definitive (an authentication refusal of the settle command) stays a rollback.
    @Test public void kB4DefinitiveRefusalStaysRolledBackWhenTheQueryFails() {
        var refused = new IllegalStateException("QService logical authentication failed: HTTP 401.");
        TransactionOutcomes.recordDefinitiveRollback(refused);
        var failure = commit(service(throwing(refused), NEVER, QUERY_FAILS));
        assertSame(refused, failure.getCause());
        assertEquals(TransactionOutcomes.Outcome.ROLLED_BACK, TransactionOutcomes.outcome(failure));
        assertNotEquals(FailureClassification.Kind.OUTCOME_UNKNOWN, FailureClassification.classify(failure));
    }

    /**
     * T2: the recovery shape of LocalBlocks (the reversal failure is suppressed on the main failure, which is UNKNOWN).
     * {@link TransactionOutcomes#outcome} walks the suppressed failures and answers ROLLED_BACK as soon as it meets a
     * definitive refusal. This pins that walk; it is the reason a refused REVERSAL must never be marked definitive:
     * the original transfer still stands, and the main failure would be reported as rolled back.
     */
    @Test public void t2ADefinitiveMarkOnASuppressedReversalFailureTurnsTheMainFailureIntoRolledBack() {
        var refusedReversal = new IllegalStateException("reversal refused");
        TransactionOutcomes.recordDefinitiveRollback(refusedReversal);
        var reversal = reverse(service(NEVER, throwing(refusedReversal), QUERY_FAILS));
        var main = new IllegalStateException("a later stage failed");
        main.addSuppressed(reversal);
        TransactionOutcomes.record(main, TransactionOutcomes.Outcome.UNKNOWN);
        assertEquals("dangerous: a definitive mark below a failed reversal wins", TransactionOutcomes.Outcome.ROLLED_BACK,
                TransactionOutcomes.outcome(main));
    }

    // ---- R-B6 / T7: the envelope, end to end over HTTP ----

    public static class Request { }

    @Test public void rB6UnknownSettlementAnswers503OutcomeUnknownOverHttp() throws Exception {
        var adapter = new SettlementQuantumAccessAdapter(service(answering(Operation.SETTLE, Outcome.UNKNOWN),
                NEVER, queryAnswering(Outcome.UNKNOWN)), "commerce", DEFS, 0);
        Scenario body = new Scenario() {
            @Override public String getName() { return "pay"; }
            @Override public String startTransaction() { return "t"; }
            @Override public void endTransaction(String id) { }
            @Override public Object execute(Object... role) {
                adapter.commit(context(), boundary());
                return "settled";
            }
        };
        try (var server = new HttpRouteServer(Map.of("pay", new HttpRouteServer.Route(Request.class, body, null)),
                new ObjectMapper(), new InetSocketAddress(InetAddress.getLoopbackAddress(), 0))) {
            server.start();
            server.markReady();
            HttpResponse<String> response = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/api/pay"))
                            .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(response.body(), 503, response.statusCode());
            assertEquals("1", response.headers().firstValue("Retry-After").orElse(null));
            JsonNode json = new ObjectMapper().readTree(response.body());
            assertEquals(FailureClassification.OUTCOME_UNKNOWN, json.get("error").asText());
            assertEquals("same-request-key", json.get("retry").asText());
            // T7: nothing in the answer says the transaction was rolled back or the participants restored.
            assertFalse(response.body(), response.body().contains("ROLLED_BACK"));
            assertFalse(response.body(), response.body().contains("RECOVERED"));
            for (String field : new String[] {"outcome", "transactionOutcome", "TransactionOutcome"})
                if (json.has(field)) assertEquals(response.body(), "UNKNOWN", json.get(field).asText());
            for (String field : new String[] {"recoveryStatus", "RecoveryStatus"})
                if (json.has(field)) assertEquals(response.body(), "RECOVERY_REQUIRED", json.get(field).asText());
            assertTrue(response.body(), json.has("detail"));
        }
    }

    /** R2-B2: a SETTLE answered NOT_RECEIVED directly, through the envelope: 503 SPP_INFRA_UNAVAILABLE, Retry-After 1. */
    @Test public void rB7NotReceivedSettlementAnswers503InfraUnavailableOverHttp() throws Exception {
        var adapter = new SettlementQuantumAccessAdapter(service(answering(Operation.SETTLE, Outcome.NOT_RECEIVED),
                NEVER, QUERY_FAILS), "commerce", DEFS, 0);
        Scenario body = new Scenario() {
            @Override public String getName() { return "pay"; }
            @Override public String startTransaction() { return "t"; }
            @Override public void endTransaction(String id) { }
            @Override public Object execute(Object... role) {
                adapter.commit(context(), boundary());
                return "settled";
            }
        };
        try (var server = new HttpRouteServer(Map.of("pay", new HttpRouteServer.Route(Request.class, body, null)),
                new ObjectMapper(), new InetSocketAddress(InetAddress.getLoopbackAddress(), 0))) {
            server.start();
            server.markReady();
            HttpResponse<String> response = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/api/pay"))
                            .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(response.body(), 503, response.statusCode());
            assertEquals("1", response.headers().firstValue("Retry-After").orElse(null));
            assertEquals(FailureClassification.INFRA_UNAVAILABLE, new ObjectMapper().readTree(response.body()).get("error").asText());
        }
    }
}
