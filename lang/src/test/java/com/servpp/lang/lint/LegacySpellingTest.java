package com.servpp.lang.lint;

import static org.junit.Assert.*;

import com.servpp.lang.SppCompiler;
import com.servpp.lang.models.SppProject;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** every retired spelling is reported with the new spelling; keywords used as names are not. */
public class LegacySpellingTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void compilerRejectsShortFieldTypes() throws IOException {
        for (String field : new String[]{"short count", "quantum short count", "short? count",
                "business(\"Count\") short count"}) {
            var source = temporary.newFile();
            Files.writeString(source.toPath(), "domain ledger;\nEntity Account { " + field + "; }");
            var errors = new ArrayList<RepairDiagnostic>();
            try (var ignored = CompilerDiagnostics.observeErrors(errors::add)) {
                var compiler = new SppCompiler(source, new SppProject());
                assertThrows(field, IOException.class, compiler::compile);
            }
            assertEquals(field, 1, errors.size());
            var error = errors.get(0);
            assertEquals("SPP_LEGACY_SYNTAX", error.code());
            assertEquals("short is not an S++ type: use int.", error.message());
            assertEquals(2, error.line());
            assertEquals("Entity Account { ".length() + field.indexOf("short") + 1, error.column());
        }
    }

    @Test public void shortRemainsANameAndAShortNameKeyword() throws IOException {
        var source = temporary.newFile("account.spp");
        Files.writeString(source.toPath(), "domain ledger;\nEntity Account short acct { int short; quantum int count; }");
        new SppCompiler(source, new SppProject()).compile();
    }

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

    @Test public void dateTimeIsAType() {
        clean("Role R { DateTime a; DateTime[] stops; }");
        clean("Scenario s(R r) { r.a = DateTime(\"2026-12-10T10:00:00Z\"); }");
    }

    @Test public void keywordsAreLegalNames() {
        clean("Role R { String serial; String check; decimal(15,2) double; String char; int short; String BigDecimal; }");
        clean("Scenario run(R r) { r.double = r.BigDecimal; r.double += 1; }");
        clean("Scenario run(R r) { r.a = r.double + r.short; }");
        clean("Scenario serial(R r) { }");
        clean("Scenario run(R r) { check(r); }");
        clean("Role R { String atomic; quantum long quantum_atomic; }");
    }

    @Test public void retiredEncodingBuiltinsAreReportedOnlyAsCalls() {
        flagged("calculate f(R r) { r.ok = isGregorianDate(r.n); }", "isGregorianDate(n)");
        flagged("calculate f(R r) { r.y = dateYear(r.n); }", "dateYear(n)");
        flagged("calculate f(R r) { r.e = addUtcMonths(r.n, 2); }", "addUtcMonths");
        flagged("calculate f(R r) { r.ok = isAsciiDigits(r.s); }", "isAsciiDigits");
        flagged("calculate f(R r) { r.n = parseUnsignedInteger(r.s); }", "parseUnsignedInteger");
        // A field or local called dateYear stays a legal name.
        clean("Role R { int dateYear; String isAsciiDigits; }");
        clean("calculate f(R r) { r.dateYear = 1; int dateDay = r.dateYear; }");
    }

    @Test public void retiredAppFormsAreReportedByName() {
        var forms = LegacySpelling.checkApp("scope { local { repository(argument(0, Order.no), order) q; "
                + "persist(insert, argument(0, Order.no)) w; } }");
        assertEquals(forms.toString(), 3, forms.size());
        assertTrue(forms.toString(), forms.stream().anyMatch(f -> f.message().contains("argument(i, ...)")));
        assertTrue(forms.toString(), forms.stream().anyMatch(f -> f.message().contains("persist(operation, target)")));
        assertFalse(LegacySpelling.checkApp("scope { local { repository(platform(0, Order.no), order) q; } }").isEmpty());
        assertFalse(LegacySpelling.checkApp("scope { local { repository(singleton(0, Order), order) q; } }").isEmpty());
    }

    @Test public void currentAppFormsAndKeywordNamesAreClean() {
        assertTrue(LegacySpelling.checkApp("scope { local { repository order where (no == order.no) q; "
                + "persist order insert keys (no) w; repository(Order) r; repository(Order by index byNo) s; "
                + "snapshot(order.no) t; } }").isEmpty());
        // argument, platform and singleton are ordinary names unless an index follows.
        assertTrue(LegacySpelling.checkApp("scope { local { repository argument where (platform == singleton.platform) q; } }").isEmpty());
    }

    @org.junit.Test public void renamedEnumMembersKeepTheirOldExternalSpelling() {
        String text = "Enum E { Pending, OutOfRange:\"X1\" }\nScenario s(R r) { r.a = E.Pending; }";
        var out = LegacySpelling.migrate(text, LegacySpelling.enumRenames(text)).text();
        org.junit.Assert.assertTrue(out, out.contains("Enum E { PENDING:\"Pending\", OUT_OF_RANGE:\"X1\" }"));
        org.junit.Assert.assertTrue(out, out.contains("E.PENDING;"));
    }

    @org.junit.Test public void isGregorianDateOnAnIntegerIsRewrittenToIsDateParts() {
        String text = "calculate f(R r) { if (!isGregorianDate(r.when) || hours >= 24) { r.ok = false; } }";
        var out = LegacySpelling.migrate(text, java.util.Map.of());
        org.junit.Assert.assertTrue(out.text(), out.text().contains(
                "!(r.when != null && r.when >= 10101 && r.when <= 99991231"
                        + " && isDate((r.when / 10000).floor, (r.when / 100).floor % 100, r.when % 100)) || hours"));
        org.junit.Assert.assertTrue(LegacySpelling.check(out.text()).isEmpty());
    }
}
