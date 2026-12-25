package com.servpp.sdk.basic;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * `spp test` starts an inner Maven. Each case runs the real CLI in a child JVM against a fake `mvn`/`mvnw`
 * that records its arguments and MAVEN_OPTS, so what reaches the inner process is what is asserted.
 */
public class SppTestCommandMavenForwardTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private record Outcome(List<String> mavenArgs, String mavenOpts, String out, String err) { }

    private Outcome run(boolean wrapper, String mavenOpts, String... jvmProperties) throws Exception {
        Path module = temp.newFolder().toPath();
        Path bin = temp.newFolder().toPath();
        Path record = temp.newFile().toPath();
        Files.writeString(module.resolve("pom.xml"), "<project/>");
        String script = "#!/bin/sh\nprintf '%s\\n' \"$@\" > \"$FAKE_RECORD\"\nprintf '%s' \"$MAVEN_OPTS\" > \"$FAKE_RECORD.opts\"\nexit 0\n";
        Path fake = wrapper ? module.resolve("mvnw") : bin.resolve("mvn");
        Files.writeString(fake, script);
        Files.setPosixFilePermissions(fake, PosixFilePermissions.fromString("rwxr-xr-x"));
        var command = new ArrayList<String>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        for (String property : jvmProperties) command.add(property);
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), Main.class.getName(), "test"));
        var builder = new ProcessBuilder(command).directory(module.toFile());
        builder.environment().put("PATH", bin + ":" + System.getenv("PATH"));
        builder.environment().put("FAKE_RECORD", record.toString());
        if (mavenOpts == null) builder.environment().remove("MAVEN_OPTS"); else builder.environment().put("MAVEN_OPTS", mavenOpts);
        builder.environment().remove("MAVEN_ARGS");
        builder.environment().remove("JAVA_TOOL_OPTIONS");
        builder.environment().remove("JDK_JAVA_OPTIONS");
        Path outFile = temp.newFile().toPath(), errFile = temp.newFile().toPath();
        int status = builder.redirectOutput(outFile.toFile()).redirectError(errFile.toFile()).start().waitFor();
        assertNotEquals("a fake Maven writes no surefire report", 0, status);
        List<String> args = Files.readAllLines(record, StandardCharsets.UTF_8);
        return new Outcome(args, Files.readString(Path.of(record + ".opts")),
                Files.readString(outFile), Files.readString(errFile));
    }

    private static boolean mentionsRepo(List<String> args) {
        return args.stream().anyMatch(a -> a.contains("maven.repo.local"));
    }

    @Test public void forwardsRepositoryToMvn() throws Exception {
        var outcome = run(false, null, "-Dmaven.repo.local=/x/m2");
        assertTrue(outcome.mavenArgs.toString(), outcome.mavenArgs.contains("-Dmaven.repo.local=/x/m2"));
        assertTrue(outcome.mavenArgs.toString(), outcome.mavenArgs.contains("test"));
    }

    @Test public void forwardsRepositoryToWrapper() throws Exception {
        var outcome = run(true, null, "-Dmaven.repo.local=/x/m2");
        assertTrue(outcome.mavenArgs.toString(), outcome.mavenArgs.contains("-Dmaven.repo.local=/x/m2"));
    }

    @Test public void relativeRepositoryBecomesAbsolute() throws Exception {
        var outcome = run(false, null, "-Dmaven.repo.local=rel/m2");
        String forwarded = outcome.mavenArgs.stream().filter(a -> a.startsWith("-Dmaven.repo.local=")).findFirst().orElse("");
        assertTrue(outcome.mavenArgs.toString(), Path.of(forwarded.substring("-Dmaven.repo.local=".length())).isAbsolute());
        assertTrue(forwarded, forwarded.endsWith("/rel/m2"));
    }

    @Test public void unsetRepositoryAddsNothing() throws Exception {
        var outcome = run(false, null);
        assertFalse(outcome.mavenArgs.toString(), mentionsRepo(outcome.mavenArgs));
        assertFalse(outcome.err, outcome.err.contains("maven.repo.local"));
    }

    @Test public void emptyOrBlankRepositoryCountsAsUnset() throws Exception {
        for (String value : new String[]{"-Dmaven.repo.local=", "-Dmaven.repo.local=   "}) {
            var outcome = run(false, null, value);
            assertFalse(value + " " + outcome.mavenArgs, mentionsRepo(outcome.mavenArgs));
            assertFalse(value + " " + outcome.err, outcome.err.contains("maven.repo.local"));
        }
    }

    @Test public void mavenOptsReachTheInnerMavenUntouched() throws Exception {
        String opts = "-Xmx64m -Dmaven.repo.local=/from/opts";
        var outcome = run(false, opts, "-Dmaven.repo.local=/x/m2");
        assertEquals(opts, outcome.mavenOpts);
        assertEquals(opts, run(false, opts).mavenOpts);
    }

    @Test public void forwardingIsAnnouncedOnStderrOnly() throws Exception {
        var outcome = run(false, null, "-Dmaven.repo.local=/x/m2");
        assertTrue(outcome.err, outcome.err.contains("-Dmaven.repo.local=/x/m2"));
        assertFalse(outcome.out, outcome.out.contains("maven.repo.local"));
    }
}
