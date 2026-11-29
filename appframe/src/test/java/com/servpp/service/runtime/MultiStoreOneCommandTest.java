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
import com.servpp.service.transaction.TransactionContext;
import com.servpp.service.transaction.TransactionMode;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sql.DataSource;
import org.junit.Test;

/**
 * One S++ transaction is one entanglement: quantum attributes of different quantumStore
 * declarations bound to the same QService must reach it as ONE command.
 */
public class MultiStoreOneCommandTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static HttpServer qservice(List<JsonNode> commands) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/capabilities", exchange -> reply(exchange,
                "{\"capabilities\":[\"ONE_PHASE\"],\"contract\":\"spp-qservice-logical/1\"}"));
        server.createContext("/logical/commands", exchange -> {
            JsonNode request = MAPPER.readTree(exchange.getRequestBody().readAllBytes());
            commands.add(request);
            reply(exchange, """
                    {"namespace":"%s","requestKey":"%s","originalRequestKey":null,
                     "boundaryResponse":{"conservationID":42,"originalConservationID":null,
                     "operation":"ENTANGLE","status":"SUCCESS"}}
                    """.formatted(request.get("namespace").asText(), request.get("requestKey").asText()));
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

    private static String store(String name, String attribute, int port, String namespace) {
        String p = "quantumStore." + name + ".";
        return p + "adapter=quantumService\n"
                + p + "attributes=" + attribute + "\n"
                + p + "config.endpoint=http://127.0.0.1:" + port + "\n"
                + p + "config.insecure=true\n"
                + p + "config.serviceProtocol=LOGICAL_QSERVICE\n"
                + p + "config.namespace=" + namespace + "\n"
                + p + "config.reversalMode=SERVICE_REVERSAL\n"
                + p + "definitionCount=1\n"
                + p + "definition.0.attributeId=" + attribute + "\n"
                + p + "definition.0.numberType=LONG\n"
                + p + "definition.0.minValue=0\n"
                + p + "definition.0.maxValue=1000000\n"
                + p + "definition.0.scale=0\n";
    }

    private static DataSource h2() {
        org.h2.jdbcx.JdbcDataSource d = new org.h2.jdbcx.JdbcDataSource();
        d.setURL("jdbc:h2:mem:mstore-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        d.setUser("sa");
        d.setPassword("");
        return d;
    }

    private static LocalGeneratedServiceRuntime runtime(String catalog) {
        LocalGeneratedServiceRuntime runtime = LocalGeneratedServiceRuntime.jsonSnapshots(
                h2(), new ObjectMapper(), type -> null);
        runtime.loadPhysicalRuntimeCatalog(new ByteArrayInputStream(catalog.getBytes(StandardCharsets.UTF_8)));
        return runtime;
    }

    private static void transfer(QuantumAccessAdapter adapter) {
        QuantumEntanglementBoundary boundary = new QuantumEntanglementBoundary("accounting", List.of("accounting"));
        BigDecimal hundred = new BigDecimal("100");
        boundary.addRecord(new QuantumConservationRecord("g", "Doc.pieces", "D1", hundred, new BigDecimal("-3"), hundred.add(new BigDecimal("-3"))));
        boundary.addRecord(new QuantumConservationRecord("g", "Doc.pieces", "D2", hundred, new BigDecimal("3"), hundred.add(new BigDecimal("3"))));
        boundary.addRecord(new QuantumConservationRecord("g", "Cash.balance", "C1", hundred, new BigDecimal("-50"), hundred.add(new BigDecimal("-50"))));
        boundary.addRecord(new QuantumConservationRecord("g", "Cash.balance", "C2", hundred, new BigDecimal("50"), hundred.add(new BigDecimal("50"))));
        TransactionContext context = BusinessTraceContext.execute("TRACE-M",
                () -> new TransactionContext(Map.of("accounting", TransactionMode.QUANTUM)));
        adapter.commit(context, boundary);
    }

    @Test
    public void twoStoresOnOneQServiceSettleAsOneCommand() throws Exception {
        List<JsonNode> commands = new CopyOnWriteArrayList<>();
        HttpServer server = qservice(commands);
        try {
            int port = server.getAddress().getPort();
            LocalGeneratedServiceRuntime runtime = runtime(
                    "backends=ledger\nbackend.ledger.bindings=quantum:accounting\nbackend.ledger.quantumStore=docQuantum\n"
                            + "quantumStores=docQuantum,cashQuantum\n"
                            + store("docQuantum", "Doc.pieces", port, "commerce")
                            + store("cashQuantum", "Cash.balance", port, "commerce"));
            transfer(runtime.getPhysicalRuntime().getQuantumAccessAdapter());
            assertEquals(1, commands.size());
            assertEquals(4, commands.get(0).get("mutations").size());
            assertEquals("NETTED_GROUP", commands.get(0).get("atomicGroupShape").asText());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void twoStoresOnTwoQServicesReportCurrentDesign() throws Exception {
        List<JsonNode> first = new CopyOnWriteArrayList<>();
        List<JsonNode> second = new CopyOnWriteArrayList<>();
        HttpServer one = qservice(first);
        HttpServer two = qservice(second);
        try {
            LocalGeneratedServiceRuntime runtime = runtime(
                    "backends=ledger\nbackend.ledger.bindings=quantum:accounting\nbackend.ledger.quantumStore=docQuantum\n"
                            + "quantumStores=docQuantum,cashQuantum\n"
                            + store("docQuantum", "Doc.pieces", one.getAddress().getPort(), "docs")
                            + store("cashQuantum", "Cash.balance", two.getAddress().getPort(), "cash"));
            // Current design: one runtime has one quantum access adapter, bound to the selected store's
            // QService. A store on a different QService is not netted in; it is refused before any call.
            IllegalStateException refused = assertThrows(IllegalStateException.class,
                    () -> transfer(runtime.getPhysicalRuntime().getQuantumAccessAdapter()));
            assertTrue(refused.getMessage(), refused.getMessage().contains("no binding definition for Cash.balance"));
            assertEquals(0, first.size());
            assertEquals(0, second.size());
        } finally {
            one.stop(0);
            two.stop(0);
        }
    }
}
