package com.servpp.sdk.basic;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * A resident book (an APP-bound collection the edition keeps in the application process) of owner-scoped members:
 * `Hold[] holds ordered by eventNo unique` with no number(...) and no APP key. Its member table is keyed by the owner
 * column and the member key; the owner column is empty on a new member and is not the member's key within the book.
 * The generated book must key its members within the book by the member key (eventNo), never by the owner column.
 * A member's quantum position, however, is identified exactly as on the database path: by the array instance (the
 * links table and the owner) together with the member key, so two owners holding the same member key never share a
 * position. The book therefore records the array instance on each member it places or reads.
 */
public class ResidentBookKeyTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    /**
     * Registered in test resources. It claims only the environment {@code residentprobe}, takes the quantumService
     * store and keeps bound collections resident, so the Spring emitter generates SppBooks; it adds no files.
     */
    public static final class ResidentProbeExtension implements TargetEmitExtension {
        @Override public String name() { return "test-resident"; }
        @Override public boolean claims(String target, String environment, List<String> settings) {
            return target.equals("spring-mybatis") && environment.equals("residentprobe");
        }
        @Override public boolean supportsQuantumStore(String adapter) { return adapter.equals("quantumService"); }
        @Override public boolean residentBoundCollections() { return true; }
        @Override public void emit(Context context) { }
    }

    private static final Path FIXTURE = Path.of("src/test/resources/resident-books").toAbsolutePath();

    private String generate(Path source, String fileName) throws Exception {
        Path output = temporary.getRoot().toPath().resolve("resident");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--environment", "residentprobe",
                "--source", source.toString(), "--out", output.toString()});
        try (var files = Files.walk(output)) {
            Path books = files.filter(file -> file.getFileName().toString().equals(fileName)).findFirst()
                    .orElseThrow(() -> new AssertionError("no " + fileName + " under " + output));
            // the generated project is formatted (100 columns): a long call may break after "(", so fold that away too
            return Files.readString(books).replaceAll("\\s+", " ").replace("( ", "(");
        }
    }

    @Test public void anOwnerScopedResidentBookIsKeyedByTheMemberKey() throws Exception {
        String books = generate(FIXTURE, "SppBooks.java");
        assertTrue(books, books.contains("new SppMembers.Book<>("));
        assertFalse("the owner column is no member key in the book: " + books,
                books.contains("Hold.class, m -> m.getSppOwner()"));
        assertTrue(books, books.contains("Hold.class, m -> m.getEventNo(), m -> m.getEventNo(), true,"));
        assertTrue("positions are opened by the array instance and the member key: " + books,
                books.contains("SppMembers.open(\"Hold.held\", ")
                        && books.contains("SppScalarSettlement.compositeKey(m.getSppOwner(), m.getEventNo()), m.getSppQHeld())"));
        assertFalse("a position is never opened by the member key alone: " + books,
                books.contains("SppMembers.open(\"Hold.held\", m.getEventNo(),"));
        assertTrue("the book records the array instance on its members: " + books,
                books.contains("(m, o) -> m.setSppOwner(o))"));
    }

    private String updateStore(boolean label) throws Exception {
        Path source = temporary.newFolder().toPath();
        Files.copy(FIXTURE.resolve("purse.phy"), source.resolve("purse.phy"));
        Files.writeString(source.resolve("purse.app"), Files.readString(FIXTURE.resolve("purse.app"))
                .replace("openWallet;", "openWallet; noteHold;"));
        String domain = Files.readString(FIXTURE.resolve("purse.spp"))
                .replace("quantum long held;", "long note; quantum long held;");
        if (label) domain = domain.replace("quantum long cash;", "String label; quantum long cash;");
        Files.writeString(source.resolve("purse.spp"), domain + """
                atomic calculate annotate(Wallet, Ask) {
                    Hold h = wallet.holds[eventNo == ask.eventNo].first;
                    h.note = ask.amount;
                }
                Scenario noteHold(Wallet, Ask) { findWallet by ask; transaction { annotate; updateWallet; } }
                """);
        return generate(source, "WalletStore.java");
    }

    @Test public void aMemberEditCanSkipTheOwnerWriteAndRevision() throws Exception {
        String store = updateStore(true);
        int stage = store.indexOf("SppMembers.writeBackResident(");
        int write = store.indexOf(".update(", stage);
        assertTrue(store, stage >= 0 && write > stage);
        String guard = store.substring(stage, write);
        assertTrue(guard, guard.contains(".getNote()") && guard.contains(".getLabel()"));
        assertTrue(guard, guard.indexOf(".getLabel()") < guard.indexOf(".setSppRevision("));
        assertFalse(guard, guard.contains(".getHeld()"));
    }

    @Test public void aBareOwnerCanUpdateResidentMembers() throws Exception {
        String store = updateStore(false);
        assertTrue(store, store.contains("SppMembers.writeBackResident("));
        assertFalse(store, store.contains(".update("));
    }
}
