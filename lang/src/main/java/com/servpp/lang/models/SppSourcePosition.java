package com.servpp.lang.models;

import org.antlr.v4.runtime.Token;
import java.nio.file.Path;
import java.util.Base64;
import java.nio.charset.StandardCharsets;

/** A source-language statement position retained through Java rendering. */
public record SppSourcePosition(String file, int line, int column) {
    public static final String START = "/*$spp-source ";
    public static final String END = "/*$spp-end*/";
    public static final String BRANCH = "/*$spp-branch*/";
    private static final ThreadLocal<Boolean> CAPTURE = new ThreadLocal<>();

    @FunctionalInterface
    public interface MappingScope extends AutoCloseable {
        @Override void close();
    }

    /** The class writer consumes these markers. Plain Java renderings continue to contain only Java. */
    public static MappingScope capture() {
        Boolean previous = CAPTURE.get();
        CAPTURE.set(true);
        return () -> {
            if (previous == null) CAPTURE.remove();
            else CAPTURE.set(previous);
        };
    }

    public static boolean capturing() {
        return Boolean.TRUE.equals(CAPTURE.get());
    }

    public static SppSourcePosition of(Path sourceRoot, Token token) {
        Path file = Path.of(token.getInputStream().getSourceName()).toAbsolutePath().normalize();
        String name = (sourceRoot == null || !file.startsWith(sourceRoot) ? file.getFileName()
                : sourceRoot.relativize(file)).toString().replace(java.io.File.separatorChar, '/');
        return new SppSourcePosition(name, token.getLine(), token.getCharPositionInLine() + 1);
    }

    public String start() {
        return START + id() + "*/\n";
    }

    public String id() {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(file.getBytes(StandardCharsets.UTF_8))
                + " " + line + " " + column;
    }

    public static SppSourcePosition fromMarker(String text) {
        String[] parts = text.split(" ");
        return new SppSourcePosition(new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8),
                Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
    }

    public static String wrap(SppSourcePosition position, String java) {
        return position == null ? java : position.start() + java + "\n" + END + "\n";
    }

    public static String condition(SppSourcePosition position, String expression) {
        return condition(position, expression, "branch", "");
    }

    public static String condition(SppSourcePosition position, String expression, String type, String text) {
        return position == null ? expression : "com.servpp.service.trace.ExecutionTrace.decision("
                + "com.servpp.service.test.SppCoverage.condition(" + expression + ", " + BRANCH + "), \""
                + position.id() + "\", \"" + type + "\", \"" + escapeJava(text) + "\")";
    }

    public static String escapeJava(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t");
    }
}
