package com.servpp.generator.openapi;

import com.servpp.lang.models.SppSourcePosition;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Derives Java line numbers from the final formatted output and persists them beside the generated Java. */
public final class GeneratedSourceMap {
    public record Entry(int javaLine, SppSourcePosition source, boolean branch) { }

    private GeneratedSourceMap() { }

    static String extract(String java, Path sourceFile) throws IOException {
        var active = new ArrayDeque<SppSourcePosition>();
        var entries = new ArrayList<Entry>();
        var generated = new StringBuilder();
        int javaLine = 0;
        for (String line : java.lines().toList()) {
            String trimmed = line.strip();
            if (trimmed.startsWith(SppSourcePosition.START)) {
                active.push(SppSourcePosition.fromMarker(trimmed.substring(SppSourcePosition.START.length(), trimmed.length() - 2)));
                continue;
            }
            if (trimmed.equals(SppSourcePosition.END)) {
                active.pop();
                continue;
            }
            javaLine++;
            if (!active.isEmpty()) {
                var position = active.element();
                int branch = branchMarker(line);
                entries.add(new Entry(javaLine, position, branch >= 0));
                if (branch >= 0)
                    line = line.substring(0, branch) + "\"" + position.id() + "\""
                            + line.substring(branch + SppSourcePosition.BRANCH.length());
            }
            generated.append(line).append('\n');
        }
        if (!active.isEmpty()) throw new IOException("Unclosed S++ mapping in " + sourceFile);
        Path map = sourceFile.resolveSibling(sourceFile.getFileName() + ".sppmap");
        if (entries.isEmpty()) Files.deleteIfExists(map);
        else Files.write(map, entries.stream().map(entry ->
                entry.javaLine() + " " + (entry.branch() ? "B " : "L ") + entry.source().id()).toList());
        return generated.toString();
    }

    private static int branchMarker(String line) {
        if (!line.contains(SppSourcePosition.BRANCH)) return -1;
        char quote = 0;
        for (int index = 0; index < line.length(); index++) {
            char current = line.charAt(index);
            if (quote != 0) {
                if (current == '\\') index++;
                else if (current == quote) quote = 0;
            } else if (current == '"' || current == '\'') {
                quote = current;
            } else if (line.startsWith(SppSourcePosition.BRANCH, index)) {
                return index;
            }
        }
        return -1;
    }

    public static List<Entry> read(Path map) throws IOException {
        var result = new ArrayList<Entry>();
        for (String line : Files.readAllLines(map)) {
            String[] fields = line.split(" ", 3);
            result.add(new Entry(Integer.parseInt(fields[0]), SppSourcePosition.fromMarker(fields[2]),
                    fields[1].equals("B")));
        }
        return result;
    }
}
