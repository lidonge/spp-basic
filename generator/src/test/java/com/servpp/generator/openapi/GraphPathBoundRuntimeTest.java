package com.servpp.generator.openapi;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.test.GeneratedApp;
import com.servpp.service.transaction.JdbcQuantumJournalStore;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** A bound on a graph path (asks.receive.balance) limits the position the path reaches, not only a field of the collection member. */
public class GraphPathBoundRuntimeTest {
    private static final String JDBC = "jdbc:h2:mem:graph_bound_runtime;DB_CLOSE_DELAY=-1";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String SPP = """
            domain g;
            Entity Cell short cell { String uid; quantum decimal balance; }
            Entity Pot short pot { String uid; quantum decimal balance; }
            Entity Ask short ask { String code; Cell receive; }
            Contract Req short req { String code; decimal fee; }
            atomic calculate key(Req, Ask[], Pot[]) {
                asks = new Ask[] {};
                Ask first = new Ask();
                first.code = req.code;
                Cell cell = new Cell();
                cell.uid = req.code;
                first.receive = cell;
                asks += first;
                pots = new Pot[] {};
                Pot sink = new Pot();
                sink.uid = "POT";
                pots += sink;
            }
            quantum update settle(Req, Ask[], Pot[]) {
                for (Ask a : asks) { for (Pot p : pots) { a.receive.balance -> p.balance : req.fee; } }
            }
            Scenario strict(Req, Ask[], Pot[]) {
                key(req, asks, pots);
                transaction { settle(req, asks, pots) bounds { asks.receive.balance: [0, null]; }; }
            }
            """;

    @Test public void aBoundOnAGraphPathRejectsAnOverdraftAndAllowsALegalDebit() throws Exception {
        var root = temporary.newFolder().toPath();
        var source = Files.createDirectory(root.resolve("source"));
        Files.writeString(source.resolve("g.spp"), SPP);
        Files.writeString(source.resolve("g.app"), """
                domain g;
                application gApp { deploy g; }
                transactions { default at resource records; }
                tables entities {
                    table CELLS(Cell) { primarykey(Cell.uid); }
                    table POTS(Pot) { primarykey(Pot.uid); }
                    table ASKS(Ask) { primarykey(Ask.code); foreignkey(Ask.receive) references Cell; }
                }
                quantumStore values { attribute Cell.balance; attribute Pot.balance; }
                scope { local { quantum resource(movement, Cell.balance, Pot.balance) settle; } }
                """);
        Files.writeString(source.resolve("g.phy"), """
                domain g;
                phy {
                    repository records {
                        adapter jdbcObjectRepository;
                        config default = true;
                        config appDdlTables = true;
                        config persistenceMode = LOCAL; config persistenceResource = records;
                        config datasourceUrl = "%1$s";
                        config driverClassName = "org.h2.Driver";
                    }
                    backend database {
                        adapter localJdbc;
                        quantum movement;
                        repository records;
                        quantumStore values;
                        config datasourceUrl = "%1$s";
                        config driverClassName = "org.h2.Driver";
                    }
                    quantumStore values {
                        adapter jdbcQuantum;
                        config datasourceUrl = "%1$s";
                        config driverClassName = "org.h2.Driver";
                        config journalTable = "g_journal";
                        config valueTable = "g_value";
                        config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore";
                    }
                }
                """.formatted(JDBC));
        GeneratedDatabaseFixture.run(root, source, "g", Fixture.class, "run");
        // The path is a generated, typed, null-safe accessor with the leaf field name: no reflection, no path string at runtime.
        String generated;
        try (var files = Files.walk(root.resolve("java"))) {
            generated = files.filter(path -> path.toString().endsWith(".java")).map(path -> {
                try { return Files.readString(path); } catch (java.io.IOException e) { throw new IllegalStateException(e); }
            }).filter(text -> text.contains("QuantumInvocationBounds.Bound(")).findFirst().orElseThrow();
        }
        assertTrue(generated, generated.contains("QuantumInvocationBounds.via(("));
        assertTrue(generated, generated.contains("== null ? null : $m.getReceive()"));
        assertTrue(generated, generated.contains(", \"balance\", "));
        assertFalse(generated, generated.contains("receive.balance"));
        assertFalse(generated, generated.contains("java.lang.reflect"));
    }

    public static class Fixture {
        public static void main(String[] args) throws Exception {
            var dataSource = new DriverManagerJdbcDataSource("org.h2.Driver", JDBC, null, null);
            var mapper = new ObjectMapper().findAndRegisterModules();
            var runtime = GeneratedApp.boot(dataSource, mapper);
            runtime.install("gApp");
            var store = runtime.journal();
            store.seedCurrentValue("$state", "Cell.balance", "A1", BigDecimal.valueOf(10));
            store.seedCurrentValue("$state", "Pot.balance", "POT", BigDecimal.valueOf(0));
            var observer = new JdbcQuantumJournalStore(dataSource, "g_journal", "g_value");
            // the scenario answers a business rejection (QUANTUM_BOUND_REJECTED) with an empty response; the state shows the rollback
            try { call(runtime, mapper, 15); }
            catch (RuntimeException rejected) { assertTrue(rejected.toString(), rejected.toString().contains("QUANTUM_BOUND")); }
            assertEquals(0, BigDecimal.valueOf(10).compareTo(observer.findCurrentValue("Cell.balance", "A1").orElseThrow()));
            assertEquals(0, BigDecimal.ZERO.compareTo(observer.findCurrentValue("Pot.balance", "POT").orElseThrow()));
            assertEquals(0, observer.findAll().size());
            call(runtime, mapper, 4);
            assertEquals(0, BigDecimal.valueOf(6).compareTo(observer.findCurrentValue("Cell.balance", "A1").orElseThrow()));
            assertEquals(0, BigDecimal.valueOf(4).compareTo(observer.findCurrentValue("Pot.balance", "POT").orElseThrow()));
        }

        private static Object call(GeneratedApp runtime, ObjectMapper mapper, int fee) throws Exception {
            var request = mapper.convertValue(Map.of("req", Map.of("code", "A1", "fee", fee), "asks", List.of(), "pots", List.of()),
                    Class.forName("generated.g.model.StrictRequest"));
            return runtime.execute("g.strict", request);
        }
    }
}
