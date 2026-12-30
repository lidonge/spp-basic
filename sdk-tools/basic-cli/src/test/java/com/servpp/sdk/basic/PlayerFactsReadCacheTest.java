package com.servpp.sdk.basic;

import com.servpp.sdk.CompilationException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Played facts (emitPlayerFacts) of a same-domain role: a fact of one Java class that is a model, an array or a list is
 * deep copied, never shared. Read side: the source may be the shared readCache row, on a hit and on a miss;
 * write-back side: the target is a patch of the locked image, so the copy is always new ({@code hydrateCopy(null, …)}).
 * A same-domain enum fact is set as is; converted and cross-domain facts keep the bean projection.
 */
public class PlayerFactsReadCacheTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path build(String fixture) throws Exception {
        return build(fixture, fixture);
    }

    private Path build(String fixture, String variant) throws Exception {
        var source = Path.of("src/test/resources", fixture).toAbsolutePath();
        var output = temporary.getRoot().toPath().resolve(variant);
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--environment", "testing", "--out", output.toString()});
        return output;
    }

    private static String compact(Path file) throws Exception {
        return Files.readString(file).replaceAll("\\s+", "");
    }

    private static void verify(Path output, String domain, String test) throws Exception {
        verify(output, domain, test, null);
    }

    private static void verify(Path output, String domain, String test, String pgUrl) throws Exception {
        if (!Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) return;
        var target = output.resolve("src/test/java/com/servpp/generated/" + domain + "/" + test + ".java");
        Files.createDirectories(target.getParent());
        Files.copy(Path.of("src/test/resources/spring-mybatis/" + test + ".java"), target);
        DateTimeTargetsTest.verifyInZone(output, "Pacific/Auckland", pgUrl);
    }

    @Test public void aRoleWritingAPlayedNestedObjectInPlaceLeavesTheCachedRowUnchanged() throws Exception {
        var output = build("player-facts");
        var store = compact(output.resolve("src/main/java/com/servpp/generated/shelf/PageStore.java"));
        assertTrue(store, store.contains("DocReadCacheInterception.findById"));
        assertTrue(store, store.contains("participant.setOwner(SppParticipants.hydrateCopy(participant.getOwner(),row.getOwner()));"));
        assertTrue(store, store.contains("participant.setKind(row.getKind());"));
        assertFalse(store, store.contains("projectInto("));
        verify(output, "shelf", "PlayerFactsSpringTest");
        DateTimeJsonMatrixTest.springDatabase(url -> verify(
                build("player-facts", "player-facts-pg"), "shelf", "PlayerFactsSpringTest", url));
    }

    @Test public void nativeWritesTheInlineColumnOfThePlayerRow() throws Throwable {
        var source = Path.of("src/test/resources/player-facts-snapshot").toAbsolutePath();
        // The native stored row uses column names. Keep this suite out of the Spring build.
        var suite = source.resolveSibling("player-facts-native").resolve("crate.spptest");
        assertEquals(1, TakeValueCopyTest.runNativeSuite(temporary, source, suite));
    }

    @Test public void aPlayedRoleUpdateCopiesNestedFactsAndItsBaselineIsNotSharedWithTheRole() throws Exception {
        var output = build("player-facts-snapshot");
        var store = compact(output.resolve("src/main/java/com/servpp/generated/crate/LidStore.java"));
        assertTrue(store, store.contains("participant.setTag(SppParticipants.hydrateCopy(participant.getTag(),row.getTag()));"));
        assertTrue(store, store.contains("participant.setMarks(SppParticipants.hydrateCopy(participant.getMarks(),row.getMarks()));"));
        assertTrue(store, store.contains("current0Patch.setMarks(SppParticipants.hydrateCopy(null,participant.getMarks()));"));
        assertFalse(store, store.contains("projectInto("));
        verify(output, "crate", "PlayerFactsSnapshotSpringTest");
    }

    @Test public void aPlayedUpdateCopiesInlineSnapshotAndListFactsIntoThePatch() throws Exception {
        var output = build("player-facts-writeback");
        var store = compact(output.resolve("src/main/java/com/servpp/generated/ward/TabStore.java"));
        for (String fact : List.of("Note", "Items", "Tag")) {
            String write = "current0Patch.set" + fact
                    + "(SppParticipants.hydrateCopy(null,participant.get" + fact + "()));";
            assertTrue(write, store.contains(write));
        }
        verify(output, "ward", "PlayerFactsWritebackSpringTest");
    }

    @Test public void aPlayedUpdateWritesTheInlineFactOnTypeScript() throws Exception {
        var source = Path.of("src/test/resources/player-facts-writeback-ts").toAbsolutePath();
        var output = temporary.getRoot().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--environment", "testing", "--out", output.toString()});
        var service = compact(output.resolve("src/service.ts"));
        assertTrue("missing played tag write-back", service.contains("$player.tag=lid.tag;"));
    }

    @Test public void aPlayedUpdateStoresTheInlineFactOnTypeScriptPostgres() throws Exception {
        var source = Path.of("src/test/resources/player-facts-writeback-ts").toAbsolutePath();
        var output = temporary.getRoot().toPath().resolve("ts-pg");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--tests", source.toString(), "--environment", "testing", "--out", output.toString()});
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        // The suite reads the stored column back: tag_name == "X" after the played update.
        if (url != null) FailRestoreTsTargetTest.run(output, url, "player-facts write-back", 1);
    }

    /** The table is keyed inside the inline tag; a play cannot map that key, so neither target may write tag back. */
    @Test public void aPlayedUpdateOfAnInlineFactHoldingAKeyIsRefusedOnSpringAndTypeScript() throws Exception {
        var source = Path.of("src/test/resources/player-facts-inline-key").toAbsolutePath();
        for (String target : List.of("spring-mybatis", "ts-nest")) {
            var output = temporary.getRoot().toPath().resolve("inline-key-" + target);
            var error = assertThrows(CompilationException.class, () -> Main.run(new String[]{"build", "--target", target,
                    "--source", source.toString(), "--environment", "testing", "--out", output.toString()}));
            assertTrue(target + ": " + error.getMessage(), error.getMessage().contains("does not support") && error.getMessage().contains("key tag.code"));
        }
    }
}
