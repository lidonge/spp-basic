package com.servpp.sdk.basic;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Defect native-fail-restore on ts-nest (PostgreSQL via SPP_TS_TEST_DATABASE_URL): the fail block sees the request values. */
public class FailRestoreTsTargetTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void failBlockSeesTheRequestValuesOnTypeScript() throws Exception {
        var source = temporary.newFolder("fail-restore").toPath();
        var resources = Path.of("src", "test", "resources", "fail-restore").toAbsolutePath();
        for (String name : List.of("shelves.spp", "shelves.phy", "shelves.spptest"))
            Files.copy(resources.resolve(name), source.resolve(name));
        Files.copy(resources.resolve("shelves.app"), source.resolve("shelves.app"));
        var output = temporary.getRoot().toPath().resolve("fail-restore-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--out", output.toString(), "--environment", "develop"});
        Files.copy(resources.resolve("unknown.test.ts"), output.resolve("test/unknown.test.ts"));
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url != null) run(output, url);
    }

    private static void run(Path project, String url) throws Exception {
        run(project, url, "fail-restore", 7);
    }

    /** Installs and runs the emitted vitest suite of {@code project} on PostgreSQL; {@code passed} cases must pass. */
    static void run(Path project, String url, String label, int passed) throws Exception {
        // The emitted modules import ../<domain>/..., so a folder of the domain's name sits beside src.
        var matcher = Pattern.compile("from '\\.\\./([A-Za-z0-9_]+)/model'")
                .matcher(Files.readString(project.resolve("src/service.ts")));
        if (matcher.find()) {
            Path domain = project.resolve(matcher.group(1));
            if (!Files.exists(domain)) Files.createSymbolicLink(domain, Path.of("src"));
        }
        Path log = project.resolve("run.log");
        TsGeneratedProject.includeSuites(project);
        // tsc before vitest: vitest strips types, so a generated name that is not declared would only fail at run time
        for (var command : List.of(List.of("npm", "install", "--no-audit", "--no-fund"), List.of("npx", "tsc", "--noEmit"), List.of("npx", "vitest", "run"))) {
            var builder = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
            builder.environment().put("DATABASE_URL", url);
            var process = builder.start();
            assertTrue("timed out: " + command, process.waitFor(5, TimeUnit.MINUTES));
            assertEquals(Files.readString(log), 0, process.exitValue());
        }
        // vitest ran the suite; the summary goes to the build log
        String text = Files.readString(log);
        text.lines().filter(line -> line.contains("Tests") && line.contains("passed"))
                .forEach(line -> System.out.println("[" + label + " ts-nest on PostgreSQL] " + line.replaceAll("\u001B\\[[0-9;]*m", "").strip()));
        String plain = text.replaceAll("\u001B\\[[0-9;]*m", "");
        assertTrue(text, Pattern.compile("(?<![0-9])" + passed + " passed").matcher(plain).find());
    }
}
