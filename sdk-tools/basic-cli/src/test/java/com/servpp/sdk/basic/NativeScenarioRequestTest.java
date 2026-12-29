package com.servpp.sdk.basic;

import com.servpp.lang.test.SppTestCompiler;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class NativeScenarioRequestTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void legacyBigDecimalIsRejectedBeforeRequestGeneration() throws Exception {
        var source = temporary.newFile("amounts.spp").toPath();
        Files.writeString(source, "domain amounts; Contract Input { BigDecimal(5,2) amount; }");
        var compiler = new com.servpp.lang.SppCompiler(source.toFile(), new com.servpp.lang.models.SppProject());
        var failure = org.junit.Assert.assertThrows(java.io.IOException.class, compiler::parse);
        assertTrue(failure.getMessage(), failure.getMessage().contains("BigDecimal: write decimal"));
    }

    @Test public void nativeDecodesPhysicalDecimalRequests() throws Exception {
        var source = temporary.newFolder().toPath();
        Files.writeString(source.resolve("amounts.spp"), """
                domain amounts;
                Contract Input short input {
                    decimal(5,2) standard;
                    decimal(5,2,HALF_UP) custom;
                    decimal(5,0) whole;
                    decimal(5,0) large;
                }
                Enum Refusal { INVALID }
                atomic check validate(Input) { require(input.standard >= 0, Refusal.INVALID); }
                readonly Scenario inspect(Input) { validate(input); }
                readonly Scenario mapped(Input) { validate(input); }
                """);
        Files.writeString(source.resolve("amounts.app"), """
                domain amounts;
                application amountsApp { environment testing { deploy amounts; } }
                scope { local { validate; inspect; mapped; } }
                @parameter(path="mapped", method="POST")
                @payload(request="input.standard=body.standard, input.custom=body.custom, input.whole=body.whole, input.large=body.large",
                         response="standard=input.standard, custom=input.custom, whole=input.whole, large=input.large")
                { mapped; }
                web { expose inspect; expose mapped; }
                """);
        Files.writeString(source.resolve("amounts.phy"), """
                domain amounts;
                phy { environment testing {
                    numeric {
                        override Input.custom with java.lang.String using %s.TextAdapter;
                        override Input.whole with long;
                        override Input.large with BigInteger;
                    }
                } }
                """.formatted(getClass().getName()));
        Files.writeString(source.resolve("amounts.spptest"), """
                domain amounts;
                application amountsApp;
                test "accept input" scenario inspect { request { input = { standard = 1 } } expect accepted; }
                """);
        NativeHttpApp.run(temporary, source, "amounts.spptest", "com.servpp.generated.AmountsAppApplication",
                (client, port, loader) -> {
            var json = new com.fasterxml.jackson.databind.ObjectMapper();
            for (String path : List.of("/api/amounts.inspect", "/amounts/mapped")) {
                boolean envelope = path.startsWith("/api/");
                for (String field : List.of("standard", "custom", "whole", "large")) {
                    String data = "{\"" + field + "\":1.235}";
                    var reply = EnumRequestTargetsTest.post(client, port, path, envelope ? "{\"input\":" + data + "}" : data);
                    assertEquals(reply.body(), 200, reply.statusCode());
                    var body = json.readTree(reply.body());
                    var value = (envelope ? body.at("/participants/input") : body).path(field);
                    String expected = switch (field) {
                        case "standard" -> "1.23";
                        case "custom" -> "encoded:1.24";
                        default -> "1";
                    };
                    assertEquals(path + " " + field, expected, value.asText());

                    data = "{\"" + field + "\":100000}";
                    reply = EnumRequestTargetsTest.post(client, port, path, envelope ? "{\"input\":" + data + "}" : data);
                    assertEquals(reply.body(), 400, reply.statusCode());
                    assertEquals("QUANTUM_AMOUNT_ARITHMETIC", json.readTree(reply.body()).path(envelope ? "error" : "code").asText());
                }
            }
        });
    }

    public static final class TextAdapter implements com.servpp.service.numeric.NumericAdapter<String> {
        public String literal(String value) { return "encoded:" + value; }
        public String add(String a, String b) { throw new UnsupportedOperationException(); }
        public String subtract(String a, String b) { throw new UnsupportedOperationException(); }
        public String multiply(String a, String b) { throw new UnsupportedOperationException(); }
        public String divide(String a, String b) { throw new UnsupportedOperationException(); }
        public String remainder(String a, String b) { throw new UnsupportedOperationException(); }
        public String negate(String value) { throw new UnsupportedOperationException(); }
        public int compare(String a, String b) { throw new UnsupportedOperationException(); }
        public String round(String value, int places, java.math.RoundingMode mode) { throw new UnsupportedOperationException(); }
    }

    @Test public void calculationMetadataIncludesDateAndIndexedMemberOperands() throws Throwable {
        var source = temporary.newFolder().toPath();
        Files.writeString(source.resolve("members.spp"), """
                domain members;
                Contract Input short in { int year; int at; }
                Contract Output short out { int value; }
                Contract Entry short entry, entries { int number; }
                atomic calculate calculateValue(Input, Output, Entry[]) {
                    out.value = Date(in.year, 1, 2).day + entries[in.at].number;
                }
                readonly Scenario measure = calculateValue;
                """);
        Files.writeString(source.resolve("members.app"), """
                domain members;
                application membersApp { environment testing { deploy members; } }
                """);
        var suite = temporary.newFile("members.spptest").toPath();
        Files.writeString(suite, """
                domain members;
                application membersApp;
                test "Members of a constructed date and an indexed item" scenario measure {
                    request { in = { year = 2024; at = 1 }; entries = [{ number = 4 }, { number = 7 }] }
                    expect accepted;
                    expect reply.out.value == 9;
                }
                """);
        assertEquals(1, runNativeSuite(source, suite));
        var java = Files.readString(temporary.getRoot().toPath().resolve(
                "generated/src/main/java/com/servpp/generated/members/service/SimpleCalculateValue.java"));
        assertTrue(java, java.contains("getCalculationAssignments()"));
        assertTrue(java, java.contains("java.util.List.of(\"Input.year\", \"entries\", \"Input.at\")"));
        assertTrue(java, java.contains(".day + entries[in.at].number"));
    }

    @Test public void nativeUsesPhysicalDecimalInCalculations() throws Throwable {
        Path source = Path.of("src/test/resources/physical-decimal").toAbsolutePath();
        assertEquals(1, runNativeSuite(source, source.resolve("amounts.spptest")));
    }

    @Test public void nativeCalculateExecutesMathAndReportsBusinessErrors() throws Throwable {
        var source = temporary.newFolder().toPath();
        Files.writeString(source.resolve("mathcase.spp"), """
                domain mathcase;
                Role Input {
                    int base;
                    int exponent;
                    decimal(38,0) power;
                    decimal(38,34) logarithm;
                    decimal(38,34) literalLogarithm;
                    int distance;
                    int rounded;
                }
                atomic calculate evaluate(Input) {
                    input.power = input.base ^ input.exponent;
                    input.logarithm = (input.base + 1).ln;
                    input.literalLogarithm = 3.ln;
                    input.distance = ((input.base - 5).abs - input.exponent.abs).abs;
                    input.rounded = 2.5.roundHalfEven(0);
                }
                Scenario computeMath(Input) { evaluate; }
                """);
        Files.writeString(source.resolve("mathcase.app"), """
                domain mathcase;
                application testApp { environment testing { deploy mathcase; } }
                scope { local { evaluate; computeMath; } }
                """);
        var suite = temporary.newFile("math.spptest").toPath();
        try (var resource = getClass().getResourceAsStream("/math-operators/math.spptest")) {
            Files.write(suite, java.util.Objects.requireNonNull(resource).readAllBytes());
        }
        assertEquals(3, runNativeSuite(source, suite));
    }

    @Test public void nativeRequestsFollowTheScenarioInputHeaderBinding() throws Throwable {
        var source = temporary.newFolder().toPath();
        Files.writeString(source.resolve("quota.spp"), """
                domain quota;
                Role Quota { int capacity; int remaining; }
                atomic calculate assess(Quota) { quota.remaining = quota.capacity; }
                readonly Scenario preview(Quota) { assess; }
                Scenario assessQuota(Quota) { assess; }
                readonly Scenario previewWithHeader(Quota) { assess; }
                Scenario assessWithHeader(Quota) { assess; }
                """);
        Files.writeString(source.resolve("quota.app"), """
                domain quota;
                application testApp { environment testing { deploy quota; } }
                header requestContext { unique String globalSerialNumber; }
                header responseContext { String status; }
                scope {
                    local { assess; preview; assessQuota; }
                    local(in requestContext, out responseContext) { previewWithHeader; assessWithHeader; }
                }
                """);
        var suite = temporary.newFile("quota.spptest").toPath();
        Files.writeString(suite, """
                domain quota;
                application testApp;

                test "Readonly without input header" scenario preview {
                    request { quota = { capacity = 1 } }
                    expect accepted;
                    expect reply.quota.remaining == 1;
                }
                test "Ordinary without input header" scenario assessQuota {
                    request { quota = { capacity = 2 } }
                    expect accepted;
                    expect reply.quota.remaining == 2;
                }
                test "Readonly with explicit input header" scenario previewWithHeader {
                    request { appHeader = { globalSerialNumber = "preview-3" }; quota = { capacity = 3 } }
                    expect accepted;
                    expect reply.quota.remaining == 3;
                    expect reply.AppHeader.globalSerialNumber == "preview-3";
                }
                test "Ordinary with automatic input header" scenario assessWithHeader {
                    request { quota = { capacity = 4 } }
                    expect accepted;
                    expect reply.quota.remaining == 4;
                    expect reply.AppHeader.globalSerialNumber != null;
                }
                """);
        assertEquals(4, runNativeSuite(source, suite));
    }

    @Test public void parenthesizedDecimalOperandsUseTheSameDefaultsAsBareOperands() throws Throwable {
        var source = temporary.newFolder().toPath();
        Files.writeString(source.resolve("amounts.spp"), """
                domain amounts;
                Contract Bag {
                    decimal(10,2) total;
                    decimal(10,2)? delta;
                    decimal(10,2)? copied;
                    boolean positive;
                }
                atomic calculate addUp(Bag) {
                    bag.total += ((bag.delta));
                    bag.positive = (bag.delta) > 0;
                    bag.copied = (bag.delta);
                }
                Scenario sumUp = addUp;
                """);
        Files.writeString(source.resolve("amounts.app"), """
                domain amounts;
                application amountsApp { environment testing { deploy amounts; } }
                """);
        var suite = temporary.newFile("amounts.spptest").toPath();
        Files.writeString(suite, """
                domain amounts;
                application amountsApp;
                test "Missing operands and nullable copy" scenario sumUp {
                    request { bag = {} }
                    expect accepted;
                    expect reply.bag.total == 0;
                    expect reply.bag.positive == false;
                    expect reply.bag.delta == null;
                    expect reply.bag.copied == null;
                }
                test "Add a present decimal" scenario sumUp {
                    request { bag = { total = 2.00; delta = 1.25 } }
                    expect accepted;
                    expect reply.bag.total == 3.25;
                    expect reply.bag.positive == true;
                    expect reply.bag.copied == 1.25;
                }
                """);
        assertEquals(2, runNativeSuite(source, suite));
    }

    /** A Date column on an APP table must not fail the stored-image check of a later update (PERSISTENCE_VERSION_CONFLICT). */
    @Test public void entityWithDateUpdatesWithoutVersionConflict() throws Throwable {
        runDateVersionCase("/date-version-update/");
    }

    @Test public void entityWithDateUpdatesWithoutVersionConflictWithoutQuantumStore() throws Throwable {
        runDateVersionCase("/date-version-update/plain/");
    }

    private void runDateVersionCase(String fixture) throws Throwable {
        var source = temporary.newFolder().toPath();
        for (String name : List.of("datecase.spp", "datecase.app", "datecase.phy")) copyResource(fixture + name, source.resolve(name));
        var suite = temporary.newFile("dateversion.spptest").toPath();
        copyResource("/date-version-update/dateversion.spptest", suite);
        assertEquals(1, runNativeSuite(source, suite));
    }

    private void copyResource(String resource, java.nio.file.Path target) throws Exception {
        try (var input = getClass().getResourceAsStream(resource)) {
            Files.write(target, java.util.Objects.requireNonNull(input, resource).readAllBytes());
        }
    }

    private int runNativeSuite(java.nio.file.Path source, java.nio.file.Path suite) throws Throwable {
        var output = temporary.getRoot().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(),
                "--environment", "testing"});
        var generated = SppTestCompiler.compile(suite.getFileName().toString(), Files.readString(suite));
        var testJava = temporary.newFile(generated.className() + ".java").toPath();
        Files.writeString(testJava, generated.javaSource());

        var classes = temporary.newFolder().toPath();
        String classpath = System.getProperty("java.class.path");
        var arguments = new ArrayList<>(List.of("-classpath", classpath, "-d", classes.toString(), testJava.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        var diagnostics = new ByteArrayOutputStream();
        int compiled = ToolProvider.getSystemJavaCompiler()
                .run(null, diagnostics, diagnostics, arguments.toArray(String[]::new));
        assertEquals(diagnostics.toString(), 0, compiled);

        // The native runner loads generated catalogues from its own classloader.
        var urls = new ArrayList<>(List.of(classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()));
        for (String entry : classpath.split(File.pathSeparator)) urls.add(new File(entry).toURI().toURL());
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            thread.setContextClassLoader(loader);
            var testClass = loader.loadClass(SppTestCompiler.PACKAGE + "." + generated.className());
            var nativeTest = loader.loadClass("org.junit.jupiter.api.Test").asSubclass(java.lang.annotation.Annotation.class);
            var test = testClass.getConstructor().newInstance();
            int executed = 0;
            for (var method : testClass.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(nativeTest)) continue;
                method.setAccessible(true);
                try {
                    method.invoke(test);
                } catch (InvocationTargetException failure) {
                    throw failure.getCause();
                }
                executed++;
            }
            return executed;
        } finally {
            thread.setContextClassLoader(previous);
        }
    }
}
