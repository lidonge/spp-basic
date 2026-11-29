package com.servpp.lang;

import com.servpp.lang.models.*;
import java.nio.file.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Compile-only: a bound on a call bound to a provider quantum update names the provider's quantum attribute. */
public class ProviderQuantumBoundTest {
    private void parse(SppProject project, String source, String suffix) throws Exception {
        Path file = Files.createTempFile("provider-quantum-bound", suffix);
        try {
            Files.writeString(file, source);
            if (suffix.equals(".spp")) new SppCompiler(file.toFile(), project).compile();
            else new AppCompiler(file.toFile(), project).compile();
        } finally { Files.deleteIfExists(file); }
    }

    private java.util.List<String> errors(String bounds) throws Exception {
        var project = new SppProject();
        parse(project, "domain provider; Entity Till { String code; quantum decimal funds; } Entity Pot { String code; quantum decimal funds; } "
                + "Contract Slip { decimal amount; } quantum update pay(Slip slip, Till till, Pot pot) { till.funds -> pot.funds : slip.amount; }", ".spp");
        parse(project, "domain client; Role Source short source { String code; decimal funds; } Role Sink short sink { String code; decimal funds; } "
                + "Contract Order { decimal amount; } atomic update pay(Order, Source, Sink); "
                + "Scenario serial settle(Order, Source, Sink) { transaction { pay" + bounds + "; } }", ".spp");
        parse(project, "domain provider; tables entities { table TILLS(Till) { primarykey(Till.code); } table POTS(Pot) { primarykey(Pot.code); } } "
                + "scope { local { quantum resource(funds, Till.funds, Pot.funds) pay; } } quantumStore ledger { attribute Till.funds; attribute Pot.funds; }", ".app");
        parse(project, "domain client; bind pay to provider.pay { participant 0 facts(amount); participant 1 facts(code) identity(code); participant 2 facts(code) identity(code); } scope { local {} }", ".app");
        var all = new java.util.ArrayList<>(DomainDeploymentValidator.validate(project)); all.addAll(project.getDomain("client").validateAppDeclarations()); return all;
    }

    @Test public void aBoundNamesTheProviderQuantumAttributeOfAPlainRoleField() throws Exception {
        var missing = errors("");
        assertTrue(missing.toString(), missing.stream().anyMatch(e -> e.contains("[SPP_QUANTUM_BOUND_REQUIRED]") && e.contains("source.funds")));
        var bounded = errors(" bounds { source.funds: [null, null]; }");
        assertTrue(bounded.toString(), bounded.stream().noneMatch(e -> e.contains("SPP_QUANTUM_BOUND_REQUIRED") || e.contains("interval must target")));
    }
}
