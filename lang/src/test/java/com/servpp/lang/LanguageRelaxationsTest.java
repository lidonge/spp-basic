package com.servpp.lang;

import com.servpp.lang.models.*;
import java.nio.file.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Negative literals and unary minus, object literal append, and per-member collection quantum bounds. */
public class LanguageRelaxationsTest {
    private static java.util.List<String> errors(String source) throws Exception {
        Path file = Files.createTempFile("spp-relax", ".spp");
        Files.writeString(file, source);
        var diagnostics = new java.util.ArrayList<com.servpp.lang.lint.RepairDiagnostic>();
        var all = new java.util.ArrayList<String>();
        try (var observer = com.servpp.lang.lint.CompilerDiagnostics.observe(diagnostics::add)) {
            SppProject project = new SppProject();
            new SppCompiler(file.toFile(), project).compile();
            SppDomain domain = project.getSppDomainMap().get("rules");
            domain.dealEntityToRoleMaps();
            all.addAll(DomainDeploymentValidator.validate(project));
            all.addAll(domain.validateAppDeclarations());
        }
        diagnostics.stream().filter(d -> d.severity().equals("error")).forEach(d -> all.add(d.message()));
        // the fixtures declare no APP quantum store; that is not what these tests look at
        return all.stream().filter(e -> !e.contains("APP quantum store")).toList();
    }

    private static final String TYPES = """
            domain rules;
            const int NOT_FOUND = -1;
            const long BIG = -3000000000;
            const decimal RATE = -0.25;
            const decimal PLUS = +2.5;
            Role Line { BigDecimal(12,2) amount; int n; String code; boolean flag; quantum decimal pieces; Line[] kids; }
            Role T { int n; long m; BigDecimal(12,2) amount; boolean flag; String s; int[] xs; String[] names; Line[] lines; Line one; }
            """;

    private static java.util.List<String> body(String statements) throws Exception {
        return errors(TYPES + "atomic calculate c(T) { " + statements + " }");
    }

    @Test public void negativeConstantsAndUnaryMinusCompile() throws Exception {
        for (String statements : java.util.List.of(
                "T.n = NOT_FOUND;", "T.m = BIG;", "T.amount = RATE * T.amount;", "T.amount = PLUS + RATE;",
                "T.n = -1;", "T.amount = -T.amount;", "T.flag = T.n > -100;", "T.n = - -T.n;", "T.n = -(T.n + 1);",
                "T.flag = T.amount >= -0.5 && T.n != -1;", "T.n = T.flag ? -1 : 1;", "T.n = T.n * -1;", "T.n = T.n - -1;",
                "T.n = -NOT_FOUND;", "switch (T.n) { case -1: T.m = 1; break; default: T.m = 2; }",
                "for (int i = -3; i < 0; i++) { T.n = i; }", "int low = -5; T.n = low;")) {
            assertEquals(statements, java.util.List.of(), body(statements));
        }
    }

    private static boolean rejected(String source) throws Exception {
        try { return !errors(source).isEmpty(); } catch (java.io.IOException syntax) { return true; }
    }

    @Test public void negativeConstantsMisuseIsRejected() throws Exception {
        assertTrue(rejected("domain rules; const String S = -\"x\"; Role Role1 { int n; }"));
        assertTrue(rejected("domain rules; const boolean B = -true; Role Role1 { int n; }"));
        assertTrue(rejected("domain rules; const int N = -\"1\"; Role Role1 { int n; }"));
        assertTrue(rejected("domain rules; const String S = \"x\"; const int N = -S; Role Role1 { int n; }"));   // a literal, not a name
        assertTrue(rejected("domain rules; const int N = - -1; Role Role1 { int n; }"));
        assertTrue(rejected("domain rules; const int N = 1 - 2; Role Role1 { int n; }"));
        assertTrue(rejected(TYPES + "atomic calculate c(T) { T.n = -T.s; }"));
        assertTrue(rejected(TYPES + "atomic calculate c(T) { T.flag = -T.flag; }"));
        assertTrue(rejected(TYPES + "atomic calculate c(T) { T.s = -\"x\"; }"));
    }

    @Test public void constantsKeepTheirNegativeValueInJava() throws Exception {
        Path file = Files.createTempFile("spp-relax", ".spp");
        Files.writeString(file, TYPES);
        SppProject project = new SppProject();
        new SppCompiler(file.toFile(), project).compile();
        var constants = project.getSppDomainMap().get("rules").getConstants();
        assertEquals("(-1)", constants.get("NOT_FOUND").getJavaValue());
        assertEquals("(-3000000000L)", constants.get("BIG").getJavaValue());
        assertEquals("(-0.25)", constants.get("RATE").getJavaValue());
        assertEquals("-1", constants.get("NOT_FOUND").getLiteral());
        assertEquals("2.5", constants.get("PLUS").getLiteral());
    }

    @Test public void objectLiteralAppendCompiles() throws Exception {
        for (String statements : java.util.List.of(
                "T.lines += {amount: T.amount};", "T.lines += {amount: T.amount, n: 1, code: \"FEE\", flag: true};", "T.lines += {};",
                "T.lines += {n: -2};", "T.lines += {amount: -T.amount, n: T.n + 1};", "T.lines += {code: T.s};",
                "BigDecimal(12,2) fee = 1.5; T.lines += {amount: fee};",
                "for (int i = 0; i < 3; i++) { T.lines += {n: i}; }",
                "T.lines += {amount: 1}; T.lines += {amount: 2};", "T.lines += {kids: T.lines};",
                "T.xs += 5; T.names += \"x\"; T.lines -= T.one;")) {
            assertEquals(statements, java.util.List.of(), body(statements));
        }
    }

    @Test public void objectLiteralAppendMisuseIsRejected() throws Exception {
        for (String statements : java.util.List.of(
                "T.lines += {nope: 1};",                       // field must exist
                "T.lines += {n: \"x\"};", "T.lines += {code: 1};", "T.lines += {flag: 1};", "T.lines += {amount: T.s};", // types are checked
                "T.lines += {n: 1, n: 2};",                    // a field once
                "T.lines += {pieces: 5};",                     // quantum fields start at 0 and move by transfer
                "T.xs += {n: 1};", "T.names += {n: 1};",       // only participant collections
                "T.one += {n: 1};", "T.s += {n: 1};", "T.n += {n: 1};",
                "T.lines = {n: 1};", "T.lines -= {n: 1};", "T.n = {n: 1};",
                "T.lines += {n: T.missing};",
                "T.lines += {n: 1,};")) {
            java.util.List<String> found;
            try { found = body(statements); } catch (java.io.IOException syntax) { found = java.util.List.of(syntax.getMessage()); }
            assertNotEquals(statements, java.util.List.of(), found);
        }
    }

    private static final String SLOTS = """
            domain rules;
            Entity Slot short slot { String owner; String kind; int reserve; BigDecimal(12,2) ceiling; String label; Slot[] kids; quantum decimal pieces; }
            Role Row short row, rows { String kind; decimal units; }
            Contract Slip short slip { String giver; String taker; Row[] rows; }
            atomic query findSlots(Slot[]);
            quantum update moveWithin(Slip, Slot[]) {
                for (Row line : slip.rows) {
                    for (Slot source : slots) {
                        for (Slot target : slots) {
                            if (source.owner == slip.giver && target.owner == slip.taker) {
                                source.pieces -> target.pieces : line.units;
                            }
                        }
                    }
                }
            }
            """;

    private static java.util.List<String> bounds(String interval) throws Exception {
        var all = errors(SLOTS + "Scenario serial s(Slip, Slot[]) { transaction { findSlots(slots); moveWithin(slip, slots) bounds { slots.pieces: "
                + interval + "; }; } }");
        return all;
    }

    @Test public void collectionBoundsMayReadEachMembersOwnField() throws Exception {
        for (String interval : java.util.List.of("[slots.reserve, null]", "[null, slots.ceiling]", "[slots.reserve, slots.ceiling]", "[-slots.reserve, null]",
                "[slots.reserve - 5, slots.ceiling + 1]", "[0, null]", "[-5, 10]", "[null, null]", "[slots.reserve > 0 ? slots.reserve : 0, null]",
                "[slots.reserve * 2, slots.ceiling / 2]")) {
            assertEquals(interval, java.util.List.of(), bounds(interval));
        }
    }

    @Test public void collectionBoundsMisuseIsRejected() throws Exception {
        for (String interval : java.util.List.of("[slots.nope, null]",           // the field must exist
                "[slots.label, null]",                                           // and be numeric
                "[null, slots.kids]", "[slots.owner, null]", "[slots.reserve.x, null]",
                "[slip.giver, null]", "[slots.reserve + slots.label, null]")) {
            assertNotEquals(interval, java.util.List.of(), bounds(interval));
        }
    }
}
