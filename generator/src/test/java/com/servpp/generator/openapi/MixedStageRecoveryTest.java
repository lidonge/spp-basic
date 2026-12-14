package com.servpp.generator.openapi;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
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

/** A-453. Compile the actual staged scenario and observe its rows and transfers from outside the request. */
public class MixedStageRecoveryTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static final String URL = "jdbc:h2:mem:staged;DB_CLOSE_DELAY=-1";
    private static final String LEDGER = "jdbc:h2:mem:positions;DB_CLOSE_DELAY=-1";

    @Test public void everyStageReversesItsPredecessors() throws Exception {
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
                    saga resource(records) persist ticket insert keys (code) addTicket;
                } }
                """);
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
                            saga records;
                            at entries;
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
                """.formatted(URL, LEDGER));
        GeneratedDatabaseFixture.run(root, source, "shop", Fixture.class, "run");
    }

    public static class Fixture {
        public static void main(String[] args) throws Exception {
            var db = new DriverManagerJdbcDataSource("org.h2.Driver", URL, null, null);
            var mapper = new ObjectMapper().findAndRegisterModules();
            var app = GeneratedApp.boot(db, mapper).install("shopApp");
            var ledger = new JdbcQuantumJournalStore(new DriverManagerJdbcDataSource("org.h2.Driver", LEDGER, null, null),
                    "moves", "positions");
            ledger.seedCurrentValue("$state", "Stock.available", "A", BigDecimal.TEN);
            ledger.seedCurrentValue("$state", "Stock.reserved", "A", BigDecimal.ZERO);
            var type = Class.forName("generated.shop.model.PlaceRequest");
            for (String stage : List.of("reserve", "addEntry", "confirm", "addTicket", "success")) {
                var request = mapper.convertValue(Map.of("stock", Map.of("sku", "A"),
                        "entry", Map.of("code", "E", "qty", 2), "ticket", Map.of("code", "T"),
                        "AppHeader", Map.of("globalSerialNumber", stage)), type);
                boolean success = stage.equals("success");
                if (success) app.execute("shop.place", request);
                else try (var fault = ExampleServiceFaults.activate("shop." + stage, "after")) {
                    var failure = assertThrows(RuntimeException.class, () -> app.execute("shop.place", request));
                    assertTrue(failure.toString(), failure.toString().contains("EXAMPLE_SERVICE_FAULT"));
                    fault.verifyTriggered();
                    assertEquals(stage, 0, mapper.valueToTree(request).path("ticket").path("qty").asInt());
                    assertEquals(failure.toString(), TransactionOutcomes.Outcome.ROLLED_BACK, TransactionOutcomes.outcome(failure));
                }
                try (var connection = db.getConnection(); var statement = connection.createStatement()) {
                    for (String table : List.of("ENTRIES", "TICKETS"))
                        try (var rows = statement.executeQuery("select qty from " + table)) {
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
    }
}
