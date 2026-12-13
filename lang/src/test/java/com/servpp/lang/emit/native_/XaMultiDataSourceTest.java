package com.servpp.lang.emit.native_;

import com.servpp.lang.AppCompiler;
import com.servpp.lang.SppCompiler;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.SppService;
import java.nio.file.Files;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * A-452: the Community build runs AT / XA blocks as one local transaction (no two-phase commit), so a block whose
 * updates PHY places on more than one data source is rejected at generation (SPP_XA_MULTI_DATASOURCE); a block on one
 * data source keeps generating the LocalTx form.
 */
public class XaMultiDataSourceTest {
    private static String backend(String name, String mode, String resource, String url) {
        return "backend " + name + " { adapter localJdbc; " + mode + " " + resource + "; config datasourceUrl = \"" + url
                + "\"; config driverClassName = \"org.h2.Driver\"; } ";
    }

    /** A domain with updates first (resource one) and second (resource two) called from scenario save, PHY as given. */
    private static SppDomain domain(String backends) throws Exception {
        SppDomain domain = compile("atomic update first(Values v); atomic update second(Values v); Scenario save(Values v) { transaction { first(v); second(v); } }");
        var file = Files.createTempFile("spp-xa-multids", ".app");
        try {
            Files.writeString(file, "domain rules; scope { local { at resource(one) first; at resource(two) second; save; } } phy { " + backends + "}");
            SppProject project = new SppProject(); project.getSppDomainMap().put("rules", domain);
            new AppCompiler(file.toFile(), project).compile();
        } finally { Files.deleteIfExists(file); }
        assertTrue(domain.validateDeclaredTransactionGroups().toString(), domain.validateDeclaredTransactionGroups().isEmpty());
        return domain;
    }

    private static String generate(SppDomain domain) {
        var save = (SppService) domain.getSppClass("Save");
        return save.getScenarioBodyJava() + save.getTransactionPlanMembers();
    }

    private static List<SppService> updates(SppDomain domain) {
        return List.of((SppService) domain.getSppClass("First"), (SppService) domain.getSppClass("Second"));
    }

    private static final String TWO = backend("b1", "at", "one", "jdbc:h2:mem:one") + backend("b2", "at", "two", "jdbc:h2:mem:two");
    private static final String ONE = backend("b1", "at", "one", "jdbc:h2:mem:one") + backend("b2", "at", "two", "jdbc:h2:mem:one");

    private static void assertRejection(String message, String mode) {
        assertTrue(message, message.startsWith("SPP_XA_MULTI_DATASOURCE: save declares a " + mode + " block"));
        assertTrue(message, message.contains("one") && message.contains("two"));
        assertTrue(message, message.contains("Enterprise transaction coordinator (Seata/DTM)") && message.contains("single data source"));
    }

    @Test public void atBlockOnTwoDataSourcesIsRejectedAtGeneration() throws Exception {
        var failure = assertThrows(IllegalStateException.class, () -> generate(domain(TWO)));
        assertRejection(failure.getMessage(), "AT");
    }

    @Test public void xaBlockOnTwoDataSourcesIsRejected() throws Exception {
        var domain = domain(TWO);
        var failure = assertThrows(IllegalStateException.class,
                () -> TxEmit.requireSingleDataSource((SppService) domain.getSppClass("Save"), updates(domain), "XA"));
        assertRejection(failure.getMessage(), "XA");
    }

    @Test public void xaBlockOnOneDataSourceStillRunsAsALocalTransaction() throws Exception {
        var domain = domain(ONE);
        TxEmit.requireSingleDataSource((SppService) domain.getSppClass("Save"), updates(domain), "XA");
        String java = generate(domain);
        assertTrue(java, java.contains("first.$body($sppTx0, v)"));
        assertTrue(java, java.contains("second.$body($sppTx0.alongside(second, \"AT\"), v)"));
    }

    @Test public void atBlockOnOneConnectionIsNotRejected() throws Exception {
        // two backends, one connection (same URL, driver and user): one data source
        assertTrue(generate(domain(ONE)).contains("LocalBlocks.localBlock("));
    }

    @Test public void resourcesPhyDoesNotResolveAreLeftToTheCall() throws Exception {
        var domain = domain(backend("b1", "at", "one", "jdbc:h2:mem:one") + backend("b2", "at", "elsewhere", "jdbc:h2:mem:two"));
        TxEmit.requireSingleDataSource((SppService) domain.getSppClass("Save"), updates(domain), "XA");
        assertTrue(generate(domain).contains("alongside(second, \"AT\")"));
    }

    @Test public void quantumBlocksAreNotChecked() throws Exception {
        var domain = domain(TWO);
        TxEmit.requireSingleDataSource((SppService) domain.getSppClass("Save"), updates(domain), "QUANTUM");
    }

    private static SppDomain compile(String source) throws Exception {
        var file = Files.createTempFile("spp-xa-multids", ".spp");
        try {
            Files.writeString(file, "domain rules; Role Values { decimal amount; } " + source);
            SppProject project = new SppProject(); new SppCompiler(file.toFile(), project).compile();
            return project.getSppDomainMap().get("rules");
        } finally { Files.deleteIfExists(file); }
    }
}
