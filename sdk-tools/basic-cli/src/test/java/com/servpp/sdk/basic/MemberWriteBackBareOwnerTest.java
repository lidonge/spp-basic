package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;

/**
 * Defect member-writeback (L-1223-member-writeback), T11/S13: the update of an owner without ordinary facts (key and a
 * stored member collection only). Native accepts it, so spring-mybatis and ts-nest accept the same S++ (owner 12-19);
 * the update writes back the changed members only. Suite resources/member-update-bare.
 */
public class MemberWriteBackBareOwnerTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture() { return Path.of("src", "test", "resources", "member-update-bare").toAbsolutePath(); }

    @Test public void bareOwnerUpdateWritesMembersOnNative() throws Throwable {
        assertEquals(1, FailRestoreNativeTest.runNativeSuite(temporary, fixture(), fixture().resolve("racks.spptest")));
    }

    @Test public void bareOwnerUpdateWritesMembersOnSpring() throws Exception {
        Path out = temporary.newFolder().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture().toString(),
                "--tests", fixture().toString(), "--environment", "develop", "--out", out.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            SpringTargetTest.verify(out);
            Files.readString(out.resolve("verify.log")).lines()
                    .filter(line -> line.matches("\\[[A-Z]+\\] Tests run: \\d+, Failures: \\d+, Errors: \\d+, Skipped: \\d+"))
                    .forEach(line -> System.out.println("[member-update-bare spring-mybatis] " + line));
        }
    }

    @Test public void bareOwnerUpdateWritesMembersOnTypeScript() throws Exception {
        var source = temporary.newFolder("member-update-bare").toPath();
        try (var files = Files.list(fixture())) {
            for (var file : (Iterable<Path>) files::iterator) Files.copy(file, source.resolve(file.getFileName()));
        }
        var output = temporary.getRoot().toPath().resolve("member-update-bare-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--out", output.toString(), "--environment", "develop"});
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url != null) FailRestoreTsTargetTest.run(output, url, "member-update-bare", 1);
    }
}
