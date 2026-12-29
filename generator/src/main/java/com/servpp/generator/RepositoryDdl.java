package com.servpp.generator;

import static com.servpp.service.runtime.AppDdlCatalog.RoleStorage.*;

import com.servpp.service.repository.SqlIdentifiers;
import com.servpp.service.repository.TableOps;
import com.servpp.service.runtime.AppDdlCatalog;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * NGR S3: the DDL of an APP table, decided at generation time and emitted as constants into the table's generated class
 * (create table, the version column, the indexes, and the role performer-link table it uses). The running program only
 * executes these statements; it no longer derives a schema from a catalog.
 */
public final class RepositoryDdl {
    private RepositoryDdl() { }

    /** The portable (H2-style) statements of one table, in execution order. */
    public static List<String> statements(AppDdlCatalog.Table table, AppDdlCatalog catalog) {
        var statements = new ArrayList<String>();
        statements.add(createTableSql(table, catalog));
        if (table.versioned()) statements.add(TableOps.addVersionColumnSql(table.name()));
        statements.addAll(createIndexSql(table));
        var role = catalog.roleStorage().get(table.businessType());
        if (role != null && !role.performerTable().isBlank())
            statements.add(performerTableSql(role.performerTable(), true));
        return statements;
    }

    /** The same statements for PostgreSQL: the type keywords it lacks are rewritten (clob to text, double to double precision). */
    public static List<String> postgres(List<String> statements) {
        return statements.stream().map(ddl -> ddl.replaceAll("(?i)(?<!\")\\bclob\\b", "text")
                .replaceAll("(?i)(?<!\")\\bdouble\\b(?!\\s+precision)", "double precision")).toList();
    }

    /** The PostgreSQL-only storage statement of the table (APP key {@code storage}), or null. */
    public static String storageSql(AppDdlCatalog.Table table) {
        return com.servpp.lang.models.app.TableStorage.alterTableSql(safeIdentifier(table.name(), "APP DDL table"), table.storage());
    }

    public static String performerTableSql(String performerTable, boolean ifNotExists) {
        return (ifNotExists ? "create table if not exists " : "create table ") + SqlIdentifiers.render(performerTable)
                + " (" + ROLE_TYPE + " varchar(255) not null, "
                + ROLE_ID + " varchar(2048) not null, "
                + PERFORMER_TYPE + " varchar(255) not null, "
                + PERFORMER_KEY + " clob not null, primary key("
                + String.join(", ", ROLE_TYPE, ROLE_ID, PERFORMER_TYPE) + "))";
    }

    private static String createTableSql(AppDdlCatalog.Table table, AppDdlCatalog catalog) {
        String tableName = safeIdentifier(table.name(), "APP DDL table");
        List<String> definitions = new ArrayList<>();
        for (AppDdlCatalog.Column column : table.columns()) {
            String columnName = safeIdentifier(column.name(), "APP DDL column");
            String nullable = column.nullable() || table.primaryKeys().contains(column.name()) ? "" : " not null";
            definitions.add(columnName + " " + sqlType(column) + nullable);
        }
        if (table.versioned()) definitions.add(SqlIdentifiers.render(AppDdlCatalog.Table.VERSION_COLUMN) + " bigint default 0 not null");
        var role = catalog.roleStorage().get(table.businessType());
        if (role != null && role.performerTable().isBlank())
            for (var performer : role.performers())
                if (table.columns().stream().noneMatch(column -> column.name().equals(performerColumn(performer.slot()))))
                    definitions.add(SqlIdentifiers.render(performerColumn(performer.slot())) + " clob");
        if (!table.primaryKeys().isEmpty()) {
            List<String> primaryKeys = new ArrayList<>();
            for (String primaryKey : table.primaryKeys()) primaryKeys.add(safeIdentifier(primaryKey, "APP DDL primary key"));
            definitions.add("primary key (" + String.join(", ", primaryKeys) + ")");
        }
        return "create table if not exists " + tableName + " (\n    " + String.join(",\n    ", definitions) + "\n)";
    }

    static String performerColumn(String slot) { return "spp_performer_" + slot; }

    /** Exactly the indexes the APP declares (named or anonymous, each as declared); no index is derived per column. */
    private static List<String> createIndexSql(AppDdlCatalog.Table table) {
        List<String> indexes = new ArrayList<>();
        for (String indexName : table.indexNames()) {
            List<String> paths = table.indexPathsByName().get(indexName);
            if (paths == null || paths.isEmpty()) continue;
            List<String> columns = new ArrayList<>();
            for (String path : paths)
                for (String column : columnNamesForPath(table, path)) {
                    checkIdentifier(column, "APP DDL index column");
                    if (!columns.contains(column)) columns.add(column);
                }
            indexes.add("create " + (table.uniqueIndexNames().contains(indexName) ? "unique " : "") + "index if not exists "
                    + safeIdentifier("idx_" + table.name() + "_" + indexName, "APP DDL index")
                    + " on " + safeIdentifier(table.name(), "APP DDL table") + " (" + rendered(columns) + ")");
        }
        return List.copyOf(indexes);
    }

    private static List<String> columnNamesForPath(AppDdlCatalog.Table table, String path) {
        String local = stripBusinessTypePrefix(table, path);
        String normalizedPath = normalized(local);
        String normalizedColumnPath = normalized(local.replace(".", "_"));
        for (AppDdlCatalog.Column column : table.columns()) {
            String normalizedColumn = normalized(column.name());
            if (normalizedColumn.equals(normalizedPath) || normalizedColumn.equals(normalizedColumnPath))
                return List.of(checkIdentifier(column.name(), "APP DDL index column"));
        }
        // A participant association projects each identity component into a physical column.
        String prefix = local.replace(".", "_").toLowerCase(Locale.ROOT) + "_";
        List<String> projected = new ArrayList<>();
        for (AppDdlCatalog.Column column : table.columns())
            if (column.objectBacked() && column.name().toLowerCase(Locale.ROOT).startsWith(prefix))
                projected.add(checkIdentifier(column.name(), "APP DDL index column"));
        if (!projected.isEmpty()) return List.copyOf(projected);
        throw new IllegalStateException("APP DDL index path " + path + " does not map to a column in table " + table.name());
    }

    private static String stripBusinessTypePrefix(AppDdlCatalog.Table table, String path) {
        String prefix = table.businessType() + ".";
        return path != null && path.startsWith(prefix) ? path.substring(prefix.length()) : path;
    }

    private static String sqlType(AppDdlCatalog.Column column) {
        String type = column.type() == null ? "" : column.type().trim().toUpperCase(Locale.ROOT);
        int precision = column.precision();
        int scale = column.scale();
        return switch (type) {
            case "VARCHAR", "CHAR", "CHARACTER VARYING" -> "varchar(" + (precision > 0 ? precision : 255) + ")";
            case "DECIMAL", "NUMERIC" -> "decimal(" + (precision > 0 ? precision : 19) + "," + Math.max(scale, 0) + ")";
            case "DOUBLE", "DOUBLE PRECISION" -> "double";
            case "FLOAT", "REAL" -> type.toLowerCase(Locale.ROOT);
            case "INTEGER", "INT" -> "integer";
            case "BIGINT" -> "bigint";
            case "SMALLINT" -> "smallint";
            case "BOOLEAN", "BIT" -> "boolean";
            case "DATE" -> "date";
            case "TIMESTAMP" -> "timestamp";
            case "TIMESTAMP_WITH_TIMEZONE" -> "timestamp(3) with time zone";
            default -> type.isBlank() ? "varchar(255)" : type.toLowerCase(Locale.ROOT);
        };
    }

    private static String safeIdentifier(String identifier, String label) {
        return SqlIdentifiers.render(checkIdentifier(identifier, label));
    }

    private static String checkIdentifier(String identifier, String label) {
        if (identifier == null || !identifier.matches("[A-Za-z_][A-Za-z0-9_]*"))
            throw new IllegalArgumentException(label + " is not a safe SQL identifier: " + identifier);
        return identifier;
    }

    private static String rendered(List<String> columns) {
        return columns.stream().map(SqlIdentifiers::render).collect(java.util.stream.Collectors.joining(", "));
    }

    private static String normalized(String value) {
        return value == null ? "" : value.replace("_", "").replace(".", "").toLowerCase(Locale.ROOT);
    }
}
