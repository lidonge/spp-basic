package com.servpp.sdk.basic;

import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.ngr.ModelFacts;
import com.servpp.service.ngr.QuantumStores;
import com.servpp.service.repository.JdbcMembers;
import com.servpp.service.repository.ObjectPropertyAccess;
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
 * Members whose number is unique only within their owner (`Block[] blocks ordered by blockNo unique`, no number(...),
 * no APP key): the default member table identifies a row by owner and number. Driven through JdbcMembers on H2 with
 * the generated table classes of the member-owner-keys-single fixture, so the identity follows the generated table,
 * not a constructor argument.
 */
public class JdbcMembersOwnerScopedTest {
    private static final String LINKS = "SPP_BOOK_BLOCKS";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private URLClassLoader loader;
    private TableOps blockTable, bookTable;
    private JdbcDataSource ds;
    private Object previousStore;

    @Before
    public void setUp() throws Throwable {
        loader = generated("member-owner-keys-single");
        blockTable = (TableOps) loader.loadClass("com.servpp.generated.nb.repo.BlockTable").getConstructor().newInstance();
        bookTable = (TableOps) loader.loadClass("com.servpp.generated.nb.repo.BookTable").getConstructor().newInstance();
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:scoped-members-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        TableOps.createTables(ds, List.of(bookTable, blockTable));
        previousStore = QuantumStores.process().getQuantumJournalStore();
        QuantumStores.process().setQuantumJournalStore(new JdbcQuantumJournalStore(ds));
    }

    /** The generated table classes of a fixture, compiled and loaded. */
    private URLClassLoader generated(String fixture) throws Exception {
        var source = Path.of("src", "test", "resources", "ngr-gaps", fixture).toAbsolutePath();
        var output = temporary.getRoot().toPath().resolve("generated-" + fixture);
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(), "--environment", "testing"});
        var classes = temporary.newFolder().toPath();
        var arguments = new ArrayList<>(List.of("-proc:none", "-nowarn", "-classpath", System.getProperty("java.class.path"), "-d", classes.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).filter(file -> {
                try { return !Files.readString(file).contains("org.springframework"); } catch (java.io.IOException e) { throw new IllegalStateException(e); }
            }).map(Object::toString).sorted().forEach(arguments::add);
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(String[]::new)));
        return new URLClassLoader(new URL[]{classes.toUri().toURL()}, getClass().getClassLoader());
    }

    @After
    public void tearDown() throws Exception {
        if (previousStore != null) QuantumStores.process().setQuantumJournalStore((com.servpp.service.transaction.QuantumJournalStore) previousStore);
        if (loader != null) loader.close();
    }

    private Object block(String number, long amount) {
        Object value = blockTable.create();
        ModelFacts.set(value, "blockNo", number);
        ModelFacts.set(value, "amount", amount);
        return value;
    }

    private JdbcMembers<Object> owner(String account) {
        return new JdbcMembers<>(blockTable, LINKS, account, m -> ObjectPropertyAccess.read(m, "blockNo"),
                m -> ObjectPropertyAccess.read(m, "blockNo"), List.of(), (m, q) -> { },
                List.of(LINKS), null, true);
    }

    private static void attach(JdbcMembers<Object> owner, Object member) { JdbcMembers.change(owner, member, true, "blockNo", null, x -> true); }

    private static void detach(JdbcMembers<Object> owner, Object member) { JdbcMembers.change(owner, member, false, "blockNo", null, x -> true); }

    private static long amount(Object member) { return ((Number) ObjectPropertyAccess.read(member, "amount")).longValue(); }

    private void inTransaction(java.util.function.Consumer<Void> work) {
        ReadIdentityCache.execute(() -> {
            try { JdbcTransactionScope.execute(ds, connection -> { work.accept(null); return null; }); }
            catch (java.sql.SQLException failure) { throw new IllegalStateException(failure); }
        });
    }

    private int memberRows(String number) {
        try (var connection = ds.getConnection();
             var statement = connection.prepareStatement("SELECT COUNT(*) FROM \"SPP_BLOCK\" WHERE \"BLOCKNO\"=?")) {
            statement.setString(1, number);
            try (var rows = statement.executeQuery()) { rows.next(); return rows.getInt(1); }
        } catch (java.sql.SQLException failure) { throw new IllegalStateException(failure); }
    }

    @Test public void theSameNumberUnderTwoOwnersIsTwoIndependentRows() {
        inTransaction(none -> attach(owner("A"), block("1", 5)));
        inTransaction(none -> attach(owner("B"), block("1", 7)));
        inTransaction(none -> {
            assertEquals(5, amount(owner("A").findByKey("1")));
            assertEquals(7, amount(owner("B").findByKey("1")));
            assertEquals(1, owner("A").size());
            assertEquals(1, owner("B").size());
        });
        assertEquals(2, memberRows("1"));
    }

    @Test public void removingOneOwnersMemberKeepsTheOtherOwnersRow() {
        inTransaction(none -> {
            attach(owner("A"), block("2", 5));
            attach(owner("B"), block("2", 7));
        });
        inTransaction(none -> detach(owner("A"), owner("A").findByKey("2")));
        inTransaction(none -> {
            assertEquals(0, owner("A").size());
            assertEquals(7, amount(owner("B").findByKey("2")));
        });
        assertEquals(1, memberRows("2"));
    }

    /** A move (add to the new owner, remove from the old one, one transaction) leaves one row, under the new owner. */
    @Test public void aMoveWrittenAddThenRemoveLeavesOneRowUnderTheNewOwner() {
        inTransaction(none -> attach(owner("A"), block("3", 4)));
        inTransaction(none -> {
            Object member = owner("A").findByKey("3");
            attach(owner("B"), member);
            detach(owner("A"), member);
        });
        inTransaction(none -> {
            assertEquals(0, owner("A").size());
            assertEquals(4, amount(owner("B").findByKey("3")));
        });
        assertEquals(1, memberRows("3"));
    }

    /**
     * One object kept under two owners would be two rows of one member: that needs a system-wide number(...). The check
     * runs when the transaction commits (a move may add before it removes), so the error is the one the commit throws.
     */
    @Test public void oneObjectLeftUnderTwoOwnersAtCommitIsRefused() {
        var failure = assertThrows(IllegalStateException.class, () -> inTransaction(none -> {
            Object shared = block("4", 1);
            attach(owner("A"), shared);
            attach(owner("B"), shared);
        }));
        String message = null;
        for (Throwable cause = failure; cause != null && message == null; cause = cause.getCause())
            if (cause.getMessage() != null && cause.getMessage().startsWith("MEMBER_SHARED_WITHOUT_GLOBAL_KEY")) message = cause.getMessage();
        assertTrue(String.valueOf(failure), message != null);
        inTransaction(none -> {
            assertEquals(0, owner("A").size());
            assertEquals(0, owner("B").size());
        });
    }

    /** A Role projected from another stored row is a new member; under owner + number it cannot alias. */
    @Test public void aRoleProjectedFromAStoredRowOfAnotherTypeIsAnIndependentMember() throws Exception {
        inTransaction(none -> attach(owner("A"), block("5", 5)));
        Class<?> blockType = blockTable.create().getClass();
        inTransaction(none -> {
            Object book = bookTable.create();
            ModelFacts.set(book, "account", "5");
            com.servpp.service.repository.RepositoryParticipantSnapshots.loaded(book, null,
                    new com.servpp.service.repository.ObjectSnapshot("Book", "5", "{}", null, "1"));
            Object projected = com.servpp.service.runtime.LocalDomainServices.projectRole(book, blockType, java.util.Map.of("blockNo", "account"));
            ModelFacts.set(projected, "amount", 9L);
            attach(owner("B"), projected);
        });
        inTransaction(none -> {
            assertEquals(5, amount(owner("A").findByKey("5")));
            assertEquals(9, amount(owner("B").findByKey("5")));
        });
    }

    /** A member read, removed and retaken in one call; the old object appended again is its own row. */
    @Test public void aMemberReadRemovedAndRetakenInTheSameCallStaysIndependent() {
        inTransaction(none -> attach(owner("A"), block("6", 5)));
        ReadIdentityCache.execute(() -> {
            try {
                Object[] held = new Object[1];
                JdbcTransactionScope.execute(ds, connection -> {
                    held[0] = owner("A").findByKey("6");
                    detach(owner("A"), held[0]);
                    return null;
                });
                JdbcTransactionScope.execute(ds, connection -> { attach(owner("B"), block("6", 7)); return null; });
                JdbcTransactionScope.execute(ds, connection -> { attach(owner("C"), held[0]); return null; });
            } catch (java.sql.SQLException failure) { throw new IllegalStateException(failure); }
        });
        inTransaction(none -> {
            assertEquals(0, owner("A").size());
            assertEquals(7, amount(owner("B").findByKey("6")));
            assertEquals(5, amount(owner("C").findByKey("6")));
        });
        assertEquals(2, memberRows("6"));
    }

    private static String code(Throwable failure, String prefix) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause())
            if (cause.getMessage() != null && cause.getMessage().startsWith(prefix)) return cause.getMessage();
        return null;
    }

    /**
     * The key is unique within every array instance that holds the member, whether or not that array declares unique:
     * two members of one number in one owner's array, the array ordered by another fact, are refused.
     */
    @Test public void aSecondMemberOfOneNumberInOneArrayIsRefusedWhateverTheArrayOrder() {
        var failure = assertThrows(RuntimeException.class, () -> inTransaction(none -> {
            JdbcMembers.change(owner("A"), block("7", 1), true, "amount", null, x -> true);
            JdbcMembers.change(owner("A"), block("7", 2), true, "amount", null, x -> true);
        }));
        assertTrue(String.valueOf(failure), code(failure, "MEMBER_KEY_NOT_UNIQUE") != null);
        inTransaction(none -> assertEquals(0, owner("A").size()));
    }

    /** A member that is in no array has no owner: its position is refused, never its bare number. */
    @Test public void aMemberInNoArrayHasNoPosition() {
        inTransaction(none -> {
            var failure = assertThrows(IllegalStateException.class, () -> JdbcMembers.positionId(block("8", 0), "Block", "8"));
            assertTrue(failure.getMessage(), failure.getMessage().startsWith("MEMBER_OWNER_UNKNOWN"));
        });
    }

    /** SPP_OWNER holds the links table and the owner key; one that does not fit the column is refused, never cut. */
    @Test public void anOwnerTooLongForTheOwnerColumnIsRefused() {
        var failure = assertThrows(IllegalStateException.class, () -> owner("A".repeat(600)));
        assertTrue(failure.getMessage(), failure.getMessage().startsWith("MEMBER_OWNER_TOO_LONG"));
    }

    private JdbcDataSource database(String... ddl) throws java.sql.SQLException {
        var database = new JdbcDataSource();
        database.setURL("jdbc:h2:mem:layout-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        try (var connection = database.getConnection(); var statement = connection.createStatement()) {
            for (String sql : ddl) statement.execute(sql);
        }
        return database;
    }

    /**
     * A development database kept from an earlier build: the default member table keyed by number alone where this
     * build keys it by owner and number, and the other way round (number(...) added since). Startup stops with a clear
     * message instead of failing on the first insert.
     */
    @Test public void aMemberTableOfTheOtherKeyLayoutStopsStartupBothWays() throws Exception {
        var old = database("create table \"SPP_BLOCK\" (\"BLOCKNO\" varchar(50) primary key, \"AMOUNT\" bigint)");
        var failure = assertThrows(IllegalStateException.class, () -> TableOps.createTables(old, List.of(blockTable)));
        assertTrue(failure.getMessage(), failure.getMessage().startsWith("MEMBER_TABLE_LAYOUT_CHANGED"));
        try (var numbered = generated("member-owner-keys-numbered")) {
            var global = (TableOps) numbered.loadClass("com.servpp.generated.nb.repo.BlockTable").getConstructor().newInstance();
            var scoped = database("create table \"SPP_BLOCK\" (\"SPP_OWNER\" varchar(512), \"BLOCKNO\" varchar(50), \"AMOUNT\" bigint,"
                    + " primary key (\"SPP_OWNER\", \"BLOCKNO\"))");
            failure = assertThrows(IllegalStateException.class, () -> TableOps.createTables(scoped, List.of(global)));
            assertTrue(failure.getMessage(), failure.getMessage().startsWith("MEMBER_TABLE_LAYOUT_CHANGED"));
            // A table of the matching layout is accepted as it is.
            TableOps.createTables(scoped, List.of(blockTable));
        }
    }

    /**
     * A number removed from an owner's array earlier in the transaction is free again in that array: a new object may
     * take it before the commit, and the commit leaves one row, the new member's.
     */
    @Test public void aNewMemberTakesANumberRemovedEarlierInTheSameTransaction() {
        inTransaction(none -> attach(owner("A"), block("9", 4)));
        inTransaction(none -> {
            detach(owner("A"), owner("A").findByKey("9"));
            attach(owner("A"), block("9", 3));
        });
        inTransaction(none -> {
            attach(owner("A"), block("10", 1));
            detach(owner("A"), owner("A").findByKey("10"));
            attach(owner("A"), block("10", 2));
        });
        inTransaction(none -> {
            assertEquals(2, owner("A").size());
            assertEquals(3, amount(owner("A").findByKey("9")));
            assertEquals(2, amount(owner("A").findByKey("10")));
        });
        assertEquals(1, memberRows("9"));
        assertEquals(1, memberRows("10"));
    }

    /** The number is freed only in the array it was removed from, and only in that transaction. */
    @Test public void aNumberRemovedInOneTransactionIsNotFreeInAnotherArrayOrTheNextTransaction() {
        inTransaction(none -> {
            attach(owner("A"), block("11", 4));
            attach(owner("B"), block("11", 6));
        });
        // A rolled-back removal frees nothing.
        assertThrows(RuntimeException.class, () -> inTransaction(none -> {
            detach(owner("A"), owner("A").findByKey("11"));
            throw new IllegalStateException("ROLLBACK");
        }));
        var taken = assertThrows(RuntimeException.class, () -> inTransaction(none -> attach(owner("A"), block("11", 1))));
        assertTrue(String.valueOf(taken), code(taken, "MEMBER_KEY_NOT_UNIQUE") != null);
        // Removed under A, the number stays taken under B in the same transaction.
        var other = assertThrows(RuntimeException.class, () -> inTransaction(none -> {
            detach(owner("A"), owner("A").findByKey("11"));
            attach(owner("B"), block("11", 2));
        }));
        assertTrue(String.valueOf(other), code(other, "MEMBER_KEY_NOT_UNIQUE") != null);
        // Taken again in one transaction, it is not free in the next.
        inTransaction(none -> {
            detach(owner("A"), owner("A").findByKey("11"));
            attach(owner("A"), block("11", 3));
        });
        var next = assertThrows(RuntimeException.class, () -> inTransaction(none -> attach(owner("A"), block("11", 5))));
        assertTrue(String.valueOf(next), code(next, "MEMBER_KEY_NOT_UNIQUE") != null);
        inTransaction(none -> {
            assertEquals(3, amount(owner("A").findByKey("11")));
            assertEquals(6, amount(owner("B").findByKey("11")));
        });
        assertEquals(2, memberRows("11"));
    }
}
