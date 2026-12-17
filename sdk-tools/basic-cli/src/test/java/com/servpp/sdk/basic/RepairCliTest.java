package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class RepairCliTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private record Output(int status, String stdout) { }
    private Output cli(String... args) throws Exception {
        return cli(java.util.List.of(), args);
    }

    private Output cli(java.util.List<String> jvmOptions, String... args) throws Exception {
        var cmd = new java.util.ArrayList<String>();
        cmd.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        cmd.addAll(jvmOptions);
        java.util.Collections.addAll(cmd, "-cp", System.getProperty("java.class.path"), Main.class.getName());
        java.util.Collections.addAll(cmd, args);
        var p = new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        var text = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        return new Output(p.waitFor(), text);
    }

    @Test public void jsonLinesSafeFixAndExplain() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path file = root.resolve("entry.spp");
        String initial = """
                domain shop;
                Entity Product short product { String code; }
                Role Item short item { String note; }
                take Product as Item;
                atomic calculate clear(Item) { /*😀*/ item.note = ""; }
                Scenario preview(Item) { clear(item); }
                  """;
        Files.writeString(file, initial);
        Files.writeString(root.resolve("entry.app"), """
                domain shop;
                system services { idempotency: false; duplicateGuard: false; partialUpdate: false; propertyTracking: false; }
                """);
        var result = cli("check", "--source", root.toString(), "--format", "json");
        assertEquals(result.stdout, 0, result.status);
        String previous = "";
        int count = 0;
        var json = new ObjectMapper();
        var schema = com.github.fge.jsonschema.main.JsonSchemaFactory.byDefault().getJsonSchema(
                json.readTree(getClass().getResource("/diagnostic.schema.json")));
        for (String line : result.stdout.lines().toList()) {
            JsonNode diagnostic = json.readTree(line);
            var validation = schema.validate(diagnostic);
            assertTrue(validation.toString(), validation.isSuccess());
            for (String key : new String[]{"code","severity","file","line","column","cause","message","fixHint","relatedLocations","count"})
                assertTrue(key, diagnostic.has(key));
            var code = diagnostic.get("code").asText();
            assertTrue(previous.compareTo(code) <= 0);
            previous = code;
            assertEquals("entry.spp", diagnostic.get("file").asText());
            assertTrue(diagnostic.path("safe").asBoolean());
            if (code.endsWith("PADDED_BLANK")) {
                var edit = diagnostic.path("edits").get(0);
                assertEquals("\"\"", initial.substring(edit.get("start").asInt(), edit.get("end").asInt()));
            }
            count++;
        }
        assertEquals(2, count);
        assertEquals(0, cli("fix", "--source", root.toString(), "--code", "SPP_REDUNDANT_PADDED_BLANK").status);
        assertEquals(initial.replace("= \"\"", "= BLANK"), Files.readString(file));
        assertEquals(0, cli("fix", "--source", root.toString(), "--all-safe").status);
        assertTrue(Files.readString(file).contains("readonly Scenario"));
        var clean = cli("check", "--source", root.toString(), "--format", "json");
        assertEquals(0, clean.status);
        assertEquals("", clean.stdout);
        var again = cli("fix", "--source", root.toString(), "--all-safe");
        assertEquals(0, json.readTree(again.stdout).path("result").path("applied").intValue());
        var page = cli("explain", "SPP_REDUNDANT_PADDED_BLANK");
        assertEquals(0, page.status);
        assertTrue(page.stdout.contains("BLANK") && page.stdout.contains("Right"));
    }

    @Test public void reportsAndExplainsEnumOrdering() throws Exception {
        var page = cli("explain", "SPP_ENUM_ORDER_COMPARE");
        assertEquals(0, page.status);
        assertTrue(page.stdout, page.stdout.contains("declaration order"));

        Path root = temporary.newFolder().toPath();
        Files.writeString(root.resolve("entry.spp"), """
                domain shop;
                Enum Priority { LOW:"Z", HIGH:"A" }
                Role Item short item { boolean ordered; }
                atomic calculate rank(Item) { item.ordered = Priority.LOW < Priority.HIGH; }
                readonly Scenario preview(Item) { rank(item); }
                """);
        var result = cli("check", "--source", root.toString(), "--format", "json");
        assertEquals(result.stdout, 0, result.status);
        var json = new ObjectMapper();
        var diagnostics = new java.util.ArrayList<JsonNode>();
        for (String line : result.stdout.lines().toList()) {
            var entry = json.readTree(line);
            if (entry.path("code").asText().equals("SPP_ENUM_ORDER_COMPARE")) diagnostics.add(entry);
        }
        assertEquals(result.stdout, 1, diagnostics.size());
        var diagnostic = diagnostics.get(0);
        var schema = com.github.fge.jsonschema.main.JsonSchemaFactory.byDefault().getJsonSchema(
                json.readTree(getClass().getResource("/diagnostic.schema.json")));
        var validation = schema.validate(diagnostic);
        assertTrue(validation.toString(), validation.isSuccess());
        assertEquals("info", diagnostic.path("severity").asText());
        assertEquals("entry.spp", diagnostic.path("file").asText());
        assertEquals(0, cli("check", "--source", root.toString(), "--format", "text").status);
    }

    @Test public void fieldCopyRunIsAWarningByDefaultAndAnErrorInStrictMode() throws Exception {
        Path root = temporary.newFolder().toPath();
        Files.writeString(root.resolve("entry.spp"), """
                domain ledger;
                Entity Source { int a; int b; int c; int d; int e; }
                Entity Target { int a; int b; int c; int d; int e; int revision; }
                atomic calculate project(Source, Target) {
                    target.a = source.a;
                    target.b = source.b;
                    target.c = source.c;
                    target.d = source.d;
                    target.e = source.e;
                }
                readonly Scenario preview(Source, Target) { project(source, target); }
                """);
        String code = "SPP_REDUNDANT_FIELD_COPY";
        var warning = cli("check", "--source", root.toString(), "--format", "json");
        assertEquals(warning.stdout, 0, warning.status);
        assertTrue(warning.stdout, warning.stdout.contains("\"code\":\"" + code + "\",\"severity\":\"warning\""));
        var error = cli("check", "--strict", "--source", root.toString(), "--format", "json");
        assertNotEquals(error.stdout, 0, error.status);
        assertTrue(error.stdout, error.stdout.contains("\"code\":\"" + code + "\",\"severity\":\"error\""));
        assertEquals(0, cli("check", "--source", root.toString(), "--format", "text").status);
        assertNotEquals(0, cli("check", "--strict", "--source", root.toString(), "--format", "text").status);
        var page = cli("explain", code);
        assertEquals(page.stdout, 0, page.status);
        assertTrue(page.stdout, page.stdout.contains("mapsame") && page.stdout.contains("snapshot(before"));
    }

    @Test public void validationReportPreservesLocatedAndUnlocatedErrors() throws Exception {
        Path root = temporary.newFolder().toPath();
        var report = new DiagnosticReport(root);
        report.failed(new IllegalArgumentException("Validation failed:\n"
                + root.resolve("shop.spp") + ":4:2 First error\nUnknown participant elsewhere"));
        Path json = root.resolve("report.json");
        report.write(json);
        var rows = new ObjectMapper().readTree(json.toFile()).get("diagnostics");
        assertEquals(2, rows.size());
        assertEquals("Unknown participant elsewhere", rows.get(0).get("message").asText());
        assertEquals("shop.spp", rows.get(1).get("file").asText());
    }

    @Test public void calculationBeforeQuantumHasItsOwnCodeAtTheCalculateCall() throws Exception {
        Path root = temporary.newFolder().toPath();
        Files.writeString(root.resolve("ledger.spp"), """
                domain ledger;
                Entity Wallet { String code; quantum long cash; quantum long held; }
                Contract Slip { long amount; }
                atomic calculate price(Slip) { slip.amount += 1; }
                quantum update move(Wallet, Slip) { wallet.cash -> wallet.held : slip.amount; }
                Scenario settle(Wallet, Slip) {
                    transaction {
                        price;
                        move bounds { wallet.cash: [0, null]; };
                    }
                }
                """);
        Files.writeString(root.resolve("ledger.app"), """
                domain ledger;
                quantumStore ledgerStore { attribute Wallet.cash; attribute Wallet.held; }
                scope { local { quantum resource(funds, Wallet.cash, Wallet.held) move; } }
                """);
        Files.writeString(root.resolve("ledger.phy"), """
                domain ledger;
                phy {
                    quantumStore ledgerStore {
                        adapter jdbcQuantum;
                        config datasourceUrl = "jdbc:h2:mem:ledger";
                        config driverClassName = "org.h2.Driver";
                        config journalStore = "com.servpp.service.transaction.JdbcQuantumJournalStore";
                        config journalTable = "journal";
                        config valueTable = "vals";
                    }
                }
                """);
        var result = cli("check", "--source", root.toString(), "--format", "json");
        assertEquals(result.stdout, 0, result.status);
        var warning = quantumOrderDiagnostic(result);
        assertEquals("warning", warning.path("severity").asText());
        var strict = cli("check", "--source", root.toString(), "--format", "json", "--strict");
        assertEquals(strict.stdout, 0, strict.status);
        assertEquals("warning", quantumOrderDiagnostic(strict).path("severity").asText());
        var optedIn = cli(java.util.List.of("-Dspp.rule.CALC_BEFORE_QUANTUM=error"),
                "check", "--source", root.toString(), "--format", "json");
        assertEquals(optedIn.stdout, 2, optedIn.status);
        var error = quantumOrderDiagnostic(optedIn);
        assertEquals("error", error.path("severity").asText());
        assertEquals(error.get("message"), warning.get("message"));
        assertEquals(error.get("column"), warning.get("column"));
    }

    private JsonNode quantumOrderDiagnostic(Output result) throws Exception {
        var diagnostic = new ObjectMapper().readTree(result.stdout.lines()
                .filter(line -> line.contains("CALC_BEFORE_QUANTUM")).findFirst().orElseThrow());
        assertEquals("CALC_BEFORE_QUANTUM", diagnostic.path("code").asText());
        assertEquals("ledger.spp", diagnostic.path("file").asText());
        assertEquals(8, diagnostic.path("line").intValue());
        return diagnostic;
    }

    @Test public void reportedSemanticErrorFailsCheckInBothFormats() throws Exception {
        Path root = temporary.newFolder().toPath();
        Files.writeString(root.resolve("example.spp"), """
                domain example;
                Role Source { int units; }
                Role View { Source component; }
                take Source as View { Source component = other; }
                """);
        assertNotEquals(0, cli("check", "--source", root.toString()).status);
        assertNotEquals(0, cli("check", "--source", root.toString(), "--format", "text").status);
        var json = cli("check", "--source", root.toString(), "--format", "json");
        assertNotEquals(0, json.status);
        assertTrue(json.stdout, json.stdout.contains("\"severity\":\"error\"")
                && json.stdout.contains("Participant mapping must name a declared performer of the same type."));
    }

    @Test public void defaultServiceNameConflictFailsCheckInBothFormats() throws Exception {
        Path root = temporary.newFolder().toPath();
        Files.writeString(root.resolve("example.spp"), """
                domain example;
                Entity Widget { String code; }
                Role CreateWidget { String label; }
                """);
        assertNotEquals(0, cli("check", "--source", root.toString(), "--format", "text").status);
        var json = cli("check", "--source", root.toString(), "--format", "json");
        assertNotEquals(0, json.status);
        var diagnostic = new ObjectMapper().readTree(json.stdout.lines()
                .filter(line -> line.contains("conflicts with a default service")).findFirst().orElseThrow());
        assertEquals("error", diagnostic.path("severity").asText());
        assertEquals("example.spp", diagnostic.path("file").asText());
        assertEquals(3, diagnostic.path("line").asInt());
    }

    @Test public void syntaxFailureCarriesOriginalLocation() throws Exception {
        Path root = temporary.newFolder().toPath();
        Files.writeString(root.resolve("broken.spp"), "domain shop;\nRole Item { int ; }\n");
        var failure = cli("check", "--source", root.toString(), "--format", "json");
        assertNotEquals(0, failure.status);
        var first = new ObjectMapper().readTree(failure.stdout.lines().findFirst().orElseThrow());
        assertEquals("error", first.path("severity").asText());
        assertEquals("broken.spp", first.path("file").asText());
        assertEquals(2, first.path("line").intValue());
    }
}
