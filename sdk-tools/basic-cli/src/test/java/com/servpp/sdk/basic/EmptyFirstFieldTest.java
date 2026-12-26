package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;

/**
 * empty-first-field (side finding): a field read after a filtered .first that matched nothing. Shared suite: resources/empty-first-field (native, spring-mybatis, ts-nest).
 */
public class EmptyFirstFieldTest {
    /** The cases of resources/empty-first-field/racks.spptest. */
    static final int CASES = 41;

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture() { return Path.of("src", "test", "resources", "empty-first-field").toAbsolutePath(); }

    @Test public void onNative() throws Throwable {
        assertEquals(CASES, FailRestoreNativeTest.runNativeSuite(temporary, fixture(), fixture().resolve("racks.spptest")));
    }

    @Test public void decimalLocalOnNative() throws Throwable {
        Path local = fixture().resolveSibling("decimal-local");
        assertEquals(2, FailRestoreNativeTest.runNativeSuite(temporary, local, local.resolve("racks.spptest")));
    }

    @Test public void onSpring() throws Exception { runSpring(fixture()); }

    @Test public void decimalLocalOnSpring() throws Exception { runSpring(fixture().resolveSibling("decimal-local")); }

    private void runSpring(Path fixture) throws Exception {
        Path out = temporary.newFolder().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture.toString(),
                "--tests", fixture.toString(), "--environment", "develop", "--out", out.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(out);
    }

    @Test public void onTs() throws Exception {
        runTs(fixture(), CASES);
    }

    @Test public void optionalIntegersFromDecimalLocalOnTs() throws Exception {
        runTs(fixture().resolveSibling("decimal-local"), 2);
    }

    private void runTs(Path fixture, int cases) throws Exception {
        String name = fixture.getFileName().toString();
        var source = temporary.newFolder(name).toPath();
        try (var files = Files.list(fixture)) {
            for (var file : (Iterable<Path>) files::iterator) Files.copy(file, source.resolve(file.getFileName()));
        }
        var output = temporary.getRoot().toPath().resolve(name + "-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--out", output.toString(), "--environment", "develop"});
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url != null) FailRestoreTsTargetTest.run(output, url, name, cases);
    }
}
