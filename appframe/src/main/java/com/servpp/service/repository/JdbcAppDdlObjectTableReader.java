package com.servpp.service.repository;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.Locale;
import java.util.Optional;

import javax.sql.DataSource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.runtime.AppDdlCatalog;
import com.servpp.service.runtime.WireMappedEnum;

public class JdbcAppDdlObjectTableReader {
    private static final ObjectMapper ENUM_MAPPER = new ObjectMapper();
    private final DataSource dataSource;
    private final AppDdlCatalog catalog;

    public JdbcAppDdlObjectTableReader(DataSource dataSource, AppDdlCatalog catalog) {
        this.dataSource = dataSource;
        this.catalog = catalog == null ? AppDdlCatalog.empty() : catalog;
    }

    private <T> T read(JdbcTransactionScope.JdbcWork<T> work) throws SQLException {
        var enlisted = JdbcTransactionScope.currentConnection(dataSource);
        if (enlisted.isPresent()) return work.execute(enlisted.get());
        // A data source may lend a caller-owned connection through a closeable handle.
        // A SELECT must never commit or change auto-commit on that handle.
        try (Connection connection = dataSource.getConnection()) {
            return work.execute(connection);
        }
    }

    public <T> boolean hydrate(String objectType, String objectId, T target) {
        if (objectType == null || objectId == null || target == null || catalog.tables().isEmpty()) {
            return false;
        }
        Optional<AppDdlCatalog.Table> table = catalog.tableForBusinessType(objectType);
        if (table.isEmpty()) {
            return false;
        }
        return hydrate(table.orElseThrow(), objectId, target);
    }

    public <T> Optional<T> find(String objectType, String objectId, Class<T> type) {
        if (objectType == null || objectId == null || type == null || catalog.tables().isEmpty()) {
            return Optional.empty();
        }
        T target = newInstance(type);
        return hydrate(objectType, objectId, target) ? Optional.of(target) : Optional.empty();
    }

    public <T> List<T> findAll(String objectType, Class<T> type) {
        if (objectType == null || type == null || catalog.tables().isEmpty()) {
            return List.of();
        }
        Optional<AppDdlCatalog.Table> table = catalog.tableForBusinessType(objectType);
        if (table.isEmpty()) {
            return List.of();
        }
        return findAll(table.orElseThrow(), type);
    }

    public List<String> findAllObjectIds(String objectType) {
        if (objectType == null || catalog.tables().isEmpty()) {
            return List.of();
        }
        Optional<AppDdlCatalog.Table> table = catalog.tableForBusinessType(objectType);
        if (table.isEmpty()) {
            return List.of();
        }
        return queryObjectIds(table.orElseThrow(), selectIdentityColumnsSql(table.orElseThrow()) + orderBySql(table.orElseThrow()), List.of());
    }

    public <T> List<T> findBy(String objectType, String keyPath, Object keyValue, Class<T> type) {
        if (objectType == null || keyPath == null || type == null || catalog.tables().isEmpty()) {
            return List.of();
        }
        Optional<AppDdlCatalog.Table> table = catalog.tableForBusinessType(objectType);
        if (table.isEmpty()) {
            return List.of();
        }
        Optional<String> column = columnForPath(table.orElseThrow(), keyPath);
        if (column.isEmpty()) {
            return List.of();
        }
        return findBy(table.orElseThrow(), column.orElseThrow(), keyValue, type);
    }

    public List<String> findObjectIdsBy(String objectType, String keyPath, Object keyValue) {
        if (objectType == null || keyPath == null || catalog.tables().isEmpty()) {
            return List.of();
        }
        Optional<AppDdlCatalog.Table> table = catalog.tableForBusinessType(objectType);
        if (table.isEmpty()) {
            return List.of();
        }
        Optional<String> column = columnForPath(table.orElseThrow(), keyPath);
        if (column.isEmpty()) {
            return List.of();
        }
        String sql = selectIdentityColumnsSql(table.orElseThrow())
                + " where " + safeIdentifier(column.orElseThrow(), "APP DDL column") + " = ?"
                + orderBySql(table.orElseThrow());
        return queryObjectIds(table.orElseThrow(), sql, List.of(queryValue(keyValue)));
    }

    public <T> List<T> findBy(String objectType, List<String> keyPaths, List<?> keyValues, Class<T> type) {
        if (objectType == null || keyPaths == null || keyValues == null || keyPaths.size() != keyValues.size()
                || type == null || catalog.tables().isEmpty()) {
            return List.of();
        }
        if (keyPaths.isEmpty()) {
            return findAll(objectType, type);
        }
        Optional<AppDdlCatalog.Table> table = catalog.tableForBusinessType(objectType);
        if (table.isEmpty()) {
            return List.of();
        }
        List<String> columns = new ArrayList<>();
        for (String keyPath : keyPaths) {
            Optional<String> column = columnForPath(table.orElseThrow(), keyPath);
            if (column.isEmpty()) {
                return List.of();
            }
            columns.add(column.orElseThrow());
        }
        return findBy(table.orElseThrow(), columns, keyValues, type);
    }

    public List<String> findObjectIdsBy(String objectType, List<String> keyPaths, List<?> keyValues) {
        if (objectType == null || keyPaths == null || keyValues == null || keyPaths.size() != keyValues.size()
                || catalog.tables().isEmpty()) {
            return List.of();
        }
        if (keyPaths.isEmpty()) {
            return findAllObjectIds(objectType);
        }
        if (keyPaths.size() == 1) {
            return findObjectIdsBy(objectType, keyPaths.get(0), keyValues.get(0));
        }
        Optional<AppDdlCatalog.Table> table = catalog.tableForBusinessType(objectType);
        if (table.isEmpty()) {
            return List.of();
        }
        List<String> columns = new ArrayList<>();
        for (String keyPath : keyPaths) {
            Optional<String> column = columnForPath(table.orElseThrow(), keyPath);
            if (column.isEmpty()) {
                return List.of();
            }
            columns.add(column.orElseThrow());
        }
        List<Object> queryValues = new ArrayList<>();
        for (Object value : keyValues) {
            queryValues.add(queryValue(value));
        }
        String sql = selectIdentityColumnsSql(table.orElseThrow())
                + " where " + whereSql(columns, "APP DDL column")
                + orderBySql(table.orElseThrow());
        return queryObjectIds(table.orElseThrow(), sql, queryValues);
    }

    public Optional<Object> readPlatformColumn(String objectType, Object value, String columnName) {
        if (objectType == null || value == null || columnName == null || catalog.tables().isEmpty()) {
            return Optional.empty();
        }
        Optional<AppDdlCatalog.Table> table = catalog.tableForBusinessType(objectType);
        if (table.isEmpty()) {
            return Optional.empty();
        }
        KeyPredicate keyPredicate = keyPredicateFromValue(table.orElseThrow(), value);
        return readPlatformColumn(table.orElseThrow(), keyPredicate, columnName);
    }

    public Optional<Object> readPlatformColumnByObjectId(String objectType, String objectId, String columnName) {
        if (objectType == null || objectId == null || columnName == null || catalog.tables().isEmpty()) {
            return Optional.empty();
        }
        Optional<AppDdlCatalog.Table> table = catalog.tableForBusinessType(objectType);
        if (table.isEmpty()) {
            return Optional.empty();
        }
        return readPlatformColumn(table.orElseThrow(), keyPredicate(table.orElseThrow(), objectId, null), columnName);
    }

    private Optional<Object> readPlatformColumn(AppDdlCatalog.Table table, KeyPredicate keyPredicate,
                                                String columnName) {
        AppDdlCatalog.Column column = table.columns().stream()
                .filter(item -> columnName.equals(item.name()))
                .findFirst()
                .orElse(null);
        if (column == null || column.objectBacked()
                || keyPredicate.values().size() != table.primaryKeys().size()) {
            return Optional.empty();
        }
        String sql = "select " + safeIdentifier(columnName, "APP DDL platform column")
                + " from " + safeIdentifier(table.name(), "APP DDL table")
                + " where " + whereSql(keyPredicate.columns(), "APP DDL primary key");
        try {
            return read(connection -> {
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    bind(statement, keyPredicate.values());
                    try (ResultSet resultSet = statement.executeQuery()) {
                        if (!resultSet.next()) {
                            return Optional.empty();
                        }
                        Object result = resultSet.getObject(1);
                        if (resultSet.next()) {
                            throw new IllegalStateException("APP DDL table " + table.name()
                                    + " has multiple rows for " + keyPredicate.columns() + ".");
                        }
                        return Optional.ofNullable(result);
                    }
                }
            });
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot read APP DDL platform column "
                    + table.name() + "." + columnName, e);
        }
    }

    private <T> List<T> findAll(AppDdlCatalog.Table table, Class<T> type) {
        return query(table, type, selectAllSql(table), List.of());
    }

    private <T> List<T> findBy(AppDdlCatalog.Table table, String column, Object value, Class<T> type) {
        String sql = selectColumnsSql(table)
                + " where " + safeIdentifier(column, "APP DDL column") + " = ?"
                + orderBySql(table);
        List<Object> values = new ArrayList<>();
        values.add(queryValue(value));
        return query(table, type, sql, values);
    }

    private <T> List<T> findBy(AppDdlCatalog.Table table, List<String> columns, List<?> values, Class<T> type) {
        String sql = selectColumnsSql(table)
                + " where " + whereSql(columns, "APP DDL column")
                + orderBySql(table);
        List<Object> queryValues = new ArrayList<>();
        for (Object value : values) {
            queryValues.add(queryValue(value));
        }
        return query(table, type, sql, queryValues);
    }

    record PhysicalRow(String id, String revision, java.util.Map<String,Object> columns) { }

    private static final int MAX_IN_VALUES = 1000;

    List<PhysicalRow> rows(AppDdlCatalog.Table table, String snapshotTable, List<String> paths,
                           List<?> values, boolean locked, String uniqueRejection) {
        var conditions = new ArrayList<String>();
        var parameters = new ArrayList<Object>();
        for (int i = 0; i < paths.size(); i++) {
            String column = predicateColumn(table, paths.get(i));
            if (values.get(i) == ObjectRepository.NullPredicate.IS_NULL) conditions.add(column + " is null");
            else {
                conditions.add(column + " = ?");
                parameters.add(columnValue(table, paths.get(i), queryValue(values.get(i))));
            }
        }
        try {
            return read(connection -> selectRows(connection, table, snapshotTable, conditions, parameters,
                    table.primaryKeys().stream().map(key -> new RepositoryPredicate.Order(key, false)).toList(),
                    0, locked, uniqueRejection));
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot query APP DDL table " + table.name(), failure);
        }
    }

    private final java.util.concurrent.ConcurrentHashMap<String, String> existsSql = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Whether a row of a version-column table matches the key values; read under lock when asked. It asks the same
     * question as {@link #rows} but fetches no columns: a caller that only needs the row's existence builds no row.
     */
    boolean exists(AppDdlCatalog.Table table, List<String> paths, List<?> values, boolean locked) {
        var parameters = new ArrayList<Object>(paths.size());
        var shape = new StringBuilder(table.name()).append(locked ? "\u0000L" : "\u0000U");
        for (int i = 0; i < paths.size(); i++) {
            shape.append('\u0000').append(paths.get(i));
            parameters.add(columnValue(table, paths.get(i), queryValue(values.get(i))));
        }
        String sql = existsSql.computeIfAbsent(shape.toString(), key -> {
            var conditions = new ArrayList<String>();
            for (String path : paths) conditions.add(predicateColumn(table, path) + " = ?");
            return "select 1 from " + safeIdentifier(table.name(), "APP DDL table") + " p where "
                    + String.join(" and ", conditions) + (locked ? " for update" : "");
        });
        try {
            return read(connection -> {
                try (var statement = connection.prepareStatement(sql)) {
                    bind(statement, parameters);
                    try (var rows = statement.executeQuery()) { return rows.next(); }
                }
            });
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot query APP DDL table " + table.name(), failure);
        }
    }

    private final java.util.concurrent.ConcurrentHashMap<String, String> existingKeysSql = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Which of several keys of a single-column text key exist, in one statement (locked in key order when asked);
     * null when the table's key is not a text column, which the caller answers one key at a time.
     */
    java.util.Set<String> existingKeys(AppDdlCatalog.Table table, List<String> ids, boolean locked) {
        if (table.primaryKeys().size() != 1) return null;
        String key = table.primaryKeys().get(0);
        var keyColumn = table.columns().stream().filter(column -> column.name().equals(key)).findFirst().orElse(null);
        if (keyColumn == null || keyColumn.type() == null) return null;
        String type = keyColumn.type().toUpperCase(java.util.Locale.ROOT);
        if (!(type.startsWith("VARCHAR") || type.startsWith("CHAR"))) return null;
        var sorted = ids.stream().distinct().sorted().toList();
        String sql = existingKeysSql.computeIfAbsent(table.name() + "\u0000" + sorted.size() + (locked ? "L" : "U"), shape -> {
            String column = "p." + safeIdentifier(key, "primary key");
            return "select " + column + " from " + safeIdentifier(table.name(), "APP DDL table") + " p where " + column + " in ("
                    + String.join(", ", Collections.nCopies(sorted.size(), "?")) + ") order by " + column + (locked ? " for update" : "");
        });
        try {
            return read(connection -> {
                try (var statement = connection.prepareStatement(sql)) {
                    bind(statement, new ArrayList<Object>(sorted));
                    var found = new java.util.HashSet<String>();
                    try (var rows = statement.executeQuery()) { while (rows.next()) found.add(rows.getString(1)); }
                    return found;
                }
            });
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot query APP DDL table " + table.name(), failure);
        }
    }

    List<PhysicalRow> rowsWhere(AppDdlCatalog.Table table, String snapshotTable,
                                List<RepositoryPredicate> predicates, int limit, boolean locked) {
        if (predicates.stream().anyMatch(predicate -> predicate.values().isEmpty())) return List.of();
        var orderByColumn = new LinkedHashMap<String, RepositoryPredicate.Order>();
        for (var term : RepositoryPredicate.rangeOrder(predicates)) {
            String column = columnForPath(table, term.path()).orElseThrow();
            orderByColumn.put(column, new RepositoryPredicate.Order(column, term.descending()));
        }
        for (String key : table.primaryKeys()) {
            orderByColumn.putIfAbsent(key, new RepositoryPredicate.Order(key, false));
        }
        var order = List.copyOf(orderByColumn.values());
        var batches = predicateBatches(predicates);
        try {
            return read(connection -> {
                if (batches.size() == 1 && (!locked || limit == 0)) {
                    return selectWhere(connection, table, snapshotTable, batches.getFirst(), order,
                            limit, locked, null);
                }
                // A split or limited locked read selects candidates first. Recheck each row under its lock.
                var candidates = new LinkedHashMap<String, Candidate>();
                var comparator = physicalRowOrder(order);
                for (var batch : batches) {
                    var selected = selectWhere(connection, table, snapshotTable, batch, order,
                            limit, false, null);
                    for (var row : selected) candidates.putIfAbsent(row.id(), new Candidate(row, batch));
                }
                var selected = candidates.values().stream().sorted(Comparator.comparing(Candidate::row, comparator));
                var limited = (limit > 0 ? selected.limit(limit) : selected).toList();
                if (!locked) return limited.stream().map(Candidate::row).toList();
                var result = new ArrayList<PhysicalRow>();
                for (var candidate : limited) {
                    result.addAll(selectWhere(connection, table, snapshotTable, candidate.predicates(),
                            order, 0, true, candidate.row()));
                }
                result.sort(comparator);
                return List.copyOf(result);
            });
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot query APP DDL table " + table.name(), failure);
        }
    }

    private record Candidate(PhysicalRow row, List<RepositoryPredicate> predicates) { }

    private static List<List<RepositoryPredicate>> predicateBatches(List<RepositoryPredicate> predicates) {
        for (int index = 0; index < predicates.size(); index++) {
            var predicate = predicates.get(index);
            if (predicate.condition() != RepositoryPredicate.Condition.IN || predicate.values().size() <= MAX_IN_VALUES) continue;
            var batches = new ArrayList<List<RepositoryPredicate>>();
            for (int start = 0; start < predicate.values().size();) {
                int end = start + Math.min(MAX_IN_VALUES, predicate.values().size() - start);
                var batch = new ArrayList<>(predicates);
                batch.set(index, new RepositoryPredicate(predicate.condition(), predicate.paths(),
                        predicate.values().subList(start, end)));
                batches.add(batch);
                start = end;
            }
            return batches;
        }
        return List.of(predicates);
    }

    private static Comparator<PhysicalRow> physicalRowOrder(List<RepositoryPredicate.Order> columns) {
        return (left, right) -> {
            for (var column : columns) {
                int comparison = column.compareValues(left.columns().get(column.path()), right.columns().get(column.path()));
                if (comparison != 0) return comparison;
            }
            return 0;
        };
    }

    private List<PhysicalRow> selectWhere(Connection connection, AppDdlCatalog.Table table, String snapshotTable,
                                          List<RepositoryPredicate> predicates, List<RepositoryPredicate.Order> order,
                                          int limit, boolean locked, PhysicalRow candidate) throws SQLException {
        var conditions = new ArrayList<String>();
        var parameters = new ArrayList<Object>();
        for (var predicate : predicates) {
            var columns = predicate.paths().stream().map(path -> predicateColumn(table, path)).toList();
            var values = predicate.values().stream().map(this::queryValue).toList();
            String first = columns.getFirst();
            switch (predicate.condition()) {
                case EQ -> {
                    conditions.add(first + " = ?");
                    parameters.add(values.getFirst());
                }
                case IN -> {
                    conditions.add(first + " in (" + String.join(", ", Collections.nCopies(values.size(), "?")) + ")");
                    parameters.addAll(values);
                }
                case GT, GE, LT, LE -> conditions.add(rangeSql(columns, values, predicate.condition(), 0, parameters));
            }
        }
        if (candidate != null) {
            for (String key : table.primaryKeys()) {
                conditions.add("p." + safeIdentifier(key, "primary key") + " = ?");
                parameters.add(candidate.columns().get(key));
            }
        }
        return selectRows(connection, table, snapshotTable, conditions, parameters, order, limit, locked, null);
    }

    private static String rangeSql(List<String> columns, List<?> values, RepositoryPredicate.Condition condition,
                                   int index, List<Object> parameters) {
        String column = columns.get(index);
        Object value = values.get(index);
        String strict = condition == RepositoryPredicate.Condition.GT || condition == RepositoryPredicate.Condition.GE ? ">" : "<";
        parameters.add(value);
        if (index == columns.size() - 1) {
            String inclusive = condition == RepositoryPredicate.Condition.GE || condition == RepositoryPredicate.Condition.LE ? "=" : "";
            return column + " " + strict + inclusive + " ?";
        }
        parameters.add(value);
        return "(" + column + " " + strict + " ? or (" + column + " = ? and "
                + rangeSql(columns, values, condition, index + 1, parameters) + "))";
    }

    private String predicateColumn(AppDdlCatalog.Table table, String path) {
        return "p." + safeIdentifier(columnForPath(table, path).orElseThrow(), "APP DDL column");
    }

    /** The statement text of one select shape; identifiers are validated once when the shape is first built. */
    private record SelectShape(String table, String snapshotTable, List<String> conditions,
                               List<RepositoryPredicate.Order> order, int limit, boolean locked) { }

    /**
     * Result positions of one statement, resolved through the driver's own label lookup on its first result: the
     * statement text fixes the projection, so later executions read by position instead of re-resolving labels and
     * fetching result metadata (on H2 that metadata call runs an extra {@code CALL DATABASE()} per read).
     */
    private record ColumnPlan(int[] keys, int[] columns, int[] performers, int revision) { }

    private final java.util.concurrent.ConcurrentHashMap<SelectShape, String> selectSql = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<String, ColumnPlan> columnPlans = new java.util.concurrent.ConcurrentHashMap<>();

    private List<PhysicalRow> selectRows(Connection connection, AppDdlCatalog.Table table, String snapshotTable,
                                          List<String> conditions, List<Object> predicateValues, List<RepositoryPredicate.Order> order,
                                          int limit, boolean locked, String uniqueRejection) throws SQLException {
        var parameters = new ArrayList<Object>();
        var role = catalog.roleStorage().get(table.businessType());
        boolean linked = role != null && !role.performerTable().isBlank();
        if (linked) {
            for (var performer : role.performers()) {
                parameters.add(role.type());
                parameters.add(performer.slot());
            }
        }
        if (!table.versioned()) parameters.add(table.businessType());
        parameters.addAll(predicateValues);
        String sql = selectSql.computeIfAbsent(new SelectShape(table.name(), snapshotTable, List.copyOf(conditions),
                List.copyOf(order), limit, locked), shape -> selectSql(table, snapshotTable, conditions, order, limit, locked));
        try (var statement = connection.prepareStatement(sql)) {
            if (uniqueRejection != null) statement.setMaxRows(2);
            else if (limit > 0) statement.setMaxRows(limit);
            bind(statement, parameters);
            var result = new ArrayList<PhysicalRow>();
            try (var rows = statement.executeQuery()) {
                ColumnPlan plan = null;
                var tableColumns = table.columns();
                var keyNames = table.primaryKeys();
                while (rows.next()) {
                    if (uniqueRejection != null && !result.isEmpty()) throw new NonUniqueReadRejection(uniqueRejection);
                    if (plan == null) plan = columnPlan(sql, rows, table, role);
                    var identity = new ArrayList<Object>(plan.keys().length);
                    for (int index : plan.keys()) identity.add(rows.getObject(index));
                    var columns = new LinkedHashMap<String, Object>();
                    for (int i = 0; i < plan.columns().length; i++) {
                        var column = tableColumns.get(i);
                        columns.put(column.name(), "CLOB".equalsIgnoreCase(column.type())
                                ? rows.getString(plan.columns()[i]) : rows.getObject(plan.columns()[i]));
                    }
                    if (role != null) for (int i = 0; i < plan.performers().length; i++) {
                        columns.put(JdbcRoleRelationshipStore.column(role.performers().get(i).slot()),
                                rows.getString(plan.performers()[i]));
                    }
                    String revision = rows.getString(plan.revision());
                    result.add(new PhysicalRow(keyNames.isEmpty() ? null : objectId(identity),
                            revision == null ? "0" : revision, columns));
                }
            }
            return result;
        }
    }

    private ColumnPlan columnPlan(String sql, ResultSet rows, AppDdlCatalog.Table table,
                                  AppDdlCatalog.RoleStorage role) throws SQLException {
        var cached = columnPlans.get(sql);
        if (cached != null) return cached;
        var keys = new int[table.primaryKeys().size()];
        for (int i = 0; i < keys.length; i++) keys[i] = rows.findColumn(table.primaryKeys().get(i));
        var columns = new int[table.columns().size()];
        for (int i = 0; i < columns.length; i++) columns[i] = rows.findColumn(table.columns().get(i).name());
        var performers = new int[role == null ? 0 : role.performers().size()];
        for (int i = 0; i < performers.length; i++) {
            String column = JdbcRoleRelationshipStore.column(role.performers().get(i).slot());
            performers[i] = rows.findColumn(role.performerTable().isBlank() ? column : "link_" + role.performers().get(i).slot());
        }
        var plan = new ColumnPlan(keys, columns, performers, table.versioned()
                ? rows.findColumn(AppDdlCatalog.Table.VERSION_COLUMN) : rows.getMetaData().getColumnCount());
        columnPlans.putIfAbsent(sql, plan);
        return plan;
    }

    private String selectSql(AppDdlCatalog.Table table, String snapshotTable, List<String> conditions,
                             List<RepositoryPredicate.Order> order, int limit, boolean locked) {
        var role = catalog.roleStorage().get(table.businessType());
        var projections = new ArrayList<String>();
        if (role != null && !role.performerTable().isBlank()) {
            for (var performer : role.performers()) {
                projections.add("(select link.performer_key from " + safeIdentifier(role.performerTable(), "performer table")
                        + " link where link.role_type=? and link.performer_type=? and link.role_id=p."
                        + safeIdentifier(role.primaryKey(), "role key") + ") as "
                        + safeIdentifier("link_" + performer.slot(), "performer column"));
            }
        }
        var keys = table.primaryKeys().stream().map(key -> "cast(p." + safeIdentifier(key, "primary key")
                + " as varchar)").toList();
        String match = keys.isEmpty() ? "1 = 0" : keys.size() == 1 ? "s.object_id = " + keys.get(0)
                : "s.composite_key = " + keys.stream().map(key -> "replace(replace(" + key
                + ",'%','%25'),'|','%7C')").collect(java.util.stream.Collectors.joining(" || '|' || "));
        String orderSql = order.isEmpty() ? "" : " order by " + order.stream()
                .map(column -> "p." + safeIdentifier(column.path(), "order column") + (column.descending() ? " desc" : ""))
                .collect(java.util.stream.Collectors.joining(", "));
        // The scalar projection cannot add, remove or lock a physical candidate.
        String revision = table.versioned() ? ""
                : ", (select s.revision_token from " + snapshotTable
                + " s where s.object_type = ? and " + match + ")";
        return "select p.*" + (projections.isEmpty() ? "" : ", " + String.join(", ", projections))
                + revision + " from "
                + safeIdentifier(table.name(), "APP DDL table") + " p"
                + (conditions.isEmpty() ? "" : " where " + String.join(" and ", conditions))
                + orderSql + (limit > 0 ? " fetch first " + limit + " rows only" : "")
                + (locked ? " for update" : "");
    }

    void populate(AppDdlCatalog.Table table, PhysicalRow row, Object target) {
        for (var column : table.columns()) {
            Object value = row.columns().get(column.name());
            if (column.json(table))
                ParticipantSnapshotJson.hydrate(target, column.name(), (String)value);
            else writeColumnValue(target, column.name(), value);
        }
    }

    private <T> T readRow(AppDdlCatalog.Table table, Class<T> type, ResultSet row) throws SQLException {
        T target = newInstance(type);
        for (var column : table.columns()) {
            if (column.json(table))
                ParticipantSnapshotJson.hydrate(target, column.name(), row.getString(column.name()));
            else writeColumnValue(target, column.name(), row.getObject(column.name()));
        }
        return target;
    }

    private <T> List<T> query(AppDdlCatalog.Table table, Class<T> type, String sql, List<Object> values) {
        try {
            return read(connection -> {
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    bind(statement, values);
                    try (ResultSet resultSet = statement.executeQuery()) {
                        List<T> results = new ArrayList<>();
                        while (resultSet.next()) {
                            results.add(readRow(table, type, resultSet));
                        }
                        return List.copyOf(results);
                    }
                }
            });
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot query APP DDL table " + table.name(), e);
        }
    }

    private List<String> queryObjectIds(AppDdlCatalog.Table table, String sql, List<Object> values) {
        if (table.primaryKeys().isEmpty()) {
            return List.of();
        }
        try {
            return read(connection -> {
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    bind(statement, values);
                    try (ResultSet resultSet = statement.executeQuery()) {
                        List<String> results = new ArrayList<>();
                        while (resultSet.next()) {
                            List<Object> keyValues = new ArrayList<>();
                            for (String primaryKey : table.primaryKeys()) {
                                Object value = resultSet.getObject(primaryKey);
                                if (value == null) {
                                    keyValues.clear();
                                    break;
                                }
                                keyValues.add(value);
                            }
                            if (keyValues.size() == table.primaryKeys().size()) {
                                results.add(objectId(keyValues));
                            }
                        }
                        return List.copyOf(results);
                    }
                }
            });
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot query APP DDL table " + table.name(), e);
        }
    }

    private String objectId(List<Object> keyValues) {
        if (keyValues.size() == 1) {
            return String.valueOf(keyValues.get(0));
        }
        return CompositeObjectId.encode(keyValues);
    }

    private <T> boolean hydrate(AppDdlCatalog.Table table, String objectId, T target) {
        KeyPredicate keyPredicate = keyPredicate(table, objectId, target);
        if (keyPredicate.values().isEmpty()) {
            return false;
        }
        try {
            return read(connection -> {
                try (PreparedStatement statement = connection.prepareStatement(selectSql(table, keyPredicate))) {
                    bind(statement, keyPredicate.values());
                    try (ResultSet resultSet = statement.executeQuery()) {
                        if (!resultSet.next()) {
                            return false;
                        }
                        for (AppDdlCatalog.Column column : table.columns()) {
                            if (column.json(table))
                                ParticipantSnapshotJson.hydrate(target, column.name(), resultSet.getString(column.name()));
                            else writeColumnValue(target, column.name(), resultSet.getObject(column.name()));
                        }
                        if (resultSet.next()) {
                            throw new IllegalStateException("APP DDL table " + table.name()
                                    + " has multiple rows for " + keyPredicate.columns() + ".");
                        }
                        return true;
                    }
                }
            });
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot hydrate APP DDL table " + table.name(), e);
        }
    }

    KeyPredicate keyPredicate(AppDdlCatalog.Table table, String objectId, Object target) {
        if (table.primaryKeys().isEmpty()) {
            return new KeyPredicate(List.of(), List.of());
        }
        if (table.primaryKeys().size() == 1) {
            return new KeyPredicate(List.of(table.primaryKeys().get(0)), List.of(objectId));
        }
        List<String> encodedValues = CompositeObjectId.decode(objectId, table.primaryKeys().size());
        if (!encodedValues.isEmpty()) {
            return new KeyPredicate(List.copyOf(table.primaryKeys()), List.copyOf(encodedValues));
        }
        List<String> columns = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        if (target == null) return new KeyPredicate(columns, values);
        for (String primaryKey : table.primaryKeys()) {
            Object value = readColumnValue(target, primaryKey);
            if (value != null) {
                columns.add(primaryKey);
                values.add(value);
            }
        }
        return new KeyPredicate(List.copyOf(columns), List.copyOf(values));
    }

    private KeyPredicate keyPredicateFromValue(AppDdlCatalog.Table table, Object value) {
        if (table.primaryKeys().isEmpty()) {
            return new KeyPredicate(List.of(), List.of());
        }
        List<String> columns = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        for (String primaryKey : table.primaryKeys()) {
            Object primaryKeyValue = readColumnValue(value, primaryKey);
            if (primaryKeyValue != null) {
                columns.add(primaryKey);
                values.add(primaryKeyValue);
            }
        }
        return new KeyPredicate(List.copyOf(columns), List.copyOf(values));
    }

    private String selectSql(AppDdlCatalog.Table table, KeyPredicate keyPredicate) {
        List<String> columns = new ArrayList<>();
        for (AppDdlCatalog.Column column : table.columns()) {
            columns.add(safeIdentifier(column.name(), "APP DDL column"));
        }
        List<String> where = new ArrayList<>();
        where.add(whereSql(keyPredicate.columns(), "APP DDL primary key"));
        return "select " + String.join(", ", columns)
                + " from " + safeIdentifier(table.name(), "APP DDL table")
                + " where " + String.join(" and ", where);
    }

    private String whereSql(List<String> columns, String label) {
        List<String> where = new ArrayList<>();
        for (String column : columns) {
            where.add(safeIdentifier(column, label) + " = ?");
        }
        return String.join(" and ", where);
    }

    private String selectAllSql(AppDdlCatalog.Table table) {
        return selectColumnsSql(table) + orderBySql(table);
    }

    private String selectIdentityColumnsSql(AppDdlCatalog.Table table) {
        if (table.primaryKeys().isEmpty()) {
            // queryObjectIds returns before preparing SQL for a table without keys.
            return selectColumnsSql(table);
        }
        List<String> keys = new ArrayList<>();
        for (String key : table.primaryKeys()) {
            keys.add(safeIdentifier(key, "APP DDL primary key"));
        }
        return "select " + String.join(", ", keys)
                + " from " + safeIdentifier(table.name(), "APP DDL table");
    }

    private String selectColumnsSql(AppDdlCatalog.Table table) {
        List<String> columns = new ArrayList<>();
        for (AppDdlCatalog.Column column : table.columns()) {
            columns.add(safeIdentifier(column.name(), "APP DDL column"));
        }
        return "select " + String.join(", ", columns)
                + " from " + safeIdentifier(table.name(), "APP DDL table");
    }

    private String orderBySql(AppDdlCatalog.Table table) {
        if (table.primaryKeys().isEmpty()) {
            return "";
        }
        List<String> orderBy = new ArrayList<>();
        for (String primaryKey : table.primaryKeys()) {
            orderBy.add(safeIdentifier(primaryKey, "APP DDL primary key"));
        }
        return " order by " + String.join(", ", orderBy);
    }

    Optional<String> columnForPath(AppDdlCatalog.Table table, String keyPath) {
        // Query plans use logical private identities; APP columns contain the configured key name.
        if (keyPath.equals("@storageIdentity") || keyPath.endsWith(".@storageIdentity")) {
            String prefix = keyPath.substring(0, keyPath.length() - "@storageIdentity".length()).replace('.', '_');
            var matches = new java.util.LinkedHashSet<String>();
            for (var owner : catalog.roleStorage().values()) {
                if (!owner.independent()) continue;
                if (prefix.isEmpty() && !owner.type().equals(table.businessType())) continue;
                String candidate = normalized(prefix + owner.primaryKey());
                for (var column : table.columns())
                    if (normalized(column.name()).equals(candidate)) matches.add(column.name());
            }
            if (matches.size() == 1) return Optional.of(matches.iterator().next());
            if (matches.size() > 1) throw new IllegalStateException("PERSISTENCE_QUERY_IDENTITY_COLUMN_AMBIGUOUS");
        }
        String normalizedPath = normalized(keyPath);
        String normalizedColumnPath = normalized(keyPath.replace(".", "_"));
        for (AppDdlCatalog.Column column : table.columns()) {
            String normalizedColumn = normalized(column.name());
            if (normalizedColumn.equals(normalizedPath) || normalizedColumn.equals(normalizedColumnPath)) {
                return Optional.of(column.name());
            }
        }
        return Optional.empty();
    }

    /** Binds a textual identity to an integral key column as a number: strict databases reject integer = varchar. */
    private Object columnValue(AppDdlCatalog.Table table, String path, Object value) {
        if (!(value instanceof String text)) return value;
        String name = columnForPath(table, path).orElse(null);
        if (name == null) return value;
        for (var column : table.columns()) {
            if (!column.name().equals(name)) continue;
            String type = column.type() == null ? "" : column.type().toUpperCase(java.util.Locale.ROOT);
            try {
                if (type.equals("INTEGER") || type.equals("INT") || type.equals("SMALLINT")) return Integer.valueOf(text.trim());
                if (type.equals("BIGINT")) return Long.valueOf(text.trim());
            } catch (NumberFormatException notNumeric) {
                return value;
            }
            return value;
        }
        return value;
    }

    private Object queryValue(Object value) {
        if (value instanceof WireMappedEnum mapped) {
            return mapped.getValue();
        }
        if (value instanceof Enum<?> enumValue) {
            return enumValue.name();
        }
        return value;
    }

    private void bind(PreparedStatement statement, List<Object> values) throws SQLException {
        for (int i = 0; i < values.size(); i++) {
            statement.setObject(i + 1, values.get(i));
        }
    }

    private Object readColumnValue(Object value, String columnName) {
        Object directValue = readProperty(value, columnName);
        if (directValue != null || !columnName.contains("_")) {
            return directValue;
        }
        String[] segments = columnName.split("_");
        Object current = value;
        for (String segment : segments) {
            current = readProperty(current, segment);
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    private Object readProperty(Object value, String propertyName) {
        Property property = findReadableProperty(value.getClass(), propertyName);
        if (property == null) {
            return null;
        }
        return property.read(value);
    }

    private void writeColumnValue(Object target, String columnName, Object value) {
        if (target == null) {
            return;
        }
        if (writeProperty(target, columnName, value) || !columnName.contains("_")) {
            return;
        }
        String[] segments = columnName.split("_");
        Object current = target;
        for (int i = 0; i < segments.length - 1; i++) {
            if (ParticipantPlatformKeys.restore(current,String.join("_",java.util.Arrays.copyOfRange(segments,i,segments.length)),value,catalog)) return;
            current = value == null ? readProperty(current, segments[i]) : readOrCreateNestedProperty(current, segments[i]);
            if (current == null) {
                return;
            }
        }
        writeProperty(current, segments[segments.length - 1], value);
    }

    private Object readOrCreateNestedProperty(Object value, String propertyName) {
        Property property = findReadableProperty(value.getClass(), propertyName);
        if (property == null) {
            return null;
        }
        Object nested = property.read(value);
        if (nested != null) {
            return nested;
        }
        Class<?> propertyType = property.type();
        if (propertyType == null) {
            return null;
        }
        try {
            Object created = propertyType.getDeclaredConstructor().newInstance();
            return writeProperty(value, propertyName, created) ? created : null;
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    private boolean writeProperty(Object value, String propertyName, Object propertyValue) {
        WritableProperty property = findWritableProperty(value.getClass(), propertyName);
        if (property == null) {
            return ParticipantPlatformKeys.restore(value,propertyName,propertyValue,catalog);
        }
        Object converted = convert(propertyValue, property.type());
        if (converted == null) converted = com.servpp.service.numeric.NumericDefaults.zero(property.type());
        property.write(value, converted);
        return true;
    }

    private final com.servpp.service.runtime.ClassMemo<Property> readableProperties = new com.servpp.service.runtime.ClassMemo<>();
    private final com.servpp.service.runtime.ClassMemo<WritableProperty> writableProperties = new com.servpp.service.runtime.ClassMemo<>();

    private Property findReadableProperty(Class<?> type, String propertyName) {
        return readableProperties.get(type, propertyName, name -> lookupReadableProperty(type, name));
    }

    private Property lookupReadableProperty(Class<?> type, String propertyName) {
        for (Method method : type.getMethods()) {
            if (method.getParameterCount() == 0 && methodNameMatches(method.getName(), propertyName)) {
                return new MethodProperty(method);
            }
        }
        Field field = findField(type, propertyName);
        return field == null ? null : new FieldProperty(field);
    }

    private WritableProperty findWritableProperty(Class<?> type, String propertyName) {
        return writableProperties.get(type, propertyName, name -> lookupWritableProperty(type, name));
    }

    private WritableProperty lookupWritableProperty(Class<?> type, String propertyName) {
        for (Method method : type.getMethods()) {
            if (method.getParameterCount() == 1 && setterNameMatches(method.getName(), propertyName)) {
                return new MethodWritableProperty(method);
            }
        }
        Field field = findField(type, propertyName);
        return field == null ? null : new FieldProperty(field);
    }

    private Field findField(Class<?> type, String propertyName) {
        Class<?> current = type;
        while (current != null && current != Object.class) {
            for (Field field : current.getDeclaredFields()) {
                if (propertyMatches(field.getName(), propertyName)) {
                    field.setAccessible(true);
                    return field;
                }
            }
            current = current.getSuperclass();
        }
        return null;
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

    private boolean setterNameMatches(String methodName, String propertyName) {
        return methodName.startsWith("set")
                && methodName.length() > 3
                && propertyMatches(methodName.substring(3), propertyName);
    }

    private boolean propertyMatches(String actual, String expected) {
        return normalized(actual).equals(normalized(expected));
    }

    private String normalized(String value) {
        return value == null ? "" : value.replace("_", "").replace(".", "").toLowerCase(Locale.ROOT);
    }

    private Object convert(Object value, Class<?> targetType) {
        if (value == null || targetType == null || targetType.isInstance(value)) {
            return value;
        }
        if (targetType == java.time.LocalDate.class && value instanceof java.sql.Date date) return date.toLocalDate();
        if (targetType == java.time.Instant.class && value instanceof java.sql.Timestamp time) return time.toInstant();
        if (targetType == java.time.LocalDateTime.class && value instanceof java.sql.Timestamp time) return time.toLocalDateTime();
        if (targetType == String.class) {
            return value.toString();
        }
        if (targetType == java.math.BigDecimal.class && (value instanceof Number || value instanceof String)) {
            return new java.math.BigDecimal(value.toString());
        }
        if (targetType == java.math.BigInteger.class && (value instanceof Number || value instanceof String)) {
            return new java.math.BigDecimal(value.toString()).toBigIntegerExact();
        }
        if ((targetType == int.class || targetType == Integer.class) && value instanceof Number number) {
            return number.intValue();
        }
        if ((targetType == long.class || targetType == Long.class) && value instanceof Number number) {
            return number.longValue();
        }
        if ((targetType == double.class || targetType == Double.class) && value instanceof Number number) {
            return number.doubleValue();
        }
        if ((targetType == float.class || targetType == Float.class) && value instanceof Number number) {
            return number.floatValue();
        }
        if ((targetType == boolean.class || targetType == Boolean.class) && value instanceof Boolean) {
            return value;
        }
        if (value instanceof String enumName && WireMappedEnum.class.isAssignableFrom(targetType)) {
            return ENUM_MAPPER.convertValue(enumName, targetType);
        }
        if (targetType.isEnum() && value instanceof String enumName) {
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object converted = Enum.valueOf((Class<? extends Enum>) targetType, enumName);
            return converted;
        }
        return value;
    }

    <T> T newInstance(Class<T> type) {
        try {
            return type.getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot instantiate APP DDL object type " + type.getName(), e);
        }
    }

    private String safeIdentifier(String identifier, String label) {
        if (!SqlIdentifiers.simple(identifier)) {
            throw new IllegalArgumentException(label + " is not a safe SQL identifier: " + identifier);
        }
        return SqlIdentifiers.render(identifier);
    }

    private interface Property {
        Object read(Object target);

        Class<?> type();
    }

    private interface WritableProperty {
        void write(Object target, Object value);

        Class<?> type();
    }

    record KeyPredicate(List<String> columns, List<Object> values) {
    }

    private record MethodProperty(Method method) implements Property {
        @Override
        public Object read(Object target) {
            try {
                return method.invoke(target);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Cannot read " + method.getName()
                        + " from " + target.getClass().getName(), e);
            }
        }

        @Override
        public Class<?> type() {
            return method.getReturnType();
        }
    }

    private record MethodWritableProperty(Method method, com.servpp.service.runtime.FastAccess.Setter access) implements WritableProperty {
        MethodWritableProperty(Method method) { this(method, com.servpp.service.runtime.FastAccess.setter(method)); }

        @Override
        public void write(Object target, Object value) {
            try {
                access.set(target, value);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Cannot write " + method.getName()
                        + " on " + target.getClass().getName(), e);
            }
        }

        @Override
        public Class<?> type() {
            return method.getParameterTypes()[0];
        }
    }

    private record FieldProperty(Field field) implements Property, WritableProperty {
        @Override
        public Object read(Object target) {
            try {
                return field.get(target);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Cannot read " + field.getName()
                        + " from " + target.getClass().getName(), e);
            }
        }

        @Override
        public void write(Object target, Object value) {
            try {
                field.set(target, value);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Cannot write " + field.getName()
                        + " on " + target.getClass().getName(), e);
            }
        }

        @Override
        public Class<?> type() {
            return field.getType();
        }
    }
}
