package com.servpp.lang.lint;

import java.io.File;
import java.util.function.Consumer;

/** Optional observer for located compiler diagnostics on the current compilation thread. */
public final class CompilerDiagnostics {
    private CompilerDiagnostics() { }
    private record Observation(Consumer<RepairDiagnostic> receiver, boolean errorsOnly) { }
    private static final ThreadLocal<Observation> observer = new ThreadLocal<>();

    public interface Scope extends AutoCloseable { void close(); }

    public static Scope observe(Consumer<RepairDiagnostic> receiver) {
        return observe(receiver, false);
    }

    /** Observe errors while preserving normal text logging for other severities. */
    public static Scope observeErrors(Consumer<RepairDiagnostic> receiver) {
        return observe(receiver, true);
    }

    private static Scope observe(Consumer<RepairDiagnostic> receiver, boolean errorsOnly) {
        var previous = observer.get();
        if (receiver == null) observer.remove();
        else observer.set(new Observation(receiver, errorsOnly));
        return () -> { if (previous == null) observer.remove(); else observer.set(previous); };
    }

    public static boolean observed() {
        var current = observer.get();
        return current != null && !current.errorsOnly();
    }

    public static void report(RepairDiagnostic diagnostic) {
        var current = observer.get();
        if (current != null && (!current.errorsOnly() || "error".equals(diagnostic.severity())))
            current.receiver().accept(diagnostic);
    }

    public static void info(String code, RepairDiagnostic.Location location, String message) {
        if (observed()) {
            report(new RepairDiagnostic(code, "info", location.file(), location.line(), location.column(),
                    message, DiagnosticPages.rule(code, message), message, java.util.List.of(), java.util.List.of(), false));
        } else {
            org.slf4j.LoggerFactory.getLogger(CompilerDiagnostics.class).info("{}:{}:{} [{}] {}",
                    location.file(), location.line(), location.column(), code, message);
        }
    }

    public static void warning(String code, File file, int line, int column, String message) {
        if (observed()) {
            report(new RepairDiagnostic(code, "warning", file.toString(), line, column, message,
                    DiagnosticPages.rule(code, message), message, java.util.List.of(), java.util.List.of(), false));
        } else {
            org.slf4j.LoggerFactory.getLogger(CompilerDiagnostics.class).warn("{}:{}:{} [{}] {}",
                    file, line, column, code, message);
        }
    }

    public static void error(String code, File file, int line, int column, String message, String hint) {
        if (observer.get() != null && file != null && message != null)
            report(RepairDiagnostic.error(code, file.toString(), line, column, message, hint));
    }
}
