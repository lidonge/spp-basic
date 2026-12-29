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

    @Test public void memberLoopSelectsTheBranchBeforeLockingAndAppliesOneNetChange() throws Exception {
        Path source = temporary.newFolder().toPath();
        Files.copy(Path.of("src/test/resources/ngr-gaps/members/book.phy"), source.resolve("book.phy"));
        Files.writeString(source.resolve("book.spp"), """
                domain book;
                Entity Account { String code; quantum long free; Hold[] holds ordered by id unique; }
                Role Hold { business("Number") String id; quantum long reserved; }
                Role Move { String id; boolean fresh; long amount; }
                Contract Plan { String code; Move[] moves; }
                take Plan as Account { String code = code; }
                quantum update adjust(Account, Plan) {
                    for (Move m : plan.moves) {
                        if (m.fresh) {
                            Hold h = new Hold();
                            h.id = m.id;
                            account.holds += h;
                            long x = m.amount;
                            account.free -> h.reserved : x;
                            x = x + 100;
                        } else {
                            Hold h = account.holds[id == m.id].first;
                            if (m.amount > 0) { h.reserved -> account.free : m.amount; }
                        }
                    }
                }
                Scenario applyMoves(Account, Plan) {
                    findAccount by plan;
                    transaction { adjust bounds { account.free: [0, null]; account.holds.reserved: [0, null]; }; }
                }
                readonly Scenario inspect(Account, Plan) { findAccount by plan; }
                Scenario seed(Account, Plan) { transaction { insertAccount; } }
                """);
        Files.writeString(source.resolve("book.app"), """
                domain book;
                application bookApp { environment testing { deploy book; transactions { mode: LOCAL; resource: bookDb; } } }
                transactions { default at resource bookDb; }
                scope { local { adjust; applyMoves; inspect; seed; } }
                """);
        Files.writeString(source.resolve("book.spptest"), """
                domain book;
                application bookApp;
                test "a later assignment cannot change a staged transfer" scenario applyMoves {
                    given Account "B" { code = "B"; free = 105 }
                    request applyMoves { plan = { code = "B"; moves = [
                        { id = "Z"; fresh = true; amount = 5 }] } }
                    expect accepted;
                    expect Account "B".free == 100;
                    request inspect { plan = { code = "B" } }
                    expect reply.account.holds[0].reserved == 5;
                }
                test "branch-local member, skipped missing leg and rollback" scenario applyMoves {
                    given Account "A" { code = "A"; free = 3 }
                    request applyMoves { plan = { code = "A"; moves = [
                        { id = "X"; fresh = true; amount = 5 }, { id = "X"; fresh = false; amount = 2 },
                        { id = "absent"; fresh = false; amount = 0 }] } }
                    expect accepted;
                    expect Account "A".free == 0;
                    request applyMoves { plan = { code = "A"; moves = [
                        { id = "Y"; fresh = true; amount = 1 }, { id = "X"; fresh = false; amount = 4 }] } }
                    expect rejected QUANTUM_BOUND_REJECTED;
                    request inspect { plan = { code = "A" } }
                    expect reply.account.holds.size == 1;
                    expect reply.account.holds[0].reserved == 3;
                }
                """);
        runOnPostgres(emit(source, source, "testing"));
        Path spring = temporary.getRoot().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--tests", source.toString(), "--environment", "testing", "--out", spring.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(spring);
    }

    @Test public void ordinaryInsert() throws Exception {
        insert(false);
    }

    @Test public void durableInsert() throws Exception {
        insert(true);
    }

    private void insert(boolean background) throws Exception {
        Path source = SpringTargetTest.numberedTickets(temporary);
        Files.writeString(source.resolve("tickets.spptest"), """
                domain transfercase;
                application transferApp;
                test "ticket is stored" scenario register {
                    request { ticket = { code = "T1"; title = "one" } }
                    expect accepted;
                    expect Ticket "T1".title == "one";
                }
                """);
        if (background) {
            Path phy = source.resolve("tickets.phy");
            Files.writeString(phy, Files.readString(phy).replace("phy {", """
                    phy {
                        technical service background {
                            implementation: "com.servpp.service.technical.DurableAsyncService";
                            config fsync = "${spp.async.fsync:true}";
                        }
                    """));
            Files.writeString(source.resolve("tickets.app"), """
                    technical services { background; }
                    intercept issue { before: background; }
                    """, java.nio.file.StandardOpenOption.APPEND);
        }
        Path output = emit(source, source, "develop");
        if (background) Files.copy(Path.of("src/test/resources/durable-inserts.test.ts"),
                output.resolve("test/durable-inserts.test.ts"));
        runOnPostgres(output);
    }

    @Test public void unhostedGroupRunsTheSameLocalTransfers() throws Exception {
        boundMembers("push group Reservations services place, release;");
    }

    @Test public void boundQueueKeepsTheSharedMemberOrderAndIdentity() throws Exception {
        boundMembers("bind Schedule.queue implementation \"spp.lib.LinkedOrderedQueue\" { };");
    }

    private void boundMembers(String declaration) throws Exception {
        Path fixture = Path.of("src/test/resources/ngr-gaps/members");
        Path source = temporary.newFolder().toPath();
        for (String name : List.of("book.spp", "book.phy"))
            Files.copy(fixture.resolve(name), source.resolve(name));
        Files.writeString(source.resolve("book.app"), Files.readString(fixture.resolve("book.app"))
                + "\n" + declaration + "\n");
        runOnPostgres(emit(source, fixture, "testing"));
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
        System.out.println("Verifying generated storage on PostgreSQL");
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
