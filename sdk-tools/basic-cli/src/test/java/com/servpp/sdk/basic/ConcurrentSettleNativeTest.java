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
 * Native target under real contention: several threads settle the same versioned row through keyed optional reads and
 * boolean-filtered repository queries (src/test/resources/concurrent-settle). Every attempt either commits or ends with
 * the optimistic-step exhaustion code; nothing else may surface, and a rolled-back attempt leaves no write behind. A composite
 * key with a boolean part is read by its identity text: before its parts were bound with their column types, H2 failed
 * those reads once contention made it recompile the cached statement ("BOOLEAN and CHARACTER VARYING(4) are not
 * comparable").
 */
public class ConcurrentSettleNativeTest {
    private static final int THREADS = 8, ROUNDS = Integer.getInteger("concurrentSettle.rounds", 8);
    @ClassRule public static TemporaryFolder temporary = new TemporaryFolder();
    private static URLClassLoader loader;
    private static Path database;

    @BeforeClass public static void generate() throws Exception {
        Path source = temporary.newFolder("source").toPath();
        var fixtures = Path.of("src/test/resources/concurrent-settle");
        for (String name : List.of("tally.spp", "loop.spp", "tally.app")) Files.copy(fixtures.resolve(name), source.resolve(name));
        database = temporary.newFolder("db").toPath();
        String url = url("phy");
        Files.writeString(source.resolve("tally.phy"), """
                domain tally;
                phy { environment testing {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "%1$s"; config driverClassName = "org.h2.Driver"; config table = "records"; }
                    backend tallyDb { adapter localJdbc; at tallyResource; repository records;
                        config datasourceUrl = "%1$s"; config driverClassName = "org.h2.Driver"; }
                } }
                """.formatted(url));
        var output = temporary.getRoot().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(), "--environment", "testing"});
        var driver = temporary.newFolder("driver").toPath().resolve("Driver.java");
        Files.copy(fixtures.resolve("Driver.java.txt"), driver);
        var classes = temporary.newFolder("classes").toPath();
        String classpath = System.getProperty("java.class.path");
        var arguments = new ArrayList<>(List.of("-classpath", classpath, "-d", classes.toString(), driver.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        var diagnostics = new ByteArrayOutputStream();
        assertEquals(diagnostics.toString(), 0, ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics, arguments.toArray(String[]::new)));
        var urls = new ArrayList<>(List.of(classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()));
        for (String entry : classpath.split(File.pathSeparator)) urls.add(new File(entry).toURI().toURL());
        loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader());
    }

    @AfterClass public static void close() throws Exception { if (loader != null) loader.close(); }

    private static String url(String name) {
        return "jdbc:h2:file:" + database.resolve(name) + ";LOCK_TIMEOUT=20000";
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> settle(String scenario) throws Exception {
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        thread.setContextClassLoader(loader);
        try {
            return (Map<String, Object>) loader.loadClass("concurrentsettle.Driver").getMethod("run", String.class, String.class, int.class, int.class)
                    .invoke(null, url("phy"), scenario, THREADS, ROUNDS);
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    @Test public void scenarioLoopReplaysOnceAfterAVersionConflict() throws Exception {
        var control = settle("loopControl");
        var replay = settle("loopReplay");
        assertEquals(3, control.remove("$inserts"));
        assertEquals(6, replay.remove("$inserts"));
        assertEquals(Map.of("hits", 163L, "version", 3L, "visited", 3L,
                "1", 11L, "2", 21L, "3", 31L), control);
        assertEquals(control, replay);
    }

    @Test public void replaysFromTheFirstEntryWhenTheSecondWriteConflicts() throws Exception {
        assertEquals(Map.of("attempts", List.of("1", "1", "2", "3"), "visited", 3L,
                "1", "HELD:2", "2", "HELD:3", "3", "HELD:2"), settle("loopEntries"));
    }

    /** Commits plus optimistic-step exhaustions account for every attempt; the stored counter equals the commits (version starts at 1). */
    private static void verify(Map<String, Object> outcome) {
        long accepted = ((Number) outcome.getOrDefault("accepted", 0)).longValue();
        long exhausted = ((Number) outcome.getOrDefault(EXHAUSTED, 0)).longValue();
        assertEquals(outcome.toString(), THREADS * ROUNDS, accepted + exhausted);
        assertTrue(outcome.toString(), accepted > 0);
        assertEquals(outcome.toString(), accepted, outcome.get("$hits"));
        assertEquals(outcome.toString(), accepted + 1, outcome.get("$version"));
    }

    /** The outcome name the driver gives an attempt that ended with the optimistic-step exhaustion code. */
    private static final String EXHAUSTED = "rejected PERSISTENCE_VERSION_CONFLICT";

    @Test(timeout = 300_000) public void keyedOptionalReadThenVersionedUpdate() throws Exception { verify(settle("settleKeyed")); }

    @Test(timeout = 300_000) public void keyedReadInsideTheTransaction() throws Exception { verify(settle("settleInside")); }

    @Test(timeout = 300_000) public void lockedBooleanFilteredFind() throws Exception { verify(settle("settleOpenLocked")); }

    @Test(timeout = 300_000) public void constantKeyFindOnACompositeBooleanKey() throws Exception { verify(settle("settleSlot")); }

    @Test(timeout = 300_000) public void keyedReadOnACompositeBooleanKey() throws Exception { verify(settle("settleSlotKeyed")); }

    @Test(timeout = 300_000) public void keyedCollectionReadInsideTheTransaction() throws Exception { verify(settle("settleBatchInside")); }

    @Test(timeout = 300_000) public void booleanConstantFilteredFind() throws Exception { verify(settle("settleOpen")); }

    @Test(timeout = 300_000) public void booleanParameterFilteredFind() throws Exception { verify(settle("settleFlagged")); }

    @Test(timeout = 300_000) public void rolledBackAttemptLeavesNoHeldEvent() throws Exception {
        var outcome = settle("settleEvent");
        verify(outcome);
        assertEquals(outcome.toString(), outcome.get("$hits"), outcome.get("$held"));
    }
}
