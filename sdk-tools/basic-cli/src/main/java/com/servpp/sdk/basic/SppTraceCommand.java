package com.servpp.sdk.basic;

import com.servpp.service.trace.SppTrace;
import com.servpp.service.trace.TraceDiff;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;

final class SppTraceCommand {
    private SppTraceCommand() { }

    static int run(String[] arguments, PrintStream report) {
        if (arguments.length != 4 || !arguments[1].equals("diff")) {
            report.println("Use spp trace diff EXPECTED ACTUAL.");
            return 2;
        }
        try {
            var expected = SppTrace.read(Path.of(arguments[2]));
            var actual = SppTrace.read(Path.of(arguments[3]));
            var difference = TraceDiff.first(expected, actual);
            String match = actual.truncated() ? "Recorded S++ steps match (trace truncated)." : "S++ traces match.";
            report.println(difference.map(TraceDiff.Difference::format).orElse(match));
            return difference.isPresent() ? 1 : 0;
        } catch (IOException | IllegalArgumentException failure) {
            report.println("Could not compare S++ traces. " + failure.getMessage());
            return 2;
        }
    }
}
