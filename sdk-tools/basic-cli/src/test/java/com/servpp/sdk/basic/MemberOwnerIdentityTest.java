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

    /**
     * The rule is about one member in two arrays at once, not about a type declared in two arrays: two arrays of one owner
     * type (holds and released) refuse a body that appends the same member to both, and accept a move (remove, then add).
     */
    @Test public void oneMemberInTwoArraysAtOnceNeedsASystemWideKeyAMoveDoesNot() throws Exception {
        var input = temporary.newFolder().toPath();
        Files.copy(fixture("members").resolve("book.phy"), input.resolve("book.phy"));
        String spp = """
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
                    Hold h = account.holds[eventNo == request.eventNo].first;
                    if (h != null) { PARK }
                }
                Scenario openHold(Account, Request) { findAccount by request; transaction { place bounds { account.free: [0, null]; }; } }
                Scenario parkHold(Account, Request) { findAccount by request; transaction { park; } }
                Scenario seed(Account, Request) { transaction { insertAccount; } }
                """;
        Files.writeString(input.resolve("book.app"), """
                domain book;
                application bookApp { environment testing { deploy book; transactions { mode: LOCAL; resource: bookDb; } } }
                transactions { default at resource bookDb; }
                scope { local { place; park; openHold; parkHold; seed; } }
                """);
        Files.writeString(input.resolve("book.spp"), spp.replace("PARK", "account.released += h;"));
        var both = cli("generate", "--source", input.toString(), "--output", temporary.getRoot().toPath().resolve("both").toString(), "--environment", "testing");
        assertTrue(both.output(), both.exit() != 0 && both.output().contains(CODE));
        Files.writeString(input.resolve("book.spp"), spp.replace("PARK", "account.holds -= h; account.released += h;"));
        var move = cli("generate", "--source", input.toString(), "--output", temporary.getRoot().toPath().resolve("move").toString(), "--environment", "testing");
        assertEquals(move.output(), 0, move.exit());
        Files.writeString(input.resolve("book.spp"), spp.replace("PARK", "account.released += h;"));
        Files.writeString(input.resolve("book.app"), Files.readString(input.resolve("book.app"))
                .replace("place; park;", "number(Hold.eventNo, \"EV\") place; park;"));
        var numbered = cli("generate", "--source", input.toString(), "--output", temporary.getRoot().toPath().resolve("numbered").toString(), "--environment", "testing");
        assertEquals(numbered.output(), 0, numbered.exit());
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
                List.of("npm", "run", "build"), List.of("npm", "test"))) {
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
        var testJava = temporary.newFile(generated.className() + ".java").toPath();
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
}
