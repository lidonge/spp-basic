package com.servpp.service.repository;

import java.util.Locale;

/** APP table and column identifiers use the same physical names as the quoted mapper schema. */
public final class SqlIdentifiers {
    private SqlIdentifiers() { }

    public static boolean simple(String identifier) {
        if (identifier == null || identifier.isEmpty()) return false;
        for (int i = 0; i < identifier.length(); i++) {
            char c = identifier.charAt(i);
            boolean letter = c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c == '_';
            if (!letter && (i == 0 || c < '0' || c > '9')) return false;
        }
        return true;
    }

    /** The exact name reported by JDBC metadata and generated keys. */
    public static String physicalName(String identifier) {
        if (!simple(identifier)) throw new IllegalArgumentException("Invalid APP SQL identifier: " + identifier);
        return identifier.toUpperCase(Locale.ROOT);
    }

    /** Match H2's default folding even on databases that fold unquoted names to lower case. */
    public static String render(String identifier) {
        return '"' + physicalName(identifier) + '"';
    }
}
