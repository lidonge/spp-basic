package com.servpp.lang;

import com.servpp.lang.models.*;
import java.nio.file.Files;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/** The bounded, sequential scenario loop: form, bound, body, quantum, transaction modes and the dependency rule. */
public class ScenarioLoopTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static final String MODEL = """
            domain loops;
            const int MAXIMUM_ITEMS = 3;
            const decimal LIMIT = 100;
            const long LONG_MAX = 3;
            Enum Rej { BAD_CLASS, BAD_ACCOUNT, OVER_LIMIT, BAD_SLOT, BAD_CONFIG }
            Entity Account { String code; String status; decimal balance; quantum long cash; }
            Entity Config { String id; String mode; }
            Entity Link { String id; String next; }
            Entity Record { String id; String note; }
            Role ItemInput { String code; String account; decimal amount; String kind; }
            Role Reply { String account; boolean valid; boolean needsMapping; }
            Role Cursor { String nextKey; boolean ended; }
            Role Total { decimal sum; }
            Role Current { String account; String code; }
            Role Results { int count; }
            Role Plan { ItemInput[][] grid; ItemInput only; }
            Contract Request { String id; ItemInput[] lines; }
            take ItemInput as Account { String code = account; }
            take Cursor as Link { String id = nextKey; }
            atomic query classifyItem(ItemInput slot, Reply reply);
            atomic check checkItemClass(Reply reply) { require(reply.valid, Rej.BAD_CLASS); }
            atomic calculate mapItemAccount(ItemInput slot, Reply reply) { reply.account = slot.account; }
            atomic query readItemAccount(ItemInput slot, Account account);
            atomic query readAccountFor(Reply reply, Account account);
            atomic check checkItemAccount(Account account) { require(account.status == "A", Rej.BAD_ACCOUNT); }
            atomic calculate keepItemResult(ItemInput slot, Results results) { results.count = results.count + 1; }
            atomic check checkSlot(ItemInput slot) { require(slot.amount > 0, Rej.BAD_SLOT); }
            atomic calculate addToTotal(ItemInput slot, Total total) { total.sum = total.sum + slot.amount; }
            atomic check checkLimit(Total total) { require(total.sum <= LIMIT, Rej.OVER_LIMIT); }
            atomic calculate noteEnd(ItemInput slot, Cursor cursor) { if (slot.account == "") { cursor.ended = true; } }
            atomic calculate copyItem(ItemInput slot, Current current) { current.account = slot.account; current.code = slot.code; }
            atomic query readCurrent(Current current, Account account);
            atomic calculate fixSlot(ItemInput slot) { slot.account = "X"; }
            atomic query readConfig(Config config);
            atomic check checkConfig(Config config) { require(config.mode == "ON", Rej.BAD_CONFIG); }
            atomic calculate advance(Cursor cursor, Link link) { cursor.nextKey = link.next; }
            atomic update saveAccount(Account account);
            quantum update move(Account from, Account to) { from.cash -> to.cash : 1; }
            """;

    private SppDomain compile(String scenarios) throws Exception {
        var file = temporary.newFolder().toPath().resolve("loops.spp");
        Files.writeString(file, MODEL + scenarios);
        var project = new SppProject();
        new SppCompiler(file.toFile(), project).compile();
        return project.getSppDomainMap().get("loops");
    }

    private List<String> errors(String scenarios) throws Exception {
        return compile(scenarios).validateSppDeclarations().stream().filter(e -> e.contains("SPP_SCENARIO_LOOP")).toList();
    }

    private void accepted(String scenarios) throws Exception {
        var errors = errors(scenarios);
        assertTrue(errors.toString(), errors.isEmpty());
    }

    private void rejected(String code, String scenarios, String... fragments) throws Exception {
        var errors = errors(scenarios);
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.startsWith("[" + code + "]")
                && java.util.Arrays.stream(fragments).allMatch(e::contains)));
    }

    private static final String CHECKED_BODY = """
                classifyItem(slot, reply);
                checkItemClass;
                if (reply.needsMapping) { mapItemAccount(slot, reply); }
                readAccountFor(reply, account);
                checkItemAccount;
                keepItemResult(slot, results);
            """;

    private static String scenario(String body) {
        return "Scenario run(Request req, ItemInput[] slots, Reply reply, Account account, Results results, Total total,"
                + " Cursor cursor, Current current, Config config, Link link) {\n" + body + "\n}\n";
    }

    private static String loop(String body) {
        return scenario("for (slot : slots, max 20) {\n" + body + "\n}");
    }

    // ---------------------------------------------------------------------------------------------------------- positive

    @Test public void businessEnumsCannotImpersonateALoopRefusal() throws Exception {
        String code = "SCENARIO_LOOP_BOUND_EXCEEDED";
        for (String member : List.of(code, code + ": \"local\"", "LOCAL: \"" + code + "\"",
                "LOCAL: \"local\", \"" + code + "\"")) {
            var file = temporary.newFolder().toPath().resolve("problem.spp");
            Files.writeString(file, "domain demo; Enum Problem { " + member + " }");
            var project = new SppProject();
            new SppCompiler(file.toFile(), project).compile();
            var errors = project.getSppDomainMap().get("demo").validateSppDeclarations();
            assertTrue(member + " " + errors, errors.stream().anyMatch(error ->
                    error.contains("Problem") && error.contains(code) && error.contains("reserved")));
        }
    }

    @Test public void migrationWarningsCannotAllowAReservedRejectionLiteral() throws Exception {
        String property = "spp.rule.require-enum";
        String previous = System.getProperty(property);
        try {
            System.setProperty(property, "warning");
            var missing = new java.util.ArrayList<String>();
            for (String code : List.of(ScenarioLoopRules.BOUND_EXCEEDED, "\\123CENARIO_LOOP_BOUND_EXCEEDED")) {
                String body = "{ require(slot.amount > 0, \"" + code + "\"); }";
                var spp = rejectionFixture("atomic check verifyItem(ItemInput slot) " + body);
                if (!reserved(spp.validateAppDeclarations(), ".spp")) missing.add("SPP " + code);

                var app = rejectionFixture("atomic check verifyItem(ItemInput slot);");
                var file = temporary.newFolder().toPath().resolve("loops.app");
                Files.writeString(file, "domain loops; services { verifyItem " + body + " }");
                new AppCompiler(file.toFile(), app.getProject()).compile();
                if (!reserved(app.validateAppDeclarations(), ".app")) missing.add("APP " + code);
            }
            assertEquals(List.of(), missing);
        } finally {
            if (previous == null) System.clearProperty(property);
            else System.setProperty(property, previous);
        }
    }

    private SppDomain rejectionFixture(String service) throws Exception {
        var file = temporary.newFolder().toPath().resolve("loops.spp");
        Files.writeString(file, "domain loops; Role ItemInput { int amount; } " + service);
        var project = new SppProject();
        new SppCompiler(file.toFile(), project).compile();
        return project.getDomain("loops");
    }

    private static boolean reserved(List<String> errors, String extension) {
        return errors.stream().anyMatch(error -> error.contains(extension)
                && error.contains("reserved") && error.contains(ScenarioLoopRules.BOUND_EXCEEDED));
    }

    @Test public void minimalLoopConstBoundAndFieldHeader() throws Exception {
        accepted(loop(CHECKED_BODY));
        accepted(scenario("for (slot : slots, max MAXIMUM_ITEMS) {\n" + CHECKED_BODY + "}"));
        accepted(scenario("for (slot : req.lines, max MAXIMUM_ITEMS) {\n" + CHECKED_BODY + "}"));
        var domain = compile(scenario("for (slot : req.lines, max MAXIMUM_ITEMS) {\n" + CHECKED_BODY + "}"));
        domain.validateSppDeclarations();
        var loop = (LoopBlock) firstLoop(((SppScenario) domain.getSppClass("Run")).getServiceBody().getSppServiceCallList());
        assertEquals(3, loop.getMaximum());
        assertEquals("ItemInput", loop.getElement().getType().getName());
        assertEquals("req.lines", loop.getCollectionPath());
    }

    static IServiceBodyStatement firstLoop(List<IServiceBodyStatement> statements) {
        if (statements == null) return null;
        for (var statement : statements) {
            if (statement instanceof LoopBlock) return statement;
            if (statement instanceof ServiceBaseBody body) {
                var found = firstLoop(body.getSppServiceCallList());
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test public void placementsInIfSerialTransactionAndReadonly() throws Exception {
        accepted(scenario("if (req.id != \"\") { for (slot : slots, max 20) {\n" + CHECKED_BODY + "} }"));
        accepted(scenario("serial { for (slot : slots, max 20) {\n" + CHECKED_BODY + "} }"));
        accepted(scenario("transaction { for (slot : slots, max 20) {\n" + CHECKED_BODY + " saveAccount; } }"));
        accepted("readonly " + loop(CHECKED_BODY));
        accepted(scenario("checkSlot(slots) { for (slot : slots, max 20) {\n" + CHECKED_BODY + "} };").replace("checkSlot(slots)", "checkItemClass"));
    }

    @Test public void guardedCheckIdentifyAndKeyedReadInTheBody() throws Exception {
        accepted(loop("classifyItem(slot, reply); checkItemClass { readAccountFor(reply, account); }; keepItemResult(slot, results);"));
        accepted(loop("classifyItem(slot, reply); identify(reply); readAccountFor(reply, account); checkItemAccount;"));
        accepted(loop("findAccount by slot; identify(account); keepItemResult(slot, results);"));
    }

    @Test public void identifyOfTheLoopVariableIsRejected() throws Exception {
        rejected(ScenarioLoopRules.BODY, loop("identify(slot); classifyItem(slot, reply); checkItemClass; readAccountFor(reply, account);"),
                "identify(slot) names the loop variable");
    }

    // ---------------------------------------------------------------------------------------------------------- read or check

    @Test public void aLoopWithoutReadOrCheckIsRejected() throws Exception {
        // only calculations: a calculate loop says it once
        rejected(ScenarioLoopRules.BODY, loop("keepItemResult(slot, results);"), "holds no read and no check",
                "array update", "loop in a calculate");
        rejected(ScenarioLoopRules.BODY, loop("if (slot.kind == \"A\") { addToTotal(slot, total); }"), "holds no read and no check");
        // only writes: an array update says it once
        rejected(ScenarioLoopRules.BODY, scenario("transaction { for (slot : slots, max 20) { saveAccount; } }"),
                "holds no read and no check", "array update");
        // a check (or a read) is enough
        accepted(loop("checkSlot(slot); keepItemResult(slot, results);"));
        accepted(loop("noteEnd(slot, cursor); if (!cursor.ended) { readItemAccount(slot, account); }"));
    }

    // ---------------------------------------------------------------------------------------------------------- request inputs

    @Test public void theCollectionIsTheRequestInputNotTheLoopVariable() throws Exception {
        for (String header : new String[]{"slots", "req.lines"}) {
            var domain = compile(scenario("for (slot : " + header + ", max 20) {\n" + CHECKED_BODY + "}"));
            assertTrue(domain.validateSppDeclarations().stream().filter(e -> e.contains("SPP_SCENARIO_LOOP")).toList().isEmpty());
            var inputs = com.servpp.lang.models.app.expr.ParticipantFactFlow.requestInputs((SppScenario) domain.getSppClass("Run"));
            assertTrue(header + " " + inputs, com.servpp.lang.models.app.expr.ParticipantFactFlow.requires(inputs, header));
            assertTrue(header + " " + inputs, inputs.stream().noneMatch(path -> path.equals("slot") || path.startsWith("slot.")));
        }
    }

    @Test public void loopVariableConditionsAreValidated() throws Exception {
        accepted(loop("if (slot.kind == \"A\") { classifyItem(slot, reply); checkItemClass; readAccountFor(reply, account); }"));
        var errors = compile(loop("if (slot.missing == \"A\") { keepItemResult(slot, results); }")).validateSppDeclarations();
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains("slot.missing")));
    }

    // ---------------------------------------------------------------------------------------------------------- form

    @Test public void boundIsRequiredConstantAndPositive() throws Exception {
        rejected(ScenarioLoopRules.BOUND, scenario("for (slot : slots) { keepItemResult(slot, results); }"));
        rejected(ScenarioLoopRules.BOUND, scenario("for (slot : slots, max 0) { keepItemResult(slot, results); }"), "got 0");
        rejected(ScenarioLoopRules.BOUND, scenario("for (slot : slots, max -1) { keepItemResult(slot, results); }"), "got -1");
        rejected(ScenarioLoopRules.BOUND, scenario("for (slot : slots, max n) { keepItemResult(slot, results); }"), "got n");
        rejected(ScenarioLoopRules.BOUND, scenario("for (slot : slots, max LIMIT) { keepItemResult(slot, results); }"));
        rejected(ScenarioLoopRules.BOUND, scenario("for (slot : slots, max LONG_MAX) { keepItemResult(slot, results); }"));
    }

    @Test public void oneFormOneOneDimensionalCollectionNoClash() throws Exception {
        rejected(ScenarioLoopRules.FORM, scenario("for (ItemInput slot : slots, max 20) { keepItemResult(slot, results); }"),
                "the element type comes from slots");
        rejected(ScenarioLoopRules.FORM, scenario("for (slot : slots[kind == \"A\"], max 20) { keepItemResult(slot, results); }"));
        rejected(ScenarioLoopRules.FORM, scenario("for (slot : reply, max 20) { keepItemResult(slot, results); }"));
        rejected(ScenarioLoopRules.FORM, "Scenario run(Plan plan, Results results) { for (slot : plan.grid, max 20) { keepItemResult(slot, results); } }");
        rejected(ScenarioLoopRules.FORM, scenario("for (reply : slots, max 20) { keepItemResult(reply, results); }"), "already in scope");
        rejected(ScenarioLoopRules.FORM, scenario("parallel { for (slot : slots, max 20) { keepItemResult(slot, results); } }"), "sequential");
    }

    @Test public void bodyHoldsOnlyCallsAndIf() throws Exception {
        rejected(ScenarioLoopRules.BODY, loop("transaction { saveAccount; }"), "not transaction");
        rejected(ScenarioLoopRules.BODY, loop("serial { keepItemResult(slot, results); }"), "not serial");
        rejected(ScenarioLoopRules.BODY, loop("parallel { keepItemResult(slot, results); }"), "not parallel");
        rejected(ScenarioLoopRules.BODY, loop("for (other : slots, max 2) { keepItemResult(other, results); }"), "nested for");
        rejected(ScenarioLoopRules.BODY, loop("if (slot.kind == \"A\") { transaction { saveAccount; } }"), "not transaction");
        rejected(ScenarioLoopRules.BODY, loop("checkSlot(slot) { serial { keepItemResult(slot, results); } };"), "not serial");
    }

    @Test public void whileStaysASyntaxError() {
        assertThrows(java.io.IOException.class, () -> compile(scenario("while (true) { keepItemResult(slot, results); }")));
    }

    @Test public void implicitCallNeedingTheLoopVariableGetsAHint() throws Exception {
        var errors = compile(loop("checkSlot;")).validateSppDeclarations();
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.contains("Participant binding missing or ambiguous")
                && e.contains("Pass the loop variable explicitly: checkSlot(slot, ...)")));
    }

    // ---------------------------------------------------------------------------------------------------------- quantum

    @Test public void quantumStaysOutOfLoopsAndTheirTransactions() throws Exception {
        rejected(ScenarioLoopRules.QUANTUM, "Scenario pay(ItemInput[] slots, Account account, Account other, Reply reply) {"
                + " transaction { for (slot : slots, max 20) { move(account, other) bounds { account.cash: [0, null]; }; } } }", "move");
        rejected(ScenarioLoopRules.QUANTUM, "Scenario pay(ItemInput[] slots, Account account, Account other, Reply reply) {"
                + " transaction { for (slot : slots, max 20) { classifyItem(slot, reply); checkItemClass; }"
                + " move(account, other) bounds { account.cash: [0, null]; }; } }", "shares a transaction");
        accepted("Scenario pay(ItemInput[] slots, Account account, Account other, Reply reply) {"
                + " for (slot : slots, max 20) { classifyItem(slot, reply); checkItemClass; }"
                + " transaction { move(account, other) bounds { account.cash: [0, null]; }; } }");
    }

    // ---------------------------------------------------------------------------------------------------------- dependency

    @Test public void dependencyTable() throws Exception {
        String independent = ScenarioLoopRules.INDEPENDENT_READ;
        // rejected: no D1, no exit
        rejected(independent, loop("readItemAccount(slot, account);"), "readItemAccount");
        // rejected: the exit is not read-derived (it checks only the element)
        rejected(independent, loop("checkSlot(slot); readItemAccount(slot, account);"), "readItemAccount");
        // accepted: D2 (a check on the item read stops the next read)
        accepted(loop("classifyItem(slot, reply); checkItemClass; readAccountFor(reply, account); checkItemAccount;"));
        // accepted: D2 via carried total.*
        accepted(loop("addToTotal(slot, total); checkLimit; readItemAccount(slot, account);"));
        // accepted: D1, the conditional write of cursor.ended reaches the guard of the next item
        accepted(loop("noteEnd(slot, cursor); if (!cursor.ended) { readItemAccount(slot, account); }"));
        // rejected: the must-write kills; the element laundered through a calculate
        rejected(independent, loop("copyItem(slot, current); readCurrent(current, account);"), "readCurrent");
        // the loop variable is a new element each item
        rejected(independent, loop("readItemAccount(slot, account); if (account.status == \"X\") { fixSlot(slot); }"), "readItemAccount");
        // a read that returns the same row each item vouches for nothing
        var c5 = errors(loop("readConfig(config); checkConfig; readItemAccount(slot, account);"));
        assertTrue(c5.toString(), c5.stream().anyMatch(e -> e.contains("reads readConfig")));
        assertTrue(c5.toString(), c5.stream().anyMatch(e -> e.contains("reads readItemAccount")));
        // a provider query whose implementation is not visible reads and may write all its arguments
        accepted(loop("classifyItem(slot, reply); checkItemClass; readAccountFor(reply, account);"));
        // identify reads its target
        accepted(loop("classifyItem(slot, reply); identify(reply); readAccountFor(reply, account);"));
        accepted(loop("readItemAccount(slot, account); identify(account); keepItemResult(slot, results);"));
        accepted(loop("readItemAccount(slot, account); if (account) { keepItemResult(slot, results); } else { checkItemAccount; }"));
        // a plain read that misses keeps the previous row: no certain write
        var effects = com.servpp.lang.models.app.expr.ParticipantFactFlow.effects(compile(loop("findAccount by slot;")),
                firstCall(compile(loop("findAccount by slot;")), "findAccount"));
        assertTrue(effects.toString(), effects.mustWrites().stream().noneMatch(path -> path.equals("account")));
    }

    static SppServiceCall firstCall(SppDomain domain, String callee) {
        domain.validateSppDeclarations();
        for (var call : ScenarioLoopRules.calls(((SppScenario) domain.getSppClass("Run")).getServiceBody().getSppServiceCallList()))
            if (call.getCallee() != null && call.getCallee().getFuncName().equals(callee)) return call;
        throw new AssertionError(callee);
    }

    // ---------------------------------------------------------------------------------------------------------- with APP keys

    private List<String> appErrors(String scenarios) throws Exception {
        var folder = temporary.newFolder().toPath();
        var spp = folder.resolve("keys.spp");
        Files.writeString(spp, MODEL + scenarios);
        var project = new SppProject();
        new SppCompiler(spp.toFile(), project).compile();
        var app = folder.resolve("keys.app");
        Files.writeString(app, """
                domain loops;
                tables entities {
                    table ACCOUNTS(Account) { primarykey(Account.code); }
                    table CONFIGS(Config) { primarykey(Config.id); }
                    table LINKS(Link) { primarykey(Link.id); }
                    table RECORDS(Record) { primarykey(Record.id); }
                }
                scope { local {} }
                phy { repository records { adapter jdbcObjectRepository; config default = true;
                    config datasourceUrl = "jdbc:h2:mem:loops"; config driverClassName = "org.h2.Driver"; } }
                """);
        new AppCompiler(app.toFile(), project).compile();
        return project.getDomain("loops").validateAppDeclarations().stream().filter(e -> e.contains("SPP_SCENARIO_LOOP")).toList();
    }

    @Test public void primaryKeyReadsDoNotCarryThemselvesButAWalkDoes() throws Exception {
        // a read keyed outside the loop carries only its own unchanged key: rejected
        var self = appErrors("Scenario run(ItemInput[] slots, Record record, Results results) { for (slot : slots, max 20) { findRecord; keepItemResult(slot, results); } }");
        assertTrue(self.toString(), self.stream().anyMatch(e -> e.contains(ScenarioLoopRules.INDEPENDENT_READ) && e.contains("findRecord")));
        // D1: a next-key walk; the key of each read comes from the row the previous item read
        var walk = appErrors("Scenario run(ItemInput[] slots, Cursor cursor, Link link) { for (slot : slots, max 20) { findLink by cursor; advance(cursor, link); } }");
        assertTrue(walk.toString(), walk.isEmpty());
        // a visible keyed read: the same row each item
        var config = appErrors("Scenario run(ItemInput[] slots, Config config, Account account) { for (slot : slots, max 20) { findConfig; checkConfig; readItemAccount(slot, account); } }");
        assertTrue(config.toString(), config.stream().anyMatch(e -> e.contains("reads findConfig")));
    }

    // ---------------------------------------------------------------------------------------------------------- transaction modes

    private static final String MODES = """
            domain rules;
            Enum Fault { BAD }
            Role Values { decimal amount; }
            atomic update write(Values v);
            atomic update first(Values v);
            atomic update second(Values v);
            atomic check checkItem(Values item) { require(item.amount > 0, Fault.BAD); }
            """;

    private SppDomain modes(String scenario, String app) throws Exception {
        var folder = temporary.newFolder().toPath();
        var spp = folder.resolve("rules.spp");
        Files.writeString(spp, MODES + scenario);
        var project = new SppProject();
        new SppCompiler(spp.toFile(), project).compile();
        var file = folder.resolve("rules.app");
        Files.writeString(file, "domain rules; " + app);
        new AppCompiler(file.toFile(), project).compile();
        return project.getSppDomainMap().get("rules");
    }

    private static final String ONE = "Scenario save(Values[] items, Values v) { transaction { for (item : items, max 3) { checkItem(item); write(v); } } }";
    private static final String TWO = "Scenario save(Values[] items, Values v) { transaction { for (item : items, max 3) { checkItem(item); first(v); } second(v); } }";

    private static void loopModeRejected(SppDomain domain, String mode) {
        var errors = domain.validateDeclaredTransactionGroups();
        assertTrue(errors.toString(), errors.stream().anyMatch(e -> e.startsWith("[" + ScenarioLoopRules.BODY + "]")
                && e.contains("Scenario save") && e.contains("scenario loop over items") && e.contains("in a " + mode + " transaction")));
    }

    @Test public void loopsRunOnlyInLocalXaAndAtTransactions() throws Exception {
        loopModeRejected(modes(ONE, "scope { local { saga resource(store) write; checkItem; save; } }"), "SAGA");
        loopModeRejected(modes(ONE, "transactions { default at resource store; } scope { local { saga resource(store) write; checkItem; save; } }"), "SAGA");
        loopModeRejected(modes(ONE, "scope { local { tcc resource(store) write; checkItem; save; } }"), "TCC");
        var mixed = modes(TWO, "transactions { default at resource one; } scope { local { at resource(one) first;"
                + " saga resource(two) second; checkItem; save; } }");
        loopModeRejected(mixed, "SAGA");
        // and the generator, should a caller skip validation, refuses the form instead of emitting it
        var failure = assertThrows(IllegalStateException.class, () -> ((SppService) mixed.getSppClass("Save")).getScenarioBodyJava());
        assertTrue(failure.getMessage(), failure.getMessage().contains("NGR_TRANSACTION_FORM_UNSUPPORTED")
                && failure.getMessage().contains("scenario loop"));
        for (String app : new String[]{"scope { local { at resource(store) write; checkItem; save; } }",
                "transactions { default at resource store; } scope { local { at resource(store) write; checkItem; save; } }",
                "scope { local { write; checkItem; save; } }"}) {
            var errors = modes(ONE, app).validateDeclaredTransactionGroups();
            assertTrue(app + " " + errors, errors.stream().noneMatch(e -> e.contains(ScenarioLoopRules.BODY)));
        }
    }

    /** Generation shape: one for, the bound check before the snapshot, no loop label, check break to the block. */
    @Test public void nativeScenarioBodyShape() throws Exception {
        var domain = compile(scenario("serial { for (slot : slots, max MAXIMUM_ITEMS) {\n" + CHECKED_BODY + "} keepItemResult(slots, results); }").replace("keepItemResult(slots, results)", "checkLimit"));
        assertTrue(domain.validateSppDeclarations().stream().filter(e -> e.contains("SPP_SCENARIO_LOOP")).toList().isEmpty());
        String java = ((SppService) domain.getSppClass("Run")).getScenarioBodyJava();
        assertEquals(java, 1, java.split("for \\(final ", -1).length - 1);
        assertTrue(java, java.contains(".size() > 3) throw new com.servpp.service.transaction.ScenarioRequestRefusal(\""
                + ScenarioLoopRules.BOUND_EXCEEDED + "\")"));
        assertFalse(java, java.contains("Math.min("));
        assertFalse(java, java.matches("(?s).*\\$sppLoop\\d+:.*"));
        assertTrue(java, java.matches("(?s).*break \\$sppBlock\\d+;.*"));
    }
}
