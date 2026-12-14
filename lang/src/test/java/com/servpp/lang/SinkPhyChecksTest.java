package com.servpp.lang;

import com.servpp.lang.models.SinkPhyChecks;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import java.nio.file.Files;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** S-1205-4: platform sinks (pushdown, push group, hosted.*) do not support a central quantum store or TCC. */
public class SinkPhyChecksTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String MODEL = """
            domain sinks;
            Role Item { int key; quantum decimal(24,0) amount; }
            Role Group { Item[] items ordered by key unique; int ordinary; }
            quantum update record(Group group, Item item) { group.items += item; }
            quantum update withdraw(Group group, Item item) { group.items -= item; }
            atomic calculate measure(Group group) { group.ordinary = 1; }
            """;
    private static final String GROUP = "push group Book services record, withdraw; quantumStore values { attribute Item.amount; } ";
    private static final String JDBC = "phy { quantumStore values { adapter jdbcQuantum; } }";
    private static final String QSERVICE = "phy { quantumStore values { adapter quantumService; } }";

    @Test public void acceptsSinksOnLocalStoreAndQService() throws Exception {
        var local = compile(GROUP + JDBC);
        local.getRuleBlock().selectDeployment("develop", "LOCAL", null, null);
        assertEquals(List.of(), SinkPhyChecks.validate(local));

        var hosted = compile(GROUP + "pushdown measure to pool; hosted.reports.chunkRing = true; " + QSERVICE);
        hosted.getRuleBlock().selectDeployment("prod", "SAGA", "UNIFIED_SERVICE", "values");
        assertEquals(List.of(), SinkPhyChecks.validate(hosted));

        var undeployed = compile(GROUP + JDBC);
        assertEquals(List.of(), SinkPhyChecks.validate(undeployed));
    }

    @Test public void acceptsCentralStoreOrTccWithoutSinks() throws Exception {
        var central = compile("quantumStore values { attribute Item.amount; } " + JDBC);
        central.getRuleBlock().selectDeployment("prod", "SAGA", "UNIFIED_STORE", "values");
        assertEquals(List.of(), SinkPhyChecks.validate(central));
        var tcc = compile("quantumStore values { attribute Item.amount; } phy { quantumStore values { adapter tccObjectStore; } }");
        assertEquals(List.of(), SinkPhyChecks.validate(tcc));
    }

    @Test public void rejectsPushGroupUnderCentralStore() throws Exception {
        var domain = compile(GROUP + JDBC);
        domain.getRuleBlock().selectDeployment("prod", "SAGA", "UNIFIED_STORE", "values");
        var errors = SinkPhyChecks.validate(domain);
        assertEquals(errors.toString(), 1, errors.size());
        assertTrue(errors.toString(), errors.getFirst().contains("[" + SinkPhyChecks.UNSUPPORTED + "]")
                && errors.getFirst().contains("APP `push group Book`")
                && errors.getFirst().contains("quantum system UNIFIED_STORE (central quantum store) of environment prod")
                && errors.getFirst().contains("sinks.app:1:"));
        assertTrue(com.servpp.lang.lint.DiagnosticPages.explain(SinkPhyChecks.UNSUPPORTED).isPresent());
    }

    @Test public void rejectsEverySinkKeyUnderTccQuantumSystem() throws Exception {
        var domain = compile(GROUP + "pushdown measure to pool; hosted.reports.chunkRing = true; " + JDBC);
        domain.getRuleBlock().selectDeployment("prod", "SAGA", "TCC", "values");
        var errors = SinkPhyChecks.validate(domain);
        assertEquals(errors.toString(), 3, errors.size());
        for (String key : List.of("APP `pushdown measure to pool`", "APP `push group Book`", "APP `hosted.reports.chunkRing`"))
            assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains(key) && e.contains("quantum system TCC")));
    }

    @Test public void rejectsTccTransactionModeAndTccStoreAdapter() throws Exception {
        var mode = compile(GROUP + JDBC);
        mode.getRuleBlock().selectDeployment("prod", "TCC", null, null);
        var modeErrors = SinkPhyChecks.validate(mode);
        assertTrue(modeErrors.toString(), modeErrors.size() == 1 && modeErrors.getFirst().contains("transaction mode TCC"));

        var store = compile(GROUP + "phy { quantumStore values { adapter tccObjectStore; } }");
        var storeErrors = SinkPhyChecks.validate(store);
        assertTrue(storeErrors.toString(), storeErrors.size() == 1 && storeErrors.getFirst().contains("APP `push group Book`")
                && storeErrors.getFirst().contains("quantumStore values (adapter tccObjectStore, TCC settlement)"));
    }

    @Test public void phyDescriptionNamesEnvironmentModeAndStore() throws Exception {
        var domain = compile(GROUP + JDBC);
        domain.getRuleBlock().selectDeployment("develop", "LOCAL", null, null);
        assertEquals("environment develop, transaction mode LOCAL, quantumStore values (adapter jdbcQuantum)",
                SinkPhyChecks.describePhy(domain));
    }

    private SppDomain compile(String app) throws Exception {
        var folder = temporary.newFolder().toPath();
        var spp = Files.writeString(folder.resolve("sinks.spp"), MODEL);
        var project = new SppProject();
        new SppCompiler(spp.toFile(), project).compile();
        var file = Files.writeString(folder.resolve("sinks.app"), "domain sinks; " + app);
        new AppCompiler(file.toFile(), project).compile();
        return project.getSppDomainMap().get("sinks");
    }
}
