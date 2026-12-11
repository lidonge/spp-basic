package com.servpp.lang.lint;

import static org.junit.Assert.*;

import java.util.Map;
import org.junit.Test;

/** A-369: every retired spelling is reported with the new spelling; keywords used as names (A-367) are not. */
public class LegacySpellingTest {
    private static void flagged(String text, String message) {
        var findings = LegacySpelling.check(text);
        assertTrue(text + " -> " + findings, findings.stream().anyMatch(f -> f.message().contains(message)));
    }

    private static void clean(String text) {
        var findings = LegacySpelling.check(text);
        assertTrue(text + " -> " + findings, findings.isEmpty());
    }

    private static String migrated(String text) {
        return LegacySpelling.migrate(text, Map.of()).text();
    }

    @Test public void oldSpellingsAreReportedWithTheNewOne() {
        flagged("Scenario serial run(Item i) { }", "serial by default");
        flagged("Entity A { quantum atomic update x; }", "write quantum update");
        flagged("Role R { BigDecimal(15,2) a; }", "write decimal");
        flagged("Role R { double a; }", "not an S++ type");
        flagged("Role R { char a; }", "use String");
        flagged("Role R { DateTime a; }", "use Date");
        flagged("Role R { BigInteger a; }", "BigInteger");
        flagged("Enum E { Pending }", "UPPER_SNAKE");
        flagged("Scenario s(R r) { r.a = abs(r.b); }", "write x.abs");
        flagged("Scenario s(R r) { r.a = roundDown(r.b, 2); }", "x.roundDown(n)");
        flagged("Scenario s(R r) { r.a = r.b.round(2); }", "roundHalfEven");
        flagged("Scenario s(R r) { r.xs = append(r.xs, r.x); }", "write xs += x");
        flagged("Scenario s(R r) { r.n++; }", "+= 1");
        flagged("Scenario s(R r) { r.a = 0x10; }", "Integer literal");
        flagged("Scenario s(R r) { r.a = 010; }", "Integer literal");
        flagged("Scenario s(R r) { r.a = r.b & 1; }", "Bit operator");
        flagged("Scenario s(R r) { r.a = |r.b|; }", "absolute value");
        flagged("Scenario s(R r) { r.ok = r.xs[flag = true].exists; }", "Filter equality");
    }

    @Test public void migrationRewritesMechanicalCases() {
        assertEquals("Scenario run(Item i) { }", migrated("Scenario serial run(Item i) { }"));
        assertEquals("Role R { decimal(15,2) a; }", migrated("Role R { BigDecimal(15,2) a; }"));
        assertEquals("r.a = (r.b - r.c).abs;", migrated("r.a = abs(r.b - r.c);"));
        assertEquals("r.a = (r.b * 3).roundDown(2);", migrated("r.a = roundDown(r.b * 3, 2);"));
        assertEquals("r.xs += r.x;", migrated("r.xs = append(r.xs, r.x);"));
        assertEquals("r.n += 1;", migrated("r.n++;"));
        assertEquals("r.xs[flag == true]", migrated("r.xs[flag = true]"));
    }

    @Test public void keywordsAreLegalNames() {
        clean("Role R { String serial; String check; decimal(15,2) double; String char; int short; String BigDecimal; }");
        clean("Scenario run(R r) { r.double = r.BigDecimal; r.double += 1; }");
        clean("Scenario run(R r) { r.a = r.double + r.short; }");
        clean("Scenario serial(R r) { }");
        clean("Scenario run(R r) { check(r); }");
        clean("Role R { String atomic; quantum long quantum_atomic; }");
    }

    @org.junit.Test public void renamedEnumMembersKeepTheirOldExternalSpelling() {
        String text = "Enum E { Pending, OutOfRange:\"X1\" }\nScenario s(R r) { r.a = E.Pending; }";
        var out = LegacySpelling.migrate(text, LegacySpelling.enumRenames(text)).text();
        org.junit.Assert.assertTrue(out, out.contains("Enum E { PENDING:\"Pending\", OUT_OF_RANGE:\"X1\" }"));
        org.junit.Assert.assertTrue(out, out.contains("E.PENDING;"));
    }
}
