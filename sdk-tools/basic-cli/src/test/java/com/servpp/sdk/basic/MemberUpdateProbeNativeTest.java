package com.servpp.sdk.basic;

import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;

/**
 * Defect member-writeback (L-1223-member-writeback) on the native target: a field of an existing stored member changed
 * in a calculate is stored by the owner's built-in update (book ch.15, A-580). Shared suite: resources/member-update-probe.
 */
public class MemberUpdateProbeNativeTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture() { return Path.of("src", "test", "resources", "member-update-probe").toAbsolutePath(); }

    @Test public void changedMemberFieldIsStoredByTheOwnerUpdate() throws Throwable {
        assertEquals(MemberUpdateProbeSpringTest.CASES, FailRestoreNativeTest.runNativeSuite(temporary, fixture(), fixture().resolve("racks.spptest")));
    }
}
