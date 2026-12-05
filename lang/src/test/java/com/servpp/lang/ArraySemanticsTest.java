package com.servpp.lang;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import java.nio.file.Files;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ArraySemanticsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String MODEL = """
            domain arrays;
            Role Item {
                int key;
                quantum BigDecimal(24,0) amount;
                retire when amount == 0;
            }
            Role Group { Item[] items ordered by key unique; Item[] ignored; int ordinary; }
            """;

    @Test public void rejectsWhileAndUnboundedForInQuantumUpdate() throws Exception {
        for (String statement : List.of("while (true) { break; }", "for (;;) { break; }"))
            rejects("quantum update work(Group group) { " + statement + " }", "QUANTUM_UNBOUNDED_LOOP");
    }

    @Test public void rejectsBothMutationSpellingsDuringIterationIncludingFilteredAndReverseSources() throws Exception {
        for (String source : List.of("group.items", "-group.items", "group.items[key >= 0]")) {
            for (String mutation : List.of("group.items += item;", "group.items -= item;",
                    "group.items = group.items + item;", "group.items = group.items - item;")) {
                rejects("quantum update work(Group group) { for (Item item : " + source + ") { " + mutation + " } }",
                        "ARRAY_MODIFIED_DURING_ITERATION");
            }
        }
    }

    @Test public void allowsAnotherArrayToBeChangedDuringIteration() throws Exception {
        var errors = compile(MODEL + """
                quantum update work(Group group) {
                    for (Item item : -group.items) {
                        if (item.amount == 0) { continue; }
                        group.ignored += item;
                    }
                }
                """, "").validateBusinessCalculations();
        assertTrue(errors.toString(), errors.isEmpty());
    }

    @Test public void rejectsANonQuantumTransferSource() throws Exception {
        rejects("quantum update work(Group group, Item item) { group.ordinary -> item.amount : 1; }",
                "scalar quantum parameter attribute");
    }

    @Test public void rejectsInvalidArrayModifiersAndRetireConditions() throws Exception {
        rejects("Role Wrong { Item[] bad ordered by missing; }", "scalar non-quantum key");
        rejects("Role Wrong { Item item unique; }", "one-dimensional field");
        rejects("Role Wrong { int count; retire when count; }", "condition must be boolean");
    }

    @Test public void appStoresBothScheduleFormsAndDeduplicatesTriggers() throws Exception {
        var domain = compile(MODEL + """
                atomic calculate first(Group group) { group.ordinary = 1; }
                atomic calculate second(Group group) { group.ordinary += 1; }
                atomic calculate background(Group group) { group.ordinary += 1; }
                """, "schedule second after first, first; schedule background continuous;");
        var errors = domain.validateBusinessCalculations();
        assertTrue(errors.toString(), errors.isEmpty());
        var declarations = domain.getRuleBlock().getSchedules();
        assertEquals(List.of("first", "first"), declarations.getFirst().triggers());
        assertTrue(declarations.getLast().continuous());
        var first = (com.servpp.lang.models.SppService) domain.getSppClass("First");
        assertEquals(1, first.getScheduleMethods().lines().filter(line -> line.contains("ScheduledServices.invoke")).count());
    }

    @Test public void pushGroupChecksStructurePlacementAndQuantumControl() throws Exception {
        String source = MODEL + """
                quantum update record(Group group, Item item) { group.items += item; }
                quantum update round(Group group, Item item) {
                    for (Item member : group.items) {
                        BigDecimal remaining = member.amount;
                        if (remaining == 0) { continue; }
                    }
                }
                quantum update balances(Item item, Item destination) { item.amount -> destination.amount : 1; }
                """;
        String incomplete = "push group Book services record; schedule round after record;";
        var diagnostics = new java.util.ArrayList<com.servpp.lang.lint.RepairDiagnostic>();
        try (var observer = com.servpp.lang.lint.CompilerDiagnostics.observe(diagnostics::add)) {
            var warningsOnly = compile(source, incomplete).validateBusinessCalculations();
            assertTrue(warningsOnly.toString(), warningsOnly.isEmpty());
        }
        var expected = List.of("PUSH_GROUP_QUANTUM_CONTROL", "PUSH_GROUP_STRUCTURE_HOME", "PUSH_GROUP_SCHEDULE_HOME");
        for (String code : expected) {
            assertTrue(diagnostics.toString(), diagnostics.stream().anyMatch(d -> d.code().equals(code) && d.severity().equals("warning")));
        }
        var errors = compile(source, incomplete + " check pushdown strict;").validateBusinessCalculations();
        for (String code : expected) assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains(code)));
        assertTrue(errors.toString(), errors.stream().noneMatch(e -> e.contains("balances")));

        var complete = compile(source, "push group Book services record, round encoding protobuf; "
                + "schedule round after record; check pushdown strict;");
        var completeErrors = complete.validateBusinessCalculations();
        assertTrue(completeErrors.toString(), completeErrors.isEmpty());
        assertEquals("protobuf", complete.getRuleBlock().getPushGroups().getFirst().encoding());
    }

    private void rejects(String source, String message) throws Exception {
        var errors = compile(MODEL + source, "").validateBusinessCalculations();
        assertTrue(errors.toString(), errors.stream().anyMatch(error -> error.contains(message)));
    }

    private SppDomain compile(String source, String app) throws Exception {
        var folder = temporary.newFolder().toPath();
        var spp = Files.writeString(folder.resolve("arrays.spp"), source);
        var project = new SppProject();
        new SppCompiler(spp.toFile(), project).compile();
        if (!app.isEmpty()) {
            var file = Files.writeString(folder.resolve("arrays.app"), "domain arrays; " + app);
            new AppCompiler(file.toFile(), project).compile();
        }
        return project.getSppDomainMap().get("arrays");
    }
}
