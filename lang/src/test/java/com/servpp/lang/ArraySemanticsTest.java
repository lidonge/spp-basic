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
                quantum decimal(24,0) amount;
                retire when amount == 0;
            }
            Role Group { Item[] items ordered by key unique; Item[] ignored; int ordinary; }
            """;

    private static final String RESIDENT_MODEL = MODEL + """
            Role Reserve { String id; quantum decimal(24,0) amount; }
            quantum update round(Group group, Reserve reserve) {
                if (reserve.amount == 0) { group.ordinary += 1; }
            }
            """;

    private static final String RESIDENT_SCHEDULE = """
            application arraysApp { deploy arrays; }
            quantumStore localValues { attribute Reserve.amount; }
            primary { Group.ordinary; Reserve.id; }
            schedule round(group, reserve) after record;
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
                        decimal remaining = member.amount;
                        if (remaining == 0) { continue; }
                    }
                }
                quantum update balances(Item item, Item destination) { item.amount -> destination.amount : 1; }
                """;
        String incomplete = "push group Book services record; schedule round after record;";
        var diagnostics = new java.util.ArrayList<com.servpp.lang.lint.RepairDiagnostic>();
        try (var observer = com.servpp.lang.lint.CompilerDiagnostics.observe(diagnostics::add)) {
            // Completeness (S-1205-4) is an error without strict; placement advice stays a warning.
            var nonStrict = compile(source, incomplete).validateBusinessCalculations();
            for (String code : List.of("PUSH_GROUP_STRUCTURE_HOME", "PUSH_GROUP_SCHEDULE_HOME"))
                assertTrue(nonStrict.toString(), nonStrict.stream().anyMatch(e -> e.contains(code)
                        && e.contains("APP `push group Book`") && e.contains("under PHY")));
            assertTrue(nonStrict.toString(), nonStrict.stream().noneMatch(e -> e.contains("PUSH_GROUP_QUANTUM_CONTROL")));
        }
        var expected = List.of("PUSH_GROUP_QUANTUM_CONTROL", "PUSH_GROUP_STRUCTURE_HOME", "PUSH_GROUP_SCHEDULE_HOME");
        assertTrue(diagnostics.toString(), diagnostics.stream().anyMatch(d -> d.code().equals("PUSH_GROUP_QUANTUM_CONTROL")
                && d.severity().equals("warning")));
        var errors = compile(source, incomplete + " check pushdown strict;").validateBusinessCalculations();
        for (String code : expected) assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains(code)));
        assertTrue(errors.toString(), errors.stream().noneMatch(e -> e.contains("balances")));

        var complete = compile(source, "push group Book services record, round encoding protobuf; "
                + "schedule round after record; check pushdown strict;");
        var completeErrors = complete.validateBusinessCalculations();
        assertTrue(completeErrors.toString(), completeErrors.isEmpty());
        assertEquals("protobuf", complete.getRuleBlock().getPushGroups().getFirst().encoding());
    }

    @Test public void explicitSchedulePrefersTheNamedTriggerParticipant() throws Exception {
        var domain = compile(MODEL + """
                quantum update record(Group group, Group extra) { group.ordinary = 1; }
                quantum update round(Group group) { group.ordinary = 2; }
                """, "push group Book services record, round; schedule round(group) after record;");
        var errors = domain.validateBusinessCalculations();
        assertTrue(errors.toString(), errors.isEmpty());
        var record = (com.servpp.lang.models.SppService) domain.getSppClass("Record");
        assertTrue(record.getScheduleMethods().contains("new Object[]{arguments[0]}"));
    }

    @Test public void explicitScheduleResolvesResidentGroupValues() throws Exception {
        var domain = compile(MODEL + """
                Role MarketConfig short config { int increment; }
                Role Reserve { String id; quantum decimal(24,0) amount; }
                quantum update record(Group group) { group.ordinary = 1; }
                quantum update round(Group group, MarketConfig config, Reserve reserve) {
                    group.ordinary += config.increment;
                    if (reserve.amount == 0) { group.ordinary += 1; }
                }
                """, """
                application arraysApp { deploy arrays; }
                push group Book services record, round;
                quantumStore localValues { attribute Reserve.amount; }
                primary { Group.ordinary; Reserve.id; }
                group value Book MarketConfig on Group.ordinary;
                group value Book Reserve on Group.ordinary;
                schedule round(config, reserve, group) after record;
                """);
        var errors = domain.validateBusinessCalculations();
        assertTrue(errors.toString(), errors.isEmpty());
        var record = (com.servpp.lang.models.SppService) domain.getSppClass("Record");
        assertTrue(record.getScheduleMethods().contains("MarketConfig.class, ((Group) arguments[0]).getOrdinary()"));
        assertTrue(record.getScheduleMethods().contains("Reserve.class, ((Group) arguments[0]).getOrdinary()"));
        assertFalse(record.getScheduleMethods().contains(".class, null)"));
    }

    /** O-1221: the implicit resident form is gone; push and non-push report the same error and the same APP line. */
    @Test public void residentParticipantWithoutGroupValueIsAnErrorInBothModes() throws Exception {
        String model = RESIDENT_MODEL + "quantum update record(Group group) { group.ordinary = 1; }";
        var pushed = compile(model, RESIDENT_SCHEDULE + "push group Book services record, round;").validateBusinessCalculations();
        assertEquals(List.of("[RESIDENT_SOURCE_MISSING] Schedule round after record cannot bind participant reserve (Reserve); "
                + "Reserve has a primary key and a quantum field, so it is a resident instance in push group Book and needs an "
                + "explicit source. Add to APP: `group value Book Reserve on Group.ordinary;`. "
                + "Run spp-basic explain RESIDENT_SOURCE_MISSING."), pushed);
        var local = compile(model, RESIDENT_SCHEDULE).validateBusinessCalculations();
        assertEquals(local.toString(), 1, local.size());
        assertTrue(local.toString(), local.getFirst().startsWith("[RESIDENT_SOURCE_MISSING] Schedule round after record "
                + "cannot bind participant reserve (Reserve); Reserve has a primary key and a quantum field"));
        assertTrue(local.toString(), local.getFirst().contains("Add to APP: `group value <Group> Reserve on Group.ordinary;`"));
        assertTrue(com.servpp.lang.lint.DiagnosticPages.explain("RESIDENT_SOURCE_MISSING").isPresent());

        for (String app : List.of("push group Book services record, round; group value Book Reserve on Group.ordinary;",
                "group value Local Reserve on Group.ordinary;")) {
            var domain = compile(model, RESIDENT_SCHEDULE + app);
            var errors = domain.validateBusinessCalculations();
            assertTrue(errors.toString(), errors.isEmpty());
            var methods = ((com.servpp.lang.models.SppService) domain.getSppClass("Record")).getScheduleMethods();
            assertTrue(methods, methods.contains("Reserve.class, ((Group) arguments[0]).getOrdinary()"));
            assertFalse(methods, methods.contains(".class, null)"));
        }
    }

    /** The removed implicit branch ran before the output-only check: such a participant is an error, never new Reserve(). */
    @Test public void outputOnlyResidentParticipantIsRejectedNotCreated() throws Exception {
        String model = MODEL + """
                Role Reserve { String id; quantum decimal(24,0) amount; }
                quantum update record(Group group) { group.ordinary = 1; }
                atomic calculate round(Group group, Reserve reserve) { reserve.id = "fresh"; }
                """;
        for (String app : List.of(RESIDENT_SCHEDULE + "push group Book services record, round;", RESIDENT_SCHEDULE)) {
            var domain = compile(model, app);
            var errors = domain.validateBusinessCalculations();
            assertEquals(errors.toString(), 1, errors.size());
            assertTrue(errors.toString(), errors.getFirst().startsWith("[RESIDENT_SOURCE_MISSING] Schedule round after record"));
            var record = (com.servpp.lang.models.SppService) domain.getSppClass("Record");
            assertFalse(record.getScheduleMethods().contains("new Reserve()"));
        }
    }

    /** A-579: the hint fills Owner.key only for exactly one candidate owner; it lists several and says when there is none. */
    @Test public void missingResidentSourceHintNeverChoosesAmongOwners() throws Exception {
        String model = RESIDENT_MODEL + """
                Role Holder { String code; }
                quantum update record(Group group, Holder holder) { group.ordinary = 1; }
                quantum update lone(Item item) { int seen = item.key; }
                quantum update spare(Reserve reserve) { decimal amount = reserve.amount; }
                """;
        String app = RESIDENT_SCHEDULE.replace("primary { Group.ordinary; Reserve.id; }",
                "primary { Group.ordinary; Reserve.id; Holder.code; }");
        var several = compile(model, app).validateBusinessCalculations();
        assertEquals(several.toString(), 1, several.size());
        assertTrue(several.toString(), several.getFirst().contains("Add to APP: `group value <Group> Reserve on <Owner>.<key>;`. "
                + "Candidate owners: Group.ordinary, Holder.code; choose the one the business means."));
        var none = compile(model, app.replace("schedule round(group, reserve) after record;", "schedule spare(reserve) after lone;")
                + "push group Book services lone, spare;").validateBusinessCalculations();
        assertEquals(none.toString(), 1, none.size());
        assertTrue(none.toString(), none.getFirst().contains("Add to APP: `group value Book Reserve on <Owner>.<key>;`. "
                + "The trigger service has no parameter that can own it"));
    }

    /** F1: when the push group already has the line but its owner is not a trigger parameter, say "change the owner". */
    @Test public void existingGroupValueWithForeignOwnerHintsChangeOwner() throws Exception {
        String model = RESIDENT_MODEL + "Role Holder { String code; }\n"
                + "quantum update record(Group group) { group.ordinary = 1; }";
        String app = RESIDENT_SCHEDULE.replace("primary { Group.ordinary; Reserve.id; }",
                "primary { Group.ordinary; Reserve.id; Holder.code; }")
                + "push group Book services record, round;\ngroup value Book Reserve on Holder.code;";
        var errors = compile(model, app).validateBusinessCalculations();
        assertEquals(errors.toString(), 1, errors.size());
        String message = errors.getFirst();
        assertTrue(message, message.startsWith("[RESIDENT_SOURCE_MISSING] Schedule round after record cannot bind participant reserve (Reserve); "
                + "push group Book already has `group value Book Reserve on Holder.code;`"));
        assertTrue(message, message.contains("Change the owner of the existing line to one of: Group.ordinary; do not add a second line."));
        assertFalse(message, message.contains("Add to APP"));
    }

    @Test public void pushedScheduleCannotUseAGroupValueDeclaredOnlyLocally() throws Exception {
        String model = RESIDENT_MODEL + "quantum update record(Group group) { group.ordinary = 1; }";
        String app = RESIDENT_SCHEDULE + """
                group value Local Reserve on Group.ordinary;
                push group Book services record, round;
                """;
        var errors = compile(model, app).validateBusinessCalculations();
        assertEquals(List.of("Schedule round after record cannot bind participant reserve (Reserve) in push group Book; "
                + "found group value in local groups [Local]"), errors);

        var domain = compile(model, app + "group value Book Reserve on Group.ordinary;");
        var valid = domain.validateBusinessCalculations();
        assertTrue(valid.toString(), valid.isEmpty());
        var record = (com.servpp.lang.models.SppService) domain.getSppClass("Record");
        assertTrue(record.getScheduleMethods().contains("\"Book\", "));
        assertTrue(record.getScheduleMethods().contains("Reserve.class, ((Group) arguments[0]).getOrdinary()"));
    }

    @Test public void localScheduleRejectsTwoGroupValuesForTheSameType() throws Exception {
        var errors = compile(RESIDENT_MODEL + "quantum update record(Group group) { group.ordinary = 1; }",
                RESIDENT_SCHEDULE + """
                group value First Reserve on Group.ordinary;
                group value Second Reserve on Group.ordinary;
                """).validateBusinessCalculations();
        assertEquals(List.of("Schedule round after record cannot bind participant reserve (Reserve); "
                + "ambiguous local group value bindings: First on group.ordinary and Second on group.ordinary"), errors);
    }

    @Test public void localScheduleRejectsTwoTriggerOwnersForOneGroupValue() throws Exception {
        var errors = compile(RESIDENT_MODEL + "quantum update record(Group group, Group other) { group.ordinary = 1; }",
                RESIDENT_SCHEDULE + "group value Local Reserve on Group.ordinary;").validateBusinessCalculations();
        assertEquals(List.of("Schedule round after record cannot bind participant reserve (Reserve); "
                + "ambiguous local group value bindings: Local on group.ordinary and Local on other.ordinary"), errors);
    }

    @Test public void scheduleFromPushedTriggerToLocalTargetReportsInvalidPlacement() throws Exception {
        var domain = compile(MODEL + """
                Role Reserve { String id; quantum decimal(24,0) amount; }
                quantum update record(Group group) { group.ordinary = 1; }
                quantum update round(Reserve reserve) { decimal amount = reserve.amount; }
                """, RESIDENT_SCHEDULE.replace("round(group, reserve)", "round(reserve)")
                + "group value Local Reserve on Group.ordinary; push group Book services record;");
        var errors = domain.validateBusinessCalculations();
        assertEquals(errors.toString(), 1, errors.size());
        assertTrue(errors.toString(), errors.getFirst().contains("[PUSH_GROUP_SCHEDULE_HOME]"));
        assertTrue(errors.toString(), errors.getFirst().contains("scheduled service round and trigger record must execute together"));
        var record = (com.servpp.lang.models.SppService) domain.getSppClass("Record");
        assertTrue(record.getScheduleMethods().contains("\"Local\", "));
        assertTrue(record.getScheduleMethods().contains("Reserve.class, ((Group) arguments[0]).getOrdinary()"));
    }

    @Test public void explicitScheduleCreatesAndPublishesAnOutputOnlyParticipant() throws Exception {
        var domain = compile(MODEL + """
                Role Report short report { int count; }
                atomic calculate record(Group group) { group.ordinary = 1; }
                atomic calculate round(Group group, Report report) {
                    if (group.ordinary == 1) { report.count = 1; }
                    else { report.count = 2; }
                    report.count += 1;
                }
                """, "schedule round(group, report) after record;");
        var errors = domain.validateBusinessCalculations();
        assertTrue(errors.toString(), errors.isEmpty());
        var record = (com.servpp.lang.models.SppService) domain.getSppClass("Record");
        assertTrue(record.getScheduleMethods().contains("new Report()"));
        assertTrue(record.getScheduleMethods().contains("\"report\", $sppSchedule1)"));
    }

    @Test public void explicitScheduleRejectsAReadBeforeDefiniteInitialization() throws Exception {
        var errors = compile(MODEL + """
                Role Report short report { int count; }
                atomic calculate record(Group group, Report extra) { group.ordinary = 1; }
                atomic calculate round(Group group, Report report) {
                    if (group.ordinary == 1) { report.count = 1; }
                    report.count += 1;
                }
                """, "schedule round(group, report) after record;").validateBusinessCalculations();
        assertTrue(errors.toString(), errors.stream().anyMatch(error -> error.contains("participant report")
                && error.contains("same type and short name") && error.contains("local group value")
                && error.contains("output-only participant")));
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
