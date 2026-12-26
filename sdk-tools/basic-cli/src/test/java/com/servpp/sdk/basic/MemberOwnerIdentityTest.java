package com.servpp.sdk.basic;

import com.servpp.lang.test.SppTestCompiler;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Stored collection members are identified by owner and number. `Block[] blocks ordered by blockNo unique` makes the
 * number unique within that array of one owner, as a price level is unique within one side of one book: two owners (or
 * two arrays of one owner) may use the same number, on every target, and the default member table's primary key is
 * (SPP_OWNER, key), SPP_OWNER naming the owning array and owner. One member in two arrays at once (holds and a queue)
 * has no single owner, so it needs a system-wide key: number(...) or an APP key; without one the build fails with
 * SHARED_MEMBER_GLOBAL_KEY_REQUIRED. Numbered and APP-keyed members keep their one-column key.
 */
public class MemberOwnerIdentityTest {
    private static final String CODE = "SHARED_MEMBER_GLOBAL_KEY_REQUIRED";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static Path fixture(String name) { return Path.of("src", "test", "resources", "ngr-gaps", name).toAbsolutePath(); }

    // ---- compile rule ------------------------------------------------------------------------------------------

    /** The members fixture (holds + queue) with its APP number(...) line removed. */
    private Path sharedWithoutNumber(String extraApp) throws Exception {
        var input = temporary.newFolder().toPath();
        for (var file : List.of("book.phy", "book.spp")) Files.copy(fixture("members").resolve(file), input.resolve(file));
        String app = Files.readString(fixture("members").resolve("book.app")).replace("number(Hold.eventNo, \"EV\") place; ", "place; ");
        assertFalse(app, app.contains("number("));
        Files.writeString(input.resolve("book.app"), app + extraApp);
        return input;
    }

    private record Run(int exit, String output) { }

    /** The CLI as a process: the compiler worker reports its diagnostics on stderr. */
    private Run cli(String... arguments) throws Exception {
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                System.getProperty("java.class.path"), "com.servpp.sdk.basic.Main"));
        command.addAll(List.of(arguments));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        assertTrue("CLI timed out", process.waitFor(5, TimeUnit.MINUTES));
        return new Run(process.exitValue(), output);
    }

    private void assertRefusedOnEveryTarget(Path input) throws Exception {
        var out = temporary.getRoot().toPath();
        var generate = cli("generate", "--source", input.toString(), "--output", out.resolve("n-" + input.getFileName()).toString(), "--environment", "testing");
        assertTrue(generate.output(), generate.exit() != 0 && generate.output().contains(CODE));
        assertTrue(generate.output(), generate.output().contains("Hold") && generate.output().contains("number("));
        for (String target : List.of("spring-mybatis", "ts-nest")) {
            var build = cli("build", "--target", target, "--source", input.toString(), "--out",
                    out.resolve(target + "-" + input.getFileName()).toString(), "--environment", "testing");
            assertTrue(target + ": " + build.output(), build.exit() != 0 && build.output().contains(CODE));
        }
    }

    @Test public void aMemberInTwoArraysWithoutASystemWideKeyIsACompileError() throws Exception {
        assertRefusedOnEveryTarget(sharedWithoutNumber(""));
    }

    /** Account with holds and released (one owner type, two arrays); PARK is the body of the calculate park. */
    private Path twoArrays(String park, boolean numbered) throws Exception {
        var input = temporary.newFolder().toPath();
        Files.copy(fixture("members").resolve("book.phy"), input.resolve("book.phy"));
        Files.writeString(input.resolve("book.spp"), """
                domain book;
                Entity Account { String code; quantum long free; Hold[] holds ordered by eventNo unique; Hold[] released ordered by eventNo unique; }
                Role Hold { business("Reservation number") String eventNo; quantum long reserved; }
                Contract Request { String code; String eventNo; long amount; }
                take Request as Account { String code = code; }
                quantum update place(Account, Request) {
                    Hold h = new Hold();
                    h.eventNo = request.eventNo;
                    account.holds += h;
                    account.free -> h.reserved : request.amount;
                }
                atomic calculate park(Account, Request) {
                    PARK
                }
                Scenario openHold(Account, Request) { findAccount by request; transaction { place bounds { account.free: [0, null]; }; } }
                Scenario parkHold(Account, Request) { findAccount by request; transaction { park; } }
                Scenario seed(Account, Request) { transaction { insertAccount; } }
                """.replace("PARK", park));
        Files.writeString(input.resolve("book.app"), """
                domain book;
                application bookApp { environment testing { deploy book; transactions { mode: LOCAL; resource: bookDb; } } }
                transactions { default at resource bookDb; }
                scope { local { NUMBERplace; park; openHold; parkHold; seed; } }
                """.replace("NUMBER", numbered ? "number(Hold.eventNo, \"EV\") " : ""));
        return input;
    }

    private Run generate(Path input) throws Exception {
        return cli("generate", "--source", input.toString(), "--output",
                temporary.getRoot().toPath().resolve("g-" + input.getFileName()).toString(), "--environment", "testing");
    }

    private static final String SELECT = "Hold h = account.holds[eventNo == request.eventNo].first;\n";

    private void assertShared(String park) throws Exception {
        var run = generate(twoArrays(park, false));
        assertTrue(run.output(), run.exit() != 0 && run.output().contains(CODE));
    }

    private void assertNotShared(String park) throws Exception {
        var run = generate(twoArrays(park, false));
        assertFalse(run.output(), run.output().contains(CODE));
        assertEquals(run.output(), 0, run.exit());
    }

    /**
     * The rule is about one member in two arrays at once on some path through the body, not about a type declared in
     * two arrays. Two arrays of one owner type (holds and released): adding a member to released while it stays in holds
     * is an error; a member removed from holds on every path is moved, whichever comes first.
     */
    @Test public void aMemberLeftInTwoArraysIsACompileError() throws Exception {
        assertShared(SELECT + "if (h != null) { account.released += h; }");
    }

    @Test public void removeThenAddIsAMove() throws Exception {
        assertNotShared(SELECT + "if (h != null) { account.holds -= h; account.released += h; }");
    }

    @Test public void addThenRemoveIsAMove() throws Exception {
        assertNotShared(SELECT + "if (h != null) { account.released += h; account.holds -= h; }");
    }

    /** A new member added to holds on one branch and to released on the other is in one array on every path. */
    @Test public void exclusiveBranchesAddToOneArrayEach() throws Exception {
        assertNotShared("Hold h = new Hold();\nh.eventNo = request.eventNo;\n"
                + "if (request.amount > 0) { account.holds += h; } else { account.released += h; }");
    }

    /** Removed from holds on one path only: on the other path it ends in both arrays. */
    @Test public void aRemovalOnOnlyOnePathIsACompileError() throws Exception {
        assertShared(SELECT + "if (h != null) { if (request.amount > 0) { account.holds -= h; } account.released += h; }");
    }

    @Test public void aMemberInTwoArraysAtOnceWithNumberCompiles() throws Exception {
        var run = generate(twoArrays(SELECT + "if (h != null) { account.released += h; }", true));
        assertEquals(run.output(), 0, run.exit());
    }

    /**
     * A move between two owners of one type written add-then-remove through a take projection (dest.holds is the
     * stored collection of the Account dest plays): never this diagnostic, whatever other diagnostic the owner
     * wiring may give.
     */
    @Test public void aMoveBetweenTwoOwnersThroughATakeProjectionIsNotShared() throws Exception {
        var input = temporary.newFolder().toPath();
        Files.writeString(input.resolve("book.spp"), """
                domain book;
                Entity Account { String code; Hold[] holds ordered by id unique; }
                Role Hold { business("Hold number") String id; long amount; }
                Role Dest;
                take Account as Dest { takeall; }
                Contract Giving { String code; business("Hold number") String id; long amount; }
                Contract Taking { String code; }
                take Giving as Account { mapsame; }
                take Taking as Account { mapsame; }
                atomic calculate attach(Account, Giving) {
                    Hold h = new Hold();
                    h.id = giving.id;
                    h.amount = giving.amount;
                    account.holds += h;
                }
                atomic calculate carry(Account, Dest, Giving) {
                    Hold h = account.holds[id == giving.id].first;
                    if (h != null) { dest.holds += h; account.holds -= h; }
                }
                Scenario open(Account, Giving) { findAccount by giving; transaction { attach; } }
                Scenario moveHold(Account, Dest, Giving, Taking) { findAccount by giving; findDest by taking; transaction { carry; } }
                readonly Scenario inspect(Account, Dest, Giving, Taking) { findAccount by giving; findDest by taking; }
                """);
        Files.writeString(input.resolve("book.app"), """
                domain book;
                application bookApp { environment testing { deploy book; transactions { mode: LOCAL; resource: bookDb; } } }
                tables entities { table ACCOUNT(Account) { primarykey(Account.code); } }
                transactions { default at resource bookDb; }
                scope { local {
                    at resource(bookDb) persist account insert keys (code) insertAccount;
                    open; moveHold; inspect;
                } }
                """);
        Files.writeString(input.resolve("book.phy"), """
                domain book;
                phy { environment testing {
                    repository bookRecords {
                        adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "jdbc:h2:mem:book;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver";
                    }
                    backend bookDatabase {
                        adapter localJdbc; at bookDb; repository bookRecords;
                        config datasourceUrl = "jdbc:h2:mem:book;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver";
                    }
                } }
                """);
        var run = generate(input);
        assertFalse(run.output(), run.output().contains(CODE));
    }

    @Test public void aMemberInTwoArraysWithNumberCompilesOnEveryTarget() throws Exception {
        var out = temporary.getRoot().toPath();
        var generate = cli("generate", "--source", fixture("members").toString(), "--output", out.resolve("members-n").toString(), "--environment", "testing");
        assertEquals(generate.output(), 0, generate.exit());
        assertFalse(generate.output(), generate.output().contains(CODE));
        for (String target : List.of("spring-mybatis", "ts-nest")) {
            var build = cli("build", "--target", target, "--source", fixture("members").toString(), "--out",
                    out.resolve("members-" + target).toString(), "--environment", "testing");
            assertEquals(target + ": " + build.output(), 0, build.exit());
        }
    }

    /** An APP table with an explicit primary key is the APP's statement of a system-wide key: no error. */
    @Test public void aMemberInTwoArraysWithAnAppKeyCompiles() throws Exception {
        var input = sharedWithoutNumber("tables roles { table RESERVATIONS(Hold) { primarykey(Hold.eventNo); } }\n");
        var generate = cli("generate", "--source", input.toString(), "--output", temporary.getRoot().toPath().resolve("app-key").toString(), "--environment", "testing");
        assertEquals(generate.output(), 0, generate.exit());
    }

    // ---- default member table: two-column primary key ---------------------------------------------------------

    private static String flat(String ddl) { return ddl.replace("\\n", " ").replace("\\\"", "").replace("\"", "").replaceAll("\\s+", "").toLowerCase(Locale.ROOT); }

    @Test public void theDefaultMemberTableIsKeyedByOwnerAndNumberOnEveryTarget() throws Exception {
        var out = temporary.getRoot().toPath();
        var source = fixture("member-owner-scoped");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", out.resolve("scoped-native").toString(), "--environment", "testing"});
        String table = flat(Files.readString(out.resolve("scoped-native/src/main/java/com/servpp/generated/book/repo/BlockTable.java")));
        assertTrue(table, table.contains("spp_owner") && table.contains("primarykey(spp_owner,blockno)"));
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--out", out.resolve("scoped-spring").toString(), "--environment", "testing"});
        String spring = flat(Files.readString(out.resolve("scoped-spring/src/main/resources/schema.sql")));
        assertTrue(spring, spring.contains("primarykey(spp_owner,blockno)"));
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--out", out.resolve("scoped-ts").toString(), "--environment", "testing"});
        String ts = flat(Files.readString(out.resolve("scoped-ts/schema.sql")));
        assertTrue(ts, ts.contains("primarykey(spp_owner,blockno)"));
        // The links table is unchanged: (owner_key, member_key) already names the owner.
        assertTrue(ts, ts.contains("createtableifnotexistsspp_account_blocks(owner_keyvarchar(512)notnull,member_keyvarchar(512)notnull"));
    }

    /** number(...) and APP keys keep a one-column key: their generated tables do not change. */
    @Test public void numberedAndAppKeyedMemberTablesKeepTheirOneColumnKey() throws Exception {
        var out = temporary.getRoot().toPath();
        Main.run(new String[]{"generate", "--source", fixture("members").toString(), "--output", out.resolve("members-native").toString(), "--environment", "testing"});
        String hold = flat(Files.readString(out.resolve("members-native/src/main/java/com/servpp/generated/book/repo/HoldTable.java")));
        assertFalse(hold, hold.contains("spp_owner"));
        assertTrue(hold, hold.contains("primarykey(eventno)"));
        Main.run(new String[]{"generate", "--source", fixture("member-owner-keys-numbered").toString(), "--output", out.resolve("numbered-native").toString(), "--environment", "testing"});
        String block = flat(Files.readString(out.resolve("numbered-native/src/main/java/com/servpp/generated/nb/repo/BlockTable.java")));
        assertFalse(block, block.contains("spp_owner"));
        assertTrue(block, block.contains("primarykey(blockno)"));
        Main.run(new String[]{"generate", "--source", fixture("member-entity-share").toString(), "--output", out.resolve("entity-native").toString(), "--environment", "testing"});
        String entity = flat(Files.readString(out.resolve("entity-native/src/main/java/com/servpp/generated/nb/repo/BlockTable.java")));
        assertFalse(entity, entity.contains("spp_owner"));
    }

    // ---- behaviour: native, Spring, TypeScript ----------------------------------------------------------------

    @Test public void twoOwnersUseTheSameNumberNative() throws Throwable {
        assertEquals(6, runNativeSuite(fixture("member-owner-scoped"), fixture("member-owner-scoped").resolve("book.spptest")));
        assertEquals(2, runNativeSuite(fixture("member-owner-keys-single"), fixture("member-owner-keys-single").resolve("nb.spptest")));
        assertEquals(2, runNativeSuite(fixture("member-owner-keys-numbered"), fixture("member-owner-keys-numbered").resolve("nb.spptest")));
    }

    /**
     * An owner-scoped member has no position until it is in an array. Funding a new member before it is appended
     * (new, transfer, +=) is refused at compile time: it is not yet part of the conserved group, so it is never booked
     * under its bare number.
     */
    @Test public void aNewMemberFundedBeforeItIsAppendedIsACompileError() throws Exception {
        var input = temporary.newFolder().toPath();
        for (var file : List.of("book.phy", "book.app")) Files.copy(fixture("member-owner-moves").resolve(file), input.resolve(file));
        String spp = Files.readString(fixture("member-owner-moves").resolve("book.spp")).replace("""
                    account.blocks += b;
                    account.free -> b.blocked : request.amount;
                """, """
                    account.free -> b.blocked : request.amount;
                    account.blocks += b;
                """);
        assertTrue(spp, spp.indexOf("account.free -> b.blocked") < spp.indexOf("account.blocks += b"));
        Files.writeString(input.resolve("book.spp"), spp);
        var run = generate(input);
        assertTrue(run.output(), run.exit() != 0 && run.output().contains("conserved group"));
    }

    /**
     * A stored collection whose owner is itself an owner-scoped member (a level in an account's levels holding items):
     * its links would need the owner's full identity, not its bare number. Refused at compile time, never keyed by the
     * bare number.
     */
    @Test public void aCollectionOwnedByAnOwnerScopedMemberIsACompileError() throws Exception {
        var input = temporary.newFolder().toPath();
        Files.copy(fixture("member-owner-keys-single").resolve("nb.phy"), input.resolve("nb.phy"));
        Files.writeString(input.resolve("nb.spp"), """
                domain nb;
                Entity Book { String account; Level[] levels ordered by price unique; }
                Role Level { String price; Item[] items ordered by itemNo unique; }
                Role Item { String itemNo; long qty; }
                Contract Ask { String account; String price; String itemNo; long qty; }
                take Ask as Book { String account = account; }
                atomic calculate addLevel(Book, Ask) { Level l = new Level(); l.price = ask.price; book.levels += l; }
                atomic calculate addItem(Level, Ask) { Item i = new Item(); i.itemNo = ask.itemNo; i.qty = ask.qty; level.items += i; }
                Scenario open(Ask, Book) { findBook by ask; transaction { addLevel; } }
                Scenario add(Ask, Level) { transaction { addItem; } }
                """);
        Files.writeString(input.resolve("nb.app"), """
                domain nb;
                application nbApp { environment testing { deploy nb; transactions { mode: LOCAL; resource: nbDb; } } }
                transactions { default at resource nbDb; }
                tables entities { table BOOK(Book) { primarykey(Book.account); } }
                scope { local { at resource(nbDb) persist book insert keys (account) insertBook; addLevel; addItem; open; add; } }
                """);
        var run = generate(input);
        assertTrue(run.output(), run.exit() != 0 && run.output().contains("STORED_COLLECTION_NESTED_OWNER_UNSUPPORTED"));
    }

    /** A moved member is funded at its new position, in the same and in the next transaction; its old position stays zero. */
    @Test public void aMovedMemberIsFundedAtItsNewPositionNative() throws Throwable {
        assertEquals(1, runNativeSuite(fixture("member-owner-moves"), fixture("member-owner-moves").resolve("book.spptest")));
    }

    /** The generated project's tests are the fixture's .spptest; they run with -Dspp.spring.verifyGeneratedProjects=true. */
    @Test public void twoOwnersUseTheSameNumberSpring() throws Exception {
        var source = fixture("member-owner-scoped");
        var output = temporary.getRoot().toPath().resolve("scoped-spring-tests");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--tests", source.toString(),
                "--out", output.toString(), "--environment", "testing"});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    /** Runs the fixture's .spptest on PostgreSQL when SPP_TS_TEST_DATABASE_URL is set (the full gate sets it). */
    @Test public void twoOwnersUseTheSameNumberTypeScript() throws Exception {
        var source = fixture("member-owner-scoped");
        var output = temporary.getRoot().toPath().resolve("scoped-nest");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", output.toString()});
        runOnPostgres(output);
    }

    /**
     * A system-wide number (number(...)) identifies one row: a different new member with a number already stored under
     * another owner is refused on Spring as on native, never aliased to the other owner's row.
     */
    @Test public void aSystemWideNumberUnderAnotherOwnerIsRefusedSpring() throws Exception {
        var source = fixture("member-global-key-collision");
        var output = temporary.getRoot().toPath().resolve("numbered-spring-tests");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--tests", source.toString(),
                "--out", output.toString(), "--environment", "testing"});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    /** The native target, which already refused it, reads the same suite the same way. */
    @Test public void aSystemWideNumberUnderAnotherOwnerIsRefusedNative() throws Throwable {
        assertEquals(2, runNativeSuite(fixture("member-global-key-collision"), fixture("member-global-key-collision").resolve("book.spptest")));
    }

    /** The same on TypeScript (PostgreSQL, when SPP_TS_TEST_DATABASE_URL is set). */
    @Test public void aSystemWideNumberUnderAnotherOwnerIsRefusedTypeScript() throws Exception {
        var source = fixture("member-global-key-collision");
        var output = temporary.getRoot().toPath().resolve("numbered-nest");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", output.toString()});
        runOnPostgres(output);
    }

    private static void verify(Path project) throws Exception {
        String repository = System.getProperty("maven.repo.local");
        var command = new ArrayList<>(List.of("mvn", "-B", "verify"));
        if (repository != null) command.add("-Dmaven.repo.local=" + repository);
        Path log = project.resolve("verify.log");
        Process maven = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
        try {
            assertTrue("Emitted Maven project timed out", maven.waitFor(5, TimeUnit.MINUTES));
            assertEquals(Files.readString(log), 0, maven.exitValue());
        } finally {
            if (maven.isAlive()) maven.destroyForcibly();
        }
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

    private int runNativeSuite(Path source, Path suite) throws Throwable {
        var output = temporary.getRoot().toPath().resolve("generated-" + source.getFileName());
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(),
                "--environment", "testing"});
        var generated = SppTestCompiler.compile(suite.getFileName().toString(), Files.readString(suite));
        // Two suites of one file name (nb.spptest) compile to one class name: each gets its own folder.
        var testJava = temporary.newFolder().toPath().resolve(generated.className() + ".java");
        Files.writeString(testJava, generated.javaSource());
        var classes = temporary.newFolder().toPath();
        String classpath = System.getProperty("java.class.path");
        var arguments = new ArrayList<>(List.of("-classpath", classpath, "-d", classes.toString(), testJava.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        var diagnostics = new ByteArrayOutputStream();
        int compiled = ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics, arguments.toArray(String[]::new));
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
                try { method.invoke(test); } catch (InvocationTargetException failure) { throw failure.getCause(); }
                executed++;
            }
            return executed;
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    /**
     * A number is unique within its array of its owner, at commit as within the transaction: a block closed earlier in
     * a transaction frees its number in that array, so a new block may take it before the transaction commits (as a
     * DELETE then INSERT of one unique key in one database transaction). The freed number is not free in another
     * owner's array, after a rollback of the close, or in the next transaction once taken again.
     */
    @Test public void aNumberClosedEarlierInTheTransactionIsFreeAgainNative() throws Throwable {
        assertEquals(4, runNativeSuite(fixture("member-owner-replace"), fixture("member-owner-replace").resolve("book.spptest")));
    }

    /** The same suite on Spring (with -Dspp.spring.verifyGeneratedProjects=true). */
    @Test public void aNumberClosedEarlierInTheTransactionIsFreeAgainSpring() throws Exception {
        var source = fixture("member-owner-replace");
        var output = temporary.getRoot().toPath().resolve("replace-spring-tests");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--tests", source.toString(),
                "--out", output.toString(), "--environment", "testing"});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    /** The same suite on TypeScript (PostgreSQL, when SPP_TS_TEST_DATABASE_URL is set). */
    @Test public void aNumberClosedEarlierInTheTransactionIsFreeAgainTypeScript() throws Exception {
        var source = fixture("member-owner-replace");
        var output = temporary.getRoot().toPath().resolve("replace-nest");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", output.toString()});
        runOnPostgres(output);
    }

    /**
     * A replacement closed again in the same transaction (close, place a new block of the number, close that one):
     * no block is left, and the number is free after the commit.
     */
    @Test public void aReplacementClosedInTheSameTransactionLeavesNothingNative() throws Throwable {
        assertEquals(2, runNativeSuite(fixture("member-owner-replace-back"), fixture("member-owner-replace-back").resolve("book.spptest")));
    }

    /** The same suite on Spring (with -Dspp.spring.verifyGeneratedProjects=true). */
    @Test public void aReplacementClosedInTheSameTransactionLeavesNothingSpring() throws Exception {
        var source = fixture("member-owner-replace-back");
        var output = temporary.getRoot().toPath().resolve("replace-back-spring-tests");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--tests", source.toString(),
                "--out", output.toString(), "--environment", "testing"});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }

    /** The same suite on TypeScript (PostgreSQL, when SPP_TS_TEST_DATABASE_URL is set). */
    @Test public void aReplacementClosedInTheSameTransactionLeavesNothingTypeScript() throws Exception {
        var source = fixture("member-owner-replace-back");
        var output = temporary.getRoot().toPath().resolve("replace-back-nest");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", output.toString()});
        runOnPostgres(output);
    }

    /**
     * Replacements inside one service body: the old block added back after its replacement is the row again, with its
     * facts and a usable position; a block funded again after its removal keeps its number (QUANTUM_REMOVE_NONZERO).
     * The TypeScript target lowers neither a new member built in a calculate nor a removal in a quantum update, so
     * this suite runs on native and Spring.
     */
    @Test public void replacementsInsideOneServiceBodyNative() throws Throwable {
        assertEquals(2, runNativeSuite(fixture("member-owner-replace-guards"), fixture("member-owner-replace-guards").resolve("book.spptest")));
    }

    /** The same suite on Spring (with -Dspp.spring.verifyGeneratedProjects=true). */
    @Test public void replacementsInsideOneServiceBodySpring() throws Exception {
        var source = fixture("member-owner-replace-guards");
        var output = temporary.getRoot().toPath().resolve("replace-guards-spring-tests");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--tests", source.toString(),
                "--out", output.toString(), "--environment", "testing"});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) verify(output);
    }
}
