package com.servpp.sdk.basic;

import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.ngr.ArgumentRestore;
import com.servpp.service.ngr.ModelFacts;
import com.servpp.service.ngr.QuantumStores;
import com.servpp.service.repository.JdbcMembers;
import com.servpp.service.repository.JdbcObjectRepository;
import com.servpp.service.repository.JdbcObjectSnapshotStore;
import com.servpp.service.repository.ObjectPropertyAccess;
import com.servpp.service.repository.ReadIdentityCache;
import com.servpp.service.repository.TableOps;
import com.servpp.service.transaction.JdbcQuantumJournalStore;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.sql.DataSource;
import javax.tools.ToolProvider;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Defect member-writeback on the native runtime: the owner's built-in update calls
 * {@code JdbcMembers.writeBack} for each stored collection. Driven through JdbcMembers on H2 with the generated table
 * classes of the member-owner-keys-single fixture (as JdbcMembersOwnersTest), where statement counts, row versions,
 * replaced views, a second owner of the same member and a concurrent writer are observable.
 */
public class JdbcMembersWriteBackTest {
    private static final String LINKS = "SPP_BOOK_BLOCKS";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private URLClassLoader loader;
    private TableOps blockTable;
    private DataSource ds;
    private Object previousStore;
    /** The repository whose snapshot store holds the mirror rows of a concurrency: snapshot member table, else null. */
    private JdbcObjectRepository repository;

    private final AtomicInteger statements = new AtomicInteger();

    /** An H2 data source whose connections count the statements they prepare. */
    private DataSource counting(JdbcDataSource h2) {
        return (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[]{DataSource.class}, (proxy, method, arguments) -> {
            Object result;
            try { result = method.invoke(h2, arguments); }
            catch (InvocationTargetException failure) { throw failure.getCause(); }
            if (!(result instanceof Connection connection)) return result;
            return Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class}, (p, m, a) -> {
                if (m.getName().startsWith("prepare") || m.getName().equals("createStatement")) statements.incrementAndGet();
                try { return m.invoke(connection, a); }
                catch (InvocationTargetException failure) { throw failure.getCause(); }
            });
        });
    }

    @Before
    public void setUp() throws Throwable { generate(Path.of("src", "test", "resources", "ngr-gaps", "member-owner-keys-single")); }

    /** Generates and compiles the fixture's tables and starts on a fresh H2 database. */
    private void generate(Path fixture) throws Throwable {
        tearDown();
        previousStore = null;
        repository = null;
        var source = fixture.toAbsolutePath();
        var output = temporary.newFolder().toPath().resolve("generated");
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
        var h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:writeback-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        ds = counting(h2);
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
        if (repository != null)
            return new JdbcMembers<>(blockTable, LINKS, account, m -> ObjectPropertyAccess.read(m, "blockNo"),
                    m -> ObjectPropertyAccess.read(m, "blockNo"), List.of(), (m, q) -> { }, List.of(LINKS), null, true, repository);
        return new JdbcMembers<>(blockTable, LINKS, account, m -> ObjectPropertyAccess.read(m, "blockNo"),
                m -> ObjectPropertyAccess.read(m, "blockNo"), List.of(), (m, q) -> { }, List.of(LINKS), null, true);
    }

    private static void attach(JdbcMembers<Object> owner, Object member) { JdbcMembers.change(owner, member, true, "blockNo", null, x -> true); }

    private static void detach(JdbcMembers<Object> owner, Object member) { JdbcMembers.change(owner, member, false, "blockNo", null, x -> true); }

    private static long amount(Object member) { return ((Number) ObjectPropertyAccess.read(member, "amount")).longValue(); }

    private static void add(Object member, long delta) { ModelFacts.set(member, "amount", amount(member) + delta); }

    private static void transaction(DataSource ds, Consumer<Connection> work) {
        try { JdbcTransactionScope.execute(ds, connection -> { work.accept(connection); return null; }); }
        catch (SQLException failure) { throw new IllegalStateException(failure); }
    }

    /**
     * One scenario invocation with one declared LOCAL transaction, as a generated service runs it: the identity scope is
     * shared by every owner view inside it.
     */
    private void inTransaction(Consumer<Connection> work) {
        ReadIdentityCache.execute(() -> com.servpp.service.transaction.DeclaredTransactionContext.execute(
                com.servpp.service.transaction.TransactionMode.LOCAL, () -> transaction(ds, work)));
    }

    /** {@code [amount, spp_version]} of the stored member row, or null when the row is gone. */
    private long[] row(String number) {
        String version = blockTable.versioned() ? "spp_version" : "0";
        try (var connection = ds.getConnection();
             var statement = connection.prepareStatement("SELECT \"AMOUNT\", " + version + " FROM \"SPP_BLOCK\" WHERE \"BLOCKNO\" = ?")) {
            statement.setString(1, number);
            try (var rows = statement.executeQuery()) { return rows.next() ? new long[]{rows.getLong(1), rows.getLong(2)} : null; }
        } catch (SQLException failure) { throw new IllegalStateException(failure); }
    }

    private void seed(String... numbers) {
        inTransaction(none -> { for (String number : numbers) attach(owner("A"), block(number, 5)); });
    }

    /** T2 + Review condition 8: unchanged members cost no statement and keep their version; only the changed one is written. */
    @Test public void onlyTheChangedMemberIsWrittenAndAnUnchangedOwnerCostsNoStatement() {
        seed("1", "2");
        inTransaction(none -> {
            var shelf = owner("A");
            assertEquals(2, shelf.size());
            int before = statements.get();
            JdbcMembers.writeBack(shelf);
            assertEquals("no statement when nothing changed", before, statements.get());
            add(shelf.findByKey("1"), 100);
            JdbcMembers.writeBack(shelf);
        });
        assertEquals(105, row("1")[0]);
        assertEquals(1, row("1")[1]);
        assertEquals(5, row("2")[0]);
        assertEquals("the untouched member is not written", 0, row("2")[1]);
    }

    /** Review condition 2: a service re-reads the owner and installs a new view; the member changed through the old view is still written. */
    @Test public void aMemberChangedThroughAReplacedViewIsWritten() {
        seed("1");
        inTransaction(none -> {
            add(owner("A").findByKey("1"), 100);
            JdbcMembers.writeBack(owner("A"));
        });
        assertEquals(105, row("1")[0]);
    }

    /** Review condition 4 (native): one member row under two owners is one instance and one baseline: written once, no conflict. */
    @Test public void oneMemberUnderTwoOwnersIsWrittenOnce() throws Throwable {
        // A member under two owners needs a system-wide key: the numbered fixture (number(...)).
        generate(Path.of("src", "test", "resources", "ngr-gaps", "member-owner-keys-numbered"));
        inTransaction(none -> {
            Object shared = block("1", 5);
            attach(owner("A"), shared);
            attach(owner("B"), shared);
        });
        inTransaction(none -> {
            var a = owner("A");
            var b = owner("B");
            assertSame(a.findByKey("1"), b.findByKey("1"));
            add(a.findByKey("1"), 100);
            JdbcMembers.writeBack(a);
            JdbcMembers.writeBack(b);
        });
        assertEquals(105, row("1")[0]);
        assertEquals(1, row("1")[1]);
    }

    /** T7: another invocation commits a write to the member row after this one read it: the write-back is a version conflict. */
    @Test public void aStaleBaselineIsAVersionConflict() throws Exception {
        seed("1");
        var refused = assertThrows(IllegalStateException.class, () -> inTransaction(none -> {
            var shelf = owner("A");
            add(shelf.findByKey("1"), 100);
            var other = new Thread(() -> inTransaction(c -> {
                var concurrent = owner("A");
                add(concurrent.findByKey("1"), 1);
                JdbcMembers.writeBack(concurrent);
            }));
            other.start();
            try { other.join(); } catch (InterruptedException e) { throw new IllegalStateException(e); }
            JdbcMembers.writeBack(shelf);
        }));
        assertTrue(refused.getMessage(), String.valueOf(refused.getMessage()).contains("PERSISTENCE_VERSION_CONFLICT"));
        assertEquals("the concurrent write stands", 6, row("1")[0]);
    }

    /** Review condition 1 (bumpThenBump): a write-back rolled back with its transaction; the same change in the next transaction is written. */
    @Test public void aRolledBackWriteBackDoesNotHideTheNextChange() {
        seed("1");
        ReadIdentityCache.execute(() -> {
            var shelf = owner("A");
            assertThrows(IllegalStateException.class, () -> transaction(ds, none -> {
                add(shelf.findByKey("1"), 100);
                JdbcMembers.writeBack(shelf);
                throw new IllegalStateException("check failed");
            }));
            transaction(ds, none -> {
                Object member = shelf.findByKey("1");
                assertEquals("the rolled-back value is not seen", 5, amount(member));
                add(member, 100);
                JdbcMembers.writeBack(shelf);
            });
        });
        assertEquals(105, row("1")[0]);
        assertEquals(1, row("1")[1]);
    }

    @Test public void rollbackRestoresDirtyMembersAndTheirOriginalBaselineAcrossViews() {
        seed("1", "2");
        ReadIdentityCache.execute(() -> {
            var shelf = owner("A");
            Object member = shelf.findByKey("1");
            add(member, 100);
            var fresh = owner("A");
            int before = statements.get();
            var restore = ArgumentRestore.capture(shelf, fresh);
            assertEquals("checkpoint is lazy", before, statements.get());
            var rejection = assertThrows(IllegalStateException.class, () -> transaction(ds, none -> {
                add(member, 100);
                JdbcMembers.writeBack(shelf);
                detach(shelf, shelf.findByKey("2"));
                throw new IllegalStateException("check failed");
            }));
            assertEquals("check failed", rejection.getMessage());
            before = statements.get();
            restore.run();
            assertSame(member, shelf.findByKey("1"));
            assertEquals(105, amount(member));
            assertEquals("rollback and keyed read use the checkpoint", before, statements.get());
            assertTrue(JdbcMembers.accessed(fresh).isEmpty());
            assertEquals(1, JdbcMembers.accessed(shelf).size());
            // No further edit or read through the new view: the entry change is still pending.
            transaction(ds, none -> JdbcMembers.writeBack(fresh));
            assertSame(member, fresh.findByKey("1"));
        });
        assertEquals(105, row("1")[0]);
        assertEquals(1, row("1")[1]);
        assertEquals(5, row("2")[0]);
        assertEquals(0, row("2")[1]);
    }

    @Test public void rollbackKeepsTheVersionReadBeforeAConcurrentCommit() {
        seed("1");
        ReadIdentityCache.execute(() -> {
            var shelf = owner("A");
            add(shelf.findByKey("1"), 100);
            var restore = ArgumentRestore.capture(shelf);
            var other = CompletableFuture.runAsync(() -> writeBackBump("1", 1));
            other.join();
            restore.run();
            add(shelf.findByKey("1"), 100);
            assertConflict(assertThrows(IllegalStateException.class,
                    () -> transaction(ds, none -> JdbcMembers.writeBack(shelf))));
        });
        assertEquals(6, row("1")[0]);
        assertEquals(1, row("1")[1]);
    }

    /** T10: a member whose key changed has no row to be written by: refused, nothing written. */
    @Test public void aChangedMemberKeyIsRefused() {
        seed("1");
        var refused = assertThrows(IllegalStateException.class, () -> inTransaction(none -> {
            var shelf = owner("A");
            Object member = shelf.findByKey("1");
            ModelFacts.set(member, "blockNo", "9");
            add(member, 100);
            JdbcMembers.writeBack(shelf);
        }));
        assertTrue(refused.getMessage(), refused.getMessage().startsWith("MEMBER_KEY_CHANGED"));
        assertEquals(5, row("1")[0]);
        assertEquals(null, row("9"));
    }

    /** S6: a member inserted by += and changed in the same transaction is stored changed; an unchanged insert is not rewritten. */
    @Test public void aMemberInsertedThenChangedIsStoredChanged() {
        inTransaction(none -> {
            var shelf = owner("A");
            Object changed = block("3", 5);
            attach(shelf, changed);
            attach(shelf, block("4", 5));
            add(changed, 100);
            JdbcMembers.writeBack(shelf);
        });
        assertEquals(105, row("3")[0]);
        assertEquals(5, row("4")[0]);
        assertEquals(0, row("4")[1]);
    }

    /** S7: a member changed and then removed by -= is not written back; the deferred cleanup removes its row. */
    @Test public void aMemberChangedThenRemovedIsNotWritten() {
        seed("1");
        inTransaction(none -> {
            var shelf = owner("A");
            Object member = shelf.findByKey("1");
            add(member, 100);
            detach(shelf, member);
            JdbcMembers.writeBack(shelf);
        });
        assertEquals(null, row("1"));
    }

    // ----- Diff review B1: reading many members in one invocation (the baseline is remembered outside the
    // identity map's computeIfAbsent; a nested write broke the map once it resized, at about 12 entries)

    private static String[] numbers(int count) {
        var values = new String[count];
        for (int i = 0; i < count; i++) values[i] = String.format("%02d", i);
        return values;
    }

    /** B1 in the invocation scope (ConcurrentHashMap): 30 members read in business code, one changed, one row written. */
    @Test public void manyMembersAreReadInOneInvocationAndOnlyTheChangedOneIsWritten() {
        seed(numbers(30));
        inTransaction(none -> {
            var shelf = owner("A");
            assertEquals(30, shelf.size());
            int before = statements.get();
            JdbcMembers.writeBack(shelf);
            assertEquals("no statement when nothing changed", before, statements.get());
            add(shelf.findByKey("17"), 100);
            JdbcMembers.writeBack(shelf);
        });
        assertEquals(105, row("17")[0]);
        assertEquals(1, row("17")[1]);
        for (String number : numbers(30)) if (!number.equals("17")) assertEquals(number, 0, row(number)[1]);
    }

    /** B1 outside an invocation scope (a plain map per view): the same read and write-back. */
    @Test public void manyMembersAreReadOutsideAnInvocationScope() {
        seed(numbers(30));
        transaction(ds, none -> {
            var shelf = owner("A");
            assertEquals(30, shelf.size());
            add(shelf.findByKey("03"), 100);
            JdbcMembers.writeBack(shelf);
        });
        assertEquals(105, row("03")[0]);
        assertEquals(0, row("04")[1]);
    }

    // ----- Diff review condition 3: a member table without a version column (APP concurrency: snapshot):
    // the row lock and the image check of the baseline (as prepareMappedUpdate)

    /**
     * The real snapshot member table: the member table has no version column and its
     * revisions are the mirror rows in the snapshot store of the repository that serves the read, which the
     * generated read passes to JdbcMembers.
     */
    private void snapshotTable() throws Throwable {
        generate(Path.of("src", "test", "resources", "member-writeback-snapshot"));
        assertTrue("the fixture's member table has no version column", !blockTable.versioned());
        repository = new JdbcObjectRepository(new JdbcObjectSnapshotStore(ds, String::valueOf), new com.fasterxml.jackson.databind.ObjectMapper());
    }

    /** Whether the snapshot store holds a mirror row for the member {@code number}. */
    private boolean mirrored(String number) {
        try (var connection = ds.getConnection()) {
            return repository.getStore().find(connection, blockTable.businessType(), number).isPresent();
        } catch (SQLException failure) { throw new IllegalStateException(failure); }
    }

    @Test public void aSnapshotMemberTableWritesAChangedMember() throws Throwable {
        snapshotTable();
        seed("1", "2");
        inTransaction(none -> {
            var shelf = owner("A");
            add(shelf.findByKey("1"), 100);
            JdbcMembers.writeBack(shelf);
        });
        assertEquals(105, row("1")[0]);
        assertEquals(5, row("2")[0]);
    }

    /** A row changed by another invocation after this one read it no longer matches the baseline image: a conflict. */
    @Test public void aSnapshotMemberTableRefusesAStaleBaseline() throws Throwable {
        snapshotTable();
        seed("1");
        var refused = assertThrows(IllegalStateException.class, () -> inTransaction(none -> {
            var shelf = owner("A");
            add(shelf.findByKey("1"), 100);
            var other = new Thread(() -> inTransaction(c -> {
                var concurrent = owner("A");
                add(concurrent.findByKey("1"), 1);
                JdbcMembers.writeBack(concurrent);
            }));
            other.start();
            try { other.join(); } catch (InterruptedException e) { throw new IllegalStateException(e); }
            JdbcMembers.writeBack(shelf);
        }));
        assertTrue(refused.getMessage(), String.valueOf(refused.getMessage()).contains("PERSISTENCE_VERSION_CONFLICT"));
        assertEquals("the concurrent write stands", 6, row("1")[0]);
    }

    /**
     * The baseline of a member inserted in this transaction is its inserted image (no row id); changed and written
     * back twice in the same transaction, neither write is taken for a conflict.
     */
    @Test public void aSnapshotMemberInsertedThenChangedTwiceIsNotAConflict() throws Throwable {
        snapshotTable();
        inTransaction(none -> {
            var shelf = owner("A");
            Object member = block("3", 5);
            attach(shelf, member);
            add(member, 100);
            JdbcMembers.writeBack(shelf);
            add(member, 100);
            JdbcMembers.writeBack(shelf);
        });
        assertEquals(205, row("3")[0]);
    }

    /**
     * Snapshot-members review M1: a repository update of a snapshot member checks the row against the image in its
     * mirror row. A write-back changes the row, so it deletes the mirror row on the same connection (first-writer
     * state, revision 0) instead of leaving a stale image behind; a member without a mirror row keeps none.
     */
    @Test public void aSnapshotMemberWriteBackDeletesTheStaleMirrorRow() throws Throwable {
        snapshotTable();
        seed("1", "2");
        // The mirror row a repository update of member 1 leaves behind (its image: amount 5).
        try (var connection = ds.getConnection(); var statement = connection.prepareStatement("INSERT INTO "
                + JdbcObjectSnapshotStore.DEFAULT_TABLE_NAME + " (object_type, object_id, payload_json, updated_at, revision_token)"
                + " VALUES (?, '1', '{\"blockNo\":\"1\",\"amount\":5}', CURRENT_TIMESTAMP, 'r1')")) {
            statement.setString(1, blockTable.businessType());
            statement.executeUpdate();
        }
        assertTrue(mirrored("1"));
        inTransaction(none -> {
            var shelf = owner("A");
            add(shelf.findByKey("1"), 100);
            add(shelf.findByKey("2"), 100);
            JdbcMembers.writeBack(shelf);
        });
        assertEquals(105, row("1")[0]);
        assertEquals(105, row("2")[0]);
        assertTrue("no stale mirror row after the write-back", !mirrored("1"));
        assertTrue(!mirrored("2"));
    }

    // ----- Two connections: a repository updater of a snapshot member that read the member,
    // and with it the mirror token, before an owner write-back committed must be refused, on two connections.

    /** The snapshot member table, also served by the repository for the member's own reads and updates. */
    private void snapshotTableWithRepositoryUpdates() throws Throwable {
        snapshotTable();
        // The repository update writes mirror rows itself: the snapshot store needs a JSON serializer here.
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        repository = new JdbcObjectRepository(new JdbcObjectSnapshotStore(ds, value -> {
            try { return mapper.writeValueAsString(value); }
            catch (com.fasterxml.jackson.core.JsonProcessingException failure) { throw new IllegalStateException(failure); }
        }), mapper);
        repository.useTables(List.of(blockTable)).useAppDdlCatalog(com.servpp.service.runtime.AppDdlCatalog.empty());
    }

    /** The member as the repository reads it for its own update (the read records the revision token). */
    private Object repositoryRead(String number) {
        Class<?> type = blockTable.create().getClass();
        return repository.find(blockTable.businessType(), number, type).orElseThrow();
    }

    /** A repository update of a member read before, in a LOCAL transaction of its own (its own connection). */
    private void repositoryBump(Object read, String number, long delta) {
        inTransaction(none -> {
            add(read, delta);
            repository.update(blockTable.businessType(), number, read);
        });
    }

    private void writeBackBump(String number, long delta) {
        inTransaction(none -> {
            var shelf = owner("A");
            add(shelf.findByKey(number), delta);
            JdbcMembers.writeBack(shelf);
        });
    }

    private static void assertConflict(Throwable refused) {
        StringBuilder chain = new StringBuilder();
        for (Throwable cause = refused; cause != null; cause = cause.getCause()) chain.append(cause).append(" | ");
        assertTrue(chain.toString(), chain.toString().contains("PERSISTENCE_VERSION_CONFLICT"));
    }

    /** The updater read the mirror token r; the write-back deleted that mirror row and committed; r is refused. */
    @Test public void aRepositoryUpdaterHoldingAStaleMirrorTokenIsAConflict() throws Throwable {
        snapshotTableWithRepositoryUpdates();
        seed("1");
        repositoryBump(repositoryRead("1"), "1", 1);
        assertTrue("the repository update left a mirror row", mirrored("1"));
        Object stale = repositoryRead("1");
        writeBackBump("1", 100);
        assertTrue(!mirrored("1"));
        assertConflict(assertThrows(RuntimeException.class, () -> repositoryBump(stale, "1", 1)));
        assertEquals("the write-back stands", 106, row("1")[0]);
    }

    /** The updater read the member without a mirror row (first writer); the write-back changed the row; refused. */
    @Test public void aFirstWriterThatReadBeforeAWriteBackIsAConflict() throws Throwable {
        snapshotTableWithRepositoryUpdates();
        seed("1");
        Object stale = repositoryRead("1");
        writeBackBump("1", 100);
        assertConflict(assertThrows(RuntimeException.class, () -> repositoryBump(stale, "1", 1)));
        assertEquals("the write-back stands", 105, row("1")[0]);
        assertTrue("no mirror row of the refused update", !mirrored("1"));
    }

    /** The reverse order: the repository update commits after the write-back read its baseline; the write-back is refused. */
    @Test public void aWriteBackAfterACommittedRepositoryUpdateIsAConflict() throws Throwable {
        snapshotTableWithRepositoryUpdates();
        seed("1");
        repositoryBump(repositoryRead("1"), "1", 1);
        Throwable[] failure = new Throwable[1];
        var refused = assertThrows(RuntimeException.class, () -> inTransaction(none -> {
            var shelf = owner("A");
            add(shelf.findByKey("1"), 100);
            var other = new Thread(() -> {
                try { repositoryBump(repositoryRead("1"), "1", 1); } catch (Throwable t) { failure[0] = t; }
            });
            other.start();
            try { other.join(); } catch (InterruptedException e) { throw new IllegalStateException(e); }
            JdbcMembers.writeBack(shelf);
        }));
        assertEquals("the repository update commits", null, failure[0]);
        assertConflict(refused);
        assertEquals("the repository update stands", 7, row("1")[0]);
    }
}
