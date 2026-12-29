package com.servpp.generator.openapi;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.calc.CalcRejection;
import com.servpp.calc.CalcTree;
import com.servpp.generator.GeneratorUtil;
import com.servpp.hosted.spi.PushDecimal;
import com.servpp.hosted.spi.PushEncoding;
import com.servpp.lang.models.PushGroupProjection;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.app.expr.ArrayExpression;
import com.servpp.lang.models.app.expr.CalculationControl;
import com.servpp.lang.models.app.expr.HostedPushJava;
import com.servpp.service.extension.HostedPushRuntime;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.repository.ObjectPropertyAccess;
import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.test.GeneratedApp;
import com.servpp.service.transaction.BusinessTransactionRejection;
import com.servpp.service.transaction.QuantumInvocationBounds;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * A push group member whose parameter is an array of per-call values (a role with no key and no storage: a plan that
 * lives for one call) runs on the local target with and without the push group line, with the same results. Push is
 * only an optimisation, so the hosted unit must be generated for the same program, and a construct it cannot carry
 * must be refused with a message that names the push group, the member and the construct.
 *
 * <p>The calls and the starting balance are in {@code hosted-array-params/calls.json}. When the system property
 * {@value #SEQUENCE_PROPERTY} names a file, the local result sequence of the first test is written there (one line per
 * RUN or STATE record) after it passed, so that another build can compare its own run of the same calls with it.
 */
public class HostedArrayParamsTest {
    static final String SEQUENCE_PROPERTY = "hosted.array.sequence";
    private static final String JDBC = "jdbc:h2:mem:caps;DB_CLOSE_DELAY=-1";
    private static final String MODEL = "generated.caps.model.";
    private static final String MEMBER = """
            quantum update spend(Account, Ticket, Plan[]) {
                for (Plan p : plans) {
                    if (!p.skip && p.take > 0) { account.free -> account.used : p.take; }
                    if (p.cost > 0) { account.free -> account.used : p.cost; }
                }
                if (plans.length > 0) {
                    if (plans[0].take > 0) { account.free -> account.lead : plans[0].take; }
                }
                if (plans[key == ticket.key].first.take > 0) { account.free -> account.held : plans[key == ticket.key].first.take; }
                if (account.caps[key == ticket.key].first.limit > 0) { account.free -> account.lead : account.caps[key == ticket.key].first.limit; }
            }
            Scenario use(Account, Ticket, Plan[]) {""";
    private static final String LOOP = "if (p.cost > 0) { account.free -> account.used : p.cost; }";
    private static final String PLAN = "Role Plan short plan, plans { String key; long take; decimal(15,2) cost; boolean skip; }";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path source(boolean push, String... edits) throws Exception {
        return source(push, List.of(), edits);
    }

    /** The test program with text edits of caps.app and caps.spp (pairs: old, new); without push, no push group line. */
    private Path source(boolean push, List<String> appEdits, String... edits) throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = Files.createDirectory(root.resolve("source"));
        for (String file : List.of("caps.spp", "caps.app", "caps.phy"))
            try (var input = getClass().getResourceAsStream("/hosted-array-params/" + file)) {
                Files.copy(input, source.resolve(file));
            }
        Path spp = source.resolve("caps.spp");
        String text = Files.readString(spp);
        for (int i = 0; i < edits.length; i += 2) {
            assertTrue(edits[i], text.contains(edits[i]));
            text = text.replace(edits[i], edits[i + 1]);
        }
        Files.writeString(spp, text);
        Path app = source.resolve("caps.app");
        String appText = Files.readString(app);
        for (int i = 0; i < appEdits.size(); i += 2) {
            assertTrue(appEdits.get(i), appText.contains(appEdits.get(i)));
            appText = appText.replace(appEdits.get(i), appEdits.get(i + 1));
        }
        Files.writeString(app, appText);
        if (!push) {
            Files.write(app, Files.readAllLines(app).stream().filter(line -> !line.startsWith("push group ")).toList());
        }
        return source;
    }

    private static SppDomain generate(Path source) throws Exception {
        var inspected = new AtomicReference<SppDomain>();
        Path root = source.getParent();
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(), "generated", null,
                project -> inspected.set(project.getDomain("caps")));
        return inspected.get();
    }

    private static Map<String, Object> group(SppDomain domain) {
        return CalcTree.map(CalcTree.map(PushGroupProjection.describe(domain), "groups"), "Spend");
    }

    private static Map<String, Object> input(Map<String, Object> group, String path) {
        for (Object input : CalcTree.list(CalcTree.map(CalcTree.map(group, "services"), "spend"), "inputs"))
            if (path.equals(CalcTree.text(CalcTree.map(input), "path"))) return CalcTree.map(input);
        throw new AssertionError("no input " + path + " in " + group);
    }

    private String hosted(String... edits) throws Exception {
        return hosted(List.of(), edits);
    }

    private String hosted(List<String> appEdits, String... edits) throws Exception {
        var domain = generate(source(true, appEdits, edits));
        return HostedPushJava.generate(domain, "Spend", group(domain)).java();
    }

    private static String chain(Throwable failure) {
        var text = new StringBuilder();
        for (Throwable t = failure; t != null; t = t.getCause()) text.append(t).append('\n');
        return text.toString();
    }

    private List<String> runLocal(boolean push, String... edits) throws Exception {
        Path source = source(push, edits);
        Path root = source.getParent();
        GeneratedDatabaseFixture.run(root, source, "caps", Fixture.class, "");
        String log = Files.readString(root.resolve("runtime.log"));
        assertTrue(log, log.contains("DONE"));
        return log.lines().filter(line -> line.startsWith("STATE ") || line.startsWith("RUN ")).toList();
    }

    /**
     * The array-of-plans member runs locally; the push group line does not change a single result. The calls cover
     * decimal amounts and a boolean flag in the elements, an element without its key (no match for a key filter), two
     * elements in both orders (the first element and the first match by key are read), an empty plan, a zero take,
     * two identical elements, two elements with the same key, no match for the ticket key, a rejected plan (bounds),
     * the last units, a missing plan array and an element with missing fields (read as 0). The account never has caps,
     * so the chained read on the resident array finds nothing and reads 0.
     */
    @Test public void theArrayParameterRunsLocallyWithAndWithoutThePushGroupLine() throws Exception {
        List<String> plain = runLocal(false);
        assertEquals(EXPECTED, plain);
        assertEquals(plain, runLocal(true));
        String export = System.getProperty(SEQUENCE_PROPERTY);
        if (export != null) Files.write(Path.of(export), plain);
    }

    /** The local results of the calls in calls.json, one RUN and one STATE line per call. */
    static final List<String> EXPECTED = List.of(
            "RUN caps.use ok", "STATE free=46.01 used=2.75 lead=1 held=1",
            "RUN caps.use ok", "STATE free=40.01 used=5.75 lead=2 held=3",
            "RUN caps.use ok", "STATE free=40 used=5.76 lead=2 held=3",
            "RUN caps.use ok", "STATE free=30 used=10.76 lead=5 held=5",
            "RUN caps.use ok", "STATE free=21 used=15.76 lead=7 held=7",
            "RUN caps.use ok", "STATE free=21 used=15.76 lead=7 held=7",
            "RUN caps.use ok", "STATE free=21 used=15.76 lead=7 held=7",
            "RUN caps.use ok", "STATE free=17 used=17.76 lead=8 held=8",
            "RUN caps.use ok", "STATE free=10 used=22.76 lead=9 held=9",
            "RUN caps.use ok", "STATE free=8 used=23.76 lead=10 held=9",
            "RUN caps.use rejected QUANTUM_BOUND_REJECTED", "STATE free=8 used=23.76 lead=10 held=9",
            "RUN caps.use ok", "STATE free=2 used=25.76 lead=12 held=11",
            "RUN caps.use ok", "STATE free=0 used=26.76 lead=12 held=12",
            "RUN caps.use ok", "STATE free=0 used=26.76 lead=12 held=12",
            "RUN caps.use ok", "STATE free=0 used=26.76 lead=12 held=12",
            "RUN caps.use rejected QUANTUM_BOUND_REJECTED", "STATE free=0 used=26.76 lead=12 held=12");

    /**
     * The projection carries the plan array as one input whose elements are every field of the plan, in name order,
     * each described exactly as the same field of a scalar plan parameter is; and the hosted unit is generated for it.
     */
    @Test public void theHostedUnitIsGeneratedForAnArrayOfPerCallValues() throws Exception {
        var domain = generate(source(true));
        var group = group(domain);
        var scalar = group(generate(source(true, MEMBER, """
                quantum update spend(Account, Ticket, Plan) {
                    if (!plan.skip && plan.take > 0 && plan.key == ticket.key) { account.free -> account.used : plan.take + plan.cost; }
                }
                Scenario use(Account, Ticket, Plan) {""")));
        var elements = new java.util.ArrayList<Map<String, Object>>();
        for (String field : List.of("cost", "key", "skip", "take")) {
            var element = new LinkedHashMap<>(input(scalar, "plan." + field));
            element.put("path", field);
            elements.add(element);
        }
        var expected = new LinkedHashMap<String, Object>();
        expected.put("path", "plans");
        expected.put("type", "Plan");
        expected.put("dimensions", 1);
        expected.put("nullable", true);
        expected.put("elements", elements);
        assertEquals(expected, input(group, "plans"));
        for (Object input : CalcTree.list(CalcTree.map(CalcTree.map(group, "services"), "spend"), "inputs"))
            assertFalse(input.toString(), CalcTree.text(CalcTree.map(input), "path").startsWith("plans."));
        String unit;
        try {
            unit = HostedPushJava.generate(domain, "Spend", group).java();
        } catch (IllegalArgumentException failure) {
            throw new AssertionError("the hosted unit must be generated for an array parameter: " + chain(failure), failure);
        }
        assertTrue(unit, unit.contains("run_spend("));
    }

    @Test public void nullableInputsArePreservedInScalarsAndArrayElements() throws Exception {
        String fields = """
                int? bonus; long? quota; decimal(15,2)? price;
                int count; long take; decimal(15,2) cost; boolean skip; Side side; Date due;
                """;
        var group = group(generate(source(true,
                PLAN, "Enum Side { BUY, SELL }\nRole Plan short plan, plans { " + fields + " }",
                "Contract Ticket { String no; String key; }", "Contract Ticket { " + fields + " }",
                MEMBER, """
                quantum update spend(Account, Ticket, Plan[]) {
                    Ticket copy = ticket;
                    if (plans.length > 0 && !copy.skip) {
                        account.free -> account.used : ticket.take;
                    }
                }
                Scenario use(Account, Ticket, Plan[]) {""")));
        var expected = Map.of("bonus", true, "quota", true, "price", true,
                "count", false, "take", false, "cost", false, "skip", false, "side", true, "due", true);
        var elements = new LinkedHashMap<String, Object>();
        for (Object item : CalcTree.list(input(group, "plans"), "elements")) {
            var field = CalcTree.map(item);
            elements.put(CalcTree.text(field, "path"), field.get("nullable"));
        }
        var scalars = new LinkedHashMap<String, Object>();
        for (String name : expected.keySet())
            scalars.put(name, input(group, "Ticket." + name).get("nullable"));
        assertEquals(List.of(expected, expected), List.of(elements, scalars));
        assertEquals(false, input(group, "Account.id").get("nullable"));
    }

    @Test public void nativePushSendsAnUnsetPlainDecimalAsZero() throws Exception {
        Path source = source(true, "String no; String key;", "String no; decimal(15,2) cost;",
                MEMBER, """
                quantum update spend(Account, Ticket) {
                    account.free -> account.used : ticket.cost;
                }
                Scenario use(Account, Ticket) {""");
        Path root = source.getParent();
        Path providers = Files.createDirectories(root.resolve("resources/META-INF/services"));
        Files.writeString(providers.resolve(HostedPushRuntime.class.getName()), DecimalPush.class.getName());
        GeneratedDatabaseFixture.run(root, source, "caps", DecimalPush.class, "");
    }

    /** Bind only in the generated application's child JVM and round-trip the projected decimal. */
    public static class DecimalPush implements HostedPushRuntime {
        private static BigDecimal received;

        public static void main(String[] args) throws Exception {
            var fixture = new Fixture("A");
            var request = fixture.mapper.readValue("""
                    {"account":{"id":"A"},"ticket":{"no":"T"}}
                    """, Class.forName(MODEL + "UseRequest"));
            fixture.runtime.execute("caps.use", request);
            assertNotNull("spend must reach the push binding", received);
            assertEquals(0, BigDecimal.ZERO.compareTo(received));
        }

        @SuppressWarnings("unchecked")
        private static Map<String, Object> groupProjection() {
            try (var stream = DecimalPush.class.getResourceAsStream("/META-INF/spp/domains/caps/push-groups.json")) {
                Map<String, Object> manifest = new ObjectMapper().readValue(stream, Map.class);
                return CalcTree.map(CalcTree.map(manifest, "groups"), "Spend");
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }

        @Override public boolean isBound(String domain, String group) {
            return domain.equals("caps") && group.equals("Spend");
        }

        @Override public boolean invoke(String domain, String group, String service, String[] names, Object[] arguments) {
            if (!isBound(domain, group)) return false;
            assertEquals("spend", service);
            var parameters = new HashMap<String, Object>();
            for (int i = 0; i < names.length; i++) parameters.put(names[i], arguments[i]);
            var projection = groupProjection();
            var cost = input(projection, "Ticket.cost");
            assertEquals(false, cost.get("nullable"));
            var value = QuantumInvocationBounds.decimal(ObjectPropertyAccess.read(parameters, "Ticket.cost"));
            var schema = List.of(new PushEncoding.Field(PushEncoding.Kind.DECIMAL, false, 0,
                    new PushDecimal((int) cost.get("precision"), (int) cost.get("scale")), List.of()));
            var encoding = PushEncoding.named(CalcTree.text(projection, "encoding"));
            byte[] payload = encoding.encode(schema, new Object[]{value});
            received = (BigDecimal) encoding.decode(schema, payload).getFirst();
            return true;
        }
    }

    /** Exercise the generator guard directly. The validator normally requires a selector before the field. */
    @Test public void aFilterAloneCannotSupplyAScalarFieldReceiver() throws Exception {
        var domain = generate(source(true, "for (Plan p : plans) {",
                "long n = plans[take > 0].first.take; for (Plan p : plans) {"));
        var group = group(domain);
        var spend = (SppService) domain.getSppClass("Spend");
        var local = (CalculationControl) spend.getDeclaredJavaStatements().getFirst();
        var field = (ArrayExpression) local.condition;
        var selector = (ArrayExpression) field.source;
        var unselected = new ArrayExpression(selector.source, null, field.member, null);
        unselected.indexedField = true;
        unselected.setReturnType(field.getReturnType());
        local.condition = unselected;
        var failure = assertThrows(IllegalArgumentException.class, () -> HostedPushJava.generate(domain, "Spend", group));
        assertTrue(chain(failure), failure.getMessage().startsWith("PUSH_GROUP_CODEGEN_UNSUPPORTED: push group Spend member spend"));
        assertTrue(chain(failure), chain(failure).contains("take"));
    }

    @Test public void anArrayFieldOfASelectedElementIsRefusedReadably() throws Exception {
        String[] edits = {"long limit;", "long limit; Plan[] notes;",
                "for (Plan p : plans) {", """
                if (account.caps[key == ticket.key].first.notes.length > 0) { account.free -> account.used : 1; }
                    for (Plan p : plans) {"""};
        assertEquals(EXPECTED, runLocal(false, edits));
        assertRefused("notes", "array", edits);
    }

    @Test public void aChainedLastReadIsGenerated() throws Exception {
        String unit = hosted("plans[key == ticket.key].first.take", "plans[key == ticket.key].last.take");
        assertTrue(unit, unit.contains("last("));
    }

    /** A chained read after .first on a resident array (a scalar member, no array parameter) is generated. */
    @Test public void aChainedFirstReadIsGenerated() throws Exception {
        String unit = hosted(MEMBER, """
                quantum update spend(Account, Ticket) {
                    if (ticket.take > 0 && account.caps[key == ticket.key].first.limit >= 0) { account.free -> account.used : ticket.take; }
                }
                Scenario use(Account, Ticket) {""",
                "Contract Ticket { String no; String key; }", "Contract Ticket { String no; String key; long take; }");
        assertTrue(unit, unit.contains("run_spend("));
    }

    /**
     * The program is valid and generates locally without the push group line, and the community generation with the
     * push group line succeeds as well (push is only an optimisation: the local program never depends on what the push
     * wire can carry); only generating the hosted unit is refused, with a message that names the push group, the
     * member and every given construct, never "expression null".
     */
    private void assertRefused(String[] constructs, List<String> appEdits, String... edits) throws Exception {
        assertRefused("spend", constructs, appEdits, edits);
    }

    private void assertRefused(String member, String[] constructs, List<String> appEdits, String... edits) throws Exception {
        generate(source(false, appEdits, edits));
        var domain = generate(source(true, appEdits, edits));
        var group = group(domain);
        try {
            String unit = HostedPushJava.generate(domain, "Spend", group).java();
            fail("expected a refusal naming " + String.join(", ", constructs) + ", got a unit of " + unit.length() + " characters");
        } catch (IllegalArgumentException failure) {
            String text = chain(failure);
            assertFalse(text, text.contains("expression null"));
            assertTrue(text, failure.getMessage().startsWith("PUSH_GROUP_CODEGEN_UNSUPPORTED: push group Spend member " + member));
            for (String construct : constructs) assertTrue(construct + " in " + text, text.contains(construct));
        }
    }

    private void assertRefused(String construct, String reason, String... edits) throws Exception {
        assertRefused(new String[] {construct, reason}, List.of(), edits);
    }

    /** A pushed member must not write an element of a per-call array: the caller would not see the write. */
    @Test public void anElementWriteIsRefusedReadably() throws Exception {
        assertRefused("plans", "p.take", LOOP, LOOP + "\n        p.take = 0;");
    }

    /** The same write through a local that names the element. */
    @Test public void anElementWriteThroughALocalIsRefusedReadably() throws Exception {
        assertRefused("plans", "q.take", LOOP, LOOP + "\n        Plan q = p;\n        q.take = 0;");
    }

    /** A local set from a selection of the array names an element too. */
    @Test public void anElementWriteThroughASelectedLocalIsRefusedReadably() throws Exception {
        assertRefused("read-only", "q.take", "if (plans.length > 0) {",
                "if (plans.length > 0) {\n        Plan q = plans[0];\n        q.take = 0;");
    }

    /** A local that names an element only in one branch of an if still names it after the if. */
    @Test public void anElementWriteThroughALocalSetInAnIfBranchIsRefused() throws Exception {
        assertRefused("plans", "q.take", LOOP, LOOP + "\n        Plan q;\n        if (p.take > 0) { q = p; }\n        q.take = 0;");
    }

    /** The same with the alias in the else branch. */
    @Test public void anElementWriteThroughALocalSetInAnElseBranchIsRefused() throws Exception {
        assertRefused("plans", "q.take", LOOP,
                LOOP + "\n        Plan q;\n        if (p.skip) { long n = 1; } else { q = p; }\n        q.take = 0;");
    }

    /** A local set to an element inside a loop names the element after the loop. */
    @Test public void anElementWriteAfterTheLoopThroughALocalSetInTheLoopIsRefused() throws Exception {
        assertRefused("plans", "q.take", "if (plans.length > 0) {",
                "Plan q;\n    for (Plan r : plans) { q = r; }\n    q.take = 0;\n    if (plans.length > 0) {");
    }

    /** A write in a loop through a local that the loop sets to an element further down (the next pass writes it). */
    @Test public void anElementWriteBeforeTheAliasInTheSameLoopIsRefused() throws Exception {
        assertRefused("plans", "q.take", "if (plans.length > 0) {",
                "Plan q;\n    for (Plan r : plans) { q.take = 0; q = r; }\n    if (plans.length > 0) {");
    }

    private static final String HELD = "Contract Ticket { String no; String key; }";

    /** An element stored in a field of another participant and then written there. */
    @Test public void anElementStoredInAnotherParticipantAndWrittenIsRefused() throws Exception {
        assertRefused("plans", "Ticket.held", LOOP, LOOP + "\n        ticket.held = p;\n        ticket.held.take = 0;",
                HELD, "Contract Ticket { String no; String key; Plan held; }");
    }

    /** The same element read back from that field into a local and written through the local. */
    @Test public void anElementStoredInAnotherParticipantAndWrittenThroughALocalIsRefused() throws Exception {
        assertRefused("plans", "Ticket.held", LOOP,
                LOOP + "\n        ticket.held = p;\n        Plan q = ticket.held;\n        q.take = 0;",
                HELD, "Contract Ticket { String no; String key; Plan held; }");
    }

    /** An element appended to a resident collection would keep the caller's element there. */
    @Test public void anElementAppendedToAResidentCollectionIsRefused() throws Exception {
        assertRefused("plans", "Account.kept", LOOP, LOOP + "\n        account.kept += p;",
                "Cap[] caps ordered by key unique; }", "Cap[] caps ordered by key unique; Plan[] kept; }");
    }

    @Test public void aLocalArrayCanCollectPerCallElements() throws Exception {
        String[] edits = {"for (Plan p : plans) {", """
                Plan[] xs = new Plan[] {};
                    for (Plan item : plans) { xs += item; }
                    for (Plan p : xs) {"""};
        assertEquals(EXPECTED, runLocal(false, edits));
        assertEquals(EXPECTED, runLocal(true, edits));
        String unit = hosted(edits);
        assertTrue(unit, unit.contains("local_xs.append(local_item);"));
    }

    @Test public void aLocalArrayInitializedFromAFilterCanBeExtended() throws Exception {
        String unit = hosted("if (plans.length > 0) {", """
                Plan[] xs = plans[take > 0];
                    if (plans.length > 0) {
                        xs += plans[0];""");
        assertTrue(unit, unit.contains("local_xs.append("));
    }

    @Test public void anElementReadBackFromALocalArrayIsStillReadOnly() throws Exception {
        assertRefused("plans", "q.take", LOOP, LOOP + """

                        Plan[] xs = new Plan[] {};
                        xs += p;
                        Plan q = xs[0];
                        q.take = 0;""");
    }

    /** Adding to the per-call array is a write of the array. */
    @Test public void anAppendToTheArrayParameterIsRefusedReadably() throws Exception {
        assertRefused("plans", "+=", "if (plans.length > 0) {", "plans += {key: \"x\", take: 1};\n    if (plans.length > 0) {");
    }

    /**
     * A calculate the array is handed to (a scheduled step of the member, the only place a calculate runs in a push
     * group) that passes an element to a calculate writing it writes the element through the call; the write is named
     * before the schedule.
     */
    @Test public void passingAnElementToACalculateThatWritesItIsRefused() throws Exception {
        assertRefused("spend", new String[] {"plans", "tally", "clear", "q.take"},
                List.of("push group Spend services spend;",
                        "push group Spend services spend, tally;\nschedule tally(Ticket, plans) after spend;"),
                "Scenario use(", """
                        atomic calculate clear(Plan) { Plan q = plan; q.take = 0; }
                        atomic calculate tally(Ticket, Plan[]) { for (Plan p : plans) { clear(p); } }
                        Scenario use(""");
    }

    /**
     * A calculate's array parameter takes only a per-call array (or a filter of one) in a push group: given a resident
     * collection, the pushed calculate would append to a copy and the account would not change.
     */
    @Test public void aResidentCollectionPassedToACalculateArrayParameterIsRefused() throws Exception {
        assertRefused("spend", new String[] {"calculate collection parameter notes of grow", "Account.notes", "per-call"},
                List.of("push group Spend services spend;",
                        "push group Spend services spend, jot;\nschedule jot(Account) after spend;"),
                "Cap[] caps ordered by key unique; }", "Cap[] caps ordered by key unique; Note[] notes; }\nRole Note short note, notes { String key; long n; }",
                MEMBER, """
                        quantum update spend(Account, Ticket) {
                            if (ticket.key == "m") { account.free -> account.used : 1; }
                        }
                        atomic calculate grow(Note[]) { notes += {key: "x", n: 1}; }
                        atomic calculate jot(Account) { grow(account.notes); }
                        Scenario use(Account, Ticket) {""");
    }

    /** An element with a quantum field holds positions: not a per-call value. */
    @Test public void anElementWithAQuantumFieldIsRefused() throws Exception {
        assertRefused(new String[] {"Plan.cost", "quantum field"}, List.of("attribute Cap.left;", "attribute Cap.left; attribute Plan.cost;"),
                PLAN, PLAN.replace("decimal(15,2) cost", "quantum decimal(15,2) cost"),
                LOOP, "if (p.take > 0) { account.free -> account.used : 1; }");
    }

    /** An element with a DateTime fact has no push wire form (the existing DateTime refusal). */
    @Test public void anElementWithADateTimeIsRefused() throws Exception {
        assertRefused("Plan.at", "DateTime", PLAN, PLAN.replace("boolean skip;", "boolean skip; DateTime at;"));
    }

    /** Two dimensions do not cross the push wire. */
    @Test public void aTwoDimensionalArrayIsRefused() throws Exception {
        assertRefused(new String[] {"plans", "2-dimensional"}, List.of(), MEMBER, """
                quantum update spend(Account, Ticket, Plan[][]) {
                    if (ticket.key == "m") { account.free -> account.used : 1; }
                }
                Scenario use(Account, Ticket, Plan[][]) {""");
    }

    /** A member with a schedule may not carry a per-call array across its steps. */
    @Test public void aScheduledMemberWithAnArrayIsRefused() throws Exception {
        assertRefused(new String[] {"plans", "schedule"},
                List.of("push group Spend services spend;",
                        "push group Spend services spend, settle;\nschedule settle(Account, Ticket) after spend;"),
                "Scenario use(", "atomic calculate settle(Account, Ticket) { long n = 0; }\nScenario use(");
    }

    /** A member that declares the array but never reads it binds an empty array (nothing is projected). */
    @Test public void anUnreadArrayBindsAnEmptyArray() throws Exception {
        var domain = generate(source(true, MEMBER, """
                quantum update spend(Account, Ticket, Plan[]) {
                    if (ticket.key == "m") { account.free -> account.used : 1; }
                }
                Scenario use(Account, Ticket, Plan[]) {"""));
        var group = group(domain);
        for (Object input : CalcTree.list(CalcTree.map(CalcTree.map(group, "services"), "spend"), "inputs"))
            assertFalse(input.toString(), CalcTree.text(CalcTree.map(input), "path").startsWith("plans"));
        String unit = HostedPushJava.generate(domain, "Spend", group).java();
        assertTrue(unit, unit.contains("LocalArray<Row_Plan> parameter_plans = call.localArray();"));
        assertFalse(unit, unit.contains("(Object[][]) call.input("));
    }

    /** An aggregate over a resident array that has no hosted form names the push group and the member as well. */
    @Test public void anUnsupportedExpressionNamesTheGroupAndTheMember() throws Exception {
        assertRefused("limit", "push group Spend", MEMBER, """
                quantum update spend(Account, Ticket) {
                    if (account.caps[limit > 0].limit.sum > 0) { account.free -> account.used : ticket.take; }
                }
                Scenario use(Account, Ticket) {""",
                "Contract Ticket { String no; String key; }", "Contract Ticket { String no; String key; long take; }");
    }

    public static class Fixture {
        private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        private final GeneratedApp runtime;
        private final String account;

        @SuppressWarnings("unchecked")
        public static void main(String[] args) throws Exception {
            Map<String, Object> spec;
            try (var input = Fixture.class.getResourceAsStream("/hosted-array-params/calls.json")) {
                spec = new ObjectMapper().readValue(input, Map.class);
            }
            var fixture = new Fixture((String) spec.get("account"));
            for (var seed : ((Map<String, Object>) spec.get("seed")).entrySet())
                fixture.runtime.journal().seedCurrentValue("localValues", "Account." + seed.getKey(), fixture.account,
                        new BigDecimal(seed.getValue().toString()));
            for (Object call : (List<Object>) spec.get("calls")) {
                var values = (Map<String, Object>) call;
                fixture.use((Map<String, Object>) values.get("ticket"), (List<Object>) values.get("plans"));
            }
            System.out.println("DONE");
        }

        Fixture(String account) throws Exception {
            this.account = account;
            var ds = new DriverManagerJdbcDataSource("org.h2.Driver", JDBC, null, null);
            try (var connection = ds.getConnection(); var statement = connection.createStatement()) {
                statement.execute("DROP ALL OBJECTS");
            }
            runtime = GeneratedApp.boot(ds, mapper);
            runtime.install("capsApp");
        }

        String value(String attribute) {
            return runtime.journal().findCurrentValue(attribute, account).orElse(BigDecimal.ZERO)
                    .stripTrailingZeros().toPlainString();
        }

        /** The business code of a rejection anywhere in the cause chain, or null for any other failure. */
        static String rejection(Throwable failure) {
            for (Throwable t = failure; t != null; t = t.getCause())
                if (t instanceof BusinessTransactionRejection || t instanceof CalcRejection) return t.getMessage();
            return null;
        }

        void use(Map<String, Object> ticket, List<Object> plans) throws Exception {
            var envelope = new HashMap<String, Object>();
            envelope.put("account", Map.of("id", account));
            envelope.put("ticket", ticket);
            envelope.put("plans", plans);
            Object input = mapper.convertValue(envelope, Class.forName(MODEL + "UseRequest"));
            BusinessChecks.restoreScenarioResult(null);
            String outcome;
            try {
                runtime.execute("caps.use", input);
                var check = BusinessChecks.scenarioResult();
                outcome = check == null || check.passed() ? "ok" : "rejected " + check.code();
            } catch (RuntimeException failure) {
                String code = rejection(failure);
                outcome = code != null ? "rejected " + code : "failed " + failure.getClass().getSimpleName();
            }
            System.out.println("RUN caps.use " + outcome);
            System.out.println("STATE free=" + value("Account.free") + " used=" + value("Account.used")
                    + " lead=" + value("Account.lead") + " held=" + value("Account.held"));
        }
    }
}
