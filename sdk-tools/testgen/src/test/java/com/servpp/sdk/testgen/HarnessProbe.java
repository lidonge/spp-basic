package com.servpp.sdk.testgen;

import java.nio.file.Path;
import java.util.List;

/** Child-JVM entry point: runs Harness.test(project, log) with the given extra Maven arguments. */
public final class HarnessProbe {
    public static void main(String[] args) throws Exception {
        new Harness(Path.of("."), Path.of("."), List.of(args), 1).test(Path.of(".").toAbsolutePath(), Path.of("probe.log"));
    }
}
