package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.Service;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.ngr.LocalBlocks;
import com.servpp.service.ngr.LocalTx;
import com.servpp.service.runtime.ExampleServiceBarrier;
import com.servpp.service.runtime.ExampleServiceFaults;
import com.servpp.service.runtime.GeneratedServiceEntry;
import com.servpp.service.test.GeneratedApp;
import com.servpp.service.transaction.TransactionMode;
import com.servpp.service.transaction.TransactionOutcomes;
import com.servpp.service.transaction.TransactionPropagation;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import javax.tools.ToolProvider;

import org.junit.AfterClass;
import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/**
 * Stored member collections in SAGA / AT stages (automatic technical compensation from row images). A calculation
 * stage that adds or removes stored members ({@code +=} / {@code -=}) writes their rows at once on a real LocalTx, as in
 * a LOCAL block. The stage images cover the member rows, their mirror rows and the owner's link rows, so a later
 * failure puts them back with the owner row: a clean rollback, or SAGA_COMPENSATION_CONFLICT (outcome UNKNOWN) when a
 * row changed after its stage committed. A member type with quantum facts cannot be put back on its own
 * (COMMITTED_STAGE_COMPENSATION_REQUIRED, outcome UNKNOWN). After the compensation, the member views read the rows again.
 */
public class MemberWriteBackSagaTest {
    @ClassRule public static TemporaryFolder shared = new TemporaryFolder();
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static App images, quantum, scoped;

    @AfterClass public static void close() throws Exception {
        if (images != null) images.close();
        if (quantum != null) quantum.close();
        if (scoped != null) scoped.close();
    }

    private static synchronized App images() throws Exception {
        if (images == null) images = App.boot(shared, "member-saga-images", "racks");
        return images;
    }

    private static synchronized App quantum() throws Exception {
        if (quantum == null) quantum = App.boot(shared, "member-saga-quantum", "hold");
        return quantum;
    }

    private static synchronized App scoped() throws Exception {
        if (scoped == null) scoped = App.boot(shared, "member-saga-scoped", "racks");
        return scoped;
    }

    /**
     * The default member table (keys scoped to the owner): a write-back, a {@code +=} and a {@code -=} in committed
     * stages are put back when a later stage fails, member rows and link rows exactly as before.
     */
    @Test public void ownerScopedMembersArePutBackInEachForm() throws Exception {
        App app = scoped();
        app.ok("openShelf", "{\"shelf\":{\"code\":\"K1\"}}");
        app.ok("addBlock", "{\"line\":{\"shelf\":\"K1\"},\"block\":{\"blockNo\":\"11\",\"pos\":1,\"amount\":5}}");
        app.ok("addBlock", "{\"line\":{\"shelf\":\"K1\"},\"block\":{\"blockNo\":\"12\",\"pos\":2,\"amount\":6}}");
        app.ok("openTicket", "{\"ticket\":{\"code\":\"TK\",\"qty\":1}}");
        assertTrue("members keyed per owner", app.rows("select * from SPP_BLOCK").getFirst().startsWith("spp-composite:"));
        var before = app.scopedRows();
        assertEquals(List.of("K1|0|2"), app.rows("select CODE, REVS, spp_version from SHELVES"));

        assertCleanRollback(app.call("bumpThenFail", "{\"line\":{\"shelf\":\"K1\",\"no\":\"11\"},\"ticket\":{\"code\":\"TK\",\"qty\":2}}"), "PERSISTENCE_ALREADY_EXISTS");
        assertEquals("write-back", before, app.scopedRows());

        assertCleanRollback(app.call("addThenFail", "{\"line\":{\"shelf\":\"K1\"},\"block\":{\"blockNo\":\"13\",\"pos\":3,\"amount\":7},\"ticket\":{\"code\":\"TK\",\"qty\":2}}"), "PERSISTENCE_ALREADY_EXISTS");
        assertEquals("+=", before, app.scopedRows());

        assertCleanRollback(app.call("dropThenFail", "{\"line\":{\"shelf\":\"K1\",\"no\":\"12\"},\"ticket\":{\"code\":\"TK\",\"qty\":2}}"), "PERSISTENCE_ALREADY_EXISTS");
        assertEquals("-=", before, app.scopedRows());
    }

    @Test public void compensatedShelfCanBeUpdatedWithoutRereadingIt() throws Exception {
        retryAfterIrreversibleTicket(false);
    }

    @Test public void compensatedShelfRejectsAStaleWriteAfterAConcurrentUpdate() throws Exception {
        retryAfterIrreversibleTicket(true);
    }

    private void retryAfterIrreversibleTicket(boolean concurrentWriter) throws Exception {
        try (App app = App.boot(temporary, "member-saga-scoped", "racks")) {
            app.ok("openShelf", "{\"shelf\":{\"code\":\"K1\"}}");
            app.ok("addBlock", "{\"line\":{\"shelf\":\"K1\"},\"block\":{\"blockNo\":\"11\",\"pos\":1,\"amount\":5}}");
            app.ok("addBlock", "{\"line\":{\"shelf\":\"K1\"},\"block\":{\"blockNo\":\"12\",\"pos\":2,\"amount\":6}}");
            app.ok("openTicket", "{\"ticket\":{\"code\":\"TK\",\"qty\":1}}");
            app.retryShelf(concurrentWriter);
        }
    }

    /** T1, T2 and the fail block / second transaction after a compensated stage (spptest, native). */
    @Test public void aCompensatedSagaStagePutsBackItsMemberRowsOnNative() throws Throwable {
        Path fixture = Path.of("src", "test", "resources", "member-saga").toAbsolutePath();
        assertEquals(3, FailRestoreNativeTest.runNativeSuite(temporary, fixture, fixture.resolve("racks.spptest")));
    }

    /** Spring and TS refuse the SAGA transaction mode at build time, so neither generates a stage that leaves members uncompensated. */
    @Test public void springAndTsRefuseTheSagaBlockWithTheirCodes() throws Exception {
        Path fixture = Path.of("src", "test", "resources", "member-saga").toAbsolutePath();
        for (String target : new String[]{"spring-mybatis", "ts-nest"}) {
            Path out = temporary.newFolder().toPath().resolve(target);
            Exception failure = assertThrows(Exception.class, () -> Main.run(new String[]{"build", "--target", target,
                    "--source", fixture.toString(), "--environment", "develop", "--out", out.toString()}));
            String expected = target.startsWith("spring") ? "SPRING_TARGET_UNSUPPORTED" : "TS_TARGET_UNSUPPORTED";
            assertTrue(String.valueOf(failure), failure instanceof com.servpp.sdk.CompilationException);
            assertEquals(String.valueOf(failure), expected, ((com.servpp.sdk.CompilationException) failure).code());
        }
    }

    /** T4: a write-back of a snapshot member drops its mirror row; the compensation puts it back. */
    @Test public void aCompensatedWriteBackOfASnapshotMemberPutsItsMirrorRowBack() throws Throwable {
        Path fixture = Path.of("src", "test", "resources", "member-saga-snapshot").toAbsolutePath();
        assertEquals(1, FailRestoreNativeTest.runNativeSuite(temporary, fixture, fixture.resolve("racks.spptest")));
    }

    /** T1: the owner update wrote back a member; the ticket stage fails: owner and member row are put back. */
    @Test public void aCompensatedOwnerUpdatePutsBackTheMemberItWroteBack() throws Exception {
        App app = images();
        app.ok("openShelf", "{\"shelf\":{\"code\":\"S1\"}}");
        app.ok("addBlock", "{\"line\":{\"shelf\":\"S1\"},\"block\":{\"blockNo\":\"11\",\"pos\":1,\"amount\":5}}");
        app.ok("openTicket", "{\"ticket\":{\"code\":\"T11\",\"qty\":1}}");
        Throwable failure = app.call("bumpThenFail", "{\"line\":{\"shelf\":\"S1\",\"no\":\"11\"},\"ticket\":{\"code\":\"T11\",\"qty\":2}}");
        assertCleanRollback(failure, "PERSISTENCE_ALREADY_EXISTS");
        assertEquals(5, app.number("select AMOUNT from SPP_BLOCK where BLOCKNO = '11'"));
        assertEquals(0, app.number("select REVS from SHELVES where CODE = 'S1'"));
    }

    /**
     * T2: the calculation stage added a member and committed; a later stage fails: the member row and its link row go.
     * The calculation stage names the owner update only so the staged block sees its data source; that update writes
     * with row images, so no compensation call reaches it (one would fail with COMMITTED_STAGE_COMPENSATION_REQUIRED).
     */
    @Test public void aCompensatedCalculationStageRemovesTheMemberAndItsLinkRow() throws Exception {
        App app = images();
        String scenario = app.source("SimpleAddThenFail");
        assertTrue(scenario, scenario.contains("new com.servpp.service.ngr.LocalBlocks.Stage(com.servpp.service.transaction.TransactionMode.AT, new Service[]{updateShelf}, () -> {"));
        assertTrue(scenario, scenario.contains("com.servpp.service.ngr.LocalTx.begin($sppMembers"));
        app.ok("openShelf", "{\"shelf\":{\"code\":\"S2\"}}");
        app.ok("openTicket", "{\"ticket\":{\"code\":\"T21\",\"qty\":1}}");
        Throwable failure = app.call("addThenFail", "{\"line\":{\"shelf\":\"S2\"},\"block\":{\"blockNo\":\"21\",\"pos\":7,\"amount\":5},\"ticket\":{\"code\":\"T21\",\"qty\":2}}");
        assertCleanRollback(failure, "PERSISTENCE_ALREADY_EXISTS");
        assertEquals(0, app.number("select count(*) from SPP_BLOCK where BLOCKNO = '21'"));
        assertEquals(0, app.number("select count(*) from SPP_SHELVES_BLOCKS where owner_key = 'S2'"));
    }

    /**
     * T3: the calculation stage removed a member (its row is deleted at commit, before the stage reads its after
     * images); a later stage fails: member row and link row come back, ordinal included, and no false conflict.
     */
    @Test public void aRemovedMemberComesBackWithItsLinkRow() throws Exception {
        App app = images();
        app.ok("openShelf", "{\"shelf\":{\"code\":\"S3\"}}");
        app.ok("addBlock", "{\"line\":{\"shelf\":\"S3\"},\"block\":{\"blockNo\":\"31\",\"pos\":1,\"amount\":5}}");
        app.ok("addBlock", "{\"line\":{\"shelf\":\"S3\"},\"block\":{\"blockNo\":\"32\",\"pos\":2,\"amount\":6}}");
        app.ok("openTicket", "{\"ticket\":{\"code\":\"T31\",\"qty\":1}}");
        long ordinal = app.number("select ordinal from SPP_SHELVES_BLOCKS where owner_key = 'S3' and member_key = '32'");
        Throwable failure = app.call("dropThenFail", "{\"line\":{\"shelf\":\"S3\",\"no\":\"32\"},\"ticket\":{\"code\":\"T31\",\"qty\":2}}");
        assertCleanRollback(failure, "PERSISTENCE_ALREADY_EXISTS");
        assertEquals(6, app.number("select AMOUNT from SPP_BLOCK where BLOCKNO = '32'"));
        assertEquals(ordinal, app.number("select ordinal from SPP_SHELVES_BLOCKS where owner_key = 'S3' and member_key = '32'"));
        assertEquals(2, app.number("select count(*) from SPP_SHELVES_BLOCKS where owner_key = 'S3'"));
    }

    /** T5: another call changes the member row after its stage committed; a later stage fails: conflict, UNKNOWN. */
    @Test public void aMemberRowChangedAfterItsStageCommittedIsAConflict() throws Exception {
        App app = images();
        app.ok("openShelf", "{\"shelf\":{\"code\":\"S5\"}}");
        app.ok("addBlock", "{\"line\":{\"shelf\":\"S5\"},\"block\":{\"blockNo\":\"51\",\"pos\":1,\"amount\":5}}");
        app.ok("openTicket", "{\"ticket\":{\"code\":\"T51\",\"qty\":1}}");
        Throwable failure;
        try (var gate = ExampleServiceBarrier.gate("racks.addTicket")) {
            var running = app.start("bumpThenFail", "{\"line\":{\"shelf\":\"S5\",\"no\":\"51\"},\"ticket\":{\"code\":\"T51\",\"qty\":2}}");
            assertTrue("the ticket stage starts after the owner stage committed", gate.awaitReached(60_000));
            assertEquals(105, app.number("select AMOUNT from SPP_BLOCK where BLOCKNO = '51'"));
            app.execute("update SPP_BLOCK set AMOUNT = 77 where BLOCKNO = '51'");
            gate.release();
            failure = running.join();
        }
        assertNotNull(failure);
        assertTrue(chain(failure), chain(failure).contains("PERSISTENCE_ALREADY_EXISTS"));
        assertTrue(suppressed(failure), suppressed(failure).contains("SAGA_COMPENSATION_CONFLICT: Block:51"));
        assertSame(TransactionOutcomes.Outcome.UNKNOWN, outcome(failure));
        assertEquals("the other call's write stays", 77, app.number("select AMOUNT from SPP_BLOCK where BLOCKNO = '51'"));
    }

    /** T10: the owner update itself fails right after the calculation stage committed: the member goes again. */
    @Test public void aFailingOwnerUpdateCompensatesTheCalculationStage() throws Exception {
        App app = images();
        app.ok("openShelf", "{\"shelf\":{\"code\":\"S10\"}}");
        Throwable failure;
        try (var fault = ExampleServiceFaults.activate("racks.updateShelf", "after")) {
            failure = app.call("addBlock", "{\"line\":{\"shelf\":\"S10\"},\"block\":{\"blockNo\":\"101\",\"pos\":1,\"amount\":5}}");
            fault.verifyTriggered();
        }
        assertCleanRollback(failure, "EXAMPLE_SERVICE_FAULT");
        assertEquals(0, app.number("select count(*) from SPP_BLOCK where BLOCKNO = '101'"));
        assertEquals(0, app.number("select count(*) from SPP_SHELVES_BLOCKS where owner_key = 'S10'"));
    }

    /**
     * T10, version conflict: the owner row changes before the owner update writes it. The calculation stage is
     * compensated cleanly (member and link row gone), so the block's conflict retry adds the member once.
     */
    @Test public void aVersionConflictOfTheOwnerUpdateRetriesOverCompensatedMemberRows() throws Exception {
        App app = images();
        app.ok("openShelf", "{\"shelf\":{\"code\":\"S12\"}}");
        Throwable failure;
        try (var gate = ExampleServiceBarrier.gate("racks.updateShelf")) {
            var running = app.start("addBlock", "{\"line\":{\"shelf\":\"S12\"},\"block\":{\"blockNo\":\"121\",\"pos\":1,\"amount\":5}}");
            assertTrue(gate.awaitReached(60_000));
            assertEquals("the calculation stage committed the member", 1, app.number("select count(*) from SPP_BLOCK where BLOCKNO = '121'"));
            app.execute("update SHELVES set REVS = 50, spp_version = spp_version + 1 where CODE = 'S12'");
            gate.release();
            failure = running.join();
        }
        assertNull(chain(failure), failure);
        assertEquals(1, app.number("select count(*) from SPP_BLOCK where BLOCKNO = '121'"));
        assertEquals(1, app.number("select count(*) from SPP_SHELVES_BLOCKS where owner_key = 'S12'"));
        assertEquals(50, app.number("select REVS from SHELVES where CODE = 'S12'"));
    }

    /** T9: without a later failure the calculation stage and the owner stage keep their member changes. */
    @Test public void committedStagesKeepTheirMemberChanges() throws Exception {
        App app = images();
        app.ok("openShelf", "{\"shelf\":{\"code\":\"S9\"}}");
        app.ok("addBlock", "{\"line\":{\"shelf\":\"S9\"},\"block\":{\"blockNo\":\"91\",\"pos\":1,\"amount\":5}}");
        app.ok("addThenFail", "{\"line\":{\"shelf\":\"S9\"},\"block\":{\"blockNo\":\"92\",\"pos\":2,\"amount\":6},\"ticket\":{\"code\":\"T91\",\"qty\":1}}");
        app.ok("bumpThenFail", "{\"line\":{\"shelf\":\"S9\",\"no\":\"91\"},\"ticket\":{\"code\":\"T92\",\"qty\":1}}");
        assertEquals(105, app.number("select AMOUNT from SPP_BLOCK where BLOCKNO = '91'"));
        assertEquals(6, app.number("select AMOUNT from SPP_BLOCK where BLOCKNO = '92'"));
        assertEquals(2, app.number("select count(*) from SPP_SHELVES_BLOCKS where owner_key = 'S9'"));
        assertEquals(1, app.number("select REVS from SHELVES where CODE = 'S9'"));
    }

    /**
     * T8: a staged block holding a shared LOCAL transaction on the member store's data source. The calculation stage
     * names the owner update, so it joins the shared transaction (no commit of its own, no images): when a later
     * stage fails, the shared rollback leaves no member; when none fails, the member is stored. Community generates
     * no LOCAL / XA stage next to other modes (a LOCAL block with quantum calls is one LocalTx; XA needs the Enterprise
     * coordinator), so the block is driven here in the emitted shape with the generated services.
     */
    @Test public void aCalculationStageJoinsTheSharedLocalTransaction() throws Exception {
        App app = images();
        String scenario = app.source("SimpleAddThenFail");
        assertTrue(scenario, scenario.contains("TransactionMode.AT, new Service[]{updateShelf}"));
        // The stage below is driven in the shape the generator emits for it: a LocalTx on the member data source.
        assertTrue(scenario, scenario.contains("LocalTx.begin($sppMembers"));
        app.ok("openShelf", "{\"shelf\":{\"code\":\"S8\"}}");
        app.ok("openTicket", "{\"ticket\":{\"code\":\"T81\",\"qty\":1}}");
        Throwable failure = app.mixed("S8", "{\"blockNo\":\"81\",\"pos\":1,\"amount\":5}", "{\"code\":\"T81\",\"qty\":2}");
        assertCleanRollback(failure, "PERSISTENCE_ALREADY_EXISTS");
        assertEquals(0, app.number("select count(*) from SPP_BLOCK where BLOCKNO = '81'"));
        assertEquals(0, app.number("select count(*) from SPP_SHELVES_BLOCKS where owner_key = 'S8'"));
        assertNull(app.mixed("S8", "{\"blockNo\":\"82\",\"pos\":2,\"amount\":5}", "{\"code\":\"T82\",\"qty\":1}"));
        assertEquals(1, app.number("select count(*) from SPP_BLOCK where BLOCKNO = '82'"));
        assertEquals(1, app.number("select count(*) from SPP_SHELVES_BLOCKS where owner_key = 'S8'"));
    }

    /**
     * T6: a member with a quantum fact written back in a SAGA stage; a later stage fails. Its rows cannot be put back
     * on their own: COMMITTED_STAGE_COMPENSATION_REQUIRED, outcome UNKNOWN, and nothing is restored, the hold included.
     */
    @Test public void aMemberWithAQuantumFactIsNotRestoredOnItsOwn() throws Exception {
        App app = quantum();
        app.ok("seed", "{\"account\":{\"code\":\"A1\"},\"request\":{\"code\":\"A1\"}}");
        app.ok("openHold", "{\"request\":{\"code\":\"A1\",\"eventNo\":\"E1\",\"note\":1}}");
        app.ok("openTicket", "{\"ticket\":{\"code\":\"T61\",\"qty\":1}}");
        Throwable failure = app.call("noteThenFail", "{\"request\":{\"code\":\"A1\",\"eventNo\":\"E1\",\"note\":9},\"ticket\":{\"code\":\"T61\",\"qty\":2}}");
        assertNotNull(failure);
        assertTrue(chain(failure), chain(failure).contains("PERSISTENCE_ALREADY_EXISTS"));
        assertTrue(suppressed(failure), suppressed(failure).contains("COMMITTED_STAGE_COMPENSATION_REQUIRED: Hold:"));
        assertSame(TransactionOutcomes.Outcome.UNKNOWN, outcome(failure));
        assertEquals("the hold stays as the stage wrote it", 9, app.number("select NOTE from SPP_HOLD"));

        // A hold added by a calculation stage (its quantum position opened at zero) is not removed on its own either.
        Throwable added = app.call("holdThenFail", "{\"request\":{\"code\":\"A1\",\"eventNo\":\"E2\",\"note\":2},\"ticket\":{\"code\":\"T61\",\"qty\":3}}");
        assertNotNull(added);
        assertTrue(suppressed(added), suppressed(added).contains("COMMITTED_STAGE_COMPENSATION_REQUIRED: Hold:"));
        assertSame(TransactionOutcomes.Outcome.UNKNOWN, outcome(added));
        assertEquals(2, app.number("select count(*) from SPP_HOLD"));
    }

    private static void assertCleanRollback(Throwable failure, String code) {
        assertNotNull("the block fails", failure);
        assertTrue(chain(failure), chain(failure).contains(code));
        assertEquals("no compensation failure: " + suppressed(failure), "", suppressed(failure));
        assertSame(chain(failure), TransactionOutcomes.Outcome.ROLLED_BACK, outcome(failure));
    }

    /** The outcome recorded on the failure or on one of its causes. */
    private static TransactionOutcomes.Outcome outcome(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            var outcome = TransactionOutcomes.outcome(cause);
            if (outcome != TransactionOutcomes.Outcome.UNREPORTED) return outcome;
        }
        return TransactionOutcomes.Outcome.UNREPORTED;
    }

    private static String chain(Throwable failure) {
        StringBuilder text = new StringBuilder();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) text.append(cause).append(" | ");
        return text.toString();
    }

    private static String suppressed(Throwable failure) {
        StringBuilder text = new StringBuilder();
        for (Throwable cause = failure; cause != null; cause = cause.getCause())
            for (Throwable other : cause.getSuppressed()) text.append(other.getMessage()).append(" | ");
        return text.toString();
    }

    /** The generated native project of one fixture, compiled and booted on a private H2 database, called from Java. */
    static final class App implements AutoCloseable {
        private final Path output;
        private final String domain;
        private final URLClassLoader loader;
        private final DataSource dataSource;
        private final GeneratedApp runtime;
        private final ObjectMapper mapper = new ObjectMapper();

        private App(Path output, String domain, URLClassLoader loader, DataSource dataSource, GeneratedApp runtime) {
            this.output = output; this.domain = domain; this.loader = loader; this.dataSource = dataSource; this.runtime = runtime;
        }

        static App boot(TemporaryFolder temporary, String fixture, String domain) throws Exception {
            Path source = Path.of("src", "test", "resources", fixture).toAbsolutePath();
            Path input = temporary.newFolder().toPath();
            String url = "jdbc:h2:mem:" + fixture.replace('-', '_') + "_" + UUID.randomUUID().toString().replace('-', '_')
                    + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=30000";
            try (var files = Files.list(source)) {
                for (Path file : files.toList())
                    Files.writeString(input.resolve(file.getFileName()), Files.readString(file)
                            .replaceAll("jdbc:h2:mem:[A-Za-z0-9_]+;DB_CLOSE_DELAY=-1", java.util.regex.Matcher.quoteReplacement(url)));
            }
            Path output = temporary.newFolder().toPath().resolve("generated");
            Main.run(new String[]{"generate", "--source", input.toString(), "--output", output.toString(), "--environment", "develop"});
            Path classes = temporary.newFolder().toPath();
            var arguments = new ArrayList<>(List.of("-classpath", System.getProperty("java.class.path"), "-d", classes.toString()));
            try (var files = Files.walk(output.resolve("src/main/java"))) {
                files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
            }
            var diagnostics = new ByteArrayOutputStream();
            assertEquals(diagnostics.toString(), 0, ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics, arguments.toArray(String[]::new)));
            var loader = new URLClassLoader(new URL[]{classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()},
                    MemberWriteBackSagaTest.class.getClassLoader());
            var previous = Thread.currentThread().getContextClassLoader();
            Thread.currentThread().setContextClassLoader(loader);
            try {
                var dataSource = new DriverManagerJdbcDataSource("org.h2.Driver", url, null, null);
                // One data source for every JDBC resource of the application, as spptest runs it: the repository and the
                // JDBC quantum journal store the member rows use are the same object.
                var runtime = new GeneratedApp(com.servpp.service.runtime.LocalResources.forLocalTests(dataSource, new ObjectMapper()))
                        .installOnlyApplication();
                return new App(output, domain, loader, dataSource, runtime);
            } finally { Thread.currentThread().setContextClassLoader(previous); }
        }

        String source(String service) throws Exception {
            return Files.readString(output.resolve("src/main/java/com/servpp/generated/" + domain + "/service/" + service + ".java"));
        }

        private Object request(String scenario, String json) throws Exception {
            String type = "com.servpp.generated." + domain + ".model." + Character.toUpperCase(scenario.charAt(0)) + scenario.substring(1) + "Request";
            Object request = mapper.readValue(json, loader.loadClass(type));
            // As a request with every participant: one the JSON leaves out is an empty object.
            for (var setter : request.getClass().getMethods()) {
                if (!setter.getName().startsWith("set") || setter.getParameterCount() != 1) continue;
                Class<?> participant = setter.getParameterTypes()[0];
                if (!participant.getName().startsWith("com.servpp.generated." + domain + ".model.")) continue;
                var getter = request.getClass().getMethod("get" + setter.getName().substring(3));
                if (getter.invoke(request) == null) setter.invoke(request, participant.getConstructor().newInstance());
            }
            return request;
        }

        /** Runs {@code scenario} with the JSON request; returns its failure, or null when it was accepted. */
        Throwable call(String scenario, String json) throws Exception {
            Object request = request(scenario, json);
            var previous = Thread.currentThread().getContextClassLoader();
            Thread.currentThread().setContextClassLoader(loader);
            try { runtime.execute(domain + "." + scenario, request); return null; }
            catch (RuntimeException failure) { return failure; }
            finally { Thread.currentThread().setContextClassLoader(previous); }
        }

        void ok(String scenario, String json) throws Exception {
            Throwable failure = call(scenario, json);
            assertNull(scenario + ": " + chain(failure), failure);
        }

        /** Runs {@code scenario} on another thread (a test gate holds it at a service entry). */
        Running start(String scenario, String json) {
            var result = new AtomicReference<Throwable>();
            var thread = new Thread(() -> {
                try { result.set(call(scenario, json)); } catch (Exception failure) { result.set(failure); }
            });
            thread.start();
            return new Running(thread, result);
        }

        record Running(Thread thread, AtomicReference<Throwable> result) {
            Throwable join() throws InterruptedException {
                thread.join(120_000);
                assertFalse("the scenario finished", thread.isAlive());
                return result.get();
            }
        }

        long number(String sql) throws Exception {
            try (var connection = dataSource.getConnection(); var rows = connection.createStatement().executeQuery(sql)) {
                assertTrue(sql, rows.next());
                long value = rows.getLong(1);
                assertFalse(sql + ": one row", rows.next());
                return value;
            }
        }

        /** All columns, including the owner's spp_version and the link ordinals. */
        List<List<String>> scopedRows() throws Exception {
            return List.of(rows("select * from SHELVES"), rows("select * from SPP_BLOCK"),
                    rows("select * from SPP_SHELVES_BLOCKS"));
        }

        /** Every row of {@code sql}, columns joined, in key order of the query. */
        List<String> rows(String sql) throws Exception {
            List<String> result = new ArrayList<>();
            try (var connection = dataSource.getConnection(); var rows = connection.createStatement().executeQuery(sql + (sql.contains("order by") ? "" : " order by 1, 2"))) {
                int columns = rows.getMetaData().getColumnCount();
                while (rows.next()) {
                    StringBuilder row = new StringBuilder();
                    for (int i = 1; i <= columns; i++) row.append(i > 1 ? "|" : "").append(rows.getString(i));
                    result.add(row.toString());
                }
            }
            return result;
        }

        void execute(String sql) throws Exception {
            try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
                connection.setAutoCommit(true);
                assertEquals(sql, 1, statement.executeUpdate(sql));
            }
        }

        /**
         * The staged block of T8 in the emitted shape: the calculation stage {@code putBlock} (AT, naming updateShelf,
         * on the member store's boundary), then LOCAL stages updateShelf and addTicket sharing one LocalTx.
         */
        Throwable mixed(String shelfCode, String blockJson, String ticketJson) throws Exception {
            var services = runtime.application().services();
            Service find = services.get(domain + ".findShelf"), putBlock = services.get(domain + ".putBlock"),
                    updateShelf = services.get(domain + ".updateShelf"), addTicket = services.get(domain + ".addTicket");
            Object shelf = model("Shelf", "{\"code\":\"" + shelfCode + "\"}"), block = model("Block", blockJson), ticket = model("Ticket", ticketJson);
            var previous = Thread.currentThread().getContextClassLoader();
            Thread.currentThread().setContextClassLoader(loader);
            try {
                AtomicReference<Throwable> failure = new AtomicReference<>();
                com.servpp.service.repository.ReadIdentityCache.execute(() -> GeneratedServiceEntry.inTestScenario(() -> {
                    invoke(find, "findShelf", shelf);
                    try {
                        LocalBlocks.staged(TransactionPropagation.REQUIRED, new Object[]{shelf, block, ticket},
                                new LocalBlocks.Stage(TransactionMode.AT, new Service[]{updateShelf}, () -> memberStage(putBlock, shelf, block)),
                                new LocalBlocks.Stage(TransactionMode.LOCAL, new Service[]{updateShelf}, () -> updateStage(updateShelf, shelf)),
                                new LocalBlocks.Stage(TransactionMode.LOCAL, new Service[]{addTicket}, () -> updateStage(addTicket, ticket)));
                    } catch (RuntimeException expected) { failure.set(expected); }
                    return null;
                }));
                return failure.get();
            } finally { Thread.currentThread().setContextClassLoader(previous); }
        }

        /** Keep the original participant through compensation and the next generated update. */
        void retryShelf(boolean concurrentWriter) throws Exception {
            var services = runtime.application().services();
            Service find = services.get(domain + ".findShelf"), update = services.get(domain + ".updateShelf");
            Object shelf = model("Shelf", "{\"code\":\"K1\"}");
            Service vendor = new TicketUpdate();
            var previous = Thread.currentThread().getContextClassLoader();
            Thread.currentThread().setContextClassLoader(loader);
            try {
                com.servpp.service.repository.ReadIdentityCache.execute(() -> GeneratedServiceEntry.inTestScenario(() -> {
                    try {
                        checkRetry(shelf, find, update, vendor, concurrentWriter);
                    } catch (Exception failure) { throw new IllegalStateException(failure); }
                    return null;
                }));
            } finally { Thread.currentThread().setContextClassLoader(previous); }
        }

        private void checkRetry(Object shelf, Service find, Service update, Service vendor, boolean concurrentWriter) throws Exception {
            invoke(find, "findShelf", shelf);
            var before = scopedRows();
            assertEquals(List.of("K1|0|2"), rows("select CODE, REVS, spp_version from SHELVES"));
            Runnable write = () -> updateStage(update, shelf);
            var failure = assertThrows(IllegalStateException.class, () -> LocalBlocks.staged(
                    TransactionPropagation.REQUIRED, new Object[]{shelf},
                    new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{update}, write),
                    new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{vendor}, () -> vendor.execute()),
                    new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{update}, () -> {
                        throw new IllegalStateException("LATER");
                    })));
            assertCleanRollback(failure, "LATER");
            assertEquals(before, scopedRows());
            assertEquals(List.of("TK|2|1"), rows("select CODE, QTY, spp_version from TICKETS"));
            shelf.getClass().getMethod("setRevs", Long.class).invoke(shelf, 1L);
            if (concurrentWriter) {
                execute("update SHELVES set REVS = 50, spp_version = spp_version + 1 where CODE = 'K1'");
                var stale = assertThrows(RuntimeException.class, () -> LocalBlocks.staged(
                        TransactionPropagation.REQUIRED, new Object[]{shelf},
                        new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{update}, write)));
                assertTrue(chain(stale), chain(stale).contains("PERSISTENCE_VERSION_CONFLICT"));
                assertEquals(List.of("K1|50|3"), rows("select CODE, REVS, spp_version from SHELVES"));
            } else {
                LocalBlocks.staged(TransactionPropagation.REQUIRED, new Object[]{shelf},
                        new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{update}, write));
                assertEquals(List.of("K1|1|3"), rows("select CODE, REVS, spp_version from SHELVES"));
            }
        }

        private final class TicketUpdate implements Service, com.servpp.service.runtime.ScopeMetadataProvider {
            public String getName() { return "submitVendor"; }
            public boolean isLocalScope() { return false; }
            public String getInputHeaderName() { return null; }
            public String getOutputHeaderName() { return null; }
            public boolean isIrreversibleExternal() { return true; }
            public Object execute(Object... arguments) {
                try {
                    App.this.execute("update TICKETS set QTY = 2, spp_version = spp_version + 1 where CODE = 'TK'");
                    return null;
                } catch (Exception failure) { throw new IllegalStateException(failure); }
            }
        }

        private Object model(String type, String json) throws Exception {
            return mapper.readValue(json, loader.loadClass("com.servpp.generated." + domain + ".model." + type));
        }

        /** As the generator emits a member calculation stage. */
        private static void memberStage(Service calculation, Object shelf, Object block) {
            try (LocalTx tx = com.servpp.service.ngr.QuantumStores.current().getQuantumJournalStore()
                    instanceof com.servpp.service.transaction.JdbcQuantumJournalStore store ? LocalTx.begin(store.getDataSource()) : LocalTx.detached()) {
                try {
                    com.servpp.service.ngr.SagaStageImages.beforeCalculation(tx, com.servpp.service.ngr.ArgumentRestore.capture(shelf, block));
                    invoke(calculation, "putBlock", shelf, block);
                    tx.commit();
                } catch (RuntimeException failure) { tx.fail(failure); throw failure; }
            } catch (java.sql.SQLException sql) { throw new IllegalStateException(sql); }
        }

        /** As the generator emits an update stage: a LocalTx on its repository, its {@code $body}, commit. */
        private static void updateStage(Service update, Object argument) {
            try (LocalTx tx = LocalTx.forService(update)) {
                try {
                    invoke(update, "$body", tx, argument);
                    tx.commit();
                } catch (RuntimeException failure) { tx.fail(failure); throw failure; }
            } catch (java.sql.SQLException sql) { throw new IllegalStateException(sql); }
        }

        private static void invoke(Service service, String name, Object... arguments) {
            for (var method : service.getClass().getMethods()) {
                if (!method.getName().equals(name) || method.getParameterCount() != arguments.length) continue;
                try { method.invoke(service, arguments); return; }
                catch (java.lang.reflect.InvocationTargetException failure) {
                    if (failure.getCause() instanceof RuntimeException runtime) throw runtime;
                    throw new IllegalStateException(failure.getCause());
                } catch (IllegalAccessException | IllegalArgumentException mismatch) {
                    // another overload
                }
            }
            throw new IllegalStateException("no " + name + " on " + service.getClass().getName());
        }

        @Override public void close() throws Exception { loader.close(); }
    }
}
