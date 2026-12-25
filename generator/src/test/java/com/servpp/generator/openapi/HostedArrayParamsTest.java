package com.servpp.generator.openapi;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.calc.CalcTree;
import com.servpp.generator.GeneratorUtil;
import com.servpp.lang.models.PushGroupProjection;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.app.expr.HostedPushJava;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.test.GeneratedApp;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * A push group member whose parameter is an array of per-call values (a role with no key and no storage: a plan that
 * lives for one call) runs on the local target with and without the push group line, with the same results. Push is only an optimisation, so the
 * hosted unit must be generated for the same program, and a construct it cannot carry must be refused with a message
 * that names it.
 */
public class HostedArrayParamsTest {
    private static final String JDBC = "jdbc:h2:mem:caps;DB_CLOSE_DELAY=-1";
    private static final String MODEL = "generated.caps.model.";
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

    private Map<String, Object> projection(Path source, AtomicReference<SppDomain> inspected) throws Exception {
        Path root = source.getParent();
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(), "generated", null,
                project -> inspected.set(project.getDomain("caps")));
        return CalcTree.map(CalcTree.map(PushGroupProjection.describe(inspected.get()), "groups"), "Spend");
    }

    private String hosted(String... edits) throws Exception {
        var inspected = new AtomicReference<SppDomain>();
        var group = projection(source(true, edits), inspected);
        return HostedPushJava.generate(inspected.get(), "Spend", group).java();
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
     * The array-of-plans member runs locally; the push group line does not change a single result. The calls cover a
     * two-element plan, an empty plan, a zero take, a rejected plan (bounds), the last unit, a missing plan array (no
     * transfer) and an element with a missing field (read as 0).
     */
    @Test public void theArrayParameterRunsLocallyWithAndWithoutThePushGroupLine() throws Exception {
        List<String> plain = runLocal(false);
        assertEquals(List.of(
                "RUN caps.use ok", "STATE free=5 used=5",
                "RUN caps.use ok", "STATE free=5 used=5",
                "RUN caps.use ok", "STATE free=5 used=5",
                "RUN caps.use rejected", "STATE free=5 used=5",
                "RUN caps.use ok", "STATE free=0 used=10",
                "RUN caps.use ok", "STATE free=0 used=10",
                "RUN caps.use ok", "STATE free=0 used=10"), plain);
        assertEquals(plain, runLocal(true));
    }

    /** The projection carries the plan array as one input of the member, and the hosted unit is generated for it. */
    @Test public void theHostedUnitIsGeneratedForAnArrayOfPerCallValues() throws Exception {
        String unit;
        try {
            unit = hosted();
        } catch (IllegalArgumentException failure) {
            throw new AssertionError("the hosted unit must be generated for an array parameter: " + chain(failure), failure);
        }
        assertTrue(unit, unit.contains("run_spend("));
        var inspected = new AtomicReference<SppDomain>();
        String inputs = CalcTree.map(CalcTree.map(projection(source(true), inspected), "services"), "spend")
                .get("inputs").toString();
        assertTrue(inputs, inputs.contains("path=plans"));
    }

    /**
     * A chained read after .first (a scalar member, no array parameter) is generated, or refused with a message that
     * names the read; never an anonymous "expression null".
     */
    @Test public void aChainedFirstReadIsGeneratedOrRefusedReadably() throws Exception {
        String from = """
                quantum update spend(Account, Plan[]) {
                    for (Plan p : plans) {
                        if (p.take > 0) { account.free -> account.used : p.take; }
                    }
                }
                Scenario use(Account, Ticket, Plan[]) {""";
        String to = """
                quantum update spend(Account, Ticket) {
                    if (ticket.take > 0 && account.caps[key == ticket.key].first.limit >= 0) { account.free -> account.used : ticket.take; }
                }
                Scenario use(Account, Ticket) {""";
        try {
            hosted(from, to,
                    "Contract Ticket { String no; }", "Contract Ticket { String no; String key; long take; }");
        } catch (IllegalArgumentException failure) {
            String text = chain(failure);
            assertFalse(text, text.contains("expression null"));
            assertTrue(text, text.contains("PUSH_GROUP_CODEGEN_UNSUPPORTED") && text.contains("first")
                    && text.contains("spend") && text.contains("push group"));
        }
    }

    public static class Fixture {
        private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        private final GeneratedApp runtime;

        public static void main(String[] args) throws Exception {
            var fixture = new Fixture();
            fixture.runtime.journal().seedCurrentValue("localValues", "Account.free", "a1", new BigDecimal("10"));
            fixture.use(List.of(Map.of("key", "d", "take", 3), Map.of("key", "m", "take", 2)));
            fixture.use(List.of());
            fixture.use(List.of(Map.of("key", "d", "take", 0)));
            fixture.use(List.of(Map.of("key", "d", "take", 4), Map.of("key", "m", "take", 2)));
            fixture.use(List.of(Map.of("key", "y", "take", 5)));
            fixture.use(null);
            fixture.use(List.of(Map.of("key", "z")));
            System.out.println("DONE");
        }

        Fixture() throws Exception {
            var ds = new DriverManagerJdbcDataSource("org.h2.Driver", JDBC, null, null);
            try (var connection = ds.getConnection(); var statement = connection.createStatement()) {
                statement.execute("DROP ALL OBJECTS");
            }
            runtime = GeneratedApp.boot(ds, mapper);
            runtime.install("capsApp");
        }

        BigDecimal value(String attribute) {
            return runtime.journal().findCurrentValue(attribute, "a1").orElse(BigDecimal.ZERO);
        }

        void use(List<Map<String, Object>> plans) throws Exception {
            var envelope = new HashMap<String, Object>();
            envelope.put("account", Map.of("id", "a1"));
            envelope.put("ticket", Map.of("no", "t1"));
            envelope.put("plans", plans);
            Object input = mapper.convertValue(envelope, Class.forName(MODEL + "UseRequest"));
            BusinessChecks.restoreScenarioResult(null);
            String outcome;
            try {
                runtime.execute("caps.use", input);
                var check = BusinessChecks.scenarioResult();
                outcome = check == null || check.passed() ? "ok" : "rejected";
            } catch (RuntimeException failure) {
                outcome = "rejected";
            }
            System.out.println("RUN caps.use " + outcome);
            System.out.println("STATE free=" + value("Account.free").stripTrailingZeros().toPlainString()
                    + " used=" + value("Account.used").stripTrailingZeros().toPlainString());
        }
    }
}
