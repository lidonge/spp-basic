package com.servpp.generator.openapi;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.calc.CalcRejection;
import com.servpp.calc.CalcTree;
import com.servpp.generator.GeneratorUtil;
import com.servpp.lang.models.PushGroupProjection;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.app.expr.HostedPushJava;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.test.GeneratedApp;
import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.transaction.BusinessTransactionRejection;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Push is only an optimisation: a service in a push group must give the same results hosted as it does locally for the
 * same S++. The same {@code hosted-compound/caps.spp} runs locally (generated native code on H2) and as the compiled
 * hosted unit (driven through a stand-in for the host's command), and the results of every call are compared.
 *
 * <p>An absent nullable number reads as 0 in an arithmetic expression, in a compound assignment and when it is copied
 * through a local variable into a field that is not nullable.
 *
 * <p>The hosted unit is compiled against the QService hosted SPI (version 2), which is not a dependency of this
 * build. The tests look for its jar in the Maven repository ({@code maven.repo.local}, else {@code ~/.m2}) or at the
 * path of the system property {@value #SPI_PROPERTY}, and are skipped when it is missing or older.
 */
public class HostedLocalParityTest {
    static final String SPI_PROPERTY = "hosted.spi.jar";
    private static final String MODEL = "generated.caps.model.";
    private static final String JDBC = "jdbc:h2:mem:compound;DB_CLOSE_DELAY=-1";
    private static final Map<String, String> SCENARIOS = Map.of("accrue", "accrual", "reduce", "reduction",
            "count", "counting", "keep", "keeping", "plain", "plainly", "shape", "shaping");
    /** service, extra, count (an empty value is an absent input). */
    private static final List<String> CALLS = List.of(
            "plain,,", "plain,1.50,2", "accrue,,", "accrue,2.50,", "accrue,0.00,", "accrue,-1.25,",
            "reduce,,", "reduce,2.50,", "reduce,0.00,",
            "count,,", "count,,3", "count,,0",
            "shape,,", "shape,1.50,2", "shape,2.50,", "shape,,4",
            "keep,,", "keep,3.25,4", "keep,,", "keep,0.00,0", "keep,6.50,", "keep,,5");
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path source(String storage) throws Exception {
        Path source = Files.createDirectory(temporary.newFolder().toPath().resolve("source"));
        for (String file : List.of("caps.spp", "caps.app", "caps.phy"))
            try (var input = getClass().getResourceAsStream("/hosted-compound/" + file)) {
                Files.copy(input, source.resolve(file));
            }
        if (!storage.isEmpty()) {
            Path app = source.resolve("caps.app");
            Files.writeString(app, Files.readString(app).replace("domain caps;\n", "domain caps;\n" + storage + "\n"));
        }
        return source;
    }

    private static Path spiJar() {
        String explicit = System.getProperty(SPI_PROPERTY);
        if (explicit != null) return Path.of(explicit);
        String repository = System.getProperty("maven.repo.local", System.getProperty("user.home") + "/.m2/repository");
        return Path.of(repository, "com/servpp/qsvc-hosted-spi/1.0-SNAPSHOT/qsvc-hosted-spi-1.0-SNAPSHOT.jar");
    }

    @Test public void absentNumbersReadAsZeroHostedAndLocal() throws Exception {
        compare("");
    }

    @Test public void absentNumbersReadAsZeroWithWordStorage() throws Exception {
        compare("decimal default (15,2) as long;");
    }

    @Test public void absentNumbersReadAsZeroWithWideStorage() throws Exception {
        compare("decimal default (32,14) as long128;");
    }

    private void compare(String storage) throws Exception {
        Path jar = spiJar();
        assumeTrue("no hosted SPI jar at " + jar, Files.isRegularFile(jar));
        Path source = source(storage);
        Path root = source.getParent();
        var domainOut = new AtomicReference<SppDomain>();
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(), "generated",
                null, project -> domainOut.set(project.getDomain("caps")));
        var domain = domainOut.get();
        var group = CalcTree.map(CalcTree.map(PushGroupProjection.describe(domain), "groups"), "Moves");
        String unit = HostedPushJava.generate(domain, "Moves", group).java();

        GeneratedDatabaseFixture.run(root, source, "caps", Fixture.class, "");
        String log = Files.readString(root.resolve("runtime.log"));
        assertTrue(log, log.contains("DONE"));
        List<String> local = log.lines().filter(line -> line.startsWith("RUN ") || line.startsWith("STATE ")).toList();

        List<String> hosted = new HostedRun(jar, root, unit, group).run();
        assertEquals(local.size(), hosted.size());
        assertEquals(String.join("\n", local), String.join("\n", hosted));
    }

    /** The compiled hosted unit run one call at a time against a map-backed command. */
    private static final class HostedRun implements InvocationHandler {
        private final ClassLoader loader;
        private final Class<?> invocation;
        private final Object unit;
        private final Map<String, List<String>> inputs = new HashMap<>();
        private final Map<Integer, BigDecimal> positions = new HashMap<>();
        private final Class<?> rowType;
        private final Object account;
        private Map<String, String> values;
        private String service;

        HostedRun(Path jar, Path root, String text, Map<String, Object> group) throws Exception {
            loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, HostedLocalParityTest.class.getClassLoader());
            invocation = loader.loadClass("com.servpp.hosted.spi.HostedPushInvocation");
            assumeTrue("the hosted SPI is older than version 2",
                    loader.loadClass("com.servpp.hosted.spi.HostedPushUnit").getField("SPI_VERSION").getInt(null) >= 2);
            Path sources = Files.createDirectory(root.resolve("hosted-java"));
            Path classes = Files.createDirectory(root.resolve("hosted-classes"));
            Path file = sources.resolve("Push_Moves.java");
            Files.writeString(file, text);
            String classpath = System.getProperty("java.class.path") + java.io.File.pathSeparator + jar;
            assertEquals(text, 0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-classpath", classpath,
                    "-d", classes.toString(), file.toString()));
            var all = new URLClassLoader(new URL[] {classes.toUri().toURL()}, loader);
            unit = all.loadClass("spp.gen.caps.Push_Moves").getDeclaredConstructor().newInstance();
            for (var entry : CalcTree.map(group, "services").entrySet()) {
                var paths = new ArrayList<String>();
                for (Object input : CalcTree.list(CalcTree.map(entry.getValue()), "inputs"))
                    paths.add(CalcTree.text(CalcTree.map(input), "path"));
                inputs.put(entry.getKey(), paths);
            }
            rowType = loader.loadClass("com.servpp.hosted.spi.HostedPushRow");
            account = invoke(unit, "newRow", "Account");
            row(account, "quantumOrdinal", 1, 1001);
            row(account, "quantumOrdinal", 2, 1002);
            positions.put(1001, new BigDecimal("100000.00"));
            positions.put(1002, new BigDecimal("0.00"));
        }

        private static Object invoke(Object target, String name, Object... arguments) throws Exception {
            for (Method method : target.getClass().getMethods())
                if (method.getName().equals(name) && method.getParameterCount() == arguments.length) {
                    try { return method.invoke(target, arguments); }
                    catch (IllegalArgumentException mismatch) { /* another overload */ }
                }
            throw new NoSuchMethodException(name);
        }

        private Object row(Object row, String name, int slot, Object value) throws Exception {
            for (Method method : rowType.getMethods())
                if (method.getName().equals(name) && method.getParameterCount() == 2) {
                    Object argument = method.getParameterTypes()[1] == int.class ? (Object) ((Number) value).intValue() : value;
                    return method.invoke(row, slot, argument);
                }
            throw new NoSuchMethodException(name);
        }

        List<String> run() throws Exception {
            var lines = new ArrayList<String>();
            Object call = Proxy.newProxyInstance(loader, new Class<?>[] {invocation}, this);
            for (String spec : CALLS) {
                String[] parts = spec.split(",", -1);
                service = parts[0];
                values = new HashMap<>();
                if (!parts[1].isEmpty()) values.put("Input.extra", parts[1]);
                if (!parts[2].isEmpty()) values.put("Input.count", parts[2]);
                String outcome = "ok";
                var before = new HashMap<>(positions);
                try {
                    Object[] arguments = (Object[]) invoke(unit, "bind", service, call);
                    invoke(unit, "execute", service, arguments, call);
                    invoke(unit, "results", service, arguments, call);
                } catch (InvocationTargetException failure) {
                    positions.putAll(before);
                    outcome = "failed " + failure.getCause().getClass().getSimpleName();
                }
                lines.add("RUN caps." + SCENARIOS.get(service) + " " + outcome);
                lines.add("STATE " + state(Fixture.text(positions.get(1001)), Fixture.text(positions.get(1002))));
            }
            return lines;
        }

        static String state(String free, String used) {
            return "free=" + free + " used=" + used;
        }

        @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            switch (method.getName()) {
                case "hashCode": return System.identityHashCode(proxy);
                case "equals": return proxy == args[0];
                case "toString": return "hosted-command";
                case "keyed": return account;
                case "create": return args[0];
                case "input": {
                    if (args[0] instanceof Integer index) {
                        String path = inputs.get(service).get(index);
                        String value = values.get(path);
                        if (value == null) return null;
                        return path.equals("Input.count") ? (Object) Long.valueOf(value) : new BigDecimal(value);
                    }
                    break;
                }
                case "quantumTransfer": {
                    BigDecimal amount = BigDecimal.valueOf((Long) args[3], 2);
                    positions.merge((Integer) args[0], amount.negate(), BigDecimal::add);
                    positions.merge((Integer) args[1], amount, BigDecimal::add);
                    return null;
                }
                case "quantumWord": return positions.get((Integer) args[0]).unscaledValue().longValueExact();
                case "touchRow": case "beforeWord": case "beforeWide": return null;
                case "writeField": {
                    row(args[0], "restoreField", (Integer) args[1], args[2]);
                    return null;
                }
                default:
            }
            if (method.isDefault()) return InvocationHandler.invokeDefault(proxy, method, args);
            throw new UnsupportedOperationException(method.getName());
        }
    }

    /** The local run: the generated application on H2, with the account row and the opening position in place. */
    public static class Fixture {
        static String text(BigDecimal value) {
            return value.stripTrailingZeros().toPlainString();
        }

        public static void main(String[] args) throws Exception {
            var mapper = new ObjectMapper().findAndRegisterModules();
            var ds = new DriverManagerJdbcDataSource("org.h2.Driver", JDBC, null, null);
            try (var connection = ds.getConnection(); var statement = connection.createStatement()) {
                statement.execute("DROP ALL OBJECTS");
            }
            var runtime = GeneratedApp.boot(ds, mapper);
            runtime.install("capsApp");
            runtime.journal().seedCurrentValue("localValues", "Account.free", "A", new BigDecimal("100000"));
            for (String spec : CALLS) {
                String[] parts = spec.split(",", -1);
                var input = new LinkedHashMap<String, Object>();
                input.put("id", "A");
                if (!parts[1].isEmpty()) input.put("extra", new BigDecimal(parts[1]));
                if (!parts[2].isEmpty()) input.put("count", Long.valueOf(parts[2]));
                var envelope = new HashMap<String, Object>();
                envelope.put("account", Map.of("id", "A"));
                envelope.put("input", input);
                String scenario = SCENARIOS.get(parts[0]);
                Object request = mapper.convertValue(envelope,
                        Class.forName(MODEL + Character.toUpperCase(scenario.charAt(0)) + scenario.substring(1) + "Request"));
                BusinessChecks.restoreScenarioResult(null);
                String outcome;
                try {
                    runtime.execute("caps." + scenario, request);
                    var check = BusinessChecks.scenarioResult();
                    outcome = check == null || check.passed() ? "ok" : "rejected " + check.code();
                } catch (RuntimeException failure) {
                    outcome = "failed " + failure.getClass().getSimpleName();
                }
                System.out.println("RUN caps." + scenario + " " + outcome);
                BigDecimal free = runtime.journal().findCurrentValue("Account.free", "A").orElse(BigDecimal.ZERO);
                BigDecimal used = runtime.journal().findCurrentValue("Account.used", "A").orElse(BigDecimal.ZERO);
                System.out.println("STATE " + HostedRun.state(text(free), text(used)));
            }
            System.out.println("DONE");
        }
    }
}
