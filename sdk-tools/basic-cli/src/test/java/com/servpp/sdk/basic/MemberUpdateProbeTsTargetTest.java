package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Defect member-writeback on ts-nest: a field of an existing stored member changed in a
 * calculate is stored by the owner's built-in update. Runs on PostgreSQL when SPP_TS_TEST_DATABASE_URL is set; the
 * project is always generated. Shared suite: resources/member-update-probe.
 */
public class MemberUpdateProbeTsTargetTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void changedMemberFieldIsStoredByTheOwnerUpdate() throws Exception {
        verify(false);
    }

    @Test public void rejectedBumpBeforeOwnerWriteBackIsDiscardedOnTypeScript() throws Exception {
        verify(true);
    }

    @Test public void memberChangedBeforeRejectedTransactionOnTypeScript() throws Exception {
        org.junit.Assume.assumeNotNull(System.getenv("SPP_TS_TEST_DATABASE_URL"));
        verify(FailRestoreNativeTest.bumpBeforeCheck(temporary, 105, 105), "bump before transaction", 1);
    }

    private void verify(boolean rejectBeforeWriteBack) throws Exception {
        var source = temporary.newFolder("member-update-probe").toPath();
        var resources = MemberUpdateProbeNativeTest.fixture();
        try (var files = Files.list(resources)) {
            for (var file : (Iterable<Path>) files::iterator) Files.copy(file, source.resolve(file.getFileName()));
        }
        // The stored restore fixture uses an inline member literal unsupported by this target.
        // Exercise the same two bumps with the supported Block participant and a failing check.
        if (rejectBeforeWriteBack) {
            Path program = source.resolve("racks.spp");
            String original = Files.readString(program);
            String changed = original.replace("bump; updateShelf; checkPositive;", "bump; checkPositive; updateShelf;");
            org.junit.Assert.assertNotEquals(original, changed);
            Files.writeString(program, changed);
        }
        verify(source, rejectBeforeWriteBack ? "reject before owner write-back" : "member-update-probe",
                MemberUpdateProbeSpringTest.CASES);
    }

    private void verify(Path source, String label, int cases) throws Exception {
        var output = temporary.getRoot().toPath().resolve("member-update-probe-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--out", output.toString(), "--environment", "develop"});
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url != null) FailRestoreTsTargetTest.run(output, url, label, cases);
    }
}
