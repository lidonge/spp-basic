package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.technical.TechnicalInvocation;
import com.servpp.service.technical.TechnicalService;
import com.servpp.service.test.SppTestApp;
import java.io.ByteArrayOutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class GeneratedInsertRaceTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    public static final class PauseAfterRead implements TechnicalService {
        private static final ThreadLocal<PauseAfterRead> PAUSE = new ThreadLocal<>();
        private final CountDownLatch read = new CountDownLatch(1);
        private final CountDownLatch committed = new CountDownLatch(1);
        private int reads;
        private int settingReads;

        @Override public boolean critical() { return true; }

        @Override public void handle(TechnicalInvocation invocation) {
            var pause = PAUSE.get();
            if (pause == null) return;
            if (invocation.serviceName().endsWith(".readSetting")) {
                pause.settingReads++;
            } else if (++pause.reads == 1) {
                pause.read.countDown();
                await(pause.committed);
            }
        }

        private static void await(CountDownLatch latch) {
            try {
                assertTrue("Timed out waiting for the competing request", latch.await(15, TimeUnit.SECONDS));
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new AssertionError(failure);
            }
        }
    }

    @Test public void retriesWhenAnotherRequestInsertsTheMissingRow() throws Exception {
        var source = temporary.newFolder("source").toPath();
        Files.writeString(source.resolve("tally.spp"), """
                domain tally;
                Entity Counter short counter, counters { String code; String label; long qty; business("Edit count") long version; }
                Entity Entry { String code; }
                Entity Setting { String code; }
                Contract Change { long amount; }
                atomic query readCounters(Counter[]);
                atomic query readSetting(Setting);
                atomic calculate increment(Counter[], Change) { for (Counter c : counters) { c.qty += change.amount; } }
                atomic update ensureCounters(Counter[]);
                atomic update saveCounters(Counter[]);
                Scenario add(Counter[], Entry, Change, Setting) {
                    readSetting;
                    readCounters;
                    increment;
                    transaction { insertEntry; ensureCounters; saveCounters; }
                }
                Scenario amend(Counter[], Change) { increment; transaction { saveCounters; } }
                """);
        Files.writeString(source.resolve("tally.app"), """
                domain tally;
                @optimisticRetry(retries="1") { }
                application tallyApp { environment testing { deploy tally; transactions { mode: LOCAL; resource: tallyResource; } } }
                tables entities {
                    table COUNTERS(Counter) { primarykey(Counter.code); unique index byLabel(Counter.label); }
                    table ENTRIES(Entry) { primarykey(Entry.code); }
                    table SETTINGS(Setting) { primarykey(Setting.code); }
                }
                transactions { default at resource tallyResource; }
                technical services { pause; }
                intercept readCounters { after: pause; }
                intercept readSetting { after: pause; }
                scope { local {
                    optional repository counters where (code == counters.code) using records readCounters;
                    optional repository setting where (code == setting.code) using records readSetting;
                    persist counters insertIfAbsent keys (code) ensureCounters;
                    persist counters update keys (code) compareVersion(counters.version) advanceVersion saveCounters;
                } }
                """);
        Files.writeString(source.resolve("tally.phy"), """
                domain tally;
                phy { environment testing {
                    technical service pause { implementation: "%s"; }
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "jdbc:h2:mem:tally;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver"; config table = "records"; }
                    backend tallyDb { adapter localJdbc; at tallyResource; repository records;
                        config datasourceUrl = "jdbc:h2:mem:tally;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver"; }
                } }
                """.formatted(PauseAfterRead.class.getCanonicalName()));
        var generated = temporary.getRoot().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", generated.toString(), "--environment", "testing"});
        var classes = temporary.newFolder().toPath();
        var javac = new ArrayList<>(List.of("-d", classes.toString()));
        try (var files = Files.walk(generated.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(javac::add);
        }
        var diagnostics = new ByteArrayOutputStream();
        assertEquals(diagnostics.toString(), 0, ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics,
                javac.toArray(String[]::new)));

        var previous = Thread.currentThread().getContextClassLoader();
        try (var loader = new URLClassLoader(new URL[]{classes.toUri().toURL(), generated.resolve("src/main/resources").toUri().toURL()},
                getClass().getClassLoader())) {
            Thread.currentThread().setContextClassLoader(loader);
            try (var app = SppTestApp.start("tally", "tallyApp", null)) {
                var mapper = new ObjectMapper();
                var add = loader.loadClass("com.servpp.generated.tally.model.AddRequest");
                var counters = List.of(Map.of("code", "shared", "label", "one"));
                var change = Map.of("amount", 1);
                var setting = Map.of("code", "trigger");
                var first = mapper.convertValue(Map.of("counters", counters, "change", change, "setting", setting,
                        "entry", Map.of("code", "first")), add);
                var second = mapper.convertValue(Map.of("counters", counters, "change", change, "setting", setting,
                        "entry", Map.of("code", "second")), add);
                try (var connection = DriverManager.getConnection(app.jdbcUrl); var sql = connection.createStatement()) {
                    sql.executeUpdate("INSERT INTO SETTINGS (CODE) VALUES ('trigger')");
                }
                var pause = new PauseAfterRead();
                try (var workers = Executors.newFixedThreadPool(2)) {
                    var waiting = workers.submit(() -> {
                        PauseAfterRead.PAUSE.set(pause);
                        try { execute(app, "add", first, "first"); }
                        finally { PauseAfterRead.PAUSE.remove(); }
                    });
                    try {
                        PauseAfterRead.await(pause.read);
                        workers.submit(() -> execute(app, "add", second, "second")).get(20, TimeUnit.SECONDS);
                    } finally {
                        pause.committed.countDown();
                    }
                    waiting.get(20, TimeUnit.SECONDS);
                }
                assertEquals("The caller that observed the miss must reread after rollback", 2, pause.reads);
                assertEquals("Only the raced Counter read may notify its after hook again", 1, pause.settingReads);

                var unrelated = new PauseAfterRead();
                unrelated.committed.countDown();
                PauseAfterRead.PAUSE.set(unrelated);
                try {
                    var repeat = mapper.convertValue(Map.of("counters", counters, "change", change, "setting", setting,
                            "entry", Map.of("code", "second")), add);
                    var before = mapper.valueToTree(repeat);
                    var rejected = assertThrows(IllegalStateException.class, () -> execute(app, "add", repeat, "repeat"));
                    assertEquals("PERSISTENCE_ALREADY_EXISTS", rejected.getMessage());
                    assertEquals(before, mapper.valueToTree(repeat));
                } finally {
                    PauseAfterRead.PAUSE.remove();
                }
                assertEquals("A duplicate Entry must not replay the Counter read hook", 1, unrelated.reads);
                assertEquals(1, unrelated.settingReads);

                var amend = loader.loadClass("com.servpp.generated.tally.model.AmendRequest");
                var missing = assertThrows(IllegalStateException.class,
                        () -> execute(app, "amend", mapper.convertValue(Map.of("counters", counters, "change", change), amend), "amend"));
                assertEquals("PERSISTENCE_QUERY_SNAPSHOT_REQUIRED", missing.getMessage());
                var otherKey = List.of(Map.of("code", "different", "label", "one"));
                var third = mapper.convertValue(Map.of("counters", otherKey, "change", change, "setting", setting,
                        "entry", Map.of("code", "third")), add);
                var otherIndex = assertThrows(IllegalStateException.class, () -> execute(app, "add", third, "third"));
                assertEquals("PERSISTENCE_QUERY_SNAPSHOT_REQUIRED", otherIndex.getMessage());
                try (var connection = DriverManager.getConnection(app.jdbcUrl); var sql = connection.createStatement()) {
                    try (var row = sql.executeQuery("SELECT qty, version FROM COUNTERS WHERE code = 'shared'")) {
                        assertTrue(row.next());
                        assertEquals(2, row.getLong(1));
                        assertEquals(2, row.getLong(2));
                        assertFalse(row.next());
                    }
                    try (var rows = sql.executeQuery("SELECT code FROM ENTRIES ORDER BY code")) {
                        assertTrue(rows.next());
                        assertEquals("first", rows.getString(1));
                        assertTrue(rows.next());
                        assertEquals("second", rows.getString(1));
                        assertFalse(rows.next());
                    }
                }
            }
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
    }

    private static void execute(SppTestApp app, String scenario, Object request, String serial) {
        app.runtime.install();
        com.servpp.service.runtime.RemoteServiceIngress.execute(app.application.services().get("tally." + scenario),
                request, "fixture", serial);
    }
}
