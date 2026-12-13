package com.servpp.lang;

import com.servpp.lang.models.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * par-in-tx-visibility: members of a {@code parallel} group read through their own connections, so they could not see
 * the uncommitted writes of an open transaction. That situation cannot be written: a transaction block never contains a
 * parallel group (grammar for a direct member, "transaction does not support parallel subgroups" through serial/if),
 * and the generated code commits each transaction block before the next statement. These tests pin both halves.
 */
public class ParallelReadVisibilityTest {
    private static SppDomain compile(String body) throws Exception {
        var project = new SppProject();
        var source = Files.createTempFile("par-vis", ".spp");
        var app = Files.createTempFile("par-vis", ".app");
        try {
            Files.writeString(source, "domain demo; Role First { int amount; } Role Second { int amount; } Role Third { int amount; } "
                    + "Contract Req { int x; } Scenario save(Req, First, Second, Third) { " + body + " }");
            new SppCompiler(source.toFile(), project).compile();
            project.getSppDomainMap().values().forEach(SppDomain::dealEntityToRoleMaps);
            Files.writeString(app, "domain demo; transactions { mode: LOCAL; resource: records; }");
            new AppCompiler(app.toFile(), project).compile();
            DomainDeploymentValidator.validate(project);
            return project.getDomain("demo");
        } finally { Files.deleteIfExists(source); Files.deleteIfExists(app); }
    }
    private static List<String> errors(SppDomain domain) {
        var errors = new java.util.ArrayList<>(domain.validateAppDeclarations());
        errors.addAll(domain.getAppParseErrors());
        return errors;
    }
    private static final String ERROR = "transaction does not support parallel subgroups";

    @Test public void parallelDirectlyInATransactionDoesNotParse() {
        assertThrows(IOException.class, () -> compile("transaction { updateFirst; parallel { findSecond; findThird; } }"));
    }
    @Test public void parallelInASerialGroupOfATransactionIsAnError() throws Exception {
        var errors = errors(compile("transaction { updateFirst; serial { parallel { findSecond; findThird; } } }"));
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains(ERROR)));
    }
    @Test public void parallelInAConditionalOfATransactionIsAnError() throws Exception {
        var errors = errors(compile("transaction { updateFirst; if (true) { parallel { findSecond; findThird; } } }"));
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains(ERROR)));
    }
    @Test public void parallelReadsBeforeATransactionAreUntouched() throws Exception {
        var domain = compile("parallel { findSecond; findThird; } transaction { updateFirst; }");
        assertTrue(errors(domain).toString(), errors(domain).isEmpty());
        String java = ((SppService) domain.getSppClass("Save")).getScenarioBodyJava();
        assertTrue(java, java.indexOf("ParallelGroup.concurrently(") < java.indexOf("$sppTx0.commit()"));
    }
    @Test public void parallelReadsAfterATransactionRunAfterItsCommit() throws Exception {
        var domain = compile("transaction { updateFirst; } parallel { findSecond; findThird; }");
        assertTrue(errors(domain).toString(), errors(domain).isEmpty());
        String java = ((SppService) domain.getSppClass("Save")).getScenarioBodyJava();
        int commit = java.indexOf("$sppTx0.commit()"), group = java.indexOf("ParallelGroup.concurrently(");
        assertTrue(java, commit > 0 && group > commit);
    }
}
