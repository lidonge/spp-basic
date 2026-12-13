package com.servpp.lang;

import com.servpp.lang.models.*;
import java.nio.file.*;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Automatic parallel updates group only unannotated contiguous update runs; checks, calculations and explicit groups are
 * boundaries. A run is one generated {@code LocalBlocks.parallel} batch of the block's LocalTx (NGR LocalTx b2).
 */
public class ParallelUpdateGroupingTest {
    private static final String WARNING = "SPP_PARALLEL_UPDATES_INTERLEAVED";
    private SppDomain parse(String body, String configuration) throws Exception {
        var project = new SppProject();
        var source = Files.createTempFile("update-grouping", ".spp");
        var app = Files.createTempFile("update-grouping", ".app");
        try {
            Files.writeString(source, "domain demo; Enum Fault { BAD } Role First { int amount; } Role Second { int amount; } "
                    + "Role Third { int amount; } Role Fourth { int amount; } "
                    + "atomic check valid(First) { require(first.amount > 0, Fault.BAD); } "
                    + "atomic calculate derive(Second) { second.amount += 1; } "
                    + "Scenario save(First, Second, Third, Fourth) { " + body + " }");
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

    private static final String BATCH = "com.servpp.service.ngr.LocalBlocks.parallel(";
    private static int batches(String java) { int count = 0; for (int at = java.indexOf(BATCH); at >= 0; at = java.indexOf(BATCH, at + 1)) count++; return count; }
    /** The code after the batch that holds {@code member} (its closing {@code }));}). */
    private static String afterBatch(String java, String member) { return java.substring(java.indexOf("}));", at(java, member))); }
    private static void localTx(String java) {
        assertTrue(java, java.contains("com.servpp.service.ngr.LocalTx "));
        assertFalse(java, java.contains("ScenarioTx."));
    }

    @Test public void checkAndCalculationBetweenUpdatesSplitTheRunAndWarn() throws Exception {
        var domain = parse("transaction { updateFirst; valid; updateSecond; derive; updateThird; updateFourth; }", "ordinaryUpdates: PARALLEL;");
        String java = java(domain);
        localTx(java);
        assertEquals(java, 1, batches(java));
        ordered(java, "updateFirst.$body(", "valid.valid(", "updateSecond.$body(", "derive.derive(",
                BATCH, "updateThird.$body(", "updateFourth.$body(");
        var warnings = interleaved(domain);
        assertEquals(warnings.toString(), 2, warnings.size());
        assertTrue(warnings.toString(), warnings.stream().anyMatch(w -> w.contains("check valid between updates updateFirst and updateSecond")));
        assertTrue(warnings.toString(), warnings.stream().anyMatch(w -> w.contains("calculate derive between updates updateSecond and updateThird")));
    }
    @Test public void checksAndCalculationsOutsideTheRunKeepItParallelWithoutWarning() throws Exception {
        var domain = parse("transaction { valid; updateFirst; updateSecond; derive; }", "ordinaryUpdates: PARALLEL;");
        String java = java(domain);
        localTx(java);
        assertEquals(java, 1, batches(java));
        ordered(java, "valid.valid(", BATCH, "updateFirst.$body(", "updateSecond.$body(", "derive.derive(");
        assertTrue(interleaved(domain).isEmpty());
    }
    @Test public void serialPolicyDoesNotWarn() throws Exception {
        var domain = parse("transaction { updateFirst; valid; updateSecond; }", "");
        String java = java(domain);
        localTx(java);
        assertEquals(java, 0, batches(java));
        assertTrue(interleaved(domain).isEmpty());
    }
    @Test public void explicitSerialGroupIsNeverParallelisedAndBoundsTheAutomaticRun() throws Exception {
        var domain = parse("transaction { updateFirst; updateSecond; serial { updateThird; updateFourth; } }", "ordinaryUpdates: PARALLEL;");
        String java = java(domain);
        localTx(java);
        assertEquals(java, 1, batches(java));
        ordered(java, BATCH, "updateFirst.$body(", "updateSecond.$body(");
        String group = afterBatch(java, "updateSecond.$body(");
        ordered(group, "updateThird.$body(", "updateFourth.$body(");
        assertTrue(interleaved(domain).isEmpty());
    }
    @Test public void explicitParallelGroupRunsConcurrentlyWithoutTheAppRequest() throws Exception {
        String java = java(parse("parallel { updateFirst; updateSecond; }", ""));
        ordered(java, "ParallelGroup.concurrently(", "updateFirst.updateFirst(", "updateSecond.updateSecond(");
        assertFalse(java.contains("ScenarioTx.run("));
    }
    @Test public void explicitParallelGroupIsNotAcceptedInsideATransaction() {
        assertThrows(Exception.class, () -> parse("transaction { parallel { updateFirst; updateSecond; } }", "ordinaryUpdates: PARALLEL;"));
    }
    /**
     * Was AutomaticTransactionUpdatesTest.conditionalBodyEnlistsConcurrentWritesInItsLocalBoundary, which ran a parallel
     * batch inside a conditional body by hand on the old engine. The generator never produces that shape: an if-body
     * is a serial block, so its updates run one by one, each on the enclosing block's own LocalTx (they commit or roll
     * back with the block). Batches inside a block are pinned by LocalTxBlockSchedulingTest.
     */
    @Test public void conditionalBodyUpdatesRunOnTheBlockLocalTx() throws Exception {
        String java = java(parse("transaction { if (first.amount > 0) { updateFirst; updateSecond; } }", "ordinaryUpdates: PARALLEL;"));
        localTx(java);
        assertEquals(java, 0, batches(java));
        ordered(java, "com.servpp.ngr.LocalTx $sppTx0".replace("com.servpp.ngr", "com.servpp.service.ngr"), "if (",
                "updateFirst.$body($sppTx0", "updateSecond.$body($sppTx0", "$sppTx0.commit();");
    }

    @Test public void mixedExplicitGroupAutomaticRunAndCheckBarrier() throws Exception {
        var domain = parse("transaction { updateFirst; updateSecond; serial { updateThird; } valid; updateFourth; }", "ordinaryUpdates: PARALLEL;");
        String java = java(domain);
        localTx(java);
        assertEquals(java, 1, batches(java));
        ordered(java, BATCH, "updateFirst.$body(", "updateSecond.$body(", "updateThird.$body(", "valid.valid(", "updateFourth.$body(");
        assertTrue(interleaved(domain).isEmpty());
    }
}
