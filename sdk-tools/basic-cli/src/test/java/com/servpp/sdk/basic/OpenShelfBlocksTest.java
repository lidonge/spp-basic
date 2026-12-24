package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

/**
 * openshelf-blocks (side finding, A-1224): the members a request supplies inside the owner are stored by the built-in insert
 * (and by an explicit persist insert / insertIfAbsent), in the owner's transaction, through the path of +=. Shared suites
 * (native, spring-mybatis, ts-nest): resources/openshelf-blocks, openshelf-after (the owner's own later steps), openshelf-snapshot (member table with APP
 * concurrency: snapshot), openshelf-persist (explicit persist rules).
 */
public class OpenShelfBlocksTest {
    /** Fixture name and the number of cases of its racks.spptest. */
    static final String[][] SUITES = {{"openshelf-blocks", "6"}, {"openshelf-after", "3"}, {"openshelf-snapshot", "4"}, {"openshelf-persist", "3"}, {"openshelf-composite", "1"}};

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture(String name) { return Path.of("src", "test", "resources", name).toAbsolutePath(); }

    /** Every suite runs; a failing one is reported with the others (a fixed order would hide what follows the first failure). */
    private interface Suite { void run(String name, int cases) throws Throwable; }

    private void all(Suite suite) {
        var failures = new StringBuilder();
        for (var entry : SUITES) {
            try { suite.run(entry[0], Integer.parseInt(entry[1])); }
            catch (Throwable failure) { failures.append("== ").append(entry[0]).append("\n").append(failure.getMessage()).append("\n"); }
        }
        if (failures.length() > 0) fail(failures.toString());
    }

    /** A folder of its own for each suite: the generated spptest class is named after racks.spptest. */
    private TemporaryFolder own() throws java.io.IOException {
        var folder = new TemporaryFolder(temporary.newFolder());
        folder.create();
        return folder;
    }

    @Test public void onNative() {
        all((name, cases) -> {
            var fixture = fixture(name);
            assertEquals(name, cases, FailRestoreNativeTest.runNativeSuite(own(), fixture, fixture.resolve("racks.spptest")));
        });
    }

    /**
     * The key rules of +=, through the owner insert. Native only: on the Spring and TS targets the control (a plain +=) itself
     * differs from native today (a duplicate order key is a 500 on TS and an error on Spring; a key of another owner is
     * accepted), so the insert, which shares the += path there, cannot be pinned to the native codes. Pre-existing, not changed here.
     */
    @Test public void keyRulesOnNative() throws Throwable {
        var fixture = fixture("openshelf-keys");
        assertEquals(4, FailRestoreNativeTest.runNativeSuite(own(), fixture, fixture.resolve("racks.spptest")));
    }

    /**
     * Pin: a host with a composite primary key cannot have a member table, so a += on its stored collection is refused at
     * compile time on every target. This is what makes the single-key condition of the Spring member insert redundant.
     */
    @Test public void aPlusEqualsOnACompositeKeyHostIsACompileErrorOnEveryTarget() throws Exception {
        var fixture = fixture("openshelf-composite-add");
        for (var target : new String[]{"native", "spring-mybatis", "ts-nest"}) {
            var output = temporary.newFolder().toPath().resolve("out");
            var command = new java.util.ArrayList<>(java.util.List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                    System.getProperty("java.class.path"), "com.servpp.sdk.basic.Main"));
            if (target.equals("native")) command.addAll(java.util.List.of("generate", "--source", fixture.toString(), "--output", output.toString()));
            else command.addAll(java.util.List.of("build", "--target", target, "--source", fixture.toString(), "--out", output.toString()));
            command.addAll(java.util.List.of("--environment", "develop"));
            var process = new ProcessBuilder(command).redirectErrorStream(true).start();
            String message = new String(process.getInputStream().readAllBytes());
            org.junit.Assert.assertTrue(target + ": " + message, process.waitFor() != 0);
            org.junit.Assert.assertTrue(target + ": " + message, message.contains("Stored collection Shelf.blocks needs a single owner and member key"));
        }
    }

    @Test public void onSpring() {
        all((name, cases) -> {
            var fixture = fixture(name);
            Path out = temporary.newFolder().toPath().resolve("spring");
            Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture.toString(),
                    "--tests", fixture.toString(), "--environment", "develop", "--out", out.toString()});
            if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(out);
        });
    }

    @Test public void onTs() {
        all((name, cases) -> {
            var source = temporary.newFolder(name).toPath();
            try (var files = Files.list(fixture(name))) {
                for (var file : (Iterable<Path>) files::iterator) Files.copy(file, source.resolve(file.getFileName()));
            }
            var output = temporary.getRoot().toPath().resolve(name + "-ts");
            Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                    "--out", output.toString(), "--environment", "develop"});
            String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
            if (url != null) FailRestoreTsTargetTest.run(output, url, name, cases);
        });
    }
}
