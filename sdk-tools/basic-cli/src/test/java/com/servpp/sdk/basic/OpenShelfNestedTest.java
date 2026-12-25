package com.servpp.sdk.basic;

import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;

/**
 * The open-shelf rule condition 4: a member that itself holds a stored collection (two levels). The built-in insert stores what +=
 * stores. Native and Spring; ts-nest refuses a member row with a stored collection of its own at build time.
 */
public class OpenShelfNestedTest {
    static final int CASES = 2;

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture() { return Path.of("src", "test", "resources", "openshelf-nested").toAbsolutePath(); }

    @Test public void onNative() throws Throwable {
        assertEquals(CASES, FailRestoreNativeTest.runNativeSuite(temporary, fixture(), fixture().resolve("racks.spptest")));
    }

    @Test public void onSpring() throws Exception {
        Path out = temporary.newFolder().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture().toString(),
                "--tests", fixture().toString(), "--environment", "develop", "--out", out.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(out);
    }
}
