package com.servpp.service.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.transaction.BusinessTransactionRejection;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;

public class OpenApiClientRemoteAdapterTest {
    public static class Party extends com.servpp.service.ngr.TestModel { private String partyId; private String name; private String status;
        public String getPartyId() { return partyId; } public void setPartyId(String v) { partyId = v; }
        public String getName() { return name; } public void setName(String v) { name = v; }
        public String getStatus() { return status; } public void setStatus(String v) { status = v; } }

    public static class Token implements OpenApiClientRemoteAdapter.AuthHeaders {
        public Map<String, String> headers(String serviceName) { return Map.of("X-Signature", "sig-" + serviceName); }
    }

    private final ObjectMapper json = new ObjectMapper();
    private final List<String> requests = new ArrayList<>();
    private final List<Map<String, String>> headers = new ArrayList<>();
    private final List<String> bodies = new ArrayList<>();
    private final AtomicInteger flaky = new AtomicInteger();
    private HttpServer server;
    private String base;

    @Before public void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
            Map<String, String> h = new LinkedHashMap<>();
            exchange.getRequestHeaders().forEach((k, v) -> h.put(k.toLowerCase(), v.get(0)));
            headers.add(h);
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String path = exchange.getRequestURI().getPath();
            int status = 200;
            String reply = "{\"Customer\":{\"Name\":\"Ada\"},\"Status\":\"ACTIVE\",\"Ignored\":1}";
            if (path.contains("/money/")) reply = "{\"Amount\":120.50,\"Fee\":0.10,\"Whole\":300.00}";
            else if (path.contains("/missing/")) { status = 404; reply = "{}"; }
            else if (path.contains("/closed/")) { status = 409; reply = "{}"; }
            else if (path.contains("/broken/")) { status = 500; reply = "boom"; }
            else if (path.contains("/flaky/") && flaky.incrementAndGet() < 3) { status = 503; reply = "retry"; }
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/";
    }

    @After public void stop() { server.stop(0); }

    private OpenApiClientRemoteAdapter adapter(Map<String, String> extra) {
        Map<String, String> config = new LinkedHashMap<>();
        config.put("baseUrl", base);
        config.put("method", "GET");
        config.put("path", "/Party/{partyId}/Retrieve");
        config.put("send", "path.partyId=Party.partyId, query.view=Party.status");
        config.put("receive", "Party.name=Customer.Name, Party.status=Status");
        config.put("status", "404=ABSENT, 409=PARTY_CLOSED");
        config.putAll(extra);
        return new OpenApiClientRemoteAdapter("lookupParty", config, json, HttpClient.newHttpClient(), null);
    }

    private Party party(String id) { var p = new Party(); p.setPartyId(id); p.setStatus("full"); return p; }

    @Test public void mapsArgumentsToPathAndQueryAndResponseToTheParticipant() throws Exception {
        var party = party("P 1");
        adapter(Map.of("bearerToken", "t0k", "idempotencyHeader", "Idempotency-Key")).execute("lookupParty", party);
        assertEquals("GET /api/Party/P%201/Retrieve?view=full", requests.get(0));
        assertEquals("Bearer t0k", headers.get(0).get("authorization"));
        assertNotNull(headers.get(0).get("idempotency-key"));
        assertEquals("Ada", party.getName());
        assertEquals("ACTIVE", party.getStatus());
        assertEquals("P 1", party.getPartyId());
        assertTrue("a received participant is identified", ParticipantIdentity.isIdentified(party));
    }

    @Test public void authHeaderHookAddsHeadersPerCall() {
        var config = new LinkedHashMap<>(Map.of("baseUrl", base, "method", "GET", "path", "/Party/{partyId}/Retrieve",
                "send", "path.partyId=Party.partyId", "authHeaders", Token.class.getName()));
        new OpenApiClientRemoteAdapter(new PhysicalRuntimeCatalog.RemoteAdapter("lookupParty",
                "openApiClient", config)).execute("lookupParty", party("P-1"));
        assertEquals("sig-lookupParty", headers.get(0).get("x-signature"));
    }

    @Test public void declaredStatusesAreBusinessOutcomesOthersAreTechnical() {
        var absent = party("missing");
        assertNull(adapter(Map.of()).execute("lookupParty", absent));
        assertNull("ABSENT leaves the participant unhydrated", absent.getName());
        assertFalse(ParticipantIdentity.isIdentified(absent));
        var closed = assertThrows(BusinessTransactionRejection.class,
                () -> adapter(Map.of()).execute("lookupParty", party("closed")));
        assertEquals("PARTY_CLOSED", closed.getMessage());
        var broken = assertThrows(IllegalStateException.class, () -> adapter(Map.of()).execute("lookupParty", party("broken")));
        assertTrue(broken.getMessage(), broken.getMessage().contains("HTTP 500"));
    }

    @Test public void retriesTransientGatewayFailures() {
        var party = party("flaky");
        adapter(Map.of("retries", "2")).execute("lookupParty", party);
        assertEquals(3, requests.size());
        assertEquals("Ada", party.getName());
        flaky.set(0);
        requests.clear();
        assertThrows(IllegalStateException.class, () -> adapter(Map.of()).execute("lookupParty", party("flaky")));
        assertEquals("without retries there is one attempt", 1, requests.size());
    }

    @Test public void bodyMethodsSendNestedBodyOrTheWholeParticipant() throws Exception {
        adapter(Map.of("method", "POST", "path", "/Party/Register", "send", "body.Customer.Name=Party.name, body.Id=Party.partyId"))
                .execute("lookupParty", withName("P-9", "Grace"));
        JsonNode sent = json.readTree(bodies.get(0));
        assertEquals("Grace", sent.at("/Customer/Name").asText());
        assertEquals("P-9", sent.get("Id").asText());
        bodies.clear();
        adapter(Map.of("method", "PUT", "path", "/Party/Register", "send", "")).execute("lookupParty", withName("P-9", "Grace"));
        assertEquals("P-9", json.readTree(bodies.get(0)).get("partyId").asText());
        assertEquals("PUT /api/Party/Register", requests.get(1));
    }

    public static class Money extends com.servpp.service.ngr.TestModel { private String id; private java.math.BigDecimal amount, fee, whole;
        public String getId() { return id; } public void setId(String v) { id = v; }
        public java.math.BigDecimal getAmount() { return amount; } public void setAmount(java.math.BigDecimal v) { amount = v; }
        public java.math.BigDecimal getFee() { return fee; } public void setFee(java.math.BigDecimal v) { fee = v; }
        public java.math.BigDecimal getWhole() { return whole; } public void setWhole(java.math.BigDecimal v) { whole = v; } }

    @Test public void moneyIsSentAsPlainDecimalWithScaleAndParsedBackTheSame() throws Exception {
        var money = new Money(); money.setId("money"); money.setAmount(new java.math.BigDecimal("120.00"));
        money.setFee(new java.math.BigDecimal("1E+2")); money.setWhole(new java.math.BigDecimal("0.10"));
        adapter(Map.of("method", "POST", "path", "/money/{id}", "send",
                "path.id=Money.id, query.q=Money.amount, body.Amount=Money.amount, body.Nested.Fee=Money.fee, body.Whole=Money.whole",
                "receive", "Money.amount=Amount, Money.fee=Fee, Money.whole=Whole")).execute("lookupParty", money);
        String sent = bodies.get(0);
        assertTrue(sent, sent.contains("\"Amount\":120.00"));
        assertTrue(sent, sent.contains("\"Fee\":100"));
        assertTrue(sent, sent.contains("\"Whole\":0.10"));
        assertFalse(sent, sent.contains("E+"));
        assertTrue(requests.get(0), requests.get(0).endsWith("?q=120.00"));
        assertEquals("120.50", money.getAmount().toPlainString());
        assertEquals("0.10", money.getFee().toPlainString());
        assertEquals("300.00", money.getWhole().toPlainString());
        bodies.clear();
        adapter(Map.of("method", "POST", "path", "/money/x", "send", "")).execute("lookupParty", money);
        assertTrue("whole participant body: " + bodies.get(0), bodies.get(0).contains("\"whole\":300.00"));
    }

    private Party withName(String id, String name) { var p = party(id); p.setName(name); return p; }

    @Test public void configurationIsValidated() {
        assertTrue(OpenApiClientRemoteAdapter.validate("s", Map.of("baseUrl", "http://h/api", "path", "/x")).isEmpty());
        var errors = OpenApiClientRemoteAdapter.validate("s", Map.of("path", "x", "method", "FETCH",
                "send", "path.other=P.f, header.x=P.f, body.x=P", "receive", "P=x", "status", "200=ABSENT, 404=",
                "retries", "many"));
        for (String expected : new String[] {"baseUrl", "path starting with /", "method must be", "send entry", "receive entry",
                "status entry", "retries must be"})
            assertTrue(expected + " in " + errors, errors.stream().anyMatch(e -> e.contains(expected)));
        var unmapped = OpenApiClientRemoteAdapter.validate("s", Map.of("baseUrl", "http://h", "path", "/a/{id}",
                "send", "query.q=P.f"));
        assertTrue(unmapped.toString(), unmapped.get(0).contains("path {id} is not mapped"));
        var get = OpenApiClientRemoteAdapter.validate("s", Map.of("baseUrl", "http://h", "path", "/a", "method", "GET",
                "send", "body.q=P.f"));
        assertTrue(get.toString(), get.get(0).contains("carries no body"));
    }
}
