package com.servpp.sdk.basic;

import java.net.ServerSocket;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/**
 * The generated {@code <App>Application.main} of a LOCAL-transaction application that uses repositories must wire the
 * local runtime itself (PHY datasource, install), exactly like the documented host wiring; it must not start unwired
 * services that answer PERSISTENCE_REPOSITORY_REQUIRED.
 */
public class GeneratedAppLocalMainTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void generatedMainServesAStorageScenarioOfALocalRepositoryApp() throws Exception {
        var source = temporary.newFolder("source").toPath();
        Files.writeString(source.resolve("tally.spp"), """
                domain tally;
                Entity Counter short counter, counters { String code; long qty; }
                atomic query readCounters(Counter[]);
                atomic update ensureCounters(Counter[]);
                readonly Scenario lookup(Counter[]) { readCounters; }
                Contract Opening { String note; }
                Scenario open(Counter[], Opening) { transaction { ensureCounters; } }
                """);
        Files.writeString(source.resolve("tally.app"), """
                domain tally;
                application tallyApp { environment testing { deploy tally; transactions { mode: LOCAL; resource: tallyResource; } } }
                tables entities {
                    table COUNTERS(Counter) { primarykey(Counter.code); }
                }
                transactions { default at resource tallyResource; }
                scope { local {
                    optional repository counters where (code == counters.code) using records readCounters;
                    persist counters insertIfAbsent keys (code) ensureCounters;
                } }
                web { expose lookup; }
                """);
        Files.writeString(source.resolve("tally.phy"), """
                domain tally;
                phy { environment testing {
                    repository records { adapter jdbcObjectRepository; config default = true; config appDdlTables = true;
                        config datasourceUrl = "jdbc:h2:mem:localmain;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver"; config table = "records"; }
                    backend tallyDb { adapter localJdbc; at tallyResource; repository records;
                        config datasourceUrl = "jdbc:h2:mem:localmain;DB_CLOSE_DELAY=-1"; config driverClassName = "org.h2.Driver"; }
                } }
                """);
        var generated = temporary.getRoot().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", generated.toString(), "--environment", "testing"});
        var classes = temporary.newFolder().toPath();
        var javac = new ArrayList<>(List.of("-d", classes.toString()));
        try (var files = Files.walk(generated.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(javac::add);
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, javac.toArray(String[]::new)));

        int port;
        try (var probe = new ServerSocket(0)) { port = probe.getLocalPort(); }
        System.setProperty("spp.web.port", Integer.toString(port));
        try (var loader = new URLClassLoader(new URL[]{classes.toUri().toURL(), generated.resolve("src/main/resources").toUri().toURL()},
                getClass().getClassLoader())) {
            var previous = Thread.currentThread().getContextClassLoader();
            Thread.currentThread().setContextClassLoader(loader);
            try {
                // The process entry itself; its server and shutdown hook live until the test JVM exits.
                loader.loadClass("com.servpp.generated.TallyAppApplication").getMethod("main", String[].class).invoke(null, (Object) new String[0]);
                try (var connection = DriverManager.getConnection("jdbc:h2:mem:localmain;DB_CLOSE_DELAY=-1"); var sql = connection.createStatement()) {
                    sql.executeUpdate("INSERT INTO COUNTERS (CODE, QTY) VALUES ('a', 7)");
                }
                var reply = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/tally.lookup"))
                        .POST(HttpRequest.BodyPublishers.ofString("{\"counters\":[{\"code\":\"a\"}]}")).build(), HttpResponse.BodyHandlers.ofString());
                assertFalse(reply.body(), reply.body().contains("PERSISTENCE_REPOSITORY_REQUIRED"));
                assertEquals(reply.body(), 200, reply.statusCode());
                assertTrue(reply.body(), reply.body().contains("\"qty\":7"));
            } finally {
                Thread.currentThread().setContextClassLoader(previous);
                System.clearProperty("spp.web.port");
            }
        }
    }
}
