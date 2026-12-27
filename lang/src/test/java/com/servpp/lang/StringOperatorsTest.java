package com.servpp.lang;

import com.servpp.lang.antlr.*;
import com.servpp.lang.models.*;
import java.nio.file.*;
import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.tree.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** String operators v1: grammar disambiguation and type rules. */
public class StringOperatorsTest {
    /** Shape of the expression assigned in {@code t.v = <expression>;}: Sub(...) substring, Lt/Gt comparisons, etc. */
    private static String shape(String expression) {
        String source = "domain rules; atomic calculate c(T) { t.v = " + expression + "; }";
        var parser = new SppParser(new CommonTokenStream(new SppLexer(CharStreams.fromString(source))));
        parser.removeErrorListeners();
        var tree = parser.program();
        if (parser.getNumberOfSyntaxErrors() > 0) return "SYNTAX_ERROR";
        var assignment = find(tree, SppParser.CalculationAssignmentContext.class);
        return shape(assignment.expression());
    }

    private static <T> T find(ParseTree tree, Class<T> type) {
        if (type.isInstance(tree)) return type.cast(tree);
        for (int i = 0; i < tree.getChildCount(); i++) { T found = find(tree.getChild(i), type); if (found != null) return found; }
        return null;
    }

    private static String shape(ParseTree node) {
        if (node instanceof SppParser.PrimExprContext || node instanceof SppParser.PrimaryExprContext) return node.getText();
        if (node instanceof SppParser.TextReceiverContext || node instanceof SppParser.TextIndexContext && node.getChildCount() == 1)
            return node.getChild(0) instanceof TerminalNode ? node.getText() : shape(node.getChild(0));
        String name = switch (node) {
            case SppParser.SubstringExprContext s -> "Sub";
            case SppParser.LogicGreatLessExprContext c -> "Cmp" + c.getChild(1).getText();
            case SppParser.LogicAndExprContext a -> "And";
            case SppParser.QuestionExprContext q -> "If";
            case SppParser.PlusMinusExprContext p -> p.getChild(1).getText().equals("+") ? "Add" : "Sub-";
            case SppParser.TextNumberExprContext n -> "Num";
            case SppParser.InExprContext i -> "In";
            case SppParser.LogicEqualsExprContext e -> "Eq" + e.getChild(1).getText();
            case SppParser.LeftIncDecAndSignExprContext u -> "Sign" + u.getChild(0).getText();
            case SppParser.ParenthesesExprContext p -> "Par";
            case SppParser.MemberExprContext m -> "Member";
            case SppParser.TextIndexContext t -> "Idx";
            default -> node.getClass().getSimpleName().replace("Context", "");
        };
        var parts = new java.util.ArrayList<String>();
        for (int i = 0; i < node.getChildCount(); i++) {
            var child = node.getChild(i);
            if (child instanceof TerminalNode terminal) {
                if (node instanceof SppParser.SubstringExprContext && terminal.getText().equals(":")) parts.add(":");
                if (node instanceof SppParser.MemberExprContext && terminal.getSymbol().getType() == SppParser.Identifier) parts.add(terminal.getText());
                continue;
            }
            parts.add(shape(child));
        }
        return name + "(" + String.join(" ", parts) + ")";
    }

    @Test public void substringsAndComparisonsParseUnambiguously() {
        // comparisons on numbers keep their meaning
        assertEquals("Cmp<(a b)", shape("a < b"));
        assertEquals("And(Cmp<(a b) Cmp>(c Sign-(1)))", shape("a < b && c > -1"));
        assertEquals("And(Cmp<(a b) Cmp>(c Par(Sign-(1))))", shape("a < b && c > (-1)"));
        assertEquals("If(Cmp<(a b) c d)", shape("a < b ? c : d"));
        assertEquals("If(y If(x Cmp<(a b) Cmp>(c Sign-(d))) e)", shape("y ? x ? a < b : c > -d : e"));
        assertEquals("Eq==(Cmp<(a b) Cmp>(c Sign-(d)))", shape("a < b == c > -d"));
        assertEquals("Cmp<(a Sub-(b 1))", shape("a < b - 1"));
        // a < b > c: the only reading is a comparison chain, which orders a boolean. Since date quantities (n days) follow
        // any expression, the parser now rejects the chain itself instead of the validator rejecting it.
        assertEquals("SYNTAX_ERROR", shape("a < b > c"));
        assertEquals("SYNTAX_ERROR", shape("a<b>c"));
        // substrings
        assertEquals("Sub(s i)", shape("s<i>"));
        assertEquals("Sub(s i : j)", shape("s<i:j>"));
        assertEquals("Sub(s i :)", shape("s<i:>"));
        assertEquals("Sub(s : j)", shape("s<:j>"));
        assertEquals("Add(Sub(s i) t)", shape("s<i> + t"));
        assertEquals("Sub-(Sub(a b) c)", shape("a < b > - c"));
        assertEquals("Cmp<(Sub(s i : j) Sub(t k : l))", shape("s<i:j> < t<k:l>"));
        assertEquals("Cmp>(Sub(x i : j) y)", shape("x<i:j> > y"));
        assertEquals("Cmp>(Sub(s i) t)", shape("s<i>>t"));
        assertEquals("Eq==(Sub(s i) t)", shape("s<i> == t"));
        assertEquals("If(c Sub(s 1 : 2) t)", shape("c ? s<1:2> : t"));
        assertEquals("Sub(s 0 : Idx(s.length 1))", shape("s<0:s.length - 1>"));
        assertEquals("Sub(s Idx(i 1))", shape("s<i + 1>"));
        assertEquals("Sub(s Par(If(a 1 2)))".replace("Par(", "("), shape("s<(a ? 1 : 2)>").replace("Idx(", "("));
        assertEquals("Member(Sub(s i) length)", shape("s<i>.length"));
        assertEquals("Sub(R.f 0 : 3)", shape("R.f<0:3>"));
        assertEquals("Sub((a+b) 1)", shape("(a + b)<1>"));
        assertEquals("Eq~=(Sub(R.f 0 : 3) \"abc\")", shape("R.f<0:3> ~= \"abc\""));
        // #text binds tighter than arithmetic
        assertEquals("Add(Num(s) 10)", shape("#s + 10"));
        assertEquals("DevMultModeExpr(Num(a) Num(b))", shape("#a * #b"));
        assertEquals("Sign-(Num(s))", shape("-#s"));
        assertEquals("Add(Num(Sub(s 0 : 2)) 1)", shape("#s<0:2> + 1"));
        // in: a contextual word, between comparisons and equality
        assertEquals("In(x s)", shape("x in s"));
        assertEquals("And(In(x s) Cmp<(y 3))", shape("x in s && y < 3"));
        // the lexer reads >= and == greedily: s<i>==t needs a space after >
        assertEquals("SYNTAX_ERROR", shape("s<i>==t"));
    }

    private static final String TYPES = """
            domain rules;
            Enum Fault { BAD_TEXT } Enum Color { RED, BLUE }
            Role T { String s; String t; String[] codes; int[] numbers; Color[] colors; Color color; decimal(12,2) amount;
                     int n; boolean flag; String out; Role2 peer; Role2[] peers; }
            Role Role2 { int n; }
            """;

    private static java.util.List<String> errors(String body) throws Exception {
        Path file = Files.createTempFile("spp-text", ".spp");
        Files.writeString(file, TYPES + "atomic calculate c(T) { " + body + " }");
        SppProject project = new SppProject();
        new SppCompiler(file.toFile(), project).compile();
        SppDomain domain = project.getSppDomainMap().get("rules");
        domain.dealEntityToRoleMaps();
        return domain.validateAppDeclarations();
    }

    @Test public void validOperatorsCompile() throws Exception {
        for (String body : java.util.List.of(
                "t.flag = t.s.isAsciiDigits;", "t.flag = t.s<1:3>.isAsciiDigits;", "t.flag = (t.s + t.t).isAsciiDigits;",
                "t.n = t.s.length;", "t.flag = t.s.isDigital;", "t.flag = t.s ~= t.t;", "t.flag = t.s ~= \"usd\";",
                "t.out = t.s<t.n>;", "t.out = t.s<1:t.n>;", "t.out = t.s<:2>;", "t.out = t.s<2:>;", "t.n = t.s<1:3>.length;",
                "t.flag = t.t in t.s;", "t.flag = t.t in t.codes;", "t.flag = t.n in t.numbers;", "t.flag = \"RED\" in t.colors;",
                "t.flag = t.color in t.colors;", "t.amount = #t.s + 10;", "t.n = #t.s;", "if (t.s.isDigital) { t.amount = #t.s * #t.t; }",
                "t.out = t.s + t.n;", "t.out = \"n=\" + t.amount;", "t.out = t.s + null;", "t.flag = t.s<0:2> < t.t;",
                "t.flag = t.s.length >= 3 && t.s<:3> == \"ABC\";",
                "t.out = t.s.lower;", "t.out = t.s.upper + \"-\" + t.t.lower;", "t.flag = t.s.lower == t.t.lower;", "t.n = (t.s.upper).length;",
                "t.out = t.s<1:3>.upper;", "t.out = (t.s + t.t).lower;", "t.flag = t.s.lower in t.codes;")) {
            assertEquals(body, java.util.List.of(), errors(body));
        }
    }

    @Test public void misuseIsRejected() throws Exception {
        for (String body : java.util.List.of(
                "t.flag = t.n ~= t.s;", "t.flag = t.s ~= BLANK;", "t.n = #t.n;", "t.out = t.n<1>;", "t.out = t.s<t.flag>;",
                "t.flag = t.n in t.s;", "t.flag = t.s in t.numbers;", "t.flag = t.peer in t.peers;", "t.flag = t.n < t.s > t.n;",
                "t.out = t.s + t.flag;", "t.out = t.s + t.codes;", "t.out = t.n;", "t.flag = t.codes.isDigital;",
                "t.flag = t.codes.isAsciiDigits;", "t.flag = t.n.isAsciiDigits;", "t.n = t.s.isAsciiDigits;",
                "t.out = t.n.lower;", "t.out = t.codes.upper;", "t.flag = t.s.lower;", "t.n = t.s.upper;", "t.out = t.flag.upper;")) {
            java.util.List<String> found;
            try { found = errors(body); } catch (java.io.IOException syntax) { found = java.util.List.of(syntax.getMessage()); }
            assertNotEquals(body, java.util.List.of(), found);
        }
    }

    @Test public void quantumServicesRejectStringOperators() throws Exception {
        String base = """
                domain rules;
                Entity Slot { String owner; String kind; quantum decimal(16,0) pieces; }
                Role Giving short giving; Role Receiving short receiving; Role Line short line { String units; String kind; }
                take Slot as Giving; take Slot as Receiving;
                """;
        for (String body : java.util.List.of("giving.pieces -> receiving.pieces : #line.units;",
                "if (giving.kind ~= line.kind) { giving.pieces -> receiving.pieces : 1; }",
                "if (line.kind<0:1> == \"A\") { giving.pieces -> receiving.pieces : 1; }",
                "if (giving.kind.lower == \"a\") { giving.pieces -> receiving.pieces : 1; }")) {
            Path file = Files.createTempFile("spp-text-quantum", ".spp");
            Files.writeString(file, base + "quantum update move(Giving, Receiving, Line) { " + body + " }");
            SppProject project = new SppProject();
            new SppCompiler(file.toFile(), project).compile();
            SppDomain domain = project.getSppDomainMap().get("rules");
            domain.dealEntityToRoleMaps();
            var errors = domain.validateAppDeclarations();
            assertTrue(body + " " + errors, errors.stream().anyMatch(e -> e.contains("String operator")));
        }
    }
}
