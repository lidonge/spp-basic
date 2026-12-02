package com.servpp.service.trace;

import java.io.IOException;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.regex.Pattern;

/** Resolves the SPP stratum written by the generator's sppdebug goal. */
final class SppSmap {
    private static final Pattern LINE = Pattern.compile("(\\d+)(?:#(\\d+))?(?:,(\\d+))?:(\\d+)(?:,(\\d+))?");

    private record Mapping(String file, int source, int count, int output, int increment) {
        String at(int javaLine) {
            long offset = (long) javaLine - output;
            return offset >= 0 && offset < (long) count * increment ? file + ":" + (source + offset / increment) : "";
        }
    }

    private static final ClassValue<List<Mapping>> MAPS = new ClassValue<>() {
        @Override protected List<Mapping> computeValue(Class<?> type) {
            String path = "/" + type.getName().replace('.', '/') + ".class";
            try (var input = type.getResourceAsStream(path)) {
                if (input == null) return List.of();
                return ClassFile.of().parse(input.readAllBytes()).findAttribute(Attributes.sourceDebugExtension())
                        .map(attribute -> parse(new String(attribute.contents(), StandardCharsets.UTF_8))).orElseGet(List::of);
            } catch (IOException | RuntimeException unavailable) { return List.of(); }
        }
    };

    private SppSmap() { }

    static String location(Throwable failure, Class<?> service) {
        for (Throwable cause : chain(failure)) {
            for (var frame : cause.getStackTrace()) {
                String name = frame.getClassName();
                if (!name.equals(service.getName()) && !name.startsWith(service.getName() + "$")) continue;
                try {
                    Class<?> type = name.equals(service.getName()) ? service : Class.forName(name, false, service.getClassLoader());
                    for (var mapping : MAPS.get(type)) {
                        String source = mapping.at(frame.getLineNumber());
                        if (!source.isEmpty()) return source;
                    }
                } catch (ClassNotFoundException | LinkageError unavailable) { /* Use the lexical S++ frame. */ }
            }
        }
        return "";
    }

    private static List<Throwable> chain(Throwable failure) {
        var causes = new ArrayList<Throwable>();
        for (Throwable cause = failure; cause != null && !causes.contains(cause); cause = cause.getCause())
            causes.add(cause);
        return causes.reversed();
    }

    private static List<Mapping> parse(String smap) {
        if (!smap.startsWith("SMAP\n")) return List.of();
        String[] rows = smap.split("\\R");
        var files = new HashMap<Integer, String>();
        var mappings = new ArrayList<Mapping>();
        boolean spp = false;
        String section = "";
        int file = 1;
        for (int index = 3; index < rows.length; index++) {
            String row = rows[index];
            if (row.startsWith("*S ")) {
                if (spp) break;
                spp = row.equals("*S SPP");
            } else if (row.startsWith("*")) {
                section = row;
            } else if (spp && section.equals("*F")) {
                boolean path = row.startsWith("+ ");
                String[] parts = (path ? row.substring(2) : row).split(" ", 2);
                if (parts.length == 2 && (!path || index + 1 < rows.length))
                    files.put(Integer.parseInt(parts[0]), path ? rows[++index] : parts[1]);
            } else if (spp && section.equals("*L")) {
                var match = LINE.matcher(row);
                if (!match.matches()) continue;
                if (match.group(2) != null) file = Integer.parseInt(match.group(2));
                if (files.containsKey(file))
                    mappings.add(new Mapping(files.get(file), number(match.group(1)), number(match.group(3)),
                            number(match.group(4)), number(match.group(5))));
            }
        }
        return List.copyOf(mappings);
    }

    private static int number(String text) { return text == null ? 1 : Integer.parseInt(text); }
}
