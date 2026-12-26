package com.servpp.sdk.basic;

import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.ngr.ModelFacts;
import com.servpp.service.ngr.QuantumStores;
import com.servpp.service.repository.JdbcMembers;
import com.servpp.service.repository.ReadIdentityCache;
import com.servpp.service.repository.TableOps;
import com.servpp.service.transaction.JdbcQuantumJournalStore;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.tools.ToolProvider;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Member rows under two owners of one stored collection, driven through JdbcMembers on H2 with the generated table
 * classes of the member-owner-keys-numbered fixture: the member key is a system-wide number (number(...)), so a row is
 * identified by that number alone. A generated service wires only one owner of a kind per call, so this level is where
 * the same member on a second owner, and the move written add-then-remove, are reachable. Members whose number is only
 * unique within their owner are covered by JdbcMembersOwnerScopedTest.
 */
public class JdbcMembersOwnersTest {
    private static final String LINKS = "SPP_BOOK_BLOCKS";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private URLClassLoader loader;
    private TableOps blockTable;
    private JdbcDataSource ds;
    private Object previousStore;

    @Before
    public void setUp() throws Throwable {
        var source = Path.of("src", "test", "resources", "ngr-gaps", "member-owner-keys-numbered").toAbsolutePath();
        var output = temporary.getRoot().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(), "--environment", "testing"});
        var classes = temporary.newFolder().toPath();
        var arguments = new ArrayList<>(List.of("-proc:none", "-nowarn", "-classpath", System.getProperty("java.class.path"), "-d", classes.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).filter(file -> {
                try { return !Files.readString(file).contains("org.springframework"); } catch (java.io.IOException e) { throw new IllegalStateException(e); }
            }).map(Object::toString).sorted().forEach(arguments::add);
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(String[]::new)));
        loader = new URLClassLoader(new URL[]{classes.toUri().toURL()}, getClass().getClassLoader());
        blockTable = (TableOps) loader.loadClass("com.servpp.generated.nb.repo.BlockTable").getConstructor().newInstance();
        var bookTable = (TableOps) loader.loadClass("com.servpp.generated.nb.repo.BookTable").getConstructor().newInstance();
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:members-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        TableOps.createTables(ds, List.of(bookTable, blockTable));
        previousStore = QuantumStores.process().getQuantumJournalStore();
        QuantumStores.process().setQuantumJournalStore(new JdbcQuantumJournalStore(ds));
    }

    @After
    public void tearDown() throws Exception {
        if (previousStore != null) QuantumStores.process().setQuantumJournalStore((com.servpp.service.transaction.QuantumJournalStore) previousStore);
        if (loader != null) loader.close();
    }

    private Object block(String number) {
        Object value = blockTable.create();
        ModelFacts.set(value, "blockNo", number);
        return value;
    }

    private JdbcMembers<Object> owner(String account) {
        return new JdbcMembers<>(blockTable, LINKS, account, m -> com.servpp.service.repository.ObjectPropertyAccess.read(m, "blockNo"),
                m -> com.servpp.service.repository.ObjectPropertyAccess.read(m, "blockNo"), List.of(), (m, q) -> { },
                List.of(LINKS), null, true);
    }

    private static void attach(JdbcMembers<Object> owner, Object member) { JdbcMembers.change(owner, member, true, "blockNo", null, x -> true); }

    private static void detach(JdbcMembers<Object> owner, Object member) { JdbcMembers.change(owner, member, false, "blockNo", null, x -> true); }

    /** One scenario invocation: the identity cache is shared by every owner view inside it, as in a generated service. */
    private void inTransaction(java.util.function.Consumer<Void> work) {
        ReadIdentityCache.execute(() -> {
            try { JdbcTransactionScope.execute(ds, connection -> { work.accept(null); return null; }); }
            catch (java.sql.SQLException failure) { throw new IllegalStateException(failure); }
        });
    }

    private static final java.util.regex.Pattern NUMBERED = java.util.regex.Pattern
            .compile("EV-[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");

    private static void attachNumbered(JdbcMembers<Object> owner, Object member) {
        JdbcMembers.change(owner, member, true, "blockNo", "EV", x -> true);
    }

    private Object unnumbered(String blank) {
        Object value = blockTable.create();
        ModelFacts.set(value, "blockNo", blank);
        return value;
    }

    @Test public void aBlankMemberNumberIsFilledWithAPrefixAndAVersion7InsideATransaction() {
        for (String blank : new String[]{null, "", "  "}) {
            Object member = unnumbered(blank);
            inTransaction(none -> attachNumbered(owner("A"), member));
            String number = String.valueOf(com.servpp.service.repository.ObjectPropertyAccess.read(member, "blockNo"));
            assertTrue(number, NUMBERED.matcher(number).matches());
            inTransaction(none -> assertEquals(number, com.servpp.service.repository.ObjectPropertyAccess.read(owner("A").findByKey(number), "blockNo")));
        }
    }

    @Test public void aMemberNumberOutsideATransactionIsRefused() {
        Object member = unnumbered(null);
        var refused = assertThrows(IllegalStateException.class, () -> attachNumbered(owner("A"), member));
        assertEquals("MEMBER_TRANSACTION_REQUIRED", refused.getMessage());
        assertEquals(null, com.servpp.service.repository.ObjectPropertyAccess.read(member, "blockNo"));
    }

    @Test public void aRolledBackTransactionRestoresTheBlankNumber() {
        Object member = unnumbered(null);
        assertThrows(IllegalStateException.class, () -> inTransaction(none -> {
            attachNumbered(owner("A"), member);
            assertTrue(NUMBERED.matcher(String.valueOf(com.servpp.service.repository.ObjectPropertyAccess.read(member, "blockNo"))).matches());
            throw new IllegalStateException("rolled back");
        }));
        assertEquals(null, com.servpp.service.repository.ObjectPropertyAccess.read(member, "blockNo"));
        inTransaction(none -> assertEquals(0, owner("A").size()));
    }

    @Test public void aNumberAlreadyThereIsKept() {
        Object member = block("fixed-1");
        inTransaction(none -> attachNumbered(owner("A"), member));
        assertEquals("fixed-1", com.servpp.service.repository.ObjectPropertyAccess.read(member, "blockNo"));
    }

    @Test public void theSameMemberAttachedToASecondOwnerOfTheSameKindPasses() {
        inTransaction(none -> {
            Object shared = block("1");
            attach(owner("A"), shared);
            attach(owner("B"), shared);
        });
        inTransaction(none -> {
            assertEquals(1, owner("A").size());
            assertEquals(1, owner("B").size());
        });
    }

    @Test public void aMoveWrittenAddThenRemovePasses() {
        inTransaction(none -> attach(owner("A"), block("2")));
        inTransaction(none -> {
            var from = owner("A");
            var to = owner("B");
            Object member = from.findByKey("2");
            attach(to, member);
            detach(from, member);
        });
        inTransaction(none -> {
            assertEquals(0, owner("A").size());
            assertEquals(1, owner("B").size());
        });
    }

    @Test public void aMemberReadBeforeAnUnrelatedRollbackCanStillBeMoved() {
        inTransaction(none -> attach(owner("A"), block("4")));
        ReadIdentityCache.execute(() -> {
            Object[] held = new Object[1];
            try {
                JdbcTransactionScope.execute(ds, connection -> {
                    held[0] = owner("A").findByKey("4");
                    attach(owner("C"), block("5"));
                    throw new java.sql.SQLException("unrelated failure");
                });
            } catch (java.sql.SQLException expected) { /* the rollback clears the identity table */ }
            try {
                JdbcTransactionScope.execute(ds, connection -> {
                    attach(owner("B"), held[0]);
                    detach(owner("A"), held[0]);
                    return null;
                });
            } catch (java.sql.SQLException failure) { throw new IllegalStateException(failure); }
        });
        inTransaction(none -> {
            assertEquals(0, owner("A").size());
            assertEquals(1, owner("B").size());
            assertEquals(0, owner("C").size());
        });
    }

    @Test public void aDifferentMemberWithAKeyAttachedUnderAnotherOwnerIsRefused() {
        inTransaction(none -> attach(owner("A"), block("3")));
        var seen = new String[3];
        assertThrows(IllegalStateException.class, () -> inTransaction(none -> {
            try { attach(owner("B"), block("3")); }
            catch (com.servpp.service.repository.MemberRejection refused) {
                seen[0] = refused.getMessage(); seen[1] = refused.getFailureReason(); seen[2] = refused.getFailureCode(); throw refused;
            }
        }));
        assertEquals("the code is bare", "MEMBER_KEY_NOT_UNIQUE_ACROSS_OWNERS", seen[0]);
        assertEquals("the failure code is bare", "MEMBER_KEY_NOT_UNIQUE_ACROSS_OWNERS", seen[2]);
        assertTrue(seen[1], seen[1].contains(LINKS) && seen[1].contains("owner A"));
        inTransaction(none -> {
            assertEquals(1, owner("A").size());
            assertEquals(0, owner("B").size());
        });
    }

    private void refused(java.util.function.Consumer<Void> work) {
        var seen = new String[1];
        assertThrows(IllegalStateException.class, () -> inTransaction(none -> {
            try { work.accept(none); }
            catch (IllegalStateException refused) { seen[0] = refused.getMessage(); throw refused; }
        }));
        assertTrue(seen[0], seen[0].startsWith("MEMBER_KEY_NOT_UNIQUE_ACROSS_OWNERS"));
    }

    @Test public void aNewMemberWhoseInsertWasSkippedBecauseTheKeyExistsIsRefused() {
        inTransaction(none -> attach(owner("A"), block("6")));
        var repository = new com.servpp.service.repository.JdbcObjectRepository(
                new com.servpp.service.repository.JdbcObjectSnapshotStore(ds, Object::toString), new com.fasterxml.jackson.databind.ObjectMapper())
                .useTables(List.of(blockTable));
        refused(none -> {
            Object duplicate = block("6");
            com.servpp.service.transaction.DeclaredTransactionContext.execute(com.servpp.service.transaction.TransactionMode.LOCAL,
                    () -> repository.insertIfAbsent(blockTable.businessType(), "6", duplicate));
            attach(owner("B"), duplicate);
        });
    }

    @Test public void aNewMemberAfterAFindMissWithATransientIdentityIsRefused() {
        inTransaction(none -> attach(owner("A"), block("7")));
        refused(none -> {
            Object created = block("7");
            com.servpp.service.repository.RepositoryParticipantSnapshots.prepareTransientIdentity(created, blockTable.businessType());
            attach(owner("B"), created);
        });
    }

    @Test public void aMemberAddedAndReadBackThenRolledBackIsNewAgainWhenAnotherObjectTakesItsKey() {
        ReadIdentityCache.execute(() -> {
            Object[] added = new Object[1];
            try {
                JdbcTransactionScope.execute(ds, connection -> {
                    added[0] = block("8");
                    attach(owner("C"), added[0]);
                    assertEquals(added[0], owner("C").findByKey("8"));
                    throw new java.sql.SQLException("rolled back");
                });
            } catch (java.sql.SQLException expected) { /* the add and the read-back are undone */ }
            try {
                JdbcTransactionScope.execute(ds, connection -> { attach(owner("A"), block("8")); return null; });
            } catch (java.sql.SQLException failure) { throw new IllegalStateException(failure); }
            var failure = assertThrows(IllegalStateException.class, () -> {
                try { JdbcTransactionScope.execute(ds, connection -> { attach(owner("B"), added[0]); return null; }); }
                catch (java.sql.SQLException e) { throw new IllegalStateException(e); }
            });
            assertTrue(failure.getMessage(), failure.getMessage().startsWith("MEMBER_KEY_NOT_UNIQUE_ACROSS_OWNERS"));
        });
    }

    /**
     * A Role projected from a stored row of another type (a take of an Entity) carries that row's token-bearing baseline.
     * It is not the stored member: appended under a key another owner already holds, it must be refused, not aliased.
     */
    @Test public void aRoleProjectedFromAStoredRowOfAnotherTypeIsNewAndIsRefused() throws Exception {
        inTransaction(none -> attach(owner("A"), block("10")));
        var bookType = loader.loadClass("com.servpp.generated.nb.repo.BookTable");
        var bookTable = (TableOps) bookType.getConstructor().newInstance();
        Class<?> blockType = blockTable.create().getClass();
        refused(none -> {
            Object book = bookTable.create();
            ModelFacts.set(book, "account", "10");
            com.servpp.service.repository.RepositoryParticipantSnapshots.loaded(book, null,
                    new com.servpp.service.repository.ObjectSnapshot("Book", "10", "{}", null, "1"));
            Object projected = com.servpp.service.runtime.LocalDomainServices.projectRole(book, blockType, java.util.Map.of("blockNo", "account"));
            attach(owner("B"), projected);
        });
        inTransaction(none -> {
            assertEquals(1, owner("A").size());
            assertEquals(0, owner("B").size());
        });
    }

    /**
     * A member read and then removed for good in one call is no longer the stored row once another object has taken its
     * key: appending the old object again must be refused, not aliased onto the new member's row.
     */
    @Test public void aMemberReadRemovedAndRetakenInTheSameCallIsRefused() {
        inTransaction(none -> attach(owner("A"), block("11")));
        ReadIdentityCache.execute(() -> {
            Object[] held = new Object[1];
            try {
                JdbcTransactionScope.execute(ds, connection -> {
                    held[0] = owner("A").findByKey("11");
                    detach(owner("A"), held[0]);
                    return null;
                });
                JdbcTransactionScope.execute(ds, connection -> { attach(owner("B"), block("11")); return null; });
            } catch (java.sql.SQLException failure) { throw new IllegalStateException(failure); }
            var failure = assertThrows(IllegalStateException.class, () -> {
                try { JdbcTransactionScope.execute(ds, connection -> { attach(owner("C"), held[0]); return null; }); }
                catch (java.sql.SQLException e) { throw new IllegalStateException(e); }
            });
            assertTrue(failure.getMessage(), failure.getMessage().startsWith("MEMBER_KEY_NOT_UNIQUE_ACROSS_OWNERS"));
        });
        inTransaction(none -> {
            assertEquals(0, owner("A").size());
            assertEquals(1, owner("B").size());
            assertEquals(0, owner("C").size());
        });
    }
}
