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

/**
 * The bounded scenario loop on ts-nest: a collection longer than max refuses the request; otherwise the loop visits a
 * snapshot of the elements in order, one awaited body at a time. The emitted code is always checked; the shared scenario-loop suite runs against PostgreSQL when
 * SPP_TS_TEST_DATABASE_URL names a database (Node 22 or later on the PATH).
 */
public class ScenarioLoopTsTargetTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void loopSuiteRunsOnTypeScript() throws Exception {
        var source = temporary.newFolder("scenario-loop").toPath();
        var resources = Path.of("src", "test", "resources", "scenario-loop").toAbsolutePath();
        // serial.spp holds a scoped check in serial { }, which ts-nest does not lower; the rest is shared.
        for (String name : List.of("shelves.spp", "shelves.phy", "shelves.spptest"))
            Files.copy(resources.resolve(name), source.resolve(name));
        Files.writeString(source.resolve("shelves.app"), Files.readString(resources.resolve("shelves.app")).replace(" sweep;", ""));
        var output = temporary.getRoot().toPath().resolve("scenario-loop-ts");
        Main.run(new String[]{"build", "--target", "ts-nest", "--source", source.toString(),
                "--out", output.toString(), "--environment", "develop"});
        String service = Files.readString(output.resolve("src/service.ts"));
        assertTrue(service, service.contains(".length > 20) throw new Rejection('SCENARIO_LOOP_BOUND_EXCEEDED');"));
        assertTrue(service, Pattern.compile("for \\(const line of \\$sppLoop\\d+\\)").matcher(service).find());
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        Files.copy(resources.resolve("loop-http.test.ts"), output.resolve("loop-http.test.ts"));
        if (url != null) run(output, url);
    }

    private static void run(Path project, String url) throws Exception {
        // The emitted modules import ../<domain>/..., so a folder of the domain's name sits beside src.
        var matcher = Pattern.compile("from '\\.\\./([A-Za-z0-9_]+)/model'")
                .matcher(Files.readString(project.resolve("src/service.ts")));
        if (matcher.find()) {
            Path domain = project.resolve(matcher.group(1));
            if (!Files.exists(domain)) Files.createSymbolicLink(domain, Path.of("src"));
        }
        Path log = project.resolve("run.log");
        for (var command : List.of(List.of("npm", "install", "--no-audit", "--no-fund"), List.of("npx", "vitest", "run"))) {
            var builder = new ProcessBuilder(command).directory(project.toFile()).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
            builder.environment().put("DATABASE_URL", url);
            var process = builder.start();
            assertTrue("timed out: " + command, process.waitFor(5, TimeUnit.MINUTES));
            assertEquals(Files.readString(log), 0, process.exitValue());
        }
        // vitest ran the shared suite (27 cases without the serial placement); the summary goes to the build log
        String text = Files.readString(log);
        text.lines().filter(line -> line.contains("Tests") && line.contains("passed"))
                .forEach(line -> System.out.println("[scenario-loop ts-nest on PostgreSQL] " + line.replaceAll("\u001B\\[[0-9;]*m", "").strip()));
        assertTrue(text, text.contains("28 passed"));
    }
}
