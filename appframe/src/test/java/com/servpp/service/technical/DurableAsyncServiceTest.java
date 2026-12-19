package com.servpp.service.technical;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.Assert.*;

public class DurableAsyncServiceTest {
    private static final String SERVICE = "sample.saveEntry";
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private String oldDir;
    private String db;
    private Path file;

    public record Entry(String key, String text) { }

    @Before public void setup() throws Exception {
        String dir = temp.getRoot().getAbsolutePath();
        oldDir = System.setProperty("spp.async.dir", dir);
        file = Path.of(dir, SERVICE + ".calls");
        db = "jdbc:h2:file:" + dir + "/db";
        sql("create table entries (id varchar primary key, note varchar)");
    }

    @After public void restore() {
        if (oldDir == null) System.clearProperty("spp.async.dir");
        else System.setProperty("spp.async.dir", oldDir);
    }

    private void sql(String statement) throws SQLException {
        try (var connection = DriverManager.getConnection(db)) {
            connection.createStatement().execute(statement);
        }
    }

    private int count() throws SQLException {
        try (var connection = DriverManager.getConnection(db);
             var rows = connection.createStatement().executeQuery("select count(*) from entries")) {
            rows.next();
            return rows.getInt(1);
        }
    }

    private void insert(Entry row) {
        try (var connection = DriverManager.getConnection(db);
             var statement = connection.prepareStatement("insert into entries values (?, ?)")) {
            connection.setAutoCommit(false);
            statement.setString(1, row.key());
            statement.setString(2, row.text());
            statement.executeUpdate();
            connection.commit();
        } catch (SQLException error) {
            throw new IllegalStateException("23505".equals(error.getSQLState())
                    ? "PERSISTENCE_ALREADY_EXISTS" : "PERSISTENCE_INSERT_FAILED", error);
        }
    }

    private static DurableAsyncService boot(Consumer<Entry> proceed) {
        var service = new DurableAsyncService();
        service.bind(SERVICE, Entry.class, proceed);
        return service;
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(60, TimeUnit.SECONDS)) throw new IllegalStateException("timeout");
        } catch (InterruptedException error) { throw new IllegalStateException(error); }
    }

    @Test public void returnsBeforeInsertAndPersistsDetachedInput() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var service = boot(row -> {
            started.countDown();
            await(release);
            insert(row);
        })) {
            try {
                assertTrue(service.intercept(SERVICE, new Entry("1", "first")));
                await(started);
                assertEquals(0, count());
                assertTrue(Files.size(file) > 0);
            } finally { release.countDown(); }
            service.awaitIdle();
            assertEquals(1, count());
            assertEquals(0, Files.size(file));
        }
    }

    @Test public void databaseRecoversWithoutRestart() throws Exception {
        var failed = new CountDownLatch(2);
        sql("alter table entries rename to unavailable");
        try (var service = boot(row -> {
            try { insert(row); }
            catch (IllegalStateException e) { failed.countDown(); throw e; }
        })) {
            service.intercept(SERVICE, new Entry("2", "retry"));
            await(failed);
            assertTrue(Files.size(file) > 0);
            sql("alter table unavailable rename to entries");
            service.awaitIdle();
            assertEquals(1, count());
        }
    }

    /** Child exits without close or shutdown hooks, on either side of the database commit. */
    public static void main(String[] args) {
        var child = new DurableAsyncServiceTest();
        child.db = args[0];
        var service = boot(row -> {
            if (Boolean.parseBoolean(args[1])) child.insert(row);
            Runtime.getRuntime().halt(37);
        });
        service.intercept(SERVICE, new Entry("3", "crash"));
        service.awaitIdle();
    }

    private void crash(boolean committed) throws Exception {
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Dspp.async.dir=" + temp.getRoot(), "-cp", System.getProperty("java.class.path"),
                getClass().getName(), db, String.valueOf(committed)).inheritIO().start();
        try {
            assertTrue(process.waitFor(90, TimeUnit.SECONDS));
            assertEquals(37, process.exitValue());
        } finally { if (process.isAlive()) process.destroyForcibly(); }
        assertEquals(committed ? 1 : 0, count());
        assertTrue(Files.size(file) > 0);
        var calls = new AtomicInteger();
        try (var recovered = boot(row -> { calls.incrementAndGet(); insert(row); })) {
            recovered.awaitIdle();
        }
        assertEquals(1, count());
        assertEquals(1, calls.get());
        try (var reopened = boot(row -> calls.incrementAndGet())) { reopened.awaitIdle(); }
        assertEquals(1, calls.get());
    }

    @Test public void crashBeforeInsert() throws Exception { crash(false); }
    @Test public void crashAfterCommitBeforeDone() throws Exception { crash(true); }

    @Test public void completedOffsetsAndTornTail() throws Exception {
        long second;
        try (var log = new CallLog(file, true)) {
            long first = log.append(new byte[]{1});
            second = log.append(new byte[]{2});
            log.done(first, false);
        }
        Files.write(file, new byte[]{1, 2, 3}, StandardOpenOption.APPEND);
        try (var log = new CallLog(file, true)) {
            assertEquals(java.util.Set.of(second), log.recover());
            assertArrayEquals(new byte[]{2}, log.call(second));
        }
    }

    @Test public void corruptionIsNotDiscarded() throws Exception {
        try (var log = new CallLog(file, true)) { log.append(new byte[]{1}); }
        byte[] data = Files.readAllBytes(file);
        data[data.length - 1] ^= 1;
        Files.write(file, data);
        try (var log = new CallLog(file, true)) {
            assertThrows(IOException.class, log::recover);
        }
        assertArrayEquals(data, Files.readAllBytes(file));
    }
}
