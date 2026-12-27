package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/**
 * End to end: a quantum update that reads a position it does not transfer (Charge.due) in a
 * condition or an amount is the formal QUANTUM_AMOUNT_READS_POSITION diagnostic on every target, never the internal
 * QUANTUM_UPDATE_SHAPE_UNSUPPORTED failure. Under the migration flag the condition form keeps its baseline build;
 * the amount form, which never had a code shape, stays an error. A transfer endpoint picked by a filter on a quantum
 * field (holds[reserved > 0].first) is the same stale read and is refused the same way.
 */
public class UntransferredQuantumReadTest {
    private static final Path FIXTURE = Path.of("src/test/resources/untransferred-read").toAbsolutePath();
    private static final String FLAG = "spp.rule.QUANTUM_AMOUNT_READS_POSITION";
    private static final String CODE = "[QUANTUM_AMOUNT_READS_POSITION]";

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void checkReportsTheFormalDiagnosticWithItsLocation() throws Exception {
        for (String form : new String[]{"condition", "amount"}) {
            Map<String, Object> report = Main.run(new String[]{"check", "--source", FIXTURE.resolve(form).toString(), "--format", "json"});
            assertEquals(form + ": " + report, false, report.get("checked"));
            var diagnostics = (JsonNode) report.get("diagnostics");
            assertTrue(form + ": " + diagnostics, java.util.stream.StreamSupport.stream(diagnostics.spliterator(), false).anyMatch(d ->
                    "SPP_SEMANTIC_ERROR".equals(d.path("code").asText()) && "fee.spp".equals(d.path("file").asText())
                            && d.path("line").asInt() == 6 && d.path("column").asInt() > 0
                            && d.path("message").asText().contains(CODE) && d.path("message").asText().toLowerCase().contains("charge.due")));
        }
    }

    @Test public void everyTargetRefusesBothFormsWithTheDiagnostic() throws Exception {
        for (String form : new String[]{"condition", "amount"})
            for (String target : new String[]{"spring-mybatis", "ts-nest", "native"})
                assertRefused(form, target, build(form, target));
    }

    @Test public void migrationFlagKeepsTheConditionFormButNotTheAmountForm() throws Exception {
        String previous = System.setProperty(FLAG, "warning");
        try {
            for (String target : new String[]{"spring-mybatis", "ts-nest", "native"}) {
                Outcome condition = build("condition", target);
                assertNull(target + ": " + condition.output, condition.failure);
                Outcome amount = build("amount", target);
                assertRefused("amount", target, amount);
                assertTrue(target + ": " + amount.output, amount.output.contains("migration flag does not apply"));
            }
        } finally {
            if (previous == null) System.clearProperty(FLAG); else System.setProperty(FLAG, previous);
        }
    }

    /** ngr-gaps/members with release choosing its hold by a quantum filter: the endpoint is decided by a stale value. */
    @Test public void endpointPickedByAQuantumFilterIsRefusedOnEveryTarget() throws Exception {
        Path members = Path.of("src/test/resources/ngr-gaps/members").toAbsolutePath();
        Path source = temporary.newFolder("members-quantum-pick").toPath();
        try (var files = java.nio.file.Files.list(members)) {
            for (Path file : files.toList()) java.nio.file.Files.copy(file, source.resolve(file.getFileName()));
        }
        Path spp = source.resolve("book.spp");
        String text = java.nio.file.Files.readString(spp);
        String release = "quantum update release(Account, Request, Receipt) {\n    Hold h = account.holds[eventNo == request.eventNo].first;";
        assertTrue(text, text.contains(release));
        java.nio.file.Files.writeString(spp, text.replace(release,
                "quantum update release(Account, Request, Receipt) {\n    Hold h = account.holds[reserved > 0].first;"));
        for (String target : new String[]{"spring-mybatis", "ts-nest", "native"}) {
            Outcome outcome = build(source, target, "testing");
            assertRefused("members release", target, outcome);
            assertTrue(target + ": " + outcome.output, outcome.output.contains("the choice of the endpoint h.reserved"));
        }
        String previous = System.setProperty(FLAG, "warning");
        try {
            for (String target : TARGETS)
                assertWarning(build(source, target, "testing"), "the choice of the endpoint h.reserved");
        } finally {
            if (previous == null) System.clearProperty(FLAG); else System.setProperty(FLAG, previous);
        }
        // .one selects by field == value keys only: a quantum filter term there is PICK_KEY, never a quantum pick
        java.nio.file.Files.writeString(spp, text.replace(release, "quantum update release(Account, Request, Receipt) {\n"
                + "    Hold h = account.holds[eventNo == request.eventNo && reserved > 0].one;"));
        Outcome one = build(source, "native", "testing");
        assertNotNull(one.output, one.failure);
        assertTrue(one.output, one.output.contains("[PICK_KEY]"));
    }

    private static final Path RELAYS = Path.of("src/test/resources/quantum-read-relays").toAbsolutePath();
    private static final String[] TARGETS = {"spring-mybatis", "ts-nest", "native"};

    private Path variant(Path fixture, String file, String original, String replacement) throws Exception {
        Path source = temporary.newFolder().toPath();
        try (var files = Files.list(fixture)) {
            for (Path path : files.toList()) Files.copy(path, source.resolve(path.getFileName()));
        }
        Path spp = source.resolve(file);
        String text = Files.readString(spp);
        assertTrue(text, text.contains(original));
        Files.writeString(spp, text.replace(original, replacement));
        return source;
    }

    private Path release(String body) throws Exception {
        return variant(Path.of("src/test/resources/ngr-gaps/members"), "book.spp",
                "if (h != null) { h.reserved -> account.free : receipt.amount + request.amount; }", body);
    }

    private void refusesRead(Path source, String read) throws Exception {
        for (String target : TARGETS) {
            Outcome outcome = build(source, target, "testing");
            assertRefused(read, target, outcome);
            assertTrue(outcome.output, outcome.output.contains(read));
        }
    }

    @Test public void ternaryReassignmentPreservesWrittenFacts() throws Exception {
        refusesRead(release("""
                Hold g = account.released[eventNo == request.eventNo].first;
                Receipt s = receipt;
                s.amount = g.reserved;
                s = request.amount > 0 ? s : receipt;
                if (h != null) { h.reserved -> account.free : s.amount; }
                """), "s.amount (g.reserved)");
    }

    private Path relay(String declarations, String fields, String body) throws Exception {
        Path source = variant(RELAYS.resolve("control"), "relay.spp",
                "Contract Request {", declarations + "Contract Request { " + fields);
        Path spp = source.resolve("relay.spp");
        String transfer = "h.reserved -> account.free : request.amount;";
        String text = Files.readString(spp);
        assertTrue(text, text.contains(transfer));
        Files.writeString(spp, text.replace(transfer, body));
        return source;
    }

    private void acceptsOnEveryTarget(Path source) throws Exception {
        for (String target : TARGETS) {
            Outcome outcome = build(source, target, "testing");
            assertNull(target + " " + outcome.output, outcome.failure);
            assertFalse(outcome.output, outcome.output.contains(CODE));
        }
    }

    @Test public void collectionNamesOnSelectedRowsAreFields() throws Exception {
        for (String name : new String[]{"first", "last"}) {
            String body = "if (request.groups[0]." + name + "[reserved > 0].exists) { "
                    + "h.reserved -> account.free : request.amount; }";
            acceptsOnEveryTarget(relay("Role Row { String code; long reserved; }\n"
                    + "Role Group { String code; quantum long reserved; Row[] " + name + "; }\n",
                    "Group[] groups;", body));
            refusesRead(relay("Role Group { String code; long reserved; Hold[] " + name + "; }\n",
                    "Group[] groups;", body), "reads reserved, a quantum value");
        }
    }

    @Test public void aWriteThroughAnAliasCanReachItsTargetOnTheThirdIteration() throws Exception {
        refusesRead(relay("", "Slip left;", """
                Hold g = account.spare[eventNo == request.eventNo].first;
                Slip k = request.left;
                Slip t = request.left;
                for (Hold x : account.holds) {
                    k.total = g.reserved;
                    k = t;
                    t = slip;
                }
                h.reserved -> account.free : slip.total;
                """), "Slip.total (g.reserved)");
    }

    @Test public void selectedQuantumFieldsAreCheckedAfterFiltering() throws Exception {
        String transfer = "h.reserved -> account.free : receipt.amount + request.amount;";
        String body = "if (h != null && %s.first.%s > 0) { " + transfer + " }";
        String nested = "account.released[expiresAt > 0][eventNo == request.eventNo]";
        refusesRead(release(body.formatted(nested, "reserved")), "Hold.reserved");
        refusesRead(release(body.formatted(
                "(request.amount > 0 ? account.released : account.holds)[expiresAt > 0]", "reserved")), "Hold.reserved");
        acceptsOnEveryTarget(release(body.formatted(nested, "expiresAt")));
    }

    @Test public void anAliasReboundInOneArmDoesNotAffectTheOther() throws Exception {
        acceptsOnEveryTarget(relay("", "Slip left;", """
                Hold g = account.spare[eventNo == request.eventNo].first;
                Slip s = slip;
                if (request.primary) {
                    s = request.left;
                } else {
                    s.total = g.reserved;
                    h.reserved -> account.free : request.left.total;
                }
                """));
    }

    @Test public void everyTargetChecksFiltersAndFactRelays() throws Exception {
        var reads = Map.of("ternary-endpoint", "the choice of the endpoint h.reserved",
                "nested-endpoint", "the choice of the endpoint h.reserved",
                "fact-endpoint", "the choice of the endpoint Slip.hold.reserved",
                "alias-fact", "Slip.total (g.reserved)");
        for (String target : TARGETS) {
            for (var form : reads.entrySet()) {
                Outcome outcome = build(RELAYS.resolve(form.getKey()), target, "testing");
                assertRefused(form.getKey(), target, outcome);
                assertTrue(outcome.output, outcome.output.contains(form.getValue()));
            }
            for (String form : new String[]{"control", "plain-ternary"}) {
                Outcome outcome = build(RELAYS.resolve(form), target, "testing");
                assertNull(outcome.output, outcome.failure);
                assertFalse(outcome.output, outcome.output.contains(CODE));
            }
        }
    }

    @Test public void migrationFlagPreservesRelayBuilds() throws Exception {
        String previous = System.setProperty(FLAG, "warning");
        try {
            for (String target : TARGETS) {
                for (String form : new String[]{"ternary-endpoint", "nested-endpoint", "fact-endpoint"})
                    assertWarning(build(RELAYS.resolve(form), target, "testing"), "the choice of the endpoint");
                // The member transfer has a generator plan, so this amount can be downgraded.
                assertWarning(build(RELAYS.resolve("alias-fact"), target, "testing"), "Slip.total (g.reserved)");
            }
        } finally {
            if (previous == null) System.clearProperty(FLAG); else System.setProperty(FLAG, previous);
        }
    }

    private static void assertWarning(Outcome outcome, String read) {
        assertNull(outcome.output, outcome.failure);
        assertTrue(outcome.output, outcome.output.lines().anyMatch(line -> line.contains("SPP_MIGRATION_WARNING")
                && line.contains(CODE) && line.contains(read)));
    }

    private static void assertRefused(String form, String target, Outcome outcome) {
        String where = form + " on " + target + ": " + outcome.output;
        assertNotNull(where, outcome.failure);
        assertTrue(where, outcome.output.contains(CODE));
        assertFalse(where, outcome.output.contains("QUANTUM_UPDATE_SHAPE_UNSUPPORTED"));
        assertFalse(where, outcome.output.contains("IllegalStateException"));
    }

    private record Outcome(Integer failure, String output) { }

    /** Runs the CLI in its own JVM: the compiler worker writes its diagnostics to the inherited standard error. */
    private Outcome build(String form, String target) throws Exception {
        return build(FIXTURE.resolve(form), target, null);
    }

    private Outcome build(Path sourceDir, String target, String environment) throws Exception {
        Path out = temporary.getRoot().toPath().resolve(sourceDir.getFileName() + "-" + target + "-" + System.nanoTime());
        String source = sourceDir.toString();
        var command = new java.util.ArrayList<>(java.util.List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString()));
        if (System.getProperty(FLAG) != null) command.add("-D" + FLAG + "=" + System.getProperty(FLAG));
        command.addAll(java.util.List.of("-cp", System.getProperty("java.class.path"), Main.class.getName()));
        command.addAll(target.equals("native")
                ? java.util.List.of("generate", "--source", source, "--output", out.toString())
                : java.util.List.of("build", "--target", target, "--source", source, "--out", out.toString()));
        if (environment != null) command.addAll(java.util.List.of("--environment", environment));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        int exit = process.waitFor();
        return new Outcome(exit == 0 ? null : exit, output);
    }
}
