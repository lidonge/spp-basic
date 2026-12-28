package com.servpp.sdk.basic;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * += and -= on a stored member collection need an owner whose collection is a stored view: one read from storage, or
 * one a keyed insert gave its view, with or without members (native: the collection holds a JdbcMembers view). The
 * same suite runs on native and on ts-nest, and its first cases plus a numbered member on Spring: every other owner is
 * rejected STORED_COLLECTION_OWNER_REQUIRED, HTTP 400 on all three targets.
 */
public class TsPlusEqUnstoredOwnerTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    static final Path FIXTURE = Path.of("src", "test", "resources", "ts-plus-eq-unstored").toAbsolutePath();
    /** Cases of tspe.spptest: control, a-m. */
    static final int CASES = 14;
    static final int STATE_CASES = 3;

    private Path source(String suite) throws Exception {
        var dir = temporary.newFolder().toPath();
        for (String ext : List.of("spp", "app", "phy")) Files.copy(FIXTURE.resolve("tspe." + ext), dir.resolve("tspe." + ext));
        Files.copy(FIXTURE.resolve(suite + ".spptest"), dir.resolve(suite + ".spptest"));
        return dir;
    }

    /** The test blocks of a suite, each with the suite header, so a case can run alone. */
    static List<String> blocks(String suite) throws Exception {
        var header = new StringBuilder();
        var blocks = new ArrayList<StringBuilder>();
        for (String line : Files.readAllLines(FIXTURE.resolve(suite + ".spptest"))) {
            if (line.startsWith("test \"")) blocks.add(new StringBuilder());
            (blocks.isEmpty() ? header : blocks.get(blocks.size() - 1)).append(line).append('\n');
        }
        return blocks.stream().map(block -> header + block.toString()).toList();
    }

    @Test public void nativeRunsEveryCase() throws Throwable {
        var failures = new ArrayList<String>();
        var cases = blocks("tspe");
        assertEquals(CASES, cases.size());
        for (String text : cases) {
            var dir = source("tspe");
            var suite = dir.resolve("one.spptest");
            Files.writeString(suite, text);
            try { assertEquals(1, TakeValueCopyTest.runNativeSuite(temporary, dir, suite)); }
            catch (Throwable t) { failures.add(text.lines().filter(l -> l.startsWith("test \"")).findFirst().orElse("?") + " -> " + t); }
        }
        assertTrue(String.join("\n", failures), failures.isEmpty());
    }

    /** Spring answers like native: STORED_COLLECTION_OWNER_REQUIRED (HTTP 400), and += after an insert without members is accepted. */
    @Test public void springRefusesLikeNative() throws Exception {
        var dir = source("tspe-spring");
        var output = temporary.getRoot().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", dir.toString(), "--out", output.toString(), "--environment", "testing"});
        if (!Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) return;
        var log = output.resolve("verify.log");
        var p = new ProcessBuilder("mvn", "-B", "-o", "verify").directory(output.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        assertTrue(p.waitFor(10, TimeUnit.MINUTES));
        assertEquals(Files.readString(log), 0, p.exitValue());
    }

    @Test public void tsRefusesLikeNative() throws Exception {
        var dir = source("tspe");
        var output = temporary.getRoot().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", dir.toString(), "--tests", dir.toString(), "--out", output.toString(), "--environment", "testing"});
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url == null) return;
        Files.copy(FIXTURE.resolve("tspe-state.test.ts"), output.resolve("test").resolve("tspe-state.test.ts"), StandardCopyOption.REPLACE_EXISTING);
        try { FailRestoreTsTargetTest.run(output, url, "tspe", CASES + STATE_CASES); }
        finally {
            var log = output.resolve("run.log");
            if (Files.exists(log)) Files.copy(log, Path.of(System.getProperty("tspe.logs", output.toString()), "tspe-ts.log"), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    @Test public void tsChecksTheOwnerBeforeAllocatingTheNumber() throws Exception {
        var dir = source("tspe");
        var output = temporary.getRoot().toPath().resolve("ts-order");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", dir.toString(), "--out", output.toString(), "--environment", "testing"});
        var ts = new StringBuilder();
        try (var files = Files.list(output.resolve("src"))) {
            for (Path file : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".ts"))::iterator) ts.append(Files.readString(file)).append('\n');
        }
        String text = ts.toString();
        int number = text.indexOf(" + uuid7()");
        assertTrue("a numbered member is generated", number > 0);
        assertTrue("the owner check comes before the number is allocated", text.lastIndexOf("requireStoredMembers(", number) > text.lastIndexOf("const $value =", number));
    }
}
