package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Defect member-writeback (L-1223-member-writeback), T7 on spring-mybatis (verified generated project) and ts-nest
 * (PostgreSQL via SPP_TS_TEST_DATABASE_URL): a member written through a stale baseline is PERSISTENCE_VERSION_CONFLICT.
 * Suite resources/member-update-race; the native counterpart is JdbcMembersWriteBackTest.
 */
public class MemberWriteBackRaceTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path fixture() { return Path.of("src", "test", "resources", "member-update-race").toAbsolutePath(); }

    @Test public void staleMemberWriteIsAConflictOnSpring() throws Exception {
        Path out = temporary.newFolder().toPath().resolve("spring");
        Main.run(new String[]{"build", "--target", "spring-mybatis", "--source", fixture().toString(),
                "--tests", fixture().toString(), "--environment", "develop", "--out", out.toString()});
        if (Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) {
            SpringTargetTest.verify(out);
            Files.readString(out.resolve("verify.log")).lines()
                    .filter(line -> line.matches("\\[[A-Z]+\\] Tests run: \\d+, Failures: \\d+, Errors: \\d+, Skipped: \\d+"))
                    .forEach(line -> System.out.println("[member-update-race spring-mybatis] " + line));
        }
    }

    @Test public void staleMemberWriteIsAConflictOnTypeScript() throws Exception {
        var source = temporary.newFolder("member-update-race").toPath();
        try (var files = Files.list(fixture())) {
            for (var file : (Iterable<Path>) files::iterator) Files.copy(file, source.resolve(file.getFileName()));
        }
        var output = temporary.getRoot().toPath().resolve("member-update-race-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--out", output.toString(), "--environment", "develop"});
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url != null) FailRestoreTsTargetTest.run(output, url, "member-update-race", 1);
    }
}
