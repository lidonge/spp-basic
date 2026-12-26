package com.servpp.lang;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import java.nio.file.Files;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** a quantum update holds only transfers, the control flow that selects them, block-local variables and new endpoint rows. */
public class QuantumUpdateStatementTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String MODEL = """
            domain qstmt;
            Enum Status { OK, LOW }
            Role Account { String id; quantum decimal(15,2) cash; quantum decimal(15,2) hold; }
            Role Line { String id; String owner; decimal(15,2) units; }
            Role Slip { String id; Line[] lines; decimal(15,2) total; }
            Role Hold { String id; String owner; decimal(15,2) amount; quantum decimal(15,2) reserved; }
            Role Outcome { Status status; decimal(15,2) moved; Line[] lines; }
            """;

    @Test public void acceptsTransfersControlFlowBlockLocalsPicksAndNewEndpointRows() throws Exception {
        var errors = compile("""
                quantum update move(Slip slip, Account[] accounts, Account bank, Hold[] holds) {
                    decimal(15,2) left = slip.total;
                    int count = 0;
                    for (Line line : slip.lines) {
                        if (left == 0) { break; }
                        if (line.units == 0) { continue; }
                        Account source = accounts[id == line.owner].one;
                        decimal(15,2) step = min(left, line.units);
                        source.cash -> bank.cash : step;
                        left -= step;
                        count += 1;
                    }
                    Hold row = new Hold();
                    row.id = slip.id;
                    row.amount = slip.total;
                    bank.cash -> row.reserved : slip.total - left;
                    holds += row;
                }
                """).validateBusinessCalculations();
        assertTrue(errors.toString(), errors.stream().noneMatch(e -> e.contains("QUANTUM_UPDATE_STATEMENT")));
    }

    @Test public void rejectsEveryOtherStatement() throws Exception {
        String previous = System.setProperty("spp.rule.QUANTUM_UPDATE_STATEMENT", "error");
        try {
            rejectsEveryOtherStatementWhenStrict();
        } finally {
            if (previous == null) System.clearProperty("spp.rule.QUANTUM_UPDATE_STATEMENT");
            else System.setProperty("spp.rule.QUANTUM_UPDATE_STATEMENT", previous);
        }
    }

    /** Default (until the corpus is migrated): the same statements are a migration warning, not an error. */
    @Test public void defaultSeverityIsAMigrationWarning() throws Exception {
        var domain = compile("quantum update work(Account a, Account b, Outcome outcome) { a.cash -> b.cash : 1; outcome.status = Status.OK; }");
        var errors = domain.validateBusinessCalculations();
        assertTrue(errors.toString(), errors.stream().noneMatch(e -> e.contains("QUANTUM_UPDATE_STATEMENT")));
        assertTrue(domain.migrationWarnings().stream().anyMatch(w -> w.contains("[QUANTUM_UPDATE_STATEMENT]")));
    }

    private void rejectsEveryOtherStatementWhenStrict() throws Exception {
        for (String statement : List.of(
                "outcome.status = Status.OK;",                 // report write
                "outcome.moved += 1;",                         // report accumulation
                "slip.total = 0;",                             // request write
                "a.hold -> b.hold : 1; a.id = \"x\";",          // entity fact
                "outcome.lines += {id: \"x\"};",                // appended line
                "Line l = new Line(); l.id = \"x\"; outcome.lines += l;")) {  // new row that is not an endpoint
            var errors = compile("quantum update work(Account a, Account b, Slip slip, Outcome outcome) { a.cash -> b.cash : 1; "
                    + statement + " }").validateBusinessCalculations();
            assertTrue(statement + " -> " + errors, errors.stream().anyMatch(e -> e.contains("[QUANTUM_UPDATE_STATEMENT]")
                    && e.contains("Move it before the update")));
        }
    }

    private static final String ARGS = "(Account a, Account b, Account c, Hold h, Slip slip)";

    private List<String> amountErrors(String body) throws Exception {
        return compile("quantum update work" + ARGS + " { " + body + " }").validateBusinessCalculations().stream()
                .filter(x -> x.contains("[QUANTUM_AMOUNT_READS_POSITION]")).toList();
    }

    /** an amount that reads a position the same update transfers is a compile error. */
    @Test public void rejectsAnAmountThatReadsATransferredPosition() throws Exception {
        var errors = amountErrors("a.hold -> a.cash : a.hold; h.reserved -> b.cash : h.amount;");
        assertEquals(errors.toString(), 1, errors.size());
        assertTrue(errors.toString(), errors.get(0).contains("a.hold -> a.cash") && errors.get(0).contains("reads a.hold")
                && errors.get(0).contains("snapshot") && errors.get(0).contains("before `transaction {`"));
    }

    @Test public void followsBlockLocalVariables() throws Exception {
        assertEquals(1, amountErrors("decimal(15,2) x = a.cash; a.cash -> b.cash : x;").size());
        assertEquals(1, amountErrors("decimal(15,2) x = 0; x = a.cash * 2; a.cash -> b.cash : x;").size());
        assertEquals(1, amountErrors("decimal(15,2) x = a.cash; decimal(15,2) y = x + 1; a.cash -> b.cash : y;").size());
    }

    @Test public void rejectsControlFlowConditionsReadingTransferredPositions() throws Exception {
        assertEquals(1, amountErrors("if (a.cash > 5) { a.cash -> b.cash : 5; }").size());
        assertEquals(1, amountErrors("decimal(15,2) x = a.cash; if (x > 5) { a.cash -> b.cash : 5; }").size());
        assertEquals(1, amountErrors("while (a.cash > 5) { a.cash -> b.cash : 5; break; }").size());
    }

    /** Reading a quantum position the update does not transfer is the same error; facts and parameters are fine. */
    @Test public void acceptsReadsOfFactsAndParameters() throws Exception {
        assertEquals(1, amountErrors("a.cash -> b.cash : c.cash;").size());
        assertEquals(2, amountErrors("decimal(15,2) x = c.cash; if (x > 5) { a.cash -> b.cash : x; }").size()); // the condition and the amount
        assertEquals(List.of(), amountErrors("a.cash -> b.cash : slip.total; if (slip.total > 1) { a.hold -> b.hold : h.amount; }"));
    }

    /** Owner 12-17: no push-group exception. */
    @Test public void pushGroupMembersAreCheckedToo() throws Exception {
        var domain = compile("quantum update work" + ARGS + " { a.hold -> a.cash : a.hold; }",
                "push group G services work; quantumStore values { attribute Account.cash; attribute Account.hold; } ");
        assertTrue(domain.validateBusinessCalculations().toString(), domain.validateBusinessCalculations().stream()
                .anyMatch(x -> x.contains("[QUANTUM_AMOUNT_READS_POSITION]")));
    }

    @Test public void migrationFlagKeepsAWarning() throws Exception {
        String previous = System.setProperty("spp.rule.QUANTUM_AMOUNT_READS_POSITION", "warning");
        try {
            var domain = compile("quantum update work" + ARGS + " { a.hold -> a.cash : a.hold; }");
            assertTrue(domain.validateBusinessCalculations().toString(), domain.validateBusinessCalculations().isEmpty());
            assertTrue(domain.migrationWarnings().stream().anyMatch(w -> w.contains("[QUANTUM_AMOUNT_READS_POSITION]")));
        } finally {
            if (previous == null) System.clearProperty("spp.rule.QUANTUM_AMOUNT_READS_POSITION");
            else System.setProperty("spp.rule.QUANTUM_AMOUNT_READS_POSITION", previous);
        }
    }

    private SppDomain compile(String source) throws Exception { return compile(source, null); }

    private SppDomain compile(String source, String app) throws Exception {
        var folder = temporary.newFolder().toPath();
        var spp = Files.writeString(folder.resolve("qstmt.spp"), MODEL + source);
        var project = new SppProject();
        new SppCompiler(spp.toFile(), project).compile();
        if (app != null) new AppCompiler(Files.writeString(folder.resolve("qstmt.app"), "domain qstmt; " + app).toFile(), project).compile();
        return project.getSppDomainMap().get("qstmt");
    }
}
