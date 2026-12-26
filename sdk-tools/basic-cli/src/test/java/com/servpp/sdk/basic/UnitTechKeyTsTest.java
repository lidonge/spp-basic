package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * The unit-test keys of quantum participants on ts-nest (suites of resources/unit-techkey, native reference
 * {@link UnitTechKeyNativeTest}). With SPP_TS_TEST_DATABASE_URL (PostgreSQL) the emitted suites run: the key suites
 * pass, the two suites that name the merchant by an identity fail at run time.
 */
public class UnitTechKeyTsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void theEmittedTestsCheckTheKeyTheMerchantReallyHas() throws Exception {
        Path out = UnitTechKeySpringTest.build(temporary, "ts-nest",
                List.of("keys.spptest", "identity-key.spptest", "identity-explicit.spptest"));
        String keys = suite(out, "keys");
        assertTrue(keys, keys.contains("\\\"customerNumber\\\":\\\"T1\\\""));
        assertTrue(keys, keys.contains("await t.transfer(\"Buyer.wallet\", \"B-100\", \"Merchant.cash\", \"T1\", decimal(\"45.50\"))"));
        assertTrue(keys, keys.contains("await t.transfer(\"Buyer.wallet\", \"B-100\", \"Merchant.cash\", \"M-1\", decimal(\"45.50\"))"));
        assertTrue(keys, keys.contains("await t.transfer(\"Merchant.cash\", \"T1\", \"Partner.cash\", \"2\", decimal(\"7\"))"));
        // A fixture's transfer leg of a keyed merchant is expanded into the test, so it names this test's keys.
        assertTrue(keys, keys.contains("await t.transfer(\"Buyer.wallet\", \"B-100\", \"Merchant.cash\", \"M-7\", decimal(\"5\"))"));
        String identity = suite(out, "identity-key");
        assertTrue(identity, identity.contains("t.compare(\"Merchant M-1\", \"==\", \"unit test technical key: no Merchant participant"
                + " has the test key M-1; the runner keys Merchant as T1\")"));
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url == null) return;
        var results = run(out, url);
        assertEquals(results.toString(), 10, results.size());
        results.forEach((name, outcome) -> {
            boolean red = name.startsWith("Naming the merchant by");
            assertEquals(name + ": " + outcome, red ? "failed" : "passed", outcome.status());
            if (red) UnitTechKeyNativeTest.assertKeyFailure(new AssertionError(outcome.message()));
        });
    }

    /** A field assertion on a participant builds on ts-nest. */
    @Test public void aFieldAssertionBuildsOnTypeScript() throws Exception {
        UnitTechKeySpringTest.build(temporary, "ts-nest", List.of("reads-identity.spptest"));
    }

    /** A conditional transfer dispatches to its plan: the guard reads the identity field as the test gives it. */
    @Test public void aConditionalTransferRunsOnTypeScript() throws Exception {
        Path out = UnitTechKeySpringTest.build(temporary, "ts-nest", List.of("service-reads.spptest"));
        String rules = Files.readString(out.resolve("src/domains/shop/rules.ts"));
        assertTrue(rules, rules.contains("export function payUnnamed("));
        assertTrue(rules, rules.contains("if ($amount.lt(0)) throw new Rejection(\"QUANTUM_TRANSFER_INVALID_AMOUNT\");"));
        String reads = suite(out, "service-reads");
        assertTrue(reads, reads.contains("expect(plannedTransfer($moves, \"Buyer.wallet\", \"B-100\", \"Merchant.cash\", \"\", decimal(\"4\"))"));
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url == null) return;
        var results = run(out, url);
        assertEquals(results.toString(), 2, results.size());
        results.forEach((name, outcome) -> assertEquals(name + ": " + outcome, "passed", outcome.status()));
    }

    @Test public void aNegativeExpectedTransferNeedsExpectEvenWithoutAPlan() throws Exception {
        Path out = UnitTechKeySpringTest.build(temporary, "ts-nest", List.of("negative-expected.spptest"));
        String text = suite(out, "negative-expected");
        assertTrue(text, text.contains("import { expect, test } from 'vitest';"));
        assertTrue(text, text.contains("expect.fail("));
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url == null) return;
        var results = run(out, url);
        assertEquals(results.toString(), 1, results.size());
        var failure = results.firstEntry().getValue();
        assertEquals("failed", failure.status());
        assertTrue(failure.message(), failure.message().contains("Invalid transfer amount"));
    }

    private static String suite(Path out, String name) throws Exception {
        try (var files = Files.list(out.resolve("test"))) {
            return Files.readString(files.filter(file -> file.getFileName().toString().endsWith("-" + name + "-spptest.test.ts"))
                    .findFirst().orElseThrow());
        }
    }

    record Outcome(String status, String message) { }

    static TreeMap<String, Outcome> run(Path project, String url) throws Exception {
        Path service = project.resolve("src/service.ts");
        var matcher = Pattern.compile("from '\\.\\./([A-Za-z0-9_]+)/model'").matcher(Files.exists(service) ? Files.readString(service) : "");
        if (matcher.find()) {
            Path domain = project.resolve(matcher.group(1));
            if (!Files.exists(domain)) Files.createSymbolicLink(domain, Path.of("src"));
        }
        Path log = project.resolve("run.log");
        var commands = List.of(List.of("npm", "install", "--no-audit", "--no-fund"),
                TsGeneratedProject.typeCheck(project),
                List.of("npx", "vitest", "run", "--reporter=default", "--reporter=json", "--outputFile.json=vitest-results.json"));
        for (int index = 0; index < commands.size(); index++) {
            var builder = new ProcessBuilder(commands.get(index)).directory(project.toFile()).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
            builder.environment().put("DATABASE_URL", url);
            var process = builder.start();
            assertTrue("timed out: " + commands.get(index), process.waitFor(5, TimeUnit.MINUTES));
            if (index < 2) assertEquals(Files.readString(log), 0, process.exitValue());
        }
        Files.readString(log).lines().filter(line -> line.contains("Tests") && (line.contains("passed") || line.contains("failed")))
                .forEach(line -> System.out.println("[unit-techkey ts-nest on PostgreSQL] " + line.replaceAll("\u001B\\[[0-9;]*m", "").strip()));
        var results = new TreeMap<String, Outcome>();
        var json = new ObjectMapper().readTree(project.resolve("vitest-results.json").toFile());
        for (var file : json.path("testResults"))
            for (var assertion : file.path("assertionResults")) {
                String message = assertion.path("failureMessages").isEmpty() ? "" : assertion.path("failureMessages").get(0).asText();
                results.put(assertion.path("title").asText(), new Outcome(assertion.path("status").asText(), message));
                if (!message.isEmpty())
                    System.out.println("[unit-techkey ts-nest] " + assertion.path("title").asText() + " FAILED: " + message.lines().findFirst().orElse(""));
            }
        return results;
    }
}
