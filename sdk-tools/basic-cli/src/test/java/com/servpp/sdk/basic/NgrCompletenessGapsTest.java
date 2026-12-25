package com.servpp.sdk.basic;

import com.servpp.lang.test.SppTestCompiler;
import com.servpp.sdk.CompilationException;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Generator completeness gaps (no language change): a LOCAL checked block that calls APP-bound checks and writes in
 * branches runs on a generated LocalTx (a failing check rolls back the writes); an APP-bound read of another domain
 * inside a block joins the block's connection and sees its writes; a by-constant names a result column
 * through the type the receiver is taken from; an APP repository read keyed by the elements of a collection locks each
 * element's row; a scenario with more callees than the JVM parameter limit is wired through generated holders. Native runs them; Spring and TypeScript run or refuse them with their documented target errors.
 */
public class NgrCompletenessGapsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static Path fixture(String name) { return Path.of("src", "test", "resources", "ngr-gaps", name).toAbsolutePath(); }

    private String springSources(String fixture) throws Exception {
        var root = temporary.getRoot().toPath().resolve(fixture + "-spring-mybatis/src/main/java");
        var code = new StringBuilder();
        try (var files = Files.walk(root)) {
            for (var file : files.filter(path -> path.toString().endsWith(".java")).toList())
                code.append(Files.readString(file));
        }
        return code.toString();
    }

    @Test public void storedMembersOnPlayedAndProjectedRoles() throws Throwable {
        var input = fixture("projected-members");
        assertEquals(1, runNativeSuite(input, input.resolve("book.spptest")));
        var source = temporary.getRoot().toPath().resolve("generated-projected-members/src/main/java/com/servpp/generated/book/service");
        var find = Files.readString(source.resolve("SimpleFindSource.java"));
        assertTrue(find, find.contains("JdbcMembers.accessed(v.getItems())"));
        assertTrue(find, find.contains("$sppBindItem($m,"));
        assertEquals("ok", build("projected-members", "spring-mybatis"));
        String code = springSources("projected-members");
        // A take copies a list fact by value, as native ParticipantCopies.copyFacts does (pftake).
        assertTrue(code.replaceAll("\\s+", "").contains(".setLabels(SppParticipants.hydrateCopy(null,sppTakeSource.getLabels()))"));
        assertTrue(code.contains(".setRank(sppTakeSource.getRank())"));
        assertTrue(code.contains("participant.setFree(row.getFree())"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects"))
            verify(temporary.getRoot().toPath().resolve("projected-members-spring-mybatis"));
    }

    /**
     * Another domain's play of an Entity with a collection: without the element type in the consumer domain the collection
     * stays with the owner and the generated project compiles; with a consumer Block of the same name it is inherited and
     * read as before (review cases E1, E2 and E5).
     */
    @Test public void otherDomainPlayOfACollection() throws Throwable {
        var owner = fixture("play-collection-owner");
        assertEquals(1, runNativeSuite(owner, owner.resolve("a/owner.spptest")));
        String model = "src/main/java/com/servpp/generated/b/model/Payer.java";
        var skipped = Files.readString(temporary.getRoot().toPath().resolve("generated-play-collection-owner").resolve(model));
        assertFalse(skipped, skipped.contains("Block"));
        var declared = fixture("play-collection");
        assertEquals(1, runNativeSuite(declared, declared.resolve("a/a.spptest")));
        var inherited = Files.readString(temporary.getRoot().toPath().resolve("generated-play-collection").resolve(model));
        assertTrue(inherited, inherited.contains("List<@Valid Block> blocks"));
    }

    @Test public void memberChangedAfterAppendIsStoredNative() throws Throwable {
        assertEquals(10, runNativeSuite(fixture("member-loop-update"), fixture("member-loop-update").resolve("nb.spptest")));
    }

    @Test public void memberChangedAfterAppendIsStoredSpring() throws Exception {
        spring("member-loop-update", "", "mlu-spring");
    }

    /** A collection kept in the owner row gives the same result as a member table for bump; saveBook. */
    @Test public void memberChangedBeforeOwnerUpdateIsLayoutNeutral() throws Throwable {
        assertEquals(1, runNativeSuite(fixture("member-loop-embedded"), fixture("member-loop-embedded").resolve("nb.spptest")));
        spring("member-loop-embedded", "", "mle-spring");
    }

    /** An owner inserted in the call: members it holds or appends are stored, later changes by its update (native). */
    @Test public void createdOwnerStoresItsMembersNative() throws Throwable {
        assertEquals(5, runNativeSuite(fixture("member-loop-created"), fixture("member-loop-created").resolve("nb.spptest")));
    }

    @Test public void createdOwnerStoresItsMembersSpring() throws Exception {
        spring("member-loop-created", "", "mlc-spring");
    }

    /** No implicit save at commit: without an owner update only the append itself is stored (native; Spring refuses these transactions). */
    @Test public void withoutOwnerUpdateOnlyTheAppendIsStoredNative() throws Throwable {
        assertEquals(2, runNativeSuite(fixture("member-loop-nowrite"), fixture("member-loop-nowrite").resolve("nb.spptest")));
        var error = assertThrows(CompilationException.class, () -> Main.run(new String[]{"build", "--target", "spring-mybatis",
                "--source", fixture("member-loop-nowrite").toString(), "--out", temporary.getRoot().toPath().resolve("nowrite-spring").toString(),
                "--environment", "testing"}));
        assertTrue(error.getMessage(), error.getMessage().contains("spring-mybatis does not support transaction mode"));
    }

    /** A member copy changed and moved under a second owner is stored once, by the owner update (native and Spring). */
    @Test public void movedMemberCopyIsStoredOnceUnderBothOwners() throws Throwable {
        assertEquals(1, runNativeSuite(fixture("member-move"), fixture("member-move").resolve("nb.spptest")));
        spring("member-move", "", "mm-spring");
    }

    /** One stored member reached from two owners; a new object with a stored key never overwrites the stored row. */
    @Test public void sharedMemberKeyNative() throws Throwable {
        assertEquals(4, runNativeSuite(fixture("member-share"), fixture("member-share").resolve("native/nb.spptest")));
    }

    @Test public void sharedMemberKeySpring() throws Exception {
        spring("member-share", "spring", "ms-spring");
    }

    /**
     * ts-nest refuses the local member objects of the suites above (TS_TARGET_UNSUPPORTED): the same cases in member
     * literals, on all three targets. TS runs on PostgreSQL when SPP_TS_TEST_DATABASE_URL is set.
     */
    @Test public void storedMembersInLiteralsOnEveryTarget() throws Throwable {
        assertEquals(7, runNativeSuite(fixture("member-ts"), fixture("member-ts").resolve("native/nb.spptest")));
        spring("member-ts", "shared", "mt-spring");
        ts("member-ts", "shared", 7);
    }

    /** The same member forms with a system-wide key (APP role key): a stored key under another owner is refused, under another collection kept. */
    @Test public void systemWideKeyStoredMembersOnEveryTarget() throws Throwable {
        assertEquals(2, runNativeSuite(fixture("member-ts-global"), fixture("member-ts-global").resolve("native/nb.spptest")));
        spring("member-ts-global", "shared", "mtg-spring");
        ts("member-ts-global", "shared", 2);
    }

    /** A system-wide key whose member row has only the key column: the generated store and the refusal still work on every target. */
    @Test public void systemWideKeyKeyOnlyMembersOnEveryTarget() throws Throwable {
        assertEquals(2, runNativeSuite(fixture("member-ts-keyonly"), fixture("member-ts-keyonly").resolve("nb.spptest")));
        spring("member-ts-keyonly", "", "mtk-spring");
        ts("member-ts-keyonly", "", 2);
    }

    private void ts(String name, String tests, int passed) throws Exception {
        var source = temporary.newFolder(name + "-ts").toPath();
        for (String file : List.of("nb.spp", "nb.app", "nb.phy")) Files.copy(fixture(name).resolve(file), source.resolve(file));
        Files.copy(fixture(name).resolve(tests.isEmpty() ? "nb.spptest" : tests + "/nb.spptest"), source.resolve("nb.spptest"));
        var output = temporary.getRoot().toPath().resolve(name + "-ts-out");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--out", output.toString(),
                "--environment", "testing"});
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url != null) FailRestoreTsTargetTest.run(output, url, name, passed);
    }

    private void spring(String name, String tests, String out) throws Exception {
        var output = temporary.getRoot().toPath().resolve(out);
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture(name).toString(),
                "--tests", (tests.isEmpty() ? fixture(name) : fixture(name).resolve(tests)).toString(), "--out", output.toString(),
                "--environment", "testing"});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    @Test public void storedMembersAndBoundsNative() throws Throwable {
        assertEquals(6, runNativeSuite(fixture("members"), fixture("members").resolve("book.spptest")));
    }

    @Test public void storedMembersAndBoundsSpring() throws Exception {
        assertEquals("ok", build("members", "spring-mybatis"));
        var output = temporary.getRoot().toPath().resolve("members-spring-mybatis");
        var ddl = Files.readString(output.resolve("src/main/resources/schema.sql"));
        assertTrue(ddl.contains("SPP_ACCOUNT_HOLDS_ord"));
        assertTrue(ddl.contains("SPP_SCHEDULE_QUEUE_ord"));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            var sources = new StringBuilder();
            for (var file : files.filter(f -> f.toString().endsWith(".java")).toList()) sources.append(Files.readString(file));
            assertTrue(sources.toString().contains("SppMembers.findByKey("));
        }
        // D-NGR-NOGENERIC (item 4): the functions of a member collection are built once per store, not per read.
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            for (var file : files.filter(f -> f.getFileName().toString().endsWith("Store.java")).toList()) {
                String store = Files.readString(file);
                if (!store.contains("new SppMembers<")) continue;
                assertTrue(store, store.contains("private SppMembers.Shape<"));
                assertFalse(store, store.replaceAll("\\s+", " ").matches("(?s).*new SppMembers<\\w+>\\([^;]*->.*"));
            }
        }
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    @Test public void memberLoopsSharePositionsAndKeepDeclaredFacts() throws Throwable {
        var source = temporary.newFolder("member-loops").toPath();
        Files.copy(fixture("members").resolve("book.phy"), source.resolve("book.phy"));
        Files.writeString(source.resolve("book.app"), """
                domain book;
                application bookApp { environment testing { deploy book; transactions { mode: LOCAL; resource: bookDb; } } }
                transactions { default at resource bookDb; }
                scope { local { reservePlan; reserveCopies; release; inspect; seed; } }
                """);
        Files.writeString(source.resolve("book.spp"), """
                domain book;
                Entity Account { String code; quantum long free; Hold[] holds ordered by id unique; }
                Role Hold short hold, holds { String id; long period; boolean fresh; quantum long amount; }
                Role Plan short plan, plans { String id; long period; boolean fresh; long refund; }
                take Plan as Hold { String id = id; long period = period; }
                Contract Request { String code; String[] ids; }
                take Request as Account { String code = code; }
                atomic calculate prepare(Account, Request, Plan[]) {
                    for (String k : request.ids) {
                        Hold h = account.holds[id == k].first;
                        plans += { id: k, period: 7, fresh: h == null, refund: h == null ? 0 : h.amount };
                    }
                }
                quantum update place(Account, Plan[]) {
                    for (Plan p : plans) {
                        if (p.fresh) {
                            Hold h = new Hold();
                            h.id = p.id;
                            h.period = p.period;
                            account.holds += h;
                            account.free -> h.amount : 1;
                        } else {
                            Hold h = account.holds[id == p.id].first;
                            account.free -> h.amount : 1;
                        }
                    }
                }
                quantum update refund(Account, Plan[]) {
                    for (Plan p : plans) {
                        Hold h = account.holds[id == p.id].first;
                        h.amount -> account.free : p.refund;
                        account.holds -= h;
                    }
                }
                atomic calculate copies(Account, Request, Hold[]) {
                    for (String k : request.ids) {
                        Hold h = account.holds[id == k].first;
                        if (h != null) { holds += h; }
                        else { holds += { id: k, period: 7, fresh: true }; }
                        Hold c = holds[id == k].one;
                        c.fresh = h == null;
                    }
                }
                quantum update placeCopies(Account, Hold[]) {
                    for (Hold h : holds) {
                        if (h.fresh) { account.holds += h; }
                        account.free -> h.amount : 1;
                    }
                }
                Scenario reservePlan(Account, Request, Plan[]) {
                    findAccount by request; prepare;
                    transaction { place bounds { account.free: [0, null]; account.holds.amount: [0, 2]; }; }
                }
                Scenario reserveCopies(Account, Request, Hold[]) {
                    findAccount by request; copies;
                    transaction { placeCopies bounds { account.free: [0, null]; holds.amount: [0, 2]; }; }
                }
                Scenario release(Account, Request, Plan[]) { findAccount by request; prepare; transaction { refund bounds { account.holds.amount: [0, null]; }; } }
                readonly Scenario inspect(Account, Request) { findAccount by request; }
                Scenario seed(Account, Request) { transaction { insertAccount; } }
                """);
        var suite = source.resolve("book.spptest");
        var cases = new StringBuilder("domain book;\napplication bookApp;\n");
        for (var scenario : List.of("reservePlan", "reserveCopies")) cases.append("""
                test "%1$s opens, reuses, rolls back and removes" scenario %1$s {
                    given Account "A" { code = "A"; free = 5 }
                    request { request = { code = "A"; ids = ["a"] } }
                    expect accepted;
                    request %1$s { request = { code = "A"; ids = ["a", "b"] } }
                    expect accepted;
                    request %1$s { request = { code = "A"; ids = ["c", "a"] } }
                    expect rejected QUANTUM_BOUND_REJECTED;
                    request inspect { request = { code = "A" } }
                    expect reply.account.holds.size == 2;
                    expect reply.account.holds[0].period == 7;
                    expect reply.account.holds[0].amount == 2;
                    expect reply.account.holds[1].amount == 1;
                    request release { request = { code = "A"; ids = ["a", "b"] } }
                    expect accepted;
                    request inspect { request = { code = "A" } }
                    expect reply.account.holds.size == 0;
                    expect Account "A".free == 5;
                }
                """.formatted(scenario));
        Files.writeString(suite, cases);
        assertEquals(2, runNativeSuite(source, suite));
        var output = temporary.getRoot().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--tests", source.toString(), "--out", output.toString(), "--environment", "testing"});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
        var error = assertThrows(CompilationException.class, () -> Main.run(new String[]{"build", "--target", "ts-nest",
                "--source", source.toString(), "--out", temporary.getRoot().toPath().resolve("ts").toString(), "--environment", "testing"}));
        assertEquals("TS_TARGET_UNSUPPORTED", error.code());
        assertTrue(error.getMessage(), error.getMessage().contains("CalculationControl"));
    }

    @Test public void explicitMemberTableAndCollectionBindingOverrideTheDefaults() throws Throwable {
        var input = temporary.newFolder("bound").toPath();
        for (var file : List.of("book.app", "book.phy", "book.spp", "book.spptest"))
            Files.copy(fixture("members").resolve(file), input.resolve(file));
        Files.writeString(input.resolve("book.app"), """
                tables roles { table RESERVATIONS(Hold) { primarykey(Hold.eventNo); } }
                bind Schedule.queue implementation "spp.lib.LinkedOrderedQueue" { };
                """, java.nio.file.StandardOpenOption.APPEND);
        assertEquals(6, runNativeSuite(input, input.resolve("book.spptest")));
    }

    /** A number() on an implicit CRUD update is a diagnostic, not a compiler crash; on the appending service it works. */
    @Test public void numberOnAnImplicitUpdateIsADiagnosticNotACrash() throws Throwable {
        var output = temporary.getRoot().toPath().resolve("implicit-number");
        // The diagnostics go to the compiler worker's stderr: run the CLI as a process and read them.
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                System.getProperty("java.class.path"), "com.servpp.sdk.basic.Main", "generate", "--source",
                fixture("member-number-implicit").toString(), "--output", output.toString(), "--environment", "testing")
                .redirectErrorStream(true).start();
        String message = new String(process.getInputStream().readAllBytes());
        assertTrue(message, process.waitFor() != 0);
        assertTrue(message, message.contains("APP_MEMBER_NUMBER"));
        assertFalse(message, message.contains("NullPointerException"));
        assertEquals(1, runNativeSuite(fixture("member-number-attach"), fixture("member-number-attach").resolve("nb.spptest")));
    }

    /** A system-wide member key (number(...)) identifies the row by that key alone: reuse under another owner is refused, never aliased. Owner-scoped numbers: MemberOwnerIdentityTest. */
    @Test public void aMemberKeyAttachedUnderAnotherOwnerIsAnExplicitError() throws Throwable {
        assertEquals(2, runNativeSuite(fixture("member-owner-keys"), fixture("member-owner-keys").resolve("book.spptest")));
        assertEquals(2, runNativeSuite(fixture("member-owner-keys-numbered"), fixture("member-owner-keys-numbered").resolve("nb.spptest")));
    }

    /** A member that is its own entity, read by its own find, is the stored row, not a new object colliding on the key. */
    @Test public void aStoredEntityMemberFoundByItsOwnFindIsNotACollision() throws Throwable {
        assertEquals(1, runNativeSuite(fixture("member-entity-share"), fixture("member-entity-share").resolve("nb.spptest")));
    }

    @Test public void checkedLocalBlockRollsBackWritesWhenABoundCheckFails() throws Throwable {
        assertEquals(4, runNativeSuite(fixture("checked-local"), fixture("checked-local").resolve("desk.spptest")));
    }

    @Test public void byConstantNamesTheResultColumnThroughTheTakenType() throws Throwable {
        assertEquals(1, runNativeSuite(fixture("result-key"), fixture("result-key").resolve("links.spptest")));
    }

    @Test public void collectionReadKeyedByItsElementsLocksEachRow() throws Throwable {
        assertEquals(1, runNativeSuite(fixture("keyed-lock"), fixture("keyed-lock").resolve("recovery.spptest")));
    }

    @Test public void playedRowsAndAReferenceQueryReadTheSameProviderRow() throws Throwable {
        Path source = temporary.newFolder("played").toPath();
        Files.writeString(source.resolve("stock.spp"), """
                domain stock;
                Contract Search { String sku; }
                Entity Item { String sku; long qty; }
                atomic query lookup(Search, Item[]);
                Scenario stockUp(Search, Item) { transaction { insertItem; } }
                """);
        Files.writeString(source.resolve("stock.app"), """
                domain stock;
                tables entities { table ITEMS(Item) { primarykey(Item.sku); } }
                scope { local {
                    repository items where (sku == search.sku) lookup;
                    at resource(seatDb) persist item insert keys (sku) insertItem;
                } }
                """);
        Files.writeString(source.resolve("kiosk.spp"), """
                domain kiosk;
                Contract Filter { String sku; }
                Role Line { String sku; long qty; }
                Reference Search from stock.Search { String sku; }
                Reference Item from stock.Item { String sku; long qty; }
                take Filter as Search { mapsame; }
                atomic query lookup(Search, Item[]);
                atomic query listItems(Filter, Line[]);
                readonly Scenario browse(Filter, Item[], Line[]) { lookup; listItems; }
                """);
        Files.writeString(source.resolve("kiosk.app"), """
                domain kiosk;
                application stockApp { environment testing { deploy kiosk; deploy stock; transactions { mode: LOCAL; resource: seatDb; } } }
                play Line by stock.Item { sku = sku; qty = qty; }
                bind lookup to stock.lookup;
                scope { local { repository lines where (sku == filter.sku) using seatRecords listItems; } }
                """);
        Files.writeString(source.resolve("kiosk.spptest"), """
                domain kiosk;
                application stockApp;
                test "call the provider with a projected filter" scenario browse {
                    request stock.stockUp { search = {sku = "S1"}; item = {sku = "S1"; qty = 17} }
                    expect accepted;
                    request { filter = {sku = "S1"}; items = []; lines = [] }
                    expect accepted;
                    expect reply.items[0].qty == 17;
                    expect reply.lines[0].qty == 17;
                }
                """);
        for (String domain : List.of("kiosk", "stock")) {
            String backend = domain.equals("stock") ? """
                    backend seatDatabase { adapter localJdbc; at seatDb; repository seatRecords;
                        config datasourceUrl = "jdbc:h2:mem:played;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver"; }
                    """ : "";
            Files.writeString(source.resolve(domain + ".phy"), """
                    domain %s;
                    phy { environment testing {
                        repository seatRecords { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                            config datasourceUrl = "jdbc:h2:mem:played;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver"; }
                        %s
                    } }
                    """.formatted(domain, backend));
        }
        assertEquals(1, runNativeSuite(source, source.resolve("kiosk.spptest")));
    }

    @Test public void crossDomainBoundReadJoinsTheBlockAndSeesItsWrites() throws Throwable {
        assertEquals(2, runNativeSuite(fixture("cross-read"), fixture("cross-read").resolve("seats.spptest")));
    }

    /** Both targets emit it (the Spring project's generated tests pass with -Dspp.spring.verifyGeneratedProjects=true). */
    @Test public void crossDomainBoundReadOnSpringAndTypeScript() throws Exception {
        assertEquals("ok", build("cross-read", "spring-mybatis"));
        String code = springSources("cross-read");
        assertTrue(code.contains("providerArgument0.setSize(argument0.getSize())"));
        assertTrue(code.contains("argument0.setSize(providerArgument0.getSize())"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects"))
            verify(temporary.getRoot().toPath().resolve("cross-read-spring-mybatis"));
        assertEquals("ok", build("cross-read", "ts-nest"));
    }

    /**
     * Each domain's PHY names its own default repository: with one adapter and one configuration (the same datasource)
     * they are one store; different datasources stay refused by the LOCAL deployment check.
     */
    @Test public void sameDefaultRepositoryUnderTwoNamesIsOneStore() throws Throwable {
        Path source = temporary.newFolder("two-repositories").toPath();
        try (var files = Files.list(fixture("cross-read"))) {
            for (Path file : files.toList()) Files.copy(file, source.resolve(file.getFileName()));
        }
        Path pools = source.resolve("pools.phy");
        Files.writeString(pools, Files.readString(pools).replace("seatRecords", "poolRecords").replace("backend seatDatabase", "backend poolDatabase"));
        assertEquals(2, runNativeSuite(source, source.resolve("seats.spptest")));
        Files.writeString(pools, Files.readString(pools).replace("jdbc:h2:mem:seats;", "jdbc:h2:mem:pools;"));
        var failure = assertThrows(Exception.class, () -> Main.run(new String[]{"generate", "--source", source.toString(),
                "--output", temporary.getRoot().toPath().resolve("two-repositories-out").toString(), "--environment", "testing"}));
        String message = String.valueOf(failure.getMessage()) + " " + String.valueOf(failure.getCause());
        assertTrue(message, message.contains("Check local compiler diagnostics"));
    }

    /** Both targets refuse an APP bind between services of one domain (their documented local-call limit). */
    @Test public void checkedLocalBlockKeepsTheDocumentedTargetErrors() throws Exception {
        String spring = build("checked-local", "spring-mybatis");
        String ts = build("checked-local", "ts-nest");
        assertTrue(spring, spring.startsWith("SPRING_TARGET_UNSUPPORTED") && spring.contains("APP local call stockdesk.checkItemStamp"));
        assertTrue(ts, ts.startsWith("TS_TARGET_UNSUPPORTED") && ts.contains("APP provider on checkItemStamp"));
    }

    /** Both targets refuse a lookup of a role taken from the stored entity (their documented role-lookup limit). */
    @Test public void byConstantResultColumnKeepsTheDocumentedTargetErrors() throws Exception {
        String spring = build("result-key", "spring-mybatis");
        String ts = build("result-key", "ts-nest");
        assertTrue(spring, spring.startsWith("SPRING_TARGET_UNSUPPORTED") && spring.contains("role lookup on findReadLink"));
        // A composite-key player is no longer the limit; the mapped lookup by a constant result column still is.
        assertTrue(ts, "ok".equals(ts));
    }

    /**
     * Spring emits the identity batch (key-ordered, locked, in place; its generated test passes with
     * -Dspp.spring.verifyGeneratedProjects=true); TypeScript refuses an element-keyed predicate.
     */
    @Test public void elementKeyedLockedReadOnSpringAndTypeScript() throws Exception {
        assertEquals("ok", build("keyed-lock", "spring-mybatis"));
        String service = Files.readString(temporary.getRoot().toPath()
                .resolve("keyed-lock-spring-mybatis/src/main/java/com/servpp/generated/dormancy/SweepDormantsService.java"));
        assertTrue(service, service.contains("ordered.sort("));
        assertTrue(service, service.contains("dormantMapper.selectLockDormants(queryKey0, true)"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects"))
            verify(temporary.getRoot().toPath().resolve("keyed-lock-spring-mybatis"));
        String ts = build("keyed-lock", "ts-nest");
        assertEquals(ts, "ok", ts);
    }

    /**
     * A scenario with more callees than a JVM method takes parameters (255 slots) gets them in generated typed holder
     * classes ({@code Callees0}, {@code Callees1}) that the generated application builds; every callee still runs.
     */
    @Test public void scenarioWithMoreCalleesThanTheParameterLimitIsWired() throws Throwable {
        Path source = wideFixture(300);
        assertEquals(1, runNativeSuite(source, source.resolve("wide.spptest")));
        String scenario = Files.readString(temporary.getRoot().toPath()
                .resolve("generated-wide/src/main/java/com/servpp/generated/wide/service/SimpleCountAll.java"));
        assertTrue(scenario.contains("public static final class Callees0 {"));
        assertTrue(scenario.contains("public static final class Callees1 {"));
        assertTrue(scenario.contains("final Callees0 $callees0, final Callees1 $callees1)"));
    }

    /** Domain {@code wide}: {@code count} calculates that each add one to a tally, all called by one scenario. */
    private Path wideFixture(int count) throws Exception {
        Path source = temporary.newFolder("wide").toPath();
        var spp = new StringBuilder("""
                domain wide;

                Contract TallyRequest short request { String(8) code; }
                Entity Tally short tally { String(8) code; long count; }
                take TallyRequest as Tally { String code = code; }

                """);
        var calls = new StringBuilder();
        var scope = new StringBuilder();
        for (int i = 0; i < count; i++) {
            spp.append("atomic calculate step").append(i).append("(Tally) { tally.count += 1; }\n");
            calls.append("    step").append(i).append("(tally);\n");
            scope.append("    step").append(i).append(";\n");
        }
        spp.append("\nScenario countAll(TallyRequest, Tally) {\n    findTally by request;\n").append(calls)
                .append("    transaction { updateTally(tally); }\n}\n");
        Files.writeString(source.resolve("wide.spp"), spp);
        Files.writeString(source.resolve("wide.app"), """
                domain wide;
                application wideApp { environment testing { deploy wide; transactions { mode: LOCAL; resource: wideDb; } } }
                tables entities { table WIDE_TALLIES(Tally) { primarykey(Tally.code); } }
                scope { local {
                    at resource(wideDb) persist tally insert keys (code) insertTally;
                    at resource(wideDb) persist tally update keys (code) updateTally;
                    countAll;
                """ + scope + "} }\n");
        Files.writeString(source.resolve("wide.phy"), """
                domain wide;
                phy { environment testing {
                    repository wideRecords {
                        adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "jdbc:h2:mem:wide;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver";
                    }
                    backend wideDatabase {
                        adapter localJdbc; at wideDb; repository wideRecords;
                        config datasourceUrl = "jdbc:h2:mem:wide;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver";
                    }
                } }
                """);
        Files.writeString(source.resolve("wide.spptest"), """
                domain wide;
                application wideApp;

                test "Every one of the callees runs" scenario countAll {
                    given Tally "T" { code = "T"; count = 0 }
                    request { request = { code = "T" } }
                    expect accepted;
                    expect Tally "T".count == %d;
                }
                """.formatted(count));
        return source;
    }

    /** Runs the emitted Spring project's own tests (as SpringTargetTest does under the same property). */
    private static void verify(Path project) throws Exception {
        String repository = System.getProperty("maven.repo.local");
        var command = new ArrayList<>(List.of("mvn", "-B", "verify"));
        if (repository != null) command.add("-Dmaven.repo.local=" + repository);
        Path log = project.resolve("verify.log");
        Process maven = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
        try {
            assertTrue("Emitted Maven project timed out", maven.waitFor(5, java.util.concurrent.TimeUnit.MINUTES));
            assertEquals(Files.readString(log), 0, maven.exitValue());
        } finally {
            if (maven.isAlive()) maven.destroyForcibly();
        }
    }

    /** "ok", or the code and message of the build failure. */
    private String build(String name, String target) throws Exception {
        Path output = temporary.getRoot().toPath().resolve(name + "-" + target);
        try {
            Main.run(new String[]{"build", "--target", target, "--source", fixture(name).toString(),
                    "--out", output.toString(), "--environment", "testing"});
            return "ok";
        } catch (CompilationException failure) {
            return failure.code() + ": " + failure.getMessage();
        }
    }

    private int runNativeSuite(Path source, Path suite) throws Throwable {
        var output = temporary.getRoot().toPath().resolve("generated-" + source.getFileName());
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(),
                "--environment", "testing"});
        var generated = SppTestCompiler.compile(suite.getFileName().toString(), Files.readString(suite));
        var testJava = temporary.newFile(generated.className() + ".java").toPath();
        Files.writeString(testJava, generated.javaSource());

        var classes = temporary.newFolder().toPath();
        String classpath = System.getProperty("java.class.path");
        var arguments = new ArrayList<>(List.of("-classpath", classpath, "-d", classes.toString(), testJava.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        var diagnostics = new ByteArrayOutputStream();
        int compiled = ToolProvider.getSystemJavaCompiler()
                .run(null, diagnostics, diagnostics, arguments.toArray(String[]::new));
        assertEquals(diagnostics.toString(), 0, compiled);

        var urls = new ArrayList<>(List.of(classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()));
        for (String entry : classpath.split(File.pathSeparator)) urls.add(new File(entry).toURI().toURL());
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            thread.setContextClassLoader(loader);
            var testClass = loader.loadClass(SppTestCompiler.PACKAGE + "." + generated.className());
            var nativeTest = loader.loadClass("org.junit.jupiter.api.Test").asSubclass(java.lang.annotation.Annotation.class);
            var test = testClass.getConstructor().newInstance();
            int executed = 0;
            for (var method : testClass.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(nativeTest)) continue;
                method.setAccessible(true);
                try {
                    method.invoke(test);
                } catch (InvocationTargetException failure) {
                    throw failure.getCause();
                }
                executed++;
            }
            return executed;
        } finally {
            thread.setContextClassLoader(previous);
        }
    }
}
