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
import static org.junit.Assert.assertTrue;

/**
 * A-534 on every backend: the same .spptest (src/test/resources/quantum-snapshot) runs on the native LOCAL backend here;
 * the Spring and TypeScript emit targets run it through scripts/quantum-snapshot-parity.sh and are checked by emit tests below.
 */
public class QuantumSnapshotBackendsTest {
    /** A-546: these fixtures read balances inside updates on purpose (snapshot semantics), so the rule is a warning here. */
    @org.junit.BeforeClass public static void amountReadsAreWarnings() { System.setProperty("spp.rule.QUANTUM_AMOUNT_READS_POSITION", "warning"); }
    @org.junit.AfterClass public static void amountReadsAreErrorsAgain() { System.clearProperty("spp.rule.QUANTUM_AMOUNT_READS_POSITION"); }
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void explicitVersionAdvancesWithinTheConfiguredBudget() throws Throwable {
        Path source = temporary.newFolder("retry").toPath();
        Files.writeString(source.resolve("snap.phy"), """
                domain snap;
                phy { environment testing {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "jdbc:h2:mem:retry;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver"; config table = "records"; }
                    backend snapDb { adapter localJdbc; at snapResource; repository records;
                        config datasourceUrl = "jdbc:h2:mem:retry;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver"; }
                } }
                """);
        Files.writeString(source.resolve("retry.spp"), """
                domain snap;
                Entity Bin { String code; business("Edit count") long version; long qty; }
                Contract Change { long amount; }
                atomic calculate adjust(Bin, Change) { bin.qty += change.amount; }
                atomic update save(Bin);
                Scenario revise(Bin, Change) { findBin; adjust; transaction { save; } }
                Scenario stock(Bin, Change) { transaction { insertBin; } }
                """);
        Files.writeString(source.resolve("retry.app"), """
                domain snap;
                @optimisticRetry(retries="1") { }
                @rejectionStatus(PERSISTENCE_VERSION_CONFLICT="409") { }
                application snapApp { environment testing { deploy snap; transactions { mode: LOCAL; resource: snapResource; } } }
                tables entities { table BIN(Bin) { primarykey(Bin.code); } }
                transactions { default at resource snapResource; }
                scope { local {
                    persist bin update keys (code) compareVersion(bin.version) advanceVersion save;
                } }
                """);
        Path suite = Files.writeString(source.resolve("retry.spptest"), """
                domain snap;
                application snapApp;
                test "version is advanced once" scenario revise {
                    given Bin "A" { code = "A"; qty = 5; version = 2 }
                    request { bin = {code = "A"}; change = {amount = 1} }
                    expect accepted;
                    expect Bin "A".qty == 6;
                    expect Bin "A".version == 3;
                }
                """);
        Path spring = temporary.getRoot().toPath().resolve("spring-mybatis");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--environment", "testing", "--out", spring.toString()});
        String revise = Files.readString(spring.resolve("src/main/java/com/servpp/generated/snap/ReviseService.java"));
        assertTrue(revise, revise.contains("attempt >= 1"));
        Path nest = temporary.getRoot().toPath().resolve("ts-nest");
        var error = org.junit.Assert.assertThrows(com.servpp.sdk.CompilationException.class,
                () -> Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                        "--environment", "testing", "--out", nest.toString()}));
        assertEquals("TS_TARGET_UNSUPPORTED", error.code());
        assertTrue(error.getMessage(), error.getMessage().contains("@optimisticRetry"));
        var results = runNativeSuite(source, suite, "testing");
        try (var files = Files.walk(temporary.getRoot().toPath().resolve("generated/src/main/java"))) {
            var scenario = files.filter(f -> f.endsWith("SimpleRevise.java")).findFirst().orElseThrow();
            assertTrue(Files.readString(scenario).contains("$attempt >= 1"));
        }
        assertEquals(results.toString(), List.of("pass"), List.copyOf(results.values()));
    }

    @Test public void mybatisRoleArrayReadsThePlayersLedger() throws Throwable {
        Path source = temporary.newFolder("mapped").toPath();
        Files.copy(Path.of("src/test/resources/quantum-snapshot/snap.phy"), source.resolve("snap.phy"));
        Files.writeString(source.resolve("mapped.spp"), """
                domain snap;
                Entity Account { String code; quantum long cash; }
                Role Balance { String code; quantum long available; }
                Contract Filter { String code; }
                atomic query load(Filter, Balance[]);
                readonly Scenario browse(Filter, Balance[]) { load; }
                Scenario openAccount(Account, Filter) { transaction { insertAccount; } }
                """);
        Files.writeString(source.resolve("mapped.app"), """
                domain snap;
                application snapApp { environment testing { deploy snap; transactions { mode: LOCAL; resource: snapResource; } } }
                tables entities { table ACCOUNT(Account) { primarykey(Account.code); } }
                transactions { default at resource snapResource; }
                play Balance by snap.Account { code = code; available = cash; }
                scope { local { query balances using mybatis "balance.xml#list" load; } }
                """);
        Path suite = Files.writeString(source.resolve("mapped.spptest"), """
                domain snap;
                application snapApp;
                test "ordinary SQL returns only the player key" scenario browse {
                    given Account "A" { code = "A"; cash = 25 }
                    request { filter = {code = "A"}; balances = [] }
                    expect accepted;
                    expect reply.balances[0].available == 25;
                }
                """);
        var results = runNativeSuite(source, suite, "testing");
        assertEquals(results.toString(), List.of("pass"), List.copyOf(results.values()));
    }

    @Test public void optionalAndAliasedPlayedEndpoints() throws Throwable {
        var results = runMove("""
                origin.cash -> dest.cash : transfer.amount;
                if (transfer.amount > 5) { origin.cash -> third.cash : 1; }
                """, """
                test "unreached endpoint has no row" scenario move {
                    given Account "A" { code = "A"; cash = 20 }
                    given Account "B" { code = "B"; cash = 0 }
                    request { origin = {code = "A"}; dest = {code = "B"}; third = {code = "C"}; transfer = {amount = 4} }
                    expect accepted;
                    expect Account "A".cash == 16;
                    expect Account "B".cash == 4;
                }
                test "both recipients select one position" scenario move {
                    given Account "A" { code = "A"; cash = 20 }
                    given Account "B" { code = "B"; cash = 3 }
                    request { origin = {code = "A"}; dest = {code = "B"}; third = {code = "B"}; transfer = {amount = 6} }
                    expect accepted;
                    expect Account "A".cash == 13;
                    expect Account "B".cash == 10;
                }
                """);
        assertEquals(results.toString(), List.of("pass", "pass"), List.copyOf(results.values()));
    }

    @Test public void skippingAllTransfersIsConserved() throws Throwable {
        var results = runMove("""
                if (transfer.amount > 0) {
                    origin.cash -> dest.cash : transfer.amount;
                    origin.cash -> third.cash : 1;
                }
                """, """
                test "nothing selected" scenario move {
                    given Account "A" { code = "A"; cash = 20 }
                    given Account "B" { code = "B"; cash = 0 }
                    given Account "C" { code = "C"; cash = 0 }
                    request { origin = {code = "A"}; dest = {code = "B"}; third = {code = "C"}; transfer = {amount = 0} }
                    expect accepted;
                    expect Account "A".cash == 20;
                    expect journal count 0;
                }
                """);
        assertEquals(results.toString(), List.of("pass"), List.copyOf(results.values()));
    }

    private java.util.Map<String, String> runMove(String body, String tests) throws Throwable {
        Path source = temporary.newFolder("moves").toPath();
        var storage = Path.of("src/test/resources/quantum-snapshot");
        for (String extension : List.of("app", "phy"))
            Files.copy(storage.resolve("snap." + extension), source.resolve("snap." + extension));
        Files.writeString(source.resolve("move.spp"), """
                domain snap;
                Entity Account { String code; quantum long cash; quantum long hold; }
                Role Origin short origin; Role Dest short dest; Role Third short third;
                take Account as Origin; take Account as Dest; take Account as Third;
                Contract Transfer short transfer { long amount; }
                quantum update send(Origin, Dest, Third, Transfer) {
                    %s
                }
                Scenario move(Origin, Dest, Third, Transfer) {
                    transaction { send bounds { origin.cash: [null, null]; dest.cash: [0, null]; third.cash: [0, null]; }; }
                }
                Scenario openAccount(Account, Transfer) { transaction { insertAccount; } }
                """.formatted(body));
        Path suite = Files.writeString(source.resolve("move.spptest"), "domain snap; application snapApp;\n" + tests);
        return runNativeSuite(source, suite, "testing");
    }

    @Test public void constraintCapturesLocalThreshold() throws Throwable {
        var results = runMove("""
                long floor = transfer.amount;
                origin.cash -> dest.cash : transfer.amount;
                origin.cash -> third.cash : 1;
                check(origin.cash >= floor);
                """, """
                test "local threshold sees both transfers" scenario move {
                    given Account "A" { code = "A"; cash = 20 }
                    given Account "B" { code = "B"; cash = 0 }
                    given Account "C" { code = "C"; cash = 0 }
                    request { origin = {code = "A"}; dest = {code = "B"}; third = {code = "C"}; transfer = {amount = 10} }
                    expect rejected QUANTUM_CONSTRAINT_REJECTED;
                    expect Account "A".cash == 20;
                }
                """);
        assertEquals(results.toString(), List.of("pass"), List.copyOf(results.values()));
    }

    @Test public void laterGivenInSameSpptestReplacesQuantumValue() throws Throwable {
        Path source = temporary.newFolder("later-given").toPath();
        Path fixture = Path.of("src", "test", "resources", "quantum-snapshot");
        for (String name : List.of("snap.spp", "snap.app", "snap.phy"))
            Files.copy(fixture.resolve(name), source.resolve(name));
        Path suite = Files.writeString(source.resolve("later.spptest"), """
                domain snap;
                application snapApp;
                test "later given wins" scenario splitHalves {
                    given Account "A" { code = "A"; cash = 100; hold = 0 }
                    given Account "A" { code = "A"; cash = 40; hold = 0 }
                    given Account "B" { code = "B"; cash = 0; hold = 0 }
                    given Account "C" { code = "C"; cash = 0; hold = 0 }
                    request { origin = { code = "A" }; dest = { code = "B" }; third = { code = "C" }; transfer = { amount = 0 } }
                    expect accepted;
                    expect Account "A".cash == 0;
                    expect Account "B".cash == 20;
                    expect Account "C".cash == 20;
                }
                """);
        var results = runNativeSuite(source, suite, "testing");
        assertEquals(results.toString(), List.of("pass"), List.copyOf(results.values()));
    }

    @Test public void nativeBackendReadsTheSnapshot() throws Throwable {
        var source = Path.of("src", "test", "resources", "quantum-snapshot").toAbsolutePath();
        var results = runNativeSuite(source, source.resolve("snap.spptest"), "testing");
        System.out.println("NATIVE " + results);
        assertEquals(results.toString(), 6, results.size());
        results.forEach((name, outcome) -> assertEquals(name, "pass", outcome));
    }

    @Test public void nativeBackendReadsTheSnapshotInALoop() throws Throwable {
        var source = Path.of("src", "test", "resources", "quantum-snapshot-loop").toAbsolutePath();
        var results = runNativeSuite(source, source.resolve("loop.spptest"), "testing");
        System.out.println("NATIVE-LOOP " + results);
        assertEquals(results.toString(), 1, results.size());
        results.forEach((name, outcome) -> assertEquals(name, "pass", outcome));
    }

    @Test public void nativeBackendReadsTheSnapshotInALoopWithAScalarOrigin() throws Throwable {
        var source = Path.of("src", "test", "resources", "quantum-snapshot-loop-scalar").toAbsolutePath();
        var results = runNativeSuite(source, source.resolve("loop.spptest"), "testing");
        System.out.println("NATIVE-LOOP-SCALAR " + results);
        assertEquals(results.toString(), 1, results.size());
        results.forEach((name, outcome) -> assertEquals(name, "pass", outcome));
    }

    @Test public void tsDeclaresAScalarLoopEndpointOnceBeforeTheLoop() throws Exception {
        Path output = emit("ts-nest", "quantum-snapshot-loop-scalar");
        String service = Files.readString(output.resolve("src/service.ts"));
        int declaration = service.indexOf("const $leg0: Leg");
        assertTrue(service, declaration >= 0);
        assertTrue(service, declaration < service.indexOf("for (const $local_move of"));
    }

    @Test public void springRefusesTheScalarOriginLoopWithTheSameDocumentedError() throws Exception {
        try {
            emit("spring-mybatis", "quantum-snapshot-loop-scalar");
            org.junit.Assert.fail("a collection amount that reads a balance is not lowered on spring-mybatis");
        } catch (Exception expected) {
            assertTrue(String.valueOf(expected), expected.getMessage() != null);
        }
    }

    private Path emit(String target, String resource) throws Exception {
        Path source = Path.of("src", "test", "resources", resource).toAbsolutePath();
        Path output = temporary.getRoot().toPath().resolve(target + "-" + resource);
        Main.run(new String[]{"build", "--target", target, "--environment", "testing", "--source", source.toString(),
                "--tests", source.toString(), "--out", output.toString()});
        return output;
    }

    @Test public void tsLowersEachUpdateAsItsOwnCommandWithChecksBeforeTheBounds() throws Exception {
        Path output = emit("ts-nest", "quantum-snapshot");
        String service = Files.readString(output.resolve("src/service.ts"));
        // one lock/stage/apply per update: halfOf must not join shift's settlement
        assertEquals(service, 7, service.split("new Settlement\\(trx\\)", -1).length - 1);
        assertTrue(service, service.contains("await $settlement.apply(() => {"));
        assertTrue(service, service.contains("QUANTUM_CONSTRAINT_REJECTED"));
        String settlement = Files.readString(output.resolve("src/settlement.ts"));
        assertTrue(settlement, settlement.contains("async apply(constraints?: () => void)"));
    }

    @Test public void springStagesAgainstTheLockedSnapshotAndChecksBeforeTheBounds() throws Exception {
        Path output = emit("spring-mybatis", "quantum-snapshot");
        String all;
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            all = String.join("\n", files.filter(file -> file.toString().endsWith(".java")).map(file -> {
                try { return Files.readString(file); } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
            }).toList());
        }
        assertTrue(all, all.contains("settlement.apply(") && all.contains("() ->"));
        assertTrue(all, all.contains("QUANTUM_CONSTRAINT_REJECTED"));
    }

    @Test public void springRefusesABalanceDependentCollectionAmountInsteadOfReadingTheWrongValue() throws Exception {
        try {
            emit("spring-mybatis", "quantum-snapshot-loop");
            org.junit.Assert.fail("a collection amount that reads a balance is not lowered on spring-mybatis");
        } catch (Exception expected) {
            assertTrue(String.valueOf(expected), expected.getMessage() != null);
        }
    }

    private java.util.Map<String, String> runNativeSuite(java.nio.file.Path source, java.nio.file.Path suite, String environment) throws Throwable {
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
            var results = new java.util.TreeMap<String, String>();
            for (var method : testClass.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(nativeTest)) continue;
                method.setAccessible(true);
                try {
                    method.invoke(test);
                    results.put(method.getName(), "pass");
                } catch (InvocationTargetException failure) {
                    results.put(method.getName(), "FAIL " + failure.getCause());
                }
            }
            return results;
        } finally {
            thread.setContextClassLoader(previous);
        }
    }
}
