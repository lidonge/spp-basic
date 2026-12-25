package com.servpp.lang.lint;

import com.servpp.lang.antlr.AppLexer;
import com.servpp.lang.antlr.AppParser;
import com.servpp.lang.antlr.SppLexer;
import com.servpp.lang.antlr.SppParser;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/** Query-in-loop lint: a query or find inside a loop body is a warning that points to an array query and APP/PHY. */
public class LoopQueryLintTest {
    private static final String DOMAIN = "domain ledger;\n";
    private static final String MODEL = DOMAIN + """
            Entity Entry { int postingNumber; }
            Role Batch { Entry[] entries; int count; }
            atomic query lookup(Entry row);
            atomic query lookupAll(Entry[] rows);
            atomic query locked(Entry row);
            atomic calculate project(Entry row) { row.postingNumber += 1; }
            """;

    @Test public void warnsForQueryAndFindInForAndWhileBodies() {
        var findings = findings(spp(MODEL + """
                atomic calculate perRow(Batch batch) {
                    for (Entry e : batch.entries) { lookup(e); }
                    while (batch.count > 0) { findEntry; batch.count -= 1; }
                    for (int i = 0; i < 3; i++) { if (i > 1) { locked; } }
                }
                """), app("scope { local { repository entry where (postingNumber == row.postingNumber) using records for update locked; } }"));
        assertEquals(findings.toString(), List.of("lookup", "findEntry", "locked"),
                findings.stream().map(f -> f.token().getText()).toList());
        var first = findings.getFirst();
        assertEquals(LoopQueryLint.CODE, first.code());
        assertTrue(first.message(), first.message().contains("inside a for loop") && first.message().contains("array query")
                && first.message().contains("find...by over a set") && first.message().contains("APP/PHY"));
        assertTrue(findings.get(1).message().contains("inside a while loop"));
        assertTrue(DiagnosticPages.explain(LoopQueryLint.CODE).isPresent());
    }

    @Test public void acceptsArrayQueryBeforeTheLoopAndCalculatesInLoops() {
        var findings = findings(spp(MODEL + """
                atomic calculate perRow(Batch batch) {
                    for (Entry e : batch.entries) { project(e); }
                }
                Scenario post(Batch batch, Entry[] rows) {
                    lookupAll(rows);
                    findEntry;
                    perRow;
                }
                """));
        assertTrue(findings.toString(), findings.isEmpty());
    }

    @Test public void aServiceNamedLikeAKeywordIsNotALoop() {
        var findings = findings(spp(MODEL + """
                atomic calculate looped(Batch batch) { if (batch.count > 0) { lookup; } }
                """));
        assertTrue(findings.toString(), findings.isEmpty());
    }

    private static RedundancyLint.Source spp(String text) {
        var parser = new SppParser(new CommonTokenStream(new SppLexer(CharStreams.fromString(text))));
        var tree = parser.program();
        assertEquals(text, 0, parser.getNumberOfSyntaxErrors());
        return new RedundancyLint.Source("ledger.spp", tree);
    }

    private static RedundancyLint.Source app(String rules) {
        var parser = new AppParser(new CommonTokenStream(new AppLexer(CharStreams.fromString(DOMAIN + rules))));
        var tree = parser.program();
        assertEquals(rules, 0, parser.getNumberOfSyntaxErrors());
        return new RedundancyLint.Source("ledger.app", tree);
    }

    private static List<RedundancyLint.Finding> findings(RedundancyLint.Source... sources) {
        var findings = new ArrayList<RedundancyLint.Finding>();
        LoopQueryLint.check(List.of(sources), (source, token, code, message) ->
                findings.add(new RedundancyLint.Finding(source.path(), token, code, message)));
        return findings;
    }
}
