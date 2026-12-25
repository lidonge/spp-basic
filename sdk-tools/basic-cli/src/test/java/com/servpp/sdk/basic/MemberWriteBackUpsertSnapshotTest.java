package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;

/**
 * Upsert on a member table with APP {@code concurrency: snapshot} (no version column): the
 * upsert write-back and a repository update of the member alternate without a false conflict. An upsert that
 * inserts the owner stores the request's members, also on an owner table with {@code concurrency: snapshot}, and a
 * later failing check rolls owner and members back. Suite resources/member-upsert-snapshot (native, spring-mybatis,
 * ts-nest).
 */
public class MemberWriteBackUpsertSnapshotTest {
    static final int CASES = 5;

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture() { return Path.of("src", "test", "resources", "member-upsert-snapshot").toAbsolutePath(); }

    @Test public void upsertWriteBackOnASnapshotMemberTableOnNative() throws Throwable {
        assertEquals(CASES, FailRestoreNativeTest.runNativeSuite(temporary, fixture(), fixture().resolve("racks.spptest")));
    }

    @Test public void upsertWriteBackOnASnapshotMemberTableOnSpring() throws Exception {
        Path out = temporary.newFolder().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture().toString(),
                "--tests", fixture().toString(), "--environment", "develop", "--out", out.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) SpringTargetTest.verify(out);
    }

    @Test public void upsertWriteBackOnASnapshotMemberTableOnTs() throws Exception {
        var source = temporary.newFolder("member-upsert-snapshot").toPath();
        try (var files = Files.list(fixture())) {
            for (var file : (Iterable<Path>) files::iterator) Files.copy(file, source.resolve(file.getFileName()));
        }
        var output = temporary.getRoot().toPath().resolve("member-upsert-snapshot-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--out", output.toString(), "--environment", "develop"});
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url != null) FailRestoreTsTargetTest.run(output, url, "member-upsert-snapshot", CASES);
    }
}
