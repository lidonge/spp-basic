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
        var source = Path.of("src", "test", "resources", "ngr-gaps", "member-owner-keys-single").toAbsolutePath();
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
        bookTable = (TableOps) loader.loadClass("com.servpp.generated.nb.repo.BookTable").getConstructor().newInstance();
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:scoped-members-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        TableOps.createTables(ds, List.of(bookTable, blockTable));
        previousStore = QuantumStores.process().getQuantumJournalStore();
        QuantumStores.process().setQuantumJournalStore(new JdbcQuantumJournalStore(ds));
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
}
