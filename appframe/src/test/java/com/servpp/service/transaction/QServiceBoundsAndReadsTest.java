package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.servpp.service.quantum.settlement.QuantumDefinition;
import com.sun.net.httpserver.HttpServer;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Test;

/** Caller intervals and committed reads against a QService that advertises INVOCATION_BOUNDS and COMMITTED_READ. */
public class QServiceBoundsAndReadsTest {
    private static final QuantumDefinition DEFINITION =
            new QuantumDefinition(QuantumDefinition.NumberType.LONG, "0", "1000000", 2);
    private static final Map<String, QuantumDefinition> DEFINITIONS =
            Map.of("Account.balance", DEFINITION, "Order.balance", DEFINITION);

    private HttpServer http;

    @After
    public void stop() {
        if (http != null) http.stop(0);
    }

    /** A logical client with scripted capabilities, outcome and committed values. */
    private static class Fake implements LogicalQuantumServiceClient {
        final List<LogicalQuantumServiceCommand> sent = new ArrayList<>();
        final List<String> capabilities;
        LogicalQuantumServiceResponse.FailureReason failure;
        final Map<String, String> values = new java.util.LinkedHashMap<>();

        Fake(String... capabilities) { this.capabilities = List.of(capabilities); }

        @Override public LogicalQuantumServiceResponse execute(LogicalQuantumServiceCommand command) {
            sent.add(command);
            var outcome = failure == null ? LogicalQuantumServiceResponse.Outcome.SUCCESS
                    : LogicalQuantumServiceResponse.Outcome.BUSINESS_FAILED;
            return new LogicalQuantumServiceResponse(command.namespace(), command.requestKey(), null,
                    new LogicalQuantumServiceResponse.BoundaryResponse(7, null, command.operation(), outcome),
                    null, failure);
        }

        @Override public LogicalQuantumCapabilities capabilities() {
            return new LogicalQuantumCapabilities(capabilities, LogicalQuantumCapabilities.CONTRACT);
        }

        @Override public LogicalQuantumValueResponse read(LogicalQuantumServiceCommand.LogicalKey key) {
            String value = values.get(key.attributeId() + "/" + key.objectId());
            return value == null ? null : new LogicalQuantumValueResponse(key, value,
                    new BigDecimal(value).movePointRight(2).toBigInteger().toString(), List.of("a", "b", "c"), 3);
        }
    }

    private static SettlementQuantumAccessAdapter adapter(Fake client) {
        return new SettlementQuantumAccessAdapter(new QServiceQuantumSettlement("q", client, request -> {
            throw new AssertionError("provisioning is not scripted");
        }), "commerce", DEFINITIONS);
    }

    private static QuantumConservationRecord leg(String attribute, String object, String delta, String min, String max) {
        BigDecimal change = new BigDecimal(delta);
        BigDecimal before = new BigDecimal("100");
        return new QuantumConservationRecord("g", attribute, object, before, change, before.add(change),
                min == null ? null : new BigDecimal(min), max == null ? null : new BigDecimal(max));
    }

    private static QuantumEntanglementBoundary boundary(QuantumConservationRecord... records) {
        var boundary = new QuantumEntanglementBoundary("accounting", List.of("accounting"));
        for (var record : records) boundary.addRecord(record);
        return boundary;
    }

    private static TransactionContext context() {
        return BusinessTraceContext.execute("TRACE-1",
                () -> new TransactionContext(Map.of("q", TransactionMode.QUANTUM)));
    }

    @Test
    public void theAdapterTakesIntervalsOnlyFromAServiceThatAdvertisesThem() {
        var with = adapter(new Fake("ONE_PHASE", "INVOCATION_BOUNDS"));
        var without = adapter(new Fake("ONE_PHASE"));
        assertTrue(with.supportsInvocationBounds());
        assertFalse(without.supportsInvocationBounds());
    }

    @Test
    public void legsCarryTheirIntervalOnTheWireAndRepeatedLegsIntersect() {
        var client = new Fake("ONE_PHASE", "INVOCATION_BOUNDS");
        adapter(client).commit(context(), boundary(
                leg("Account.balance", "A", "-10", "0", null),
                leg("Order.balance", "B", "6", null, "50"),
                leg("Order.balance", "B", "4", "1", "40"),
                leg("Order.balance", "C", "0", null, null)));

        var mutations = client.sent.get(0).mutations();
        assertEquals(2, mutations.size());
        assertEquals(new LogicalQuantumServiceCommand.Interval("0", null), mutations.get(0).invocationBounds());
        assertEquals(new LogicalQuantumServiceCommand.Interval("1", "40"), mutations.get(1).invocationBounds());
    }

    @Test
    public void aLegWithoutAnIntervalSendsNone() throws Exception {
        var client = new Fake("ONE_PHASE", "INVOCATION_BOUNDS");
        adapter(client).commit(context(), boundary(
                leg("Account.balance", "A", "-10", null, null), leg("Order.balance", "B", "10", null, null)));
        assertNull(client.sent.get(0).mutations().get(0).invocationBounds());
        var json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(client.sent.get(0).mutations().get(0));
        assertFalse(json, json.contains("invocationBounds"));
    }

    @Test
    public void aServiceBoundRejectionOnABoundedLegIsTheSameBusinessRejectionAsLocal() {
        var client = new Fake("ONE_PHASE", "INVOCATION_BOUNDS");
        client.failure = new LogicalQuantumServiceResponse.FailureReason(
                LogicalQuantumServiceResponse.FailureCode.LOWER_BOUND,
                new LogicalQuantumServiceCommand.LogicalKey("commerce", "Account.balance", "A"), "below");
        var boundary = boundary(leg("Account.balance", "A", "-10", "95", null), leg("Order.balance", "B", "10", null, null));

        var rejected = assertThrows(QuantumBoundRejection.class, () -> adapter(client).commit(context(), boundary));

        assertEquals("QUANTUM_BOUND_REJECTED", rejected.getFailureCode());
        assertEquals("Account.balance", rejected.getFailureAttribute());
        assertEquals("95", rejected.getFailureMinimum());
        assertEquals(LogicalQuantumServiceResponse.Outcome.BUSINESS_FAILED, boundary.getQuantumServiceOutcome());
    }

    @Test
    public void aRejectionOnALegWithoutThatIntervalStaysAServiceOutcome() {
        var client = new Fake("ONE_PHASE", "INVOCATION_BOUNDS");
        client.failure = new LogicalQuantumServiceResponse.FailureReason(
                LogicalQuantumServiceResponse.FailureCode.LOWER_BOUND,
                new LogicalQuantumServiceCommand.LogicalKey("commerce", "Account.balance", "A"), "below range");
        var boundary = boundary(leg("Account.balance", "A", "-10", null, null), leg("Order.balance", "B", "10", null, null));

        assertThrows(QuantumServiceOutcomeException.class, () -> adapter(client).commit(context(), boundary));
    }

    @Test
    public void committedReadsComeFromTheServiceAndUnknownQuantaAreEmpty() {
        var client = new Fake("ONE_PHASE", "COMMITTED_READ");
        client.values.put("Account.balance/A", "12.34");
        var adapter = adapter(client);
        assertTrue(adapter.supportsCommittedReads());

        assertEquals(new BigDecimal("12.34"), adapter.readCommitted("Account.balance", "A").orElseThrow());
        assertTrue(adapter.readCommitted("Account.balance", "nobody").isEmpty());
        var ledger = new QServiceQuantumFactLedger(adapter);
        assertEquals(new BigDecimal("12.34"), ledger.findCurrentValue("Account.balance", "A").orElseThrow());
        assertNull(ledger.getDataSource());
    }

    @Test
    public void aServiceWithoutCommittedReadsCannotBackTheFactLedger() {
        var adapter = adapter(new Fake("ONE_PHASE"));
        assertFalse(adapter.supportsCommittedReads());
        assertThrows(IllegalStateException.class, () -> new QServiceQuantumFactLedger(adapter));
    }

    @Test
    public void aFirstUsePositionIsOpenedByAnIdempotentProvisioning() {
        var provisioned = new ArrayList<LogicalQuantumProvisioningRequest>();
        var adapter = new SettlementQuantumAccessAdapter(new QServiceQuantumSettlement("q",
                new Fake("ONE_PHASE", "PROVISIONING", "COMMITTED_READ"), request -> {
                    provisioned.add(request);
                    return new LogicalQuantumProvisioningResponse(request.logicalKey(), 1, request.definition(),
                            request.expectedPhysicalInitialValue());
                }), "commerce", DEFINITIONS);
        var ledger = new QServiceQuantumFactLedger(adapter);

        ledger.initializeZeroValueIfAbsent("Account.balance", "A");
        ledger.initializeZeroValueIfAbsent("Account.balance", "A");

        assertEquals(2, provisioned.size());
        assertEquals(provisioned.get(0), provisioned.get(1));
        assertEquals("Account.balance", provisioned.get(0).logicalKey().attributeId());
        assertEquals("A", provisioned.get(0).logicalKey().objectId());
        assertEquals("0", provisioned.get(0).expectedPhysicalInitialValue());
    }

    @Test
    public void aPositionOpenedInTheSameScenarioIsProvisionedBeforeItsSettlement() {
        var events = new ArrayList<String>();
        var client = new Fake("ONE_PHASE", "PROVISIONING") {
            @Override public LogicalQuantumServiceResponse execute(LogicalQuantumServiceCommand command) {
                events.add("settle");
                return super.execute(command);
            }
        };
        var adapter = new SettlementQuantumAccessAdapter(new QServiceQuantumSettlement("q", client, request -> {
            events.add("provision " + request.logicalKey().objectId() + " " + request.initialValue());
            return new LogicalQuantumProvisioningResponse(request.logicalKey(), 1, request.definition(),
                    request.expectedPhysicalInitialValue());
        }), "commerce", DEFINITIONS);
        var boundary = boundary(leg("Account.balance", "A", "-10", null, null), leg("Order.balance", "B", "10", null, null));
        boundary.addOpening("Order.balance", "B");

        adapter.commit(context(), boundary);

        assertEquals(List.of("provision B 0", "settle"), events);
    }

    @Test
    public void aPositionThatAlreadyExistsOnTheServiceIsNotProvisionedAgain() {
        var provisioned = new ArrayList<LogicalQuantumProvisioningRequest>();
        var client = new Fake("ONE_PHASE", "PROVISIONING", "COMMITTED_READ");
        client.values.put("Account.balance/A", "25.10");
        var adapter = new SettlementQuantumAccessAdapter(new QServiceQuantumSettlement("q", client, request -> {
            provisioned.add(request);
            return new LogicalQuantumProvisioningResponse(request.logicalKey(), 1, request.definition(),
                    request.expectedPhysicalInitialValue());
        }), "commerce", DEFINITIONS);

        new QServiceQuantumFactLedger(adapter).initializeZeroValueIfAbsent("Account.balance", "A");
        assertTrue("a moved quantum keeps its value and its provisioning fact", provisioned.isEmpty());
        new QServiceQuantumFactLedger(adapter).initializeZeroValueIfAbsent("Account.balance", "B");
        assertEquals(1, provisioned.size());
    }

    @Test
    public void theHttpClientReadsAValueAndTreatsAnUnknownQuantumAsNull() throws Exception {
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        List<String> paths = new ArrayList<>();
        http.createContext("/logical/quanta", exchange -> {
            paths.add(exchange.getRequestURI().getRawPath());
            boolean known = exchange.getRequestURI().getRawPath().endsWith("/Account.balance/A%2F1");
            byte[] body = (known
                    ? "{\"logicalKey\":{\"namespace\":\"commerce\",\"attributeId\":\"Account.balance\",\"objectId\":\"A/1\"},"
                            + "\"value\":\"50\",\"physicalValue\":\"5000\",\"spaces\":[\"a\",\"b\"],\"replicas\":3}"
                    : "{\"error\":\"not provisioned\"}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(known ? 200 : 404, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        http.start();
        var client = new HttpLogicalQuantumServiceClient("http://127.0.0.1:" + http.getAddress().getPort(), 3000,
                QServiceClientSecurity.insecure());

        var value = client.read(new LogicalQuantumServiceCommand.LogicalKey("commerce", "Account.balance", "A/1"));
        assertEquals("50", value.value());
        assertEquals(List.of("a", "b"), value.spaces());
        assertNull(client.read(new LogicalQuantumServiceCommand.LogicalKey("commerce", "Account.balance", "B")));
        assertEquals("/logical/quanta/commerce/Account.balance/A%2F1", paths.get(0));
    }
}
