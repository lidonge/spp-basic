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
import javax.tools.ToolProvider;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * The bound-rejection replay on the native target: the optimistic-step replay also covers a quantum bound rejection. Threads draw from one
 * bounded wallet through the generated services (src/test/resources/bounded-draw). A sweep computes its amount from the
 * wallet it read before the transaction; when another thread moved the wallet in between, the transfer's bound rejects
 * the stale amount, and the replayed step reads again and succeeds. A rejection that persists through the budget, and
 * an explicit check that names QUANTUM_BOUND_REJECTED, reach the caller; the explicit one is never replayed. Every run
 * conserves the positions and leaves the journal equal to the stored values.
 */
public class BoundedDrawNativeTest {
    private static final int THREADS = 8, ROUNDS = 10;
    @ClassRule public static TemporaryFolder temporary = new TemporaryFolder();
    private static Variant replaying, generous, single;

    /** A generated and compiled copy of the fixture with one APP budget. */
    private record Variant(URLClassLoader loader, Path database) {
        String url() { return "jdbc:h2:file:" + database.resolve("phy") + ";LOCK_TIMEOUT=20000"; }

        @SuppressWarnings("unchecked")
        Map<String, Object> run(String mode, long cash) throws Exception {
            var thread = Thread.currentThread();
            var previous = thread.getContextClassLoader();
            thread.setContextClassLoader(loader);
            try {
                return (Map<String, Object>) loader.loadClass("boundeddraw.Driver")
                        .getMethod("run", String.class, String.class, long.class, int.class, int.class)
                        .invoke(null, url(), mode, cash, THREADS, ROUNDS);
            } finally {
                thread.setContextClassLoader(previous);
            }
        }
    }

    @BeforeClass public static void generate() throws Exception {
        replaying = variant("replaying", null);
        generous = variant("generous", "@optimisticRetry(retries=\"20\") { }");
        single = variant("single", "@optimisticRetry(retries=\"0\") { }");
    }

    private static Variant variant(String name, String annotation) throws Exception {
        Path source = temporary.newFolder(name + "-source").toPath();
        var fixtures = Path.of("src/test/resources/bounded-draw");
        Files.copy(fixtures.resolve("purse.spp"), source.resolve("purse.spp"));
        String app = Files.readString(fixtures.resolve("purse.app"));
        Files.writeString(source.resolve("purse.app"), annotation == null ? app
                : app.replace("\ntransactions { default", "\n" + annotation + "\ntransactions { default"));
        Path database = temporary.newFolder(name + "-db").toPath();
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
        var output = temporary.getRoot().toPath().resolve(name + "-generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(), "--environment", "testing"});
        var driver = temporary.newFolder(name + "-driver").toPath().resolve("Driver.java");
        Files.copy(fixtures.resolve("Driver.java.txt"), driver);
        var classes = temporary.newFolder(name + "-classes").toPath();
        String classpath = System.getProperty("java.class.path");
        var arguments = new ArrayList<>(List.of("-classpath", classpath, "-d", classes.toString(), driver.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        var diagnostics = new ByteArrayOutputStream();
        assertEquals(diagnostics.toString(), 0, ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics, arguments.toArray(String[]::new)));
        String sweep = Files.readString(output.resolve("src/main/java/com/servpp/generated/purse/service/SimpleSweep.java"));
        assertTrue(sweep, sweep.contains("instanceof com.servpp.service.transaction.QuantumBoundRejection"));
        assertTrue(sweep, sweep.contains("$attempt >= " + (annotation == null ? "3" : annotation.replaceAll("\\D", ""))));
        var urls = new ArrayList<>(List.of(classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()));
        for (String entry : classpath.split(File.pathSeparator)) urls.add(new File(entry).toURI().toURL());
        return new Variant(new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader()), database);
    }

    @AfterClass public static void close() throws Exception {
        for (var variant : new Variant[]{replaying, generous, single}) if (variant != null) variant.loader().close();
    }

    private static long number(Map<String, Object> outcome, String key) {
        return ((Number) outcome.getOrDefault(key, 0)).longValue();
    }

    /**
     * Nothing is created or lost, no position is below its bound, and every stored value is its opening value plus its
     * journaled movements: a rolled-back attempt left neither a value nor a journal row behind.
     */
    private static void conserved(Map<String, Object> outcome, long wallet) {
        long reserve = Driver.RESERVE;
        assertEquals(outcome.toString(), wallet + reserve, number(outcome, "$W") + number(outcome, "$S") + number(outcome, "$R"));
        assertTrue(outcome.toString(), number(outcome, "$W") >= 0 && number(outcome, "$R") >= 0);
        assertEquals(outcome.toString(), number(outcome, "$W"), wallet + number(outcome, "$journal.W"));
        assertEquals(outcome.toString(), number(outcome, "$S"), number(outcome, "$journal.S"));
        assertEquals(outcome.toString(), number(outcome, "$R"), reserve + number(outcome, "$journal.R"));
    }

    private static final String BOUND = "rejected QUANTUM_BOUND_REJECTED";

    /**
     * Every sweep succeeds once it reads a current wallet. The default budget (three) almost always suffices here; the
     * test allows twenty so that a burst of contention on a loaded machine cannot exhaust it.
     */
    @Test(timeout = 300_000) public void staleSweepsAreReplayedUntilTheyFit() throws Exception {
        var outcome = generous.run("sweep", 0);
        assertEquals(outcome.toString(), THREADS * ROUNDS, number(outcome, "fill accepted"));
        assertEquals(outcome.toString(), THREADS * ROUNDS, number(outcome, "accepted"));
        conserved(outcome, 0);
        assertEquals(outcome.toString(), Driver.RESERVE - THREADS * ROUNDS * 10, number(outcome, "$R"));
        assertTrue(outcome.toString(), number(outcome, "$reads") >= 2L * THREADS * ROUNDS);
        // The default budget: every attempt ends accepted or with the rejection after four tries, nothing else.
        var standard = replaying.run("sweep", 0);
        assertEquals(standard.toString(), THREADS * ROUNDS, number(standard, "accepted") + number(standard, BOUND));
        conserved(standard, 0);
    }

    @Test(timeout = 300_000) public void zeroBudgetReturnsTheStaleRejection() throws Exception {
        var outcome = single.run("sweep", 0);
        assertEquals(outcome.toString(), THREADS * ROUNDS, number(outcome, "fill accepted"));
        assertEquals(outcome.toString(), THREADS * ROUNDS, number(outcome, "accepted") + number(outcome, BOUND));
        assertTrue(outcome.toString(), number(outcome, BOUND) > 0);
        // One wallet read per attempt: nothing was replayed.
        assertEquals(outcome.toString(), 2L * THREADS * ROUNDS, number(outcome, "$reads"));
        conserved(outcome, 0);
    }

    /** 75 units for 80 one-unit draws: exactly 75 succeed; each of the 5 others is tried four times, then returned. */
    @Test(timeout = 300_000) public void insufficientTotalAdmitsExactlyWhatFits() throws Exception {
        var outcome = replaying.run("spend", 75);
        assertEquals(outcome.toString(), 75, number(outcome, "accepted"));
        assertEquals(outcome.toString(), 5, number(outcome, BOUND));
        assertEquals(outcome.toString(), 75 + 5 * 4, number(outcome, "$reads"));
        assertEquals(outcome.toString(), 0, number(outcome, "$W"));
        conserved(outcome, 75);
        var once = single.run("spend", 75);
        assertEquals(once.toString(), 5, number(once, BOUND));
        assertEquals(once.toString(), THREADS * ROUNDS, number(once, "$reads"));
    }

    /** A check that rejects with the code itself is a business rejection: one attempt, the draw rolled back. */
    @Test(timeout = 300_000) public void explicitRejectionWithTheSameCodeIsNotReplayed() throws Exception {
        var outcome = replaying.run("spendCapped", 75);
        assertEquals(outcome.toString(), THREADS * ROUNDS, number(outcome, BOUND));
        assertEquals(outcome.toString(), THREADS * ROUNDS, number(outcome, "$reads"));
        assertEquals(outcome.toString(), 75, number(outcome, "$W"));
        conserved(outcome, 75);
    }

    /** Mirrors {@code Driver.RESERVE} in the fixture. */
    private static final class Driver { static final long RESERVE = 1000; }
}
