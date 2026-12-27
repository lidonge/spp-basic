package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Stored member collection changed before a failed check: the fail block outcome is returned, not the rejection (suite resources/fail-restore-stored). */
public class FailRestoreStoredSpringTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void storedMemberFailBlockOutcomeOnSpring() throws Exception {
        verify(Path.of("src", "test", "resources", "fail-restore-stored").toAbsolutePath());
    }

    @Test public void rejectedBumpBeforeOwnerWriteBackIsDiscardedOnSpring() throws Exception {
        verify(FailRestoreNativeTest.rejectBeforeWriteBack(temporary));
    }

    @Test public void memberChangedBeforeRejectedTransactionOnSpring() throws Exception {
        org.junit.Assume.assumeTrue(Boolean.getBoolean("spp.spring.verifyGeneratedProjects"));
        Path out = verify(FailRestoreNativeTest.bumpBeforeCheck(temporary, 105, 105));
        String log = Files.readString(out.resolve("verify.log"));
        org.junit.Assert.assertTrue(log, log.contains("Tests run: 1, Failures: 0, Errors: 0, Skipped: 0"));
    }

    private Path verify(Path source) throws Exception {
        Path out = temporary.newFolder().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--tests", source.toString(), "--environment", "develop", "--out", out.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            SpringTargetTest.verify(out);
            // the summary of the emitted project's run (shelves and serial suites) goes to the build log
            Files.readString(out.resolve("verify.log")).lines()
                    .filter(line -> line.matches("\\[[A-Z]+\\] Tests run: \\d+, Failures: \\d+, Errors: \\d+, Skipped: \\d+"))
                    .forEach(line -> System.out.println("[fail-restore-stored spring-mybatis] " + line));
        }
        return out;
    }
}
