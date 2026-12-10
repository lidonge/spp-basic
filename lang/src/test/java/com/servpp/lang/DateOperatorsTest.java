package com.servpp.lang;

import com.servpp.lang.antlr.*;
import com.servpp.lang.models.*;
import java.nio.file.*;
import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.tree.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Date operators: grammar shape and type rules. */
public class DateOperatorsTest {
    private static String shape(String expression) {
        String source = "domain rules; atomic calculate c(T) { t.v = " + expression + "; }";
        var parser = new SppParser(new CommonTokenStream(new SppLexer(CharStreams.fromString(source))));
        parser.removeErrorListeners();
        var tree = parser.program();
        if (parser.getNumberOfSyntaxErrors() > 0) return "SYNTAX_ERROR";
        return shape(find(tree, SppParser.CalculationAssignmentContext.class).expression());
    }

    private static <T> T find(ParseTree tree, Class<T> type) {
        if (type.isInstance(tree)) return type.cast(tree);
        for (int i = 0; i < tree.getChildCount(); i++) { T found = find(tree.getChild(i), type); if (found != null) return found; }
        return null;
    }

    private static String shape(ParseTree node) {
        if (node instanceof SppParser.PrimExprContext) return node.getText();
        String name = switch (node) {
            case SppParser.QuantityExprContext q -> "Qty";
            case SppParser.RangeExprContext r -> "Range";
            case SppParser.InExprContext i -> "In";
            case SppParser.PlusMinusExprContext p -> p.getChild(1).getText().equals("+") ? "Add" : "Sub";
            case SppParser.DevMultModeExprContext d -> "Div";
            case SppParser.ParenthesesExprContext p -> "Par";
            case SppParser.MemberExprContext m -> "Member";
            case SppParser.LogicEqualsExprContext e -> "Eq";
            case SppParser.LogicGreatLessExprContext c -> "Cmp" + c.getChild(1).getText();
            case SppParser.LeftIncDecAndSignExprContext u -> "Sign" + u.getChild(0).getText();
            default -> node.getClass().getSimpleName().replace("Context", "");
        };
        var parts = new java.util.ArrayList<String>();
        for (int i = 0; i < node.getChildCount(); i++) {
            var child = node.getChild(i);
            if (child instanceof TerminalNode terminal) {
                if (node instanceof SppParser.QuantityExprContext || node instanceof SppParser.MemberExprContext && terminal.getSymbol().getType() == SppParser.Identifier)
                    parts.add(terminal.getText());
                continue;
            }
            parts.add(shape(child));
        }
        return name + "(" + String.join(" ", parts) + ")";
    }

    @Test public void quantitiesRangesAndPropertiesParse() {
        assertEquals("Add(d Qty(5 days))", shape("d + 5 days"));
        assertEquals("Sub(d Qty(1 day))", shape("d - 1 day"));
        assertEquals("Add(Add(d Qty(2 months)) Qty(1 year))", shape("d + 2 months + 1 year"));
        assertEquals("Add(d Qty(n days))", shape("d + n days"));
        assertEquals("Add(d Qty(Par(n + 1) days))".replace("Par(n + 1)", "Par(Add(n 1))"), shape("d + (n + 1) days"));
        assertEquals("Div(Par(Sub(b a)) Qty(1 day))", shape("(b - a) / 1 day"));
        assertEquals("In(d Range(a b))", shape("d in [a, b]"));
        assertEquals("In(d Range(Add(a Qty(1 day)) b))", shape("d in [a + 1 day, b]"));
        assertEquals("Cmp<(a b)", shape("a < b"));
        assertEquals("Eq(a b)", shape("a == b"));
        assertEquals("Member(Par(Add(d Qty(1 day))) year)", shape("(d + 1 day).year"));
        // units are contextual words: a name called days or year is still a name
        assertEquals("Add(days year)", shape("days + year"));
        // no unit, no quantity
        assertEquals("SYNTAX_ERROR", shape("d + 5 weeks"));
    }

    private static final String TYPES = """
            domain rules;
            Role T { Date start; Date finish; Date third; int n; long m; decimal(12,2) amount; boolean flag; String s; String text; Date[] dates; }
            """;

    private static java.util.List<String> errors(String body) throws Exception {
        Path file = Files.createTempFile("spp-date", ".spp");
        Files.writeString(file, TYPES + "atomic calculate c(T) { " + body + " }");
        SppProject project = new SppProject();
        new SppCompiler(file.toFile(), project).compile();
        SppDomain domain = project.getSppDomainMap().get("rules");
        domain.dealEntityToRoleMaps();
        return domain.validateAppDeclarations();
    }

    @Test public void validOperatorsCompile() throws Exception {
        for (String body : java.util.List.of(
                "t.finish = t.start + 5 days;", "t.finish = t.start - 5 days;", "t.finish = t.start + 1 day;",
                "t.finish = t.start + 2 months;", "t.finish = t.start - 1 month;", "t.finish = t.start + 1 year;", "t.finish = t.start - 3 years;",
                "t.finish = t.start + t.n days;", "t.finish = t.start + (t.n + 1) days;", "t.finish = t.start + t.amount days;",
                "t.finish = t.start + 2 months + 1 year - 3 days;",
                "t.n = (t.finish - t.start) / 1 day;", "t.n = (t.finish - t.start) / 7 days;", "t.n = (t.finish - t.start) / 1 month;",
                "t.m = (t.finish - t.start) / 1 year + 1;", "t.flag = (t.finish - t.start) / 1 day > 30;",
                "t.flag = t.start == t.finish;", "t.flag = t.start != t.finish;", "t.flag = t.start == null;", "t.flag = null != t.start;",
                "t.flag = t.start < t.finish;", "t.flag = t.start <= t.finish;", "t.flag = t.start > t.finish;", "t.flag = t.start >= t.finish && t.finish > t.third;",
                "t.flag = t.third in [t.start, t.finish];", "t.flag = t.third in [t.start + 1 day, t.finish - 1 day];",
                "t.n = t.start.year;", "t.n = t.start.month;", "t.n = t.start.day;", "t.n = t.start.dayOfWeek;", "t.n = t.start.dayOfYear;",
                "t.n = t.start.daysInMonth;", "t.flag = t.start.isLeapYear;", "t.finish = t.start.monthStart;", "t.finish = t.start.monthEnd;",
                "t.finish = t.start.yearStart;", "t.finish = t.start.yearEnd;", "t.n = (t.start + 1 day).year;", "t.finish = (t.start + 1 month).monthEnd;",
                "t.flag = t.start.monthEnd == t.start;", "t.flag = t.start.dayOfWeek == 6 || t.start.dayOfWeek == 7;",
                "Date d = t.start + 1 day; t.finish = d;", "Date d; d = t.start; t.finish = d + 1 day;", "t.finish = t.third;", "t.finish = null;",
                "t.text = \"on \" + t.start;", "t.flag = t.flag ? t.start < t.finish : t.third in [t.start, t.finish];",
                "t.finish = t.flag ? t.start + 1 day : t.start - 1 day;", "t.flag = t.start in t.dates;")) {
            assertEquals(body, java.util.List.of(), errors(body));
        }
    }

    @Test public void misuseIsRejected() throws Exception {
        for (String body : java.util.List.of(
                "t.finish = t.start + 5;",                    // a bare number is not a quantity
                "t.finish = 5 days;",                         // a quantity is not a date
                "t.finish = t.start + 1.5 days;",            // whole numbers only
                "t.n = t.finish - t.start;",                  // the difference is a duration, divide it
                "t.n = (t.finish - t.start) / 2;",            // a duration is divided by a quantity
                "t.n = (t.finish - t.start) * 2;",
                "t.finish = t.start + t.finish;",
                "t.finish = t.start - 1;",
                "t.finish = t.start * 2;",
                "t.finish = -t.start;",
                "t.finish = 1 day + t.start;",               // write the date first
                "t.flag = t.start < 5;", "t.flag = t.start == 5;", "t.flag = t.start == \"2026-01-01\";", "t.flag = t.start < t.s;",
                "t.flag = t.n in [1, 2];", "t.flag = t.start in [t.finish];", "t.flag = t.start in [t.finish, t.third, t.start];",
                "t.flag = t.n days;", "t.flag = t.s days;", "t.n = t.start days;",
                "t.n = [t.start, t.finish];",                 // a range only follows in
                "t.start.year = 2020;",                       // properties are read-only
                "t.start += 5 days;", "t.n = t.s.year;", "t.n = t.n.year;", "t.finish = t.start.nope;",
                "t.n = t.start.isLeapYear;", "t.flag = t.start.year;", "t.n = t.start.monthEnd;",
                "t.finish = t.start + t.s days;", "t.finish = t.start + t.flag days;",
                "Date d = 5;", "t.n = t.start;", "t.s = t.start;",
                "t.flag = (t.finish - t.start) < (t.third - t.start);",
                "t.flag = t.start < null;")) {
            java.util.List<String> found;
            try { found = errors(body); } catch (java.io.IOException syntax) { found = java.util.List.of(syntax.getMessage()); }
            assertNotEquals(body, java.util.List.of(), found);
        }
    }

    @Test public void quantumServicesRejectDateOperators() throws Exception {
        String base = """
                domain rules;
                Entity Slot { String owner; Date opened; quantum decimal(16,0) pieces; }
                Role Giving short giving; Role Receiving short receiving; Role Line short line { Date due; Date asOf; int units; }
                take Slot as Giving; take Slot as Receiving;
                """;
        for (String body : java.util.List.of("giving.pieces -> receiving.pieces : (line.due - line.asOf) / 1 day;",
                "if (line.due > line.asOf) { giving.pieces -> receiving.pieces : 1; }",
                "if (line.due in [line.asOf, line.asOf + 1 day]) { giving.pieces -> receiving.pieces : 1; }")) {
            Path file = Files.createTempFile("spp-date-quantum", ".spp");
            Files.writeString(file, base + "quantum update move(Giving, Receiving, Line) { " + body + " }");
            SppProject project = new SppProject();
            new SppCompiler(file.toFile(), project).compile();
            SppDomain domain = project.getSppDomainMap().get("rules");
            domain.dealEntityToRoleMaps();
            var errors = domain.validateAppDeclarations();
            assertTrue(body + " " + errors, errors.stream().anyMatch(e -> e.contains("Date operator")));
        }
    }

    @Test public void dateIsAPrimitiveWithJavaTimeAndDateColumn() throws Exception {
        Path file = Files.createTempFile("spp-date-type", ".spp");
        Files.writeString(file, "domain rules; Entity Loan { String code; Date opened; Date[] holidays; }");
        SppProject project = new SppProject();
        new SppCompiler(file.toFile(), project).compile();
        SppDomain domain = project.getSppDomainMap().get("rules");
        var field = ((SppClass) domain.getSppClass("Loan")).getField("opened");
        assertEquals("java.time.LocalDate", field.getJavaType());
        assertEquals(java.sql.JDBCType.DATE, com.servpp.lang.general.IConstance.jdbcTypes[java.util.Arrays.asList(com.servpp.lang.general.IConstance.primaryTypes).indexOf("Date")]);
    }
}
