package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The bound-rejection replay on spring-mybatis: a serial step that reads, computes and ends at a top-level transaction with a quantum
 * transfer is replayed after its transfer's bound rejected the move, within the optimistic-step budget. Only the transfer's own
 * rejection ({@code BusinessException.boundRejected()}) is replayed; a check that names the same code is not. The
 * emitted project test (src/test/resources/spring-mybatis/BoundedDrawSpringTest.java) injects a committed move between
 * the read and the transfer; it runs with -Dspp.spring.verifyGeneratedProjects=true.
 */
public class BoundedDrawSpringTargetTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path build(String annotation) throws Exception {
        Path source = temporary.newFolder().toPath();
        var fixtures = Path.of("src/test/resources/bounded-draw");
        Files.copy(fixtures.resolve("purse.spp"), source.resolve("purse.spp"));
        String app = Files.readString(fixtures.resolve("purse.app"));
        Files.writeString(source.resolve("purse.app"), annotation == null ? app
                : app.replace("\ntransactions { default", "\n" + annotation + "\ntransactions { default"));
        Files.writeString(source.resolve("purse.phy"), """
                domain purse;
                phy { environment testing {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "jdbc:h2:mem:purse"; config driverClassName = "org.h2.Driver"; config table = "records"; }
                    backend purseDb { adapter localJdbc; at purseResource; repository records; quantumStore q;
                        config datasourceUrl = "jdbc:h2:mem:purse"; config driverClassName = "org.h2.Driver"; }
                    quantumStore q { adapter jdbcQuantum; config datasourceUrl = "jdbc:h2:mem:purse"; config driverClassName = "org.h2.Driver";
                        config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore";
                        config journalTable = "journal"; config valueTable = "vals"; }
                } }
                """);
        Path out = temporary.newFolder().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        return out;
    }

    private static String file(Path out, String name) throws Exception {
        return Files.readString(out.resolve("src/main/java/com/servpp/generated/purse/" + name + ".java"));
    }

    @Test public void boundRejectedStepsReplayWithinTheDefaultBudget() throws Exception {
        Path out = build(null);
        String sweep = file(out, "SweepService");
        assertTrue(sweep, sweep.contains("conflict.isBoundRejection()"));
        assertTrue(sweep, sweep.contains("attempt >= 3"));
        assertTrue(sweep, sweep.contains("work.checkpoint(wallet, sink, ask)"));
        // The calculation that reads the wallet is inside the replayed step.
        assertTrue(sweep, sweep.indexOf("for (int attempt") < sweep.indexOf("BusinessRules.all(wallet, ask)"));
        // A whole-body transaction is opened for each attempt instead of held around the replay.
        String inside = file(out, "SpendInsideService");
        assertFalse(inside, inside.contains("@Transactional"));
        assertTrue(inside, inside.indexOf("for (int attempt") < inside.indexOf("transactions.required("));
        // The transfer raises the marked rejection; the business rejection of a check stays unmarked.
        String settlement = file(out, "SweepSettlement");
        assertTrue(settlement, settlement.contains("throw BusinessException.boundRejected();"));
        assertFalse(settlement, settlement.contains("new BusinessException(\"QUANTUM_BOUND_REJECTED\")"));
        // A step without a repository read (an insert) is never replayed.
        assertFalse(file(out, "OpenWalletService").contains("attempt"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            Path test = out.resolve("src/test/java/com/servpp/generated/purse/BoundedDrawSpringTest.java");
            Files.createDirectories(test.getParent());
            Files.copy(Path.of("src/test/resources/spring-mybatis/BoundedDrawSpringTest.java"), test);
            SpringTargetTest.verify(out);
        }
    }

    @Test public void zeroBudgetMakesOneAttempt() throws Exception {
        Path out = build("@optimisticRetry(retries=\"0\") { }");
        for (String name : new String[]{"SweepService", "SpendService", "SpendInsideService"})
            assertFalse(name, file(out, name).contains("attempt"));
        assertTrue(file(out, "SpendInsideService").contains("@Transactional"));
    }
}
