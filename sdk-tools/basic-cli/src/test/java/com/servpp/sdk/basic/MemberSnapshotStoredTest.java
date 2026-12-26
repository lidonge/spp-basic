package com.servpp.sdk.basic;

import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;

/**
 * {@code JdbcObjectRepository.storedSnapshots(type)}, which a spptest
 * stored expectation ({@code expect Block "1".amount == ...}) reads, returns only mirror rows for a mapped table without
 * a version column (APP concurrency: snapshot). Members inserted through their owner have no mirror row, and an owner
 * write-back deletes the member's mirror row (M1), so both disappear from the expectation. Suite
 * resources/member-snapshot-stored.
 */
public class MemberSnapshotStoredTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void storedExpectationsSeeEverySnapshotMemberRowOnNative() throws Throwable {
        Path fixture = Path.of("src", "test", "resources", "member-snapshot-stored").toAbsolutePath();
        assertEquals(2, FailRestoreNativeTest.runNativeSuite(temporary, fixture, fixture.resolve("racks.spptest")));
    }
}
