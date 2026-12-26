package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;

/**
 * Follow-ups of the stored-collection work, shared suites (native, spring-mybatis, ts-nest): openshelf-fk-composite,
 * openshelf-fk-single and openshelf-fk-composite-insert (a primary key that is a foreign key to a two-part or a one-fact
 * key: the members are stored under the referenced key). The blank member key cases are in openshelf-blocks (OpenShelfBlocksTest).
 */
public class MemberAndMinMaxFollowupsTest {
    /** Fixture name and the number of cases of its racks.spptest. */
    static final String[][] SUITES = {{"openshelf-fk-composite", "4"}, {"openshelf-fk-single", "2"}, {"openshelf-fk-composite-insert", "1"}};

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture(String name) { return Path.of("src", "test", "resources", name).toAbsolutePath(); }

    private interface Suite { void run(String name, int cases) throws Throwable; }

    /** Every suite runs; a failing one is reported with the others. */
    private void all(Suite suite) {
        var failures = new StringBuilder();
        String only = System.getProperty("followups.only");
        for (var entry : SUITES) {
            if (only != null && !only.equals(entry[0])) continue;
            try { suite.run(entry[0], Integer.parseInt(entry[1])); }
            catch (Throwable failure) { failures.append("== ").append(entry[0]).append("\n").append(failure.getMessage()).append("\n"); }
        }
        if (failures.length() > 0) org.junit.Assert.fail(failures.toString());
    }

    @Test public void onNative() {
        all((name, cases) -> {
            var folder = new TemporaryFolder(temporary.newFolder());
            folder.create();
            var fixture = fixture(name);
            assertEquals(name, cases, FailRestoreNativeTest.runNativeSuite(folder, fixture, fixture.resolve("racks.spptest")));
        });
    }

    @Test public void onSpring() {
        all((name, cases) -> {
            var fixture = fixture(name);
            Path out = temporary.newFolder().toPath().resolve("spring");
            Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture.toString(),
                    "--tests", fixture.toString(), "--environment", "develop", "--out", out.toString()});
            if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(out);
        });
    }

    @Test public void onTs() {
        all((name, cases) -> {
            var source = temporary.newFolder(name).toPath();
            try (var files = Files.list(fixture(name))) {
                for (var file : (Iterable<Path>) files::iterator) Files.copy(file, source.resolve(file.getFileName()));
            }
            var output = temporary.getRoot().toPath().resolve(name + "-ts");
            Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                    "--out", output.toString(), "--environment", "develop"});
            String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
            if (url != null) FailRestoreTsTargetTest.run(output, url, name, cases);
        });
    }

    /**
     * Spring, primary key of the shelf = foreign key to a two-part key: the built-in insert stores the members its request
     * supplies (as native and TS do). The behaviour is the openshelf-fk-composite-insert suite; this is the generated source.
     */
    @Test public void springInsertOfAForeignKeyHostStoresTheSuppliedMembers() throws Exception {
        var fixture = fixture("openshelf-fk-composite-insert");
        Path out = temporary.newFolder().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture.toString(),
                "--environment", "develop", "--out", out.toString()});
        String store = Files.readString(out.resolve("src/main/java/com/servpp/generated/racks/ShelfStore.java"));
        org.junit.Assert.assertTrue("the built-in insert of Shelf stores no supplied member", store.contains("insertSupplied"));
    }

    /**
     * Native: the read of a shelf whose key is a foreign key still completes the rack through the rack's own find (its cap
     * is the stored one, not the request's), the members of the shelf are read with it. The other targets do not complete
     * a nested foreign key participant on this read today, so this pin is native only.
     */
    @Test public void aShelfReadStillCompletesItsRackOnNative() throws Throwable {
        var folder = new TemporaryFolder(temporary.newFolder());
        folder.create();
        var fixture = fixture("openshelf-fk-completion");
        assertEquals(1, FailRestoreNativeTest.runNativeSuite(folder, fixture, fixture.resolve("racks.spptest")));
    }

    /** Java run at the end of every native case: appends the owner keys of the shelf links table to a system property. */
    private static final String OWNER_KEYS = "{ String $url = System.getProperties().stringPropertyNames().stream().map(System::getProperty)"
            + ".filter($v -> $v != null && $v.startsWith(\"jdbc:h2:mem:spptest_\")).findFirst().orElseThrow();"
            + " try (var $c = java.sql.DriverManager.getConnection($url); var $r = $c.createStatement()"
            + ".executeQuery(\"SELECT owner_key FROM SPP_SHELVES_BLOCKS\")) {"
            + " var $keys = new StringBuilder(System.getProperty(\"followups.ownerKeys\", \"\"));"
            + " while ($r.next()) $keys.append($r.getString(1)).append('\\n');"
            + " System.setProperty(\"followups.ownerKeys\", $keys.toString());"
            + " } catch (java.sql.SQLException $e) { throw new IllegalStateException($e); } }";

    /** The owner keys the native suite of {@code name} stored, sorted. */
    private List<String> nativeOwnerKeys(String name, int cases) throws Throwable {
        System.clearProperty("followups.ownerKeys");
        try {
            var folder = new TemporaryFolder(temporary.newFolder());
            folder.create();
            var fixture = fixture(name);
            assertEquals(name, cases, FailRestoreNativeTest.runNativeSuite(folder, fixture, fixture.resolve("racks.spptest"), OWNER_KEYS));
            var keys = new ArrayList<>(List.of(System.getProperty("followups.ownerKeys", "").split("\n")));
            keys.removeIf(String::isEmpty);
            keys.sort(null);
            return keys;
        } finally { System.clearProperty("followups.ownerKeys"); }
    }

    private static String composite(String... parts) {
        return com.servpp.service.repository.CompositeObjectId.encode(List.of(parts));
    }

    /**
     * Native, read from each case's database: the members of a shelf whose key is a foreign key are stored under the key
     * facts of the referenced rack only (its other facts, here cap, are not part of it): the fact itself for a one-fact
     * key, the spp-composite encoding of its parts in key order for a two-part key.
     */
    @Test public void nativeStoresTheMembersOfAForeignKeyHostUnderTheReferencedKey() throws Throwable {
        assertEquals(List.of("S1", "S1", "S2", "S2", "S2"), nativeOwnerKeys("openshelf-fk-single", 2));
        var expected = new ArrayList<>(List.of(composite("S1", "Z1"), composite("S2", "Z2"), composite("S2", "Z2"),
                composite("S3", "Z3"), composite("S3", "Z3"), composite("S3", "Z4"), composite("S3", "Z4"), composite("S3", "Z4"),
                composite("S6", "Z6")));
        expected.sort(null);
        assertEquals(expected, nativeOwnerKeys("openshelf-fk-composite", 4));
    }

    private Path built(String target, String name) throws Exception {
        Path out = temporary.newFolder().toPath().resolve(target);
        Main.run(new String[]{"build", "--target", target, "--source", fixture(name).toString(), "--environment", "develop",
                "--out", out.toString()});
        return out;
    }

    private static String squeezed(Path file) throws java.io.IOException {
        return Files.readString(file).replaceAll("\\s+", "");
    }

    /**
     * spring-mybatis and ts-nest, generated source: a shelf whose key is a foreign key stores its members under the same key
     * as native (above): the referenced key fact for a one-fact key, the existing composite encoding of the parts, in key
     * order, for a two-part key (spring SppScalarSettlement.compositeKey, ts settlement compositeKey: the spp-composite
     * encoding of the native CompositeObjectId, as the transfer journal names such a row on every target).
     */
    @Test public void springAndTsStoreTheMembersOfAForeignKeyHostUnderTheReferencedKey() throws Exception {
        String store = "src/main/java/com/servpp/generated/racks/ShelfStore.java";
        String rack = "(participant.getRack()==null?null:participant.getRack().get";
        org.junit.Assert.assertTrue(squeezed(built("spring-mybatis", "openshelf-fk-composite").resolve(store)).contains(
                "sppMembersSppShelvesBlocksBlock(),SppScalarSettlement.compositeKey(" + rack + "Site())," + rack + "Zone())),work)"));
        org.junit.Assert.assertTrue(squeezed(built("spring-mybatis", "openshelf-fk-single").resolve(store)).contains(
                "sppMembersSppShelvesBlocksBlock()," + rack + "Site()),work)"));
        String composite = squeezed(built("ts-nest", "openshelf-fk-composite").resolve("src/member-views.ts"));
        org.junit.Assert.assertTrue(composite.contains(
                "constid=(owner.rack==null||owner.rack.site==null||owner.rack.zone==null?null:compositeKey([owner.rack.site,owner.rack.zone]));"));
        org.junit.Assert.assertTrue(composite.contains(
                "constid=memberKey((owner.rack==null||owner.rack.site==null||owner.rack.zone==null?null:compositeKey([owner.rack.site,owner.rack.zone])));"));
        String single = squeezed(built("ts-nest", "openshelf-fk-single").resolve("src/member-views.ts"));
        org.junit.Assert.assertTrue(single.contains("constid=(owner.rack==null?null:owner.rack.site);"));
        org.junit.Assert.assertTrue(single.contains("constid=memberKey((owner.rack==null?null:owner.rack.site));"));
    }

    /**
     * A shelf whose key is a foreign key to a rack whose own key is a foreign key: no target can build the key its members
     * are stored under from plain facts, so the program is refused at compile time on every target (no broken output).
     */
    @Test public void aForeignKeyHostWhoseReferencedKeyIsAForeignKeyIsACompileErrorOnEveryTarget() throws Exception {
        var fixture = fixture("openshelf-fk-nested");
        for (var target : new String[]{"native", "spring-mybatis", "ts-nest"}) {
            var output = temporary.newFolder().toPath().resolve("out");
            var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                    System.getProperty("java.class.path"), "com.servpp.sdk.basic.Main"));
            if (target.equals("native")) command.addAll(List.of("generate", "--source", fixture.toString(), "--output", output.toString()));
            else command.addAll(List.of("build", "--target", target, "--source", fixture.toString(), "--out", output.toString()));
            command.addAll(List.of("--environment", "develop"));
            var process = new ProcessBuilder(command).redirectErrorStream(true).start();
            String message = new String(process.getInputStream().readAllBytes());
            org.junit.Assert.assertTrue(target + ": " + message, process.waitFor() != 0);
            org.junit.Assert.assertTrue(target + ": " + message, message.contains("Stored collection Shelf.blocks: its owner key Shelf.rack refers to a participant"));
        }
    }
}
