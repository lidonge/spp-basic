package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertTrue;

/**
 * Defect member-writeback (L-1223-member-writeback) on spring-mybatis: a field of an existing stored member changed in
 * a calculate is stored by the owner's built-in update (book ch.15, A-580). Shared suite: resources/member-update-probe.
 */
public class MemberUpdateProbeSpringTest {
    /** The cases of resources/member-update-probe/racks.spptest. */
    static final int CASES = 6;

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void changedMemberFieldIsStoredByTheOwnerUpdate() throws Exception {
        Path source = MemberUpdateProbeNativeTest.fixture();
        Path out = temporary.newFolder().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", source.toString(),
                "--tests", source.toString(), "--environment", "develop", "--out", out.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            SpringTargetTest.verify(out);
            String log = Files.readString(out.resolve("verify.log"));
            log.lines().filter(line -> line.matches("\\[[A-Z]+\\] Tests run: \\d+, Failures: \\d+, Errors: \\d+, Skipped: \\d+"))
                    .forEach(line -> System.out.println("[member-update-probe spring-mybatis] " + line));
        }
    }
}
