package com.servpp.lang.models.app;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * APP key {@code storage: name=value, ...;} (PostgreSQL table storage parameters). Only the names listed here are
 * accepted; each has a value kind and range so that the emitted {@code ALTER TABLE ... SET (...)} is always valid.
 * The same whitelist checks the quantum store keys {@code journalTableStorage} / {@code valueTableStorage} of the PHY.
 */
public final class TableStorage {
    private TableStorage() { }

    private enum Kind { INT, FLOAT, BOOL }
    private record Spec(Kind kind, double min, double max) { }

    private static final Map<String, Spec> ALLOWED = new LinkedHashMap<>();
    static {
        ALLOWED.put("fillfactor", new Spec(Kind.INT, 10, 100));
        ALLOWED.put("autovacuum_enabled", new Spec(Kind.BOOL, 0, 0));
        ALLOWED.put("autovacuum_vacuum_threshold", new Spec(Kind.INT, 0, 2147483647));
        ALLOWED.put("autovacuum_vacuum_scale_factor", new Spec(Kind.FLOAT, 0, 100));
        ALLOWED.put("autovacuum_vacuum_insert_threshold", new Spec(Kind.INT, -1, 2147483647));
        ALLOWED.put("autovacuum_vacuum_insert_scale_factor", new Spec(Kind.FLOAT, 0, 100));
        ALLOWED.put("autovacuum_analyze_threshold", new Spec(Kind.INT, 0, 2147483647));
        ALLOWED.put("autovacuum_analyze_scale_factor", new Spec(Kind.FLOAT, 0, 100));
        ALLOWED.put("autovacuum_vacuum_cost_delay", new Spec(Kind.FLOAT, -1, 100));
        ALLOWED.put("autovacuum_vacuum_cost_limit", new Spec(Kind.INT, -1, 10000));
    }

    private static final Pattern INT = Pattern.compile("-?[0-9]+");
    private static final Pattern FLOAT = Pattern.compile("-?[0-9]+(\\.[0-9]+)?");

    /** The accepted parameter names, in documentation order. */
    public static java.util.Set<String> names() { return java.util.Collections.unmodifiableSet(ALLOWED.keySet()); }

    /** Null when {@code name=value} is acceptable, else the reason (the compiler reports it as APP_TABLE_STORAGE_*). */
    public static String check(String name, String value) {
        Spec spec = ALLOWED.get(name);
        if (spec == null) return "unknown";
        switch (spec.kind) {
            case BOOL:
                return value.equals("true") || value.equals("false") ? null : "value";
            case INT:
                if (!INT.matcher(value).matches()) return "value";
                break;
            default:
                if (!FLOAT.matcher(value).matches()) return "value";
        }
        double number = Double.parseDouble(value);
        return number >= spec.min && number <= spec.max ? null : "range";
    }

    /** Message of the diagnostic for a failing {@link #check}. */
    public static String message(String name, String value, String reason) {
        if (reason.equals("unknown"))
            return "Table storage parameter " + name + " is not supported; allowed: " + String.join(", ", names()) + ".";
        Spec spec = ALLOWED.get(name);
        return "Table storage parameter " + name + " = " + value + " is not valid ("
                + (reason.equals("range") ? "range " + trim(spec.min) + " .. " + trim(spec.max)
                : spec.kind == Kind.BOOL ? "true or false" : spec.kind == Kind.INT ? "an integer" : "a decimal number") + ").";
    }

    private static String trim(double value) { return value == Math.rint(value) ? Long.toString((long) value) : Double.toString(value); }

    /** The code of the diagnostic for a failing {@link #check}. */
    public static String code(String reason) {
        return reason.equals("unknown") ? "APP_TABLE_STORAGE_UNKNOWN" : "APP_TABLE_STORAGE_VALUE";
    }

    /** Parses {@code a=1,b=2} (the properties form) into an ordered map; every pair is re-checked. */
    public static Map<String, String> parse(String spec) {
        var result = new LinkedHashMap<String, String>();
        if (spec == null || spec.isBlank()) return result;
        for (String pair : spec.split(",")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) throw new IllegalArgumentException("Table storage entry must be name=value: " + pair);
            String name = pair.substring(0, eq).trim(), value = pair.substring(eq + 1).trim();
            String reason = check(name, value);
            if (reason != null) throw new IllegalArgumentException(message(name, value, reason));
            if (result.put(name, value) != null) throw new IllegalArgumentException("Duplicate table storage parameter " + name);
        }
        return result;
    }

    /** {@code alter table T set (a=1, b=2)} for PostgreSQL, or null when no parameter is declared. */
    public static String alterTableSql(String table, String spec) {
        var parameters = parse(spec);
        if (parameters.isEmpty()) return null;
        var items = new java.util.ArrayList<String>();
        parameters.forEach((name, value) -> items.add(name + "=" + value));
        return "alter table " + table + " set (" + String.join(", ", items) + ")";
    }
}
