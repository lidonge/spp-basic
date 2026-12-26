package com.servpp.generator.openapi;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class GeneratedDatabaseFixtureTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void onlyProgressExtendsTheBoundedDeadline() {
        assertEquals(30_000, GeneratedDatabaseFixture.deadlineMs(100, 0, 120_000));
        assertEquals(40_000, GeneratedDatabaseFixture.deadlineMs(10_000, 0, 120_000));
        assertEquals(90_000, GeneratedDatabaseFixture.deadlineMs(100, 30_000, 120_000));
        assertEquals(120_000, GeneratedDatabaseFixture.deadlineMs(100, 80_000, 120_000));
    }

    @Test public void readinessCannotHideFailureOrMixDiagnosticsIntoOutput() throws Exception {
        Path root = temporary.getRoot().toPath();
        var failure = assertThrows(AssertionError.class, () -> run(root, "fail", 120_000));
        assertTrue(failure.getMessage(), failure.getMessage().contains("deliberate failure"));
        assertTrue(Files.exists(root.resolve("first-row")));
        String out = Files.readString(root.resolve("runtime.log"));
        assertTrue(out, out.contains("fixture result"));
        assertFalse(out, out.contains("fixture diagnostic"));
        assertTrue(Files.readString(root.resolve("runtime.err")).contains("fixture diagnostic"));
    }

    @Test public void stalledChildReportsItsPhases() {
        var failure = assertThrows(AssertionError.class, () -> run(temporary.getRoot().toPath(), "stall", 250));
        String message = failure.getMessage();
        for (String part : new String[]{"timed out", "generate=12ms", "compile=34ms", "JVM=", "firstRow=",
                "exit=pending", "limit=250ms", "stdout:", "stderr:"}) assertTrue(message, message.contains(part));
    }

    private static void run(Path root, String variant, long capMs) throws Exception {
        GeneratedDatabaseFixture.runChild(root, System.getProperty("java.class.path"),
                GeneratedDatabaseFixtureTest.class, variant, 12, 34, capMs);
    }

    public static void main(String[] args) throws Exception {
        System.out.println("fixture result");
        System.err.println("fixture diagnostic");
        GeneratedDatabaseFixture.firstRow();
        if (args[0].equals("stall")) new java.util.concurrent.CountDownLatch(1).await();
        throw new AssertionError("deliberate failure");
    }
}
