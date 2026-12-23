package com.servpp.lang;

import com.servpp.lang.models.*;
import java.nio.file.*;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Inside a filter xs[ ... ] a bare name is a field of the element, and a path of single-valued participant fields may
 * follow it (slot.start, slot.room.code). A path through an array, a path whose first name is also a local variable or
 * a participant, a calendar or text property at the end of a path, and an assignment to a path stay compile errors.
 */
public class FilterPathTest {
    private static final String TYPES = """
            domain filters;
            Role Room short room { String code; int seats; }
            Role Slot short slot { int day; int start; int end; Room room; Room[] rooms; Date on; String name; DateTime at; }
            Role Lesson short lesson { String code; int day; Slot slot; Slot[] slots; decimal(12,2) hours; DateTime dep; }
            Role Plan short plan { Lesson[] lessons; Slot[] slots; int n; boolean ok; decimal(12,2) total; String code; DateTime cutoff; Date day; }
            """;

    private static List<String> compile(String signature, String body) {
        try {
            Path file = Files.createTempFile("spp-filter-path", ".spp");
            Files.writeString(file, TYPES + "atomic calculate " + signature + " { " + body + " }\n");
            SppProject project = new SppProject();
            new SppCompiler(file.toFile(), project).compile();
            SppDomain domain = project.getSppDomainMap().get("filters");
            domain.dealEntityToRoleMaps();
            var errors = new java.util.ArrayList<String>(DomainDeploymentValidator.validate(project));
            errors.addAll(domain.validateAppDeclarations());
            errors.removeIf(e -> e.contains("APP quantum store"));
            return errors;
        } catch (Exception | Error failure) {
            return List.of(String.valueOf(failure.getMessage()));
        }
    }

    private static void accepts(String body) { assertEquals(body, List.of(), compile("c(Plan, Lesson)", body)); }

    private static void rejects(String body, String... fragments) { rejectsIn("c(Plan, Lesson)", body, fragments); }

    private static void rejectsIn(String signature, String body, String... fragments) {
        var errors = compile(signature, body);
        assertTrue(body + " -> " + errors, errors.stream().anyMatch(e -> java.util.Arrays.stream(fragments).allMatch(e::contains)));
    }

    @Test public void singleValuedPathsCompile() {
        accepts("plan.n = plan.lessons[slot.start >= lesson.slot.end].length;");
        accepts("plan.ok = plan.lessons[slot.start >= lesson.slot.end && slot.day == lesson.slot.day].exists;");
        accepts("plan.n = plan.lessons[slot.room.code == \"R1\"].length;");
        accepts("plan.n = plan.lessons[slot.room.seats > 10 && day == 1].length;");
        accepts("plan.ok = plan.lessons[slot == null].exists;");
        accepts("plan.ok = plan.lessons[slot.room != null && slot.room.seats > 0].exists;");
    }

    @Test public void pathsWorkOnEveryChainTerminal() {
        accepts("plan.ok = plan.lessons[slot.day == 1].empty;");
        accepts("plan.total = plan.lessons[slot.day == 1].hours.sum;");
        accepts("plan.total = plan.lessons[slot.day == 1].hours.max;");
        accepts("plan.code = plan.lessons[slot.day == 1].first.code;");
        accepts("plan.code = plan.lessons[slot.day == 1].last.code;");
        accepts("Lesson l = plan.lessons[slot.start == 9].first; if (l != null) { plan.n = l.day; }");
    }

    @Test public void aPathThroughAnArrayIsRefusedAndNamesTheArray() {
        rejects("plan.n = plan.lessons[slot.rooms.code == \"R1\"].length;", "slot.rooms.code", "rooms", "array");
        rejects("plan.n = plan.lessons[slots.start > 0].length;", "slots.start", "slots", "array");
    }

    /** Collection properties and nested filters on a path through an array or on an array field stay errors. */
    @Test public void collectionFormsOnAPathAreRefused() {
        rejects("plan.n = plan.lessons[slot.rooms.length > 0].length;", "slot.rooms");
        rejects("plan.n = plan.lessons[slot.rooms[code == \"R1\"].exists].length;", "rooms");
        rejects("plan.n = plan.lessons[slots.length > 0].length;", "slots");
        rejects("plan.n = plan.lessons[slot.rooms.exists].length;", "slot.rooms");
    }

    @Test public void anAssignmentToAPathIsRefused() {
        rejects("plan.n = plan.lessons[slot.start = 1].length;", "write ==");
        rejects("slot.start = 1;", "slot");
    }

    @Test public void aFirstNameThatIsAlsoALocalOrAParticipantIsAnError() {
        rejects("Slot slot = lesson.slot; plan.n = plan.lessons[slot.day == 1].length;",
                "both a field of the element and a local variable");
        rejectsIn("c(Plan, Slot)", "plan.n = plan.lessons[slot.day == 1].length;", "slot", "participant");
        // the bare-name rule is unchanged
        rejects("int day = 1; plan.n = plan.lessons[day == 1].length;", "both a field of the element and a local variable");
    }

    @Test public void aPropertyAtTheEndOfAPathIsRefused() {
        rejects("plan.n = plan.lessons[slot.on.year == 2026].length;", "slot.on.year", "filter");
        rejects("plan.n = plan.lessons[slot.name.length > 2].length;", "slot.name.length", "filter");
        rejects("plan.n = plan.lessons[slot.room.code.lower == \"r1\"].length;", "slot.room.code.lower", "filter");
    }

    @Test public void undefinedPathsStayUndefined() {
        rejects("plan.n = plan.lessons[slot.nope == 1].length;", "slot.nope");
        rejects("plan.n = plan.lessons[slot.room.nope == 1].length;", "slot.room.nope");
    }

    /**
     * Nested filters: a name binds to the innermost element that has the field (current order of the filter scopes),
     * then to the outer element; a path follows the same rule. An inner filter over an array field of the outer element
     * is not supported today and stays an error.
     */
    @Test public void nestedFiltersBindInnerElementFirst() {
        accepts("plan.n = plan.lessons[plan.slots[start > slot.start].exists].length;");
        accepts("plan.n = plan.lessons[plan.slots[room.seats > slot.room.seats].exists].length;");
        accepts("plan.n = plan.lessons[plan.slots[day == 1].exists].length;");
        rejects("plan.n = plan.lessons[slots[day == 1].exists].length;", "one-dimensional array");
    }

    /** A DateTime compares on the element and at the end of a path; a property after it is refused (compare a range). */
    @Test public void aDateTimeComparesButHasNoPropertyInAFilter() {
        accepts("plan.n = plan.lessons[dep >= plan.cutoff].length;");
        accepts("plan.n = plan.lessons[slot.at >= plan.cutoff && slot.at < plan.cutoff + 1 hours].length;");
        accepts("plan.n = plan.lessons[dep >= DateTime(plan.day) && dep < DateTime(plan.day) + 1 days].length;");
        rejects("plan.n = plan.lessons[dep.date == plan.day].length;", "date");
        rejects("plan.n = plan.lessons[slot.at.date == plan.day].length;", "date");
    }
}
