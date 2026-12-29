package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The optimistic-step rule on spring-mybatis: an optimistic serial step (read, calculation, versioned write ending at a top-level
 * transaction) is replayed after a rolled-back PERSISTENCE_VERSION_CONFLICT, within the APP @optimisticRetry budget
 * (three by default). The emitted project test (src/test/resources/spring-mybatis/ConcurrentSettleSpringTest.java)
 * settles the concurrent-settle fixture from eight threads and injects one conflicting commit; it runs with
 * -Dspp.spring.verifyGeneratedProjects=true.
 */
public class ConcurrentSettleSpringTargetTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path source(String annotation) throws Exception {
        Path source = temporary.newFolder().toPath();
        var fixtures = Path.of("src/test/resources/concurrent-settle");
        Files.copy(fixtures.resolve("tally.spp"), source.resolve("tally.spp"));
        Files.copy(fixtures.resolve("loop.spp"), source.resolve("loop.spp"));
        String app = Files.readString(fixtures.resolve("tally.app"));
        Files.writeString(source.resolve("tally.app"), annotation == null ? app : app.replace("\ntransactions { default", "\n" + annotation + "\ntransactions { default"));
        Files.writeString(source.resolve("tally.phy"), """
                domain tally;
                phy { environment testing {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "jdbc:h2:mem:tally"; config driverClassName = "org.h2.Driver"; config table = "records"; }
                    backend tallyDb { adapter localJdbc; at tallyResource; repository records;
                        config datasourceUrl = "jdbc:h2:mem:tally"; config driverClassName = "org.h2.Driver"; }
                } }
                """);
        return source;
    }

    private Path build(Path source) throws Exception {
        Path out = temporary.newFolder().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        return out;
    }

    private static String service(Path out, String name) throws Exception {
        return Files.readString(out.resolve("src/main/java/com/servpp/generated/tally/" + name + "Service.java"));
    }

    @Test public void anonymousIndexesKeepTheOldOrdinalOnlyForUpgradeDetection() throws Exception {
        Path input = source(null);
        Path app = input.resolve("tally.app");
        Files.writeString(app, Files.readString(app).replace("index byOpen(Counter.open, Counter.code);",
                "index byOpen(Counter.open, Counter.code); index(Counter.hits, Counter.code);"));
        Path out = build(input);
        String ddl = Files.readString(out.resolve("src/main/resources/schema.sql"));
        assertTrue(ddl, ddl.contains("CREATE INDEX \"COUNTER_IDX_HITS_CODE\" ON \"COUNTER\""));
        assertFalse(ddl, ddl.contains("IDX_COUNTER_2"));
        String startup = Files.readString(out.resolve("src/main/java/com/servpp/generated/Application.java"));
        assertTrue(startup, startup.contains("'IDX_COUNTER_2'"));
        assertTrue(startup, startup.contains("'COUNTER_IDX_HITS_CODE'"));
    }

    @Test public void optimisticStepsReplayWithinTheDefaultBudget() throws Exception {
        Path out = build(source(null));
        String keyed = service(out, "SettleKeyed");
        assertTrue(keyed, keyed.contains("work.checkpoint(counter, tick)"));
        assertTrue(keyed, keyed.contains("\"PERSISTENCE_VERSION_CONFLICT\".equals(conflict.getMessage())"));
        assertTrue(keyed, keyed.contains("attempt >= 3"));
        assertTrue(keyed, keyed.contains("TransactionSynchronizationManager.isActualTransactionActive()"));
        // The read inside the transaction is replayed too: the scenario no longer holds a transaction of its own.
        String inside = service(out, "SettleInside");
        assertFalse(inside, inside.contains("@Transactional"));
        assertTrue(inside, inside.contains("attempt >= 3"));
        assertTrue(inside, inside.indexOf("for (int attempt") < inside.indexOf("transactions.required("));
        // A step without a repository read (an insert) is never replayed.
        assertFalse(service(out, "Open").contains("attempt"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            Path test = out.resolve("src/test/java/com/servpp/generated/tally/ConcurrentSettleSpringTest.java");
            Files.createDirectories(test.getParent());
            Files.copy(Path.of("src/test/resources/spring-mybatis/ConcurrentSettleSpringTest.java"), test);
            SpringTargetTest.verify(out);
            String log = Files.readString(out.resolve("verify.log"));
            assertTrue(log, log.contains("scenario-loop replay on H2"));
            if (System.getenv("SPP_TS_TEST_DATABASE_URL") != null)
                assertTrue(log, log.contains("scenario-loop replay on PostgreSQL"));
            log.lines().filter(line -> line.startsWith("scenario-loop replay on "))
                    .forEach(line -> System.out.println("[spring-mybatis] " + line));
        }
    }

    @Test public void appBudgetSetsTheRetriesAndZeroDisablesReplay() throws Exception {
        String one = service(build(source("@optimisticRetry(retries=\"1\") { }")), "SettleKeyed");
        assertTrue(one, one.contains("attempt >= 1"));
        for (String name : List.of("SettleKeyed", "SettleInside")) {
            String none = service(build(source("@optimisticRetry(retries=\"0\") { }")), name);
            assertFalse(none, none.contains("attempt"));
        }
        assertEquals(true, service(build(source("@optimisticRetry(retries=\"0\") { }")), "SettleInside").contains("@Transactional"));
    }
}
