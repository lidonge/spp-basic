package com.servpp.sdk.basic;

import com.servpp.lang.test.SppTestCompiler;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;

/** Runtime check of set-literal membership and array chains a[cond].field.terminal on the native Java target. */
public class CollectionOperatorsNativeTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void namedRepliesSurviveAnInterveningRequest() throws Throwable {
        Path suite = temporary.newFile("named.spptest").toPath();
        Files.writeString(suite, """
                domain ops;
                application opsApp;
                test "keep the first reply" scenario classifyOrder {
                    request { order = { qty = 7 } } as original;
                    request { order = { qty = 9 } }
                    expect reply.order.qty == 9;
                    request { order = { qty = reply original.order.qty } }
                    expect reply.order.qty == 7;
                    expect reply original.order.qty == 7;
                }
                """);
        assertEquals(1, runNativeSuite(fixture(), suite));
    }
    @Test public void filteredRowsCanInitializeANestedLocal() throws Throwable {
        Path source = temporary.newFolder("shelf").toPath();
        Files.writeString(source.resolve("shelf.spp"), """
                domain shelf;
                Role Book { int rank; String title; }
                Role Bin { int slot; Book[] books; }
                Contract Shelf { Bin[] bins; String found; }
                atomic calculate selectBook(Shelf) {
                    Book chosen = shelf.bins[slot == 1].first.books[rank == 2].first;
                    if (chosen != null) { shelf.found = chosen.title; }
                }
                readonly Scenario search = selectBook;
                """);
        Files.writeString(source.resolve("shelf.app"), """
                domain shelf;
                application shelfApp { environment develop { deploy shelf; } }
                scope { local { selectBook; search; } }
                """);
        Path suite = Files.writeString(source.resolve("search.spptest"), """
                domain shelf;
                application shelfApp;
                test "nested selection" scenario search {
                    request { shelf = { bins = [{ slot = 1; books = [{rank = 2; title = "ABC"}] }] } }
                    expect accepted;
                    expect reply.shelf.found == "ABC";
                }
                """);
        assertEquals(1, runNativeSuite(source, suite));
    }


    private Path fixture() { return Path.of("src", "test", "resources", "collection-operators").toAbsolutePath(); }

    @Test public void nativeSetMembership() throws Throwable {
        assertEquals(2, runNativeSuite(fixture(), fixture().resolve("sets.spptest")));
    }

    @Test public void nativeArrayChains() throws Throwable {
        assertEquals(2, runNativeSuite(fixture(), fixture().resolve("chains.spptest")));
    }

    @Test public void numericPresenceAndFallbacksAtRequestAndListBoundaries() throws Throwable {
        Path source = temporary.newFolder("presence").toPath();
        Files.writeString(source.resolve("presence.spp"), """
                domain presence;
                Enum Reason { KNOWN, OTHER:"Other" }
                Enum Category { KNOWN, UNKNOWN:other }
                Role Line short line { int count; long? quota; decimal(12,2) total; decimal(12,2)? amount; }
                Entity Rate {
                    String symbol; int count; long? quota; decimal(12,2) total; decimal(12,2)? amount;
                    Reason reason; Category category;
                }
                Contract Probe {
                    int count; long? quota; decimal(12,2) total; decimal(12,2)? amount;
                    Reason reason; Category category;
                    boolean absent; boolean supplied; boolean fallback; boolean noReason;
                    int omitted; int zeroes;
                }
                atomic calculate inspect(Probe, Line[]) {
                    probe.absent = probe.quota == null && probe.amount == null;
                    probe.supplied = probe.quota != null && probe.amount != null;
                    probe.fallback = probe.category == Category.UNKNOWN;
                    probe.noReason = probe.reason == null;
                    lines += {};
                    lines += {quota: probe.quota, amount: probe.amount};
                    probe.omitted = lines[quota == null && amount == null].length;
                    probe.zeroes = lines[count != null && total != null && count == 0 && total == 0].length;
                }
                readonly Scenario observe = inspect;
                readonly Scenario lookup(Rate) { findRate(rate); }
                Scenario storeRate(Rate, Probe) { transaction { insertRate(rate); } }
                """);
        Files.writeString(source.resolve("presence.app"), """
                domain presence;
                application presenceApp { environment develop { deploy presence; transactions { mode: LOCAL; resource: records; } } }
                tables entities { table RATES(Rate) { primarykey(Rate.symbol); } }
                transactions { default at resource records; }
                scope { local { inspect; observe; lookup; storeRate; } }
                """);
        Files.writeString(source.resolve("presence.phy"), """
                domain presence;
                phy {
                    repository records {
                        adapter jdbcObjectRepository;
                        config default = true;
                        config appDdlTables = true;
                        config persistenceMode = LOCAL; config persistenceResource = records;
                        config datasourceUrl = "jdbc:h2:mem:presence;DB_CLOSE_DELAY=-1";
                        config driverClassName = "org.h2.Driver";
                    }
                    backend presenceDb {
                        adapter localJdbc; at records; repository records;
                        config datasourceUrl = "jdbc:h2:mem:presence;DB_CLOSE_DELAY=-1";
                        config driverClassName = "org.h2.Driver";
                    }
                }
                """);
        Path suite = source.resolve("presence.spptest");
        Files.writeString(suite, """
                domain presence;
                application presenceApp;
                test "Absent numeric fields and enum values" scenario observe {
                    request { probe = { reason = null; category = null }; lines = [] }
                    expect accepted;
                    expect reply.probe.count == 0;
                    expect reply.probe.total == 0;
                    expect reply.probe.amount == null;
                    expect reply.probe.quota == null;
                    expect reply.probe.absent == true;
                    expect reply.probe.supplied == false;
                    expect reply.probe.noReason == true;
                    expect reply.probe.fallback == true;
                    expect reply.probe.omitted == 2;
                    expect reply.probe.zeroes == 2;
                }
                test "Stored row keeps optional amounts absent" scenario lookup {
                    given Rate "EUR" { amount = null; quota = null; total = null; count = null; reason = null; category = "legacy" }
                    request { rate = { symbol = "EUR" } }
                    expect accepted;
                    expect reply.rate.amount == null;
                    expect reply.rate.quota == null;
                    expect reply.rate.count == 0;
                    expect reply.rate.total == 0;
                    expect reply.rate.reason == null;
                    expect reply.rate.category == "legacy";
                }
                test "Present zero and ordinary OTHER" scenario observe {
                    request { probe = { quota = 0; amount = 0; reason = "Other"; category = "unlisted" }; lines = [] }
                    expect accepted;
                    expect reply.probe.absent == false;
                    expect reply.probe.supplied == true;
                    expect reply.probe.noReason == false;
                    expect reply.probe.fallback == true;
                    expect reply.probe.category == "unlisted";
                    expect reply.probe.omitted == 1;
                    expect reply.probe.zeroes == 2;
                }
                """);
        assertEquals(3, runNativeSuite(source, suite));
        for (String target : List.of("spring-mybatis", "ts-nest")) {
            Path output = temporary.getRoot().toPath().resolve(target);
            Main.run(new String[]{"build", "--target", target, "--source", source.toString(),
                    "--out", output.toString(), "--tests", source.toString()});
            if (target.equals("spring-mybatis") && Boolean.getBoolean("spp.spring.verifyGeneratedProjects"))
                SpringTargetTest.verifyProject(output);
        }
    }

    private int runNativeSuite(java.nio.file.Path source, java.nio.file.Path suite) throws Throwable {
        var output = temporary.getRoot().toPath().resolve("generated");
        Main.run(new String[]{"generate", "--source", source.toString(), "--output", output.toString(),
                "--environment", "develop"});
        var generated = SppTestCompiler.compile(suite.getFileName().toString(), Files.readString(suite));
        var testJava = temporary.newFile(generated.className() + ".java").toPath();
        Files.writeString(testJava, generated.javaSource());

        var classes = temporary.newFolder().toPath();
        String classpath = System.getProperty("java.class.path");
        var arguments = new ArrayList<>(List.of("-classpath", classpath, "-d", classes.toString(), testJava.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        var diagnostics = new ByteArrayOutputStream();
        int compiled = ToolProvider.getSystemJavaCompiler()
                .run(null, diagnostics, diagnostics, arguments.toArray(String[]::new));
        assertEquals(diagnostics.toString(), 0, compiled);

        // The native runner loads generated catalogues from its own classloader.
        var urls = new ArrayList<>(List.of(classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()));
        for (String entry : classpath.split(File.pathSeparator)) urls.add(new File(entry).toURI().toURL());
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            thread.setContextClassLoader(loader);
            var testClass = loader.loadClass(SppTestCompiler.PACKAGE + "." + generated.className());
            var nativeTest = loader.loadClass("org.junit.jupiter.api.Test").asSubclass(java.lang.annotation.Annotation.class);
            var test = testClass.getConstructor().newInstance();
            int executed = 0;
            for (var method : testClass.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(nativeTest)) continue;
                method.setAccessible(true);
                try {
                    method.invoke(test);
                } catch (InvocationTargetException failure) {
                    throw failure.getCause();
                }
                executed++;
            }
            return executed;
        } finally {
            thread.setContextClassLoader(previous);
        }
    }
}
