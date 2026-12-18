package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BoundedDrawTsTargetTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void quantumStepsReplayWithinTheDefaultBudget() throws Exception {
        Path out = build(false);
        String service = Files.readString(out.resolve("src/service.ts"));
        String sweep = method(service, "sweep");
        assertTrue(sweep, sweep.contains("await optimisticStep(this.db, 3,"));
        assertTrue(sweep, sweep.contains("checkpointParticipants([wallet, sink, ask])"));
        assertTrue(sweep, sweep.indexOf("await optimisticStep(") < sweep.indexOf("$rules.all(wallet, ask)"));
        assertTrue(sweep, sweep.indexOf("$rules.all(wallet, ask)") < sweep.indexOf("await $transaction("));
        assertTrue(service, method(service, "spendInside").contains("await optimisticStep(this.db, 3,"));
        assertFalse(service, method(service, "openWallet").contains("optimisticStep"));
        ConcurrentSettleTsTargetTest.runPostgres(out, "bounded-draw.test.ts", false);
    }

    @Test public void zeroBudgetAttemptsTheStepOnce() throws Exception {
        Path out = build(true);
        String service = Files.readString(out.resolve("src/service.ts"));
        assertFalse(service, service.contains("optimisticStep"));
        ConcurrentSettleTsTargetTest.runPostgres(out, "bounded-draw.test.ts", true);
    }

    private static String method(String service, String name) {
        int start = service.indexOf("\n  async " + name + "(");
        int next = service.indexOf("\n  async ", start + 1);
        return service.substring(start, next < 0 ? service.length() : next);
    }

    private Path build(boolean zeroBudget) throws Exception {
        Path fixture = Path.of("src/test/resources/bounded-draw");
        Path source = temporary.newFolder("source").toPath();
        Files.copy(fixture.resolve("purse.spp"), source.resolve("purse.spp"));
        String app = Files.readString(fixture.resolve("purse.app"));
        if (zeroBudget) app = app.replace("\ntransactions { default", "\n@optimisticRetry(retries=\"0\") { }\ntransactions { default");
        Files.writeString(source.resolve("purse.app"), app);
        Files.writeString(source.resolve("purse.phy"), """
                domain purse;
                phy { environment testing {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "jdbc:postgresql://localhost/purse"; config driverClassName = "org.postgresql.Driver"; }
                    backend purseDb { adapter localJdbc; at purseResource; repository records; quantumStore q;
                        config datasourceUrl = "jdbc:postgresql://localhost/purse"; config driverClassName = "org.postgresql.Driver"; }
                    quantumStore q { adapter jdbcQuantum; config datasourceUrl = "jdbc:postgresql://localhost/purse";
                        config driverClassName = "org.postgresql.Driver";
                        config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore";
                        config journalTable = "journal"; config valueTable = "vals"; }
                } }
                """);
        Path out = temporary.getRoot().toPath().resolve("generated");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        Files.copy(fixture.resolve("bounded-draw.test.ts"), out.resolve("bounded-draw.test.ts"));
        return out;
    }
}
