package example.technical;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.ExampleServiceBarrier;
import com.servpp.service.test.GeneratedApp;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import static org.junit.Assert.*;

/** Only input, generated-service calls and assertions; business updates remain in ledger.spp. */
public class BasicPersistenceTest {
    @Test public void generatedFullUpdatePersistsNullWithoutOfficialTracking() throws Exception {
        try (var fixture = new Fixture()) {
            CallCounter.reset();
            fixture.create();
            assertEquals(1, CallCounter.count("ledger.insertEntry", com.servpp.service.technical.TechnicalInvocation.Phase.AFTER));
            var revision = new LinkedHashMap<String,Object>();
            revision.put("note", null);
            revision.put("amount", 14);
            fixture.call("reviseRecord", Map.of("entry", Map.of("code", "A"), "revision", revision));
            assertEquals(1, CallCounter.count("ledger.updateEntry", com.servpp.service.technical.TechnicalInvocation.Phase.AFTER));
            var entry = fixture.read();
            assertEquals(14, entry.path("amount").asInt());
            assertTrue(entry.path("note").isNull());
            try (var connection = fixture.dataSource.getConnection();
                 var statement = connection.createStatement();
                 var rows = statement.executeQuery("SELECT note, amount FROM LEDGER_ENTRIES WHERE code = 'A'")) {
                assertTrue(rows.next());
                assertNull(rows.getString(1));
                assertEquals(14, rows.getInt(2));
                assertFalse(rows.next());
            }
            assertFalse(com.servpp.service.idempotency.BusinessIdempotencyManager.isAvailable());
            assertThrows(ClassNotFoundException.class,
                    () -> Class.forName("com.servpp.service.runtime.OfficialPropertyChanges"));
        }
    }

    @Test public void generatedScenarioReadsUsingAnotherParticipantWithoutCalculation() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.create();
            fixture.call("createRecord", Map.of("entry", Map.of("code", "B"),
                    "revision", Map.of("note", "other row", "amount", 19)));
            var entry = fixture.call("readSelectedRecord",
                    Map.of("entry", Map.of("code", "B"), "lookup", Map.of("entryCode", "A"))).path("entry");
            assertEquals("A", entry.path("code").asText());
            assertEquals("original", entry.path("note").asText());
            assertEquals(7, entry.path("amount").asInt());
            var missing = fixture.call("readSelectedRecord",
                    Map.of("entry", Map.of("code", "B"), "lookup", Map.of("entryCode", "missing"))).path("entry");
            assertEquals("missing", missing.path("code").asText());
        }
    }

    @Test public void generatedReadonlyInquiryProjectsStoredFactsWithoutWriting() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.create();
            var response = fixture.call("previewRecord", Map.of("entry", Map.of("code", "A"),
                    "facts", Map.of("amount", 0)));
            assertEquals("original", response.path("entry").path("note").asText());
            assertEquals(14, response.path("facts").path("amount").asInt());
            try (var connection = fixture.dataSource.getConnection();
                 var statement = connection.createStatement();
                 var rows = statement.executeQuery("SELECT code, note, amount FROM LEDGER_ENTRIES")) {
                assertTrue(rows.next());
                assertEquals("A", rows.getString("code"));
                assertEquals("original", rows.getString("note"));
                assertEquals(7, rows.getInt("amount"));
                assertFalse(rows.next());
            }
        }
    }

    @Test public void concurrentGeneratedUpdatesRereadAfterAStaleBaseline() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.create();
            var pool = Executors.newFixedThreadPool(2);
            CallCounter.reset();
            try (var barrier = ExampleServiceBarrier.activate("ledger.applyRevision", 2)) {
                var first = pool.submit(() -> fixture.revise(21));
                var second = pool.submit(() -> fixture.revise(35));
                String a = first.get(40, TimeUnit.SECONDS);
                String b = second.get(40, TimeUnit.SECONDS);
                barrier.verifyReached();
                assertEquals("OK", a);
                assertEquals("OK", b);
                assertEquals(3, CallCounter.count("ledger.applyRevision", com.servpp.service.technical.TechnicalInvocation.Phase.AFTER));
                var stored = fixture.read();
                int winner = stored.path("amount").asInt();
                assertTrue(winner == 21 || winner == 35);
                assertEquals("revision-" + winner, stored.path("note").asText());
            } finally {
                pool.shutdownNow();
                assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
            }
        }
    }

    private static final class Fixture implements AutoCloseable {
        final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        final DriverManagerJdbcDataSource dataSource;
        final GeneratedApp runtime;
        final String previousUrl = System.getProperty("spp.basic-ledger.datasource-url");
        Fixture() {
            String url = "jdbc:h2:mem:basic_ledger_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
            System.setProperty("spp.basic-ledger.datasource-url", url);
            dataSource = new DriverManagerJdbcDataSource("org.h2.Driver", url, null, null);
            GeneratedApp.reset();
            runtime = GeneratedApp.boot(dataSource, mapper);
            runtime.install("basicLedger");
        }
        JsonNode call(String service, Map<String,?> input) throws Exception {
            var type = Class.forName("example.generated.ledger.model." + Character.toUpperCase(service.charAt(0))
                    + service.substring(1) + "Request");
            Object request = mapper.convertValue(input, type);
            runtime.execute("ledger." + service, request);
            return mapper.valueToTree(request);
        }
        JsonNode read() throws Exception {
            return call("readRecord", Map.of("entry", Map.of("code", "A"))).path("entry");
        }
        void create() throws Exception {
            call("createRecord", Map.of("entry", Map.of("code", "A"),
                    "revision", Map.of("note", "original", "amount", 7)));
        }
        String revise(int amount) throws Exception {
            call("reviseRecord", Map.of("entry", Map.of("code", "A"),
                    "revision", Map.of("note", "revision-" + amount, "amount", amount)));
            var result = com.servpp.service.runtime.BusinessChecks.scenarioResult();
            return result.passed() ? "OK" : result.code();
        }
        @Override public void close() {
            GeneratedApp.reset();
            CallCounter.reset();
            if (previousUrl == null) System.clearProperty("spp.basic-ledger.datasource-url");
            else System.setProperty("spp.basic-ledger.datasource-url", previousUrl);
        }
    }
}
