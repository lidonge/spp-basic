package com.servpp.service.cache;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.agreecache.api.IVirtualClient;
import com.servpp.agreecache.center.DefaultCenter;
import com.servpp.agreecache.center.Phase;
import com.servpp.agreecache.store.SimplePhysicalCenter;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.ngr.SppModel;
import com.servpp.service.repository.JdbcObjectRepository;
import com.servpp.service.repository.JdbcObjectSnapshotStore;
import com.servpp.service.repository.SharedReadCaches;
import com.servpp.service.repository.TableOps;
import com.servpp.service.runtime.AppDdlCatalog;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.h2.jdbcx.JdbcDataSource;
import org.h2.tools.Server;
import org.junit.After;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;

import static org.junit.Assert.*;

public class AgreedCacheTest {
    @Rule public Timeout timeout = Timeout.seconds(60);

    @After public void reset() { SharedReadCaches.reset(); }

    @Test public void M20_agreedSnapshotRetainsDateTimeValuesOnAHit() {
        try (var center = new DefaultCenter(new SimplePhysicalCenter())) {
            var cache = new AgreeCacheSharedReadCache(center, center, "datetime-client");
            var columns = new java.util.LinkedHashMap<String, Object>();
            columns.put("at", java.time.OffsetDateTime.parse("2026-12-10T22:00:00.125+13:00"));
            columns.put("zero", java.time.OffsetDateTime.parse("2026-12-10T22:00:00+13:00"));
            columns.put("past", java.time.OffsetDateTime.parse("1970-01-01T12:59:59.875+13:00"));
            columns.put("missing", null);
            var row = new TableOps.Row("stamp", "1", columns);
            try {
                assertEquals(columns, cache.snapshot("facts", () -> List.of(row)).get("stamp").columns());
                assertEquals(columns, cache.snapshot("facts", () -> {
                    throw new AssertionError("The second read should hit the cache");
                }).get("stamp").columns());
            } finally {
                center.unregisterClient("datetime-client");
            }
        }
    }

    @Test public void committedRowsSwitchTogetherAfterTheLastAcknowledgment() throws Exception {
        try (var fixture = new Local()) {
            assertEquals("old", fixture.db.read("a"));
            assertEquals("old", fixture.readOther("a"));
            assertNull(fixture.db.read("new"));
            JdbcTransactionScope.execute(fixture.db.source, connection -> {
                fixture.db.update(connection, "committed");
                fixture.db.table.insert(connection, "new", new Rate("new", "inserted"), false);
                assertEquals("committed", fixture.db.read("a"));
                assertEquals(Phase.VALID, fixture.store.read("rates").phase());
                return null;
            });
            assertTrue(fixture.prepare.await(5, TimeUnit.SECONDS));
            assertEquals("committed", fixture.db.databaseValue("a"));
            assertEquals("old", fixture.db.read("a"));
            assertEquals("old", fixture.readOther("b"));
            assertNull(fixture.db.read("new"));
            fixture.allowAck.complete(null);
            awaitValue(fixture.db, "committed");
            assertEquals("committed", fixture.readOther("a"));
            assertEquals("committed", fixture.readOther("b"));
            assertEquals("inserted", fixture.readOther("new"));
        }
    }

    @Test public void unresponsiveMemberStallsUntilStoppedAndUnregistered() throws Exception {
        try (var fixture = new Local()) {
            assertEquals("old", fixture.db.read("a"));
            assertEquals("old", fixture.readOther("a"));
            fixture.db.commit("new");
            assertTrue(fixture.prepare.await(5, TimeUnit.SECONDS));
            assertEquals("new", fixture.db.databaseValue("a"));
            assertEquals(Phase.PREPARING, fixture.store.read("rates").phase());
            assertEquals("old", fixture.db.read("a"));
            fixture.center.unregisterClient("other");
            awaitValue(fixture.db, "new");
        }
    }

    @Test public void rollbackAndRolledBackSavepointLeaveTheEpochUnchanged() throws Exception {
        try (var fixture = new Local()) {
            assertEquals("old", fixture.db.read("a"));
            assertEquals("old", fixture.readOther("a"));
            var before = fixture.store.read("rates");
            assertThrows(IllegalArgumentException.class, () -> JdbcTransactionScope.execute(fixture.db.source, c -> {
                fixture.db.update(c, "rolled back");
                throw new IllegalArgumentException("rollback");
            }));
            JdbcTransactionScope.execute(fixture.db.source, c -> {
                assertThrows(IllegalArgumentException.class, () -> JdbcTransactionScope.withSavepoints(() -> {
                    fixture.db.update(c, "rolled back to savepoint");
                    throw new IllegalArgumentException("rollback");
                }));
                return null;
            });
            assertEquals("old", fixture.db.databaseValue("a"));
            assertEquals("old", fixture.readOther("a"));
            assertEquals(before, fixture.store.read("rates"));
        }
    }

    @Test public void callerOwnedWritesOnlyPrepareAfterTheCommitHook() throws Exception {
        try (var fixture = new Local(); var connection = fixture.db.source.getConnection()) {
            assertEquals("old", fixture.db.read("a"));
            assertEquals("old", fixture.readOther("a"));
            var before = fixture.store.read("rates");
            connection.setAutoCommit(false);
            JdbcTransactionScope.withConnection(fixture.db.source, connection, c -> {
                fixture.db.update(c, "rollback");
                return null;
            });
            connection.rollback();
            JdbcTransactionScope.afterCallerRollback(connection);
            assertEquals(before, fixture.store.read("rates"));
            JdbcTransactionScope.withConnection(fixture.db.source, connection, c -> {
                fixture.db.update(c, "external");
                return null;
            });
            assertEquals(before, fixture.store.read("rates"));
            connection.commit();
            assertEquals("external", fixture.db.databaseValue("a"));
            assertEquals(before, fixture.store.read("rates"));
            JdbcTransactionScope.afterCallerCommit(connection);
            JdbcTransactionScope.afterCallerCommit(connection);
            assertTrue(fixture.prepare.await(5, TimeUnit.SECONDS));
            fixture.allowAck.complete(null);
            awaitValue(fixture.db, "external");
            assertEquals("external", fixture.readOther("a"));
            assertEquals(before.epoch() + 1, fixture.store.read("rates").epoch());
        }
    }

    @Test public void committedRowsSwitchAcrossTwoJvmProcesses() throws Exception {
        String uri = System.getenv("SPP_TEST_VALKEY_URI");
        Assume.assumeNotNull(uri);
        var h2 = Server.createTcpServer("-tcpPort", "0", "-ifNotExists").start();
        String url = "jdbc:h2:tcp://127.0.0.1:" + h2.getPort() + "/mem:rates;DB_CLOSE_DELAY=-1";
        String namespace = "spp-agreed-test:" + UUID.randomUUID();
        try {
            new Database(url).initialize();
            try (var a = new Worker(uri, namespace, "a", url); var b = new Worker(uri, namespace, "b", url)) {
                assertEquals("old", a.call("read"));
                assertEquals("old", b.call("read"));
                assertEquals("new", a.call("commit"));
                assertEquals("new", b.call("read"));
                assertEquals("new", a.call("read"));
            }
        } finally {
            h2.stop();
        }
    }

    private static void awaitValue(Database db, String expected) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        String observed;
        while (!(observed = db.read("a")).equals(expected) && System.nanoTime() < deadline)
            Thread.sleep(10);
        assertEquals(expected, observed);
    }

    public static final class ProcessMain {
        public static void main(String[] args) throws Exception {
            var db = new Database(args[0]);
            var input = new BufferedReader(new InputStreamReader(System.in));
            for (String command; (command = input.readLine()) != null; ) {
                if (command.equals("commit")) {
                    db.commit("new");
                    awaitValue(db, "new");
                }
                System.out.println(db.read("a"));
            }
        }
    }

    private static final class Worker implements AutoCloseable {
        private final Process process;
        private final PrintWriter commands;
        private final BufferedReader replies;

        Worker(String uri, String namespace, String name, String url) throws Exception {
            process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-XX:ActiveProcessorCount=2",
                    "-Dagreecache.uri=" + uri, "-Dagreecache.namespace=" + namespace, "-Dagreecache.clientName=" + name,
                    "-cp", System.getProperty("surefire.test.class.path"), ProcessMain.class.getName(), url)
                    .redirectError(ProcessBuilder.Redirect.INHERIT).start();
            commands = new PrintWriter(process.getOutputStream(), true);
            replies = process.inputReader();
        }

        String call(String command) throws Exception {
            commands.println(command);
            var response = CompletableFuture.supplyAsync(() -> {
                try { return replies.readLine(); }
                catch (java.io.IOException failure) { throw new IllegalStateException(failure); }
            }).get(20, TimeUnit.SECONDS);
            assertNotNull("Worker exited while handling " + command, response);
            return response;
        }

        @Override public void close() throws Exception {
            commands.close();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
            replies.close();
        }
    }

    private static final class Local implements AutoCloseable {
        final Database db = new Database("jdbc:h2:mem:" + UUID.randomUUID());
        final SimplePhysicalCenter store = new SimplePhysicalCenter();
        final CountDownLatch prepare = new CountDownLatch(1);
        final CompletableFuture<Void> allowAck = new CompletableFuture<>();
        final DefaultCenter center = new DefaultCenter(store) {
            @Override public void registerClient(String name, String key, IVirtualClient client) {
                super.registerClient(name, key, !name.equals("other") ? client : new IVirtualClient() {
                    @Override public String getName() { return name; }
                    @Override public CompletableFuture<Void> prepareDirty(String table, long epoch) {
                        prepare.countDown();
                        return allowAck.thenCompose(ignored -> client.prepareDirty(table, epoch));
                    }
                });
            }
        };
        final AgreeCacheSharedReadCache other = new AgreeCacheSharedReadCache(center, center, "other");
        final java.sql.Connection keepAlive = db.source.getConnection();

        Local() throws Exception {
            db.initialize();
            SharedReadCaches.install(new AgreeCacheSharedReadCache(center, center, "writer"));
        }

        String readOther(String code) {
            var row = other.snapshot("rates", db::loadSnapshot).get(code);
            return row == null ? null : (String) row.columns().get("label");
        }

        @Override public void close() throws Exception {
            center.close();
            keepAlive.close();
        }
    }

    private static final class Database {
        final JdbcDataSource source = new JdbcDataSource();
        final RateTable table = new RateTable();
        final JdbcObjectRepository repo;

        Database(String url) {
            source.setURL(url);
            var store = new JdbcObjectSnapshotStore(source, Object::toString);
            repo = new JdbcObjectRepository(store, new ObjectMapper())
                    .useAppDdlCatalog(AppDdlCatalog.fromProperties(new Properties())).useTables(List.of(table));
        }

        void initialize() throws Exception {
            TableOps.createTables(source, List.of(table));
            try (var c = source.getConnection(); var s = c.createStatement()) {
                s.executeUpdate("insert into rates values ('a', 'old', 1), ('b', 'old', 1)");
            }
        }

        String read(String code) { return repo.find("Rate", code, Rate.class).map(rate -> rate.label).orElse(null); }

        String databaseValue(String code) throws Exception {
            try (var c = source.getConnection()) {
                return (String) table.rowsByKey(c, List.of(code), false).getFirst().columns().get("label");
            }
        }

        List<TableOps.Row> loadSnapshot() {
            try (var c = source.getConnection()) { return table.allRows(c); }
            catch (java.sql.SQLException failure) { throw new IllegalStateException(failure); }
        }

        void update(java.sql.Connection connection, String label) {
            assertTrue(table.updateVersioned(connection, "a", new Rate("a", label), 1L));
            assertTrue(table.updateVersioned(connection, "b", new Rate("b", label), 1L));
        }

        void commit(String label) throws Exception {
            JdbcTransactionScope.execute(source, connection -> { update(connection, label); return null; });
        }
    }

    private static final class Rate implements SppModel {
        String code;
        String label;
        Rate(String code, String label) { this.code = code; this.label = label; }
        @Override public String[] sppProperties() { return new String[]{"code", "label"}; }
        @Override public void sppEach(java.util.function.BiConsumer<String, Object> visitor) {
            visitor.accept("code", code);
            visitor.accept("label", label);
        }
        @Override public Object sppGet(String property) { return property.equals("code") ? code : label; }
        @Override public void sppSet(String property, Object value) {
            if (property.equals("code")) code = (String) value;
            else label = (String) value;
        }
        @Override public void sppSetNumber(String property, java.math.BigDecimal value) {
            throw new IllegalArgumentException(property);
        }
        @Override public Class<?> sppType(String property) { return String.class; }
        @Override public Object sppNewFact(String property) { return null; }
        @Override public Object sppConvert(String property, Object value, ObjectMapper mapper) {
            return mapper.convertValue(value, String.class);
        }
        @Override public SppModel sppNew() { return new Rate(null, null); }
        @Override public void sppAssign(SppModel target) { sppEach(target::sppSet); }
        @Override public SppModel sppCopy() { return new Rate(code, label); }
    }

    private static final class RateTable extends TableOps {
        @Override public String name() { return "rates"; }
        @Override public String businessType() { return "Rate"; }
        @Override public String sharedReadCache() { return "agreed"; }
        @Override public boolean versioned() { return true; }
        @Override protected String[] columns() { return new String[]{"code", "label"}; }
        @Override protected String[] normalizedColumns() { return columns(); }
        @Override protected String[] types() { return new String[]{"VARCHAR", "VARCHAR"}; }
        @Override protected boolean[] objectBacked() { return new boolean[]{true, true}; }
        @Override protected boolean[] json() { return new boolean[]{false, false}; }
        @Override protected String[] keys() { return new String[]{"code"}; }
        @Override protected String[] platformKeys() { return new String[0]; }
        @Override protected Role role() { return null; }
        @Override protected Owner[] owners() { return new Owner[0]; }
        @Override protected String selectHead() { return "select code, label, spp_version from rates"; }
        @Override protected String orderBy() { return " order by code"; }
        @Override protected String[] selects() {
            String key = selectHead() + " where code = ?";
            return new String[]{key, key + " for update", selectHead() + orderBy()};
        }
        @Override protected Object read(Object model, int column) {
            return column == 0 ? ((Rate) model).code : ((Rate) model).label;
        }
        @Override protected void write(Object model, int column, Object value) {
            if (column == 0) ((Rate) model).code = (String) value;
            else ((Rate) model).label = (String) value;
        }
        @Override public Class<?> modelClass() { return Rate.class; }
        @Override public Object create() { return new Rate(null, null); }
        @Override public Object createView(Class<?> type) { return null; }
        @Override public String[] ddl(boolean postgres) {
            return new String[]{"create table rates (code varchar primary key, label varchar, spp_version bigint default 1)"};
        }
    }
}
