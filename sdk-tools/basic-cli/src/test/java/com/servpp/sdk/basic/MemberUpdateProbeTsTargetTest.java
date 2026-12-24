package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Defect member-writeback (L-1223-member-writeback) on ts-nest: a field of an existing stored member changed in a
 * calculate is stored by the owner's built-in update. Runs on PostgreSQL when SPP_TS_TEST_DATABASE_URL is set; the
 * project is always generated. Shared suite: resources/member-update-probe.
 */
public class MemberUpdateProbeTsTargetTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void changedMemberFieldIsStoredByTheOwnerUpdate() throws Exception {
        var source = temporary.newFolder("member-update-probe").toPath();
        var resources = MemberUpdateProbeNativeTest.fixture();
        try (var files = Files.list(resources)) {
            for (var file : (Iterable<Path>) files::iterator) Files.copy(file, source.resolve(file.getFileName()));
        }
        var output = temporary.getRoot().toPath().resolve("member-update-probe-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--out", output.toString(), "--environment", "develop"});
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url != null) FailRestoreTsTargetTest.run(output, url, "member-update-probe", MemberUpdateProbeSpringTest.CASES);
    }
}
