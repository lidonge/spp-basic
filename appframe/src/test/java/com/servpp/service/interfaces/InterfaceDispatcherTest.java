package com.servpp.service.interfaces;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;

public class InterfaceDispatcherTest {
    public static class Ref extends com.servpp.service.ngr.TestModel { private String number; private String holder;
        public String getNumber() { return number; } public void setNumber(String v) { number = v; }
        public String getHolder() { return holder; } public void setHolder(String v) { holder = v; } }
    public static class Order extends com.servpp.service.ngr.TestModel { private String number; private BigDecimal amount;
        public String getNumber() { return number; } public void setNumber(String v) { number = v; }
        public BigDecimal getAmount() { return amount; } public void setAmount(BigDecimal v) { amount = v; } }
    public static class Account extends com.servpp.service.ngr.TestModel { private String number; private String holder; private BigDecimal balance;
        public String getNumber() { return number; } public void setNumber(String v) { number = v; }
        public String getHolder() { return holder; } public void setHolder(String v) { holder = v; }
        public BigDecimal getBalance() { return balance; } public void setBalance(BigDecimal v) { balance = v; } }
    public static class Request extends com.servpp.service.ngr.TestModel { private Ref ref; private Order order; private Account account;
        public Ref getRef() { return ref; } public void setRef(Ref v) { ref = v; }
        public Order getOrder() { return order; } public void setOrder(Order v) { order = v; }
        public Account getAccount() { return account; } public void setAccount(Account v) { account = v; } }

    private static final String CATALOG = """
            operation.count=6
            operation.0.service=bank.retrieve
            operation.0.request=%1$s
            operation.0.method=GET
            operation.0.path=/bank/{no}/Retrieve
            operation.0.in.0=ref.number=path.no
            operation.0.in.1=ref.holder=query.holder
            operation.0.out.0=AccountNumber=account.number
            operation.0.out.1=Customer.Name=account.holder
            operation.0.out.2=Customer.Missing=order.amount
            operation.0.out.3=AccountBalance=account.balance
            operation.1.service=bank.deposit
            operation.1.request=%1$s
            operation.1.method=POST
            operation.1.path=/bank/{no}/Deposit
            operation.1.in.0=order.number=path.no
            operation.1.in.1=order.amount=body.Deposit.Amount
            operation.1.out.0=Reference=order.number
            operation.1.out.1=Deposit.Amount=order.amount
            operation.2.service=bank.plain
            operation.2.request=%1$s
            operation.2.method=PUT
            operation.2.path=/bank/Plain
            operation.3.service=bank.raw
            operation.3.request=%1$s
            operation.3.method=POST
            operation.3.path=/bank/Raw
            operation.4.service=bank.open
            operation.4.request=%1$s
            operation.4.method=POST
            operation.4.path=/bank/Open
            operation.4.in.0=order.number=generate.uuid
            operation.4.out.0=Reference=order.number
            operation.5.service=bank.typed
            operation.5.request=%1$s
            operation.5.method=POST
            operation.5.path=/bank/{no}/Typed
            operation.5.in.0=Order.number=path.no
            operation.5.in.1=Order.amount=body.Amount
            operation.5.out.0=Reference=Order.number
            operation.5.out.1=Paid=Order.amount
            status.NOT_FOUND=404
            status.FROZEN=403
            status.fallback=400
            """.formatted(Request.class.getName());

    private final ObjectMapper json = new ObjectMapper();
    private final List<String> calls = new ArrayList<>();
    private ScenarioExecutor.Outcome outcome = new ScenarioExecutor.Outcome(true, "");
    private InterfaceDispatcher dispatcher;

    /** Test fixture: builds the typed catalog the generated {@code <Domain>Interface} would construct from a compact listing. */
    private static InterfaceCatalog catalog(String text) throws Exception {
        var properties = new java.util.Properties();
        properties.load(new java.io.StringReader(text));
        var operations = new ArrayList<InterfaceCatalog.Operation>();
        for (int i = 0; i < Integer.parseInt(properties.getProperty("operation.count", "0")); i++) {
            String prefix = "operation." + i + ".";
            var inputs = new ArrayList<InterfaceCatalog.Input>();
            for (int n = 0; properties.containsKey(prefix + "in." + n); n++) {
                String[] entry = properties.getProperty(prefix + "in." + n).split("=", 2);
                String[] target = entry[0].split("\\.", 2), source = entry[1].split("\\.", 2);
                inputs.add(new InterfaceCatalog.Input(target[0], target[1], source[0], source[1]));
            }
            var outputs = new ArrayList<InterfaceCatalog.Output>();
            for (int n = 0; properties.containsKey(prefix + "out." + n); n++) {
                String[] entry = properties.getProperty(prefix + "out." + n).split("=", 2), source = entry[1].split("\\.", 2);
                outputs.add(new InterfaceCatalog.Output(entry[0], source[0], source[1]));
            }
            operations.add(new InterfaceCatalog.Operation(properties.getProperty(prefix + "service"), properties.getProperty(prefix + "request"),
                    properties.getProperty(prefix + "method", "PUT"), properties.getProperty(prefix + "path"), inputs, outputs));
        }
        var statuses = new java.util.LinkedHashMap<String, Integer>();
        Integer fallback = null;
        for (String name : properties.stringPropertyNames()) if (name.startsWith("status.")) {
            int status = Integer.parseInt(properties.getProperty(name).trim());
            if (name.equals("status.fallback")) fallback = status; else statuses.put(name.substring(7), status);
        }
        return new InterfaceCatalog(operations, statuses, fallback);
    }

    @Before public void open() throws Exception {
        var catalog = catalog(CATALOG);
        ScenarioExecutor executor = (service, request) -> {
            var r = (Request) request;
            calls.add(service);
            assertNotNull("participants are instantiated for the scenario to fill", r.getAccount());
            if (service.equals("bank.retrieve") && outcome.passed()) {
                r.getAccount().setNumber(r.getRef().getNumber());
                r.getAccount().setHolder("Ada " + r.getRef().getHolder());
                r.getAccount().setBalance(new BigDecimal("12.50"));
            }
            if (service.equals("bank.deposit") && outcome.passed()) assertEquals(new BigDecimal("100.25"), r.getOrder().getAmount());
            if (service.equals("bank.plain")) throw new IllegalStateException("database down");
            return outcome;
        };
        dispatcher = new InterfaceDispatcher(catalog, executor, json);
    }

    @Test public void getBindsPathAndQueryAndShapesTheResponseWithNestedWireNames() {
        var reply = dispatcher.handle("GET", "/bank/A%2D1/Retrieve", Map.of("holder", "Lovelace"), null);
        assertEquals(200, reply.status());
        assertEquals("A-1", reply.body().get("AccountNumber").asText());
        assertEquals("Ada Lovelace", reply.body().at("/Customer/Name").asText());
        assertEquals(12.5, reply.body().get("AccountBalance").asDouble(), 0);
        assertFalse("null values are omitted", reply.body().path("Customer").has("Missing"));
    }

    @Test public void aParticipantWithoutShortNameIsAddressedByItsTypeName() throws Exception {
        var reply = dispatcher.handle("POST", "/bank/A-1/Typed", Map.of(), json.readTree("{\"Amount\":7.5}"));
        assertEquals(reply.body().toString(), 200, reply.status());
        assertEquals("A-1", reply.body().get("Reference").asText());
        assertEquals(7.5, reply.body().get("Paid").asDouble(), 0);
    }

    @Test public void postBindsNestedBodyAndPath() throws Exception {
        var body = json.readTree("{\"Deposit\":{\"Amount\":100.25}}");
        var reply = dispatcher.handle("POST", "/bank/A-1/Deposit", Map.of(), body);
        assertEquals(200, reply.status());
        assertEquals("A-1", reply.body().get("Reference").asText());
        assertEquals(100.25, reply.body().at("/Deposit/Amount").asDouble(), 0);
    }

    @Test public void rejectionCodesMapToDeclaredStatusesWithFallback() {
        outcome = new ScenarioExecutor.Outcome(false, "NOT_FOUND");
        var reply = dispatcher.handle("GET", "/bank/A-1/Retrieve", Map.of(), null);
        assertEquals(404, reply.status());
        assertEquals("NOT_FOUND", reply.body().get("code").asText());
        outcome = new ScenarioExecutor.Outcome(false, "FROZEN");
        assertEquals(403, dispatcher.handle("GET", "/bank/A-1/Retrieve", Map.of(), null).status());
        outcome = new ScenarioExecutor.Outcome(false, "SOMETHING_ELSE");
        assertEquals(400, dispatcher.handle("GET", "/bank/A-1/Retrieve", Map.of(), null).status());
    }

    @Test public void withoutAFallbackTheDefaultRejectionStatusIs400() {
        assertEquals(400, new InterfaceCatalog(List.of(), Map.of(), null).statusOf("ANY"));
    }

    @Test public void unknownPathMethodMismatchMalformedBodyAndTechnicalFailure() throws Exception {
        assertEquals(404, dispatcher.handle("GET", "/bank/nothing", Map.of(), null).status());
        assertEquals(405, dispatcher.handle("DELETE", "/bank/A-1/Retrieve", Map.of(), null).status());
        var bad = json.readTree("{\"Deposit\":{\"Amount\":\"not a number\"}}");
        var reply = dispatcher.handle("POST", "/bank/A-1/Deposit", Map.of(), bad);
        assertEquals(400, reply.status());
        assertEquals("MALFORMED_REQUEST", reply.body().get("code").asText());
        reply = dispatcher.handle("PUT", "/bank/Plain", Map.of(), null);
        assertEquals(500, reply.status());
        assertEquals("TECHNICAL_FAILURE", reply.body().get("code").asText());
    }

    @Test public void anOperationWithoutMappingBindsTheBodyDirectlyAndReturnsTheWholeRequest() throws Exception {
        var reply = dispatcher.handle("POST", "/bank/Raw", Map.of(), json.readTree("{\"ref\":{\"number\":\"X\"}}"));
        assertEquals(200, reply.status());
        assertEquals("X", reply.body().at("/ref/number").asText());
        assertTrue("the whole request is returned, including the participants the scenario fills", reply.body().has("account"));
        assertEquals(List.of("bank.raw"), calls);
    }

    @Test public void generatedReferencesAreFreshPerCall() {
        String first = dispatcher.handle("POST", "/bank/Open", Map.of(), null).body().get("Reference").asText();
        String second = dispatcher.handle("POST", "/bank/Open", Map.of(), null).body().get("Reference").asText();
        assertEquals(36, first.length());
        assertNotEquals(first, second);
    }

    @Test public void decimalsKeepTheirScaleInRepliesAndRejectionFreeBodies() throws Exception {
        var reply = dispatcher.handle("GET", "/bank/A-1/Retrieve", Map.of("holder", "L"), null);
        assertEquals("12.50", reply.body().get("AccountBalance").decimalValue().toPlainString());
        assertEquals("12.50", new ObjectMapper().writeValueAsString(reply.body().get("AccountBalance")));
        try (var host = new JdkInterfaceHost(dispatcher, new ObjectMapper())) {
            int port = host.start();
            var client = java.net.http.HttpClient.newHttpClient();
            var get = client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(
                    "http://127.0.0.1:" + port + "/bank/A-1/Retrieve?holder=L")).build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            assertTrue(get.body(), get.body().contains("\"AccountBalance\":12.50"));
            var post = client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(
                    "http://127.0.0.1:" + port + "/bank/A-1/Deposit"))
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString("{\"Deposit\":{\"Amount\":100.25}}")).build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            assertTrue(post.body(), post.body().contains("\"Amount\":100.25"));
        }
    }
}
