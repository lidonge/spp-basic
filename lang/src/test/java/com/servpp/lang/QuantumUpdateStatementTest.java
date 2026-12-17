package com.servpp.lang;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import java.nio.file.Files;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** A-534: a quantum update holds only transfers, the control flow that selects them, block-local variables and new endpoint rows. */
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

    /** A-536: an amount that reads a position the same update transfers decides the amount from a balance. */
    @Test public void warnsWhenAnAmountReadsAPositionTheUpdateTransfers() throws Exception {
        var domain = compile("""
                quantum update release(Account a, Account b, Hold h) {
                    a.hold -> a.cash : a.hold;
                    h.reserved -> b.cash : h.amount;
                }
                """);
        assertTrue(domain.validateBusinessCalculations().toString(), domain.validateBusinessCalculations().isEmpty());
        var warnings = domain.migrationWarnings();
        assertEquals(warnings.toString(), 1, warnings.stream().filter(w -> w.contains("[QUANTUM_AMOUNT_READS_POSITION]")).count());
        assertTrue(warnings.toString(), warnings.stream().anyMatch(w -> w.contains("a.hold -> a.cash reads a.hold")
                && w.contains("Compute the amount before the transaction")));
    }

    private SppDomain compile(String source) throws Exception {
        var folder = temporary.newFolder().toPath();
        var spp = Files.writeString(folder.resolve("qstmt.spp"), MODEL + source);
        var project = new SppProject();
        new SppCompiler(spp.toFile(), project).compile();
        return project.getSppDomainMap().get("qstmt");
    }
}
