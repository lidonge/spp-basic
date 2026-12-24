package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.apache.maven.plugin.AbstractMojoExecutionException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runners.model.MultipleFailureException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * A role played by an entity of another domain, whose model, list and enum facts are declared in the consumer domain
 * under the same names: Spring converts each such fact through the provider JSON binding ({@code $providerJson}, as
 * {@code emitProviderCopy} does) and copies it into the role, as native {@code LocalDomainServices.copyFacts} does.
 * Native is the reference (A-618): when the two types differ, Spring accepts and rejects exactly what native does
 * (play-xdomain-mismatch v1..v5). The conversion stays in the Store after the row is read, so a cached row is never
 * changed (A-591; Spring and ts-nest: the native runner needs appframe-cache for readCache, which this module's tests
 * do not have). Cross-domain write-back stays rejected by the compiler (A-377b).
 */
public class PlayCrossDomainTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static Path fixture(String name) { return Path.of("src", "test", "resources", name).toAbsolutePath(); }

    private static String compact(Path file) throws Exception { return Files.readString(file).replaceAll("\\s+", ""); }

    /** POCKET read through readCache: caffeine (a table with a revision and only flattened facts is row-cached). */
    private static Path cached() { return fixture("play-xdomain-cache"); }

    private static void copyTree(Path from, Path to) throws Exception {
        try (var files = Files.walk(from)) {
            for (var file : files.toList()) {
                var target = to.resolve(from.relativize(file).toString());
                if (Files.isDirectory(file)) Files.createDirectories(target);
                else Files.copy(file, target);
            }
        }
    }

    private Path spring(Path source, String name) throws Exception {
        var output = temporary.getRoot().toPath().resolve(name + "-spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--tests", source.toString(), "--environment", "testing", "--out", output.toString()});
        return output;
    }

    private Path ts(Path source, String name) throws Exception {
        var output = temporary.getRoot().toPath().resolve(name + "-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--tests", source.toString(), "--environment", "testing", "--out", output.toString()});
        return output;
    }

    private static void verifySpring(Path output) throws Exception {
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(output);
    }

    private int nativeSuite(Path source, String suite) throws Throwable {
        return TakeValueCopyTest.runNativeSuite(temporary, source, source.resolve(suite));
    }

    @Test public void nativeReadsTheSameNamedTypesOfAnotherDomain() throws Throwable {
        assertEquals(3, nativeSuite(fixture("play-xdomain"), "play.spptest"));
    }

    @Test public void springConvertsPlayedFactsOfAnotherDomain() throws Exception {
        var output = spring(fixture("play-xdomain"), "play-xdomain");
        var store = compact(output.resolve("src/main/java/com/servpp/generated/b/PayerStore.java"));
        assertFalse(store, store.contains("projectInto("));
        assertTrue(store, store.contains("participant.setAccount(row.getAccount());"));
        for (String fact : List.of("tag", "tags", "blocks"))
            assertTrue(fact + ": " + store, store.contains("SppParticipants.copyBoundFact(providerJson,row,participant,\""
                    + fact + "\",\"" + fact + "\");"));
        assertTrue(store, store.contains("participant.setKind(providerJson.convertValue(row.getKind(),Kind.class));"));
        verifySpring(output);
    }

    @Test public void springReadsThroughTheProviderReadCacheWithoutChangingTheCachedRow() throws Exception {
        var output = spring(cached(), "play-xdomain-cache");
        var store = compact(output.resolve("src/main/java/com/servpp/generated/b/PayerStore.java"));
        assertTrue(store, store.contains("PocketReadCacheInterception.findById("));
        assertTrue(store, store.contains("SppParticipants.copyBoundFact(providerJson,row,participant,\"tag\",\"tag\");"));
        assertFalse(store, store.contains("projectInto("));
        verifySpring(output);
    }

    @Test public void tsReadsTheSameNamedTypesOfAnotherDomain() throws Exception {
        TakeValueCopyTest.runTs(ts(fixture("play-xdomain"), "play-xdomain"));
    }

    @Test public void tsReadsThroughTheProviderReadCache() throws Exception {
        TakeValueCopyTest.runTs(ts(cached(), "play-xdomain-cache"));
    }

    /** v1 the provider type has an extra fact (rejected), v2 the consumer type has one (accepted), v3 long into String
     *  (accepted, as text), v4 enum constants renamed with the same codes (accepted, by code), v5 the consumer enum lacks
     *  the stored code (rejected): the native outcome of each, asserted alike on native and Spring. */
    @Test public void nativeMismatchedTypesBehaveAsRecorded() throws Throwable {
        for (int variant = 1; variant <= 5; variant++)
            assertEquals("v" + variant, 1, nativeSuite(fixture("play-xdomain-mismatch/v" + variant), "v" + variant + ".spptest"));
    }

    @Test public void springMismatchedTypesThatNativeAcceptsAreAccepted() throws Exception {
        for (int variant : new int[]{2, 3, 4})
            verifySpring(spring(fixture("play-xdomain-mismatch/v" + variant), "mismatch-v" + variant));
    }

    /** Native rejects v1 and v5 (the request ends with the conversion error). Spring fails the same read with the same
     *  conversion error and returns no role; it is not a business rejection code, so these run as plain Spring tests. */
    @Test public void springMismatchedTypesThatNativeRejectsFailTheRead() throws Exception {
        for (var variant : List.of(List.of("1", "PlayXdomainExtraFactSpringTest"), List.of("5", "PlayXdomainMissingCodeSpringTest"))) {
            var output = temporary.getRoot().toPath().resolve("mismatch-v" + variant.get(0) + "-spring");
            // Without its .spptest (a source folder's suites are emitted too): the hand-written test replaces it.
            var source = temporary.newFolder("mismatch-v" + variant.get(0)).toPath();
            copyTree(fixture("play-xdomain-mismatch/v" + variant.get(0)), source);
            Files.delete(source.resolve("v" + variant.get(0) + ".spptest"));
            Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                    "--environment", "testing", "--out", output.toString()});
            var store = compact(output.resolve("src/main/java/com/servpp/generated/b/PayerStore.java"));
            assertFalse(store, store.contains("projectInto("));
            if (!Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) continue;
            var test = output.resolve("src/test/java/com/servpp/generated/b/" + variant.get(1) + ".java");
            Files.createDirectories(test.getParent());
            Files.copy(Path.of("src/test/resources/spring-mybatis/" + variant.get(1) + ".java"), test);
            SpringTargetTest.verify(output);
        }
    }

    /** v1 and v5 are known-divergent on ts-nest (task ts-xdomain-play): it passes the provider's facts through unchecked. */
    @Test public void tsMismatchedTypesThatNativeAccepts() throws Exception {
        for (int variant : new int[]{2, 3, 4})
            TakeValueCopyTest.runTs(ts(fixture("play-xdomain-mismatch/v" + variant), "mismatch-v" + variant));
    }

    @Test public void tsMismatchedTypesThatNativeRejectsFailTheRead() throws Exception {
        var failures = new ArrayList<Throwable>();
        for (var variant : List.of(List.of("1", "extra-fact"), List.of("5", "missing-code"))) {
            String name = "v" + variant.getFirst();
            var source = temporary.newFolder("mismatch-" + name).toPath();
            copyTree(fixture("play-xdomain-mismatch/" + name), source);
            // The generated .spptest rejection assertion expects HTTP 400. Expose the ordinary HTTP routes.
            Files.delete(source.resolve(name + ".spptest"));
            var app = source.resolve("b/b.app");
            Files.writeString(app, Files.readString(app) + "\nweb { expose showPayer; }\n");
            var output = ts(source, "mismatch-" + name);
            var tests = Files.createDirectories(output.resolve("test"));
            var template = Path.of("src/main/resources/ts-nest");
            for (String file : List.of("src/provider-fakes.ts", "test/database-case.ts", "vitest.config.ts"))
                Files.copy(template.resolve(file), output.resolve(file));
            // Use the exposed controller with the shared database harness.
            Files.writeString(tests.resolve("controllers.ts"), "export const testControllers = [];\n");
            var vitest = fixture("ts-nest");
            Files.copy(vitest.resolve("played-read.ts"), tests.resolve("played-read.ts"));
            String test = variant.get(1) + ".test.ts";
            Files.copy(vitest.resolve(test), tests.resolve(test));
            try {
                TakeValueCopyTest.runTs(output);
            } catch (AssertionError failure) {
                failures.add(failure);
            }
        }
        MultipleFailureException.assertEmpty(failures);
    }

    @Test public void nullPlayedModelAndEnumAgreeWithNative() throws Throwable {
        var source = temporary.newFolder("play-xdomain-null").toPath();
        copyTree(fixture("play-xdomain"), source);
        Files.delete(source.resolve("play.spptest"));
        Files.writeString(source.resolve("null.spptest"), """
                domain a;
                application twoApp;
                test "null model and enum facts survive cross-domain play" scenario showPocket {
                    given Pocket "P" { account = "P"; tag = null; kind = null; }
                    request b.showPayer { ask = { account = "P" } }
                    expect accepted;
                    expect reply.payer.account == "P";
                    expect reply.payer.tag == null;
                    expect reply.payer.kind == null;
                }
                """);
        assertEquals(1, nativeSuite(source, "null.spptest"));
        TakeValueCopyTest.runTs(ts(source, "play-xdomain-null"));
    }

    /** A-377b: only a same-domain played role may be updated; the compiler keeps rejecting a cross-domain one. */
    @Test public void crossDomainPlayedRoleUpdateStaysRejected() throws Exception {
        var source = temporary.newFolder("play-xdomain-update").toPath();
        copyTree(fixture("play-xdomain"), source);
        Files.delete(source.resolve("play.spptest"));
        var spp = source.resolve("b/b.spp");
        Files.writeString(spp, Files.readString(spp) + """
                atomic calculate rename(Payer) { payer.tag.name = "W"; }
                Scenario retag(Ask, Payer) { transaction { findPayer by ask; rename; updatePayer; } }
                """);
        var app = source.resolve("b/b.app");
        Files.writeString(app, Files.readString(app).replace("scrubPayer; } }", "scrubPayer; retag; } }"));
        for (String target : List.of("spring-mybatis", "ts-nest")) {
            var output = temporary.getRoot().toPath().resolve("update-" + target);
            assertThrows(target, AbstractMojoExecutionException.class, () -> Main.run(new String[]{"build", "--target", target,
                    "--source", source.toString(), "--environment", "testing", "--out", output.toString()}));
        }
        var generated = temporary.getRoot().toPath().resolve("update-native");
        assertThrows(AbstractMojoExecutionException.class, () -> Main.run(new String[]{"generate", "--source", source.toString(),
                "--output", generated.toString(), "--environment", "testing"}));
    }
}
