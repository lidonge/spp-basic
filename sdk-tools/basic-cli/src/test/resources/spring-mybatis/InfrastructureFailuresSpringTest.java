package com.servpp.generated.limits;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.generated.BusinessException;
import com.servpp.generated.InfrastructureFailures;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Infrastructure failures and unknown outcomes on a Community Spring application, through the real MVC stack with the
 * application's own BusinessErrorAdvice and controller handlers. The shared failures (failure-vectors.ser) and what
 * the native target answers for each (failure-vectors.properties, measured by running FailureClassification) come
 * from the generator's test; a probe controller throws them on a REST path (/probe) and on an envelope path
 * (/api/probe).
 */
@SpringBootTest(properties = "spp.web.envelope-enabled=true")
@AutoConfigureMockMvc
@Import(InfrastructureFailuresSpringTest.Probes.class)
class InfrastructureFailuresSpringTest {
    static volatile Throwable thrown;
    static final AtomicBoolean COMMIT_FAULT = new AtomicBoolean();
    static final String ABORT_BODY = "X-Test-Abort-Body";
    static final String CLAIMED = "CLAIMED_BY_THE_HIGHEST_RESOLVER";

    @Autowired MockMvc http;
    @Autowired InfrastructureFailures resolver;
    @Autowired DataSource dataSource;
    private final ObjectMapper json = new ObjectMapper();
    private int serial;

    @RestController
    static class ProbeController {
        @PostMapping({"/probe", "/api/probe", "/rapid/probe"})
        public String fail() throws Throwable {
            throw thrown;
        }
    }

    @TestConfiguration
    static class Probes {
        @Bean ProbeController probeController() { return new ProbeController(); }

        /** A resolver an edition would register at the highest order: it must be asked before the Community one. */
        @Bean HandlerExceptionResolver highestResolver() {
            class Highest implements HandlerExceptionResolver, Ordered {
                @Override public int getOrder() { return Ordered.HIGHEST_PRECEDENCE; }
                @Override public ModelAndView resolveException(HttpServletRequest request, HttpServletResponse response,
                                                               Object handler, Exception failure) {
                    if (!CLAIMED.equals(failure.getMessage())) return null;
                    response.setStatus(418);
                    return new ModelAndView();
                }
            }
            return new Highest();
        }

        /** The client aborts its upload: reading the body fails with an IOException. */
        @Bean OncePerRequestFilter abortingBody() {
            return new OncePerRequestFilter() {
                @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                                          FilterChain chain) throws jakarta.servlet.ServletException, IOException {
                    if (request.getHeader(ABORT_BODY) == null) { chain.doFilter(request, response); return; }
                    chain.doFilter(new HttpServletRequestWrapper(request) {
                        @Override public ServletInputStream getInputStream() {
                            return new ServletInputStream() {
                                @Override public int read() throws IOException { throw new IOException("client aborted the upload"); }
                                @Override public boolean isFinished() { return false; }
                                @Override public boolean isReady() { return true; }
                                @Override public void setReadListener(ReadListener listener) { }
                            };
                        }
                    }, response);
                }
            };
        }

        /** The JDBC commit fails once when armed, as a connection lost during the commit call. */
        @Bean static BeanPostProcessor commitFaults() {
            return new BeanPostProcessor() {
                @Override public Object postProcessAfterInitialization(Object bean, String name) {
                    if (!(bean instanceof DataSource source)) return bean;
                    return Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[] {DataSource.class},
                            (proxy, method, arguments) -> {
                                Object value = invoke(source, method, arguments);
                                if (!(value instanceof Connection connection)) return value;
                                return Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                                        (p, m, a) -> {
                                            if (m.getName().equals("commit") && COMMIT_FAULT.compareAndSet(true, false))
                                                throw new SQLException("I/O error on commit to db.internal:5432", "08006");
                                            return invoke(connection, m, a);
                                        });
                            });
                }
            };
        }

        private static Object invoke(Object target, java.lang.reflect.Method method, Object[] arguments) throws Throwable {
            try {
                return method.invoke(target, arguments);
            } catch (InvocationTargetException failure) {
                throw failure.getCause();
            }
        }
    }

    @AfterEach void reset() {
        COMMIT_FAULT.set(false);
        thrown = null;
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    record Answer(MockHttpServletResponse response, Throwable passedOn) { }

    private Answer probe(String path, Throwable failure) throws Exception {
        thrown = failure;
        try {
            return new Answer(http.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn().getResponse(), null);
        } catch (Exception escaped) {
            // Nothing answered it: the servlet rethrows an IOException or a ServletException as is, wraps the rest.
            return new Answer(null, escaped instanceof jakarta.servlet.ServletException && escaped != failure ? escaped.getCause() : escaped);
        }
    }

    private static Set<String> classNames(Throwable failure) {
        var names = new java.util.HashSet<String>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable at = failure; at != null && seen.add(at); at = at.getCause()) names.add(at.getClass().getSimpleName());
        return names;
    }

    /** A 503 in the shape of the route; the detail is one of the class names of the chain, never a message. */
    private JsonNode assertUnavailable(String path, Throwable failure, String code) throws Exception {
        var answer = probe(path, failure);
        assertNull(answer.passedOn(), () -> path + " " + failure + " was not answered");
        return assertUnavailable(answer.response(), path, failure, code);
    }

    private JsonNode assertUnavailable(MockHttpServletResponse response, String path, Throwable failure, String code)
            throws Exception {
        String text = response.getContentAsString();
        assertEquals(503, response.getStatus(), path + " " + failure + " " + text);
        assertEquals("1", response.getHeader("Retry-After"), text);
        JsonNode body = json.readTree(text);
        assertEquals("same-request-key", body.path("retry").asText(), text);
        assertTrue(classNames(failure).contains(body.path("detail").asText()), () -> "detail of " + text);
        if (path.startsWith("/api/")) {
            assertEquals(code, body.path("error").asText(), text);
            assertEquals(3, body.size(), text);
            assertTrue(String.valueOf(response.getContentType()).startsWith("application/json"), text);
        } else {
            assertEquals(code, body.path("code").asText(), text);
            assertEquals(503, body.path("status").asInt(), text);
            assertEquals("Service unavailable", body.path("title").asText(), text);
            assertEquals(path, body.path("instance").asText(), text);
            assertEquals(7, body.size(), text);
            assertTrue(String.valueOf(response.getContentType()).startsWith("application/problem+json"), text);
        }
        return body;
    }

    private void assertInternal(String path, Throwable failure) throws Exception {
        var response = probe(path, failure).response();
        assertTrue(response != null, () -> "Unhandled failure on " + path + ": " + failure);
        assertEquals(500, response.getStatus(), path);
        assertNull(response.getHeader("Retry-After"));
        assertEquals(Map.of("error", "INTERNAL_ERROR"), json.readValue(response.getContentAsString(), Map.class));
    }

    private void expect(String kind, Throwable failure) throws Exception {
        // "/rapid/probe" is a REST route whose path contains "api": only a leading /api/ selects the envelope
        for (String path : List.of("/probe", "/api/probe", "/rapid/probe")) {
            switch (kind) {
                case "UNKNOWN" -> assertUnavailable(path, failure, "SPP_OUTCOME_UNKNOWN");
                case "INFRA" -> assertUnavailable(path, failure, "SPP_INFRA_UNAVAILABLE");
                case "NONE" -> assertInternal(path, failure);
                default -> throw new AssertionError(kind);
            }
        }
    }

    // ---- the shared failures ------------------------------------------------------------------------------------

    @Test
    @SuppressWarnings("unchecked")
    void everySharedFailureAnswersAsTheNativeTarget() throws Exception {
        Map<String, Throwable> vectors;
        try (var in = new ObjectInputStream(getClass().getResourceAsStream("/failure-vectors.ser"))) {
            vectors = (Map<String, Throwable>) in.readObject();
        }
        var expected = new Properties();
        try (var in = getClass().getResourceAsStream("/failure-vectors.properties")) { expected.load(in); }
        assertEquals(expected.stringPropertyNames(), vectors.keySet());
        assertTrue(vectors.size() >= 15, "shared failures: " + vectors.size());
        var kinds = new java.util.TreeSet<String>();
        for (var vector : vectors.entrySet()) {
            String kind = expected.getProperty(vector.getKey());
            kinds.add(kind);
            try {
                expect(kind, vector.getValue());
            } catch (AssertionError failure) {
                throw new AssertionError(vector.getKey() + " (native " + kind + "): " + failure.getMessage(), failure);
            }
        }
        assertEquals(Set.of("INFRA", "NONE"), kinds);
    }

    // ---- Spring's own failures ----------------------------------------------------------------------------------

    /** The JDBC transaction manager throws TransactionSystemException when the commit or the rollback call fails. */
    @Test
    void anUnconfirmedCommitOrRollbackIsAnUnknownOutcome() throws Exception {
        var commit = new org.springframework.transaction.TransactionSystemException("Could not commit JDBC transaction",
                new SQLException("I/O error", "08006"));
        expect("UNKNOWN", commit);
        expect("UNKNOWN", new IllegalStateException("x", commit));
        var rollback = new org.springframework.transaction.TransactionSystemException("Could not roll back JDBC transaction",
                new SQLException("I/O error", "08006"));
        rollback.initApplicationException(new SQLException("terminating connection", "57P01"));
        expect("UNKNOWN", rollback);
    }

    @Test
    void springConnectionAndTimeoutFailuresWithoutADriverException() throws Exception {
        expect("INFRA", new org.springframework.dao.DataAccessResourceFailureException("pool closed"));
        expect("INFRA", new org.springframework.transaction.CannotCreateTransactionException("no connection"));
        expect("INFRA", new org.springframework.dao.QueryTimeoutException("timed out"));
        // With a driver exception, its SQLState decides, as on the native target (H2: database closed, 90121).
        expect("NONE", new org.springframework.dao.DataAccessResourceFailureException("closed", new SQLException("closed", "90121")));
        expect("INFRA", new org.springframework.dao.CannotAcquireLockException("deadlock", new SQLException("deadlock", "40P01")));
    }

    /** Version conflicts, lock failures and constraint violations are not unavailability. */
    @Test
    void otherSpringDataFailuresAreInternal() throws Exception {
        expect("NONE", new org.springframework.dao.CannotAcquireLockException("lock"));
        expect("NONE", new org.springframework.dao.OptimisticLockingFailureException("version"));
        expect("NONE", new org.springframework.dao.TransientDataAccessResourceException("transient"));
        expect("NONE", new org.springframework.dao.DuplicateKeyException("dup", new SQLException("duplicate key", "23505")));
    }

    @Test
    void businessRejectionsKeepTheirAdviceWhateverTheirCauses() throws Exception {
        for (String path : List.of("/probe", "/api/probe")) {
            var conflict = new BusinessException("PERSISTENCE_VERSION_CONFLICT");
            conflict.initCause(new org.springframework.dao.CannotAcquireLockException("x", new SQLException("serialization", "40001")));
            var answer = probe(path, conflict);
            assertEquals(400, answer.response().getStatus(), path);
            assertEquals("PERSISTENCE_VERSION_CONFLICT", json.readTree(answer.response().getContentAsString()).path("error").asText());
            var down = new BusinessException("LIMIT_EXCEEDED");
            down.initCause(new SQLException("Connection refused", "08001"));
            assertEquals(400, probe(path, down).response().getStatus(), path);
        }
    }

    @Test
    void documentedRejectionsKeepTheirCodes() throws Exception {
        assertEquals(400, com.servpp.generated.RestProblems.status("PERSISTENCE_NOT_FOUND", 0));
        assertEquals(410, com.servpp.generated.RestProblems.status("PERSISTENCE_NOT_FOUND", 410));
        for (String path : List.of("/probe", "/api/probe")) {
            for (String code : List.of("PERSISTENCE_VERSION_CONFLICT", "PERSISTENCE_NOT_FOUND",
                    "LOCAL_COLLECTION_IDENTITY_DUPLICATE", "MEMBER_KEY_CHANGED", "MEMBER_OWNER_TOO_LONG",
                    "PARTICIPANT_APPEND_REQUIRES_VALUES", "PERSISTENCE_MISSING_KEY", "PERSISTENCE_MISSING_TARGET",
                    "PERSISTENCE_VERSION_REQUIRED", "QUERY_PARTICIPANT_INSTANCE_REQUIRED", "QUERY_PARTICIPANT_OWNER_REQUIRED",
                    "REPOSITORY_SCALAR_QUERY_AMBIGUOUS", "REQUEST_SERIAL_NUMBER_REQUIRED",
                    "QUANTUM_TRANSFER_INVALID_AMOUNT", "QUANTUM_AMOUNT_ARITHMETIC", "LIMIT_EXCEEDED")) {
                var response = probe(path, new BusinessException(code)).response();
                assertEquals(400, response.getStatus());
                assertEquals(code, json.readTree(response.getContentAsString()).path("error").asText());
            }
            for (String code : List.of("LOCAL_PROVIDER_COLLECTION_IDENTITY_DUPLICATE", "MEMBER_SHARED_WITHOUT_GLOBAL_KEY",
                    "MEMBER_TRANSACTION_REQUIRED", "PERSISTENCE_READ_REVISION_REQUIRED")) {
                assertInternal(path, new BusinessException(code));
                assertEquals(400, probe(path, BusinessException.checkRejection(code)).response().getStatus());
            }
            for (String code : List.of("LOCAL_COLLECTION_IDENTITY_DUPLICATE", "PARTICIPANT_APPEND_REQUIRES_VALUES")) {
                var response = probe(path, new IllegalStateException(code + ": private detail")).response();
                assertEquals(400, response.getStatus());
                assertEquals(Map.of("error", code), json.readValue(response.getContentAsString(), Map.class));
            }
            var completed = probe(path, new IllegalStateException("SPP_REQUEST_ALREADY_COMPLETED: private receipt")).response();
            assertTrue(completed != null);
            assertEquals(400, completed.getStatus());
            assertEquals(Map.of("error", "SPP_REQUEST_ALREADY_COMPLETED"), json.readValue(completed.getContentAsString(), Map.class));
            assertInternal(path, new IllegalStateException("SPP_REQUEST_ALREADY_COMPLETED_OTHER: private receipt"));
            assertInternal(path, new org.springframework.http.converter.HttpMessageNotWritableException("private data"));
        }
    }

    /** Spring MVC's own request failures keep their handlers, also with an IOException cause. */
    @Test
    void springMvcRequestFailuresAreNotAnswered() throws Exception {
        assertInternal("/probe", new ArithmeticException("private implementation detail"));
        // Spring answers these itself; whatever it answers, it is never the 503 of this resolver.
        for (String path : List.of("/probe", "/api/probe")) {
            for (Throwable failure : List.<Throwable>of(new jakarta.servlet.ServletException("x", new IOException("broken pipe")),
                    new org.springframework.web.context.request.async.AsyncRequestNotUsableException("client gone"))) {
                var answer = probe(path, failure);
                if (answer.response() == null) assertSame(failure, answer.passedOn(), path);
                else {
                    assertTrue(answer.response().getStatus() != 503, path + " " + failure);
                    assertNull(answer.response().getHeader("Retry-After"), path + " " + failure);
                }
            }
        }
        for (String path : List.of("/probe", "/api/probe")) {
            var unreadable = new org.springframework.http.converter.HttpMessageNotReadableException("I/O error while reading input message",
                    new IOException("client aborted"), new org.springframework.mock.http.MockHttpInputMessage(new byte[0]));
            assertEquals(400, probe(path, unreadable).response().getStatus(), path);
        }
    }

    @Test
    void aResolverAtTheHighestOrderIsAskedFirst() throws Exception {
        assertEquals(Ordered.HIGHEST_PRECEDENCE + 10, resolver.getOrder());
        var answer = probe("/probe", new IllegalStateException(CLAIMED, new SQLException("Connection refused", "08001")));
        assertEquals(418, answer.response().getStatus());
    }

    /** A real driver failure: the reply names no host, port, database, user or SQL text. */
    @Test
    void aDriverMessageNeverReachesTheReply() throws Exception {
        SQLException driver = assertThrows(SQLException.class,
                () -> java.sql.DriverManager.getConnection("jdbc:postgresql://127.0.0.1:1/secretdb?user=secretuser&connectTimeout=2"));
        assertTrue(driver.getMessage().contains("127.0.0.1"), driver.getMessage());
        var failures = List.<Throwable>of(
                new org.springframework.jdbc.CannotGetJdbcConnectionException("Failed to obtain JDBC Connection", driver),
                new org.springframework.jdbc.UncategorizedSQLException("INSERT INTO \"ROWS\" (secret_column)",
                        "INSERT INTO \"ROWS\" (secret_column) VALUES (?)", driver));
        for (Throwable failure : failures) {
            for (String path : List.of("/probe", "/api/probe")) {
                String text = assertUnavailable(path, failure, "SPP_INFRA_UNAVAILABLE").toString();
                for (String secret : List.of("127.0.0.1", "secretdb", "secretuser", "secret_column", "INSERT"))
                    assertFalse(text.contains(secret), text);
            }
        }
    }

    @Test
    void oneWarnLinePerAnsweredRequest() throws Exception {
        var logger = (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(InfrastructureFailures.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertUnavailable("/probe", new IllegalStateException("x", new SQLException("Connection to db.internal refused", "08001")),
                    "SPP_INFRA_UNAVAILABLE");
            assertEquals(1, appender.list.size(), "one line per answered request");
            var event = appender.list.get(0);
            assertEquals(Level.WARN, event.getLevel());
            assertTrue(event.getFormattedMessage().contains("SPP_INFRA_UNAVAILABLE"), event.getFormattedMessage());
            assertTrue(event.getFormattedMessage().contains("java.sql.SQLException"), event.getFormattedMessage());
            assertFalse(event.getFormattedMessage().contains("db.internal"), event.getFormattedMessage());
            assertNull(event.getThrowableProxy());
            assertInternal("/probe", new IllegalStateException("SOME_CODE"));
            assertEquals(2, appender.list.size());
            assertEquals(Level.ERROR, appender.list.get(1).getLevel());
            assertEquals("SOME_CODE", appender.list.get(1).getThrowableProxy().getMessage());
        } finally {
            logger.detachAppender(appender);
        }
    }

    // ---- the generated routes -----------------------------------------------------------------------------------

    private MockHttpServletResponse send(String path, String body) throws Exception {
        return http.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse();
    }

    @Test
    void generatedEnvelopeRejectionsKeepTheirCode() throws Exception {
        try (var stream = getClass().getResourceAsStream("/envelope-requests.json")) {
            var mismatches = new java.util.ArrayList<String>();
            for (var cell : json.readTree(stream)) {
                String path = cell.get(0).asText(), code = cell.get(2).asText();
                var reply = send(path, cell.get(1).toString());
                String body = reply.getContentAsString();
                System.out.println("MATRIX|spring|" + path + "|" + code + "|" + reply.getStatus() + "|" + body);
                if (reply.getStatus() != 400 || !code.equals(json.readTree(body).path("error").asText()))
                    mismatches.add(path + " " + cell.get(1) + " -> " + reply.getStatus() + " " + body);
            }
            assertEquals(List.of(), mismatches);
        }
    }

    @Test
    void requestDecimalsUseTheDeclaredType() throws Exception {
        try (var stream = getClass().getResourceAsStream("/decimal-requests.json");
             var connection = dataSource.getConnection();
             var statement = connection.prepareStatement("SELECT * FROM ROWS WHERE CODE = ?")) {
            var mismatches = new ArrayList<String>();
            for (var cell : json.readTree(stream)) {
                String path = cell.path(2).asText("/api/limits.open");
                var reply = send(path, cell.get(0).toString());
                String code = cell.get(0).findPath("code").asText();
                var expected = cell.get(1);
                var body = json.readTree(reply.getContentAsString());
                var echoed = cell.has(2) ? body : body.at("/participants/row");
                System.out.println("MATRIX|spring|decimal|" + code + "|" + reply.getStatus() + "|" + body);
                statement.setString(1, code);
                try (var row = statement.executeQuery()) {
                    if (expected.isTextual()) {
                        if (reply.getStatus() != 400 || !expected.equals(body.get(cell.has(2) ? "code" : "error")) || row.next())
                            mismatches.add(code + " rejected without a write");
                    } else if (reply.getStatus() != 200 || !row.next()) {
                        mismatches.add(code + " accepted and stored");
                    } else {
                        for (var field : expected.properties()) {
                            String name = field.getKey();
                            if (field.getValue().isArray()) {
                                assertEquals(field.getValue(), echoed.path(name), code);
                                continue;
                            }
                            var expectedValue = field.getValue();
                            String value = expectedValue.isObject() ? expectedValue.path("echo").asText() : expectedValue.asText(null);
                            String stored = expectedValue.isObject() ? expectedValue.path("stored").asText() : value;
                            if (!java.util.Objects.equals(value, echoed.path(name).asText(null))
                                    || !java.util.Objects.equals(stored, row.getString(name)))
                                mismatches.add(code + " " + name + " expected " + value);
                        }
                    }
                }
            }
            assertEquals(List.of(), mismatches);
        }
    }

    @Test
    void derivedRequestRecordsUseTheDeclaredType() throws Exception {
        var reply = send("/rows", "{\"row\":{\"code\":\"p7\",\"mode\":\"plain\",\"small\":12345.67}}");
        assertEquals(400, reply.getStatus());
        assertEquals("QUANTUM_AMOUNT_ARITHMETIC", json.readTree(reply.getContentAsString()).path("code").asText());
    }

    /** Out-of-domain operands are the caller's rejection; other arithmetic failures stay internal ones. */
    @Test
    void onlyOutOfDomainArithmeticIsARejection() {
        var zero = assertThrows(BusinessException.class, () -> com.servpp.generated.SppMath.divide(java.math.BigDecimal.ONE, java.math.BigDecimal.ZERO));
        assertEquals("QUANTUM_AMOUNT_ARITHMETIC", zero.getMessage());
        // A physical numeric specification or int/long range the value does not fit is the caller's rejection too,
        // in fractional as in integer digits.
        for (var value : List.of("1234.56", "1.234")) {
            var wide = assertThrows(BusinessException.class,
                    () -> com.servpp.generated.SppMath.specification(new java.math.BigDecimal(value), 5, 2));
            assertEquals("QUANTUM_AMOUNT_ARITHMETIC", wide.getMessage());
        }
        assertEquals("QUANTUM_AMOUNT_ARITHMETIC", assertThrows(BusinessException.class,
                () -> com.servpp.generated.SppMath.intExact(new java.math.BigDecimal("3000000000"))).getMessage());
        assertEquals("QUANTUM_AMOUNT_ARITHMETIC", assertThrows(BusinessException.class,
                () -> com.servpp.generated.SppMath.longExact(new java.math.BigDecimal("1e19"))).getMessage());
        assertThrows(ArithmeticException.class, () -> com.servpp.generated.SppMath.prefabArgument(null));
        assertThrows(ArithmeticException.class, () -> com.servpp.generated.SppMath.doubleExact(new java.math.BigDecimal("0.1234567890123456789")));
    }

    /** A CHECK constraint refusing a write is unclassified: 500 INTERNAL_ERROR, as native (constraint-requests.json). */
    @Test
    void storageConstraintFailuresAreInternal() throws Exception {
        var columns = new ArrayList<String[]>();
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            try (var found = statement.executeQuery("SELECT TABLE_NAME, COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE"
                    + " TABLE_SCHEMA = CURRENT_SCHEMA AND (LOWER(COLUMN_NAME) = 'member_key'"
                    + " OR (LOWER(TABLE_NAME) = 'rows' AND LOWER(COLUMN_NAME) = 'code'))")) {
                while (found.next()) columns.add(new String[]{found.getString(1), found.getString(2)});
            }
            assertTrue(columns.size() >= 3, () -> "ROWS.CODE and the two member links: " + columns.size());
            for (var column : columns)
                statement.execute("ALTER TABLE \"" + column[0] + "\" ADD CHECK (\"" + column[1] + "\" <> 'bad')");
            // A database-side numeric limit (22003) is technical too: ROWS.DIVISOR becomes SMALLINT (narrowDivisor).
            String table = null, name = null;
            try (var found = statement.executeQuery("SELECT TABLE_NAME, COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE"
                    + " TABLE_SCHEMA = CURRENT_SCHEMA AND LOWER(TABLE_NAME) = 'rows' AND LOWER(COLUMN_NAME) = 'divisor'")) {
                if (found.next()) { table = found.getString(1); name = found.getString(2); }
            }
            assertTrue(table != null, "ROWS.DIVISOR");
            statement.execute("ALTER TABLE \"" + table + "\" ALTER COLUMN \"" + name + "\" SET DATA TYPE SMALLINT");
        }
        try (var stream = getClass().getResourceAsStream("/constraint-requests.json")) {
            var mismatches = new ArrayList<String>();
            for (var cell : json.readTree(stream)) {
                var reply = send(cell.get(0).asText(), cell.get(1).toString());
                String body = reply.getContentAsString();
                System.out.println("MATRIX|spring|" + cell.get(0).asText() + "|CHECK|" + reply.getStatus() + "|" + body);
                if (reply.getStatus() != 500 || !"{\"error\":\"INTERNAL_ERROR\"}".equals(body))
                    mismatches.add(cell.get(0).asText() + " -> " + reply.getStatus() + " " + body);
            }
            assertEquals(List.of(), mismatches);
        }
    }

    private String row(String mode) {
        return "{\"row\":{\"code\":\"r" + serial++ + "\",\"mode\":\"" + mode + "\"}}";
    }

    /** A commit the driver failed is an unknown outcome on the derived route and on the envelope route. */
    @Test
    void aFailedCommitAnswersAnUnknownOutcome() throws Exception {
        for (String path : List.of("/rows", "/api/limits.open")) {
            COMMIT_FAULT.set(true);
            var response = send(path, row("plain"));
            assertFalse(COMMIT_FAULT.get(), "the commit fault fired");
            var failure = new org.springframework.transaction.TransactionSystemException("x", new SQLException("x", "08006"));
            String text = assertUnavailable(response, path, failure, "SPP_OUTCOME_UNKNOWN").toString();
            assertFalse(text.contains("db.internal"), text);
            assertTrue(send(path, row("plain")).getStatus() < 300, "without the fault the same request succeeds");
        }
    }

    /** Business and arithmetic rejections and unreadable bodies keep their statuses on the generated routes. */
    @Test
    void rejectionsAndUnreadableBodiesKeepTheirStatusOnTheGeneratedRoutes() throws Exception {
        var arith = send("/rows", "{\"row\":{\"code\":\"a1\",\"mode\":\"arith\",\"divisor\":0}}");
        assertEquals(400, arith.getStatus(), arith.getContentAsString());
        assertEquals("QUANTUM_AMOUNT_ARITHMETIC", json.readTree(arith.getContentAsString()).path("code").asText());
        var limit = send("/api/limits.open", row("limit"));
        assertEquals(400, limit.getStatus(), limit.getContentAsString());
        assertEquals("LIMIT_EXCEEDED", json.readTree(limit.getContentAsString()).path("error").asText());
        for (String path : List.of("/rows", "/limits/place", "/api/limits.open")) {
            var aborted = http.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(row("plain"))
                    .header(ABORT_BODY, "1")).andReturn().getResponse();
            assertEquals(400, aborted.getStatus(), path + " " + aborted.getContentAsString());
        }
        var malformed = http.perform(post("/rows").contentType(MediaType.APPLICATION_JSON).content(row("plain"))
                .header(ABORT_BODY, "1")).andReturn().getResponse();
        assertEquals("MALFORMED_REQUEST", json.readTree(malformed.getContentAsString()).path("code").asText());
    }
}
