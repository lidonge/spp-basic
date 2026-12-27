package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

/** Run each scenario independently so a failure on one target cannot hide the others. */
@RunWith(Parameterized.class)
public class ScenarioBoundaryTest {
    @Parameterized.Parameters(name = "{0}")
    public static List<String> targets() { return List.of("native", "spring-mybatis", "ts-nest"); }

    @Parameterized.Parameter public String target;
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path fixture(String name, String domain) throws Exception {
        Path dir = temporary.newFolder(name).toPath();
        for (String ext : List.of(".spp", ".app", ".phy")) {
            Path file = Path.of("src/test/resources", name, domain + ext);
            if (Files.exists(file)) Files.copy(file, dir.resolve(file.getFileName()));
        }
        return dir;
    }

    private void check(String message, Path source, String domain, String cases) throws Throwable {
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (target.equals("ts-nest")) assumeTrue("PostgreSQL required", url != null && !url.isBlank());
        if (target.equals("spring-mybatis")) assumeTrue(Boolean.getBoolean("spp.spring.verifyGeneratedProjects"));
        Path suite = source.resolve(domain + ".spptest");
        Files.writeString(suite, "domain " + domain + ";\napplication " + domain + "App;\n" + cases);
        int count = (int) cases.lines().filter(line -> line.startsWith("test ")).count();
        Path out = temporary.newFolder().toPath().resolve(target);
        try {
            if (target.equals("native")) {
                assertEquals(count, FailRestoreNativeTest.runNativeSuite(temporary, source, suite));
                return;
            }
            Main.run(new String[]{"build", "--target", target, "--source", source.toString(),
                    "--tests", source.toString(), "--environment", "develop", "--out", out.toString()});
            if (target.equals("spring-mybatis")) {
                SpringTargetTest.verify(out);
                assertEquals(count, DateTimeTargetsTest.springSuiteTests(out, domain));
            } else {
                FailRestoreTsTargetTest.run(out, url, source.getFileName().toString(), count);
            }
        } catch (Exception | AssertionError failure) {
            if (target.equals("ts-nest") && Files.exists(out.resolve("run.log"))) {
                Files.readString(out.resolve("run.log")).lines()
                        .filter(line -> line.contains("Tests") && line.contains("failed"))
                        .forEach(line -> System.out.println("[" + source.getFileName() + " ts-nest on PostgreSQL] " + line.strip()));
            }
            throw new AssertionError(message + " [" + target + "] " + failure.getMessage(), failure);
        }
    }

}
