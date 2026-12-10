package com.servpp.sdk.migrate;

import java.util.ArrayList;
import java.util.List;

/** Finds string literals and text blocks in Java source, skipping comments and char literals. */
final class JavaLiterals {
    record Literal(int contentStart, int contentEnd, boolean block, String value, int line) { }

    private JavaLiterals() { }

    static List<Literal> find(String s) {
        var out = new ArrayList<Literal>();
        int i = 0, n = s.length(), line = 1;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\n') { line++; i++; }
            else if (s.startsWith("//", i)) { while (i < n && s.charAt(i) != '\n') i++; }
            else if (s.startsWith("/*", i)) {
                int e = s.indexOf("*/", i + 2); e = e < 0 ? n : e + 2;
                for (int k = i; k < e; k++) if (s.charAt(k) == '\n') line++;
                i = e;
            } else if (c == '\'') {
                i++;
                while (i < n && s.charAt(i) != '\'') { if (s.charAt(i) == '\\') i++; i++; }
                i++;
            } else if (s.startsWith("\"\"\"", i)) {
                int open = i + 3;
                while (open < n && s.charAt(open) != '\n') open++;
                open++;
                int j = open;
                while (j < n && !s.startsWith("\"\"\"", j)) { if (s.charAt(j) == '\\') j++; j++; }
                var raw = s.substring(open, Math.min(j, n));
                out.add(new Literal(open, Math.min(j, n), true, decode(raw), line + 1));
                for (int k = i; k < j && k < n; k++) if (s.charAt(k) == '\n') line++;
                i = j + 3;
            } else if (c == '"') {
                int j = i + 1;
                while (j < n && s.charAt(j) != '"') { if (s.charAt(j) == '\\') j++; j++; }
                out.add(new Literal(i + 1, j, false, decode(s.substring(i + 1, j)), line));
                i = j + 1;
            } else i++;
        }
        return out;
    }

    static String decode(String raw) {
        var sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c != '\\' || i + 1 >= raw.length()) { sb.append(c); continue; }
            char d = raw.charAt(++i);
            switch (d) {
                case 'n' -> sb.append('\n');
                case 't' -> sb.append('\t');
                case 'r' -> sb.append('\r');
                case '"' -> sb.append('"');
                case '\'' -> sb.append('\'');
                case '\\' -> sb.append('\\');
                case '\n' -> { }
                default -> sb.append('\\').append(d);
            }
        }
        return sb.toString();
    }

    static String encode(String value, boolean block) {
        var sb = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append(block ? "\"" : "\\\"");
                case '\n' -> sb.append(block ? "\n" : "\\n");
                case '\t' -> sb.append(block ? "\t" : "\\t");
                case '\r' -> sb.append("\\r");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}
