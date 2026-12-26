package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * A quantum update is the hot path of the quantum core: its generated code does not read a participant path through the
 * required-link helper (a path through an unset participant fails there at the quantum call or the lock). The helper is
 * for the calculates and checks of an ordinary transaction; a service that declares a quantum update is rendered as it
 * always was. Covers a transfer from a local bound from a .first (members, release), and transfers with endpoints that
 * have middle links (two books: settleBooks, cancelOrder). The TypeScript target does the same, loop headers included.
 */
public class QuantumUpdateUncheckedTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static Path members() { return Path.of("src", "test", "resources", "ngr-gaps", "members").toAbsolutePath(); }
    private static Path twoBooks() { return Path.of("..", "..", "generator", "src", "test", "resources", "v011-two-books").toAbsolutePath().normalize(); }

    private List<Path> quantumUpdates(Path source, String environment) throws Exception {
        Path output = temporary.newFolder().toPath().resolve("native");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(), "--environment", environment});
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            return files.filter(path -> path.getFileName().toString().startsWith("Simple") && path.toString().endsWith(".java"))
                    .filter(path -> read(path).contains("QuantumServiceMetadataProvider")).toList();
        }
    }

    private static String read(Path file) {
        try { return Files.readString(file); } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
    }

    private static void assertNoHelper(List<Path> updates, String... names) {
        for (String name : names) {
            var update = updates.stream().filter(path -> path.getFileName().toString().equals("Simple" + name + ".java")).findFirst();
            assertTrue(name + " is a quantum update", update.isPresent());
            String code = read(update.get());
            assertTrue(name + " moves quantum between positions", code.contains("$q.applied()") || code.contains("QuantumGraph"));
            assertFalse(name, code.contains("ParticipantPaths"));
        }
    }

    @Test public void aTransferFromALocalBoundFromAFirstHasNoHelper() throws Exception {
        assertNoHelper(quantumUpdates(members(), "testing"), "Release");
    }

    /** The TypeScript target follows: no required-link check in a quantum update, its loop headers included. */
    @Test public void aTypeScriptQuantumUpdateHasNoHelper() throws Exception {
        Path source = Path.of("src", "test", "resources", "ts-quantum-loops").toAbsolutePath();
        Path output = temporary.newFolder().toPath().resolve("ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(), "--tests", source.toString(),
                "--out", output.toString()});
        String service = Files.readString(output.resolve("src/service.ts"));
        assertTrue(service, service.contains("for (const $local_move of batch.plan!.moves ?? [])"));
        assertFalse(service, service.contains("requireParticipant("));
    }

    @Test public void transfersWithMiddleLinksHaveNoHelper() throws Exception {
        assertNoHelper(quantumUpdates(twoBooks(), "develop"), "SettleBooks", "CancelOrder");
    }
}
