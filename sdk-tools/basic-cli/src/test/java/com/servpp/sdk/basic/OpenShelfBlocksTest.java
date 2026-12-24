package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;

/**
 * openshelf-blocks (side finding): members a request supplies inside an owner passed to the built-in insert. Shared suite: resources/openshelf-blocks (native, spring-mybatis, ts-nest).
 */
public class OpenShelfBlocksTest {
    /** The cases of resources/openshelf-blocks/racks.spptest. */
    static final int CASES = 2;

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture() { return Path.of("src", "test", "resources", "openshelf-blocks").toAbsolutePath(); }

    @Test public void onNative() throws Throwable {
        assertEquals(CASES, FailRestoreNativeTest.runNativeSuite(temporary, fixture(), fixture().resolve("racks.spptest")));
    }

    @Test public void onSpring() throws Exception {
        Path out = temporary.newFolder().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture().toString(),
                "--tests", fixture().toString(), "--environment", "develop", "--out", out.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(out);
    }

    @Test public void onTs() throws Exception {
        var source = temporary.newFolder("openshelf-blocks").toPath();
        try (var files = Files.list(fixture())) {
            for (var file : (Iterable<Path>) files::iterator) Files.copy(file, source.resolve(file.getFileName()));
        }
        var output = temporary.getRoot().toPath().resolve("openshelf-blocks-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--out", output.toString(), "--environment", "develop"});
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url != null) FailRestoreTsTargetTest.run(output, url, "openshelf-blocks", CASES);
    }
}
