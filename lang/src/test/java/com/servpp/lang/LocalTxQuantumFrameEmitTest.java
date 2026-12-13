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
    private static SppDomain compile() throws Exception {
        var project = new SppProject();
        var source = Files.createTempFile("localtx-frame", ".spp");
        var app = Files.createTempFile("localtx-frame", ".app");
        try {
            Files.writeString(source, "domain demo; Role Account { String code; quantum decimal available; quantum decimal reserved; decimal amount; } "
                    + "atomic update save(Account account); "
                    + "quantum update hold(Account account) { account.available -> account.reserved : account.amount; } "
                    + "Scenario plain(Account account) { transaction { save(account); } } "
                    + "Scenario moving(Account account) { transaction { hold(account); } }");
            new SppCompiler(source.toFile(), project).compile();
            project.getSppDomainMap().values().forEach(SppDomain::dealEntityToRoleMaps);
            Files.writeString(app, "domain demo; application demoapp { environment develop { deploy demo; transactions { mode: LOCAL; resource: records; } } } tables roles { table ACCOUNTS(Account) { primarykey(Account.code); } } "
                    + "quantumStore ledgerStore { attribute Account.available; attribute Account.reserved; } "
                    + "scope { local { persist account update keys (code) save; quantum resource(ledger, Account.available, Account.reserved) hold; } }");
            new AppCompiler(app.toFile(), project).compile();
            DomainDeploymentValidator.validate(project);
            var domain = project.getDomain("demo");
            domain.validateAppDeclarations();
            assertTrue(domain.getAppParseErrors().toString(), domain.getAppParseErrors().isEmpty());
            return domain;
        } finally { Files.deleteIfExists(source); Files.deleteIfExists(app); }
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

    @Test public void blockWithoutQuantumOpensNoQuantumFrame() throws Exception {
        String java = java(compile(), "Plain");
        assertTrue(java, java.contains("com.servpp.service.ngr.LocalTx "));
        assertFalse(java, java.contains("LocalBlocks.quantum("));
        assertFalse(java, java.contains("LocalBlocks.Quantum "));
        assertFalse(java, java.contains("ScenarioTx.run("));
    }
}
