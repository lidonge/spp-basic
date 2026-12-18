package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.JsonNode;
import com.servpp.sdk.CompilationException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.Assert.*;

public class StagedAnalysisTest {
    private static final Path FIXTURE = Path.of("src/test/resources/analysis-stages").toAbsolutePath();

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void stagedWalletPassesItsMilestones() throws Exception {
        JsonNode scenarios = progress(check("scenarios", "scenarios"));
        assertEquals(2, scenarios.path("scenariosDefined").asInt());
        assertEquals(0, scenarios.path("scenariosWithFlow").asInt());
        assertEquals(2, scenarios.path("sourceCitationCount").asInt());
        assertTrue(scenarios.path("sourceCitationsPresent").asBoolean());
        assertDiagnostic(check("scenarios", "model"), "SPP_ANALYSIS_INCOMPLETE", "needs a participant declaration");

        JsonNode model = progress(check("model", "model"));
        assertEquals(0, model.path("scenariosWithFlow").asInt());
        assertDiagnostic(check("model", "flow"), "SPP_ANALYSIS_INCOMPLETE", "has no flow");

        JsonNode flow = progress(check("flow", "flow"));
        assertEquals(2, flow.path("scenariosWithFlow").asInt());
        assertEquals(1, flow.path("quantumUpdatesDefined").asInt());
        assertEquals(1, flow.path("quantumUpdatesComplete").asInt());
        assertEquals(1, flow.path("atomicServicesImplemented").asInt());
        assertEquals(2, flow.path("emptyAtomicServices").size());
        assertEquals("walletdemo.prepareReceipt", flow.path("emptyAtomicServices").get(0).asText());
        assertEquals("walletdemo.validateTopUp", flow.path("emptyAtomicServices").get(1).asText());
        assertDiagnostic(check("flow", "full"), "SPP_COMPILATION_FAILED", "must be assigned to an APP quantum store");

        var full = Main.run(new String[]{"check", "--source", FIXTURE.resolve("full").toString()});
        assertEquals(true, full.get("checked"));
        JsonNode deployed = (JsonNode) full.get("progress");
        assertEquals("full", deployed.path("stage").asText());
        assertEquals(3, deployed.path("atomicServicesImplemented").asInt());
        assertEquals(5, deployed.path("sourceCitationCount").asInt());
        assertTrue(deployed.path("emptyAtomicServices").isEmpty());
    }

    @Test public void flowRequiresTransfersAndDebitBounds() throws Exception {
        Path stub = changedFlow("funding.cash -> wallet.balance : topUp.amount;", "");
        assertDiagnostic(check(stub, "flow"), "SPP_ANALYSIS_INCOMPLETE", "moveTopUp has no transfer");

        Path noDebitBound = changedFlow("funding.cash: [0, null]; ", "");
        assertDiagnostic(check(noDebitBound, "flow"), "SPP_SEMANTIC_ERROR", "SPP_QUANTUM_BOUND_REQUIRED");
    }

    @Test public void earlyStagesPreserveBusinessValidation() throws Exception {
        Path positionRead = changedFlow(": topUp.amount;", ": funding.cash;");
        assertDiagnostic(check(positionRead, "scenarios"), "SPP_SEMANTIC_ERROR", "[QUANTUM_AMOUNT_READS_POSITION]");

        Path assignment = changedFlow("prepareReceipt(TopUp, Receipt) { }",
                "prepareReceipt(Funding) { funding.cash = 1; }");
        assertDiagnostic(check(assignment, "model"), "SPP_SEMANTIC_ERROR", "[P0-a]");

        Path misplacedTransfer = changedFlow("quantum update moveTopUp", "atomic calculate moveTopUp");
        assertDiagnostic(check(misplacedTransfer, "model"), "", "QUANTUM_TRANSFER_IN_CALCULATE");

        Path illegalCall = changedFlow("identify(walletView);", "postTopUp;");
        assertDiagnostic(check(illegalCall, "flow"), "SPP_SEMANTIC_ERROR", "service-call");

        String property = "spp.rule.CALC_BEFORE_QUANTUM";
        String previous = System.getProperty(property);
        try {
            System.setProperty(property, "error");
            Path lateCalculation = changedFlow("prepareReceipt;\n    transaction {", "transaction {\n        prepareReceipt;");
            assertDiagnostic(check(lateCalculation, "flow"), "CALC_BEFORE_QUANTUM", "prepareReceipt");
        } finally {
            if (previous == null) System.clearProperty(property);
            else System.setProperty(property, previous);
        }
    }

    @Test public void requirementsMatchBothGoldensAndDependOnlyOnSpp() throws Exception {
        Path source = temporary.newFolder("copied-sources").toPath();
        Files.copy(FIXTURE.resolve("flow/wallet.spp"), source.resolve("wallet.spp"));
        Files.writeString(source.resolve("wallet.app"), "ignored by req");
        Files.writeString(source.resolve("wallet.phy"), "ignored by req");
        for (String language : new String[]{"en", "zh"}) {
            Path out = temporary.getRoot().toPath().resolve(language).resolve("requirements.md");
            Main.run(new String[]{"req", "--source", FIXTURE.resolve("flow").toString(), "--lang", language, "--out", out.toString()});
            String expected = Files.readString(FIXTURE.resolve("requirements." + language + ".md"));
            assertEquals(expected, Files.readString(out));
            Main.run(new String[]{"req", "--source", source.toString(), "--lang", language, "--out", out.toString()});
            assertEquals(expected, Files.readString(out));
        }
    }

    @Test public void stagedWorkDefersAppReadKeysButFullCheckValidatesThem() throws Exception {
        Path source = temporary.newFolder("keyed-reads").toPath();
        for (String file : new String[]{"wallet.spp", "wallet.app", "wallet.phy"})
            Files.copy(FIXTURE.resolve("full").resolve(file), source.resolve(file));
        Path spp = source.resolve("wallet.spp");
        String model = Files.readString(spp);
        String lookup = """
                Contract Lookup short lookup { String code; }
                take Lookup as Wallet { mapsame; }
                readonly Scenario walletOf(Lookup, Wallet) { findWallet by lookup; }
                """;
        Files.writeString(spp, model + lookup);
        for (String stage : new String[]{"scenarios", "model", "flow"}) {
            var report = check(source, stage);
            progress(report);
            assertTrue(report.toString(), report.get("diagnostics").toString().contains("SPP_READ_KEYS_DEFERRED"));
        }
        progress(check(source, "full"));
        Path out = temporary.getRoot().toPath().resolve("keyed-requirements.md");
        Main.run(new String[]{"req", "--source", source.toString(), "--lang", "en", "--out", out.toString()});
        assertTrue(Files.readString(out).contains("walletOf"));

        Files.writeString(spp, model + lookup.replace("findWallet by lookup", "findWallet by absent"));
        progress(check(source, "flow"));
        assertDiagnostic(check(source, "full"), "SPP_COMPILATION_FAILED", "unknown or ambiguous scalar participant: absent");
    }

    @Test public void unknownStageAndLanguageAreRejected() {
        var stage = assertThrows(CompilationException.class,
                () -> Main.run(new String[]{"check", "--stage", "unknown"}));
        assertEquals("INVALID_ARGUMENT", stage.code());
        var language = assertThrows(CompilationException.class,
                () -> Main.run(new String[]{"req", "--source", ".", "--lang", "unknown", "--out", "req.md"}));
        assertEquals("INVALID_ARGUMENT", language.code());
    }

    private Path changedFlow(String before, String after) throws Exception {
        Path source = temporary.newFolder().toPath();
        String flow = Files.readString(FIXTURE.resolve("flow/wallet.spp"));
        assertTrue(flow.contains(before));
        Files.writeString(source.resolve("wallet.spp"), flow.replace(before, after));
        return source;
    }

    private static Map<String, Object> check(String fixture, String stage) throws Exception {
        return check(FIXTURE.resolve(fixture), stage);
    }

    private static Map<String, Object> check(Path source, String stage) throws Exception {
        return Main.run(new String[]{"check", "--source", source.toString(), "--stage", stage, "--format", "json"});
    }

    private static JsonNode progress(Map<String, Object> report) {
        assertEquals(report.toString(), true, report.get("checked"));
        return (JsonNode) report.get("progress");
    }

    private static void assertDiagnostic(Map<String, Object> report, String code, String message) {
        assertEquals(report.toString(), false, report.get("checked"));
        var diagnostics = (JsonNode) report.get("diagnostics");
        assertTrue(diagnostics.toString(), java.util.stream.StreamSupport.stream(diagnostics.spliterator(), false).anyMatch(diagnostic ->
                (code.isEmpty() || code.equals(diagnostic.path("code").asText()))
                        && diagnostic.path("message").asText().contains(message)));
    }
}
