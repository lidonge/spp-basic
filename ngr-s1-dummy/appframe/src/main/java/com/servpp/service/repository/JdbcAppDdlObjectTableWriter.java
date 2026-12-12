package com.servpp.service.repository;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import javax.sql.DataSource;

import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.runtime.AppDdlCatalog;
import com.servpp.service.runtime.WireMappedEnum;

public class JdbcAppDdlObjectTableWriter {
    private final DataSource dataSource;
    private final AppDdlCatalog catalog;
    private final NativeUpdateExecutor updates;

    public JdbcAppDdlObjectTableWriter(DataSource dataSource, AppDdlCatalog catalog) {
        this(dataSource,catalog,NativeUpdateExecutor.jdbc());
    }
    public JdbcAppDdlObjectTableWriter(DataSource dataSource, AppDdlCatalog catalog, NativeUpdateExecutor updates) {
        this.dataSource = dataSource;
        this.catalog = catalog == null ? AppDdlCatalog.empty() : catalog;
        this.updates = java.util.Objects.requireNonNull(updates);
    }

    public void save(String objectType, Object value) {
        save(objectType, null, value);
    }

    public void save(String objectType, String objectId, Object value) {
        if (objectType == null || value == null || catalog.tables().isEmpty()) {
            return;
        }
        Optional<AppDdlCatalog.Table> table = catalog.tableForBusinessType(objectType);
        if (table.isEmpty()) {
            return;
        }
        save(table.orElseThrow(), objectId, value, true, null);
    }

    /**
     * Rewrites a row the caller has just read under its row lock in the same transaction: the columns of that read
     * stand in for the existing-values select (same statement result, one round trip fewer). Tables with CLOB columns
     * still select, because the locked read holds CLOBs as text.
     */
    void saveLocked(String objectType, String objectId, Object value, java.util.Map<String, Object> lockedColumns) {
        if (objectType == null || value == null || catalog.tables().isEmpty()) return;
        Optional<AppDdlCatalog.Table> table = catalog.tableForBusinessType(objectType);
        if (table.isEmpty()) return;
        save(table.orElseThrow(), objectId, value, true, lockedColumns);
    }

    public void validateUpdateIdentity(String objectType,Object before,Object after) {
        catalog.tableForBusinessType(objectType).ifPresent(table -> {
            for (String key : table.objectBackedPrimaryKeys()) {
                Object previous = readColumnValue(before,key), next = readColumnValue(after,key);
                boolean same = previous instanceof Number && next instanceof Number
                        ? new BigDecimal(previous.toString()).compareTo(new BigDecimal(next.toString())) == 0
                        : java.util.Objects.deepEquals(previous,next);
                if (!same) throw new IllegalStateException("PERSISTENCE_QUERY_IDENTITY_CHANGED");
            }
        });
    }

    /**
     * Identity check of a version-column update: the keys the object now carries must be the keys of the row it was
     * read as ({@code objectId}); a changed key would otherwise address another row.
     */
    void validateVersionedIdentity(String objectType, String objectId, Object after) {
        catalog.tableForBusinessType(objectType).ifPresent(table -> {
            var read = decodeObjectId(objectId, table.primaryKeys().size());
            for (int i = 0; i < table.primaryKeys().size(); i++) {
                Object next = readPrimaryKeyValue(table, table.primaryKeys().get(i), i, List.of(), null, after);
                String previous = table.primaryKeys().size() == 1 ? objectId : i < read.size() ? read.get(i) : null;
                if (next == null || previous == null) continue;
                next = normalizeJdbcValue(next);
                boolean same;
                try { same = new BigDecimal(previous).compareTo(new BigDecimal(next.toString())) == 0; }
                catch (NumberFormatException text) { same = previous.equals(next.toString()); }
                if (!same) throw new IllegalStateException("PERSISTENCE_QUERY_IDENTITY_CHANGED");
            }
        });
    }

    void verifyImage(AppDdlCatalog.Table table, Object expected, java.util.Map<String,Object> current) {
        for (var column : table.columns()) {
            if (!column.objectBacked() || table.primaryKeys().contains(column.name())) continue;
            Object previous = readColumnValue(expected, column.name());
            Object actual = current.get(column.name());
            boolean same;
            if (column.json(table)) {
                same = ParticipantSnapshotJson.matches(previous, (String)actual);
            } else if (actual instanceof java.sql.Date || actual instanceof LocalDate) {
                same = java.util.Objects.equals(storedDate(previous), storedDate(actual));
            } else {
                Object normalized = normalizeJdbcValue(previous);
                if (normalized != null && actual instanceof Number number) {
                    try { same = new BigDecimal(normalized.toString()).compareTo(new BigDecimal(number.toString())) == 0; }
                    catch (NumberFormatException invalid) { same = false; }
                } else same = java.util.Objects.equals(normalized == null ? null : normalized.toString(),
                        actual == null ? null : actual.toString());
            }
            if (!same) throw new IllegalStateException("PERSISTENCE_VERSION_CONFLICT");
        }
    }

    /** Called only after the snapshot CAS succeeds in this same JDBC transaction. */
    public void updateChanged(String objectType, String objectId, Object value, java.util.Set<String> paths) {
        updateChanged(objectType, objectId, value, paths, null);
    }

    /**
     * Writes the changed columns. On a version-column table the row is written with
     * {@code spp_version = expected + 1 ... where key and spp_version = expected}: zero rows is a conflict
     * (or a missing row), and the next version is returned. Otherwise returns -1.
     */
    public long updateChanged(String objectType, String objectId, Object value, java.util.Set<String> paths, Long expectedVersion) {
        var mapping = catalog.tableForBusinessType(objectType);
        if (mapping.isEmpty()) return -1;
        var table = mapping.orElseThrow();
        boolean versioned = table.versioned() && expectedVersion != null;
        var columns = table.columns().stream().filter(column -> column.objectBacked()
                && !table.primaryKeys().contains(column.name()) && ParticipantUpdatePatch.affects(column.name(),paths)).toList();
        if (columns.isEmpty()) return versioned ? expectedVersion : -1;
        var assignments = new ArrayList<NativeUpdate.Value>();
        for (var column : columns) {
            Object fact = readColumnValue(value,column.name());
            assignments.add(new NativeUpdate.Value(column.name(),column.json(table)
                    ? ParticipantSnapshotJson.encode(fact) : normalizeJdbcValue(fact)));
        }
        var keys = primaryKeyValues(table,objectId,value);
        if (keys.isEmpty() || keys.size() != table.primaryKeys().size()) throw new IllegalStateException("PERSISTENCE_UPDATE_NATIVE_KEY_MISSING");
        var identities = new ArrayList<NativeUpdate.Value>();
        for (int index=0; index<keys.size(); index++) identities.add(new NativeUpdate.Value(table.primaryKeys().get(index),keys.get(index)));
        var update = new NativeUpdate(table.name(),assignments,identities,paths,versioned ? expectedVersion : null);
        Connection connection = JdbcTransactionScope.currentConnection(dataSource)
                .orElseThrow(() -> new IllegalStateException("PERSISTENCE_REPOSITORY_NOT_ENLISTED"));
        try {
            if (updates.execute(connection,update) != 1) {
                if (versioned) throw new IllegalStateException(rowExists(connection, table, keys) ? "PERSISTENCE_VERSION_CONFLICT" : "PERSISTENCE_NOT_FOUND");
                throw new IllegalStateException("PERSISTENCE_UPDATE_NATIVE_NOT_FOUND");
            }
        } catch (SQLException failure) { throw new IllegalStateException("PERSISTENCE_UPDATE_NATIVE_FAILED",failure); }
        return versioned ? expectedVersion + 1 : -1;
    }

    private boolean rowExists(Connection connection, AppDdlCatalog.Table table, List<Object> keys) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("select 1 from "
                + safeIdentifier(table.name(), "APP DDL table") + " where " + wherePrimaryKeys(table))) {
            bind(statement, keys);
            try (ResultSet rows = statement.executeQuery()) { return rows.next(); }
        }
    }

    /**
     * Version-column write of one whole object (default concurrency, A-370):
     * {@code update T set c = coalesce(?, c) ..., spp_version = spp_version + 1 where key [and spp_version = ?]}.
     * A null property keeps the stored value, exactly as the snapshot path does. Returns false when the row is absent
     * and no version was expected (the caller inserts, at version 0); a version that no longer matches is a conflict.
     */
    boolean updateVersioned(AppDdlCatalog.Table table, String objectId, Object value, Long expectedVersion) {
        try {
            return JdbcTransactionScope.execute(dataSource, connection -> {
                List<Object> keys = primaryKeyValues(table, objectId, value);
                if (keys.isEmpty()) return true;
                String sql = cachedSql(expectedVersion == null ? "vupdate" : "vupdateIf", table,
                        () -> versionedUpdateSql(table, expectedVersion != null));
                if (sql == null) return false;
                List<String> names = columnNames(table);
                List<Object> values = new ArrayList<>();
                for (int i = 0; i < names.size(); i++) {
                    if (table.primaryKeys().contains(names.get(i))) continue;
                    var column = table.columns().get(i);
                    values.add(column.json(table) ? ParticipantSnapshotJson.encode(readColumnValue(value, column.name()))
                            : normalizeJdbcValue(readColumnValue(value, column.name())));
                }
                values.addAll(keys);
                if (expectedVersion != null) values.add(expectedVersion);
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    bind(statement, values);
                    if (statement.executeUpdate() == 1) return true;
                }
                if (expectedVersion != null) throw new IllegalStateException(rowExists(connection, table, keys)
                        ? "PERSISTENCE_VERSION_CONFLICT" : "PERSISTENCE_NOT_FOUND");
                return false;
            });
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot save APP DDL table " + table.name(), e);
        }
    }

    private String versionedUpdateSql(AppDdlCatalog.Table table, boolean checked) {
        if (table.primaryKeys().isEmpty()) return null;
        List<String> assignments = new ArrayList<>();
        for (var column : table.columns()) {
            if (table.primaryKeys().contains(column.name())) continue;
            String name = safeIdentifier(column.name(), "APP DDL column");
            assignments.add(column.json(table) ? name + " = ?" : name + " = coalesce(?, " + name + ")");
        }
        assignments.add(AppDdlCatalog.Table.VERSION_COLUMN + " = " + AppDdlCatalog.Table.VERSION_COLUMN + " + 1");
        return "update " + safeIdentifier(table.name(), "APP DDL table") + " set " + String.join(", ", assignments)
                + " where " + wherePrimaryKeys(table) + (checked ? " and " + AppDdlCatalog.Table.VERSION_COLUMN + " = ?" : "");
    }

    public void delete(String objectType, String objectId, Object original) {
        Optional<AppDdlCatalog.Table> table = catalog.tableForBusinessType(objectType);
        if (table.isEmpty()) return;
        AppDdlCatalog.Table mapping = table.orElseThrow();
        List<Object> keys = primaryKeyValues(mapping, objectId, original);
        if (keys.size() != mapping.primaryKeys().size() || keys.isEmpty()) {
            throw new IllegalStateException("PERSISTENCE_DELETE_NATIVE_KEY_MISSING");
        }
        Connection connection = JdbcTransactionScope.currentConnection(dataSource)
                .orElseThrow(() -> new IllegalStateException("PERSISTENCE_REPOSITORY_NOT_ENLISTED"));
        try (PreparedStatement statement = connection.prepareStatement(deleteSql(mapping))) {
            bind(statement, keys);
            if (statement.executeUpdate() != 1) throw new IllegalStateException("PERSISTENCE_DELETE_NATIVE_NOT_FOUND");
        } catch (SQLException failure) {
            throw new IllegalStateException("PERSISTENCE_DELETE_NATIVE_FAILED", failure);
        }
    }

    boolean insert(AppDdlCatalog.Table table, String objectId, Object value, boolean ifAbsent) {
        try {
            return JdbcTransactionScope.execute(dataSource, connection -> {
                var point = ifAbsent ? connection.setSavepoint() : null;
                try {
                    save(table, objectId, value, false);
                    return true;
                } catch (IllegalStateException failure) {
                    if (!(failure.getCause() instanceof SQLException sql) || !"23505".equals(sql.getSQLState()))
                        throw failure;
                    if (!ifAbsent) throw new IllegalStateException("PERSISTENCE_ALREADY_EXISTS", sql);
                    connection.rollback(point);
                    return false;
                } finally {
                    if (point != null) connection.releaseSavepoint(point);
                }
            });
        } catch (SQLException failure) { throw new IllegalStateException("PERSISTENCE_INSERT_FAILED", failure); }
    }

    String physicalId(AppDdlCatalog.Table table, String objectId, Object value) {
        var keys = primaryKeyValues(table, objectId, value);
        if (keys.isEmpty()) throw new IllegalStateException("PERSISTENCE_NATIVE_KEY_MISSING");
        return keys.size() == 1 ? keys.get(0).toString() : CompositeObjectId.encode(keys);
    }

    private void save(AppDdlCatalog.Table table, String objectId, Object value, boolean replace) {
        save(table, objectId, value, replace, null);
    }

    private void save(AppDdlCatalog.Table table, String objectId, Object value, boolean replace,
                      java.util.Map<String, Object> lockedColumns) {
        try {
            JdbcTransactionScope.execute(dataSource, connection -> {
                List<Object> primaryKeyValues = new ArrayList<>();
                List<String> decodedObjectId = decodeObjectId(objectId, table.primaryKeys().size());
                for (int i = 0; i < table.primaryKeys().size(); i++) {
                    String primaryKey = table.primaryKeys().get(i);
                    Object primaryKeyValue = readPrimaryKeyValue(table, primaryKey, i, decodedObjectId, objectId, value);
                    if (primaryKeyValue == null) {
                        return null;
                    }
                    primaryKeyValues.add(normalizeJdbcValue(primaryKeyValue));
                }
                List<String> columnNames = columnNames(table);
                List<Object> existingValues = !replace ? java.util.Collections.nCopies(columnNames.size(), null)
                        : lockedColumns != null && !primaryKeyValues.isEmpty() && !hasClob(table)
                        ? lockedValues(lockedColumns, columnNames)
                        : existingValues(connection, table, primaryKeyValues, columnNames);
                List<Object> columnValues = new ArrayList<>();
                for (int i = 0; i < table.columns().size(); i++) {
                    AppDdlCatalog.Column column = table.columns().get(i);
                    if (column.json(table)) {
                        // A snapshot replaces the whole value, including an explicit null.
                        columnValues.add(ParticipantSnapshotJson.encode(readColumnValue(value, column.name())));
                        continue;
                    }
                    int primaryKeyIndex = table.primaryKeys().indexOf(column.name());
                    Object columnValue = primaryKeyIndex >= 0 && primaryKeyIndex < primaryKeyValues.size()
                            ? primaryKeyValues.get(primaryKeyIndex)
                            : column.objectBacked()
                            ? objectBackedColumnValue(value, column.name(), existingValues.get(i))
                            : platformColumnValue(table, primaryKeyValues, column, existingValues.get(i), value);
                    columnValues.add(normalizeJdbcValue(columnValue));
                }
                if (replace) {
                    // Rewrite the row in place; insert only when it does not exist. Same final row as delete + insert,
                    // one statement instead of two, and no delete cascade or index churn on the key.
                    String update = cachedSql("update", table, () -> updateSql(table, columnNames));
                    if (update != null) {
                        try (PreparedStatement statement = connection.prepareStatement(update)) {
                            List<Object> values = new ArrayList<>();
                            for (int i = 0; i < columnNames.size(); i++)
                                if (!table.primaryKeys().contains(columnNames.get(i))) values.add(columnValues.get(i));
                            values.addAll(primaryKeyValues);
                            bind(statement, values);
                            if (statement.executeUpdate() == 1) return null;
                        }
                    } else {
                        try (PreparedStatement delete = connection.prepareStatement(deleteSql(table))) {
                            bind(delete, primaryKeyValues);
                            delete.executeUpdate();
                        }
                    }
                }
                try (PreparedStatement insert = connection.prepareStatement(cachedSql("insert", table, () -> insertSql(table, columnNames)))) {
                    bind(insert, columnValues);
                    insert.executeUpdate();
                }
                return null;
            });
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot save APP DDL table " + table.name(), e);
        }
    }

    public void adjustPlatformColumn(String objectType, Object value, String columnName, BigDecimal delta) {
        adjustPlatformColumn(objectType, null, value, columnName, delta);
    }

    public void adjustPlatformColumn(String objectType, String objectId, Object value,
                                     String columnName, BigDecimal delta) {
        if (objectType == null || !hasObjectIdentity(objectId, value) || columnName == null || delta == null
                || BigDecimal.ZERO.compareTo(delta) == 0 || catalog.tables().isEmpty()) {
            return;
        }
        Optional<AppDdlCatalog.Table> table = catalog.tableForBusinessType(objectType);
        if (table.isEmpty()) {
            return;
        }
        AppDdlCatalog.Column column = table.orElseThrow().columns().stream()
                .filter(item -> columnName.equals(item.name()))
                .findFirst()
                .orElse(null);
        if (column == null || column.objectBacked()) {
            return;
        }
        if (value != null) {
            insert(table.orElseThrow(), objectId, value, true);
        }
        try {
            JdbcTransactionScope.execute(dataSource, connection -> {
                List<Object> primaryKeyValues = primaryKeyValues(table.orElseThrow(), objectId, value);
                if (primaryKeyValues.isEmpty()) {
                    return null;
                }
                String sql = "update " + safeIdentifier(table.orElseThrow().name(), "APP DDL table")
                        + " set " + safeIdentifier(columnName, "APP DDL column")
                        + " = coalesce(" + safeIdentifier(columnName, "APP DDL column") + ", 0) + ?"
                        + " where " + wherePrimaryKeys(table.orElseThrow());
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    statement.setBigDecimal(1, delta);
                    bind(statement, primaryKeyValues, 2);
                    statement.executeUpdate();
                }
                return null;
            });
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot adjust APP DDL platform column "
                    + table.orElseThrow().name() + "." + columnName, e);
        }
    }

    public void writePlatformColumn(String objectType, Object value, String columnName, Object columnValue) {
        writePlatformColumn(objectType, null, value, columnName, columnValue);
    }

    public void writePlatformColumn(String objectType, String objectId, Object value,
                                    String columnName, Object columnValue) {
        if (objectType == null || !hasObjectIdentity(objectId, value) || columnName == null
                || catalog.tables().isEmpty()) {
            return;
        }
        Optional<AppDdlCatalog.Table> table = catalog.tableForBusinessType(objectType);
        if (table.isEmpty()) {
            return;
        }
        AppDdlCatalog.Column column = column(table.orElseThrow(), columnName);
        if (column == null || column.objectBacked()) {
            return;
        }
        if (value != null) {
            insert(table.orElseThrow(), objectId, value, true);
        }
        try {
            JdbcTransactionScope.execute(dataSource, connection -> {
                List<Object> primaryKeyValues = primaryKeyValues(table.orElseThrow(), objectId, value);
                if (primaryKeyValues.isEmpty()) {
                    return null;
                }
                String sql = "update " + safeIdentifier(table.orElseThrow().name(), "APP DDL table")
                        + " set " + safeIdentifier(columnName, "APP DDL column") + " = ?"
                        + " where " + wherePrimaryKeys(table.orElseThrow());
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    statement.setObject(1, normalizeJdbcValue(columnValue));
                    bind(statement, primaryKeyValues, 2);
                    statement.executeUpdate();
                }
                return null;
            });
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot write APP DDL platform column "
                    + table.orElseThrow().name() + "." + columnName, e);
        }
    }

    public void compareVersion(String objectType,String objectId,Object value,String columnName,Object expectedVersion) {
        var table = catalog.tableForBusinessType(objectType).orElseThrow(() -> new IllegalStateException("PLATFORM_VERSION_TABLE_REQUIRED"));
        var column = table.columns().stream().filter(c -> c.name().equals(columnName) && !c.objectBacked()).findFirst()
                .orElseThrow(() -> new IllegalStateException("PLATFORM_VERSION_COLUMN_REQUIRED"));
        if (!(expectedVersion instanceof Number)) throw new IllegalStateException("PERSISTENCE_VERSION_REQUIRED");
        long expected = new BigDecimal(expectedVersion.toString()).longValueExact();
        long next = Math.addExact(expected,1L);
        try {
        JdbcTransactionScope.execute(dataSource, connection -> {
            var keys = primaryKeyValues(table,objectId,value);
            String sql="update "+safeIdentifier(table.name(),"APP table")+" set "+safeIdentifier(columnName,"APP column")
                    +" = ? where "+wherePrimaryKeys(table)+" and "+safeIdentifier(columnName,"APP column")+" = ?";
            try(var statement=connection.prepareStatement(sql)) {
                statement.setLong(1,next); bind(statement,keys,2); statement.setLong(keys.size()+2,expected);
                if(statement.executeUpdate()!=1) throw new IllegalStateException("PERSISTENCE_VERSION_CONFLICT");
            }
            return null;
        });
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot compare APP platform version " + table.name() + "." + columnName, e);
        }
    }

    private List<Object> primaryKeyValues(AppDdlCatalog.Table table, Object value) {
        return primaryKeyValues(table, null, value);
    }

    private List<Object> primaryKeyValues(AppDdlCatalog.Table table, String objectId, Object value) {
        List<Object> primaryKeyValues = new ArrayList<>();
        List<String> decodedObjectId = decodeObjectId(objectId, table.primaryKeys().size());
        for (String primaryKey : table.primaryKeys()) {
            int index = table.primaryKeys().indexOf(primaryKey);
            Object primaryKeyValue = readPrimaryKeyValue(table, primaryKey, index, decodedObjectId, objectId, value);
            if (primaryKeyValue == null) {
                return List.of();
            }
            primaryKeyValues.add(normalizeJdbcValue(primaryKeyValue));
        }
        return primaryKeyValues;
    }

    private Object readPrimaryKeyValue(AppDdlCatalog.Table table, String primaryKey, int index,
                                       List<String> decodedObjectId, String objectId, Object value) {
        Object valueFromObject = readColumnValue(value, primaryKey);
        if (valueFromObject != null) {
            return valueFromObject;
        }
        if (!decodedObjectId.isEmpty() && index < decodedObjectId.size()) {
            return decodedObjectId.get(index);
        }
        if (table.primaryKeys().size() == 1) {
            return objectId;
        }
        AppDdlCatalog.Column column = column(table, primaryKey);
        if (column == null || column.objectBacked()) {
            return null;
        }
        return null;
    }

    private Object platformColumnValue(AppDdlCatalog.Table table, List<Object> primaryKeyValues,
                                       AppDdlCatalog.Column column, Object existingValue, Object value) {
        int primaryKeyIndex = table.primaryKeys().indexOf(column.name());
        if (primaryKeyIndex >= 0 && primaryKeyIndex < primaryKeyValues.size()) {
            return primaryKeyValues.get(primaryKeyIndex);
        }
        Object valueFromObject = readColumnValue(value, column.name());
        if (valueFromObject != null) {
            return valueFromObject;
        }
        if (existingValue == null && "version".equals(column.name()) && !column.objectBacked()) return 0L;
        return existingValue;
    }

    private Object objectBackedColumnValue(Object value, String columnName, Object existingValue) {
        Object valueFromObject = readColumnValue(value, columnName);
        return valueFromObject != null ? valueFromObject : existingValue;
    }

    private List<String> decodeObjectId(String objectId, int keyCount) {
        if (objectId == null || objectId.isBlank() || keyCount <= 1) {
            return List.of();
        }
        return CompositeObjectId.decode(objectId, keyCount);
    }

    private AppDdlCatalog.Column column(AppDdlCatalog.Table table, String columnName) {
        for (AppDdlCatalog.Column column : table.columns()) {
            if (column.name().equals(columnName)) {
                return column;
            }
        }
        return null;
    }

    private boolean hasObjectIdentity(String objectId, Object value) {
        return value != null || (objectId != null && !objectId.isBlank());
    }

    private final java.util.concurrent.ConcurrentHashMap<String, Object> tableFacts = new java.util.concurrent.ConcurrentHashMap<>();

    @SuppressWarnings("unchecked")
    private List<String> columnNames(AppDdlCatalog.Table table) {
        return (List<String>) tableFacts.computeIfAbsent("columns:" + table.name(),
                ignored -> table.columns().stream().map(AppDdlCatalog.Column::name).toList());
    }

    private boolean hasClob(AppDdlCatalog.Table table) {
        return (Boolean) tableFacts.computeIfAbsent("clob:" + table.name(),
                ignored -> table.columns().stream().anyMatch(column -> "CLOB".equalsIgnoreCase(column.type())));
    }

    private String cachedSql(String kind, AppDdlCatalog.Table table, java.util.function.Supplier<String> sql) {
        Object cached = tableFacts.get(kind + ":" + table.name());
        if (cached != null) return cached == NO_SQL ? null : (String) cached;
        String built = sql.get();
        tableFacts.putIfAbsent(kind + ":" + table.name(), built == null ? NO_SQL : built);
        return built;
    }

    private static final Object NO_SQL = new Object();

    private static List<Object> lockedValues(java.util.Map<String, Object> lockedColumns, List<String> columnNames) {
        List<Object> values = new ArrayList<>(columnNames.size());
        for (String columnName : columnNames) values.add(lockedColumns.get(columnName));
        return values;
    }

    private List<Object> existingValues(Connection connection, AppDdlCatalog.Table table,
                                        List<Object> primaryKeyValues, List<String> columnNames)
            throws SQLException {
        List<Object> defaults = new ArrayList<>();
        for (int i = 0; i < columnNames.size(); i++) {
            defaults.add(null);
        }
        if (primaryKeyValues.isEmpty()) {
            return defaults;
        }
        String sql = columnNames.equals(columnNames(table))
                ? cachedSql("existing", table, () -> "select " + selectColumns(columnNames) + " from "
                        + safeIdentifier(table.name(), "APP DDL table") + " where " + wherePrimaryKeys(table))
                : "select " + selectColumns(columnNames) + " from "
                + safeIdentifier(table.name(), "APP DDL table") + " where " + wherePrimaryKeys(table);
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, primaryKeyValues);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return defaults;
                }
                List<Object> values = new ArrayList<>();
                for (int i = 0; i < columnNames.size(); i++) {
                    values.add(resultSet.getObject(i + 1));
                }
                return values;
            }
        }
    }

    /** Null when the table has no column besides its key. */
    private String updateSql(AppDdlCatalog.Table table, List<String> columnNames) {
        List<String> assignments = new ArrayList<>();
        for (String columnName : columnNames)
            if (!table.primaryKeys().contains(columnName)) assignments.add(safeIdentifier(columnName, "APP DDL column") + " = ?");
        if (assignments.isEmpty() || table.primaryKeys().isEmpty()) return null;
        return "update " + safeIdentifier(table.name(), "APP DDL table") + " set " + String.join(", ", assignments)
                + " where " + wherePrimaryKeys(table);
    }

    private String deleteSql(AppDdlCatalog.Table table) {
        return "delete from " + safeIdentifier(table.name(), "APP DDL table")
                + " where " + wherePrimaryKeys(table);
    }

    private String insertSql(AppDdlCatalog.Table table, List<String> columnNames) {
        List<String> columns = new ArrayList<>();
        List<String> placeholders = new ArrayList<>();
        for (String columnName : columnNames) {
            columns.add(safeIdentifier(columnName, "APP DDL column"));
            placeholders.add("?");
        }
        return "insert into " + safeIdentifier(table.name(), "APP DDL table")
                + " (" + String.join(", ", columns) + ") values ("
                + String.join(", ", placeholders) + ")";
    }

    private void bind(PreparedStatement statement, List<Object> values) throws SQLException {
        bind(statement, values, 1);
    }

    private void bind(PreparedStatement statement, List<Object> values, int offset) throws SQLException {
        for (int i = 0; i < values.size(); i++) {
            statement.setObject(i + offset, values.get(i));
        }
    }

    private String selectColumns(List<String> columnNames) {
        List<String> columns = new ArrayList<>();
        for (String columnName : columnNames) {
            columns.add(safeIdentifier(columnName, "APP DDL column"));
        }
        return String.join(", ", columns);
    }

    private String wherePrimaryKeys(AppDdlCatalog.Table table) {
        List<String> where = new ArrayList<>();
        for (String primaryKey : table.primaryKeys()) {
            where.add(safeIdentifier(primaryKey, "APP DDL primary key") + " = ?");
        }
        if (where.isEmpty()) {
            throw new IllegalStateException("APP DDL table " + table.name() + " has no primary key.");
        }
        return String.join(" and ", where);
    }

    private Object readColumnValue(Object value, String columnName) {
        Object directValue = readProperty(value, columnName);
        if (directValue != null || !columnName.contains("_")) {
            return directValue;
        }
        String[] segments = columnName.split("_");
        Object current = value;
        for (int i = 0; i < segments.length; i++) {
            var platformKey = ParticipantPlatformKeys.read(current,String.join("_",java.util.Arrays.copyOfRange(segments,i,segments.length)),catalog);
            if (platformKey.isPresent()) return platformKey.get();
            current = readProperty(current, segments[i]);
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    private Object readProperty(Object value, String propertyName) {
        if (value == null || propertyName == null || propertyName.isBlank()) {
            return null;
        }
        var platformKey = ParticipantPlatformKeys.read(value,propertyName,catalog);
        if (platformKey.isPresent()) return platformKey.get();
        if (value instanceof java.util.Map<?, ?> properties) {
            for (var entry : properties.entrySet()) {
                if (entry.getKey() instanceof String key && propertyMatches(key, propertyName)) return entry.getValue();
            }
            return null;
        }
        var accessor = ACCESSORS.get(value.getClass()).computeIfAbsent(propertyName, name -> accessor(value.getClass(), name));
        if (accessor instanceof Method method) {
            try {
                return method.invoke(value);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Cannot read property " + propertyName
                        + " from " + value.getClass().getName(), e);
            }
        }
        if (accessor instanceof Field field) {
            try {
                field.setAccessible(true);
                return field.get(value);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Cannot read field " + propertyName
                        + " from " + value.getClass().getName(), e);
            }
        }
        return null;
    }

    /** The accessor a property name resolves to on a class (first matching public method, else field); looked up once. */
    private static final ClassValue<java.util.concurrent.ConcurrentHashMap<String, Object>> ACCESSORS = new ClassValue<>() {
        @Override protected java.util.concurrent.ConcurrentHashMap<String, Object> computeValue(Class<?> type) {
            return new java.util.concurrent.ConcurrentHashMap<>();
        }
    };
    private static final Object NO_ACCESSOR = new Object();

    private Object accessor(Class<?> type, String propertyName) {
        for (Method method : type.getMethods()) {
            if (method.getParameterCount() == 0 && methodNameMatches(method.getName(), propertyName)) return method;
        }
        Class<?> current = type;
        while (current != null && current != Object.class) {
            for (Field field : current.getDeclaredFields()) {
                if (propertyMatches(field.getName(), propertyName)) return field;
            }
            current = current.getSuperclass();
        }
        return NO_ACCESSOR;
    }

    private boolean methodNameMatches(String methodName, String propertyName) {
        if (methodName.startsWith("get") && methodName.length() > 3) {
            return propertyMatches(methodName.substring(3), propertyName);
        }
        if (methodName.startsWith("is") && methodName.length() > 2) {
            return propertyMatches(methodName.substring(2), propertyName);
        }
        return propertyMatches(methodName, propertyName);
    }

    private boolean propertyMatches(String actual, String expected) {
        return normalized(actual).equals(normalized(expected));
    }

    private String normalized(String value) {
        return value == null ? "" : value.replace("_", "").toLowerCase(Locale.ROOT);
    }

    /** A stored image may hold a Date as ISO text or as Jackson's [year, month, day] array; compare it as a date. */
    private static LocalDate storedDate(Object value) {
        if (value instanceof LocalDate date) return date;
        if (value instanceof java.sql.Date date) return date.toLocalDate();
        if (value instanceof List<?> parts && parts.size() == 3 && parts.stream().allMatch(Number.class::isInstance))
            return LocalDate.of(((Number)parts.get(0)).intValue(), ((Number)parts.get(1)).intValue(), ((Number)parts.get(2)).intValue());
        if (value instanceof String text) {
            try { return LocalDate.parse(text); } catch (java.time.format.DateTimeParseException invalid) { return null; }
        }
        return null;
    }

    private Object normalizeJdbcValue(Object value) {
        if (value == null
                || value instanceof String
                || value instanceof Number
                || value instanceof Boolean
                || value instanceof BigDecimal
                || value instanceof java.sql.Date
                || value instanceof java.sql.Timestamp) {
            return value;
        }
        if (value instanceof WireMappedEnum mapped) {
            return mapped.getValue();
        }
        if (value instanceof Enum<?> enumValue) {
            return enumValue.name();
        }
        if (value instanceof LocalDate localDate) {
            return java.sql.Date.valueOf(localDate);
        }
        if (value instanceof Instant instant) {
            return Timestamp.from(instant);
        }
        return value.toString();
    }

    private String safeIdentifier(String identifier, String label) {
        if (!SqlIdentifiers.simple(identifier)) {
            throw new IllegalArgumentException(label + " is not a safe SQL identifier: " + identifier);
        }
        return SqlIdentifiers.render(identifier);
    }
}
