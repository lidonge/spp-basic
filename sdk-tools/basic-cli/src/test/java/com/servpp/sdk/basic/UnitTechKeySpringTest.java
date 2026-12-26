package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * The unit-test keys of quantum participants on spring-mybatis (suites of resources/unit-techkey, native reference
 * {@link UnitTechKeyNativeTest}): a leg names the test key, the emitted test checks the key the merchant really has.
 * With -Dspp.spring.verifyGeneratedProjects=true the emitted project runs on H2: the key suites pass, the two suites
 * that name the merchant by an identity fail at run time.
 */
public class UnitTechKeySpringTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path build(TemporaryFolder temporary, String target, List<String> suites) throws Exception {
        return build(temporary, UnitTechKeyNativeTest.fixture(), List.of("people", "shop"), target, suites);
    }

    static Path build(TemporaryFolder temporary, Path fixture, List<String> domains, String target, List<String> suites)
            throws Exception {
        Path source = temporary.newFolder().toPath();
        for (String domain : domains) {
            Files.createDirectories(source.resolve(domain));
            try (var files = Files.list(fixture.resolve(domain))) {
                for (Path file : files.toList()) Files.copy(file, source.resolve(domain).resolve(file.getFileName()));
            }
        }
        Path tests = temporary.newFolder().toPath();
        for (String suite : suites) Files.copy(fixture.resolve(suite), tests.resolve(suite));
        Path out = temporary.newFolder().toPath().resolve(target);
        Main.run(new String[]{"build", "--target", target, "--source", source.toString(), "--tests", tests.toString(),
                "--environment", "testing", "--out", out.toString()});
        return out;
    }

    /** The emitted test class, string literals joined and white space collapsed (the emitted code is formatted). */
    private static String test(Path out, String name) throws Exception {
        return Files.readString(out.resolve("src/test/java/com/servpp/generated/shop/" + name + ".java"))
                .replaceAll("\"\\s*\\+\\s*\"", "").replaceAll("\\(\\s+", "(").replaceAll("\\s+", " ");
    }

    @Test public void theEmittedTestsCheckTheKeyTheMerchantReallyHas() throws Exception {
        Path out = build(temporary, "spring-mybatis",
                List.of("keys.spptest", "identity-key.spptest", "identity-explicit.spptest", "reads-identity.spptest"));
        String byKey = test(out, "KeysPayingNamesTheMerchantByItsTestKeyTest");
        assertTrue(byKey, byKey.contains("\\\"customerNumber\\\":\\\"T1\\\""));
        assertTrue(byKey, byKey.contains("assertEquals(\"T1\", move.toKey(), \"Merchant T1\");"));
        String given = test(out, "KeysAMerchantTheTestGivesAnIdentityIsStillNamedByItsTestKeyTest");
        assertTrue(given, given.contains("\\\"customerNumber\\\":\\\"M-1\\\""));
        assertTrue(given, given.contains("assertEquals(\"M-1\", move.toKey(), \"Merchant T1 (row key \\\"M-1\\\")\");"));
        String partner = test(out, "KeysKeysFollowTheSignatureAndAOneCharacterColumnTakesTheBareNumberTest");
        assertTrue(partner, partner.contains("assertEquals(\"T1\", move.fromKey(), \"Merchant T1\");"));
        assertTrue(partner, partner.contains("assertEquals(\"2\", move.toKey(), \"Partner 2\");"));
        String identity = test(out, "IdentityKeyNamingTheMerchantByAnIdentityFailsTest");
        assertTrue(identity, identity.contains("fail(\"unit test technical key: no Merchant participant has the test key M-1;"
                + " the runner keys Merchant as T1\");"));
        String read = test(out, "ReadsIdentityATestThatReadsTheIdentityFieldSeesItUnsetTest");
        assertTrue("the identity field the test reads stays unset", read.contains("\\\"customerNumber\\\":\\\"\\\""));
        assertTrue(read, read.contains("assertEquals(\"\", move.toKey(), \"Merchant T1 (row key \\\"\\\")\");"));
        // A participant of a type with a business key is untouched.
        assertTrue(byKey, byKey.contains("assertEquals(\"B-100\", move.fromKey());"));
        if (!Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) return;
        var results = verify(out);
        var red = Map.of("IdentityKeyNamingTheMerchantByAnIdentityFailsTest", 1,
                "IdentityExplicitNamingTheMerchantByTheIdentityTheTestGivesFailsTest", 1);
        assertEquals(results.toString(), 11, results.size());
        results.forEach((name, outcome) -> {
            int failures = red.getOrDefault(name, 0);
            assertEquals(name + ": " + outcome, failures, outcome.failures());
            assertEquals(name + ": " + outcome, 0, outcome.errors());
            if (failures > 0) UnitTechKeyNativeTest.assertKeyFailure(new AssertionError(outcome.message()));
        });
    }

    @Test public void aCalculationKeysNoParticipantOnSpring() throws Exception {
        Path out = build(temporary, "spring-mybatis", List.of("calculation.spptest"));
        String calculation = test(out, "CalculationACalculationKeysNoParticipantTest");
        assertFalse(calculation, calculation.contains("T1"));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects"))
            verify(out).forEach((name, outcome) -> assertEquals(name + ": " + outcome, 0, outcome.failures() + outcome.errors()));
    }

    /** A conditional transfer dispatches to its plan: the guard reads the identity field as the test gives it. */
    @Test public void aConditionalTransferRunsOnSpring() throws Exception {
        Path out = build(temporary, "spring-mybatis", List.of("service-reads.spptest"));
        String unset = test(out, "ServiceReadsAServiceThatReadsTheIdentityFieldSeesItUnsetAsOnNativeTest");
        assertTrue(unset, unset.contains("moves = PayUnnamedUnitRules.payUnnamed("));
        assertTrue(unset, unset.contains("assertTrue(PayUnnamedUnitRules.moved(moves, \"Buyer.wallet\", \"B-100\", \"Merchant.cash\", \"\","
                + " new BigDecimal(\"4\")),"));
        String rules = Files.readString(out.resolve("src/test/java/com/servpp/generated/shop/PayUnnamedUnitRules.java"));
        assertTrue(rules, rules.contains("static List<Move> payUnnamed("));
        if (!Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) return;
        var results = verify(out);
        assertEquals(results.toString(), 2, results.size());
        results.forEach((name, outcome) -> assertEquals(name + ": " + outcome, 0, outcome.failures() + outcome.errors()));
    }

    record Outcome(int tests, int failures, int errors, String message) { }

    /** Runs the emitted project's tests; the outcome of every test class (a failing class does not stop the others). */
    static Map<String, Outcome> verify(Path project) throws Exception {
        String repository = System.getProperty("maven.repo.local");
        var command = new java.util.ArrayList<>(List.of("mvn", "-B", "verify", "-Dsurefire.failIfNoSpecifiedTests=false"));
        if (repository != null) command.add("-Dmaven.repo.local=" + repository);
        Path log = project.resolve("verify.log");
        Process maven = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
        try {
            assertTrue("Emitted Maven project timed out", maven.waitFor(5, TimeUnit.MINUTES));
        } finally {
            if (maven.isAlive()) maven.destroyForcibly();
        }
        Files.readString(log).lines()
                .filter(line -> line.matches("\\[[A-Z]+\\] Tests run: \\d+, Failures: \\d+, Errors: \\d+, Skipped: \\d+"))
                .forEach(line -> System.out.println("[unit-techkey spring-mybatis] " + line));
        var results = new TreeMap<String, Outcome>();
        Path reports = project.resolve("target/surefire-reports");
        assertTrue(Files.readString(log), Files.isDirectory(reports));
        try (var files = Files.list(reports)) {
            for (Path report : files.filter(file -> file.getFileName().toString().startsWith("TEST-")
                    && file.toString().endsWith(".xml")).toList()) {
                var document = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(report.toFile());
                var suite = document.getDocumentElement();
                String name = suite.getAttribute("name");
                name = name.substring(name.lastIndexOf('.') + 1);
                var failures = document.getElementsByTagName("failure");
                String message = failures.getLength() == 0 ? "" : ((org.w3c.dom.Element) failures.item(0)).getAttribute("message");
                results.put(name, new Outcome(Integer.parseInt(suite.getAttribute("tests")), Integer.parseInt(suite.getAttribute("failures")),
                        Integer.parseInt(suite.getAttribute("errors")), message));
                if (!message.isEmpty()) System.out.println("[unit-techkey spring-mybatis] " + name + " FAILED: " + message);
            }
        }
        return results;
    }
}
