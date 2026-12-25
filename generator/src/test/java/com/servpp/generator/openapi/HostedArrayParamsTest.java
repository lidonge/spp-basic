package com.servpp.generator.openapi;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.calc.CalcRejection;
import com.servpp.calc.CalcTree;
import com.servpp.generator.GeneratorUtil;
import com.servpp.lang.models.PushGroupProjection;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.app.expr.HostedPushJava;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.test.GeneratedApp;
import com.servpp.service.transaction.BusinessTransactionRejection;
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
                    if (p.take > 0) { account.free -> account.used : p.take; }
                }
                if (plans.length > 0) {
                    if (plans[0].take > 0) { account.free -> account.lead : plans[0].take; }
                }
                if (plans[key == ticket.key].first.take > 0) { account.free -> account.held : plans[key == ticket.key].first.take; }
            }
            Scenario use(Account, Ticket, Plan[]) {""";
    private static final String LOOP = "if (p.take > 0) { account.free -> account.used : p.take; }";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path source(boolean push, String... edits) throws Exception {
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
        if (!push) {
            Path app = source.resolve("caps.app");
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
        var domain = generate(source(true, edits));
        return HostedPushJava.generate(domain, "Spend", group(domain)).java();
    }

    private static String chain(Throwable failure) {
        var text = new StringBuilder();
        for (Throwable t = failure; t != null; t = t.getCause()) text.append(t).append('\n');
        return text.toString();
    }

    private List<String> runLocal(boolean push) throws Exception {
        Path source = source(push);
        Path root = source.getParent();
        GeneratedDatabaseFixture.run(root, source, "caps", Fixture.class, "");
        String log = Files.readString(root.resolve("runtime.log"));
        assertTrue(log, log.contains("DONE"));
        return log.lines().filter(line -> line.startsWith("STATE ") || line.startsWith("RUN ")).toList();
    }

    /**
     * The array-of-plans member runs locally; the push group line does not change a single result. The calls cover
     * two elements in both orders (the first element and the first match by key are read), an empty plan, a zero take,
     * two identical elements, two elements with the same key, no match for the ticket key, a rejected plan (bounds),
     * the last units, a missing plan array and an element with a missing field (read as 0).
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
            "RUN caps.use ok", "STATE free=30 used=5 lead=3 held=2",
            "RUN caps.use ok", "STATE free=21 used=10 lead=5 held=4",
            "RUN caps.use ok", "STATE free=21 used=10 lead=5 held=4",
            "RUN caps.use ok", "STATE free=21 used=10 lead=5 held=4",
            "RUN caps.use ok", "STATE free=17 used=12 lead=6 held=5",
            "RUN caps.use ok", "STATE free=10 used=17 lead=7 held=6",
            "RUN caps.use ok", "STATE free=8 used=18 lead=8 held=6",
            "RUN caps.use rejected QUANTUM_BOUND_REJECTED", "STATE free=8 used=18 lead=8 held=6",
            "RUN caps.use ok", "STATE free=2 used=20 lead=10 held=8",
            "RUN caps.use ok", "STATE free=0 used=21 lead=10 held=9",
            "RUN caps.use ok", "STATE free=0 used=21 lead=10 held=9",
            "RUN caps.use ok", "STATE free=0 used=21 lead=10 held=9",
            "RUN caps.use rejected QUANTUM_BOUND_REJECTED", "STATE free=0 used=21 lead=10 held=9");

    /**
     * The projection carries the plan array as one input whose elements are every field of the plan, in name order,
     * each described exactly as the same field of a scalar plan parameter is; and the hosted unit is generated for it.
     */
    @Test public void theHostedUnitIsGeneratedForAnArrayOfPerCallValues() throws Exception {
        var domain = generate(source(true));
        var group = group(domain);
        var scalar = group(generate(source(true, MEMBER, """
                quantum update spend(Account, Ticket, Plan) {
                    if (plan.take > 0 && plan.key == ticket.key) { account.free -> account.used : plan.take; }
                }
                Scenario use(Account, Ticket, Plan) {""")));
        var elements = new java.util.ArrayList<Map<String, Object>>();
        for (String field : List.of("key", "take")) {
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
     * The program is valid and generates locally without the push group line; with it, generating the hosted unit is
     * refused with a message that names the push group, the member and the construct, never "expression null".
     */
    private void assertRefused(String construct, String... edits) throws Exception {
        generate(source(false, edits));
        try {
            String unit = hosted(edits);
            fail("expected a refusal naming " + construct + ", got a unit of " + unit.length() + " characters");
        } catch (IllegalArgumentException failure) {
            String text = chain(failure);
            assertFalse(text, text.contains("expression null"));
            assertTrue(text, text.contains("PUSH_GROUP_CODEGEN_UNSUPPORTED"));
            assertTrue(text, text.contains("push group Spend"));
            assertTrue(text, text.contains("member spend"));
            assertTrue(text, text.contains(construct));
        }
    }

    /** A pushed member must not write an element of a per-call array: the caller would not see the write. */
    @Test public void anElementWriteIsRefusedReadably() throws Exception {
        assertRefused("plans", LOOP, LOOP + "\n        p.take = 0;");
    }

    /** The same write through a local that names the element. */
    @Test public void anElementWriteThroughALocalIsRefusedReadably() throws Exception {
        assertRefused("plans", LOOP, LOOP + "\n        Plan q = p;\n        q.take = 0;");
    }

    /** Adding to the per-call array is a write of the array. */
    @Test public void anAppendToTheArrayParameterIsRefusedReadably() throws Exception {
        assertRefused("plans", "if (plans.length > 0) {", "plans += {key: \"x\", take: 1};\n    if (plans.length > 0) {");
    }

    /** An aggregate over a resident array that has no hosted form names the push group and the member as well. */
    @Test public void anUnsupportedExpressionNamesTheGroupAndTheMember() throws Exception {
        assertRefused("limit", MEMBER, """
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
