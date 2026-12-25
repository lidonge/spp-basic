package com.servpp.sdk.testgen;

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

/** Harness.test starts an inner Maven; each case runs it in a child JVM against a fake `mvn` that records what it gets. */
public class HarnessMavenForwardTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private record Outcome(List<String> args, String mavenOpts, String err) { }

    private Outcome run(String mavenOpts, List<String> mavenArgs, String... jvmProperties) throws Exception {
        Path project = temp.newFolder().toPath();
        Path bin = temp.newFolder().toPath();
        Path record = temp.newFile().toPath();
        Path fake = bin.resolve("mvn");
        Files.writeString(fake, "#!/bin/sh\nprintf '%s\\n' \"$@\" > \"$FAKE_RECORD\"\nprintf '%s' \"$MAVEN_OPTS\" > \"$FAKE_RECORD.opts\"\nexit 0\n");
        Files.setPosixFilePermissions(fake, PosixFilePermissions.fromString("rwxr-xr-x"));
        var command = new ArrayList<String>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        for (String property : jvmProperties) command.add(property);
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), HarnessProbe.class.getName()));
        command.addAll(mavenArgs);
        var builder = new ProcessBuilder(command).directory(project.toFile());
        builder.environment().put("PATH", bin + ":" + System.getenv("PATH"));
        builder.environment().put("FAKE_RECORD", record.toString());
        if (mavenOpts == null) builder.environment().remove("MAVEN_OPTS"); else builder.environment().put("MAVEN_OPTS", mavenOpts);
        builder.environment().remove("MAVEN_ARGS");
        builder.environment().remove("JAVA_TOOL_OPTIONS");
        builder.environment().remove("JDK_JAVA_OPTIONS");
        Path errFile = temp.newFile().toPath();
        assertEquals(0, builder.redirectError(errFile.toFile()).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor());
        return new Outcome(Files.readAllLines(record, StandardCharsets.UTF_8), Files.readString(Path.of(record + ".opts")),
                Files.readString(errFile));
    }

    private static boolean mentionsRepo(List<String> args) {
        return args.stream().anyMatch(a -> a.contains("maven.repo.local"));
    }

    @Test public void forwardsRepository() throws Exception {
        var outcome = run(null, List.of(), "-Dmaven.repo.local=/x/m2");
        assertTrue(outcome.args.toString(), outcome.args.contains("-Dmaven.repo.local=/x/m2"));
    }

    @Test public void relativeRepositoryBecomesAbsolute() throws Exception {
        var outcome = run(null, List.of(), "-Dmaven.repo.local=rel/m2");
        String forwarded = outcome.args.stream().filter(a -> a.startsWith("-Dmaven.repo.local=")).findFirst().orElse("");
        assertTrue(outcome.args.toString(), Path.of(forwarded.substring("-Dmaven.repo.local=".length())).isAbsolute());
        assertTrue(forwarded, forwarded.endsWith("/rel/m2"));
    }

    @Test public void unsetOrBlankAddsNothing() throws Exception {
        for (String value : new String[]{null, "-Dmaven.repo.local=", "-Dmaven.repo.local= "}) {
            var outcome = value == null ? run(null, List.of()) : run(null, List.of(), value);
            assertFalse(value + " " + outcome.args, mentionsRepo(outcome.args));
            assertFalse(value + " " + outcome.err, outcome.err.contains("maven.repo.local"));
        }
    }

    @Test public void forwardedValueComesBeforeExplicitMavenArgs() throws Exception {
        var outcome = run(null, List.of("-Dmaven.repo.local=/explicit"), "-Dmaven.repo.local=/x/m2");
        int inherited = outcome.args.indexOf("-Dmaven.repo.local=/x/m2");
        int explicit = outcome.args.indexOf("-Dmaven.repo.local=/explicit");
        assertTrue(outcome.args.toString(), inherited >= 0 && explicit > inherited);
        assertTrue(outcome.args.toString(), outcome.args.indexOf("test") > explicit);
    }

    @Test public void mavenOptsReachTheInnerMavenUntouched() throws Exception {
        String opts = "-Xmx64m -Dmaven.repo.local=/from/opts";
        assertEquals(opts, run(opts, List.of(), "-Dmaven.repo.local=/x/m2").mavenOpts);
    }

    @Test public void forwardingIsAnnouncedOnStderr() throws Exception {
        assertTrue(run(null, List.of(), "-Dmaven.repo.local=/x/m2").err.contains("-Dmaven.repo.local=/x/m2"));
    }
}
