package com.servpp.service.repository;

/**
 * Plain SQL identifier check {@code [A-Za-z_][A-Za-z0-9_]*} without a regular expression: the APP DDL readers and
 * writers validate every table and column name each time they build a statement.
 */
final class SqlIdentifiers {
    private SqlIdentifiers() { }

    static boolean simple(String identifier) {
        if (identifier == null || identifier.isEmpty()) return false;
        for (int i = 0; i < identifier.length(); i++) {
            char c = identifier.charAt(i);
            boolean letter = c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c == '_';
            if (!letter && (i == 0 || c < '0' || c > '9')) return false;
        }
        return true;
    }
}
