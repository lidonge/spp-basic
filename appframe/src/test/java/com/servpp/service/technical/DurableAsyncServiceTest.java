package com.servpp.service.technical;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.servpp.service.runtime.SppDateTimeJson;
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
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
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

    public record TimedEntry(@JsonDeserialize(contentUsing = SppDateTimeJson.Reader.class) List<Instant> times,
                             LocalDate day) { }

    private static final TimedEntry TIMED = new TimedEntry(Arrays.asList(
            Instant.parse("2026-12-10T09:00:00.125Z"), Instant.parse("2026-12-10T09:00:00Z"),
            Instant.parse("1969-12-31T23:59:58.875Z"), null), LocalDate.of(2026, 12, 10));

    @Test public void M19_durableCallsDeliverDateTimeArguments() throws Exception {
        var delivered = new java.util.concurrent.LinkedBlockingQueue<TimedEntry>();
        try (var service = new DurableAsyncService()) {
            service.bind(SERVICE, TimedEntry.class, delivered::add);
            assertTrue(service.intercept(SERVICE, TIMED));
            assertEquals(TIMED, delivered.poll(5, TimeUnit.SECONDS));
            service.awaitIdle();
        }
    }

    @Test public void M19_pendingFramesFromTheOldWriterAreDeliveredOnRestart() throws Exception {
        var jackson = new ObjectMapper().findAndRegisterModules();
        byte[] bytes = jackson.writeValueAsBytes(TIMED);
        assertTrue(jackson.readTree(bytes).path("times").get(0).isNumber());
        assertTrue(jackson.readTree(bytes).path("day").isArray());
        try (var log = new CallLog(file, false)) {
            log.append(bytes);
        }
        var delivered = new java.util.concurrent.LinkedBlockingQueue<TimedEntry>();
        try (var service = new DurableAsyncService()) {
            service.bind(SERVICE, TimedEntry.class, delivered::add);
            assertEquals(TIMED, delivered.poll(5, TimeUnit.SECONDS));
            service.awaitIdle();
        }
    }

    @Test public void M19_technicalCallExposesCanonicalDateTimeFacts() {
        var call = new TechnicalCall(new Object[]{TIMED}, null);
        call.returned(TIMED);
        for (var facts : List.of(call.argumentFacts().get(0), call.resultFacts())) {
            assertEquals("2026-12-10T09:00:00.125Z", facts.path("times").get(0).textValue());
            assertEquals("2026-12-10T09:00:00.000Z", facts.path("times").get(1).textValue());
            assertEquals("1969-12-31T23:59:58.875Z", facts.path("times").get(2).textValue());
            assertTrue(facts.path("times").get(3).isNull());
            assertTrue(facts.path("day").isArray());
        }
    }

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
    public static void main(String[] args) throws Exception {
        var child = new DurableAsyncServiceTest();
        child.db = args[0];
        if (args.length > 2) { child.slowDelivery(Integer.parseInt(args[2])); return; }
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

    /** Child of the kill -9 test: journals {@code total} calls, announces READY, then delivers them slowly until it is killed. */
    private void slowDelivery(int total) throws Exception {
        var journalled = new CountDownLatch(1);
        var delivered = new AtomicInteger();
        var service = boot(row -> {
            insert(row);
            if (delivered.incrementAndGet() == total / 6) { // deterministic mid-journal point: block here until killed
                try {
                    journalled.await();
                    System.out.println("MID");
                    System.out.flush();
                    new CountDownLatch(1).await();
                } catch (InterruptedException error) { throw new IllegalStateException(error); }
            }
        });
        for (int i = 0; i < total; i++) service.intercept(SERVICE, new Entry("k" + i, "v" + i));
        System.out.println("READY");
        System.out.flush();
        journalled.countDown();
        service.awaitIdle();
    }

    /**
     * Waits for a replay to drain without a wall-clock budget for the whole run: a loaded host may replay slowly, so
     * the test fails only when the number of delivered rows stops growing for {@code stallMillis}.
     */
    private void awaitReplay(DurableAsyncService service, int total, long stallMillis) throws Exception {
        int last = count();
        long moved = System.nanoTime();
        while (last < total) {
            Thread.sleep(100);
            int now = count();
            if (now > last) { last = now; moved = System.nanoTime(); }
            else if (System.nanoTime() - moved > TimeUnit.MILLISECONDS.toNanos(stallMillis))
                fail("replay stalled at " + last + " of " + total + " rows for " + stallMillis + " ms");
        }
        service.awaitIdle();
    }

    /** Audit gate P19: SIGKILL in the middle of the journal; the restart writes every record exactly once. */
    @Test public void killNineMidJournalReplaysEachRecordExactlyOnce() throws Exception {
        int total = 60;
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Dspp.async.dir=" + temp.getRoot(), "-cp", System.getProperty("java.class.path"),
                getClass().getName(), db, "true", String.valueOf(total)).redirectErrorStream(true).start();
        try {
            var out = new java.io.BufferedReader(new java.io.InputStreamReader(process.getInputStream()));
            String line;
            do { line = out.readLine(); } while (line != null && !line.equals("MID"));
            assertEquals("child never reached the mid-journal point", "MID", line);
            process.destroyForcibly(); // SIGKILL: no close, no shutdown hooks
            assertTrue(process.waitFor(30, TimeUnit.SECONDS));
            assertEquals(137, process.exitValue());
        } finally { if (process.isAlive()) process.destroyForcibly(); }
        int before = count();
        assertTrue("not killed mid-journal: " + before + " of " + total, before == total / 6);
        assertTrue(Files.size(file) > 0);
        var calls = new AtomicInteger();
        // Keep the file database open across replay. Each delivery still opens a connection and commits its own row.
        try (var keepDatabaseOpen = DriverManager.getConnection(db);
             var recovered = boot(row -> { calls.incrementAndGet(); insert(row); })) {
            awaitReplay(recovered, total, 20_000);
        }
        assertEquals(total, count());
        try (var connection = DriverManager.getConnection(db);
             var rows = connection.createStatement().executeQuery("select count(distinct id) from entries")) {
            rows.next();
            assertEquals("each record exactly once", total, rows.getInt(1));
        }
        // at-least-once delivery of the unfinished tail (the in-flight record may be redelivered); never a missing or a second row
        assertTrue(calls.get() >= total - before && calls.get() <= total - before + 1);
        assertEquals(0, Files.size(file));
        var again = new AtomicInteger();
        try (var reopened = boot(row -> again.incrementAndGet())) { reopened.awaitIdle(); }
        assertEquals(0, again.get());
        assertEquals(total, count());
    }

    @Test public void crashBeforeInsert() throws Exception { crash(false); }
    @Test public void crashAfterCommitBeforeDone() throws Exception { crash(true); }

    @Test public void invalidFsyncFailsBeforeAcceptance() {
        try (var service = new DurableAsyncService()) {
            service.configure(Map.of("fsync", "sometimes"));
            assertThrows(IllegalArgumentException.class, () -> service.bindBatch(SERVICE, Entry.class, rows -> fail()));
            assertFalse(Files.exists(file));
        }
    }

    @Test public void replayBatchesInOrderAndSplitsRolledBackDuplicates() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        try (var log = new CallLog(file, true)) {
            for (var entry : List.of(new Entry("1", "first"), new Entry("1", "duplicate"), new Entry("2", "last")))
                log.append(json.writeValueAsBytes(entry));
        }
        var batches = new ArrayList<List<String>>();
        try (var service = new DurableAsyncService()) {
            service.bindBatch(SERVICE, Entry.class, rows -> {
                batches.add(rows.stream().map(Entry::text).toList());
                try (var connection = DriverManager.getConnection(db);
                     var statement = connection.prepareStatement("insert into entries values (?, ?)")) {
                    connection.setAutoCommit(false);
                    for (var row : rows) {
                        statement.setString(1, row.key());
                        statement.setString(2, row.text());
                        statement.addBatch();
                    }
                    statement.executeBatch();
                    connection.commit();
                } catch (SQLException error) {
                    throw new IllegalStateException("23505".equals(error.getSQLState())
                            ? "PERSISTENCE_ALREADY_EXISTS" : "PERSISTENCE_INSERT_FAILED", error);
                }
            });
            service.awaitIdle();
        }
        assertEquals(List.of("first", "duplicate", "last"), batches.getFirst());
        assertEquals(2, count());
        try (var connection = DriverManager.getConnection(db);
             var rows = connection.createStatement().executeQuery("select note from entries where id='1'")) {
            assertTrue(rows.next());
            assertEquals("first", rows.getString(1));
        }
        assertEquals(0, Files.size(file));
    }

    @Test public void failedHeadCannotBeOvertakenByAnotherCall() {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var attempts = new AtomicInteger();
        var committed = new ArrayList<String>();
        try (var service = new DurableAsyncService()) {
            service.bindBatch(SERVICE, Entry.class, rows -> {
                if (attempts.getAndIncrement() == 0) {
                    started.countDown();
                    await(release);
                    throw new IllegalStateException("temporary failure");
                }
                rows.forEach(row -> committed.add(row.text()));
            });
            try {
                service.intercept(SERVICE, new Entry("same", "first"));
                await(started);
                service.intercept(SERVICE, new Entry("same", "second"));
            } finally { release.countDown(); }
            service.awaitIdle();
        }
        assertEquals(List.of("first", "second"), committed);
    }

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
