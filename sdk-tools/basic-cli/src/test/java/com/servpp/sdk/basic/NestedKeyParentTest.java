package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

/**
 * A find by a role whose key is a nested path (Shelf.rack.site): the parent types of the path need not be participants of
 * the scenario, so the native target writes them in full. Shared suites on native, spring-mybatis and ts-nest:
 * resources/nested-key-parent (one level) and, as a control, openshelf-composite. The two-level shape
 * (resources/nested-key-parent-deep, a nested key through a stored Entity field of another Entity) runs on native only: the
 * spring-mybatis and ts-nest targets refuse a stored participant field at that depth before any code is written.
 */
public class NestedKeyParentTest {
    /** Fixture name and the number of cases of its racks.spptest. */
    static final String[][] SUITES = {{"nested-key-parent", "1"}, {"openshelf-composite", "1"}};
    static final String[][] NATIVE_SUITES = {{"nested-key-parent", "1"}, {"nested-key-parent-deep", "1"}, {"openshelf-composite", "1"}};

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture(String name) { return Path.of("src", "test", "resources", name).toAbsolutePath(); }

    private interface Suite { void run(String name, int cases) throws Throwable; }

    /** Every suite runs; a failing one is reported with the others. */
    private void all(Suite suite) { all(SUITES, suite); }

    private void all(String[][] suites, Suite suite) {
        var failures = new StringBuilder();
        for (var entry : suites) {
            try { suite.run(entry[0], Integer.parseInt(entry[1])); }
            catch (Throwable failure) { failures.append("== ").append(entry[0]).append("\n").append(failure.getMessage()).append("\n"); }
        }
        if (failures.length() > 0) fail(failures.toString());
    }

    private TemporaryFolder own() throws java.io.IOException {
        var folder = new TemporaryFolder(temporary.newFolder());
        folder.create();
        return folder;
    }

    @Test public void onNative() {
        all(NATIVE_SUITES, (name, cases) -> {
            var fixture = fixture(name);
            assertEquals(name, cases, FailRestoreNativeTest.runNativeSuite(own(), fixture, fixture.resolve("racks.spptest")));
        });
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
