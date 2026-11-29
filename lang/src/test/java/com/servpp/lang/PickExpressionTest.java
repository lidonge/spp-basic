package com.servpp.lang;

import com.servpp.lang.lint.DiagnosticPages;
import com.servpp.lang.models.DomainDeploymentValidator;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import java.io.File;
import java.nio.file.Files;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/** The pick expression: a participant collection parameter yields the one element carrying given key values. */
public class PickExpressionTest {
    private static final String TYPES = """
            domain picks;
            Entity Slot { String owner; String kind; int rank; boolean open; quantum BigDecimal(15,0) pieces; }
            Contract Line { String kind; BigDecimal(15,0) units; }
            Contract Slip { String giver; String taker; Line[] lines; Slot[] held; }
            """;
    private static final String APP = """
            domain picks;
            tables entities { table SLOTS(Slot) { primarykey(Slot.owner, Slot.kind); } }
            quantumStore ledger { attribute Slot.pieces; }
            %s
            """;

    private SppProject project(String services, String quantumService) throws Exception {
        return project(services, quantumService, "");
    }

    private SppProject project(String services, String quantumService, String repositories) throws Exception {
        File dir = Files.createTempDirectory("pick-test").toFile();
        var spp = new File(dir, "picks.spp"); Files.writeString(spp.toPath(), TYPES + services);
        var app = new File(dir, "picks.app"); Files.writeString(app.toPath(), APP.formatted(services.contains("quantum update move")
                ? "scope { local { " + repositories + " quantum resource(pieces, Slot.pieces) " + quantumService + "; } }" : ""));
        var project = new SppProject();
        new SppCompiler(spp, project).compile();
        project.getSppDomainMap().values().forEach(SppDomain::dealEntityToRoleMaps);
        new AppCompiler(app, project).compile();
        return project;
    }

    private List<String> errors(String services) throws Exception {
        var domain = project(services, "move").getSppDomainMap().get("picks");
        var all = new java.util.ArrayList<>(domain.getAppParseErrors());
        all.addAll(domain.validateBusinessCalculations());
        return all;
    }

    private static String move(String body) {
        return "quantum update move(Slip slip, Slot[] slots) { for (Line line : slip.lines) { " + body + " } }";
    }

    private void rejected(String code, String services) throws Exception {
        var errors = errors(services);
        assertTrue(errors.toString(), errors.stream().anyMatch(error -> error.contains("[" + code + "]")));
        assertTrue(DiagnosticPages.explain(code).isPresent());
    }

    @Test public void aPickedPairIsATransferEndpointAndTheLoopFormStillCompiles() throws Exception {
        var errors = errors(move("""
                Slot source = pick slots by owner = slip.giver and kind = line.kind;
                Slot target = pick slots by owner = slip.taker and kind = line.kind;
                source.pieces -> target.pieces : line.units;"""));
        assertEquals(errors.toString(), 0, errors.size());
    }

    @Test public void pickWordsStayUsableAsNames() throws Exception {
        var errors = errors(move("""
                Slot first = pick first slots by owner = slip.giver and kind = line.kind;
                Slot last = pick last slots by owner = slip.giver and kind = line.kind;
                Slot by = pick slots by owner = slip.taker and kind = line.kind;
                first.pieces -> by.pieces : line.units;
                last.pieces -> by.pieces : 0;"""));
        assertEquals(errors.toString(), 0, errors.size());
    }

    @Test public void pickWorksInCalculateAndCheck() throws Exception {
        var errors = errors("""
                Enum Fault { NO_SLOT }
                atomic calculate mark(Slip slip, Slot[] slots) {
                    for (Line line : slip.lines) {
                        Slot held = pick last slots by owner = slip.giver and kind = line.kind;
                        held.rank = held.rank + 1;
                    }
                }
                atomic check hasSlot(Slip slip, Slot[] slots) {
                    Slot found = pick first slots by owner = slip.giver and rank = 1 and open = true;
                    require(found != null, Fault.NO_SLOT);
                }""");
        assertEquals(errors.toString(), 0, errors.size());
    }

    @Test public void aNonCollectionOrMismatchedTypeIsRejected() throws Exception {
        rejected("PICK_COLLECTION", move("Slot s = pick slip by kind = line.kind;"));
        rejected("PICK_COLLECTION", move("Slot s = pick slip.giver by kind = line.kind;"));
        rejected("PICK_COLLECTION", move("Line s = pick slots by kind = line.kind;"));
        rejected("PICK_COLLECTION", move("Missing s = pick slots by kind = line.kind;"));
    }

    @Test public void keysMustBeDistinctScalarFactsOfTheElementWithComparableValues() throws Exception {
        rejected("PICK_KEY", move("Slot s = pick slots by absent = line.kind;"));
        rejected("PICK_KEY", move("Slot s = pick slots by kind = line.kind and kind = line.kind;"));
        rejected("PICK_KEY", move("Slot s = pick slots by pieces = line.units;"));
        rejected("PICK_KEY", move("Slot s = pick slots by rank = line.kind;"));
        rejected("PICK_KEY", move("Slot s = pick slots by kind = null;"));
    }

    @Test public void aPickedElementCannotBeReassigned() throws Exception {
        rejected("PICK_REASSIGNED", move("""
                Slot s = pick slots by owner = slip.giver and kind = line.kind;
                Slot t = pick slots by owner = slip.taker and kind = line.kind;
                s = t;"""));
    }

    @Test public void aPickFromAFactCollectionIsNotATransferEndpoint() throws Exception {
        rejected("SPP_QUANTUM_LOOP_ENDPOINT", move("""
                Slot s = pick slip.held by kind = line.kind;
                Slot t = pick slots by owner = slip.taker and kind = line.kind;
                s.pieces -> t.pieces : line.units;"""));
    }

    @Test public void aPickedEndpointMustKeyEveryFieldOfThePosition() throws Exception {
        String keyed = "Slot s = pick slots by owner = slip.giver and kind = line.kind;"
                + " Slot t = pick slots by owner = slip.taker and kind = line.kind; s.pieces -> t.pieces : line.units;";
        var ok = DomainDeploymentValidator.validate(project(move(keyed), "move"));
        assertTrue(ok.toString(), ok.stream().noneMatch(error -> error.contains("PICK_KEY_INCOMPLETE")));
        var errors = DomainDeploymentValidator.validate(project(move(keyed.replace(" and kind = line.kind;", ";")), "move"));
        assertTrue(errors.toString(), errors.stream().anyMatch(error -> error.contains("[PICK_KEY_INCOMPLETE]") && error.contains("kind")));
        assertTrue(DiagnosticPages.explain("PICK_KEY_INCOMPLETE").isPresent());
    }

    private static final String HYDRATED = """
            atomic query findHeld(Slot key, Slot[] held);
            quantum update move(Slip slip, Slot[] slots) {
                for (Line line : slip.lines) {
                    Slot source = pick slots by kind = line.kind;
                    Slot target = pick slots by kind = line.kind;
                    source.pieces -> target.pieces : line.units;
                }
            }
            Scenario serial run(Slip slip, Slot probe, Slot[] slots) {
                transaction { findHeld(probe, slots); move(slip, slots); }
            }""";

    @Test public void keysFixedByTheHydratingQueryNeedNotBeRepeated() throws Exception {
        // findHeld is keyed by the scalar probe's owner, so every element of slots has that owner.
        var fixed = DomainDeploymentValidator.validate(project(HYDRATED, "move", "repository(argument(0, Slot.owner), held) findHeld;"));
        assertTrue(fixed.toString(), fixed.stream().noneMatch(error -> error.contains("PICK_KEY_INCOMPLETE")));
    }

    @Test public void keysNotFixedByHydrationStillMustBeGiven() throws Exception {
        // Keyed by kind instead: owner still varies, so the pick by kind does not identify a position.
        var errors = DomainDeploymentValidator.validate(project(HYDRATED, "move", "repository(argument(0, Slot.kind), held) findHeld;"));
        assertTrue(errors.toString(), errors.stream().anyMatch(error -> error.contains("[PICK_KEY_INCOMPLETE]")
                && error.contains("owner") && error.contains("omit")));
        // No scenario shows how the collection is found: the explicit keys are required.
        var unknown = DomainDeploymentValidator.validate(project(HYDRATED.replace("transaction { findHeld(probe, slots); move(slip, slots); }",
                "transaction { move(slip, slots); }"), "move", "repository(argument(0, Slot.owner), held) findHeld;"));
        assertTrue(unknown.toString(), unknown.stream().anyMatch(error -> error.contains("[PICK_KEY_INCOMPLETE]")));
    }

    @Test public void runtimeCodesAreExplained() {
        for (String code : List.of("PICK_MATCH_MISSING", "PICK_MATCH_AMBIGUOUS", "QUANTUM_MATCH_MISSING", "QUANTUM_MATCH_AMBIGUOUS"))
            assertTrue(code, DiagnosticPages.explain(code).isPresent());
    }
}
