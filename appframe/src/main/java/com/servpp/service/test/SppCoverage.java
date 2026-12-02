package com.servpp.service.test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Probes used by the generated Java and class files. Only an active native test records hits. */
public final class SppCoverage {
    private static volatile Run running;

    private SppCoverage() { }

    static void begin() {
        Path directory = Path.of(System.getProperty("spp.test.coverage.directory", "target/spp-coverage"), "hits");
        if (Files.isDirectory(directory)) running = new Run(directory, ConcurrentHashMap.newKeySet());
    }

    static void end() {
        var run = running;
        running = null;
        if (run == null || run.hits().isEmpty()) return;
        try {
            Path file = Files.createTempFile(run.directory(), "spp-", ".hits");
            Files.write(file, run.hits());
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not record S++ coverage", failure);
        }
    }

    private record Run(Path directory, Set<String> hits) { }

    public static void line(String position) {
        var run = running;
        if (run != null) run.hits().add("L " + position);
    }

    public static boolean condition(boolean result, String position) {
        var run = running;
        if (run != null) run.hits().add((result ? "T " : "F ") + position);
        return result;
    }
}
