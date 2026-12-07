package com.servpp.lang;

import com.servpp.lang.models.*;
import java.nio.file.*;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/** Automatic parallel updates group only unannotated contiguous update runs; checks, calculations and explicit groups are boundaries. */
public class ParallelUpdateGroupingTest {
    private static final String WARNING = "SPP_PARALLEL_UPDATES_INTERLEAVED";
    private SppDomain parse(String body, String configuration) throws Exception {
        var project = new SppProject();
        var source = Files.createTempFile("update-grouping", ".spp");
        var app = Files.createTempFile("update-grouping", ".app");
        try {
            Files.writeString(source, "domain demo; Enum Fault { BAD } Role First { int amount; } Role Second { int amount; } "
                    + "Role Third { int amount; } Role Fourth { int amount; } "
                    + "atomic check valid(First) { require(First.amount > 0, Fault.BAD); } "
                    + "atomic calculate derive(Second) { Second.amount += 1; } "
                    + "Scenario serial save(First, Second, Third, Fourth) { " + body + " }");
            new SppCompiler(source.toFile(), project).compile();
            project.getSppDomainMap().values().forEach(SppDomain::dealEntityToRoleMaps);
            Files.writeString(app, "domain demo; transactions { mode: LOCAL; resource: records; " + configuration + " }");
            new AppCompiler(app.toFile(), project).compile();
            DomainDeploymentValidator.validate(project);
            var domain = project.getDomain("demo");
            domain.validateAppDeclarations();
            assertTrue(domain.getAppParseErrors().toString(), domain.getAppParseErrors().isEmpty());
            return domain;
        } finally { Files.deleteIfExists(source); Files.deleteIfExists(app); }
    }
    private static String java(SppDomain domain) { return ((SppService) domain.getSppClass("Save")).getScenarioBodyJava(); }
    private static List<String> interleaved(SppDomain domain) {
        return domain.unusedParticipantWarnings().stream().filter(warning -> warning.contains(WARNING)).toList();
    }
    private static int at(String java, String text) {
        int index = java.indexOf(text); assertTrue(text + " missing in\n" + java, index >= 0); return index;
    }
    private static void ordered(String java, String... texts) {
        int previous = -1;
        for (String text : texts) {
            int index = java.indexOf(text, previous + 1);
            assertTrue(text + " not after previous in\n" + java, index > previous);
            previous = index;
        }
    }

    @Test public void checkAndCalculationBetweenUpdatesSplitTheRunAndWarn() throws Exception {
        var domain = parse("transaction { updateFirst; valid; updateSecond; derive; updateThird; updateFourth; }", "ordinaryUpdates: PARALLEL;");
        String java = java(domain);
        assertEquals(java, 1, java.split("executeParallel", -1).length - 1);
        ordered(java, "return updateFirst;", "valid.valid(", "return updateSecond;", "derive.derive(",
                "executeParallel(", "return updateThird;", "return updateFourth;");
        var warnings = interleaved(domain);
        assertEquals(warnings.toString(), 2, warnings.size());
        assertTrue(warnings.toString(), warnings.stream().anyMatch(w -> w.contains("check valid between updates updateFirst and updateSecond")));
        assertTrue(warnings.toString(), warnings.stream().anyMatch(w -> w.contains("calculate derive between updates updateSecond and updateThird")));
    }
    @Test public void checksAndCalculationsOutsideTheRunKeepItParallelWithoutWarning() throws Exception {
        var domain = parse("transaction { valid; updateFirst; updateSecond; derive; }", "ordinaryUpdates: PARALLEL;");
        ordered(java(domain), "valid.valid(", "executeParallel(", "return updateFirst;", "return updateSecond;", "derive.derive(");
        assertTrue(interleaved(domain).isEmpty());
    }
    @Test public void serialPolicyDoesNotWarn() throws Exception {
        var domain = parse("transaction { updateFirst; valid; updateSecond; }", "");
        assertFalse(java(domain).contains("executeParallel"));
        assertTrue(interleaved(domain).isEmpty());
    }
    @Test public void explicitSerialGroupIsNeverParallelisedAndBoundsTheAutomaticRun() throws Exception {
        var domain = parse("transaction { updateFirst; updateSecond; serial { updateThird; updateFourth; } }", "ordinaryUpdates: PARALLEL;");
        String java = java(domain);
        assertFalse(java, java.contains("executeParallel"));
        String group = java.substring(at(java, "return updateSecond;"));
        ordered(group, "public Service getService() { return null; }", "SourceTransactionUpdates.execute(",
                "return updateThird;", "SourceTransactionUpdates.execute(", "return updateFourth;");
        assertTrue(interleaved(domain).isEmpty());
    }
    @Test public void explicitParallelGroupRunsConcurrentlyWithoutTheAppRequest() throws Exception {
        String java = java(parse("parallel { updateFirst; updateSecond; }", ""));
        ordered(java, "new IParallelExecuteGroup()", "return updateFirst;", "return updateSecond;");
        assertFalse(java.contains("parallelOrdinaryUpdates()"));
    }
    @Test public void explicitParallelGroupIsNotAcceptedInsideATransaction() {
        assertThrows(Exception.class, () -> parse("transaction { parallel { updateFirst; updateSecond; } }", "ordinaryUpdates: PARALLEL;"));
    }
    @Test public void mixedExplicitGroupAutomaticRunAndCheckBarrier() throws Exception {
        var domain = parse("transaction { updateFirst; updateSecond; serial { updateThird; } valid; updateFourth; }", "ordinaryUpdates: PARALLEL;");
        String java = java(domain);
        assertEquals(java, 1, java.split("executeParallel", -1).length - 1);
        ordered(java, "executeParallel(", "return updateFirst;", "return updateSecond;",
                "SourceTransactionUpdates.execute(", "return updateThird;", "valid.valid(", "return updateFourth;");
        assertTrue(interleaved(domain).isEmpty());
    }
}
