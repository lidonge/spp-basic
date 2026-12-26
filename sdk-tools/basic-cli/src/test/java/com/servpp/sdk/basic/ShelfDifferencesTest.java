package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;

/**
 * Differences between the targets that were found around members of a stored collection: duplicate order key and
 * cross-owner key on +=, .max of an empty collection or selection, and a built-in insert used alone in one scenario and
 * followed by the owner update in another. Native is the reference; each suite must give the same answers on the
 * Spring and TypeScript targets. Suites: resources/openshelf-keys (5 cases), shelf-empty-max (6), shelf-insert-kinds (2), shelf-insert-kinds-late (2).
 */
public class ShelfDifferencesTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture(String name) { return Path.of("src", "test", "resources", name).toAbsolutePath(); }

    private void native_(String name, int cases) throws Throwable {
        var fixture = fixture(name);
        assertEquals(name, cases, FailRestoreNativeTest.runNativeSuite(temporary, fixture, fixture.resolve("racks.spptest")));
    }

    private void spring(String name) throws Exception {
        var fixture = fixture(name);
        Path out = temporary.newFolder().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture.toString(),
                "--tests", fixture.toString(), "--environment", "develop", "--out", out.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(out);
    }

    private void ts(String name, int cases) throws Exception {
        var source = temporary.newFolder(name).toPath();
        try (var files = Files.list(fixture(name))) {
            for (var file : (Iterable<Path>) files::iterator) Files.copy(file, source.resolve(file.getFileName()));
        }
        var output = temporary.getRoot().toPath().resolve(name + "-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--out", output.toString(), "--environment", "develop"});
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url != null) FailRestoreTsTargetTest.run(output, url, name, cases);
    }

    @Test public void orderAndOwnerKeysOnNative() throws Throwable { native_("openshelf-keys", 5); }
    @Test public void orderAndOwnerKeysOnSpring() throws Exception { spring("openshelf-keys"); }
    @Test public void orderAndOwnerKeysOnTs() throws Exception { ts("openshelf-keys", 5); }

    @Test public void maxOfEmptyOnNative() throws Throwable { native_("shelf-empty-max", 6); }
    @Test public void maxOfEmptyOnSpring() throws Exception { spring("shelf-empty-max"); }
    @Test public void maxOfEmptyOnTs() throws Exception { ts("shelf-empty-max", 6); }

    @Test public void insertKindsOnNative() throws Throwable { native_("shelf-insert-kinds", 2); }
    @Test public void insertKindsOnSpring() throws Exception { spring("shelf-insert-kinds"); }
    @Test public void insertKindsOnTs() throws Exception { ts("shelf-insert-kinds", 2); }

    @Test public void insertKindsLateOnNative() throws Throwable { native_("shelf-insert-kinds-late", 2); }
    @Test public void insertKindsLateOnSpring() throws Exception { spring("shelf-insert-kinds-late"); }
}
