package com.servpp.generator.openapi;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.ExampleServiceBarrier;
import com.servpp.service.runtime.ExampleServiceFaults;
import com.servpp.service.test.GeneratedApp;
import com.servpp.service.transaction.JdbcQuantumJournalStore;
import com.servpp.service.transaction.TransactionOutcomes;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Automatic SAGA compensation: compile the actual staged scenario and observe its rows and transfers from outside the request. */
public class MixedStageRecoveryTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static final String URL = "jdbc:h2:mem:staged;DB_CLOSE_DELAY=-1";
    private static final String LEDGER = "jdbc:h2:mem:positions;DB_CLOSE_DELAY=-1";

    @Test public void everyStageReversesItsPredecessors() throws Exception {
        runPlan(false);
    }

    @Test public void localXaHoldsBothWritesAcrossTheCalculation() throws Exception {
        runPlan(true);
    }

    private void runPlan(boolean xa) throws Exception {
        var root = temporary.getRoot().toPath();
        var source = Files.createDirectory(root.resolve("source"));
        Files.writeString(source.resolve("shop.spp"), """
                domain shop;
                Role Stock short stock { String sku; quantum int available; quantum int reserved; }
                Role Entry short entry { String code; int qty; }
                Contract Ticket short ticket { String code; int qty; }
                quantum update reserve(Stock, Entry) { stock.available -> stock.reserved : entry.qty; }
                atomic update addEntry(Entry);
                atomic calculate confirm(Entry, Ticket) { ticket.qty = entry.qty; }
                atomic update addTicket(Ticket);
                Scenario place(Stock, Entry, Ticket) {
                    transaction { reserve bounds { stock.available: [0, null]; }; addEntry; confirm; addTicket; }
                }
                """);
        Files.writeString(source.resolve("shop.app"), """
                domain shop;
                application shopApp { environment develop {
                    deploy shop;
                    %s
                    quantum { system: UNIFIED_STORE; resource: ledger; }
                } }
                header requestContext { unique String globalSerialNumber; }
                header responseContext { String status; }
                tables roles {
                    table STOCKS(Stock) { primarykey(Stock.sku); }
                    table ENTRIES(Entry) { primarykey(Entry.code); }
                }
                tables contracts { table TICKETS(Ticket) { primarykey(Ticket.code); } }
                scope { local(in requestContext, out responseContext) {
                    at resource(entries) persist entry insert keys (code) addEntry;
                    %s resource(records) persist ticket insert keys (code) addTicket;
                } }
                """.formatted(xa ? "transactions { mode: XA; resource: records; }" : "", xa ? "at" : "saga"));
        Files.writeString(source.resolve("shop.phy"), """
                domain shop;
                phy {
                    config testHooks = "on";
                    environment develop {
                        repository records {
                            adapter jdbcObjectRepository;
                            config default = true;
                            config appDdlTables = true;
                            config datasourceUrl = "%1$s";
                            config driverClassName = "org.h2.Driver";
                        }
                        backend database {
                            adapter localJdbc;
                            %3$s
                            repository records;
                            config datasourceUrl = "%1$s";
                            config driverClassName = "org.h2.Driver";
                        }
                        backend positions {
                            adapter localJdbc;
                            quantum ledger;
                            quantumStore ledger;
                            config datasourceUrl = "%2$s";
                            config driverClassName = "org.h2.Driver";
                        }
                        quantumStore ledger {
                            adapter jdbcQuantum;
                            config datasourceUrl = "%2$s";
                            config driverClassName = "org.h2.Driver";
                            config journalTable = "moves";
                            config valueTable = "positions";
                            config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore";
                        }
                    }
                }
                """.formatted(URL, LEDGER, xa
                        ? "xa records; xa entries; config supportedTransactions = \"xa,at\";"
                        : "saga records; at entries;"));
        GeneratedDatabaseFixture.run(root, source, "shop", Fixture.class, xa ? "xa" : "staged");
        var code = Files.readString(root.resolve("java/generated/shop/service/SimplePlace.java"));
        assertTrue(code.contains("TransactionMode.QUANTUM"));
        assertTrue(code.contains(xa ? "TransactionMode.XA" : "TransactionMode.SAGA"));
    }

    public static class Fixture {
        public static void main(String[] args) throws Exception {
            var db = new DriverManagerJdbcDataSource("org.h2.Driver", URL, null, null);
            var mapper = new ObjectMapper().findAndRegisterModules();
            var app = GeneratedApp.boot(db, mapper).install("shopApp");
            var ledger = new JdbcQuantumJournalStore(new DriverManagerJdbcDataSource("org.h2.Driver", LEDGER, null, null),
                    "moves", "positions");
            ledger.seedCurrentValue("$state", "Stock.available", "A", BigDecimal.TEN);
            GeneratedDatabaseFixture.firstRow();
            ledger.seedCurrentValue("$state", "Stock.reserved", "A", BigDecimal.ZERO);
            var type = Class.forName("generated.shop.model.PlaceRequest");
            var cases = new java.util.ArrayList<>(List.of("reserve", "addEntry", "confirm", "addTicket"));
            if (args[0].equals("staged")) cases.add("conflict");
            cases.add("success");
            for (String stage : cases) {
                boolean conflict = stage.equals("conflict");
                var request = mapper.convertValue(Map.of("stock", Map.of("sku", "A"),
                        "entry", Map.of("code", conflict ? "C" : "E", "qty", 2), "ticket", Map.of("code", "T"),
                        "AppHeader", Map.of("globalSerialNumber", stage)), type);
                boolean success = stage.equals("success");
                if (success) app.execute("shop.place", request);
                else if (conflict) concurrentEdit(app, request, db);
                else try (var fault = ExampleServiceFaults.activate("shop." + stage, "after")) {
                    var failure = assertThrows(RuntimeException.class, () -> app.execute("shop.place", request));
                    assertTrue(failure.toString(), failure.toString().contains("EXAMPLE_SERVICE_FAULT"));
                    fault.verifyTriggered();
                    assertEquals(stage, 0, mapper.valueToTree(request).path("ticket").path("qty").asInt());
                    assertEquals(failure.toString(), TransactionOutcomes.Outcome.ROLLED_BACK, TransactionOutcomes.outcome(failure));
                }
                try (var connection = db.getConnection(); var statement = connection.createStatement()) {
                    for (String table : List.of("ENTRIES", "TICKETS"))
                        try (var rows = statement.executeQuery("select qty from " + table + " where code <> 'C'")) {
                            assertEquals(stage + " " + table, success, rows.next());
                            if (success) assertEquals(2, rows.getInt(1));
                        }
                }
                assertEquals(stage, success ? 8 : 10, ledger.findCurrentValue("Stock.available", "A").orElseThrow().intValueExact());
                assertEquals(stage, success ? 2 : 0, ledger.findCurrentValue("Stock.reserved", "A").orElseThrow().intValueExact());
                assertEquals(stage, 0, ledger.findAll().stream().map(row -> row.getDeltaValue())
                        .reduce(BigDecimal.ZERO, BigDecimal::add).signum());
            }
        }

        // Change an already committed AT row while the generated plan is entering its SAGA stage.
        private static void concurrentEdit(GeneratedApp app, Object request, javax.sql.DataSource db) throws Exception {
            try (var gate = ExampleServiceBarrier.gate("shop.addTicket");
                 var fault = ExampleServiceFaults.activate("shop.addTicket", "after");
                 var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
                var edit = executor.submit(() -> {
                    try (var connection = db.getConnection(); var sql = connection.createStatement()) {
                        assertTrue(gate.awaitReached(10000));
                        return sql.executeUpdate("update ENTRIES set qty = 7 where code = 'C'");
                    } finally { gate.release(); }
                });
                var failure = assertThrows(RuntimeException.class, () -> app.execute("shop.place", request));
                assertEquals(1, edit.get().intValue());
                fault.verifyTriggered();
                assertEquals(TransactionOutcomes.Outcome.UNKNOWN, TransactionOutcomes.outcome(failure));
                assertTrue(java.util.Arrays.toString(failure.getSuppressed()).contains("AT_COMPENSATION_CONFLICT"));
                try (var connection = db.getConnection(); var sql = connection.createStatement();
                     var rows = sql.executeQuery("select qty from ENTRIES where code = 'C'")) {
                    assertTrue(rows.next());
                    assertEquals(7, rows.getInt(1));
                }
            }
        }
    }
}
