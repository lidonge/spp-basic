package com.servpp.service.repository;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * The stored rows of one key predicate of one table ({@code key1 = ? and ...}), read under the row lock: the part of a
 * {@link WriteImage} a SAGA stage records before it writes an object, so a committed stage can be compensated by
 * putting the rows back (NGR, A-453). Every column is kept as read, with its JDBC type; nothing is decoded.
 */
public record RowImage(String table, List<String> keyColumns, List<Object> keyValues, List<Map<String, Object>> rows,
                       Map<String, Integer> types) {
    public RowImage {
        keyColumns = List.copyOf(keyColumns);
        keyValues = java.util.Collections.unmodifiableList(new ArrayList<>(keyValues));
        rows = List.copyOf(rows);
        types = Map.copyOf(types);
    }

    /** Reads the rows of {@code table} whose key columns equal {@code keyValues}, locked ({@code for update}). */
    public static RowImage read(Connection connection, String table, List<String> keyColumns, List<?> keyValues) {
        String sql = "select * from " + table + " where " + where(keyColumns) + " for update";
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Integer> types = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            RowValues.bind(statement, keyValues, 1);
            try (ResultSet result = statement.executeQuery()) {
                ResultSetMetaData meta = result.getMetaData();
                for (int i = 1; i <= meta.getColumnCount(); i++) types.put(meta.getColumnLabel(i), meta.getColumnType(i));
                while (result.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= meta.getColumnCount(); i++) row.put(meta.getColumnLabel(i), plain(result.getObject(i)));
                    rows.add(row);
                }
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("SAGA_COMPENSATION_IMAGE_READ_FAILED: " + table, failure);
        }
        return new RowImage(table, keyColumns, new ArrayList<Object>(keyValues), rows, types);
    }

    /** The same rows read again now, on {@code connection}. */
    public RowImage reread(Connection connection) {
        return read(connection, table, keyColumns, keyValues);
    }

    /** Whether {@code other} holds the same rows, column by column (numbers by value). */
    public boolean sameRows(RowImage other) {
        if (other == null || rows.size() != other.rows.size()) return false;
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> mine = rows.get(i), theirs = other.rows.get(i);
            if (!mine.keySet().equals(theirs.keySet())) return false;
            for (var column : mine.entrySet())
                if (!same(column.getValue(), theirs.get(column.getKey()))) return false;
        }
        return true;
    }

    /** Deletes every row of the predicate (the object did not exist before the stage). */
    void deleteAll(Connection connection) throws SQLException {
        ReadIdentityCache.invalidateAll();
        SharedReadCaches.written(connection, table);
        try (PreparedStatement statement = connection.prepareStatement("delete from " + table + " where " + where(keyColumns))) {
            RowValues.bind(statement, keyValues, 1);
            statement.executeUpdate();
        }
    }

    /**
     * Puts these rows back over {@code current}: one row on both sides is rewritten in place (identities and rows that
     * refer to it stay), otherwise the current rows are deleted and these inserted.
     */
    void putBack(Connection connection, RowImage current) throws SQLException {
        ReadIdentityCache.invalidateAll();
        SharedReadCaches.written(connection, table);
        if (rows.size() == 1 && current.rows.size() == 1) {
            Map<String, Object> row = rows.get(0);
            List<String> assignments = new ArrayList<>();
            List<String> columns = new ArrayList<>();
            for (String column : row.keySet()) {
                if (key(column)) continue;
                assignments.add(quoted(column) + " = ?");
                columns.add(column);
            }
            if (assignments.isEmpty()) return;
            try (PreparedStatement statement = connection.prepareStatement("update " + table + " set "
                    + String.join(", ", assignments) + " where " + where(keyColumns))) {
                int index = 1;
                for (String column : columns) set(statement, index++, column, row.get(column));
                for (Object key : keyValues) statement.setObject(index++, key);
                if (statement.executeUpdate() != 1) throw new IllegalStateException("SAGA_COMPENSATION_ROW_MISSING: " + table);
            }
            return;
        }
        if (!current.rows.isEmpty()) deleteAll(connection);
        for (Map<String, Object> row : rows) {
            List<String> columns = new ArrayList<>(row.keySet());
            List<String> marks = new ArrayList<>();
            List<String> names = new ArrayList<>();
            for (String column : columns) { names.add(quoted(column)); marks.add("?"); }
            try (PreparedStatement statement = connection.prepareStatement("insert into " + table + " ("
                    + String.join(", ", names) + ") values (" + String.join(", ", marks) + ")")) {
                for (int i = 0; i < columns.size(); i++) set(statement, i + 1, columns.get(i), row.get(columns.get(i)));
                statement.executeUpdate();
            }
        }
    }

    private boolean key(String column) {
        for (String key : keyColumns)
            if (unquoted(key).equalsIgnoreCase(column)) return true;
        return false;
    }

    private void set(PreparedStatement statement, int index, String column, Object value) throws SQLException {
        if (value == null) statement.setNull(index, types.getOrDefault(column, java.sql.Types.NULL));
        else statement.setObject(index, value);
    }

    private static String where(List<String> keyColumns) {
        List<String> parts = new ArrayList<>();
        for (String column : keyColumns) parts.add(column + " = ?");
        return String.join(" and ", parts);
    }

    /** A column label as the database reported it, quoted so it names exactly that column on H2 and PostgreSQL. */
    private static String quoted(String label) {
        return '"' + label.replace("\"", "\"\"") + '"';
    }

    private static String unquoted(String identifier) {
        return identifier.startsWith("\"") && identifier.endsWith("\"") && identifier.length() > 1
                ? identifier.substring(1, identifier.length() - 1) : identifier.toLowerCase(Locale.ROOT);
    }

    private static Object plain(Object value) throws SQLException {
        if (value instanceof java.sql.Clob clob) return clob.getSubString(1, (int) clob.length());
        if (value instanceof java.sql.Blob blob) return blob.getBytes(1, (int) blob.length());
        return value;
    }

    private static boolean same(Object a, Object b) {
        if (a instanceof BigDecimal x && b instanceof BigDecimal y) return x.compareTo(y) == 0;
        if (a instanceof byte[] x && b instanceof byte[] y) return Arrays.equals(x, y);
        return Objects.equals(a, b);
    }
}
