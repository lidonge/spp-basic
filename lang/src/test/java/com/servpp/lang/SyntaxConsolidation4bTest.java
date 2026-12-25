package com.servpp.lang;

import static org.junit.Assert.*;

import com.servpp.lang.lint.LegacySpelling;
import com.servpp.lang.models.SppProject;
import java.io.File;
import java.nio.file.Files;
import java.util.Map;
import org.junit.Test;

/** Syntax consolidation part 4b: pick is rewritten to a filter terminator, scenario aliases, type-name participants are rejected. */
public class SyntaxConsolidation4bTest {
    private static String migrated(String text) { return LegacySpelling.migrate(text, Map.of()).text(); }

    @Test public void pickMigratesToAFilterTerminator() {
        assertEquals("Slot s = slots[owner == slip.giver && kind == line.kind].one;",
                migrated("Slot s = pick slots by owner = slip.giver and kind = line.kind;"));
        assertEquals("Slot s = slip.held[kind == line.kind].first;", migrated("Slot s = pick first slip.held by kind = line.kind;"));
        assertEquals("Slot s = slots[rank == 1].last;", migrated("Slot s = pick last slots by rank = 1;"));
        // a value with a lower-precedence operator is parenthesised so the && chain keeps its meaning
        assertEquals("Slot s = slots[kind == (a || b) && rank == (x ? 1 : 2)].one;",
                migrated("Slot s = pick slots by kind = a || b and rank = x ? 1 : 2;"));
        // pick/first/last/by/and stay usable as names
        assertEquals("Slot first = slots[kind == k].first;", migrated("Slot first = pick first slots by kind = k;"));
        assertEquals("Slot s = first[kind == k].one;", migrated("Slot s = pick first by kind = k;"));
        assertEquals("int pick = 3; pick += 1;", migrated("int pick = 3; pick += 1;"));
    }

    @Test public void pickIsReportedWithTheNewSpelling() {
        var found = LegacySpelling.check("Slot s = pick slots by kind = k;");
        assertEquals(found.toString(), 1, found.size());
        assertTrue(found.get(0).message().contains("slots[field == value && ...].one"));
        assertTrue(LegacySpelling.check("int pick = 3; pick += 1;").isEmpty());
    }

    private static java.util.List<String> errorsOf(String spp) throws Exception {
        File dir = Files.createTempDirectory("syntax4b").toFile();
        var file = new File(dir, "t.spp");
        Files.writeString(file.toPath(), spp);
        var project = new SppProject();
        try { new SppCompiler(file, project).compile(); }
        catch (java.io.IOException | RuntimeException e) { return java.util.List.of(String.valueOf(e.getMessage())); }
        var domain = project.getSppDomainMap().get("t");
        var all = new java.util.ArrayList<>(domain.getAppParseErrors());
        domain.dealEntityToRoleMaps();
        all.addAll(domain.validateBusinessCalculations());
        return all;
    }

    @Test public void aScenarioAliasNamesACalculateOfTheDomain() throws Exception {
        String types = "domain t;\nContract Req short req { int n; }\natomic calculate bump(Req) { req.n += 1; }\n";
        assertEquals(java.util.List.of(), errorsOf(types + "Scenario go = bump;\nreadonly Scenario peek = bump;\n"));
        var wrongKind = errorsOf("domain t;\nContract Req short req { int n; }\nEnum Rej { A }\n"
                + "atomic check chk(Req) { require(req.n > 0, Rej.A); }\nScenario go = chk;\n");
        assertTrue(wrongKind.toString(), wrongKind.stream().anyMatch(e -> e.contains("[SCENARIO_ALIAS_TARGET]")));
        var missing = errorsOf(types + "Scenario go = nothing;\n");
        assertTrue(missing.toString(), missing.stream().anyMatch(e -> e.contains("[SCENARIO_ALIAS_TARGET]")));
    }

    @Test public void aTypeNameIsNoLongerASpellingOfAParticipant() throws Exception {
        var errors = errorsOf("domain t;\nContract Req short req { int n; }\natomic calculate bump(Req) { Req.n += 1; }\n");
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains("[SPP_LEGACY_SYNTAX]") && e.contains("short name req")));
        assertEquals(java.util.List.of(), errorsOf("domain t;\nContract Req short req { int n; }\natomic calculate bump(Req) { req.n += 1; }\n"));
    }

    @Test public void oneNeedsFieldEqualsValueTermsAndDoesNotCompareAFieldWithItself() throws Exception {
        String head = "domain t;\nContract Row { String kind; int rank; }\nContract Req short req { Row[] rows; String kind; }\n";
        var range = errorsOf(head + "atomic calculate f(Req) { Row r = req.rows[rank > 1].one; }");
        assertTrue(range.toString(), range.stream().anyMatch(e -> e.contains("[PICK_KEY]")));
        var self = errorsOf(head + "atomic calculate f(Req) { Row r = req.rows[kind == kind].one; }");
        assertTrue(self.toString(), self.stream().anyMatch(e -> e.contains("compares the element field with itself")));
        assertEquals(java.util.List.of(), errorsOf(head + "atomic calculate f(Req) { Row r = req.rows[kind == req.kind].one; req.kind = r.kind; }"));
    }
}
