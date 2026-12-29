package com.servpp.service.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.Scenario;
import com.servpp.service.idempotency.LocalOrderKeys;
import com.servpp.service.jdbc.JdbcTransactionScope;
import org.h2.jdbcx.JdbcDataSource;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * A request body the server cannot decode is the caller's mistake (400). Inside the service, a transport or store
 * failure stays 503, a JSON processing failure is a server-side data or programming error (500), unclassified failures
 * are also server errors.
 */
public class HttpRouteServerRequestDecodingTest {
    /** Shaped like the generated closed enum: unknown code throws from the Jackson creator. */
    public enum Kind {
        A("a"), B("b");
        private final String code;
        Kind(String code) { this.code = code; }
        @JsonValue public String code() { return code; }
        @JsonCreator public static Kind fromValue(String code) {
            if (code == null) throw new IllegalArgumentException("Missing Kind code");
            return switch (code) { case "a" -> A; case "b" -> B; default -> throw new IllegalArgumentException("Unknown Kind code " + code); };
        }
    }

    /** Shaped like the generated enum with an explicit {@code other} fallback: never throws. */
    public static final class Open {
        public final String code;
        private Open(String code) { this.code = code; }
        @JsonValue public String code() { return code; }
        @JsonCreator public static Open fromValue(String code) { return new Open(code); }
    }

    /** Plain enum without wire codes: Jackson's own decoder rejects the unknown name. */
    public enum Plain { X, Y }

    public static class Request {
        public Kind kind;
        public Open open;
        public Plain plain;
        public int count;
        @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = SppDateTimeJson.Writer.class)
        @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = SppDateTimeJson.Reader.class)
        public java.time.Instant at;
        /** No annotation: the request-side mapper of the entry makes a Date strict, not the model. */
        public java.time.LocalDate day;
    }

    private abstract static class Probe implements Scenario {
        int calls;
        @Override public String getName() { return "probe"; }
        @Override public String startTransaction() { return "t"; }
        @Override public void endTransaction(String id) { }
    }

    private HttpRouteServer server;
    private final HttpClient client = HttpClient.newHttpClient();
    private int serviceCalls;
    private volatile RuntimeException serviceFailure;
    private volatile Error serviceError;
    private volatile Object serviceResult = "ok";

    @Before public void start() throws IOException {
        Probe probe = new Probe() {
            @Override public Object execute(Object... role) {
                serviceCalls++;
                if (serviceFailure != null) throw serviceFailure;
                if (serviceError != null) throw serviceError;
                return serviceResult;
            }
        };
        server = new HttpRouteServer(Map.of("probe", new HttpRouteServer.Route(Request.class, probe, null)),
                new ObjectMapper(), new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        server.registerPayload(new HttpPayloadRoute("POST", "/probe", new HttpRouteServer.Route(Request.class, probe, null),
                new com.servpp.service.interfaces.InterfaceCatalog(java.util.List.of(), Map.of(), null), null, null));
        server.start();
        server.markReady();
    }

    @After public void stop() { server.close(); }

    private HttpResponse<String> post(String body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/api/probe"))
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test public void aFailedPostCommitStepDoesNotRejectOrRepeatThePayment() throws Exception {
        payment(false);
    }

    @Test public void aFailedPresenterReplaysTheActualReceipt() throws Exception {
        payment(true);
    }

    @Test public void exactReplayOfAFailedPresenterPrecedesAnOrderDuplicateRejection() throws Exception {
        payment(true, "ALREADY_RECEIVED");
    }

    private void payment(boolean presenterFailure) throws Exception {
        payment(presenterFailure, "success");
    }

    private void payment(boolean presenterFailure, String duplicateCode) throws Exception {
        var renders = new java.util.concurrent.atomic.AtomicInteger();
        var db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + java.util.UUID.randomUUID());
        try (var connection = db.getConnection(); var statement = connection.createStatement()) {
            statement.execute("create table balances (id int primary key, balance int)");
            statement.execute("insert into balances values (1, 20), (2, 0)");
            var pay = new Probe() {
                @Override public Object execute(Object... args) {
                    var header = InvocationContext.current();
                    var claim = LocalOrderKeys.begin(db, "payments", "pay", "P1D", duplicateCode,
                            header.callerId(), "order-1");
                    if (claim.result() != null) {
                        if (!claim.result().equals("success")) BusinessChecks.recordRejection(claim.result());
                        return claim.result();
                    }
                    calls++;
                    try {
                        return JdbcTransactionScope.execute(db, c -> {
                            try (var update = c.createStatement()) {
                                update.executeUpdate("update balances set balance = balance + case id when 1 then -7 else 7 end");
                            }
                            JdbcTransactionScope.afterCommit(db, () -> {
                                claim.finish(true);
                                if (!presenterFailure) throw new IllegalStateException("private post-commit detail");
                            });
                            ((Request) args[0]).count = 13;
                            return Map.of("amount", 7, "remaining", 13);
                        });
                    } catch (java.sql.SQLException failure) {
                        throw new IllegalStateException(failure);
                    }
                }
            };
            try (var payments = new HttpRouteServer(Map.of("pay", new HttpRouteServer.Route(Request.class, pay, null,
                    (facts, language) -> {
                        if (presenterFailure && renders.incrementAndGet() == 1)
                            throw new IllegalStateException("private renderer detail");
                        return facts;
                    })),
                    new ObjectMapper(), new InetSocketAddress("127.0.0.1", 0))) {
                payments.start();
                payments.markReady();
                var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + payments.port() + "/api/pay"))
                        .header("X-SPP-Request-Serial", "payment-1")
                        .header("Cookie", "spp-client=12345678-1234-1234-1234-123456789012")
                        .POST(HttpRequest.BodyPublishers.ofString("{}")).build();
                var first = client.send(request, HttpResponse.BodyHandlers.ofString());
                var retry = client.send(request, HttpResponse.BodyHandlers.ofString());
                try (var rows = statement.executeQuery("select balance from balances order by id")) {
                    assertTrue(rows.next());
                    assertEquals(13, rows.getInt(1));
                    assertTrue(rows.next());
                    assertEquals(7, rows.getInt(1));
                }
                var json = new ObjectMapper();
                assertEquals(retry.body(), 200, retry.statusCode());
                assertEquals(1, pay.calls);
                if (presenterFailure) {
                    var body = json.readTree(retry.body());
                    assertTrue(body.toString(), body.path("replayed").asBoolean());
                    assertFalse(body.toString(), body.has("error"));
                    assertEquals(2, renders.get());
                    assertEquals(13, body.at("/participants/count").asInt());
                    assertEquals(json.valueToTree(Map.of("amount", 7, "remaining", 13)), body.path("result"));
                    assertFalse(first.body(), first.body().contains("private renderer detail"));
                    var other = HttpRequest.newBuilder(request, (name, value) -> true)
                            .POST(HttpRequest.BodyPublishers.ofString("{\"count\":9}")).build();
                    var duplicate = json.readTree(client.send(other, HttpResponse.BodyHandlers.ofString()).body());
                    assertFalse(duplicate.path("replayed").asBoolean());
                    assertEquals(duplicateCode, duplicate.path("result").asText());
                    if (!duplicateCode.equals("success")) {
                        var newSerial = HttpRequest.newBuilder(request, (name, value) -> true)
                                .setHeader("X-SPP-Request-Serial", "payment-2").build();
                        var refused = client.send(newSerial, HttpResponse.BodyHandlers.ofString());
                        assertEquals(refused.body(), 400, refused.statusCode());
                        assertEquals(duplicateCode, json.readTree(refused.body()).path("error").asText());
                    }
                    assertEquals(1, pay.calls);
                } else {
                    assertEquals("success", json.readTree(retry.body()).path("result").asText());
                }
                assertEquals(first.body(), 503, first.statusCode());
                assertEquals("SPP_OUTCOME_UNKNOWN", json.readTree(first.body()).path("error").asText());
                assertEquals("same-request-key", json.readTree(first.body()).path("retry").asText());
                assertFalse(first.body(), first.body().contains("private post-commit detail"));
            }
        }
    }

    @Test public void aRejectionAfterCommitCannotBecomeAnOrdinaryBusinessReply() throws Exception {
        var rejected = new com.servpp.service.transaction.BusinessTransactionRejection("LIMIT_EXCEEDED");
        com.servpp.service.transaction.TransactionOutcomes.record(rejected,
                com.servpp.service.transaction.TransactionOutcomes.Outcome.COMMITTED);
        assertSame(rejected, assertThrows(RuntimeException.class,
                () -> BusinessChecks.executeScenario(() -> { throw rejected; })));
        assertRestUnavailable(rejected, "SPP_OUTCOME_UNKNOWN");
    }

    private void assertRejected(String body) throws Exception {
        var response = post(body);
        assertEquals(response.body(), 400, response.statusCode());
        JsonNode json = new ObjectMapper().readTree(response.body());
        assertEquals("MALFORMED_REQUEST", json.get("error").asText());
        assertNotNull(json.get("detail"));
        assertNull("a client mistake is not retried", response.headers().firstValue("Retry-After").orElse(null));
        assertFalse(json.has("retry"));
        assertEquals("the service never ran", 0, serviceCalls);
    }

    @Test public void anUnknownClosedEnumCodeIsAClientError() throws Exception { assertRejected("{\"kind\":\"NOPE\"}"); }
    @Test public void anUnknownPlainEnumNameIsAClientError() throws Exception { assertRejected("{\"plain\":\"Z\"}"); }
    @Test public void malformedJsonIsAClientError() throws Exception { assertRejected("{\"kind\":"); }
    @Test public void aWrongTypedFieldIsAClientError() throws Exception { assertRejected("{\"count\":\"many\"}"); }

    @Test public void theBodyDoesNotCarryJacksonTextOrSourceLocation() throws Exception {
        var response = post("{\"kind\":\"NOPE\"}");
        assertFalse(response.body(), response.body().contains("com.fasterxml"));
        assertFalse(response.body(), response.body().contains("line:"));
        assertFalse(response.body(), response.body().contains("NOPE"));
        assertFalse(post("{\"count\":\"private-input\"}").body().contains("private-input"));
    }

    @Test public void anOpenEnumStillAcceptsAnUnknownCode() throws Exception {
        var response = post("{\"open\":\"whatever\",\"kind\":\"a\"}");
        assertEquals(response.body(), 200, response.statusCode());
        assertEquals(1, serviceCalls);
    }

    @Test public void aKnownCodeStillRuns() throws Exception {
        assertEquals(200, post("{\"kind\":\"b\"}").statusCode());
    }

    @Test public void aSocketFailureInsideTheServiceStaysInfrastructure() throws Exception {
        serviceFailure = new IllegalStateException("x", new java.io.EOFException());
        assertEquals(503, post("{\"kind\":\"a\"}").statusCode());
    }

    /** Defect native-envelope-503: a Jackson mapping/processing failure inside the service is a data or programming error. */
    private void assertInternalNotRetryable(RuntimeException failure) throws Exception {
        serviceFailure = failure;
        var response = post("{\"kind\":\"a\"}");
        assertEquals(response.body(), 500, response.statusCode());
        assertNull("not retryable", response.headers().firstValue("Retry-After").orElse(null));
        JsonNode json = new ObjectMapper().readTree(response.body());
        assertEquals("INTERNAL_ERROR", json.get("error").asText());
        assertFalse(json.has("retry"));
        assertEquals(1, serviceCalls);
    }

    @Test public void aJacksonMappingFailureInsideTheServiceIsInternalNot503() throws Exception {
        assertInternalNotRetryable(new IllegalStateException("Cannot map X", new com.fasterxml.jackson.databind.JsonMappingException(
                null, "Unknown X code Z", new IllegalArgumentException("Unknown X code Z"))));
    }

    @Test public void aJacksonParseFailureInsideTheServiceIsInternalNot503() throws Exception {
        assertInternalNotRetryable(new IllegalStateException("Cannot read X snapshot 1",
                new com.fasterxml.jackson.core.JsonParseException(null, "bad stored json")));
    }

    /** The remote side executed and answered, but its result cannot be used here: 500 even with an I/O cause, never 503 or 400. */
    @Test public void anUnusableRemoteResultIsInternalNot503Not400() throws Exception {
        assertInternalNotRetryable(new IllegalStateException("REMOTE_DOMAIN_RESULT_UNUSABLE: x",
                new IllegalStateException("REMOTE_DOMAIN_PARTICIPANT_ARITY_MISMATCH")));
        serviceCalls = 0;
        assertInternalNotRetryable(new IllegalStateException("REMOTE_DOMAIN_RESULT_UNUSABLE: x", new java.io.IOException("bad reply")));
    }

    /** The server log for a 500 must not claim a JSON failure when the cause is not one. */
    @Test public void theInternalFailureLogDoesNotBlameJsonForAnUnusableRemoteResult() throws Exception {
        var records = new java.util.concurrent.CopyOnWriteArrayList<java.util.logging.LogRecord>();
        var handler = new java.util.logging.Handler() {
            @Override public void publish(java.util.logging.LogRecord record) { records.add(record); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        var logger = java.util.logging.Logger.getLogger(HttpRouteServer.class.getName());
        logger.addHandler(handler);
        try {
            serviceFailure = new IllegalStateException("REMOTE_DOMAIN_RESULT_UNUSABLE: x", new java.io.IOException("bad reply"));
            assertEquals(500, post("{\"kind\":\"a\"}").statusCode());
        } finally { logger.removeHandler(handler); }
        var errors = records.stream().filter(r -> r.getLevel().intValue() >= java.util.logging.Level.SEVERE.intValue()).toList();
        assertEquals(errors.toString(), 1, errors.size());
        String message = errors.get(0).getMessage();
        assertTrue(message, message.contains("probe"));
        assertFalse(message, message.contains("JSON"));
        assertNotNull("the failure itself is logged", errors.get(0).getThrown());
    }

    /** Controls: real transport and store failures, also when wrapped, still answer 503 retryable. */
    @Test public void controlRealIoInsideTheServiceStillAnswers503() throws Exception {
        for (Throwable io : new Throwable[] { new java.io.EOFException(), new java.net.SocketTimeoutException("read"),
                new java.io.UncheckedIOException(new java.io.IOException("peer reset")),
                new java.sql.SQLException("Connection refused", "08001"), new java.net.ConnectException("refused"),
                new java.net.http.HttpTimeoutException("request timed out"), new java.util.concurrent.TimeoutException("slow") }) {
            serviceFailure = new IllegalStateException("x", io);
            var response = post("{\"kind\":\"a\"}");
            assertEquals(io + " " + response.body(), 503, response.statusCode());
            assertEquals("1", response.headers().firstValue("Retry-After").orElse(null));
            assertEquals("SPP_INFRA_UNAVAILABLE", new ObjectMapper().readTree(response.body()).get("error").asText());
        }
    }

    /** Control: an outcome recorded UNKNOWN with a Jackson cause still asks for a retry with the same key. */
    @Test public void aRecordedUnknownWithAJacksonCauseAnswers503OutcomeUnknown() throws Exception {
        var unknown = new IllegalStateException("REMOTE_DOMAIN_OUTCOME_UNKNOWN", new JsonParseException(null, "bad peer reply"));
        com.servpp.service.transaction.TransactionOutcomes.record(unknown, com.servpp.service.transaction.TransactionOutcomes.Outcome.UNKNOWN);
        assertOutcomeUnknown(unknown);
    }

    /** K-OUK: the QService push shape after a reply that cannot be decoded (recorded UNKNOWN by the client) stays 503 UNKNOWN. */
    @Test public void anUndecodablePushReplyRecordedUnknownAnswers503OutcomeUnknown() throws Exception {
        var unknown = new IllegalStateException("QService push I/O failed", new JsonParseException(null, "<<not json>>"));
        com.servpp.service.transaction.TransactionOutcomes.record(unknown, com.servpp.service.transaction.TransactionOutcomes.Outcome.UNKNOWN);
        assertOutcomeUnknown(unknown);
    }

    private void assertOutcomeUnknown(RuntimeException failure) throws Exception {
        serviceFailure = failure;
        var response = post("{\"kind\":\"a\"}");
        assertEquals(response.body(), 503, response.statusCode());
        assertEquals("1", response.headers().firstValue("Retry-After").orElse(null));
        JsonNode json = new ObjectMapper().readTree(response.body());
        assertEquals("SPP_OUTCOME_UNKNOWN", json.get("error").asText());
        assertEquals("same-request-key", json.get("retry").asText());
        assertEquals(1, serviceCalls);
    }

    /** K-OUK: a QService request that could not be encoded was never sent and is not recorded: a programming error, 500. */
    @Test public void anUnencodableQServiceRequestIsInternalNot503() throws Exception {
        assertInternalNotRetryable(new IllegalStateException("Quantum service request could not be encoded.",
                com.fasterxml.jackson.databind.JsonMappingException.from((com.fasterxml.jackson.core.JsonGenerator) null,
                        "No serializer found for class X")));
    }

    /** T3: the reply cannot be written as JSON (the service already ran): 500, not a retryable 503. */
    @Test public void aReplyThatCannotBeWrittenIsInternalNot503() throws Exception {
        serviceResult = new Object();
        var response = post("{\"kind\":\"a\"}");
        assertEquals(response.body(), 500, response.statusCode());
        assertNull("not retryable", response.headers().firstValue("Retry-After").orElse(null));
        JsonNode json = new ObjectMapper().readTree(response.body());
        assertEquals("INTERNAL_ERROR", json.get("error").asText());
        assertEquals(response.body(), 1, json.size());
        assertEquals("the service ran once", 1, serviceCalls);
    }

    @Test public void unclassifiedFailuresDoNotExposeTheirMessages() throws Exception {
        for (String path : new String[] { "/api/probe", "/probe" }) {
            for (RuntimeException failure : new RuntimeException[] {
                    new IllegalArgumentException("private input"),
                    new IllegalStateException("MEMBER_WRITE_FAILED", new java.sql.SQLException("private sql", "42000")),
                    new IllegalStateException("LOCAL_PROVIDER_COLLECTION_IDENTITY_DUPLICATE"),
                    new IllegalStateException("MEMBER_SHARED_WITHOUT_GLOBAL_KEY: private detail"),
                    new IllegalStateException("MEMBER_TRANSACTION_REQUIRED"),
                    new IllegalStateException("PERSISTENCE_READ_REVISION_REQUIRED"),
                    new IllegalStateException("PERSISTENCE_NOT_FOUND_EXTRA: private input"),
                    new IllegalStateException("PERSISTENCE_INSERT_FAILED", new java.sql.SQLException("private sql", "23505")) }) {
                serviceFailure = failure;
                assertInternalError(path, send(path));
            }
        }
    }

    @Test public void thrownRejectionsKeepOnlyTheirCodeOnBothRoutes() throws Exception {
        for (String code : java.util.List.of("SPP_REQUEST_ALREADY_COMPLETED", "PERSISTENCE_VERSION_CONFLICT",
                "PERSISTENCE_NOT_FOUND", "PERSISTENCE_ALREADY_EXISTS", "PERSISTENCE_QUERY_IDENTITY_AMBIGUOUS",
                "MEMBER_KEY_REQUIRED", "MEMBER_KEY_NOT_UNIQUE", "QUANTUM_REMOVE_NONZERO", "STORED_COLLECTION_OWNER_REQUIRED",
                "LOCAL_COLLECTION_IDENTITY_DUPLICATE", "MEMBER_KEY_CHANGED", "MEMBER_OWNER_TOO_LONG",
                "PARTICIPANT_APPEND_REQUIRES_VALUES", "PERSISTENCE_MISSING_KEY", "PERSISTENCE_MISSING_TARGET",
                "PERSISTENCE_VERSION_REQUIRED", "QUERY_PARTICIPANT_INSTANCE_REQUIRED", "QUERY_PARTICIPANT_OWNER_REQUIRED",
                "REPOSITORY_SCALAR_QUERY_AMBIGUOUS", "REQUEST_SERIAL_NUMBER_REQUIRED",
                "QUANTUM_PLAY_AMBIGUOUS", "QUANTUM_PLAY_POSITION_NOT_FOUND", "QUANTUM_COLLECTION_IDENTITY_REQUIRED_OR_DUPLICATED",
                "PICK_MATCH_MISSING", "PICK_MATCH_AMBIGUOUS", "QUANTUM_MATCH_MISSING", "QUANTUM_MATCH_AMBIGUOUS")) {
            assertRejection(code, new IllegalStateException(code + ": private detail"));
        }
        assertRejection("PERSISTENCE_VERSION_CONFLICT", new IllegalStateException("PERSISTENCE_VERSION_CONFLICT"));
        assertRejection("PERSISTENCE_ALREADY_EXISTS", new IllegalStateException("PERSISTENCE_ALREADY_EXISTS",
                new java.sql.SQLException("private sql", "23505")));
        assertRejection("QUANTUM_AMOUNT_SCALE", new com.servpp.service.transaction.QuantumAmountRejection(
                "QUANTUM_AMOUNT_SCALE", "private detail"));
        assertRejection("QUANTUM_TRANSFER_INVALID_AMOUNT", new com.servpp.amount.AmountException(
                "QUANTUM_TRANSFER_INVALID_AMOUNT", "private detail"));
        for (String code : java.util.List.of("MEMBER_KEY_NOT_UNIQUE_ACROSS_OWNERS", "MEMBER_KEY_REQUIRED",
                "MEMBER_KEY_NOT_UNIQUE", "QUANTUM_REMOVE_NONZERO", "MEMBER_WRITE_FAILED")) {
            assertRejection(code, new com.servpp.service.repository.MemberRejection(code, "private detail"));
        }
        assertRejection("LIMIT_EXCEEDED", new com.servpp.calc.CalcRejection("LIMIT_EXCEEDED"));
        assertRejection("SERIAL_EXHAUSTED", new com.servpp.service.transaction.BusinessTransactionRejection(
                "SERIAL_EXHAUSTED", new IllegalStateException("private detail")));
    }

    private void assertRejection(String code, RuntimeException failure) throws Exception {
        serviceFailure = new RuntimeException("wrapper", failure);
        for (String path : new String[] { "/api/probe", "/probe" }) {
            var response = send(path);
            assertEquals(response.body(), 400, response.statusCode());
            assertNull(response.headers().firstValue("Retry-After").orElse(null));
            JsonNode body = new ObjectMapper().readTree(response.body());
            assertEquals(response.body(), code, body.path(path.startsWith("/api/") ? "error" : "code").asText());
            assertFalse(response.body(), response.body().contains("private"));
        }
    }

    private HttpResponse<String> rest(String body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/probe"))
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Guards: the REST (payload) route already answers 400 problem+json and never reaches the classifier. */
    @Test public void theRestRouteAnswers400ForAnUnknownEnumCodeAndForBadJson() throws Exception {
        for (String body : new String[] { "{\"kind\":\"NOPE\"}", "{\"kind\":" }) {
            var response = rest(body);
            assertEquals(response.body(), 400, response.statusCode());
            assertEquals("MALFORMED_REQUEST", new ObjectMapper().readTree(response.body()).get("code").asText());
            assertNull(response.headers().firstValue("Retry-After").orElse(null));
        }
        assertEquals(0, serviceCalls);
    }

    /**
     * The REST (payload) route answers an infrastructure failure and an unknown outcome as the envelope route does:
     * 503 with Retry-After, as problem+json with the code and the retry advice. The detail is the simple class name of
     * the failure's root cause, never its message (a driver message names hosts, URLs and SQL text).
     */
    private JsonNode assertRestUnavailable(RuntimeException failure, String code) throws Exception {
        serviceFailure = failure;
        var response = rest("{\"kind\":\"a\"}");
        assertEquals(response.body(), 503, response.statusCode());
        assertEquals("1", response.headers().firstValue("Retry-After").orElse(null));
        assertEquals("application/problem+json", response.headers().firstValue("Content-Type").orElse(""));
        JsonNode body = new ObjectMapper().readTree(response.body());
        assertEquals(response.body(), code, body.get("code").asText());
        assertEquals(response.body(), 503, body.get("status").asInt());
        assertEquals(response.body(), "Service unavailable", body.get("title").asText());
        assertEquals(response.body(), "same-request-key", body.get("retry").asText());
        assertEquals(response.body(), "/probe", body.get("instance").asText());
        Throwable root = failure;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        assertEquals(response.body(), root.getClass().getSimpleName(), body.get("detail").asText());
        assertEquals(1, serviceCalls);
        return body;
    }

    @Test public void theRestRouteDistinguishesAnUnusableResultFromTransportFailure() throws Exception {
        var io = new IOException("bad reply");
        serviceFailure = new IllegalStateException("REMOTE_DOMAIN_RESULT_UNUSABLE: x", io);
        assertInternalError("/probe", send("/probe"));
        com.servpp.service.transaction.TransactionOutcomes.record(serviceFailure,
                com.servpp.service.transaction.TransactionOutcomes.Outcome.UNKNOWN);
        serviceCalls = 0;
        assertRestUnavailable(serviceFailure, "SPP_OUTCOME_UNKNOWN");
        serviceCalls = 0;
        assertRestUnavailable(new IllegalStateException("transport", io), "SPP_INFRA_UNAVAILABLE");
    }

    @Test public void theRestRouteAnswersAnInfrastructureFailure503() throws Exception {
        var body = assertRestUnavailable(new IllegalStateException("x",
                new java.sql.SQLException("Connection to db.internal:5432 refused, url jdbc:postgresql://db.internal/shop", "08001")),
                "SPP_INFRA_UNAVAILABLE");
        assertFalse(body.toString(), body.toString().contains("db.internal"));
    }

    @Test public void theRestRouteAnswersARecordedUnknownOutcome503() throws Exception {
        var unknown = new IllegalStateException("QService push I/O failed at http://gateway.internal:7070",
                new java.net.SocketTimeoutException("read"));
        com.servpp.service.transaction.TransactionOutcomes.record(unknown, com.servpp.service.transaction.TransactionOutcomes.Outcome.UNKNOWN);
        var body = assertRestUnavailable(unknown, "SPP_OUTCOME_UNKNOWN");
        assertFalse(body.toString(), body.toString().contains("gateway.internal"));
    }

    /**
     * A path through an unset participant is an ordinary rejection of the request: 400 PARTICIPANT_MISSING on the envelope
     * route, problem+json with the status of its code on the REST route. The failure classification comes first, so a
     * rejection recorded as an unknown outcome still asks for a retry with the same key (503), and an unusable remote
     * result stays an internal failure (500).
     */
    @Test public void aMissingParticipantIsA400OnBothRoutes() throws Exception {
        serviceFailure = new ParticipantRejection();
        var envelope = post("{\"kind\":\"a\"}");
        assertEquals(envelope.body(), 400, envelope.statusCode());
        assertEquals("PARTICIPANT_MISSING", new ObjectMapper().readTree(envelope.body()).get("error").asText());
        assertNull(envelope.headers().firstValue("Retry-After").orElse(null));
        var rest = rest("{\"kind\":\"a\"}");
        assertEquals(rest.body(), 400, rest.statusCode());
        assertEquals("application/problem+json", rest.headers().firstValue("Content-Type").orElse(""));
        assertEquals("PARTICIPANT_MISSING", new ObjectMapper().readTree(rest.body()).get("code").asText());
        assertNull(rest.headers().firstValue("Retry-After").orElse(null));
    }

    @Test public void aMissingParticipantRecordedUnknownAnswers503OnBothRoutes() throws Exception {
        var unknown = new ParticipantRejection();
        com.servpp.service.transaction.TransactionOutcomes.record(unknown, com.servpp.service.transaction.TransactionOutcomes.Outcome.UNKNOWN);
        assertOutcomeUnknown(unknown);
        serviceCalls = 0;
        assertRestUnavailable(unknown, "SPP_OUTCOME_UNKNOWN");
    }

    @Test public void aMissingParticipantInAnUnusableRemoteResultStaysInternalOnBothRoutes() throws Exception {
        var unusable = new IllegalStateException("REMOTE_DOMAIN_RESULT_UNUSABLE: x", new ParticipantRejection());
        assertInternalNotRetryable(unusable);
        serviceCalls = 0;
        assertInternalError("/probe", send("/probe"));
    }

    @Test public void aRequestRejectionPrecedesAStoredCycleOnBothRoutes() throws Exception {
        var cycle = new IllegalStateException(com.servpp.service.ngr.ModelFacts.REFERENCE_CYCLE);
        assertRejection("PERSISTENCE_VERSION_CONFLICT", new IllegalStateException("PERSISTENCE_VERSION_CONFLICT", cycle));
    }

    @Test public void aStoredCycleDoesNotHideAnInfrastructureFailureOnEitherRoute() throws Exception {
        var cycle = new IllegalStateException(com.servpp.service.ngr.ModelFacts.REFERENCE_CYCLE);
        serviceFailure = new IllegalStateException("rollback", new IOException("connection lost", cycle));
        var envelope = send("/api/probe");
        assertEquals(envelope.body(), 503, envelope.statusCode());
        assertEquals("1", envelope.headers().firstValue("Retry-After").orElse(null));
        assertEquals("SPP_INFRA_UNAVAILABLE", new ObjectMapper().readTree(envelope.body()).path("error").asText());
        serviceCalls = 0;
        assertRestUnavailable(serviceFailure, "SPP_INFRA_UNAVAILABLE");
    }

    @Test public void aStoredCycleKeepsItsCodeUnlessTheOutcomeIsUnknown() throws Exception {
        String code = com.servpp.service.ngr.ModelFacts.REFERENCE_CYCLE;
        var cycle = new IllegalStateException(code);
        serviceFailure = new RuntimeException("wrapper", cycle);
        for (String path : new String[] { "/api/probe", "/probe" }) {
            var response = send(path);
            assertEquals(response.body(), 500, response.statusCode());
            assertEquals(code, new ObjectMapper().readTree(response.body()).path(path.startsWith("/api/") ? "error" : "code").asText());
        }
        com.servpp.service.transaction.TransactionOutcomes.record(cycle, com.servpp.service.transaction.TransactionOutcomes.Outcome.UNKNOWN);
        serviceCalls = 0;
        assertOutcomeUnknown(serviceFailure);
        serviceCalls = 0;
        assertRestUnavailable(serviceFailure, "SPP_OUTCOME_UNKNOWN");
    }

    /**
     * An Error from the service (a class that failed to initialise, an assertion) is answered 500 INTERNAL_ERROR on
     * both routes, without its message, and the exchange is closed: the request never hangs.
     */
    @Test public void anErrorFromTheServiceIsAnsweredOnBothRoutes() throws Exception {
        for (Error error : new Error[] { new java.util.ServiceConfigurationError("provider at /opt/secret failed"),
                new AssertionError("internal state at db.internal") }) {
            serviceError = error;
            for (String path : new String[] { "/api/probe", "/probe" }) {
                var response = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path))
                        .timeout(java.time.Duration.ofSeconds(10)).POST(HttpRequest.BodyPublishers.ofString("{\"kind\":\"a\"}")).build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(path + " " + response.body(), 500, response.statusCode());
                assertNull(response.headers().firstValue("Retry-After").orElse(null));
                JsonNode body = new ObjectMapper().readTree(response.body());
                assertEquals(response.body(), "INTERNAL_ERROR", body.path("error").asText());
                assertFalse(response.body(), response.body().contains("secret") || response.body().contains("db.internal"));
            }
        }
    }

    /**
     * An Error the transaction layer marked UNKNOWN (the outcome of the transaction is not known) answers like a
     * RuntimeException marked UNKNOWN: 503 SPP_OUTCOME_UNKNOWN with the retry advice, on both routes.
     */
    @Test public void anErrorMarkedUnknownIsAnswered503OutcomeUnknownOnBothRoutes() throws Exception {
        var unknown = new AssertionError("commit state at db.internal");
        com.servpp.service.transaction.TransactionOutcomes.record(unknown, com.servpp.service.transaction.TransactionOutcomes.Outcome.UNKNOWN);
        serviceError = unknown;
        var envelope = send("/api/probe");
        assertEquals(envelope.body(), 503, envelope.statusCode());
        assertEquals("1", envelope.headers().firstValue("Retry-After").orElse(null));
        JsonNode json = new ObjectMapper().readTree(envelope.body());
        assertEquals("SPP_OUTCOME_UNKNOWN", json.get("error").asText());
        assertEquals("same-request-key", json.get("retry").asText());
        assertEquals(envelope.body(), "AssertionError", json.get("detail").asText());
        assertFalse(envelope.body(), envelope.body().contains("db.internal"));
        var rest = send("/probe");
        assertEquals(rest.body(), 503, rest.statusCode());
        assertEquals("1", rest.headers().firstValue("Retry-After").orElse(null));
        assertEquals("application/problem+json", rest.headers().firstValue("Content-Type").orElse(""));
        JsonNode problem = new ObjectMapper().readTree(rest.body());
        assertEquals("SPP_OUTCOME_UNKNOWN", problem.get("code").asText());
        assertEquals("same-request-key", problem.get("retry").asText());
        assertEquals("AssertionError", problem.get("detail").asText());
        assertFalse(rest.body(), rest.body().contains("db.internal"));
    }

    /**
     * Classifying the Error reads the messages along its cause chain; when that itself fails (a message that throws)
     * the answer is still the plain 500, promptly, and the exchange is closed: the request never hangs.
     */
    @Test public void anErrorThatCannotBeClassifiedIsStillAnswered500OnBothRoutes() throws Exception {
        serviceError = new ExceptionInInitializerError(new Unreadable());
        for (String path : new String[] { "/api/probe", "/probe" }) {
            long start = System.nanoTime();
            assertInternalError(path, send(path));
            assertTrue(path + " answered promptly", System.nanoTime() - start < 5_000_000_000L);
        }
    }

    /** A failure whose message itself fails: the Error comes from inside the failure answer, not from the service. */
    private static final class Unreadable extends IllegalStateException {
        @Override public String getMessage() { throw new AssertionError("message at db.internal"); }
    }

    /** A reply that cannot be written: serializing it fails after the service ran (Jackson reports it as a JSON error). */
    public static final class Unwritable {
        @com.fasterxml.jackson.annotation.JsonValue public String value() { throw new AssertionError("reply at /opt/secret"); }
    }

    private HttpResponse<String> send(String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path))
                .timeout(java.time.Duration.ofSeconds(10)).POST(HttpRequest.BodyPublishers.ofString("{\"kind\":\"a\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static void assertInternalError(String path, HttpResponse<String> response) throws Exception {
        assertEquals(path + " " + response.body(), 500, response.statusCode());
        assertNull(response.headers().firstValue("Retry-After").orElse(null));
        JsonNode body = new ObjectMapper().readTree(response.body());
        assertEquals(response.body(), "INTERNAL_ERROR", body.path("error").asText());
        assertEquals(response.body(), 1, body.size());
        assertFalse(response.body(), response.body().contains("secret") || response.body().contains("db.internal"));
    }

    /**
     * A failure outside the service call is answered too: an Error while answering a failure (both routes) or while
     * binding a REST request, and a REST reply that cannot be written. Each is 500 INTERNAL_ERROR without its message
     * and the request never hangs.
     */
    @Test public void anErrorAnywhereInTheRequestIsAnswered() throws Exception {
        serviceFailure = new Unreadable();
        for (String path : new String[] { "/api/probe", "/probe" }) assertInternalError(path, send(path));
        serviceFailure = null;
        var catalog = new com.servpp.service.interfaces.InterfaceCatalog(java.util.List.of(), Map.of(), null);
        var route = new HttpRouteServer.Route(Request.class, new Probe() {
            @Override public Object execute(Object... role) { return "ok"; }
        }, null);
        server.registerPayload(new HttpPayloadRoute("POST", "/bound", route, catalog,
                (json, path, query, body) -> { throw new java.util.ServiceConfigurationError("binder at /opt/secret"); }, null));
        server.registerPayload(new HttpPayloadRoute("POST", "/written", route, catalog, null,
                (request, language) -> new Unwritable()));
        for (String path : new String[] { "/bound", "/written" }) assertInternalError(path, send(path));
    }

    @Test public void aBugInThePayloadBinderIsAnInternalFailure() throws Exception {
        var catalog = new com.servpp.service.interfaces.InterfaceCatalog(java.util.List.of(), Map.of(), null);
        server.registerPayload(new HttpPayloadRoute("POST", "/binding", null, catalog,
                (json, path, query, body) -> { throw new IllegalStateException("private binding failure"); }, null));
        assertInternalError("/binding", send("/binding"));
    }

    @Test public void theRestRouteKeeps500ForAnyOtherFailure() throws Exception {
        for (RuntimeException failure : new RuntimeException[] { new IllegalStateException("SOME_CODE"),
                new IllegalStateException("x", new java.sql.SQLException("duplicate key", "23505")),
                new IllegalStateException("Cannot read X", new JsonParseException(null, "bad stored json")) }) {
            serviceFailure = failure;
            var response = rest("{\"kind\":\"a\"}");
            assertEquals(response.body(), 500, response.statusCode());
            assertNull(response.headers().firstValue("Retry-After").orElse(null));
            JsonNode body = new ObjectMapper().readTree(response.body());
            assertEquals(response.body(), "INTERNAL_ERROR", body.path("error").asText());
            assertEquals(1, body.size());
        }
    }

    /**
     * A DateTime text that is not a UTC instant is refused while decoding, before the service runs, in the shape the
     * entry gives every undecodable body: /api answers 400 {"error": code, "detail": reason} like MALFORMED_REQUEST,
     * the REST route answers problem+json with the status its catalog gives the code (400 here: no declared status, no
     * fallback), like a business rejection on that route.
     */
    @Test public void anInvalidDateTimeIsRefusedInTheShapeOfEachEntry() throws Exception {
        for (String[] item : new String[][] { { "{\"at\":\"2026-12-10T10:00:00+08:00\"}", "SPP_DATETIME_INVALID" },
                { "{\"at\":1796292000000}", "SPP_DATETIME_INVALID" }, { "{\"at\":\"0000-12-31T23:59:59Z\"}", "SPP_DATE_RANGE" } }) {
            var envelope = post(item[0]);
            assertEquals(envelope.body(), 400, envelope.statusCode());
            JsonNode json = new ObjectMapper().readTree(envelope.body());
            assertEquals(envelope.body(), item[1], json.get("error").asText());
            assertNotNull(json.get("detail"));
            assertEquals(envelope.body(), 2, json.size());
            var problem = rest(item[0]);
            assertEquals(problem.body(), 400, problem.statusCode());
            assertEquals("application/problem+json", problem.headers().firstValue("Content-Type").orElse(""));
            JsonNode body = new ObjectMapper().readTree(problem.body());
            assertEquals(problem.body(), item[1], body.get("code").asText());
            assertEquals(problem.body(), "Business rejection", body.get("title").asText());
            assertEquals(problem.body(), 400, body.get("status").asInt());
        }
        assertEquals("the service never ran", 0, serviceCalls);
        assertEquals(200, post("{\"at\":\"2026-12-10T10:00:00Z\"}").statusCode());
    }
    /** A server whose application mapper carries Jackson's lenient java.time module, as the generated application's does. */
    private HttpRouteServer lenientServer(Probe probe, ObjectMapper application, HttpPayloadRoute.Request bind) throws Exception {
        var lenient = new HttpRouteServer(Map.of("probe", new HttpRouteServer.Route(Request.class, probe, null)), application,
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        lenient.registerPayload(new HttpPayloadRoute("POST", "/probe", new HttpRouteServer.Route(Request.class, probe, null),
                new com.servpp.service.interfaces.InterfaceCatalog(java.util.List.of(), Map.of(), null), bind, null));
        lenient.start();
        lenient.markReady();
        return lenient;
    }

    private HttpResponse<String> postTo(HttpRouteServer target, String path, String body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + target.port() + path))
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    /**
     * A Date in a request body is a real calendar day written YYYY-MM-DD; a bad day, a short form, a time, a sign, a
     * number, an array and an empty text are refused while decoding, before the service runs, in the shape the entry
     * gives a bad DateTime: /api answers 400 {"error": SPP_DATE_INVALID, "detail": reason}; the REST route answers
     * problem+json with the status its catalog gives the code (400 here). null and a missing Date are accepted.
     */
    @Test public void anInvalidDateIsRefusedInTheShapeOfEachEntry() throws Exception {
        Probe probe = new Probe() {
            @Override public Object execute(Object... role) { serviceCalls++; return "ok"; }
        };
        var lenient = lenientServer(probe, new ObjectMapper().findAndRegisterModules(), null);
        try {
            for (String day : new String[] { "\"2026-02-30\"", "\"2026-2-3\"", "\"2026-12-10T00:00:00Z\"", "20261210", "[2026,12,10]",
                    "\"\"", "\"+2026-12-10\"", "\"2026-12-10 \"", "\"2026-02-29\"" }) {
                var envelope = postTo(lenient, "/api/probe", "{\"day\":" + day + "}");
                assertEquals(day + " " + envelope.body(), 400, envelope.statusCode());
                JsonNode json = new ObjectMapper().readTree(envelope.body());
                assertEquals(envelope.body(), "SPP_DATE_INVALID", json.get("error").asText());
                assertNotNull(json.get("detail"));
                assertEquals(envelope.body(), 2, json.size());
                var problem = postTo(lenient, "/probe", "{\"day\":" + day + "}");
                assertEquals(day + " " + problem.body(), 400, problem.statusCode());
                assertEquals("application/problem+json", problem.headers().firstValue("Content-Type").orElse(""));
                JsonNode body = new ObjectMapper().readTree(problem.body());
                assertEquals(problem.body(), "SPP_DATE_INVALID", body.get("code").asText());
                assertEquals(problem.body(), "Business rejection", body.get("title").asText());
                assertEquals(problem.body(), 400, body.get("status").asInt());
            }
            assertEquals("the service never ran", 0, serviceCalls);
            for (String day : new String[] { "\"2026-12-10\"", "\"2024-02-29\"", "\"0000-02-29\"", "null" })
                assertEquals(day, 200, postTo(lenient, "/api/probe", "{\"day\":" + day + "}").statusCode());
            assertEquals(200, postTo(lenient, "/api/probe", "{}").statusCode());
        } finally {
            lenient.close();
        }
    }

    /**
     * The strict Date reader belongs to the request-side mappers of the server (a copy), not to the mapper the
     * application passes in: that one also reads the runtime's stored facts, and a Date stored by Jackson's default
     * java.time module as [year, month, day] is still read through it.
     */
    @Test public void theApplicationMapperKeepsReadingLegacyDates() throws Exception {
        var application = new ObjectMapper().findAndRegisterModules();
        Probe probe = new Probe() {
            @Override public Object execute(Object... role) { serviceCalls++; return "ok"; }
        };
        var lenient = lenientServer(probe, application, (json, path, query, body) -> new Request());
        try {
            assertEquals(java.time.LocalDate.of(2026, 12, 10), application.readValue("[2026,12,10]", java.time.LocalDate.class));
            assertEquals(java.time.LocalDate.of(2026, 12, 10), application.readValue("\"2026-12-10\"", java.time.LocalDate.class));
        } finally {
            lenient.close();
        }
    }

    /** The binding of an APP payload route reads a Date from the query or the body with the route's mapper: strict as well. */
    @Test public void aPayloadRouteReadsADateStrictly() throws Exception {
        Probe probe = new Probe() {
            @Override public Object execute(Object... role) { serviceCalls++; return "ok"; }
        };
        HttpPayloadRoute.Request bind = (json, path, query, body) -> {
            var request = new Request();
            var fromQuery = query.get("day");
            if (fromQuery != null)
                request.day = json.readValue(json.getNodeFactory().textNode(fromQuery).traverse(json), java.time.LocalDate.class);
            var fromBody = body == null ? null : body.at("/day");
            if (fromBody != null && !fromBody.isMissingNode() && !fromBody.isNull())
                request.day = json.readValue(fromBody.traverse(json), java.time.LocalDate.class);
            return request;
        };
        var lenient = lenientServer(probe, new ObjectMapper().findAndRegisterModules(), bind);
        try {
            for (String[] item : new String[][] { { "?day=2026-02-30", "{}" }, { "?day=2026-2-3", "{}" }, { "?day=20261210", "{}" },
                    { "", "{\"day\":\"2026-12-10T00:00:00Z\"}" }, { "", "{\"day\":20261210}" }, { "", "{\"day\":[2026,12,10]}" } }) {
                var problem = postTo(lenient, "/probe" + item[0], item[1]);
                assertEquals(item[0] + item[1] + " " + problem.body(), 400, problem.statusCode());
                assertEquals("application/problem+json", problem.headers().firstValue("Content-Type").orElse(""));
                JsonNode body = new ObjectMapper().readTree(problem.body());
                assertEquals(problem.body(), "SPP_DATE_INVALID", body.get("code").asText());
                assertEquals(problem.body(), 400, body.get("status").asInt());
            }
            assertEquals("the service never ran", 0, serviceCalls);
            assertEquals(200, postTo(lenient, "/probe?day=2026-12-10", "{}").statusCode());
            assertEquals(200, postTo(lenient, "/probe", "{\"day\":\"2024-02-29\"}").statusCode());
        } finally {
            lenient.close();
        }
    }

    /**
     * The generated binding and reply of an APP payload route (CrewInterface-style): a DateTime from the query or the
     * body is read as {@code Instant.class} by the route's mapper, and the reply projects the Instant itself. Both go
     * through the strict DateTime rules even when the application mapper carries Jackson's lenient java.time module:
     * an offset, a number or more than three fraction digits is refused with SPP_DATETIME_INVALID (problem+json, the
     * catalog status: 400 here), and the reply text is always YYYY-MM-DDTHH:MM:SS.SSSZ.
     */
    @Test public void aPayloadRouteReadsAndRepliesDateTimeStrictly() throws Exception {
        Probe probe = new Probe() {
            @Override public Object execute(Object... role) { serviceCalls++; return "ok"; }
        };
        HttpPayloadRoute.Request bind = (json, path, query, body) -> {
            var request = new Request();
            var fromQuery = query.get("at");
            if (fromQuery != null)
                request.at = json.readValue(json.getNodeFactory().textNode(fromQuery).traverse(json), java.time.Instant.class);
            var fromBody = body == null ? null : body.at("/at");
            if (fromBody != null && !fromBody.isMissingNode() && !fromBody.isNull())
                request.at = json.readValue(fromBody.traverse(json), java.time.Instant.class);
            return request;
        };
        HttpPayloadRoute.Reply reply = (request, language) -> {
            var out = com.servpp.service.interfaces.ReplyRendering.payload();
            com.servpp.service.interfaces.ReplyRendering.project(out, "at", ((Request) request).at);
            return out;
        };
        var lenient = new HttpRouteServer(Map.of(), new ObjectMapper().findAndRegisterModules(),
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        lenient.registerPayload(new HttpPayloadRoute("POST", "/stamp", new HttpRouteServer.Route(Request.class, probe, null),
                new com.servpp.service.interfaces.InterfaceCatalog(java.util.List.of(), Map.of(), null), bind, reply));
        lenient.start();
        lenient.markReady();
        try {
            java.util.function.BiFunction<String, String, HttpResponse<String>> send = (query, body) -> {
                try {
                    return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + lenient.port() + "/stamp" + query))
                            .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
                } catch (Exception e) { throw new IllegalStateException(e); }
            };
            for (String[] item : new String[][] { { "?at=2026-12-10T18:00:00%2B08:00", "" }, { "?at=5", "" },
                    { "?at=2026-12-10T10:00:00.123456789Z", "" }, { "", "{\"at\":\"2026-12-10T10:00:00+08:00\"}" },
                    { "", "{\"at\":5}" } }) {
                var problem = send.apply(item[0], item[1]);
                assertEquals(item[0] + item[1] + " " + problem.body(), 400, problem.statusCode());
                assertEquals("application/problem+json", problem.headers().firstValue("Content-Type").orElse(""));
                JsonNode body = new ObjectMapper().readTree(problem.body());
                assertEquals(problem.body(), "SPP_DATETIME_INVALID", body.get("code").asText());
                assertEquals(problem.body(), 400, body.get("status").asInt());
            }
            assertEquals("the service never ran", 0, serviceCalls);
            for (String[] item : new String[][] { { "?at=2026-12-10T10:00:00Z", "" }, { "", "{\"at\":\"2026-12-10T10:00:00Z\"}" } }) {
                var accepted = send.apply(item[0], item[1]);
                assertEquals(accepted.body(), 200, accepted.statusCode());
                assertEquals("{\"at\":\"2026-12-10T10:00:00.000Z\"}", accepted.body());
            }
        } finally {
            lenient.close();
        }
    }
}
