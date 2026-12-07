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
        String source = "domain rules; atomic calculate c(T) { T.v = " + expression + "; }";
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
            Role T { Date start; Date finish; Date third; int n; long m; BigDecimal(12,2) amount; boolean flag; String s; String text; Date[] dates; }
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
                "T.finish = T.start + 5 days;", "T.finish = T.start - 5 days;", "T.finish = T.start + 1 day;",
                "T.finish = T.start + 2 months;", "T.finish = T.start - 1 month;", "T.finish = T.start + 1 year;", "T.finish = T.start - 3 years;",
                "T.finish = T.start + T.n days;", "T.finish = T.start + (T.n + 1) days;", "T.finish = T.start + T.amount days;",
                "T.finish = T.start + 2 months + 1 year - 3 days;",
                "T.n = (T.finish - T.start) / 1 day;", "T.n = (T.finish - T.start) / 7 days;", "T.n = (T.finish - T.start) / 1 month;",
                "T.m = (T.finish - T.start) / 1 year + 1;", "T.flag = (T.finish - T.start) / 1 day > 30;",
                "T.flag = T.start == T.finish;", "T.flag = T.start != T.finish;", "T.flag = T.start == null;", "T.flag = null != T.start;",
                "T.flag = T.start < T.finish;", "T.flag = T.start <= T.finish;", "T.flag = T.start > T.finish;", "T.flag = T.start >= T.finish && T.finish > T.third;",
                "T.flag = T.third in [T.start, T.finish];", "T.flag = T.third in [T.start + 1 day, T.finish - 1 day];",
                "T.n = T.start.year;", "T.n = T.start.month;", "T.n = T.start.day;", "T.n = T.start.dayOfWeek;", "T.n = T.start.dayOfYear;",
                "T.n = T.start.daysInMonth;", "T.flag = T.start.isLeapYear;", "T.finish = T.start.monthStart;", "T.finish = T.start.monthEnd;",
                "T.finish = T.start.yearStart;", "T.finish = T.start.yearEnd;", "T.n = (T.start + 1 day).year;", "T.finish = (T.start + 1 month).monthEnd;",
                "T.flag = T.start.monthEnd == T.start;", "T.flag = T.start.dayOfWeek == 6 || T.start.dayOfWeek == 7;",
                "Date d = T.start + 1 day; T.finish = d;", "Date d; d = T.start; T.finish = d + 1 day;", "T.finish = T.third;", "T.finish = null;",
                "T.text = \"on \" + T.start;", "T.flag = T.flag ? T.start < T.finish : T.third in [T.start, T.finish];",
                "T.finish = T.flag ? T.start + 1 day : T.start - 1 day;", "T.flag = T.start in T.dates;")) {
            assertEquals(body, java.util.List.of(), errors(body));
        }
    }

    @Test public void misuseIsRejected() throws Exception {
        for (String body : java.util.List.of(
                "T.finish = T.start + 5;",                    // a bare number is not a quantity
                "T.finish = 5 days;",                         // a quantity is not a date
                "T.finish = T.start + 1.5 days;",            // whole numbers only
                "T.n = T.finish - T.start;",                  // the difference is a duration, divide it
                "T.n = (T.finish - T.start) / 2;",            // a duration is divided by a quantity
                "T.n = (T.finish - T.start) * 2;",
                "T.finish = T.start + T.finish;",
                "T.finish = T.start - 1;",
                "T.finish = T.start * 2;",
                "T.finish = -T.start;",
                "T.finish = 1 day + T.start;",               // write the date first
                "T.flag = T.start < 5;", "T.flag = T.start == 5;", "T.flag = T.start == \"2026-01-01\";", "T.flag = T.start < T.s;",
                "T.flag = T.n in [1, 2];", "T.flag = T.start in [T.finish];", "T.flag = T.start in [T.finish, T.third, T.start];",
                "T.flag = T.n days;", "T.flag = T.s days;", "T.n = T.start days;",
                "T.n = [T.start, T.finish];",                 // a range only follows in
                "T.start.year = 2020;",                       // properties are read-only
                "T.start += 5 days;", "T.n = T.s.year;", "T.n = T.n.year;", "T.finish = T.start.nope;",
                "T.n = T.start.isLeapYear;", "T.flag = T.start.year;", "T.n = T.start.monthEnd;",
                "T.finish = T.start + T.s days;", "T.finish = T.start + T.flag days;",
                "Date d = 5;", "T.n = T.start;", "T.s = T.start;",
                "T.flag = (T.finish - T.start) < (T.third - T.start);",
                "T.flag = T.start < null;")) {
            java.util.List<String> found;
            try { found = errors(body); } catch (java.io.IOException syntax) { found = java.util.List.of(syntax.getMessage()); }
            assertNotEquals(body, java.util.List.of(), found);
        }
    }

    @Test public void quantumServicesRejectDateOperators() throws Exception {
        String base = """
                domain rules;
                Entity Slot { String owner; Date opened; quantum BigDecimal(16,0) pieces; }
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
