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
        paymentSuite(false);
    }

    @Test public void aBusinessReplayReservesTheNewSerialBeyondTheWindow() throws Exception {
        paymentSuite(true);
    }

    private void paymentSuite(boolean scoped) throws Exception {
        Path fixture = Path.of("src/test/resources/ts-local-settlement");
        Path source = temporary.newFolder().toPath();
        for (String name : List.of("netting.spp", "netting.app"))
            Files.copy(fixture.resolve(name), source.resolve(name));
        if (scoped) {
            Path file = source.resolve("netting.spp");
            Files.writeString(file, Files.readString(file)
                    .replace("Scenario payThroughTransit", """
                            Enum Rej { BAD }
                            atomic check positive(Payment) { require(payment.amount > 0, Rej.BAD); }
                            Scenario payThroughTransit""")
                    .replace("    transaction {", "    positive;\n    transaction {"));
        }
        Files.writeString(source.resolve("netting.phy"), Files.readString(fixture.resolve("netting.phy"))
                .replace("jdbc:h2:mem:netting;DB_CLOSE_DELAY=-1", "jdbc:postgresql://localhost/netting")
                .replace("org.h2.Driver", "org.postgresql.Driver"));
        Path output = emit(source, fixture, "develop");
        Files.copy(fixture.resolve("settlement-reply.test.ts"), output.resolve("test/settlement-reply.test.ts"));
        ConcurrentSettleTsTargetTest.runPostgres(output, "settlement-reply", false);
    }

    @Test public void aBranchCommitPreventsRedispatchAfterInterruption() throws Exception {
        Path orders = Path.of("src/test/resources/order-key/src");
        Path fixture = Path.of("src/test/resources/ts-local-settlement");
        Path source = temporary.newFolder().toPath();
        String rules = Files.readString(orders.resolve("orders.spp"));
        Files.writeString(source.resolve("orders.spp"), rules.substring(0, rules.indexOf("Scenario open"))
                .replace("String reference;", "String reference; boolean applyStock;") + """
                Scenario receive(Item, Delivery) {
                    findItem;
                    if (delivery.applyStock) {
                        addUnits;
                        transaction { updateItem; }
                    }
                    transaction { insertDelivery; }
                }
                """);
        String app = Files.readString(orders.resolve("orders.app"));
        String netting = Files.readString(fixture.resolve("netting.app"));
        Files.writeString(source.resolve("orders.app"), app.substring(0, app.indexOf("@idempotencyResult"))
                + netting.substring(netting.indexOf("requests {"), netting.indexOf("tables entities")) + """
                tables contracts { table DELIVERIES(Delivery) { primarykey(Delivery.reference); } }
                scope { local(in requestContext, out responseContext) {
                    duplicate key(delivery.reference) facts(item.code, delivery.units, delivery.applyStock) receive;
                } }
                web { expose receive; }
                """);
        Files.writeString(source.resolve("orders.phy"), Files.readString(orders.resolve("orders.phy"))
                .replace("jdbc:h2:mem:orders;DB_CLOSE_DELAY=-1", "jdbc:postgresql://localhost/orders")
                .replace("org.h2.Driver", "org.postgresql.Driver"));
        Files.writeString(source.resolve("orders.spptest"), """
                domain orders;
                application warehouse;
                test "a delivery without a stock change" scenario receive {
                    given Item "item" { units = 0 }
                    request { item = { code = "item" }; delivery = { reference = "d"; units = 7; applyStock = false } }
                    expect accepted;
                }
                """);
        Path output = emit(source, source, "develop");
        Files.copy(fixture.resolve("branch-retry.test.ts"), output.resolve("test/branch-retry.test.ts"));
        ConcurrentSettleTsTargetTest.runPostgres(output, "branch-retry", false);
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

    private static final String RESERVED = "spp.rule.QUANTUM_AMOUNT_READS_POSITION";

    private static final String LEDGER_HEAD = """
            domain book;
            Entity Account { String code; quantum long free; Hold[] holds ordered by id unique; }
            Role Hold { business("Number") String id; quantum long reserved; }
            Role Move { String id; boolean fresh; long amount; }
            Contract Plan { String code; Move[] moves; }
            take Plan as Account { String code = code; }
            """;

    private static final String LEDGER_TAIL = """
            Scenario applyMoves(Account, Plan) {
                findAccount by plan;
                transaction { adjust bounds { account.free: [0, null]; account.holds.reserved: [0, null]; }; }
            }
            readonly Scenario inspect(Account, Plan) { findAccount by plan; }
            Scenario seed(Account, Plan) { transaction { insertAccount; } }
            """;

    private Path ledger(String update, String tests) throws Exception {
        Path source = temporary.newFolder().toPath();
        Files.copy(Path.of("src/test/resources/ngr-gaps/members/book.phy"), source.resolve("book.phy"));
        Files.writeString(source.resolve("book.spp"), LEDGER_HEAD + update + LEDGER_TAIL);
        Files.writeString(source.resolve("book.app"), """
                domain book;
                application bookApp { environment testing { deploy book; transactions { mode: LOCAL; resource: bookDb; } } }
                transactions { default at resource bookDb; }
                scope { local { adjust; applyMoves; inspect; seed; } }
                """);
        if (!tests.isEmpty())
            Files.writeString(source.resolve("book.spptest"), "domain book;\napplication bookApp;\n" + tests);
        return source;
    }

    private static final String READS_BALANCE = """
            quantum update adjust(Account, Plan) {
                for (Move m : plan.moves) {
                    Hold h = new Hold();
                    h.id = m.id;
                    account.holds += h;
                    %s
                }
            }
            """;

    /** Under the migration switch the amount may read a balance, but a member loop locks after it would read it. */
    @Test public void balanceDependentMemberAmountIsRefusedUnderTheMigrationSwitch() throws Exception {
        String previous = System.setProperty(RESERVED, "warning");
        try {
            for (String body : List.of("account.free -> h.reserved : account.free;",
                    "long x = account.free; account.free -> h.reserved : x;")) {
                Path source = ledger(READS_BALANCE.formatted(body), "");
                for (String target : List.of("ts-nest", "spring-mybatis")) {
                    try {
                        Main.run(new String[]{"build", "--target", target, "--source", source.toString(),
                                "--tests", source.toString(), "--environment", "testing", "--out",
                                temporary.getRoot().toPath().resolve("refused-" + target).toString()});
                        org.junit.Assert.fail(target + " accepted: " + body);
                    } catch (Exception refused) {
                        assertTrue(target + " " + body + ": " + refused, String.valueOf(refused.getMessage())
                                .contains("balance-dependent collection quantum transfer"));
                    }
                }
            }
        } finally {
            if (previous == null) System.clearProperty(RESERVED); else System.setProperty(RESERVED, previous);
        }
    }

    private static final String REASSIGNED = """
            quantum update adjust(Account, Plan) {
                for (Move m : plan.moves) {
                    if (m.fresh) {
                        Hold h = new Hold();
                        h.id = m.id;
                        account.holds += h;
                        account.free -> h.reserved : m.amount;
                    } else {
                        Hold h = account.holds[id == m.id].first;
                        if (h != null) {
                            h.reserved -> account.free : m.amount;
                            account.holds -= h;
                            h = account.holds.first;
                        }
                    }
                }
            }
            """;

    private static final String REASSIGNED_TESTS = """
            test "reassign member local after transfer or removal" scenario applyMoves {
                given Account "A" { code = "A"; free = 10 }
                request applyMoves { plan = { code = "A"; moves = [
                    { id = "X"; fresh = true; amount = 5 }, { id = "Y"; fresh = true; amount = 3 }] } }
                expect accepted;
                expect Account "A".free == 2;
                request applyMoves { plan = { code = "A"; moves = [{ id = "Y"; fresh = false; amount = 3 }] } }
                expect accepted;
                expect Account "A".free == 5;
                request inspect { plan = { code = "A" } }
                expect reply.account.holds.size == 1;
                expect reply.account.holds[0].id == "X";
                expect reply.account.holds[0].reserved == 5;
            }
            """;

    @Test public void reassignMemberLocalAfterTransferOrRemoval() throws Exception {
        Path source = ledger(REASSIGNED, REASSIGNED_TESTS);
        runOnPostgres(emit(source, source, "testing"));
        Path spring = temporary.getRoot().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--tests", source.toString(), "--environment", "testing", "--out", spring.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(spring);
    }

    @Test public void nativeReassignMemberLocalAfterTransferOrRemoval() throws Throwable {
        Path source = ledger(REASSIGNED, REASSIGNED_TESTS);
        var output = temporary.getRoot().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(),
                "--environment", "testing"});
        var suite = source.resolve("book.spptest");
        var generated = com.servpp.lang.test.SppTestCompiler.compile(suite.getFileName().toString(), Files.readString(suite));
        var testJava = temporary.newFile(generated.className() + ".java").toPath();
        Files.writeString(testJava, generated.javaSource());
        var classes = temporary.newFolder().toPath();
        String classpath = System.getProperty("java.class.path");
        var arguments = new java.util.ArrayList<>(List.of("-classpath", classpath, "-d", classes.toString(), testJava.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        var diagnostics = new java.io.ByteArrayOutputStream();
        assertEquals(diagnostics.toString(), 0, javax.tools.ToolProvider.getSystemJavaCompiler()
                .run(null, diagnostics, diagnostics, arguments.toArray(String[]::new)));
        var urls = new java.util.ArrayList<>(List.of(classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()));
        for (String entry : classpath.split(java.io.File.pathSeparator)) urls.add(new java.io.File(entry).toURI().toURL());
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        try (var loader = new java.net.URLClassLoader(urls.toArray(java.net.URL[]::new), ClassLoader.getPlatformClassLoader())) {
            thread.setContextClassLoader(loader);
            var testClass = loader.loadClass(com.servpp.lang.test.SppTestCompiler.PACKAGE + "." + generated.className());
            var marker = loader.loadClass("org.junit.jupiter.api.Test").asSubclass(java.lang.annotation.Annotation.class);
            var test = testClass.getConstructor().newInstance();
            int executed = 0;
            for (var method : testClass.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(marker)) continue;
                method.setAccessible(true);
                try {
                    method.invoke(test);
                } catch (java.lang.reflect.InvocationTargetException failure) {
                    throw failure.getCause();
                }
                executed++;
            }
            assertEquals(1, executed);
        } finally {
            thread.setContextClassLoader(previous);
        }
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
        String cases = Files.readString(output.resolve("test/database-case.ts"));
        assertEquals(cases, background ? 1 : 0, cases.split(java.util.regex.Pattern.quote("await awaitInserts(this.db);"), -1).length - 1);
        if (background) Files.copy(Path.of("src/test/resources/durable-inserts.test.ts"),
                output.resolve("test/durable-inserts.test.ts"));
        runOnPostgres(output);
    }

    @Test public void unhostedGroupRunsTheSameLocalTransfers() throws Exception {
        Path source = boundMembers("push group Reservations services place, release;");
        Path fixture = Path.of("src/test/resources/ngr-gaps/members");
        Path spring = temporary.getRoot().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--tests", fixture.toString(), "--environment", "testing", "--out", spring.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(spring);
    }

    /** No environment, so no deployment and no transaction mode is declared: the group still runs in place. */
    @Test public void unhostedGroupWithoutADeclaredTransactionModeRunsLocally() throws Exception {
        Path fixture = Path.of("src/test/resources/ngr-gaps/members");
        Path source = temporary.newFolder().toPath();
        Files.copy(fixture.resolve("book.phy"), source.resolve("book.phy"));
        String spp = Files.readString(fixture.resolve("book.spp"));
        // The group's quantum updates are declared but called by no scenario: a bounded call needs a transaction block.
        Files.writeString(source.resolve("book.spp"), spp.substring(0, spp.indexOf("Scenario openHold(")) + """
                readonly Scenario inspectBook(Account, Schedule, Request) {
                    findAccount by request; findSchedule by expiry.code = "Q";
                }
                """);
        Files.writeString(source.resolve("book.app"), """
                domain book;
                application bookApp { deploy book; }
                transactions { default at resource bookDb; }
                quantumStore q { attribute Account.free account Account.code; attribute Hold.reserved; }
                scope { local { number(Hold.eventNo, "EV") place; inspectBook; insertAccount; insertSchedule; } }
                push group Reservations services place, release;
                """);
        Files.writeString(source.resolve("book.spptest"), """
                domain book;
                application bookApp;
                test "An account is read back" scenario inspectBook {
                    given Account "G" { code = "G"; free = 10 }
                    given Schedule "Q" { code = "Q" }
                    request { request = { code = "G" } }
                    expect accepted;
                    expect reply.account.holds.size == 0;
                }
                """);
        Path spring = temporary.getRoot().toPath().resolve("spring-no-mode");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--tests", source.toString(), "--environment", "testing", "--out", spring.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(spring);
        runOnPostgres(emit(source, source, "testing"));
    }

    /** Guard: a declared distributed environment mode is never replaced by the local fallback, whatever the group says. */
    @Test public void explicitDistributedModeStillRefusesAnUnhostedGroupOnSpring() throws Exception {
        Path fixture = Path.of("src/test/resources/ngr-gaps/members");
        for (String mode : List.of("AT")) {
            Path source = temporary.newFolder().toPath();
            Files.copy(fixture.resolve("book.spp"), source.resolve("book.spp"));
            Files.writeString(source.resolve("book.phy"), Files.readString(fixture.resolve("book.phy"))
                    .replace("repository records; quantumStore q;", "repository records; quantum q;"));
            Files.writeString(source.resolve("book.app"), Files.readString(fixture.resolve("book.app"))
                    .replace("mode: LOCAL;", "mode: " + mode + ";") + "\npush group Reservations services place, release;\n");
            Path spring = temporary.getRoot().toPath().resolve("spring-" + mode);
            var failure = org.junit.Assert.assertThrows(com.servpp.sdk.CompilationException.class, () -> Main.run(new String[]{
                    "build", "--target", "spring-mybatis", "--source", source.toString(),
                    "--tests", fixture.toString(), "--environment", "testing", "--out", spring.toString()}));
            assertEquals(mode, "SPRING_TARGET_UNSUPPORTED", failure.code());
            org.junit.Assert.assertTrue(failure.getMessage(), failure.getMessage().contains("push groups"));
            org.junit.Assert.assertFalse(mode, Files.exists(spring));
        }
    }

    @Test public void boundQueueKeepsTheSharedMemberOrderAndIdentity() throws Exception {
        boundMembers("bind Schedule.queue implementation \"spp.lib.LinkedOrderedQueue\" { };");
    }

    private Path boundMembers(String declaration) throws Exception {
        Path fixture = Path.of("src/test/resources/ngr-gaps/members");
        Path source = temporary.newFolder().toPath();
        for (String name : List.of("book.spp", "book.phy"))
            Files.copy(fixture.resolve(name), source.resolve(name));
        Files.writeString(source.resolve("book.app"), Files.readString(fixture.resolve("book.app"))
                + "\n" + declaration + "\n");
        runOnPostgres(emit(source, fixture, "testing"));
        return source;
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
