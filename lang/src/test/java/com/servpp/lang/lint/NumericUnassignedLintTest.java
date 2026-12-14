package com.servpp.lang.lint;

import com.servpp.lang.antlr.*;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class NumericUnassignedLintTest {
    private static List<String> findings(String content) {
        var parser = new SppParser(new CommonTokenStream(new SppLexer(CharStreams.fromString("domain ledger;\n" + content))));
        var tree = parser.program();
        assertEquals(0, parser.getNumberOfSyntaxErrors());
        var found = new ArrayList<String>();
        ReviewLint.check(List.of(new RedundancyLint.Source("t.spp", tree)), (source, token, code, message) -> {
            if (code.equals("SPP_NUMERIC_UNASSIGNED")) found.add(token.getLine() + ":" + token.getText());
        });
        return found;
    }

    private static final String TYPES = "Role Line { decimal(12,2) amount; int n; quantum decimal pieces; String code; }\nRole T { int n; decimal(12,2) total; Line[] lines; }\n";

    @Test public void aNumericLocalReadBeforeAssignmentWarns() {
        assertEquals(List.of("6:sum"), findings(TYPES + """
                atomic calculate c(T) {
                    decimal(12,2) sum;
                    T.total = sum + 1;
                }
                """));
        assertEquals(List.of("6:count"), findings(TYPES + """
                atomic calculate c(T) {
                    int count;
                    count += 1;
                    T.n = count;
                }
                """));
        assertEquals(List.of("6:total"), findings(TYPES + """
                atomic calculate c(T) {
                    int count = 0, total;
                    T.n = total;
                    count = total;
                }
                """));
    }

    @Test public void anAssignmentFirstDoesNotWarn() {
        assertEquals(List.of(), findings(TYPES + """
                atomic calculate c(T) {
                    decimal(12,2) sum;
                    sum = 0;
                    for (Line line : T.lines) { sum += line.amount; }
                    T.total = sum;
                    int n;
                    if (T.n > 0) { n = 1; } else { n = 2; }
                    T.n = n;
                    int m = 3;
                    T.n = m + n;
                    int p;
                    p = p0(T.n);
                }
                """.replace("p = p0(T.n);", "p = T.n + 1;")));
    }

    @Test public void aFreshObjectsNumericFieldReadBeforeAssignmentWarns() {
        assertEquals(List.of("7:line"), findings(TYPES + """
                atomic calculate c(T) {
                    Line line = new Line();
                    line.n = 1;
                    T.total = line.amount;
                }
                """));
        assertEquals(List.of(), findings(TYPES + """
                atomic calculate c(T) {
                    Line line = new Line();
                    line.amount = T.total;
                    line.n = line.n0();
                }
                """.replace("line.n = line.n0();", "line.code = \"x\";")));
        // quantum fields start at 0 by design, and an object read from elsewhere is not fresh
        assertEquals(List.of(), findings(TYPES + """
                atomic calculate c(T) {
                    Line line = new Line();
                    T.total = line.pieces;
                }
                atomic calculate d(T) {
                    T.total = T.lines.first.amount;
                }
                """));
    }

    @Test public void aForEachVariableIsAssignedByTheLoop() {
        String types = TYPES.replace("Line[] lines;", "Line[] lines; int[] orders; decimal(12,2)[] amounts;");
        assertEquals(List.of(), findings(types + """
                atomic calculate c(T) {
                    for (int n : T.orders) { T.total += n; }
                    for (decimal(12,2) a : T.amounts) { T.total += a - 1; }
                }
                """));
        // a plain numeric local declared next to a loop still warns
        assertEquals(List.of("7:m"), findings(types + """
                atomic calculate c(T) {
                    for (int n : T.orders) { T.total += n; }
                    int m;
                    T.n = m;
                }
                """));
    }
}
