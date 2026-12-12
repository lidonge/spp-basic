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

/**
 * One scalar funding every member of a collection ({@code for (Hold h : holds) account.available -> h.reserved : h.amount;}),
 * on generated code: the loop nets as one group, positions the store has never seen open at zero, the declared account
 * key is the object id, and a bound breached by the net result rejects every leg. (A body that does not conserve
 * cannot be written: quantum assignment is a compile error, P0-a.)
 */
public class QuantumFundingRuntimeTest {
    private static final String JDBC = "jdbc:h2:mem:quantum_funding;DB_CLOSE_DELAY=-1";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String SPP = """
            domain f;
            Entity Account short account { String accountNo; quantum decimal available; }
            Entity Hold short hold, holds { String holdNo; decimal amount; quantum decimal reserved; }
            quantum update fundHolds(Account, Hold[]) {
                for (Hold h : holds) { account.available -> h.reserved : h.amount; }
            }
            quantum update collectHolds(Account, Hold[]) {
                for (Hold h : holds) { h.reserved -> account.available : h.amount; }
            }
            Contract Funding short funding { String reference; }
            Scenario collect(Funding, Account, Hold[]) {
                transaction { collectHolds(account, holds) bounds { holds.reserved: [0, null]; }; }
            }
            Scenario fund(Funding, Account, Hold[]) {
                transaction { fundHolds(account, holds) bounds { account.available: [0, null]; }; }
            }
            """;

    private void run(String variant) throws Exception {
        var root = temporary.newFolder().toPath();
        var source = Files.createDirectory(root.resolve("source"));
        Files.writeString(source.resolve("f.spp"), SPP);
        Files.writeString(source.resolve("f.app"), """
                domain f;
                application fApp { deploy f; }
                transactions { default at resource records; }
                tables entities { table HOLDS(Hold) { primarykey(Hold.holdNo); } }
                quantumStore values { attribute Account.available account Account.accountNo; attribute Hold.reserved; }
                scope { local {
                    quantum resource(movement, Account.available, Hold.reserved) fundHolds;
                    quantum resource(movement, Account.available, Hold.reserved) collectHolds;
                } }
                """);
        Files.writeString(source.resolve("f.phy"), """
                domain f;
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
                        config journalTable = "f_journal";
                        config valueTable = "f_value";
                        config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore";
                    }
                }
                """.formatted(JDBC));
        GeneratedDatabaseFixture.run(root, source, "f", Fixture.class, variant);
    }

    /** One source and two members: three positions, deltas net to zero, unseen holds open at zero. */
    @Test public void aLoopFundingCollectionMembersNetsAsOneGroup() throws Exception { run("fund"); }

    /** A scalar position the store has never seen opens at zero and receives what the members give. */
    @Test public void anUnsetScalarPositionOpensAtZero() throws Exception { run("collect"); }

    /** A bound on the source rejects the whole loop and nothing moves. */
    @Test public void aLoopOverTheSourceBoundMovesNothing() throws Exception { run("bound"); }

    public static class Fixture {
        public static void main(String[] args) throws Exception {
            var dataSource = new DriverManagerJdbcDataSource("org.h2.Driver", JDBC, null, null);
            var mapper = new ObjectMapper().findAndRegisterModules();
            var runtime = GeneratedApp.boot(dataSource, mapper);
            runtime.install("fApp");
            runtime.journal().seedCurrentValue("$state", "Account.available", "A-1", BigDecimal.valueOf(100));
            var observer = new JdbcQuantumJournalStore(dataSource, "f_journal", "f_value");
            switch (args[0]) {
                case "fund" -> {
                    call(runtime, mapper, "fund", "A-1");
                    // the declared account key (accountNo) is the object id of the account position
                    assertEquals(0, BigDecimal.valueOf(50).compareTo(observer.findCurrentValue("Account.available", "A-1").orElseThrow()));
                    // holds the store had no value for open at zero and receive their amounts
                    assertEquals(0, BigDecimal.valueOf(30).compareTo(observer.findCurrentValue("Hold.reserved", "H1").orElseThrow()));
                    assertEquals(0, BigDecimal.valueOf(20).compareTo(observer.findCurrentValue("Hold.reserved", "H2").orElseThrow()));
                    var entries = observer.findAll();
                    assertEquals(3, entries.size());
                    assertEquals(0, entries.stream().map(entry -> entry.getDeltaValue())
                            .reduce(BigDecimal.ZERO, BigDecimal::add).signum());
                }
                case "collect" -> {
                    runtime.journal().seedCurrentValue("$state", "Hold.reserved", "H1", BigDecimal.valueOf(30));
                    runtime.journal().seedCurrentValue("$state", "Hold.reserved", "H2", BigDecimal.valueOf(25));
                    assertTrue(observer.findCurrentValue("Account.available", "A-9").isEmpty());
                    call(runtime, mapper, "collect", "A-9");
                    assertEquals(0, BigDecimal.valueOf(50).compareTo(observer.findCurrentValue("Account.available", "A-9").orElseThrow()));
                    assertEquals(0, BigDecimal.ZERO.compareTo(observer.findCurrentValue("Hold.reserved", "H1").orElseThrow()));
                    assertEquals(0, BigDecimal.valueOf(5).compareTo(observer.findCurrentValue("Hold.reserved", "H2").orElseThrow()));
                    assertEquals(3, observer.findAll().size());
                }
                case "bound" -> {
                    runtime.journal().seedCurrentValue("$state", "Account.available", "A-1", BigDecimal.valueOf(40));
                    try { call(runtime, mapper, "fund", "A-1"); }
                    catch (RuntimeException rejected) { assertTrue(rejected.toString(), rejected.toString().contains("QUANTUM_BOUND")); }
                    assertEquals(0, observer.findAll().size());
                    assertEquals(0, BigDecimal.valueOf(40).compareTo(observer.findCurrentValue("Account.available", "A-1").orElseThrow()));
                    assertTrue(observer.findCurrentValue("Hold.reserved", "H1").isEmpty());
                }
                default -> throw new IllegalArgumentException(args[0]);
            }
        }

        private static Object call(GeneratedApp runtime, ObjectMapper mapper, String service, String account) throws Exception {
            var body = new java.util.HashMap<String, Object>();
            body.put("funding", Map.of("reference", "F-1"));
            body.put("account", Map.of("accountNo", account));
            body.put("holds", List.of(Map.of("holdNo", "H1", "amount", 30), Map.of("holdNo", "H2", "amount", 20)));
            var request = mapper.convertValue(body, Class.forName("generated.f.model."
                    + Character.toUpperCase(service.charAt(0)) + service.substring(1) + "Request"));
            return runtime.execute("f." + service, request);
        }
    }
}
