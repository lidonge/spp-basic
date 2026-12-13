package com.servpp.lang;

import com.servpp.lang.models.*;
import java.nio.file.*;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Generated LOCAL blocks (NGR LocalTx): the quantum frame ({@code LocalBlocks.quantum(tx, resource)}, which builds the
 * quantum entanglement boundary at run time) is emitted only for blocks that move quantum.
 */
public class LocalTxQuantumFrameEmitTest {
    private static SppDomain compile() throws Exception { return compile("", null); }

    private static SppDomain compile(String appExtra, String phy) throws Exception {
        return compile("mode: LOCAL; resource: records;", appExtra, phy);
    }

    private static SppDomain compile(String transactions, String appExtra, String phy) throws Exception {
        var project = new SppProject();
        var source = Files.createTempFile("localtx-frame", ".spp");
        var app = Files.createTempFile("localtx-frame", ".app");
        var phyFile = Files.createTempFile("localtx-frame", ".phy");
        try {
            Files.writeString(source, "domain demo; Role Account { String code; quantum decimal available; quantum decimal reserved; decimal amount; } "
                    + "atomic update save(Account account); atomic update note(Account account); "
                    + "quantum update hold(Account account) { account.available -> account.reserved : account.amount; } "
                    + "Scenario plain(Account account) { transaction { save(account); } } "
                    + "Scenario moving(Account account) { transaction { hold(account); } } "
                    + "atomic calculate measure(Account account) { account.amount = account.amount + 1; } "
                    + "Scenario reading(Account account) { transaction { measure(account); } } "
                    + "Scenario mixed(Account account) { transaction { save(account); hold(account); note(account); } }");
            new SppCompiler(source.toFile(), project).compile();
            project.getSppDomainMap().values().forEach(SppDomain::dealEntityToRoleMaps);
            Files.writeString(app, "domain demo; application demoapp { environment develop { deploy demo; transactions { " + transactions + " } } } tables roles { table ACCOUNTS(Account) { primarykey(Account.code); } } "
                    + "quantumStore ledgerStore { attribute Account.available; attribute Account.reserved; } "
                    + "scope { local { persist account update keys (code) save; persist account update keys (code) note; quantum resource(ledger, Account.available, Account.reserved) hold; } } " + appExtra);
            new AppCompiler(app.toFile(), project).compile();
            if (phy != null) {
                Files.writeString(phyFile, "domain demo; " + phy);
                new AppCompiler(phyFile.toFile(), project).compile();
            }
            DomainDeploymentValidator.validate(project);
            var domain = project.getDomain("demo");
            domain.validateAppDeclarations();
            assertTrue(domain.getAppParseErrors().toString(), domain.getAppParseErrors().isEmpty());
            return domain;
        } finally { Files.deleteIfExists(source); Files.deleteIfExists(app); Files.deleteIfExists(phyFile); }
    }

    private static String java(SppDomain domain, String scenario) {
        return ((SppService) domain.getSppClass(scenario)).getScenarioBodyJava();
    }

    @Test public void blockThatMovesQuantumOpensTheQuantumFrame() throws Exception {
        String java = java(compile(), "Moving");
        assertTrue(java, java.contains("com.servpp.service.ngr.LocalTx "));
        assertTrue(java, java.contains("com.servpp.service.ngr.LocalBlocks.quantum("));
        assertTrue(java, java.contains(".commit();"));
        assertFalse(java, java.contains("ScenarioTx.run("));
    }

    /**
     * A block of reads only (its plan mode is AT: no update names a mode) runs on a LocalTx on the quantum journal's
     * boundary, as the old block's quantum access scope did.
     */
    @Test public void readOnlyBlockRunsOnALocalTx() throws Exception {
        String java = java(compile(), "Reading");
        assertTrue(java, java.contains("LocalBlocks.localPlan(com.servpp.service.transaction.TransactionMode.AT, "));
        assertTrue(java, java.contains("com.servpp.service.ngr.LocalTx $sppTx0 = com.servpp.service.ngr.LocalBlocks.quantumTx()"));
        assertTrue(java, java.contains("measure.measure(account)"));
        assertFalse(java, java.contains("LocalBlocks.quantum("));
        assertFalse(java, java.contains("ScenarioTx.run("));
    }

    /** A scenario bound to a technical service keeps its frame around the body; its blocks still run on a LocalTx. */
    @Test public void technicalBoundScenarioRunsItsBlocksOnLocalTx() throws Exception {
        var domain = compile("technical services { trace; } intercept scenarios { before: trace; }",
                "phy { technical service trace { implementation: \"com.servpp.service.technical.InvocationTraceService\"; config logger = \"spp.test\"; } }");
        for (String scenario : java.util.List.of("Plain", "Moving", "Reading")) {
            String java = java(domain, scenario);
            assertTrue(scenario + java, java.contains("$sppTechnical.invoke(getName(), GeneratedServiceKind.SCENARIO"));
            assertTrue(scenario + java, java.contains("com.servpp.service.ngr.LocalTx "));
            assertFalse(scenario + java, java.contains("ScenarioTx.run("));
        }
    }

    @Test public void blockWithoutQuantumOpensNoQuantumFrame() throws Exception {
        String java = java(compile(), "Plain");
        assertTrue(java, java.contains("com.servpp.service.ngr.LocalTx "));
        assertFalse(java, java.contains("LocalBlocks.quantum("));
        assertFalse(java, java.contains("LocalBlocks.Quantum "));
        assertFalse(java, java.contains("ScenarioTx.run("));
    }

    /**
     * Was AutomaticTransactionUpdatesTest.quantumCompletesBeforeReadyOrdinaryUpdates: in a batching AT block the
     * generator places the ready quantum update first, then batches the ordinary updates after it.
     */
    @Test public void batchingBlockRunsTheReadyQuantumUpdateBeforeTheBatch() throws Exception {
        String java = java(compile("mode: AT; resource: records; ordinaryUpdates: PARALLEL;", "", null), "Mixed");
        assertTrue(java, java.contains("com.servpp.service.ngr.LocalTx "));
        assertFalse(java, java.contains("ScenarioTx."));
        int quantum = java.indexOf("hold.$body("), batch = java.indexOf("LocalBlocks.parallel(");
        assertTrue(java, quantum >= 0 && batch > quantum);
        assertTrue(java, java.indexOf("save.$body(") > batch && java.indexOf("note.$body(") > batch);
    }
}
