package com.servpp.service.test;

/**
 * A failed S++ test statement. The message and the single synthetic stack frame point at the .spptest source line, so
 * surefire, IDEs and the {@code spp test} report show S++ locations, never generated Java.
 */
public final class SppTestFailure extends AssertionError {
    private final String file;
    private final int line;
    private final String expected;
    private final String actual;

    public SppTestFailure(String file, int line, String statement, String expected, String actual) {
        this(file, line, statement, expected, actual, "");
    }

    public SppTestFailure(String file, int line, String statement, String expected, String actual, String diagnostics) {
        super(file + ":" + line + ": " + statement
                + (expected == null ? "" : "\n  expected: " + expected)
                + (actual == null ? "" : "\n  actual:   " + actual) + diagnostics);
        this.file = file; this.line = line; this.expected = expected; this.actual = actual;
        setStackTrace(new StackTraceElement[] {new StackTraceElement("spptest", "test", baseName(file), line)});
    }

    public SppTestFailure(String file, int line, String message, Throwable cause) {
        super(file + ":" + line + ": " + message, cause);
        this.file = file; this.line = line; this.expected = null; this.actual = null;
        setStackTrace(new StackTraceElement[] {new StackTraceElement("spptest", "test", baseName(file), line)});
    }

    private static String baseName(String path) { return path.substring(path.lastIndexOf('/') + 1); }

    public String file() { return file; }
    public int line() { return line; }
    public String expected() { return expected; }
    public String actual() { return actual; }
}
