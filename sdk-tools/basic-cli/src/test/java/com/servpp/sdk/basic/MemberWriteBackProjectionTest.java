package com.servpp.sdk.basic;

import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * The projection branch of a role write. An explicit APP
 * {@code persist slot update} of a role played by an entity builds the player by {@code projectRole}; the player's
 * stored collection then holds member copies (writeBack copy=true). The changed member must reach the member row, the
 * untouched member stays. Suite resources/member-update-projection. Spring and TS refuse it at build time.
 */
public class MemberWriteBackProjectionTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture() { return Path.of("src", "test", "resources", "member-update-projection").toAbsolutePath(); }

    @Test public void aMemberChangedThroughAProjectedRoleIsStoredOnNative() throws Throwable {
        assertEquals(1, FailRestoreNativeTest.runNativeSuite(temporary, fixture(), fixture().resolve("racks.spptest")));
    }

    /** Observation 3 of the member write-back inc3 review: a projected role write-back of a member the owner deleted in the same call is refused. Native only. */
    @Test public void aProjectedRoleWriteBackMeetsAMemberDeletedThroughTheOwnerOnNative() throws Throwable {
        Path conflict = Path.of("src", "test", "resources", "member-update-projection-conflict").toAbsolutePath();
        assertEquals(1, FailRestoreNativeTest.runNativeSuite(temporary, conflict, conflict.resolve("racks.spptest")));
    }

    @Test public void springAndTsRefuseTheProjectedRoleUpdateWithTheirCodes() throws Exception {
        for (String target : new String[]{"spring-mybatis", "ts-nest"}) {
            Path out = temporary.newFolder().toPath().resolve(target);
            Exception failure = assertThrows(Exception.class, () -> Main.run(new String[]{"build", "--target", target,
                    "--source", fixture().toString(), "--environment", "develop", "--out", out.toString()}));
            String expected = target.startsWith("spring") ? "SPRING_TARGET_UNSUPPORTED" : "TS_TARGET_UNSUPPORTED";
            assertTrue(String.valueOf(failure), failure instanceof com.servpp.sdk.CompilationException);
            assertEquals(String.valueOf(failure), expected, ((com.servpp.sdk.CompilationException) failure).code());
        }
    }
}
