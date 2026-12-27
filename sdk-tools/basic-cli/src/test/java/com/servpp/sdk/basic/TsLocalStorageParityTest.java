package com.servpp.sdk.basic;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class TsLocalStorageParityTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void aPaymentIsReplayedAfterConnectionCleanupFails() throws Exception {
        Path fixture = Path.of("src/test/resources/ts-local-settlement");
        Path source = temporary.newFolder().toPath();
        for (String name : List.of("netting.spp", "netting.app"))
            Files.copy(fixture.resolve(name), source.resolve(name));
        Files.writeString(source.resolve("netting.phy"), Files.readString(fixture.resolve("netting.phy"))
                .replace("jdbc:h2:mem:netting;DB_CLOSE_DELAY=-1", "jdbc:postgresql://localhost/netting")
                .replace("org.h2.Driver", "org.postgresql.Driver"));
        Path output = emit(source, fixture, "develop");
        Files.copy(fixture.resolve("settlement-reply.test.ts"), output.resolve("test/settlement-reply.test.ts"));
        ConcurrentSettleTsTargetTest.runPostgres(output, "settlement-reply", false);
    }

    @Test public void sharedMemberUsesOneRowAndTransactionalLinks() throws Exception {
        Path fixture = Path.of("src/test/resources/ngr-gaps/members");
        Path output = emit(fixture, fixture, "testing");
        String service = Files.readString(output.resolve("src/service.ts"));
        String schema = Files.readString(output.resolve("schema.sql"));
        assertTrue(schema, schema.contains("CREATE TABLE \"SPP_HOLD\""));
        assertTrue(schema, schema.contains("SPP_ACCOUNT_HOLDS") && schema.contains("SPP_SCHEDULE_QUEUE"));
        assertTrue(service, service.contains("members.changeAccount_holds") && service.contains("finishMemberChanges(trx)"));
        runOnPostgres(output);
    }

    @Test public void explicitOrderKeyGuardsDirectScenarioEntry() throws Exception {
        Path fixture = Path.of("src/test/resources/order-key");
        Path output = emit(fixture.resolve("src"), fixture.resolve("tests"), "develop");
        String service = Files.readString(output.resolve("src/service.ts"));
        assertTrue(service, service.contains("withOrderKey(this.db,") && service.contains("delivery?.reference"));
        assertTrue(service, service.indexOf("withOrderKey(this.db,") < service.indexOf("await optimisticStep(this.db,"));
        assertTrue(Files.readString(output.resolve("schema.sql")).contains("CREATE TABLE IF NOT EXISTS SPP_ORDER_KEYS"));
        runOnPostgres(output);
    }

    @Test public void projectedOwnerLoadsMemberLinksEvenWithoutAnOwnerRow() throws Exception {
        Path fixture = Path.of("src/test/resources/ngr-gaps/projected-members");
        Path output = emit(fixture, fixture, "testing");
        String storage = Files.readString(output.resolve("src/domains/book/storage/Shelf.ts"));
        assertTrue(storage, storage.contains("if (!row) {\n    await members.loadShelf_queue(db, value);"));
        runOnPostgres(output);
    }

    private Path emit(Path source, Path tests, String environment) throws Exception {
        Path output = temporary.getRoot().toPath().resolve("nest");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--tests", tests.toString(), "--environment", environment, "--out", output.toString()});
        return output;
    }

    private static void runOnPostgres(Path project) throws Exception {
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url == null) return;
        Path log = project.resolve("verification.log");
        for (var command : List.of(List.of("npm", "ci", "--no-audit", "--no-fund"),
                TsGeneratedProject.typeCheck(project), List.of("npm", "test"))) {
            var builder = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
            builder.environment().put("DATABASE_URL", url);
            var process = builder.start();
            assertTrue("Timed out running " + command, process.waitFor(5, TimeUnit.MINUTES));
            assertEquals(Files.readString(log), 0, process.exitValue());
        }
    }
}
