package com.servpp.lang;

import com.servpp.lang.models.*;
import java.nio.file.*;
import com.servpp.lang.models.app.TechnicalServices;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Was AutomaticTransactionUpdatesTest.delegatedQuantumKeepsItsProviderModeAndPriority (a hand-written plan on the old
 * engine): in a batching AT block, an update bound to a provider's quantum update ({@code bind pay to provider.pay}) is
 * a ready quantum entry. The generator places it before the batched ordinary updates and calls it inside the block's
 * quantum frame, which tracks the provider's positions (NGR LocalTx; no generic engine).
 */
public class LocalTxDelegateBatchEmitTest {
    private void parse(SppProject project, String source, String suffix) throws Exception {
        Path file = Files.createTempFile("localtx-delegate", suffix);
        try {
            Files.writeString(file, source);
            if (suffix.equals(".spp")) new SppCompiler(file.toFile(), project).compile();
            else new AppCompiler(file.toFile(), project).compile();
        } finally { Files.deleteIfExists(file); }
    }

    private SppProject project() throws Exception {
        var project = new SppProject();
        parse(project, "domain provider; Entity Till { String code; quantum decimal funds; } Entity Pot { String code; quantum decimal funds; } "
                + "Contract Slip { decimal amount; } quantum update pay(Slip slip, Till till, Pot pot) { till.funds -> pot.funds : slip.amount; }", ".spp");
        parse(project, "domain client; Role Source short source { String code; decimal funds; } Role Sink short sink { String code; decimal funds; } "
                + "Contract Order { decimal amount; } atomic update pay(Order, Source, Sink); atomic update stamp(Source); atomic update note(Sink); "
                + "Scenario settle(Order, Source, Sink) { transaction { stamp(source); pay(order, source, sink) bounds { source.funds: [null, null]; }; note(sink); } }", ".spp");
        project.getSppDomainMap().values().forEach(SppDomain::dealEntityToRoleMaps);
        parse(project, "domain provider; tables entities { table TILLS(Till) { primarykey(Till.code); } table POTS(Pot) { primarykey(Pot.code); } } "
                + "scope { local { quantum resource(funds, Till.funds, Pot.funds) pay; } } quantumStore ledger { attribute Till.funds; attribute Pot.funds; }", ".app");
        parse(project, "domain client; application clientapp { environment develop { deploy client; deploy provider; transactions { mode: AT; resource: records; ordinaryUpdates: PARALLEL; } } } "
                + "tables roles { table SOURCES(Source) { primarykey(Source.code); } table SINKS(Sink) { primarykey(Sink.code); } } "
                + "bind pay to provider.pay { participant 0 facts(amount); participant 1 facts(code) identity(code); participant 2 facts(code) identity(code); } "
                + "scope { local { persist source update keys (code) stamp; persist sink update keys (code) note; } }", ".app");
        return project;
    }

    @Test public void delegateAndProviderEachRequireQuantumOptInAndKeepTheSameBlock() throws Exception {
        for (boolean allow : new boolean[]{false, true}) {
            var project = project();
            for (String name : java.util.List.of("provider", "client")) {
                String match = name.equals("provider") ? "services" : "pay";
                parse(project, "domain " + name + "; technical services { trace; } intercept " + match + " { before: trace; }", ".app");
                parse(project, "domain " + name + "; phy { technical service trace { implementation: \"example.Observer\"; } }", ".phy");
            }
            DomainDeploymentValidator.validate(project);
            for (String name : java.util.List.of("provider", "client")) {
                var domain = project.getDomain(name);
                var errors = ScopedValue.where(TechnicalServices.ALLOW_QUANTUM_INTERCEPT, allow).call(domain::validateAppDeclarations);
                String message = errors.toString();
                if (!allow) {
                    assertTrue(message, message.contains("[SPP_QUANTUM_INTERCEPT] " + name + ".pay matched intercept "
                            + (name.equals("provider") ? "services" : "pay")));
                    assertTrue(message, message.contains("--allow-quantum-intercept"));
                } else {
                    assertFalse(message, message.contains("SPP_QUANTUM_INTERCEPT"));
                    var pay = (SppService)domain.getSppClass("Pay");
                    assertTrue(pay.getTechnicalAtomicBodyEntry().contains("$sppWrite($sppTx"));
                    assertTrue(pay.getTechnicalFrameMembers().contains("arguments, evidence, true"));
                }
            }
            if (allow) {
                var body = ((SppService)project.getDomain("client").getSppClass("Settle")).getScenarioBodyJava();
                assertTrue(body, body.contains("pay.$body(") && body.contains(".call(pay, "));
            }
        }
    }

    @Test public void delegatedQuantumUpdateRunsBeforeTheBatchInsideTheQuantumFrame() throws Exception {
        var project = project();
        var errors = new java.util.ArrayList<>(DomainDeploymentValidator.validate(project));
        var client = project.getDomain("client");
        errors.addAll(client.validateAppDeclarations());
        assertTrue(errors.toString(), errors.stream().noneMatch(e -> e.contains("[SPP_")));
        String java = ((SppService) client.getSppClass("Settle")).getScenarioBodyJava();
        assertFalse(java, java.contains("ScenarioTx"));
        assertTrue(java, java.contains("com.servpp.service.ngr.LocalTx "));
        assertTrue(java, java.contains("com.servpp.service.ngr.LocalBlocks.quantum("));
        int pay = java.indexOf("pay.$body("), batch = java.indexOf("LocalBlocks.parallel(");
        assertTrue(java, pay >= 0 && batch > pay);
        // The provider update is booked through the frame's call (its positions, under the call-site bounds).
        assertTrue(java, java.lastIndexOf(".call(pay, ", pay) >= 0);
        assertTrue(java, java.indexOf("stamp.$body(") > batch && java.indexOf("note.$body(") > batch);
    }
}
