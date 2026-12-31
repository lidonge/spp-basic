package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ConcurrentSettleTsTargetTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void retriesAConflictAfterRollback() throws Exception {
        Path output = build(false);
        String service = Files.readString(output.resolve("src/service.ts"));
        assertTrue(service, service.contains("await optimisticStep(this.db, 3,"));
        assertTrue(service, service.contains("checkpointParticipants([counter, tick, event])"));
        requirePostgres();
        runPostgres(output, "concurrent-settle.test.ts", false);
    }

    @Test public void zeroBudgetAttemptsTheStepOnce() throws Exception {
        Path output = build(true);
        String service = Files.readString(output.resolve("src/service.ts"));
        assertFalse(service, service.contains("optimisticStep"));
        requirePostgres();
        runPostgres(output, "concurrent-settle.test.ts", true);
    }

    /** The emitted-code checks above always run; the suite needs PostgreSQL, so without it the test is reported as skipped. */
    private static void requirePostgres() {
        String database = System.getenv("SPP_TS_TEST_DATABASE_URL");
        org.junit.Assume.assumeTrue("SPP_TS_TEST_DATABASE_URL not set: the concurrent-settle suite needs PostgreSQL",
                database != null && !database.isBlank());
    }

    private Path build(boolean zeroBudget) throws Exception {
        Path fixture = Path.of("src/test/resources/concurrent-settle");
        Path source = temporary.newFolder("source").toPath();
        Files.copy(fixture.resolve("tally.spp"), source.resolve("tally.spp"));
        Files.copy(fixture.resolve("loop.spp"), source.resolve("loop.spp"));
        String app = Files.readString(fixture.resolve("tally.app"));
        if (zeroBudget) app = app.replace("\ntransactions { default", "\n@optimisticRetry(retries=\"0\") { }\ntransactions { default");
        Files.writeString(source.resolve("tally.app"), app);
        Files.writeString(source.resolve("tally.phy"), """
                domain tally;
                phy { environment testing {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "jdbc:postgresql://localhost/tally"; config driverClassName = "org.postgresql.Driver"; }
                    backend tallyDb { adapter localJdbc; at tallyResource; repository records;
                        config datasourceUrl = "jdbc:postgresql://localhost/tally"; config driverClassName = "org.postgresql.Driver"; }
                } }
                """);
        Path output = temporary.getRoot().toPath().resolve("generated");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--environment", "testing", "--out", output.toString()});
        Files.copy(fixture.resolve("concurrent-settle.test.ts"), output.resolve("concurrent-settle.test.ts"));
        return output;
    }

    static void runPostgres(Path output, String suite, boolean zeroBudget) throws Exception {
        String database = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (database == null) return;
        Path log = output.resolve("run.log");
        boolean tally = suite.equals("concurrent-settle.test.ts");
        var tests = new java.util.ArrayList<>(List.of("npm", "test", "--", suite));
        if (tally) tests.add("--reporter=verbose");
        for (var command : List.of(List.of("npm", "ci", "--no-audit", "--no-fund"),
                TsGeneratedProject.typeCheck(output), tests)) {
            var builder = new ProcessBuilder(command).directory(output.toFile()).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
            builder.environment().put("DATABASE_URL", database);
            builder.environment().put("SPP_RETRY_DISABLED", Boolean.toString(zeroBudget));
            var process = builder.start();
            if (!process.waitFor(5, TimeUnit.MINUTES)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                throw new AssertionError("Timed out: " + command + "\n" + Files.readString(log));
            }
            assertEquals(Files.readString(log), 0, process.exitValue());
        }
        if (tally) {
            String marker = "scenario-loop on PostgreSQL " + (zeroBudget ? "rollback" : "replay");
            String report = Files.readString(log);
            assertTrue(report, report.contains("a scenario loop commits each item once after replay"));
            assertTrue(report, report.contains("the second versioned write inside the loop conflicts"));
            System.out.println("[ts-nest] " + marker);
        }
        if (System.getenv("SPP_TS_TEST_LOG") != null) System.out.println(Files.readString(log));
    }
}
