package com.servpp.sdk.basic;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import com.servpp.lang.test.SppTestCompiler;
import java.lang.reflect.InvocationTargetException;
import java.util.LinkedHashMap;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * {@code p.f = v}, where {@code f} is a singular participant fact, points {@code p.f} at {@code v} on every target: the
 * object the fact referred to before is left as it was, a later write through {@code p.f} changes {@code v}, a
 * constructor, a {@code .copy} or a take gives a new object, and a right side that finds nothing leaves the fact
 * empty (fixture {@code slot-reference}). Native always; Spring when spp.spring.verifyGeneratedProjects is set; ts-nest
 * when SPP_TS_TEST_DATABASE_URL names a PostgreSQL database (generated in any case). The native optimistic retry puts
 * every slot back to the object it referred to before the attempt (fixture {@code slot-reference-retry}).
 */
public class SlotReferenceTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static Path fixture(String name) { return Path.of("src", "test", "resources", name).toAbsolutePath(); }

    private Path build(String fixture, String target) throws Exception {
        var output = temporary.getRoot().toPath().resolve(fixture + "-" + target);
        Main.run(new String[]{"build", "--target", target, "--source", fixture(fixture).toString(),
                "--tests", fixture(fixture).toString(), "--environment", "testing", "--out", output.toString()});
        return output;
    }

    private static String sources(Path root) throws Exception {
        try (var files = Files.walk(root)) {
            var code = new StringBuilder();
            for (var file : files.filter(path -> path.toString().endsWith(".java")).sorted().toList())
                code.append(Files.readString(file));
            return code.toString();
        }
    }

    @Test public void nativeSlotAssignmentIsAReference() throws Throwable {
        var input = fixture("slot-reference");
        var failures = nativeFailures(input, input.resolve("board.spptest"), 10);
        assertTrue(String.join("\n", failures.entrySet().stream().map(e -> e.getKey() + ": " + e.getValue()).toList()),
                failures.isEmpty());
    }

    @Test public void nativeSlotAssignmentEmitsNoMerge() throws Exception {
        var output = temporary.getRoot().toPath().resolve("slot-reference-native");
        Main.run(new String[]{"generate", "--source", fixture("slot-reference").toString(), "--output", output.toString(),
                "--environment", "testing"});
        String code = sources(output.resolve("src/main/java"));
        assertFalse(code, code.contains("ParticipantFacts.assign("));
        assertFalse(code, code.contains(".projectInto("));
    }

    @Test public void springSlotAssignmentIsAReference() throws Exception {
        var output = build("slot-reference", "spring-mybatis");
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(output);
        String rules = Files.readString(output.resolve("src/main/java/com/servpp/generated/pf/BoardRules.java"));
        assertFalse(rules, rules.contains("SppParticipants.assign("));
    }

    @Test public void tsSlotAssignmentIsAReference() throws Exception {
        TakeValueCopyTest.runTs(build("slot-reference", "ts-nest"));
    }

    /** T11: slot references may form a cycle; the calculation runs and the reply is written. */
    @Test public void nativeSlotReferencesMayFormACycle() throws Throwable {
        var input = fixture("slot-reference-cycle");
        assertEquals(1, TakeValueCopyTest.runNativeSuite(temporary, input, input.resolve("ring.spptest")));
    }

    /**
     * T8: a calculate before the transaction, in the replayed step, moves the slot to another scenario participant or
     * to a stored member; every attempt is rejected by the transfer's bound, so the step is replayed and then returned.
     * Each replay first puts the slot back to the caller's object and leaves the object it pointed at unchanged.
     */
    @Test(timeout = 300_000) public void nativeRetryRestoresSlotPointers() throws Exception {
        var loader = retryProject();
        var failures = new ArrayList<String>();
        try (loader) {
            for (String scenario : List.of("spendMember", "spendTag", "spendBadge", "spendInside")) {
                var rejected = retry(loader, scenario, 5, 10);
                expect(failures, "T8 rejected " + scenario, rejected, Map.of("open", "accepted", "tag m2", "accepted",
                        "outcome", "rejected QUANTUM_BOUND_REJECTED", "heldIsOriginal", true, "originalCode", "a",
                        "tagCode", "b", "badgeIsOriginal", true, "originalBadgeCode", "c", "badgeCode", "d"));
            }
            expect(failures, "T8 accepted spendMember", retry(loader, "spendMember", 50, 10),
                    Map.of("outcome", "accepted", "heldCode", "m2", "originalCode", "a"));
            expect(failures, "T8 accepted spendTag", retry(loader, "spendTag", 50, 10),
                    Map.of("outcome", "accepted", "heldIsTag", true, "originalCode", "a"));
            expect(failures, "T8 accepted spendBadge", retry(loader, "spendBadge", 50, 10),
                    Map.of("outcome", "accepted", "badgeIsParticipant", true, "originalBadgeCode", "c"));
            // T7: the quantum update's reference to the first badge survives the calculate that moves the slot on.
            expect(failures, "T7 grabThenRegrab", retry(loader, "grabThenRegrab", 50, 10),
                    Map.of("outcome", "accepted", "badges", List.of("x1", "x2"), "badgeIsLast", true));
        }
        assertTrue(String.join("\n", failures), failures.isEmpty());
    }

    private static void expect(List<String> failures, String name, Map<String, Object> outcome, Map<String, Object> expected) {
        for (var entry : expected.entrySet())
            if (!entry.getValue().equals(outcome.get(entry.getKey()))) {
                failures.add(name + ": " + entry.getKey() + " expected " + entry.getValue() + " but was "
                        + outcome.get(entry.getKey()) + " in " + outcome);
                return;
            }
    }

    private Path database;

    @SuppressWarnings("unchecked")
    private Map<String, Object> retry(URLClassLoader loader, String scenario, long cash, long amount) throws Exception {
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        thread.setContextClassLoader(loader);
        try {
            String url = "jdbc:h2:file:" + database.resolve("phy") + ";LOCK_TIMEOUT=20000";
            return (Map<String, Object>) loader.loadClass("slotretry.Driver")
                    .getMethod("run", String.class, String.class, long.class, long.class)
                    .invoke(null, url, scenario, cash, amount);
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    private URLClassLoader retryProject() throws Exception {
        Path source = temporary.newFolder("retry-source").toPath();
        var fixtures = fixture("slot-reference-retry");
        Files.copy(fixtures.resolve("purse.spp"), source.resolve("purse.spp"));
        Files.copy(fixtures.resolve("purse.app"), source.resolve("purse.app"));
        database = temporary.newFolder("retry-db").toPath();
        String url = "jdbc:h2:file:" + database.resolve("phy") + ";LOCK_TIMEOUT=20000";
        Files.writeString(source.resolve("purse.phy"), """
                domain purse;
                phy { environment testing {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "%1$s"; config driverClassName = "org.h2.Driver"; config table = "records"; }
                    backend purseDb { adapter localJdbc; at purseResource; repository records; quantumStore q;
                        config datasourceUrl = "%1$s"; config driverClassName = "org.h2.Driver"; }
                    quantumStore q { adapter jdbcQuantum; config datasourceUrl = "%1$s"; config driverClassName = "org.h2.Driver";
                        config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore";
                        config journalTable = "journal"; config valueTable = "vals"; }
                } }
                """.formatted(url));
        var output = temporary.getRoot().toPath().resolve("retry-generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(), "--environment", "testing"});
        var driver = temporary.newFolder("retry-driver").toPath().resolve("Driver.java");
        Files.copy(fixtures.resolve("Driver.java.txt"), driver);
        var classes = temporary.newFolder("retry-classes").toPath();
        String classpath = System.getProperty("java.class.path");
        var arguments = new ArrayList<>(List.of("-classpath", classpath, "-d", classes.toString(), driver.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        var diagnostics = new ByteArrayOutputStream();
        assertEquals(diagnostics.toString(), 0, ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics, arguments.toArray(String[]::new)));
        var urls = new ArrayList<>(List.of(classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()));
        for (String entry : classpath.split(File.pathSeparator)) urls.add(new File(entry).toURI().toURL());
        return new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader());
    }

    /** Runs every test of a native suite (each one, even after a failure); returns the failed tests and their messages. */
    private Map<String, String> nativeFailures(Path source, Path suite, int expected) throws Throwable {
        var output = temporary.newFolder().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(), "--environment", "testing"});
        var generated = SppTestCompiler.compile(suite.getFileName().toString(), Files.readString(suite));
        var testJava = temporary.newFolder().toPath().resolve(generated.className() + ".java");
        Files.writeString(testJava, generated.javaSource());
        var classes = temporary.newFolder().toPath();
        String classpath = System.getProperty("java.class.path");
        var arguments = new ArrayList<>(List.of("-classpath", classpath, "-d", classes.toString(), testJava.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        var diagnostics = new ByteArrayOutputStream();
        assertEquals(diagnostics.toString(), 0, ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics, arguments.toArray(String[]::new)));
        var urls = new ArrayList<>(List.of(classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()));
        for (String entry : classpath.split(File.pathSeparator)) urls.add(new File(entry).toURI().toURL());
        var failures = new LinkedHashMap<String, String>();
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
                executed++;
                try {
                    method.invoke(test);
                } catch (InvocationTargetException failure) {
                    failures.put(method.getName(), String.valueOf(failure.getCause()));
                }
            }
            assertEquals(expected, executed);
        } finally {
            thread.setContextClassLoader(previous);
        }
        return failures;
    }
}
