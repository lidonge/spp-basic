package com.servpp.lang.lint;

import com.servpp.lang.antlr.*;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class StringOperatorsLintTest {
    private static List<String> findings(String code, String content) {
        var parser = new SppParser(new CommonTokenStream(new SppLexer(CharStreams.fromString("domain ledger;\n" + content))));
        var tree = parser.program();
        assertEquals(0, parser.getNumberOfSyntaxErrors());
        var found = new ArrayList<String>();
        ReviewLint.check(List.of(new RedundancyLint.Source("t.spp", tree)), (source, token, c, message) -> {
            if (c.equals(code)) found.add(token.getLine() + ":" + token.getText());
        });
        return found;
    }

    private static final String TYPES = "Enum Fault { BAD } Role T { String s; String t; decimal(12,2) amount; int n; boolean ok; }\n";

    @Test public void textNumberNeedsAGuard() {
        assertEquals(List.of("4:#"), findings("SPP_TEXT_NUMBER_UNGUARDED", TYPES + """
                atomic calculate c(T) {
                    T.amount = #T.s;
                    if (T.s.isDigital) { T.amount = #T.s; }
                    T.ok = T.t.isDigital && #T.t > 1;
                    T.n = T.s.isDigital ? #T.s : 0;
                }
                """));
        assertEquals(List.of(), findings("SPP_TEXT_NUMBER_UNGUARDED", TYPES + """
                atomic check v(T) { require(T.s.isDigital, Fault.BAD); }
                atomic calculate c(T) { T.amount = #T.s; }
                """));
        assertEquals(List.of(), findings("SPP_TEXT_NUMBER_UNGUARDED", TYPES + """
                atomic calculate c(T) { { require(T.t.isDigital && T.n > 0, Fault.BAD); T.amount = #T.t; } }
                """));
    }

    @Test public void asciiDigitsGuardsOnlyTheCheckedText() {
        assertEquals(List.of("6:#"), findings("SPP_TEXT_NUMBER_UNGUARDED", TYPES + """
                atomic calculate c(T) {
                    if (T.s.isAsciiDigits) { T.amount = #T.s; }
                    T.ok = T.s.isAsciiDigits && #T.s > 1;
                    T.n = T.s.isAsciiDigits ? #T.t : 0;
                }
                """));
        assertEquals(List.of(), findings("SPP_TEXT_NUMBER_UNGUARDED", TYPES + """
                atomic check v(T) { require(T.s.isAsciiDigits, Fault.BAD); }
                atomic calculate c(T) { T.amount = #T.s; }
                """));
    }

    @Test public void decimalConcatenationWarns() {
        assertEquals(List.of("3:T"), findings("SPP_TEXT_DECIMAL_CONCAT", TYPES + """
                atomic calculate c(T) { T.s = T.t + T.amount; T.s = T.t + T.n; }
                """));
    }
}
