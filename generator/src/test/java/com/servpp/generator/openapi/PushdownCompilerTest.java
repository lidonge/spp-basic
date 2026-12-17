package com.servpp.generator.openapi;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.amount.AmountExpr;
import com.servpp.calc.CalcBudget;
import com.servpp.calc.CalcInterpreter;
import com.servpp.calc.CalcRejection;
import com.servpp.calc.CalcTree;
import com.servpp.calc.CanonicalJson;
import com.servpp.generator.GeneratorUtil;
import com.servpp.lang.lint.CompilerDiagnostics;
import com.servpp.lang.lint.RepairDiagnostic;
import com.servpp.service.runtime.GeneratedServiceEntry;
import com.servpp.service.transaction.BusinessTransactionRejection;
import com.servpp.service.transaction.SourceTransactionBoundary;
import com.servpp.service.transaction.TransactionMode;
import com.servpp.service.transaction.TransactionPropagation;
import com.servpp.pushdown.PushdownException;
import com.servpp.pushdown.PushdownVerifier;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.apache.maven.plugin.MojoFailureException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.servpp.calc.CalcTree.*;
import static org.junit.Assert.*;

public class PushdownCompilerTest {
    @org.junit.ClassRule public static final MatcherMigrationPending A534_MATCHER_PENDING = new MatcherMigrationPending();
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static final String LOOP = "for (Cell cell : cells) { break; }";
    private static final String CALL = "measure(operands, cells, answer);";
    private static final String APP = resource("calc.app");
    private static final String SPP = resource("calc.spp");
    private static final Path CATALOG = Path.of("resources/META-INF/spp/domains/calc");

    private record Negative(String code, String spp, String app) {
        Negative withHostedAdapter() {
            return new Negative(code, spp, app.replace("adapter jdbcObjectRepository;", "adapter qservicePool;"));
        }
    }

    private static Negative spp(String code, String original, String replacement) {
        assertTrue(original, SPP.contains(original));
        return new Negative(code, SPP.replace(original, replacement), APP);
    }

    private static Negative app(String code, String original, String replacement) {
        assertTrue(original, APP.contains(original));
        return new Negative(code, SPP, APP.replace(original, replacement));
    }

    @Test public void rejectedDeclarationsReportStableIdsAndSourceSpans() throws Exception {
        var cases = List.of(
                app("TARGET_UNKNOWN", "pushdown measure", "pushdown readPool"),
                app("TARGET_UNKNOWN", "measure to pool", "measure to ghost"),
                app("POOL_UNLOCKED", " for update readPool", " readPool"),
                app("POOL_UNBOUNDED", " first 256", ""),
                app("POOL_UNBOUNDED", " first 256", " first 257"),
                app("POOL_MISMATCH", "using pool for update", "using ghost for update"),
                spp("POOL_QUERY_COUNT", "readPool(cells, operands);", ""),
                spp("POOL_QUERY_COUNT", CALL, CALL + "\n        " + CALL),
                spp("LOOP_UNBOUNDED", LOOP, "while (operands.operation > 0) { break; }"),
                spp("LOOP_UNBOUNDED", LOOP, "for (Cell cell : cells) { for (Cell another : cells) { break; } }"),
                spp("IMPURE", LOOP, "externalCalc(operands, answer);"),
                spp("PREFAB_UNDECLARED", LOOP, "decimal fee = missingPrefab(operands.left);"),
                spp("STATEMENT", LOOP, "for (Cell cell : cells) { continue; }"),
                spp("TRANSFER_ENDPOINT", LOOP, "for (Cell cell : cells) { cell.level -> cell.balance : operands.left; }"),
                spp("AMOUNT", LOOP, "for (Cell cell : cells) { cell.balance -> cell.balance : operands.left > 0; }"),
                spp("FIELD_READ", LOOP, "answer.value = cells.length;"),
                spp("WRITE_TARGET", LOOP, "operands.left = operands.right;"),
                spp("PERSIST_MISMATCH", LOOP, "for (Cell cell : cells) { cell.level = operands.left; }"),
                spp("BUDGET", LOOP, "for (Cell cell : cells) {\n" + "answer.value = operands.left;\n".repeat(260) + "}"),
                spp("POOL_SCHEMA", "String(8) cellCode;\n    decimal(24,8) level", "String(8) cellCode; Date updatedAt;\n    decimal(24,8) level"),
                app("BACKEND_UNSUPPORTED", "adapter jdbcObjectRepository;", "adapter qservicePool; config capabilities = \"SERVER_SIDE_AMOUNT\";"),
                app("REQUIRED", "pushdown measure to pool;", "").withHostedAdapter());
        for (var fixture : cases) {
            Path root = temp.newFolder().toPath();
            Path source = source(root, fixture.spp(), fixture.app());
            var diagnostics = new ArrayList<RepairDiagnostic>();
            try (var ignored = CompilerDiagnostics.observe(diagnostics::add)) {
                var failure = assertThrows(fixture.code(), MojoFailureException.class, () -> generate(root, source));
                assertTrue(failure.getMessage(), failure.getMessage().contains("[SPP_PUSHDOWN_" + fixture.code() + "]"));
            }
            assertTrue(fixture.code() + ": " + diagnostics, diagnostics.stream().anyMatch(diagnostic ->
                    diagnostic.code().equals("SPP_PUSHDOWN_" + fixture.code()) && diagnostic.line() >= 1 && diagnostic.column() >= 1
                            && (diagnostic.file().equals("calc.spp") || diagnostic.file().equals("calc.app"))));
            assertFalse(Files.exists(root.resolve(CATALOG).resolve("calcs/measure.calc")));
        }
    }

    @Test public void canonicalJsonOrdersUnicodeScalarsAndRejectsIsolatedSurrogates() {
        var values = Map.of("\uD800\uDC02", 4, "\uE000", 2, "\uD800\uDC01", 3, "a", 1);
        assertEquals("{\"a\":1,\"\uE000\":2,\"\uD800\uDC01\":3,\"\uD800\uDC02\":4}",
                new String(CanonicalJson.encode(values), StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class, () -> CanonicalJson.encode("\uDC00"));
        assertThrows(IllegalArgumentException.class, () -> CanonicalJson.encode("\uD800"));
    }

    @Test public void generatedArtifactIsStableAcrossBuildsAndSourceLocations() throws Exception {
        Path first = temp.newFolder().toPath();
        Path second = temp.newFolder().toPath();
        generate(first, source(first, SPP, APP));
        generate(second, source(second, "// different source positions\n\n" + SPP, APP));
        Path firstCatalog = first.resolve(CATALOG);
        Path secondCatalog = second.resolve(CATALOG);
        for (String name : List.of("calcs/measure.calc", "pools/pool.pool", "calcs.properties", "pools.properties"))
            assertArrayEquals(name, Files.readAllBytes(firstCatalog.resolve(name)), Files.readAllBytes(secondCatalog.resolve(name)));
        byte[] bytes = Files.readAllBytes(firstCatalog.resolve("calcs/measure.calc"));
        var index = new Properties();
        try (var input = Files.newInputStream(firstCatalog.resolve("calcs.properties"))) { index.load(input); }
        assertEquals(CanonicalJson.hash(bytes), index.getProperty("measure"));
        var calc = read(firstCatalog.resolve("calcs/measure.calc"));
        assertEquals("spp-calc/1", calc.get("format"));
        assertEquals("byLevel", map(map(calc, "queries"), "readPool").get("index"));
        assertEquals(CanonicalJson.hash(Files.readAllBytes(firstCatalog.resolve("pools/pool.pool"))),
                map(calc, "pool").get("schemaHash"));
        System.out.println("Stable measure hash: " + index.getProperty("measure"));
    }

    @Test public void aLockedPrimaryKeyReadCanSupplyAScalarPoolParticipant() throws Exception {
        Path root = temp.newFolder().toPath();
        String spp = SPP.replace("Contract Operands short operands {", "Contract Operands short operands { String(8) cellCode;")
                .replace("atomic query readPool(Cell[], Operands)", "atomic query readPool(Cell, Operands)")
                .replace("atomic calculate measure(Operands, Cell[], Answer)", "atomic calculate measure(Operands, Cell, Answer)")
                .replace("Scenario run(Operands, Cell[], Answer)", "Scenario run(Operands, Cell, Answer)")
                .replace("readPool(cells, operands)", "readPool(cell, operands)")
                .replace("measure(operands, cells, answer)", "measure(operands, cell, answer)")
                .replace(LOOP, "answer.value = cell.level;");
        String app = APP.replace("cells where (level >= operands.left) first 256", "cell where (cellCode == operands.cellCode)");
        generate(root, source(root, spp, app));
        var calc = read(root.resolve(CATALOG).resolve("calcs/measure.calc"));
        var query = map(map(calc, "queries"), "readPool");
        assertEquals("cell", query.get("target"));
        assertEquals(1, query.get("first"));
        assertEquals("$primary", query.get("index"));
    }

    @Test public void refundUsesTheFullDeclaredUniqueIndex() throws Exception {
        Path root = temp.newFolder().toPath();
        Path source = Files.createDirectory(root.resolve("source"));
        for (String name : List.of("opex.spp", "opex.app", "opex.phy")) {
            try (var input = Objects.requireNonNull(getClass().getResourceAsStream("/opex-trading/" + name))) {
                Files.write(source.resolve(name), input.readAllBytes());
            }
        }
        generate(root, source);
        var catalog = root.resolve(CATALOG.resolveSibling("opex"));
        var calc = read(catalog.resolve("calcs/refundResting.calc"));
        var pool = read(catalog.resolve("pools/orderPool.pool"));
        var query = map(map(calc, "queries"), "findResting");
        assertEquals("bookOrderId", query.get("index"));
        assertEquals(1, query.get("first"));
        assertEquals(Boolean.TRUE, query.get("forUpdate"));
        assertEquals(List.of("market", "orderId"), CalcTree.<Map<String, Object>>list(query, "terms")
                .stream().map(term -> term.get("field")).toList());

        var index = map(map(pool, "indexes"), "bookOrderId");
        assertEquals(Boolean.TRUE, index.put("unique", false));
        map(calc, "pool").put("schemaHash", CanonicalJson.hash(CanonicalJson.encode(pool)));
        assertEquals("SPP_PUSHDOWN_POOL_UNBOUNDED", assertThrows(PushdownException.class,
                () -> PushdownVerifier.verify(calc, pool, CalcBudget.MAX_POOL_READ, CalcBudget.MAX_STEPS, CalcBudget.MAX_LEGS)).code());

        Path app = source.resolve("opex.app");
        Files.writeString(app, Files.readString(app).replace("unique index bookOrderId", "index bookOrderId"));
        var diagnostics = new ArrayList<RepairDiagnostic>();
        try (var ignored = CompilerDiagnostics.observe(diagnostics::add)) {
            assertThrows(MojoFailureException.class, () -> generate(root, source));
        }
        assertTrue(diagnostics.toString(), diagnostics.stream().anyMatch(diagnostic ->
                diagnostic.code().equals("SPP_PUSHDOWN_POOL_UNBOUNDED")
                        && diagnostic.line() >= 1 && diagnostic.column() >= 1));
    }

    @Test public void decimalMathSurvivesCheckedPushdown() throws Exception {
        Path root = temp.newFolder().toPath();
        String spp = SPP.replace(LOOP, """
                answer.value = ((operands.left ^ (1/12)).ln - 3.ln).abs + e^1 + 2.5.roundHalfEven(0);
                """);
        generate(root, source(root, spp, APP));
        var calc = read(root.resolve(CATALOG).resolve("calcs/measure.calc"));
        var pool = read(root.resolve(CATALOG).resolve("pools/pool.pool"));
        var input = object("operands", object("left", new BigDecimal("2"), "operation", new BigDecimal("-1")),
                "cells", List.of(), "answer", Map.of());
        var result = CalcInterpreter.execute(calc, pool, "readPool", input, null,
                new CalcBudget(CalcBudget.MAX_STEPS, CalcBudget.MAX_LEGS));
        var expected = AmountExpr.parse("math_abs(math_ln(math_root(2, 12)) - math_ln(3)) + math_e() ^ 1 + math_round(2.5, 0)").evaluate(null);
        assertEquals(0, expected.compareTo((BigDecimal) map(result.parameters(), "answer").get("value")));
    }

    @Test public void generatedJavaMatchesInterpreterForFixedSeedAndDecimalBoundaries() throws Exception {
        Path root = temp.newFolder().toPath();
        GeneratedDatabaseFixture.run(root, source(root, SPP, APP), "calc", Differential.class, root.resolve(CATALOG).toString());
    }

    private static Path source(Path root, String spp, String app) throws IOException {
        Path source = Files.createDirectory(root.resolve("source"));
        Files.writeString(source.resolve("calc.spp"), spp);
        Files.writeString(source.resolve("calc.app"), app);
        return source;
    }

    private static void generate(Path root, Path source) throws Exception {
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(), "generated");
    }

    private static String resource(String file) {
        try (var input = Objects.requireNonNull(PushdownCompilerTest.class.getResourceAsStream("/pushdown/" + file))) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new AssertionError(failure);
        }
    }

    private static Map<String, Object> read(Path file) throws IOException {
        return new ObjectMapper().readValue(file.toFile(), new TypeReference<>() { });
    }

    public static final class Differential {
        private record Pair(BigDecimal left, BigDecimal right, int places) {
            Pair(String left, String right, int places) { this(new BigDecimal(left), new BigDecimal(right), places); }
        }

        public static void main(String[] arguments) throws Exception {
            Path catalog = Path.of(arguments[0]);
            var calc = read(catalog.resolve("calcs/measure.calc"));
            var pool = read(catalog.resolve("pools/pool.pool"));
            Class<?> operandsType = Class.forName("generated.calc.model.Operands");
            Class<?> answerType = Class.forName("generated.calc.model.Answer");
            var java = Class.forName("generated.calc.service.SimpleMeasure").getConstructor().newInstance();
            var measure = java.getClass().getMethod("measure", operandsType, List.class, answerType);
            var value = answerType.getMethod("getValue");
            var mapper = new ObjectMapper();
            var pairs = new ArrayList<>(List.of(
                    new Pair("1", "3", 2), new Pair("1", "4", 2), new Pair("1", "8", 2), new Pair("0.125", "1", 2),
                    new Pair("-0.125", "1", 2), new Pair("-1.9", "3", 0), new Pair("-17", "5", 0),
                    new Pair("17", "-5", 0), new Pair("1", "0", 2), new Pair("1", "1099511627776", 30),
                    new Pair("1", "1208925819614629174706176", 60),
                    new Pair("1.0", "1.00", 1), new Pair("0", "1E-100", 100),
                    new Pair("1E99", "100", 0), new Pair("9E-100", "0.9", 100), new Pair("1E101", "2", 2),
                    new Pair("1", "3", 101), new Pair("1", "3", -1)));
            int boundaries = pairs.size();
            var amountExpressions = List.of("$a + $b", "$a - $b", "$a * $b", "$a / $b", "$a % $b",
                    "roundDown($a / $b, @places)", "roundUp($a / $b, @places)",
                    "roundHalfUp($a, @places)", "roundHalfEven($a, @places)", "roundHalfEven($a / $b, @places)",
                    "roundUp($a, @places)", "roundDown($a, @places)").stream().map(AmountExpr::parse).toList();
            // Preserve the R0 random sequence, including the separate sign draw for the divisor.
            var random = new Random(918711);
            for (int i = 0; i < 1_000; i++) {
                var a = BigDecimal.valueOf(random.nextInt(2_000_000) - 1_000_000L, random.nextInt(11));
                int nonzero = random.nextInt(1, 1_000_000) * (random.nextBoolean() ? 1 : -1);
                var b = BigDecimal.valueOf(nonzero, random.nextInt(11));
                pairs.add(new Pair(a, b, 2));
            }
            for (int index = 0; index < pairs.size(); index++) for (int operator = 0; operator < amountExpressions.size(); operator++) {
                Pair pair = pairs.get(index);
                int places = index >= boundaries && (operator == 5 || operator == 11) ? 0 : pair.places();
                var data = object("left", pair.left(), "right", pair.right(), "places", BigDecimal.valueOf(places),
                        "operation", BigDecimal.valueOf(operator));
                var args = object("operands", data, "cells", List.of(), "answer", Map.of());
                Object left = outcome(() -> {
                    var interpreted = CalcInterpreter.execute(calc, pool, "readPool", args, null,
                            new CalcBudget(CalcBudget.MAX_STEPS, CalcBudget.MAX_LEGS));
                    return map(interpreted.parameters(), "answer").get("value");
                });
                Object right = outcome(() -> {
                    Object answer = answerType.getConstructor().newInstance();
                    GeneratedServiceEntry.inTestScenario(() -> {
                        try {
                            measure.invoke(java, mapper.convertValue(data, operandsType), new ArrayList<>(), answer);
                            return null;
                        } catch (InvocationTargetException failure) {
                            throw (RuntimeException) failure.getCause();
                        } catch (ReflectiveOperationException failure) {
                            throw new AssertionError(failure);
                        }
                    });
                    return value.invoke(answer);
                });
                assertEquals(pair + " operator " + operator, left, right);
                if (index >= boundaries) {
                    BigDecimal expected = amountExpressions.get(operator).evaluate(new AmountExpr.Env() {
                        @Override public BigDecimal operand(String name) { return name.equals("a") ? pair.left() : pair.right(); }
                        @Override public BigDecimal param(String name) { return BigDecimal.valueOf(places); }
                    });
                    assertEquals(pair + " AmountExpr operator " + operator, CanonicalJson.decimal(expected), right);
                }
            }
            var oversized = Collections.nCopies(257, Map.of());
            var input = object("operands", object("operation", BigDecimal.valueOf(-1)), "cells", oversized);
            assertEquals(CalcBudget.EXCEEDED, outcome(() -> CalcInterpreter.execute(calc, pool, "readPool", input,
                    null, new CalcBudget(CalcBudget.MAX_STEPS, CalcBudget.MAX_LEGS))));
            var cell = Class.forName("generated.calc.model.Cell").getConstructor().newInstance();
            var noOperation = mapper.convertValue(Map.of("operation", -1), operandsType);
            Object overBudget = outcome(() -> GeneratedServiceEntry.inTestScenario(() -> {
                try {
                    return measure.invoke(java, noOperation, Collections.nCopies(257, cell), answerType.getConstructor().newInstance());
                } catch (InvocationTargetException failure) {
                    throw (RuntimeException) failure.getCause();
                } catch (ReflectiveOperationException failure) {
                    throw new AssertionError(failure);
                }
            }));
            assertEquals(CalcBudget.EXCEEDED, overBudget);
            var checks = List.of(
                    List.of(12, "3", "3", "3"),
                    List.of(12, "4", "3", "LIMIT_REJECTED"),
                    List.of(13, "2147483648", "0", "2147483648"),
                    List.of(13, "9223372036854775807", "0", "9223372036854775807"),
                    List.of(13, "-9223372036854775808", "0", "-9223372036854775808"),
                    List.of(13, "9223372036854775808", "0", "OVERFLOW"),
                    List.of(13, "-9223372036854775809", "0", "OVERFLOW"),
                    List.of(13, "1.01", "0", "OVERFLOW"),
                    List.of(14, "999.990", "0", "999.99"),
                    List.of(14, "1000", "0", "OVERFLOW"),
                    List.of(14, "1.001", "0", "OVERFLOW"),
                    List.of(15, "999999999999999.99", "0", "999999999999999.99"),
                    List.of(15, "1000000000000000", "0", "OVERFLOW"));
            for (var check : checks) {
                int operation = (int) check.getFirst();
                String field = switch (operation) {
                    case 12 -> "value";
                    case 13 -> "integerValue";
                    case 14 -> "fixedValue";
                    default -> "defaultValue";
                };
                var data = Map.of("left", new BigDecimal(check.get(1).toString()),
                        "right", new BigDecimal(check.get(2).toString()), "operation", operation);
                var original = new LinkedHashMap<String, Object>();
                var args = object("operands", data, "cells", List.of(), "answer", original);
                Object interpreted = outcome(() -> map(CalcInterpreter.execute(calc, pool, "readPool", args, null,
                        new CalcBudget(CalcBudget.MAX_STEPS, CalcBudget.MAX_LEGS)).parameters(), "answer").get(field));
                assertTrue("Interpreter did not mutate caller-owned output", original.isEmpty());
                var answer = answerType.getConstructor().newInstance();
                Object generated = outcome(() -> {
                    GeneratedServiceEntry.inTestScenario(() -> {
                        SourceTransactionBoundary.execute(TransactionPropagation.REQUIRED, TransactionMode.LOCAL, () -> {
                            try {
                                measure.invoke(java, mapper.convertValue(data, operandsType), List.of(), answer);
                            } catch (InvocationTargetException failure) {
                                throw (RuntimeException) failure.getCause();
                            } catch (ReflectiveOperationException failure) {
                                throw new AssertionError(failure);
                            }
                        });
                        return null;
                    });
                    return answerType.getMethod("get" + Character.toUpperCase(field.charAt(0)) + field.substring(1))
                            .invoke(answer);
                });
                assertEquals(check.toString(), check.getLast(), interpreted.toString());
                assertEquals(check.toString(), interpreted.toString(), generated.toString());
            }
            var ordinary = Class.forName("generated.calc.service.SimpleExternalCalc").getConstructor().newInstance();
            var unbounded = mapper.convertValue(Map.of("left", new BigDecimal("1." + "0".repeat(101))), operandsType);
            Object ordinaryAnswer = answerType.getConstructor().newInstance();
            GeneratedServiceEntry.inTestScenario(() -> {
                try {
                    return ordinary.getClass().getMethod("externalCalc", operandsType, answerType)
                            .invoke(ordinary, unbounded, ordinaryAnswer);
                } catch (ReflectiveOperationException failure) {
                    throw new AssertionError(failure);
                }
            });
            assertEquals(0, BigDecimal.ONE.compareTo((BigDecimal) value.invoke(ordinaryAnswer)));
            System.out.println(pairs.size() * amountExpressions.size() + " generated Java vs interpreter decimal comparisons");
        }

        @FunctionalInterface interface Operation { Object evaluate() throws Exception; }

        private static Object outcome(Operation operation) throws Exception {
            try {
                Object value = operation.evaluate();
                return value instanceof BigDecimal number ? CanonicalJson.decimal(number) : value;
            } catch (ArithmeticException failure) {
                return failure.getMessage().toLowerCase(Locale.ROOT).contains("zero") ? "DIVISION_BY_ZERO" : failure.getMessage();
            } catch (CalcRejection | BusinessTransactionRejection failure) {
                return failure.getMessage();
            }
        }
    }
}
