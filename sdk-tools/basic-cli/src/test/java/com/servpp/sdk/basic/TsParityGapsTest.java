package com.servpp.sdk.basic;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * ts-nest parity cases that were once refused with TS_TARGET_UNSUPPORTED. The emitted code is always checked; the
 * emitted project's own suites run against PostgreSQL when SPP_TS_TEST_DATABASE_URL names a database
 * (Node 22 or later on the PATH).
 */
public class TsParityGapsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path emit(String fixture) throws Exception { return emit(fixture, "testing"); }

    private Path emit(String fixture, String environment) throws Exception {
        var source = Path.of("src", "test", "resources", fixture).toAbsolutePath();
        var output = temporary.getRoot().toPath().resolve(fixture.replace('/', '-') + "-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--out", output.toString(), "--environment", environment});
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url != null) run(output, url);
        return output;
    }

    private static String service(Path output) throws Exception {
        return Files.readString(output.resolve("src/service.ts"));
    }

    @Test public void calculationsUseTheTargetPhysicalDecimal() throws Exception {
        String rules = Files.readString(emit("physical-decimal").resolve("src/rules.ts"));
        assertTrue(rules, rules.contains("assignDecimal(amounts.input, 8, 5, DecimalValue.ROUND_DOWN)"));
        assertTrue(rules, rules.contains("divideRounded(decimal(amounts.input), decimal(\"2\"), 5, DecimalValue.ROUND_DOWN)"));
    }

    /** A find of a role view of a stored player by a constant result column reads the row into the role in place. */
    @Test public void roleLookupByConstantResultColumn() throws Exception {
        String code = service(emit("ngr-gaps/result-key"));
        assertTrue(code, code.contains("readLink") && code.contains("findLinkRecord"));
    }

    /** A joined predicate over a reference (foreign key) and over a performer fact runs as correlated EXISTS. */
    @Test public void joinedPredicatesOverReferenceAndPerformerPaths() throws Exception {
        String queries = Files.readString(emit("ts-query-paths").resolve("src/queries.ts"));
        assertTrue(queries, queries.contains("eb.exists(eb.selectFrom(\"PEOPLE as q1\")"));
        assertTrue(queries, queries.contains("eb1.exists(eb1.selectFrom(\"PEOPLE as q2\")"));
    }

    /** An optional keyed collection is an identity batch: each element is read by its own key, in key order, in place. */
    @Test public void keyedCollectionReadsEachElementByItsOwnKey() throws Exception {
        String queries = Files.readString(emit("ngr-gaps/keyed-lock").resolve("src/queries.ts"));
        assertTrue(queries, queries.contains("$ordered") && queries.contains("forUpdate()")
                && queries.contains("isIdentified($item)"));
    }

    /** A call with a body runs the body only if the check passes or the participant is identified. */
    @Test public void scopedGuardsRunTheirBodyOnlyWhenThePrecedingCallPasses() throws Exception {
        String code = service(emit("ts-scoped-guards", "develop"));
        assertTrue(code, code.contains("let $passed = true;") && code.contains("if ($passed) {"));
    }

    /** An explicit APP write or read through a role view of a stored player reads and writes the player row. */
    @Test public void projectedWritesAndReadsGoThroughTheRoleView() throws Exception {
        String code = service(emit("spring-projected-writes", "develop"));
        assertTrue(code, code.contains("repository.insertEntry(trx, item)") && code.contains("repository.deleteEntry(trx, item)"));
    }

    private void run(Path project, String url) throws Exception {
        // The emitted modules import ../<domain>/..., so a folder of the domain's name sits beside src.
        var matcher = Pattern.compile("from '\\.\\./([A-Za-z0-9_]+)/model'").matcher(service(project));
        if (matcher.find()) {
            Path domain = project.resolve(matcher.group(1));
            if (!Files.exists(domain)) Files.createSymbolicLink(domain, Path.of("src"));
        }
        Path log = project.resolve("run.log");
        for (var command : List.of(List.of("npm", "install", "--no-audit", "--no-fund"),
                List.of("./node_modules/.bin/tsc", "--noEmit", "--rootDir", "."), List.of("npx", "vitest", "run"))) {
            var builder = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
            builder.environment().put("DATABASE_URL", url);
            var process = builder.start();
            assertTrue("timed out: " + command, process.waitFor(5, TimeUnit.MINUTES));
            assertEquals(Files.readString(log), 0, process.exitValue());
        }
        if (System.getenv("SPP_TS_TEST_LOG") != null) System.out.println(Files.readString(log));
    }
}
