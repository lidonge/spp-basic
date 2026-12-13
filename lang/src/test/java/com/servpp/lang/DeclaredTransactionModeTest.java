package com.servpp.lang;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.SppService;
import java.nio.file.Files;
import org.junit.Test;
import static org.junit.Assert.*;

/** Source fixes business boundaries; APP chooses implementation strategy. */
public class DeclaredTransactionModeTest {
    @Test public void sameBusinessSourceAcceptsDifferentAppStrategies() throws Exception {
        for (String mode : new String[]{"at", "tcc", "saga", "quantum"}) {
            SppDomain domain = compile("atomic update write(Values v); Scenario save(Values v) { transaction { write(v); } }");
            bind(domain, "domain rules; scope { local { " + mode + " resource(store) write; save; } }");
            assertTrue(domain.validateDeclaredTransactionGroups().toString(), domain.validateDeclaredTransactionGroups().isEmpty());
            var save = (SppService) domain.getSppClass("Save");
            String generated = save.getScenarioBodyJava() + save.getTransactionPlanMembers();
            assertTrue(generated, generated.contains("TransactionMode." + mode.toUpperCase(java.util.Locale.ROOT)));
            // Every strategy is generated code (NGR): AT/QUANTUM run on a LocalTx block, SAGA as generated stages
            // committing on their own, TCC (Enterprise, refused by the Community generator) fails clearly at run time.
            assertFalse(generated, generated.contains("ScenarioTx") || generated.contains("ScenarioStages"));
            switch (mode) {
                case "tcc" -> assertTrue(generated, generated.contains("LocalBlocks.enterpriseOnly(com.servpp.service.transaction.TransactionMode.TCC)")
                        && !generated.contains("LocalBlocks.local"));
                case "saga" -> assertTrue(generated, generated.contains("LocalBlocks.staged(com.servpp.service.transaction.TransactionPropagation.REQUIRED")
                        && generated.contains("LocalBlocks.Stage(com.servpp.service.transaction.TransactionMode.SAGA") && !generated.contains("LocalBlocks.local"));
                default -> assertTrue(generated, generated.contains("LocalBlocks.localBlock("));
            }
        }
    }

    @Test public void sagaBlockCommitsOneStagePerResource() throws Exception {
        SppDomain domain = compile("atomic update first(Values v); atomic update second(Values v); atomic update third(Values v); Scenario save(Values v) { transaction { first(v); second(v); third(v); } }");
        bind(domain, "domain rules; scope { local { saga resource(one) first; saga resource(one) second; saga resource(two) third; save; } }");
        assertTrue(domain.validateDeclaredTransactionGroups().toString(), domain.validateDeclaredTransactionGroups().isEmpty());
        String java = ((SppService) domain.getSppClass("Save")).getScenarioBodyJava();
        // first and second share resource one: one stage, one LocalTx; third commits in a stage of its own.
        assertEquals(java, 2, java.split("LocalBlocks.Stage\\(com.servpp.service.transaction.TransactionMode.SAGA", -1).length - 1);
        assertTrue(java, java.contains("first.$body($sppTx0, v)") && java.contains("second.$body($sppTx0, v)") && java.contains("third.$body($sppTx1, v)"));
        assertFalse(java, java.contains("ScenarioTx") || java.contains("ScenarioStages"));
    }

    @Test public void incompatibleAppStrategiesAreRejectedBeforeGeneration() throws Exception {
        SppDomain domain = compile("atomic update first(Values v); atomic update second(Values v); Scenario save(Values v) { transaction { first(v); second(v); } }");
        bind(domain, "domain rules; scope { local { at resource(one) first; quantum resource(two) second; save; } }");
        assertTrue(domain.validateDeclaredTransactionGroups().stream().anyMatch(e -> e.contains("incompatible APP modes")));
    }

    @Test public void emptyBoundariesAreRejected() throws Exception {
        assertFalse(compile("Scenario save(Values v) { transaction { } }").validateDeclaredTransactionGroups().isEmpty());
    }

    @Test public void propagationAndDirectNestingSurviveGeneration() throws Exception {
        SppDomain domain = compile("atomic update write(Values v); Scenario save(Values v) { transaction REQUIRED { write(v); transaction NESTED { write(v); } transaction REQUIRES_NEW { write(v); } } }");
        bind(domain, "domain rules; scope { local { quantum resource(store) write; save; } }");
        assertTrue(domain.validateDeclaredTransactionGroups().toString(), domain.validateDeclaredTransactionGroups().isEmpty());
        var save = (SppService) domain.getSppClass("Save");
        String java = save.getScenarioBodyJava() + save.getTransactionPlanMembers();
        for (String propagation : new String[]{"NESTED", "REQUIRES_NEW"})
            assertTrue(java, java.contains("LocalBlocks.localBlock(com.servpp.service.transaction.TransactionPropagation." + propagation));
        // The REQUIRED block is a LocalTx block of the APP mode; the NESTED one opens a quantum frame of its own.
        assertTrue(java, java.contains("LocalBlocks.localBlock(com.servpp.service.transaction.TransactionMode.QUANTUM"));
        assertTrue(java, java.contains("LocalBlocks.quantum($sppTx1, com.servpp.service.transaction.TransactionPropagation.NESTED"));
        assertFalse(java, java.contains("ScenarioTx"));
    }

    @Test public void independentBoundaryMayUseDifferentAppStrategy() throws Exception {
        SppDomain domain = compile("atomic update first(Values v); atomic update second(Values v); Scenario save(Values v) { transaction { first(v); transaction REQUIRES_NEW { second(v); } } }");
        bind(domain, "domain rules; scope { local { at resource(one) first; quantum resource(two) second; save; } }");
        assertTrue(domain.validateDeclaredTransactionGroups().toString(), domain.validateDeclaredTransactionGroups().isEmpty());
    }

    @Test public void joinedReadOnlyBoundaryInheritsOuterStrategy() throws Exception {
        SppDomain domain = compile("Enum Fault { INVALID } atomic update write(Values v); atomic check valid(Values v) { require(v.amount > 0, Fault.INVALID); } Scenario save(Values v) { transaction { write(v); transaction { valid(v); } } }");
        bind(domain, "domain rules; scope { local { quantum resource(store) write; valid; save; } }");
        assertTrue(domain.validateDeclaredTransactionGroups().toString(), domain.validateDeclaredTransactionGroups().isEmpty());
        String java = ((SppService) domain.getSppClass("Save")).getScenarioBodyJava();
        assertFalse(java, java.contains("TransactionMode.AT"));
        // The checked inner block is emitted inside the LocalTx block and joins it at run time.
        assertFalse(java, java.contains("ScenarioTx"));
        assertTrue(java, java.indexOf("LocalBlocks.localBlock(com.servpp.service.transaction.TransactionMode.QUANTUM") != java.lastIndexOf("LocalBlocks.localBlock(com.servpp.service.transaction.TransactionMode.QUANTUM"));
    }

    @Test public void transactionRejectsSubscenario() throws Exception {
        SppDomain domain = compile("atomic update write(Values v); Scenario child(Values v) { write(v); } Scenario save(Values v) { transaction { child(v); } }");
        bind(domain, "domain rules; scope { local { quantum resource(store) write; child; save; } }");
        assertTrue(domain.validateDeclaredTransactionGroups().stream().anyMatch(e -> e.contains("may contain only atomic services")));
    }

    @Test public void opaqueSerialGroupDescribesItsWritersWithoutEnlistingIndependentBoundary()throws Exception {
        var domain=compile("atomic update first(Values v); atomic update second(Values v); atomic update separate(Values v); Scenario save(Values v) { transaction { serial { first(v); if (v.amount > 0) { second(v); } transaction REQUIRES_NEW { separate(v); } } } }");
        bind(domain,"domain rules; scope { local { at resource(store) first; second; separate; save; } }");
        assertTrue(domain.validateDeclaredTransactionGroups().toString(),domain.validateDeclaredTransactionGroups().isEmpty());
        String generated=((SppService)domain.getSppClass("Save")).getScenarioBodyJava();
        // The writers of the serial group run on the block LocalTx; the REQUIRES_NEW block opens its own.
        assertTrue(generated,generated.contains("first.$body($sppTx0, v)") && generated.contains("second.$body($sppTx0"));
        assertTrue(generated,generated.contains("LocalBlocks.localBlock(com.servpp.service.transaction.TransactionPropagation.REQUIRES_NEW"));
        assertTrue(generated,generated.contains("separate.$body($sppTx1, v)"));
        assertFalse(generated,generated.contains("separate.$body($sppTx0"));
    }

    private void bind(SppDomain domain, String source) throws Exception {
        var file = Files.createTempFile("spp-boundary", ".app");
        try {
            Files.writeString(file, source);
            SppProject project = new SppProject(); project.getSppDomainMap().put("rules", domain);
            new AppCompiler(file.toFile(), project).compile();
        } finally { Files.deleteIfExists(file); }
    }

    private SppDomain compile(String source) throws Exception {
        var file = Files.createTempFile("spp-boundary", ".spp");
        try {
            Files.writeString(file, "domain rules; Role Values { quantum decimal amount; } " + source);
            SppProject project = new SppProject(); new SppCompiler(file.toFile(), project).compile();
            return project.getSppDomainMap().get("rules");
        } finally { Files.deleteIfExists(file); }
    }
}
