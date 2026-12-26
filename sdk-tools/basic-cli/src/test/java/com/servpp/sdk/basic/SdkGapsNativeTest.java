package com.servpp.sdk.basic;

import com.servpp.lang.test.SppTestCompiler;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Gaps found building a platform of several domains: an unset numeric reads as zero (G4), a native test in a
 * deployment can request scenarios of all its domains (G3), and a played role takes codes only for the enums it maps (G2).
 */
public class SdkGapsNativeTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path fixture() { return Path.of("src", "test", "resources", "sdk-gaps").toAbsolutePath(); }

    @Test public void unsetNumericFactsReadAsZero() throws Throwable {
        assertEquals(3, runNativeSuite(fixture(), fixture().resolve("g4.spptest"), "testing"));
    }

    @Test public void journeyRequestsScenariosOfTheDeployedDomains() throws Throwable {
        assertEquals(1, runNativeSuite(fixture(), fixture().resolve("g3.spptest"), "testing"));
    }

    @Test public void playedRoleNeedsCodesOnlyForMappedEnums() throws Throwable {
        assertEquals(1, runNativeSuite(fixture(), fixture().resolve("g2.spptest"), "testing"));
    }

    @Test public void playedRoleUpdateWritesBackToThePlayerRow() throws Throwable {
        assertEquals(2, runNativeSuite(fixture(), fixture().resolve("g1.spptest"), "testing"));
    }

    /** One domain of the fixture with an application of its own, for the Spring and TypeScript targets. */
    private Path soloSource() throws Exception {
        var source = temporary.newFolder("solo").toPath();
        for (String name : List.of("model.spp", "gapa.phy"))
            Files.copy(fixture().resolve("gapa").resolve(name), source.resolve(name));
        Files.copy(fixture().resolve("g4.spptest"), source.resolve("g4.spptest"));
        String app = Files.readString(fixture().resolve("gapa").resolve("gapa.app")).replaceFirst("^domain gapa;\\s*", "");
        Files.writeString(source.resolve("gapa.app"), """
                domain gapa;
                application gapapp { environment testing { deploy gapa; transactions { mode: LOCAL; resource: gapDb; } } }
                """ + app);
        return source;
    }

    /** The domain gaph alone: it plays its own Holder as Peer. */
    private Path playSource() throws Exception {
        var source = temporary.newFolder("play").toPath();
        for (String name : List.of("model.spp", "gaph.phy", "gaph.app"))
            Files.copy(fixture().resolve("gaph").resolve(name), source.resolve(name));
        Files.writeString(source.resolve("gaph.app"), Files.readString(source.resolve("gaph.app"))
                .replace("deploy gapa;", "").replace("deploy gapb;", ""));
        return source;
    }

    @Test public void springReadsAndUpdatesOnlyTheMappedPlayerFacts() throws Exception {
        var output = temporary.getRoot().toPath().resolve("spring-play");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", playSource().toString(),
                "--out", output.toString(), "--package", "ex.gaps", "--group-id", "ex", "--environment", "testing"});
        String store = Files.readString(output.resolve("src/main/java/ex/gaps/gaph/PeerStore.java"));
        String mapper = Files.readString(output.resolve("src/main/java/ex/gaps/gaph/HolderMapper.java"));
        assertTrue(store, store.contains("holderMapper.sppRead("));
        assertTrue(mapper, mapper.contains("() -> findById(id)"));
        // The locked read goes through the per-transaction row registry (each row locked at most once).
        assertTrue(store, store.contains("holderMapper.sppCurrent("));
        assertTrue(store, store.contains("PERSISTENCE_VERSION_CONFLICT"));
        assertTrue(store, store.contains("participant.setBalance(row.getBalance())"));
        assertTrue(store, store.contains(".setBalance(participant.getBalance())"));
        assertFalse(store, store.contains(".setTier("));
        assertFalse(store, store.contains("Map.entry(\"tier\""));
        assertTrue(store, store.contains("holderMapper.update("));
    }

    /** A played role shows part of its player's row: TypeScript reads the whole row and writes back only the mapped facts. */
    @Test public void typeScriptWritesAPlayedRoleBackThroughTheStoredRow() throws Exception {
        var output = temporary.getRoot().toPath().resolve("ts-play");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", playSource().toString(), "--out",
                output.toString(), "--package", "ex.gaps", "--environment", "testing"});
        String service = Files.readString(output.resolve("src/service.ts"));
        assertTrue(service, service.contains("const $player = model_gaph.read") && service.contains(".update"));
    }

    @Test public void springReadsAnUnsetNumericAsZero() throws Exception {
        var output = temporary.getRoot().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", soloSource().toString(), "--out",
                output.toString(), "--package", "ex.gaps", "--group-id", "ex", "--environment", "testing"});
        String rules = Files.readString(output.resolve("src/main/java/ex/gaps/gapa/ModelRules.java"));
        assertTrue(rules, rules.contains("SppMath.decimal(acct.getFee())") && rules.contains("SppMath.decimal(acct.getRate())"));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            var math = files.filter(file -> file.getFileName().toString().equals("SppMath.java")).findFirst().orElseThrow();
            assertTrue(Files.readString(math).replaceAll("\\s+", " ").contains("if (value == null) { return BigDecimal.ZERO; }"));
        }
    }

    @Test public void typeScriptReadsAnUnsetNumericAsZero() throws Exception {
        var output = temporary.getRoot().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", soloSource().toString(), "--out",
                output.toString(), "--package", "ex.gaps", "--environment", "testing"});
        String decimal = Files.readString(output.resolve("src/decimal.ts"));
        assertTrue(decimal, decimal.contains("value === null || value === undefined) return new Decimal(0)"));
    }

    @Test public void domainTestStillRefusesAnotherDomainOutsideItsDeployment() throws Throwable {
        var source = Path.of("src", "test", "resources", "collection-operators").toAbsolutePath();
        var suite = temporary.newFile("outside.spptest").toPath();
        Files.writeString(suite, """
                domain ops;
                application opsApp;
                test "Another domain is outside the deployment" scenario classifyOrder {
                    request { order = { state = "PAID"; kind = "retail"; qty = 2 } }
                    expect accepted;
                    request gapb.writeNote { note = { id = "N1" } }
                    expect accepted;
                }
                """);
        try {
            runNativeSuite(source, suite, "develop");
            fail("a request into a domain outside the deployment must be refused");
        } catch (Throwable refused) {
            assertTrue(String.valueOf(refused.getMessage()), String.valueOf(refused.getMessage())
                    .contains("gapb.writeNote is outside the test domain"));
        }
    }

    /** Wave 6 gaps 1 and 2: a request that leaves out a list and unset numbers (G5). */
    private Path unsetFields() { return Path.of("src", "test", "resources", "unset-fields").toAbsolutePath(); }

    @Test public void nativeLoopOverAnUnsetListIsEmptyAndCompoundAssignmentReadsAnUnsetNumberAsZero() throws Throwable {
        assertEquals(3, runNativeSuite(unsetFields(), unsetFields().resolve("unset.spptest"), "develop"));
    }

    @Test public void springLoopsOverAnUnsetListAsEmptyAndReadsAnUnsetNumberAsZeroInCompoundAssignment() throws Exception {
        var output = temporary.getRoot().toPath().resolve("spring-unset");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", unsetFields().toString(), "--out",
                output.toString(), "--package", "ex.unset", "--group-id", "ex", "--environment", "develop"});
        String rules = Files.readString(output.resolve("src/main/java/ex/unset/unset/BusinessRules.java"));
        assertTrue(rules, rules.contains("SppCollections.iterable(bag.getMarks())")
                && rules.contains("SppCollections.iterable(bag.getCrates())") && rules.contains("SppCollections.iterable(localC.getPlaced())"));
        assertTrue(rules, rules.contains("SppMath.decimal(bag.getTotal())") && rules.contains("SppMath.decimal(localC.getLoad())"));
        assertFalse(rules, rules.contains("bag.getTotal().add("));
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            Path test = output.resolve("src/test/java/ex/unset/unset/UnsetListsSpringTest.java");
            Files.createDirectories(test.getParent());
            Files.copy(Path.of("src/test/resources/spring-mybatis/UnsetListsSpringTest.java"), test);
            SpringTargetTest.verify(output);
        }
    }

    @Test public void typeScriptLoopsOverAnUnsetListAsEmptyAndReadsAnUnsetNumberAsZeroInCompoundAssignment() throws Exception {
        var output = temporary.getRoot().toPath().resolve("ts-unset");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", unsetFields().toString(), "--out",
                output.toString(), "--tests", unsetFields().toString(), "--environment", "develop"});
        String rules = Files.readString(output.resolve("src/rules.ts"));
        assertTrue(rules, rules.contains("of bag.marks ?? []") && rules.contains("of bag.crates ?? []") && rules.contains("of $local_c!.placed ?? []"));
        assertTrue(rules, rules.contains("add(decimal(bag.total),") && rules.contains("add(decimal($local_c!.load),"));
    }

    private static final int TEXT_CASES = 9;
    private Path textCase() { return Path.of("src", "test", "resources", "text-case").toAbsolutePath(); }

    @Test public void nativeLowerAndUpperChangeAsciiLettersOnly() throws Throwable {
        assertEquals(TEXT_CASES, runNativeSuite(textCase(), textCase().resolve("textcase.spptest"), "develop"));
    }

    @Test public void springEmitsLowerAndUpperThroughSppText() throws Exception {
        var output = temporary.getRoot().toPath().resolve("spring-text-case");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", textCase().toString(), "--out",
                output.toString(), "--tests", textCase().toString(), "--package", "ex.textcase", "--group-id", "ex", "--environment", "develop"});
        String rules = Files.readString(output.resolve("src/main/java/ex/textcase/textcase/BusinessRules.java"));
        assertTrue(rules, rules.contains("SppText.lower(word.getText())") && rules.contains("SppText.upper(word.getText())")
                && rules.contains("SppText.lower(word.getOther())"));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            var text = files.filter(file -> file.getFileName().toString().equals("SppText.java")).findFirst().orElseThrow();
            String source = Files.readString(text);
            assertTrue(source, source.contains("public static String lower(String value)") && source.contains("public static String upper(String value)"));
        }
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verifyProject(output);
    }

    @Test public void typeScriptEmitsLowerAndUpperThroughTextFact() throws Exception {
        var output = temporary.getRoot().toPath().resolve("ts-text-case");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", textCase().toString(), "--out",
                output.toString(), "--tests", textCase().toString(), "--environment", "develop"});
        String rules = Files.readString(output.resolve("src/rules.ts"));
        assertTrue(rules, rules.contains("textFact.lower(word.text)") && rules.contains("textFact.upper(word.text)")
                && rules.contains("textFact.lower(word.other)"));
        String text = Files.readString(output.resolve("src/text.ts"));
        assertTrue(text, text.contains("lower:") && text.contains("upper:"));
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url != null) FailRestoreTsTargetTest.run(output, url, "text-case", TEXT_CASES);
    }

    private int runNativeSuite(java.nio.file.Path source, java.nio.file.Path suite, String environment) throws Throwable {
        var output = temporary.getRoot().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(),
                "--environment", environment});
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
