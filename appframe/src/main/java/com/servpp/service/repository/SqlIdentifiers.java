package com.servpp.service.repository;

import java.util.Locale;
import java.util.Set;

/**
 * Plain SQL identifier check {@code [A-Za-z_][A-Za-z0-9_]*} without a regular expression: the APP DDL readers and
 * writers validate every table and column name each time they build a statement. A name that is a reserved word of
 * H2 or PostgreSQL (limit, order, group, user, value, ...) is rendered quoted in upper case, which is the case H2 folds
 * unquoted names to; every statement renders the name through {@link #render}, so the quoted column is created and
 * used the same way on both databases. Names that are not reserved stay unquoted, so existing schemas are unchanged.
 */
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

    /** The identifier as it is written in SQL: quoted in upper case when it is a reserved word, otherwise unchanged. */
    public static String render(String identifier) {
        return RESERVED.contains(identifier.toLowerCase(Locale.ROOT)) ? '"' + identifier.toUpperCase(Locale.ROOT) + '"' : identifier;
    }

    /** Reserved words of H2 2.x and PostgreSQL 16, the SQL standard, and the common type and function names. */
    private static final Set<String> RESERVED = Set.of(
            "all", "analyse", "analyze", "and", "any", "array", "as", "asc", "asymmetric", "authorization", "between",
            "binary", "both", "case", "cast", "check", "collate", "column", "concurrently", "constraint", "create", "cross",
            "current_catalog", "current_date", "current_role", "current_schema", "current_time", "current_timestamp",
            "current_user", "day", "default", "deferrable", "desc", "distinct", "do", "else", "end", "except", "exists",
            "false", "fetch", "filter", "for", "foreign", "freeze", "from", "full", "grant", "group", "groups", "having",
            "hour", "if", "ilike", "in", "initially", "inner", "intersect", "interval", "into", "is", "isnull", "join", "key",
            "lateral", "leading", "left", "like", "limit", "localtime", "localtimestamp", "minus", "minute", "month",
            "natural", "not", "notnull", "null", "offset", "on", "only", "or", "order", "outer", "over", "overlaps",
            "partition", "placing", "primary", "qualify", "range", "references", "regexp", "returning", "right", "row",
            "rownum", "rows", "second", "select", "session_user", "set", "similar", "some", "symmetric", "system_user",
            "table", "tablesample", "then", "to", "top", "trailing", "true", "uescape", "union", "unique", "unknown", "user",
            "using", "value", "values", "variadic", "verbose", "when", "where", "window", "with", "year",
            // not reserved everywhere, but quoting them is harmless and keeps the rule independent of the database version
            "date", "time", "timestamp", "count", "sum", "max", "min", "avg", "position", "name", "type", "level", "comment",
            "index", "view", "schema", "database", "domain", "role", "cube", "rollup", "within", "zone");
}
