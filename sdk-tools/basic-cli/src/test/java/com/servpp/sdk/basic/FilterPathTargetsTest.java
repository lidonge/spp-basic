package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * A path of single-valued participant fields inside a filter (plan.lessons[slot.start >= plan.probe.slot.end]) reads
 * like the same path in a loop (m.slot.start): one suite (src/test/resources/filter-path) compares the filter with
 * the loop and with flattened fields on native, Spring and TypeScript, including an unset field at the end of a path.
 * A missing participant in the middle of a path fails the request exactly as the loop does on each target (native:
 * the same rejection; Spring and TypeScript: the filter reads through the same accessor chain as the loop).
 */
public class FilterPathTargetsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static final Path FIXTURE = Path.of("src/test/resources/filter-path").toAbsolutePath();
    static final int SUITE_TESTS = 5;

    private Path source() throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String name : List.of("timetable.spp", "timetable.app", "timetable.spptest")) Files.copy(FIXTURE.resolve(name), source.resolve(name));
        return source;
    }

    @Test public void nativeFilterPathsReadLikeTheLoop() throws Throwable {
        Path source = source();
        assertEquals(SUITE_TESTS, TakeValueCopyTest.runNativeSuite(temporary, source, source.resolve("timetable.spptest")));
    }

    /** A lesson without a slot: the filter and the loop end the request with the same outcome. */
    @Test public void nativeMissingMiddleParticipantEndsLikeTheLoop() throws Throwable {
        Path source = source();
        String head = "domain timetable;\napplication timetableApp;\n";
        String request = "request { plan = { code = \"p9\"; lessons = [ { code = \"x\"; day = 1 } ] } }\n    expect accepted;\n";
        var outcomes = new java.util.ArrayList<String>();
        for (String scenario : List.of("filterMissing", "loopMissing")) {
            Path suite = temporary.newFolder().toPath().resolve("missing.spptest");
            Files.writeString(suite, head + "test \"missing slot\" scenario " + scenario + " {\n    " + request + "}\n");
            try {
                TakeValueCopyTest.runNativeSuite(temporary, source, suite);
                outcomes.add("accepted");
            } catch (Throwable failure) {
                outcomes.add(String.valueOf(failure.getMessage()).lines().filter(line -> line.trim().startsWith("actual:"))
                        .findFirst().orElse(String.valueOf(failure.getMessage())));
            }
        }
        assertTrue(outcomes.toString(), outcomes.get(1).contains("rejected"));
        assertEquals(outcomes.get(1), outcomes.get(0));
    }

    @Test public void springFilterPathsReadLikeTheLoop() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("spring");
        Path source = source();
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        String rules;
        try (var files = Files.walk(out.resolve("src/main/java"))) {
            rules = files.filter(file -> file.toString().endsWith(".java")).map(file -> {
                try { return Files.readString(file); } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
            }).reduce("", String::concat);
        }
        assertTrue(rules, rules.contains(".getSlot().getStart()"));
        assertFalse(rules, rules.contains("getSlot.start") || rules.contains("getSlot.room"));
        // pathOnly/loopOnly and guardedPath/guardedLoop: the filter reads the path with the loop's expression, only the
        // element variable differs
        String spring = rules.replaceAll("\\s+", "").replaceAll("sppFilter\\d+|localM", "E");
        assertEquals(4, occurrences(spring, "SppMath.decimal(E.getSlot().getStart()).compareTo(newBigDecimal(\"0\"))>0"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            SpringTargetTest.verify(out);
            assertEquals(SUITE_TESTS, DateTimeTargetsTest.springSuiteTests(out, "timetable"));
        }
    }

    @Test public void typeScriptFilterPathsReadLikeTheLoop() throws Exception {
        Path out = temporary.getRoot().toPath().resolve("ts");
        Path source = source();
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--tests", source.toString(),
                "--environment", "testing", "--out", out.toString()});
        String ts;
        try (var files = Files.walk(out.resolve("src"))) {
            ts = files.filter(file -> file.toString().endsWith(".ts")).map(file -> {
                try { return Files.readString(file); } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
            }).reduce("", String::concat);
        }
        assertFalse(ts, ts.contains(".slot.start") || ts.contains(".slot.room"));
        String typed = ts.replaceAll("\\s+", "").replaceAll("\\$sppFilter_\\d+|\\$local_m!", "E");
        assertEquals(4, occurrences(typed, "decimal(E.slot!.start).cmp(decimal(\"0\"))>0"));
        String database = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (database == null) return;
        String log = DateTimeTargetsTest.runTs(out, "suite-timetable", database, "UTC");
        assertTrue(log, log.replaceAll("\u001B\\[[0-9;]*m", "").matches("(?s).*Tests\\s+" + SUITE_TESTS + " passed.*"));
    }

    private static int occurrences(String text, String part) {
        int count = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + 1)) count++;
        return count;
    }
}
