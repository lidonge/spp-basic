package com.servpp.lang.emit.native_;

import com.servpp.lang.AppCompiler;
import com.servpp.lang.SppCompiler;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.SppService;
import java.nio.file.Files;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * ngr-staged-mixed: a block of XA updates and a quantum update (an XA deployment) is generated as stages, quantum
 * first, then one XA stage with every XA update (mixed blocks hold prepared updates only, grouped by mode). At run time
 * the XA stage runs on the LocalTx the staged block shares for LOCAL / XA, committed last; its updates on more than
 * one data source are rejected at generation as an XA block's are (A-452, SPP_XA_MULTI_DATASOURCE).
 */
public class XaStagedMixedTest {
    private static String backend(String name, String resource, String url) {
        return "backend " + name + " { adapter localJdbc; at " + resource + "; config datasourceUrl = \"" + url
                + "\"; config driverClassName = \"org.h2.Driver\"; } ";
    }

    private static SppDomain domain(String backends) throws Exception {
        var project = new SppProject();
        var source = Files.createTempFile("spp-xa-staged", ".spp");
        var app = Files.createTempFile("spp-xa-staged", ".app");
        try {
            Files.writeString(source, "domain rules; Role Values { quantum decimal amount; } atomic update first(Values v); "
                    + "atomic update second(Values v); quantum update change(Values v) { v.amount += 1; } "
                    + "Scenario save(Values v) { transaction { first(v); second(v); change(v); } }");
            new SppCompiler(source.toFile(), project).compile();
            project.getSppDomainMap().values().forEach(SppDomain::dealEntityToRoleMaps);
            Files.writeString(app, "domain rules; transactions { default at resource one; } scope { local { at resource(one) first; "
                    + "at resource(two) second; quantum resource(ledger, Values.amount) change; save; } } phy { " + backends + "}");
            new AppCompiler(app.toFile(), project).compile();
        } finally { Files.deleteIfExists(source); Files.deleteIfExists(app); }
        SppDomain domain = project.getDomain("rules");
        // An environment deploying the domain with "transactions { mode: XA; }" (what the deployment validator applies).
        for (String name : new String[]{"First", "Second", "Change", "Save"})
            ((SppService) domain.getSppClass(name)).setDeploymentTransactionMode("XA");
        assertTrue(domain.validateDeclaredTransactionGroups().toString(), domain.validateDeclaredTransactionGroups().isEmpty());
        return domain;
    }

    private static String generate(SppDomain domain) {
        return ((SppService) domain.getSppClass("Save")).getScenarioBodyJava();
    }

    @Test public void xaAndQuantumOnOneDataSourceAreStaged() throws Exception {
        String java = generate(domain(backend("b1", "one", "jdbc:h2:mem:one") + backend("b2", "two", "jdbc:h2:mem:one")));
        assertTrue(java, java.contains("com.servpp.service.ngr.LocalBlocks.staged("));
        assertTrue(java, java.indexOf("TransactionMode.QUANTUM") < java.indexOf("TransactionMode.XA"));
    }

    @Test public void xaUpdatesOfAStagedBlockOnTwoDataSourcesAreRejected() throws Exception {
        var domain = domain(backend("b1", "one", "jdbc:h2:mem:one") + backend("b2", "two", "jdbc:h2:mem:two"));
        var failure = assertThrows(IllegalStateException.class, () -> generate(domain));
        assertTrue(failure.getMessage(), failure.getMessage().startsWith("SPP_XA_MULTI_DATASOURCE: save declares a XA block"));
        assertTrue(failure.getMessage(), failure.getMessage().contains("one") && failure.getMessage().contains("two"));
    }
}
