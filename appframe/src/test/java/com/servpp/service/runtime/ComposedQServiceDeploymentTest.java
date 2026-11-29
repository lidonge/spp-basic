package com.servpp.service.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.transaction.BusinessTraceContext;
import com.servpp.service.transaction.QuantumAccessAdapter;
import com.servpp.service.transaction.QuantumConservationRecord;
import com.servpp.service.transaction.QuantumEntanglementBoundary;
import com.servpp.service.transaction.QuantumServiceOutcomeException;
import com.servpp.service.transaction.TransactionContext;
import com.servpp.service.transaction.TransactionMode;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

/**
 * Domains composed in one application whose quantum resources are served by the same QService:
 * the deployment contract accepts cross-domain transfers and every leg reaches the service as ONE
 * command. Different stores stay a TCC case.
 */
public class ComposedQServiceDeploymentTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PENDING = "distributed cross-domain quantum transfer not yet supported (APP TCC pending)";

    // ---- the deployment contract -----------------------------------------------------------------

    private static Properties domain(String name, String mode, String system, String endpoint, String namespace,
                                     String jdbc) {
        Properties values = new Properties();
        values.setProperty("domain." + name + ".crossDomainQuantumTransfer", "true");
        values.setProperty("deployment.environment", "develop");
        values.setProperty("deployment.transactionMode", mode);
        if (system != null) {
            values.setProperty("deployment.quantumSystem", system);
            values.setProperty("deployment.quantumResource", "ledger");
        }
        if (jdbc != null) {
            values.setProperty("backends", "records");
            values.setProperty("backend.records.adapter", "localJdbc");
            values.setProperty("backend.records.config.datasourceUrl", jdbc);
            values.setProperty("quantumStores", "ledger");
            values.setProperty("quantumStore.ledger.adapter", "jdbcQuantum");
            values.setProperty("quantumStore.ledger.config.datasourceUrl", jdbc);
            values.setProperty("quantumStore.ledger.config.valueTable", "values");
            values.setProperty("quantumStore.ledger.config.journalTable", "journal");
        } else if (endpoint != null) {
            values.setProperty("quantumStores", "ledger");
            values.setProperty("quantumStore.ledger.adapter", "quantumService");
            values.setProperty("quantumStore.ledger.config.endpoint", endpoint);
            values.setProperty("quantumStore.ledger.config.namespace", namespace);
            values.setProperty("quantumStore.ledger.config.serviceProtocol", "LOGICAL_QSERVICE");
        }
        return values;
    }

    private static void validate(String mode, String system, Properties first, Properties second) {
        Properties application = new Properties();
        application.setProperty("application.0.environment", "develop");
        application.setProperty("application.0.transactionMode", mode);
        if (system != null) {
            application.setProperty("application.0.quantumSystem", system);
            application.setProperty("application.0.quantumResource", "ledger");
        }
        DeploymentContracts.validate(application, "application.0.", Map.of("savings", first, "positions", second));
    }

    @Test
    public void localSharedJdbcStoreIsUnchanged() {
        validate("LOCAL", null,
                domain("savings", "LOCAL", null, null, null, "jdbc:h2:mem:bank"),
                domain("positions", "LOCAL", null, null, null, "jdbc:h2:mem:bank"));
    }

    @Test
    public void domainsOnTheSameQServiceAreOneTransferNotADistributedOne() {
        validate("SAGA", "UNIFIED_SERVICE",
                domain("savings", "SAGA", "UNIFIED_SERVICE", "http://q:1", "bank", null),
                domain("positions", "SAGA", "UNIFIED_SERVICE", "http://q:1", "bank", null));
    }

    @Test
    public void aQuantumlessConsumerDomainDoesNotChangeTheServiceIdentity() {
        Properties consumer = domain("savings", "SAGA", "UNIFIED_SERVICE", null, null, null);
        validate("SAGA", "UNIFIED_SERVICE", consumer,
                domain("positions", "SAGA", "UNIFIED_SERVICE", "http://q:1", "bank", null));
    }

    @Test
    public void differentStoresAreStillTccPending() {
        for (String[] other : new String[][] {{"http://q:2", "bank"}, {"http://q:1", "other"}}) {
            IllegalStateException refused = assertThrows(IllegalStateException.class, () -> validate("SAGA",
                    "UNIFIED_SERVICE",
                    domain("savings", "SAGA", "UNIFIED_SERVICE", "http://q:1", "bank", null),
                    domain("positions", "SAGA", "UNIFIED_SERVICE", other[0], other[1], null)));
            assertEquals(PENDING, refused.getMessage());
        }
        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> validate("SAGA", null,
                domain("savings", "SAGA", null, "http://q:1", "bank", null),
                domain("positions", "SAGA", null, "http://q:1", "bank", null)));
        assertEquals(PENDING, refused.getMessage());
    }

    // ---- one command, all legs, both outcomes ---------------------------------------------------------

    private static HttpServer qservice(List<JsonNode> commands, String status) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/capabilities", exchange -> reply(exchange,
                "{\"capabilities\":[\"ONE_PHASE\"],\"contract\":\"spp-qservice-logical/1\"}"));
        server.createContext("/logical/commands", exchange -> {
            JsonNode request = MAPPER.readTree(exchange.getRequestBody().readAllBytes());
            commands.add(request);
            String failure = status.equals("SUCCESS") ? "" : ",\"failureReason\":{\"code\":\"LOWER_BOUND\","
                    + "\"quantum\":null,\"message\":\"below\"}";
            reply(exchange, """
                    {"namespace":"%s","requestKey":"%s","originalRequestKey":null,
                     "boundaryResponse":{"conservationID":42,"originalConservationID":null,
                     "operation":"ENTANGLE","status":"%s"}%s}
                    """.formatted(request.get("namespace").asText(), request.get("requestKey").asText(), status, failure));
        });
        server.start();
        return server;
    }

    private static void reply(com.sun.net.httpserver.HttpExchange exchange, String body) throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static String store(String name, String attribute, int port) {
        String p = "quantumStore." + name + ".";
        return p + "adapter=quantumService\n"
                + p + "attributes=" + attribute + "\n"
                + p + "config.endpoint=http://127.0.0.1:" + port + "\n"
                + p + "config.insecure=true\n"
                + p + "config.serviceProtocol=LOGICAL_QSERVICE\n"
                + p + "config.namespace=bank\n"
                + p + "config.reversalMode=SERVICE_REVERSAL\n"
                + p + "definitionCount=1\n"
                + p + "definition.0.attributeId=" + attribute + "\n"
                + p + "definition.0.numberType=LONG\n"
                + p + "definition.0.minValue=0\n"
                + p + "definition.0.maxValue=1000000\n"
                + p + "definition.0.scale=0\n";
    }

    private static org.h2.jdbcx.JdbcDataSource h2() {
        org.h2.jdbcx.JdbcDataSource d = new org.h2.jdbcx.JdbcDataSource();
        d.setURL("jdbc:h2:mem:composed-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        d.setUser("sa");
        d.setPassword("");
        return d;
    }

    /** Two domains each declare a store on the same QService; the runtime installs one adapter for both. */
    private static QuantumAccessAdapter adapter(int port) {
        LocalGeneratedServiceRuntime runtime = LocalGeneratedServiceRuntime.jsonSnapshots(
                h2(), new ObjectMapper(), type -> null);
        String catalog = "backends=ledger\nbackend.ledger.bindings=quantum:accounting\n"
                + "backend.ledger.quantumStore=savingsLedger\n"
                + "quantumStores=savingsLedger,positionsLedger\n"
                + store("savingsLedger", "Savings.balance", port)
                + store("positionsLedger", "Positions.position", port);
        runtime.loadPhysicalRuntimeCatalog(new ByteArrayInputStream(catalog.getBytes(StandardCharsets.UTF_8)));
        return runtime.getPhysicalRuntime().getQuantumAccessAdapter();
    }

    private static void crossDomainTransfer(QuantumAccessAdapter adapter) {
        QuantumEntanglementBoundary boundary = new QuantumEntanglementBoundary("accounting", List.of("accounting"));
        BigDecimal hundred = new BigDecimal("100");
        boundary.addRecord(new QuantumConservationRecord("g", "Savings.balance", "S1", hundred,
                new BigDecimal("-30"), hundred.add(new BigDecimal("-30"))));
        boundary.addRecord(new QuantumConservationRecord("g", "Positions.position", "P1", hundred,
                new BigDecimal("30"), hundred.add(new BigDecimal("30"))));
        TransactionContext context = BusinessTraceContext.execute("TRACE-C",
                () -> new TransactionContext(Map.of("accounting", TransactionMode.QUANTUM)));
        adapter.commit(context, boundary);
    }

    @Test
    public void everyLegOfACrossDomainTransferReachesTheServiceAsOneCommand() throws Exception {
        List<JsonNode> commands = new CopyOnWriteArrayList<>();
        HttpServer server = qservice(commands, "SUCCESS");
        try {
            crossDomainTransfer(adapter(server.getAddress().getPort()));
            assertEquals(1, commands.size());
            JsonNode mutations = commands.get(0).get("mutations");
            assertEquals(2, mutations.size());
            assertEquals("Savings.balance", mutations.get(0).get("logicalKey").get("attributeId").asText());
            assertEquals("Positions.position", mutations.get(1).get("logicalKey").get("attributeId").asText());
            assertEquals("-30", mutations.get(0).get("delta").asText());
            assertEquals("30", mutations.get(1).get("delta").asText());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void aBoundRejectionOfTheOneCommandAppliesNoLeg() throws Exception {
        List<JsonNode> commands = new CopyOnWriteArrayList<>();
        HttpServer server = qservice(commands, "BUSINESS_FAILED");
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try {
            QuantumAccessAdapter adapter = adapter(server.getAddress().getPort());
            failure.set(assertThrows(QuantumServiceOutcomeException.class, () -> crossDomainTransfer(adapter)));
            // One command carried both legs; the service rejects it as a unit, so neither leg is applied.
            assertEquals(1, commands.size());
            assertEquals(2, commands.get(0).get("mutations").size());
            assertTrue(failure.get().getMessage(), failure.get() != null);
        } finally {
            server.stop(0);
        }
    }
}
