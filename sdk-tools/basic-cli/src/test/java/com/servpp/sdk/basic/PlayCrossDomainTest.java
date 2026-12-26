package com.servpp.sdk.basic;

import com.servpp.sdk.CompilationException;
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
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Native, Spring and ts-nest bind same-named model, list and enum facts to the consumer domain's types after
 * finding the player. The v1–v5 fixtures cover compatible facts and failed reads. Spring also checks
 * the provider read cache. The corresponding ts-nest test checks the business result with the APP
 * readCache key present. The compiler rejects cross-domain write-back.
 */
public class PlayCrossDomainTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static Path fixture(String name) { return Path.of("src", "test", "resources", name).toAbsolutePath(); }

    private static String compact(Path file) throws Exception { return Files.readString(file).replaceAll("\\s+", ""); }

    /** The cross-domain play fixture with readCache: caffeine in the provider APP. */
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

    @Test public void nativePlayedRoleReadsStoredMembers() throws Throwable {
        assertEquals(1, nativeSuite(fixture("play-members"), "book.spptest"));
    }

    @Test public void springPlayedRoleReadsStoredMembers() throws Exception {
        verifySpring(spring(fixture("play-members"), "play-members"));
    }

    @Test public void nativePlayedRoleReadsMembersFromAFake() throws Throwable {
        assertEquals(1, nativeSuite(fixture("ngr-gaps/play-collection"), "b/provider.spptest"));
    }

    @Test public void springPlayedRoleReadsStoredMembersOfAnotherDomain() throws Exception {
        verifySpring(spring(fixture("ngr-gaps/play-collection"), "play-collection"));
    }

    @Test public void tsPlayedRoleReadsStoredMembers() throws Exception {
        var output = ts(fixture("play-members"), "play-members");
        TakeValueCopyTest.runTs(output);
        if (System.getenv("SPP_TS_TEST_DATABASE_URL") != null)
            System.out.println("[play-members ts-nest on PostgreSQL] passed");
    }

    private static Path ownTable() { return fixture("play-xdomain-own-table"); }

    private Path ownTableVariant(String name) throws Exception {
        var source = temporary.newFolder(name).toPath();
        copyTree(ownTable(), source);
        return source;
    }

    private static void replace(Path source, String file, String before, String after) throws Exception {
        var path = source.resolve(file);
        var text = Files.readString(path);
        assertTrue(file, text.contains(before));
        Files.writeString(path, text.replace(before, after));
    }

    private static String consumerService(Path output) throws Exception {
        return Files.readString(output.resolve("src/domains/b/service.ts"));
    }

    @Test public void tsPlayedRoleReadsTheDeclaredProviderOverASameNamedLocalTable() throws Exception {
        var output = ts(ownTable(), "own-table");
        var service = consumerService(output).split("async showPayer", 2)[1];
        assertTrue(service, service.contains("repository_a.findPocket("));
        assertFalse(service, service.contains("repository.findPocket("));
        TakeValueCopyTest.runTs(output);
    }

    @Test public void springPlayedRoleReadsTheDeclaredProviderOverASameNamedLocalTable() throws Exception {
        var output = spring(ownTable(), "own-table");
        var store = compact(output.resolve("src/main/java/com/servpp/generated/b/PayerStore.java"));
        assertTrue(store, store.contains("com.servpp.generated.a.PocketMapper"));
        verifySpring(output);
    }

    /** The native DDL catalog indexes business types by simple name, independently of play. */
    @Test public void nativeCatalogRejectsTwoTablesForTheSameBusinessTypeName() throws Exception {
        // The detailed diagnostic is printed by the compiler worker process, so run the CLI as a child process.
        var log = temporary.getRoot().toPath().resolve("native.log");
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), "com.servpp.sdk.basic.Main", "generate",
                "--source", ownTable().toString(), "--output", temporary.getRoot().toPath().resolve("native").toString(),
                "--environment", "testing").redirectErrorStream(true).redirectOutput(log.toFile()).start();
        assertTrue(process.waitFor(5, java.util.concurrent.TimeUnit.MINUTES));
        var text = Files.readString(log);
        assertNotEquals(text, 0, process.exitValue());
        assertTrue(text, text.contains("maps business type Pocket to multiple tables"));
    }

    /** A transfer leg of a played role addresses the provider table, not a same-named table of the consumer domain. */
    @Test public void tsPlayedTransferLegsAddressTheDeclaredProvider() throws Exception {
        var output = ts(fixture("play-xdomain-own-table-quantum"), "own-table-quantum");
        var service = consumerService(output);
        assertTrue(service, service.contains("repository_a.findPocket("));
        assertFalse(service, service.contains("repository.findPocket("));
    }

    /** Neither target reads a played participant collection from the provider; TS must not read the consumer table instead. */
    @Test public void tsPlayedParticipantsAreNotReadFromASameNamedLocalTable() throws Exception {
        var source = ownTableVariant("participants");
        replace(source, "b/b.spp", "readonly Scenario showPayer",
                "readonly Scenario showAll(Payer[]) { findPayer; }\nreadonly Scenario showPayer");
        replace(source, "b/b.app", "showPayer;", "showAll; showPayer;");
        var error = assertThrows(CompilationException.class, () -> ts(source, "participants"));
        assertTrue(error.toString(), error.getMessage().contains("CRUD findPayerCollection"));
    }

    @Test public void tsPlayedCollectionComesFromTheProviderRow() throws Exception {
        var source = ownTableVariant("blocks");
        replace(source, "a/a.spp", "Entity Pocket", "Entity Block { String blockNo; long blocked; }\nEntity Pocket");
        replace(source, "a/a.spp", "long size;", "long size; Block[] blocks;");
        replace(source, "b/b.spp", "Role Payer { String account; long size;", """
                Role Block { String blockNo; long blocked; }
                Role Payer { String account; long size; Block[] blocks;""");
        replace(source, "b/b.app", "size = size;", "size = size; blocks = blocks;");
        replace(source, "own.spptest", "size = 7 }", "size = 7; blocks = [{ blockNo = \"B1\"; blocked = 3 }] }");
        replace(source, "own.spptest", "expect reply.payer.size == 7;", """
                expect reply.payer.size == 7;
                    expect reply.payer.blocks[0].blocked == 3;""");
        var output = ts(source, "blocks");
        var service = consumerService(output);
        assertTrue(service, service.contains("repository_a.findPocket("));
        assertTrue(service, service.contains("model.$readPlayedFact($player.blocks, \"Payer.blocks\""));
        TakeValueCopyTest.runTs(output);
    }

    @Test public void tsRejectsPlayedCodeTablesBeforeSelectingARepository() throws Exception {
        var source = ownTableVariant("codes");
        replace(source, "a/a.spp", "long size;", "long size; String status;");
        replace(source, "b/b.spp", "Role Payer { String account; long size;", """
                Enum State { OPEN: "O" }
                Role Payer { String account; long size; State state;""");
        replace(source, "b/b.app", "size = size;", "size = size; state = status { OPEN: \"O\"; };");
        var error = assertThrows(CompilationException.class, () -> ts(source, "codes"));
        assertTrue(error.toString(), error.getMessage().contains("APP role provider play Payer"));
    }

    @Test public void nativeReadsTheSameNamedTypesOfAnotherDomain() throws Throwable {
        assertEquals(3, nativeSuite(fixture("play-xdomain"), "play.spptest"));
    }

    /** Native: a played role whose fact refers to itself is refused with PARTICIPANT_REFERENCE_CYCLE (the facts are handed to the provider). */
    @Test public void nativeRefusesPlayedFactsThatReferToThemselves() throws Throwable {
        assertEquals(2, nativeSuite(fixture("slot-reference-cycle-play"), "play.spptest"));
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

    /** v2, v3 and v4 match native. The hand-written Vitest cases cover the internal read failures in v1 and v5. */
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

    private Path variant(String base, String name) throws Exception {
        var source = temporary.newFolder(name).toPath();
        copyTree(fixture(base), source);
        try (var suites = Files.list(source)) {
            for (var suite : suites.filter(file -> file.toString().endsWith(".spptest")).toList()) Files.delete(suite);
        }
        return source;
    }

    /** The read fails on TypeScript: both routes answer 500 and the service throws a plain Error (played-read.ts). */
    private void tsReadFails(Path source, String name, String vitest) throws Exception {
        var app = source.resolve("b/b.app");
        Files.writeString(app, Files.readString(app) + "\nweb { expose showPayer; }\n");
        var output = ts(source, name);
        var tests = Files.createDirectories(output.resolve("test"));
        var template = Path.of("src/main/resources/ts-nest");
        for (String file : List.of("src/provider-fakes.ts", "test/database-case.ts", "vitest.config.ts"))
            Files.copy(template.resolve(file), output.resolve(file));
        Files.writeString(tests.resolve("controllers.ts"), "export const testControllers = [];\n");
        Files.copy(fixture("ts-nest").resolve("played-read.ts"), tests.resolve("played-read.ts"));
        Files.copy(fixture("ts-nest").resolve(vitest), tests.resolve(vitest));
        TakeValueCopyTest.runTs(output);
        if (System.getenv("SPP_TS_TEST_DATABASE_URL") != null)
            System.out.println(vitest + " verified on PostgreSQL");
    }

    /** A consumer entity of the player's name with its own table: a played fact that needs conversion reads the provider. */
    @Test public void playedRoleWithConvertedFactsReadsTheProviderOverASameNamedLocalTable() throws Throwable {
        var source = variant("play-xdomain", "own-converted");
        // b now writes a table of its own, so it needs its own default repository.
        Files.writeString(source.resolve("b/b.phy"), Files.readString(source.resolve("a/a.phy")).replace("domain a;", "domain b;"));
        replace(source, "b/b.spp", "Role Block", """
                Entity Pocket { String account; Tag tag; }
                take Ask as Pocket { mapsame; }
                Scenario openLocal(Ask, Pocket) { transaction { insertPocket; } }
                Role Block""");
        replace(source, "b/b.app", "scope { local { showPayer;", """
                tables entities { table B_POCKET(Pocket) { primarykey(Pocket.account); } }
                scope { local { at resource(twoDb) persist pocket insert keys (account) insertPocket; openLocal; showPayer;""");
        Files.writeString(source.resolve("own.spptest"), """
                domain a;
                application twoApp;
                test "a played role with converted facts reads the provider, not a same-named consumer table" scenario showPocket {
                    given Pocket "P" { account = "P"; tag = { name = "n" }; tags = []; kind = "F"; blocks = [] }
                    request b.openLocal { ask = { account = "P" }; pocket = { account = "P"; tag = { name = "local" } } }
                    expect accepted;
                    request b.showPayer { ask = { account = "P" } }
                    expect accepted;
                    expect reply.payer.tag.name == "n";
                    expect reply.payer.kind == "F";
                }
                """);
        var output = ts(source, "own-converted");
        var service = consumerService(output).split("async showPayer", 2)[1];
        assertTrue(service, service.contains("repository_a.findPocket("));
        assertFalse(service, service.contains("repository.findPocket("));
        TakeValueCopyTest.runTs(output);
        verifySpring(spring(source, "own-converted"));
    }

    /** A provider fact that the consumer's nested type of the same name lacks fails the read, as at the top level (v1). */
    @Test public void nestedProviderFactTheConsumerLacksFailsTheRead() throws Throwable {
        var source = variant("play-xdomain-mismatch/v1", "nested-extra");
        replace(source, "a/a.spp", "Entity Tag { String name; String color; }",
                "Entity Inner { String a; String extra; }\nEntity Tag { String name; Inner inner; }");
        replace(source, "b/b.spp", "Entity Tag { String name; }",
                "Entity Inner { String a; }\nEntity Tag { String name; Inner inner; }");
        Files.writeString(source.resolve("nested.spptest"), """
                domain a;
                application twoApp;
                test "a nested provider fact the consumer type lacks rejects the read" scenario showPocket {
                    given Pocket "P" { account = "P"; tag = { name = "n"; inner = { a = "x"; extra = "y" } }; tags = [] }
                    request b.showPayer { ask = { account = "P" } }
                    expect rejected;
                }
                """);
        assertEquals(1, nativeSuite(source, "nested.spptest"));
        Files.delete(source.resolve("nested.spptest"));
        tsReadFails(source, "nested-extra", "nested-extra-fact.test.ts");
    }

    /** A stored code equal to the name (not the code) of a consumer constant is not that constant. */
    @Test public void aStoredCodeThatIsOnlyAConstantNameFailsTheRead() throws Throwable {
        var source = variant("play-xdomain-mismatch/v5", "constant-name");
        replace(source, "b/b.spp", "Enum Kind { PLAIN: \"P\" }", "Enum Kind { F: \"Z\", PLAIN: \"P\" }");
        Files.writeString(source.resolve("names.spptest"), """
                domain a;
                application twoApp;
                test "a stored code that names a consumer constant is rejected" scenario showPocket {
                    given Pocket "P" { account = "P"; kind = "F" }
                    request b.showPayer { ask = { account = "P" } }
                    expect rejected;
                }
                """);
        assertEquals(1, nativeSuite(source, "names.spptest"));
        Files.delete(source.resolve("names.spptest"));
        var accepted = """
                domain a;
                application twoApp;
                test "a stored code of a consumer constant is read" scenario showPocket {
                    given Pocket "P" { account = "P"; kind = "P" }
                    request b.showPayer { ask = { account = "P" } }
                    expect accepted;
                    expect reply.payer.kind == "P";
                }
                """;
        Files.writeString(source.resolve("codes.spptest"), accepted);
        assertEquals(1, nativeSuite(source, "codes.spptest"));
        TakeValueCopyTest.runTs(ts(source, "constant-code"));
        Files.delete(source.resolve("codes.spptest"));
        tsReadFails(source, "constant-name", "constant-name.test.ts");
    }

    /** A consumer enum with an other fallback passes an unknown stored code through. */
    @Test public void anOpenConsumerEnumPassesAnUnknownCodeThrough() throws Throwable {
        var source = variant("play-xdomain-mismatch/v5", "open-enum");
        replace(source, "b/b.spp", "Enum Kind { PLAIN: \"P\" }", "Enum Kind { PLAIN: \"P\", OTHER: other }");
        Files.writeString(source.resolve("open.spptest"), """
                domain a;
                application twoApp;
                test "an open consumer enum keeps an unknown stored code" scenario showPocket {
                    given Pocket "P" { account = "P"; kind = "F" }
                    request b.showPayer { ask = { account = "P" } }
                    expect accepted;
                    expect reply.payer.kind == "F";
                }
                """);
        assertEquals(1, nativeSuite(source, "open.spptest"));
        TakeValueCopyTest.runTs(ts(source, "open-enum"));
        verifySpring(spring(source, "open-enum"));
    }

    /** A converted fact with a DateTime: the consumer model takes wireFact from the shared DateTime module. */
    @Test public void aConvertedFactWithADateTimeReadsTheSameInstant() throws Throwable {
        var plain = Files.readString(ts(fixture("play-xdomain"), "play-xdomain-plain").resolve("src/domains/b/model.ts"));
        assertTrue(plain, plain.contains("import { preserveNumber, wireFact } from './wire';"));
        var source = variant("play-xdomain", "converted-instant");
        for (String file : List.of("a/a.spp", "b/b.spp"))
            replace(source, file, "decimal(18,2) amount; }", "decimal(18,2) amount; DateTime at; }");
        Files.writeString(source.resolve("instant.spptest"), """
                domain a;
                application twoApp;
                test "a played fact with a DateTime reads the same instant" scenario showPocket {
                    given Pocket "P" { account = "P"; tag = { name = "n"; at = "2026-12-10T09:00:00.125Z" }; tags = []; kind = "P"; blocks = [] }
                    request b.showPayer { ask = { account = "P" } }
                    expect accepted;
                    expect reply.payer.tag.at == "2026-12-10T09:00:00.125Z";
                }
                """);
        assertEquals(1, nativeSuite(source, "instant.spptest"));
        var output = ts(source, "converted-instant");
        var model = Files.readString(output.resolve("src/domains/b/model.ts"));
        assertTrue(model, model.contains("import { wireFact } from '../../datetimes';"));
        assertTrue(model, model.contains("import { preserveNumber } from './wire';"));
        assertFalse(model, model.contains("import { preserveNumber, wireFact } from './wire';"));
        TakeValueCopyTest.runTs(output);
    }

    /** only a same-domain played role may be updated; the compiler keeps rejecting a cross-domain one. */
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
