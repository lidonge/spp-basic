package com.servpp.lang;

import com.servpp.lang.models.DomainDeploymentValidator;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import java.nio.file.Files;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * Inside a quantum update, an amount, a condition, a for-each or pick collection, a pick key, or a
 * check(...) reads no quantum position the update does not transfer (directly, through a block-local variable, an
 * alias, a pick or for-each element, a role path or an aggregate). Such a value is read before the transaction and
 * can be stale when the transfers commit.
 */
public class QuantumUntransferredReadTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static final String CODE = "[QUANTUM_AMOUNT_READS_POSITION]";
    private static final String FLAG = "spp.rule.QUANTUM_AMOUNT_READS_POSITION";
    private static final Pattern LOCATION = Pattern.compile("qread\\.spp:\\d+:\\d+ \\[QUANTUM_AMOUNT_READS_POSITION\\]");

    private static final String MODEL = """
            domain qread;
            Role Account { String id; decimal(15,2) limit; quantum decimal(15,2) cash; quantum decimal(15,2) hold; }
            Role Hold { String id; decimal(15,2) amount; quantum decimal(15,2) reserved; }
            Role Slip { String id; decimal(15,2) total; Hold hold; }
            Role Order { String id; Account pay; quantum decimal(15,2) hold; }
            Role Box { String id; Hold[] items; Hold item; }
            const long MINIMUM = 1;
            Enum Side { BUY, SELL }
            Role Copy { String id; decimal(15,2) amount; }
            take Hold as Copy { mapsame; }
            """;
    private static final String ARGS = "(Account a, Account b, Account c, Hold h, Slip slip, Order o, Account[] accounts, Hold[] holds)";

    private List<String> diagnostics(String body) throws Exception {
        return compile("quantum update work" + ARGS + " { " + body + " }", null).validateBusinessCalculations().stream()
                .filter(x -> x.contains(CODE)).toList();
    }

    /** Exactly one diagnostic, at a file:line:col, naming the read and the stale-read reason. */
    private void rejects(String body, String read) throws Exception {
        var found = diagnostics(body);
        assertEquals(body + " -> " + found, 1, found.size());
        String text = found.get(0);
        assertTrue(text, LOCATION.matcher(text).find());
        assertTrue(text, text.contains("reads " + read) || text.contains(", " + read));
        assertTrue(text, text.contains("does not transfer"));
    }

    private void accepts(String body) throws Exception {
        assertEquals(body, List.of(), diagnostics(body));
    }

    @Test public void n1AmountReadsAnUntransferredPosition() throws Exception {
        rejects("a.cash -> b.cash : c.cash;", "c.cash");
    }

    @Test public void n2ConditionReadsAnUntransferredPosition() throws Exception {
        rejects("if (c.cash >= 5) { a.cash -> b.cash : 5; }", "c.cash");
    }

    @Test public void n3BlockLocalFlowsIntoTheAmount() throws Exception {
        rejects("decimal(15,2) x = c.cash; a.cash -> b.cash : x;", "x");
        rejects("decimal(15,2) x = c.cash; decimal(15,2) y = x + 1; a.cash -> b.cash : y;", "y");
        rejects("decimal(15,2) x = 0; x = c.cash * 2; a.cash -> b.cash : x;", "x");
    }

    @Test public void n4BlockLocalFlowsIntoTheCondition() throws Exception {
        rejects("decimal(15,2) x = c.cash; if (x > 5) { a.cash -> b.cash : 5; }", "x");
    }

    @Test public void n5AliasOfAnObject() throws Exception {
        rejects("Hold k = slip.hold; if (k.reserved > 0) { a.cash -> b.cash : 1; }", "k.reserved");
        rejects("Hold k = slip.hold; a.cash -> b.cash : k.reserved;", "k.reserved");
    }

    @Test public void n6PickElements() throws Exception {
        rejects("Account p = accounts[id == slip.id].one; if (p.cash > 0) { a.cash -> b.cash : 1; }", "p.cash");
        rejects("Account p = accounts[id == slip.id].one; Account q = accounts[id == h.id].one; p.cash -> b.cash : q.cash;", "q.cash");
    }

    @Test public void n7ForEachElements() throws Exception {
        rejects("for (Account x : accounts) { if (x.cash > 0) { a.cash -> b.cash : 1; } }", "x.cash");
        rejects("for (Account x : accounts) { x.cash -> b.cash : x.hold; }", "x.hold");
        rejects("for (decimal(15,2) v : accounts.cash) { if (slip.total > 0) { a.cash -> b.cash : 1; } }", "accounts.cash");
    }

    @Test public void n8PickKeyValue() throws Exception {
        rejects("Hold k = holds[id == slip.id && amount == c.cash].one; k.reserved -> a.cash : 1;", "c.cash");
    }

    @Test public void n9AggregatesTernariesAndFunctions() throws Exception {
        rejects("a.cash -> b.cash : accounts.cash.sum;", "accounts.cash.sum");
        rejects("a.cash -> b.cash : c.cash > 1 ? 2 : 1;", "c.cash");
        rejects("a.cash -> b.cash : max(c.cash, 1);", "c.cash");
        rejects("a.cash -> b.cash : c.cash.abs;", "c.cash");
    }

    @Test public void n10RolePath() throws Exception {
        rejects("if (o.pay.cash > 0) { o.hold -> b.cash : 1; }", "o.pay.cash");
    }

    @Test public void n11WhileCondition() throws Exception {
        rejects("while (c.cash > 5) { a.cash -> b.cash : 5; break; }", "c.cash");
    }

    @Test public void n11SwitchCondition() throws Exception {
        rejects("switch (c.cash) { case 1: a.cash -> b.cash : 1; break; }", "c.cash");
    }

    /**
     * A local picked by a filter on a quantum field decides which position moves (FIRST and LAST). A .one filter takes
     * field == value terms only and its keys must be scalar facts (PICK_KEY), so .one cannot select by a quantum field;
     * a quantum key value is n8.
     */
    @Test public void n13EndpointPickedByAQuantumFilter() throws Exception {
        rejects("Account p = accounts[cash > 5].first; p.hold -> b.hold : 1;", "p (cash)");
        rejects("Account p = accounts[cash > 5].last; p.hold -> b.hold : 1;", "p (cash)");
        rejects("Account p = accounts[limit > c.cash].first; p.hold -> b.hold : 1;", "p (c.cash)");
        rejects("Account p = accounts[limit > c.cash].last; b.hold -> p.hold : 1;", "p (c.cash)");
        rejects("Account p = accounts[cash > 5].first; Account q = p; q.hold -> b.hold : 1;", "q (p (cash))");
        rejects("Hold k = holds[reserved > 0].first; k.reserved -> a.cash : 1;", "k (reserved)");
    }

    /** K3: a participant construction is inspected element by element. */
    @Test public void n14ParticipantConstruction() throws Exception {
        rejects("Account p = accounts[cash > 5].first; for (Account x : new Account[]{p, c}) { x.cash -> b.cash : 1; }", "p (cash)");
    }

    /** A fact written in the update relays the quantum value it was given. */
    @Test public void n15FactWrittenInTheUpdateRelaysTheValue() throws Exception {
        rejects("slip.total = c.cash; a.cash -> b.cash : slip.total;", "slip.total (c.cash)");
        rejects("slip.total = c.cash; if (slip.total >= 5) { a.cash -> b.cash : 5; }", "slip.total (c.cash)");
        rejects("decimal(15,2) x = c.cash; slip.total = x; a.cash -> b.cash : slip.total;", "slip.total (x (c.cash))");
        rejects("slip.total = c.cash; a.cash -> b.cash : 1; check(a.cash >= slip.total);", "slip.total (c.cash)");
    }

    @Test public void filterOnAChosenCollection() throws Exception {
        rejects("Hold k = (slip.total > 0 ? holds : holds)[reserved > 0].first; k.reserved -> a.cash : 1;", "k (reserved)");
        rejects("Account p = (slip.total > 0 ? accounts : accounts)[cash > 5].last; p.hold -> b.hold : 1;", "p (cash)");
        rejects("for (Account x : (slip.total > 0 ? accounts : accounts)[cash > 5]) { x.hold -> b.hold : 1; }", "cash");
        rejects("if ((slip.total > 0 ? holds : holds)[reserved > 0].exists) { a.cash -> b.cash : 1; }", "reserved");
        accepts("Hold k = (slip.total > 0 ? holds : holds)[amount > 1].first; k.reserved -> a.cash : 1;");
    }

    @Test public void filterOnAFilteredCollection() throws Exception {
        rejects("Hold k = holds[amount > 1][reserved > 0].first; k.reserved -> a.cash : 1;", "k (reserved)");
        accepts("Hold k = holds[amount > 1][amount < 9].first; k.reserved -> a.cash : 1;");
    }

    @Test public void filtersOnSelectedFieldsAndConstructedCollections() throws Exception {
        for (String source : List.of("boxes[id == slip.id].first.items", "boxes[id == slip.id].last.items",
                "boxes[0].items", "new Hold[]{h}", "boxes[id == slip.id].item",
                "(slip.total > 0 ? holds : null)", "holds.copy", "(holds - h)", "(holds + h)", "(-holds)")) {
            String update = "quantum update work(Account a, Account b, Slip slip, Hold h, Box[] boxes, Hold[] holds) { if ("
                    + source + "[%s > 0].exists) { a.cash -> b.cash : 1; } }";
            var errors = compile(update.formatted("reserved"), null).validateBusinessCalculations();
            assertTrue(source + " -> " + errors, errors.stream().anyMatch(e -> e.contains(CODE) && e.contains("reads reserved, a quantum value")));
            var plain = compile(update.formatted("amount"), null).validateBusinessCalculations();
            assertEquals(source, List.of(), plain);
        }
    }

    @Test public void unknownFilterElementRequiresAnExplicitSource() throws Exception {
        String filter = "if ((slip.total > 0 ? holds : accounts)[amount > 0].exists) { a.cash -> b.cash : 1; }";
        var errors = diagnostics(filter);
        assertEquals(errors.toString(), 1, errors.size());
        String message = errors.getFirst();
        assertTrue(message, message.contains("amount") && message.contains("cannot type") && message.contains("local"));
        String known = "quantum update work(Account a, Account b, Slip slip, Hold[] holds, Account[] accounts, long n) { "
                + "long threshold = 1; if ((slip.total > 0 ? holds : accounts)[n > threshold && slip.id != null "
                + "&& MINIMUM > 0 && Side.BUY != Side.SELL && true].exists) { a.cash -> b.cash : 1; } }";
        var all = compile(known, null).validateBusinessCalculations();
        assertEquals(List.of(), all);
    }

    @Test public void endpointChosenThroughAFact() throws Exception {
        rejects("slip.hold = holds[reserved > 0].first; slip.hold.reserved -> a.cash : 1;", "slip.hold (reserved)");
        rejects("Slip s = slip; s.hold = holds[reserved > 0].first; a.cash -> slip.hold.reserved : 1;", "slip.hold (reserved)");
        rejects("Slip s = slip; slip.hold = holds[reserved > 0].first; s.hold.reserved -> a.cash : 1;", "s.hold (reserved)");
        accepts("slip.hold = holds[amount > 1].first; slip.hold.reserved -> a.cash : 1;");
        accepts("slip.total = c.cash; slip.hold.reserved -> a.cash : 1;");
    }

    @Test public void aliasesRelayFactsInBothDirections() throws Exception {
        rejects("Slip s = slip; s.total = c.cash; a.cash -> b.cash : slip.total;", "slip.total (c.cash)");
        rejects("Slip s = slip; slip.total = c.cash; a.cash -> b.cash : s.total;", "s.total (c.cash)");
        rejects("Slip s = slip; Slip t = s; t.total = c.cash; a.cash -> b.cash : slip.total;", "slip.total (c.cash)");
        rejects("Hold k = h; k = slip.hold; k.amount = c.cash; a.cash -> b.cash : slip.hold.amount;", "slip.hold.amount (c.cash)");
        accepts("Slip s = slip; s.total = 3; a.cash -> b.cash : slip.total;");
        accepts("Hold k = h; k = slip.hold; k.amount = c.cash; a.cash -> b.cash : h.amount;");
        accepts("if (slip.total > 0) { Hold k = h; k.amount = c.cash; } else { Hold k = slip.hold; a.cash -> b.cash : k.amount; }");
    }

    @Test public void loopCarriedFactsReachEarlierReadsOnlyOnce() throws Exception {
        rejects("decimal(15,2) x = 0; decimal(15,2) y = 0; for (Account row : accounts) { "
                + "if (x > 0) { a.cash -> b.cash : 1; } x = y; y = slip.total; slip.total = c.cash; }",
                "x (y (slip.total (c.cash)))");
    }

    @Test public void recursiveAliasWalkConverges() throws Exception {
        var domain = compile("""
                Role Node { String id; Node next; decimal(15,2) total; }
                quantum update work(Account a, Account b, Account c, Node root, Hold[] holds) {
                    Node p = root;
                    for (Hold h : holds) { p.total = c.cash; p = p.next; }
                    a.cash -> b.cash : root.next.next.total;
                }
                """, null);
        var errors = domain.validateBusinessCalculations();
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains(CODE) && e.contains("root.next.next.total (c.cash)")));
    }

    @Test public void selectedAndProjectedQuantumFields() throws Exception {
        for (String read : List.of("holds[0].reserved", "holds[amount > 0].last.reserved",
                "holds[amount > 0].reserved.sum", "(slip.total > 0 ? holds : holds).reserved.sum")) {
            String body = "if (" + read + " > 0) { a.cash -> b.cash : 1; }";
            rejects(body, "Hold.reserved");
            accepts(body.replace("reserved", "amount"));
        }
        rejects("Hold k = holds[amount < holds[0].reserved].first; k.reserved -> a.cash : 1;", "k (Hold.reserved)");
    }

    @Test public void mutuallyExclusiveArmsJoinOnlyAtExit() throws Exception {
        accepts("if (slip.total > 0) { slip.total = c.cash; } else { a.cash -> b.cash : slip.total; }");
        accepts("decimal(15,2) n = 0; if (slip.total > 0) { n = c.cash; } else { a.cash -> b.cash : n; }");
        accepts("Hold k = h; if (slip.total > 0) { k = slip.hold; k.amount = c.cash; a.cash -> b.cash : h.amount; }");
        rejects("Hold k = h; if (slip.total > 0) { k = slip.hold; } else { k = h; } "
                + "k.amount = c.cash; a.cash -> b.cash : slip.hold.amount;", "slip.hold.amount (c.cash)");
        rejects("if (slip.total > 0) { slip.total = c.cash; } a.cash -> b.cash : slip.total;", "slip.total (c.cash)");
        rejects("decimal(15,2) n = 0; if (slip.total > 0) { n = c.cash; } a.cash -> b.cash : n;", "n (c.cash)");
    }

    @Test public void aBranchThatLeavesTheLoopKeepsItsOwnBinding() throws Exception {
        rejects("Hold k = h; for (Account row : accounts) { "
                + "if (slip.total > 0) { k = slip.hold; break; } k = h; } "
                + "k.amount = c.cash; a.cash -> b.cash : slip.hold.amount;", "slip.hold.amount (c.cash)");
    }

    @Test public void aliasReassignedOnOnePathOrAroundALoop() throws Exception {
        rejects("Hold k = h; if (slip.total > 0) { k = slip.hold; } k.amount = c.cash; a.cash -> b.cash : h.amount;", "h.amount (c.cash)");
        rejects("Hold k = h; for (Account x : accounts) { k.amount = c.cash; k = slip.hold; } a.cash -> b.cash : slip.hold.amount;",
                "slip.hold.amount (c.cash)");
    }

    @Test public void p6EndpointsPickedByPlainFactsOrWrittenFromParameters() throws Exception {
        accepts("Account p = accounts[limit > 5].first; p.hold -> b.hold : 1;");
        accepts("Account p = accounts[limit > slip.total].last; p.hold -> b.hold : 1;");
        accepts("slip.total = 3; a.cash -> b.cash : slip.total;");
        accepts("slip.total = h.amount + 1; if (slip.total > 2) { a.cash -> b.cash : slip.total; }");
    }

    @Test public void n12CheckReadsAnUntransferredPosition() throws Exception {
        rejects("a.cash -> b.cash : 1; check(c.cash >= 0);", "c.cash");
        rejects("decimal(15,2) t = c.cash; a.cash -> b.cash : 1; check(a.cash >= t);", "t");
    }

    @Test public void setMembershipAndFilters() throws Exception {
        rejects("if (c.cash in {1, 2}) { a.cash -> b.cash : 1; }", "c.cash");
        rejects("if (accounts[cash > 5].exists) { a.cash -> b.cash : 1; }", "cash");
    }

    @Test public void loopCarriedLocal() throws Exception {
        rejects("decimal(15,2) acc = 0; for (Account x : accounts) { if (acc > 5) { x.cash -> b.cash : 1; } acc = acc + c.cash; }", "acc");
    }

    /** An alias of a transferred position is still a read of a quantum value; the message does not claim which position it is. */
    @Test public void aliasOfATransferredPositionUsesTheNeutralText() throws Exception {
        var found = diagnostics("Account k = a; a.cash -> b.cash : k.cash;");
        assertEquals(found.toString(), 1, found.size());
        String text = found.get(0);
        assertFalse(text, text.contains("also transfers"));
        // the reason is stated as a rule about untransferred positions, never as a claim about k.cash itself
        assertTrue(text, text.contains("reads k.cash, a quantum value"));
        assertTrue(text, text.contains("a position the update does not transfer is neither locked nor sent with the command"));
        assertFalse(text, text.contains("k.cash is not transferred") || text.contains("does not transfer k.cash"));
    }

    /** A read that is both a transferred endpoint and a quantum field is reported once, with the transferred-balance text. */
    @Test public void transferredReadIsReportedOnce() throws Exception {
        var found = diagnostics("a.cash -> b.cash : a.cash;");
        assertEquals(found.toString(), 1, found.size());
        assertTrue(found.get(0), found.get(0).contains("also transfers"));
    }

    @Test public void p1PlainFacts() throws Exception {
        accepts("a.cash -> b.cash : h.amount;");
        accepts("if (h.amount > 1) { a.cash -> b.cash : 1; }");
        accepts("Hold k = holds[id == slip.id].one; if (k.amount > 0) { k.reserved -> a.cash : k.amount; }");
    }

    @Test public void p2ParametersAndRequests() throws Exception {
        accepts("a.cash -> b.cash : slip.total;");
        accepts("if (a.limit > slip.total) { a.cash -> b.cash : a.limit - slip.total; }");
    }

    @Test public void p3CollectionMembers() throws Exception {
        accepts("if (accounts.length > 0) { a.cash -> b.cash : 1; }");
        accepts("if (holds.exists) { a.cash -> b.cash : 1; }");
        accepts("for (Account x : accounts) { x.cash -> b.cash : slip.total; }");
    }

    @Test public void p4CheckOnATransferredPosition() throws Exception {
        accepts("a.cash -> b.cash : 1; check(a.cash >= 0);");
        accepts("a.cash -> b.cash : 1; check(a.cash >= slip.total);");
    }

    @Test public void p5ControlFlowBlockLocalsPicksAndNewEndpointRows() throws Exception {
        accepts("""
                decimal(15,2) left = slip.total;
                for (Account x : accounts) {
                    if (left == 0) { break; }
                    if (x.limit == 0) { continue; }
                    Account source = accounts[id == x.id].one;
                    decimal(15,2) step = min(left, x.limit);
                    source.cash -> b.cash : step;
                    left -= step;
                }
                Hold row = new Hold();
                row.id = slip.id;
                row.amount = slip.total;
                b.cash -> row.reserved : slip.total - left;
                holds += row;
                """);
    }

    /** Sibling blocks may reuse a name with another type or another origin. */
    @Test public void siblingBlocksDoNotShareLocals() throws Exception {
        accepts("if (slip.total > 0) { decimal(15,2) t = c.cash; a.hold -> b.hold : 1; } else { decimal(15,2) t = slip.total; a.cash -> b.cash : t; }");
        accepts("if (slip.total > 0) { Hold k = slip.hold; a.hold -> b.hold : 1; } else { Account k = a; a.cash -> b.cash : k.limit; }");
    }

    /** A quantum read that only feeds a fact write is QUANTUM_UPDATE_STATEMENT's business, not this rule's. */
    @Test public void localThatOnlyFeedsAFactWrite() throws Exception {
        accepts("decimal(15,2) x = c.cash; slip.total = x; a.cash -> b.cash : 1;");
    }

    @Test public void mapsameCopiesArePlainFacts() throws Exception {
        assertEquals(List.of(), compile("quantum update work(Account a, Account b, Copy copy) { a.cash -> b.cash : copy.amount; }", null)
                .validateBusinessCalculations().stream().filter(x -> x.contains(CODE)).toList());
    }

    /** Scopes are restored: the ordinary statement checks that follow see an empty scope. */
    @Test public void scanLeavesTheOrdinaryChecksIntact() throws Exception {
        var errors = compile("quantum update work" + ARGS + " { decimal(15,2) x = c.cash; a.cash -> b.cash : y; }", null).validateBusinessCalculations();
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains("y")));
        var duplicate = compile("quantum update work" + ARGS + " { decimal(15,2) x = 1; decimal(15,2) x = 2; a.cash -> b.cash : x; }", null)
                .validateBusinessCalculations();
        assertTrue(duplicate.toString(), duplicate.stream().anyMatch(e -> e.contains("Duplicate local variable x")));
    }

    /** The migration flag downgrades reads that had a code shape; a read with no code shape stays an error. */
    @Test public void migrationFlagFollowsTheGeneratorShape() throws Exception {
        String previous = System.setProperty(FLAG, "warning");
        try {
            for (String body : List.of(
                    "if (c.cash >= 5) { a.cash -> b.cash : 5; }",
                    "decimal(15,2) x = c.cash; if (x > 5) { a.cash -> b.cash : 5; }",
                    "Hold k = slip.hold; if (k.reserved > 0) { a.cash -> b.cash : 1; }",
                    "Account p = accounts[id == slip.id].one; if (p.cash > 0) { a.cash -> b.cash : 1; }",
                    "for (Account x : accounts) { if (x.cash > 0) { a.cash -> b.cash : 1; } }",
                    "if (o.pay.cash > 0) { o.hold -> b.cash : 1; }")) {
                var domain = compile("quantum update work" + ARGS + " { " + body + " }", null);
                var errors = domain.validateBusinessCalculations().stream().filter(x -> x.contains(CODE)).toList();
                assertEquals(body, List.of(), errors);
                assertTrue(body, domain.migrationWarnings().stream().anyMatch(w -> w.contains(CODE)));
            }
            for (String body : List.of(
                    "Account p = accounts[cash > 5].first; p.hold -> b.hold : 1;",
                    "Hold k = holds[reserved > 0].first; k.reserved -> a.cash : 1;",
                    "Hold k = (slip.total > 0 ? holds : holds)[reserved > 0].first; k.reserved -> a.cash : 1;",
                    "slip.hold = holds[reserved > 0].first; slip.hold.reserved -> a.cash : 1;")) {
                var domain = compile("quantum update work" + ARGS + " { " + body + " }", null);
                assertEquals(body, List.of(), domain.validateBusinessCalculations().stream().filter(e -> e.contains(CODE)).toList());
                assertTrue(body, domain.migrationWarnings().stream().anyMatch(w -> w.contains(CODE) && w.contains("the choice of the endpoint")));
            }
            for (String body : List.of("Slip s = slip; s.total = c.cash; a.cash -> b.cash : slip.total;",
                    "Slip s = slip; slip.total = c.cash; a.cash -> b.cash : s.total;")) {
                var domain = compile("quantum update work" + ARGS + " { " + body + " }", null);
                var errors = domain.validateBusinessCalculations().stream().filter(e -> e.contains(CODE)).toList();
                assertEquals(body, List.of(), errors);
                assertTrue(body, domain.migrationWarnings().stream().anyMatch(w -> w.contains(CODE) && w.contains("the amount of")));
            }
            for (String body : List.of("a.cash -> b.cash : c.cash;", "a.cash -> b.cash : max(c.cash, 1);",
                    "for (Account x : accounts) { x.cash -> b.cash : x.hold; }")) {
                var errors = compile("quantum update work" + ARGS + " { " + body + " }", null).validateBusinessCalculations()
                        .stream().filter(x -> x.contains(CODE)).toList();
                assertEquals(body + " -> " + errors, 1, errors.size());
                assertTrue(errors.get(0), errors.get(0).contains("migration flag does not apply"));
            }
        } finally {
            if (previous == null) System.clearProperty(FLAG); else System.setProperty(FLAG, previous);
        }
    }

    /** Push group members get no exception. */
    @Test public void pushGroupMembersAreCheckedToo() throws Exception {
        var domain = compile("quantum update work" + ARGS + " { if (c.cash > 0) { a.hold -> a.cash : 1; } }",
                "push group G services work; quantumStore values { attribute Account.cash; attribute Account.hold; } ");
        assertTrue(domain.validateBusinessCalculations().toString(), domain.validateBusinessCalculations().stream()
                .anyMatch(x -> x.contains(CODE)));
    }

    private SppDomain compile(String source, String app) throws Exception {
        var folder = temporary.newFolder().toPath();
        var spp = Files.writeString(folder.resolve("qread.spp"), MODEL + source);
        var project = new SppProject();
        new SppCompiler(spp.toFile(), project).compile();
        DomainDeploymentValidator.validateBusinessSources(project);
        if (app != null) new AppCompiler(Files.writeString(folder.resolve("qread.app"), "domain qread; " + app).toFile(), project).compile();
        return project.getSppDomainMap().get("qread");
    }
}
