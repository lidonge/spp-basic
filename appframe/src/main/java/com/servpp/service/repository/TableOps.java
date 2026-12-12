package com.servpp.service.repository;

import com.servpp.service.jdbc.JdbcTransactionScope;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The stored form of one APP table. The generator emits one final subclass per table (NGR, docs/ngr/extension-points.md
 * S3): its constants (names, key columns, SQL fragments) and its typed accessors (one switch case per column, no
 * reflection). Everything else here is the per-request data handling of a row: statements run on the connection of the
 * open transaction, values go through {@link RowValues}.
 */
public abstract class TableOps {
    /** One stored row: identity, physical revision (version column or snapshot token) and the column values by name. */
    public record Row(String id, String revision, Map<String, Object> columns) { }
    public record KeyPredicate(List<String> columns, List<Object> values) { }
    /** Performer link of a role table: the slots whose identities the role carries. */
    public record Role(String type, String primaryKey, boolean independent, String performerTable, List<String> slots) { }
    /** An independent-identity role table: its type and key column name (resolves {@code @storageIdentity} paths). */
    public record Owner(String type, String primaryKey) { }

    protected static final String VERSION_COLUMN = "spp_version";
    private DataSource dataSource;
    private NativeUpdateExecutor updates = NativeUpdateExecutor.jdbc();

    /** Business type to the lower-cased single platform key columns of its table (an independent identity is a platform key). */
    private static final java.util.concurrent.ConcurrentHashMap<String, Set<String>> PLATFORM_KEYS = new java.util.concurrent.ConcurrentHashMap<>();

    /** Stands for the snapshot table name (PHY) in the emitted select of a table without a version column. */
    public static final String SNAPSHOT_TABLE = "{snapshot}";
    private static final int BY_KEY = 0, BY_KEY_LOCKED = 1, ALL = 2;
    private String[] selects;

    public final TableOps attach(DataSource dataSource, NativeUpdateExecutor updates, String snapshotTable) {
        this.dataSource = dataSource;
        this.updates = updates == null ? NativeUpdateExecutor.jdbc() : updates;
        String[] emitted = selects();
        selects = new String[emitted.length];
        for (int i = 0; i < emitted.length; i++) selects[i] = emitted[i].replace(SNAPSHOT_TABLE, snapshotTable);
        var keys = new java.util.HashSet<String>();
        for (String key : platformKeys()) keys.add(key.toLowerCase(Locale.ROOT));
        PLATFORM_KEYS.put(businessType(), keys);
        return this;
    }

    /** The emitted selects of the fixed shapes: by primary key, by primary key for update, all rows (key order). */
    protected abstract String[] selects();

    /** The key columns that are APP-only identities, for a table with a single key (else none). */
    protected abstract String[] platformKeys();

    private static Optional<String> platformRead(Object participant, String column) {
        if (participant == null) return Optional.empty();
        String type = participant.getClass().getSimpleName();
        String identity = null;
        if (participant instanceof Map<?, ?> facts) {
            if (!(facts.get(ParticipantStoredIdentities.MARKER) instanceof Map<?, ?> stored)
                    || !(stored.get("type") instanceof String storedType)
                    || !(stored.get("id") instanceof String storedId)) return Optional.empty();
            type = storedType;
            identity = storedId;
        }
        var keys = PLATFORM_KEYS.get(type);
        if (keys == null || !keys.contains(column.toLowerCase(Locale.ROOT))) return Optional.empty();
        return identity == null ? RepositoryParticipantSnapshots.objectIdentity(participant, type) : Optional.of(identity);
    }

    private static Object factProperty(Map<?, ?> facts, String name) {
        var platform = platformRead(facts, name);
        if (platform.isPresent()) return platform.get();
        for (var entry : facts.entrySet())
            if (entry.getKey() instanceof String key && normalized(key).equals(normalized(name))) return entry.getValue();
        return null;
    }

    /** The fact of a column in a stored-facts map: the property of that name, else the underscore path through nested facts. */
    protected static Object factOf(Map<?, ?> facts, String column) {
        Object direct = factProperty(facts, column);
        if (direct != null || !column.contains("_")) return direct;
        String[] segments = column.split("_");
        Object current = facts;
        for (int i = 0; i < segments.length; i++) {
            var platform = platformRead(current, String.join("_", java.util.Arrays.copyOfRange(segments, i, segments.length)));
            if (platform.isPresent()) return platform.get();
            if (!(current instanceof Map<?, ?> map)) return null;
            current = factProperty(map, segments[i]);
            if (current == null) return null;
        }
        return current;
    }

    // ----- generated constants and typed accessors

    public abstract String businessType();
    public abstract String name();
    public abstract boolean versioned();
    protected abstract String[] columns();
    protected abstract String[] types();
    protected abstract boolean[] objectBacked();
    protected abstract boolean[] json();
    protected abstract String[] keys();
    protected abstract Role role();
    protected abstract Owner[] owners();
    protected abstract String[] normalizedColumns();
    /** The value a column holds on the model, as {@code readColumnValue} gave it; null when the model has no such fact. */
    protected abstract Object read(Object model, int column);
    /** Sets the column's fact on the model; a column without a fact on the model is ignored. */
    protected abstract void write(Object model, int column, Object value);
    public abstract Object create();
    /** The emitted DDL of the table (create, version column, indexes, performer-link table), portable or for PostgreSQL. */
    public abstract String[] ddl(boolean postgres);

    /** Runs the emitted DDL of {@code tables} on {@code dataSource} (start-up schema creation, idempotent statements). */
    public static void createTables(DataSource dataSource, java.util.Collection<? extends TableOps> tables) {
        if (tables.isEmpty()) return;
        try (Connection connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            boolean postgres = SqlDialect.isPostgres(connection);
            for (TableOps table : tables) for (String ddl : table.ddl(postgres)) statement.execute(ddl);
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot create APP DDL repository tables", e);
        }
    }

    /** The primary key columns, in key order. */
    public final List<String> keyColumns() { return List.of(keys()); }

    /** True when {@code column} is a platform column: stored but not a fact of the model. */
    public final boolean platformColumn(String column) {
        for (int i = 0; i < columns().length; i++) if (columns()[i].equals(column)) return !objectBacked()[i];
        return false;
    }
    public abstract Class<?> modelClass();

    // ----- row reads

    private <T> T read(JdbcTransactionScope.JdbcWork<T> work) throws SQLException {
        var enlisted = JdbcTransactionScope.currentConnection(dataSource);
        if (enlisted.isPresent()) return work.execute(enlisted.get());
        try (Connection connection = dataSource.getConnection()) {
            return work.execute(connection);
        }
    }

    public final Optional<String> columnForPath(String keyPath) {
        if (keyPath.equals("@storageIdentity") || keyPath.endsWith(".@storageIdentity")) {
            String prefix = keyPath.substring(0, keyPath.length() - "@storageIdentity".length()).replace('.', '_');
            var matches = new java.util.LinkedHashSet<String>();
            for (var owner : owners()) {
                if (prefix.isEmpty() && !owner.type().equals(businessType())) continue;
                String candidate = normalized(prefix + owner.primaryKey());
                for (int i = 0; i < columns().length; i++)
                    if (normalizedColumns()[i].equals(candidate)) matches.add(columns()[i]);
            }
            if (matches.size() == 1) return Optional.of(matches.iterator().next());
            if (matches.size() > 1) throw new IllegalStateException("PERSISTENCE_QUERY_IDENTITY_COLUMN_AMBIGUOUS");
        }
        String normalizedPath = normalized(keyPath);
        for (int i = 0; i < columns().length; i++)
            if (normalizedColumns()[i].equals(normalizedPath)) return Optional.of(columns()[i]);
        return Optional.empty();
    }

    private static String normalized(String value) {
        return value == null ? "" : value.replace("_", "").replace(".", "").toLowerCase(Locale.ROOT);
    }

    private int index(String column) {
        for (int i = 0; i < columns().length; i++) if (columns()[i].equals(column)) return i;
        return -1;
    }

    private static String identifier(String name) {
        if (!SqlIdentifiers.simple(name)) throw new IllegalArgumentException("APP DDL name is not a safe SQL identifier: " + name);
        return SqlIdentifiers.render(name);
    }

    /** Binds a textual identity to an integral key column as a number: strict databases reject integer = varchar. */
    private Object columnValue(String path, Object value) {
        if (!(value instanceof String text)) return value;
        String name = columnForPath(path).orElse(null);
        if (name == null) return value;
        int i = index(name);
        String type = types()[i] == null ? "" : types()[i].toUpperCase(Locale.ROOT);
        try {
            if (type.equals("INTEGER") || type.equals("INT") || type.equals("SMALLINT")) return Integer.valueOf(text.trim());
            if (type.equals("BIGINT")) return Long.valueOf(text.trim());
        } catch (NumberFormatException notNumeric) {
            return value;
        }
        return value;
    }

    private String predicateColumn(String path) {
        return "p." + identifier(columnForPath(path).orElseThrow());
    }

    public final List<Row> rows(String snapshotTable, List<String> paths, List<?> values, boolean locked, String uniqueRejection) {
        var conditions = new ArrayList<String>();
        var parameters = new ArrayList<Object>();
        for (int i = 0; i < paths.size(); i++) {
            String column = predicateColumn(paths.get(i));
            if (values.get(i) == ObjectRepository.NullPredicate.IS_NULL) conditions.add(column + " is null");
            else {
                conditions.add(column + " = ?");
                parameters.add(columnValue(paths.get(i), RowValues.query(values.get(i))));
            }
        }
        try {
            return read(connection -> selectRows(connection, snapshotTable, conditions, parameters,
                    java.util.Arrays.stream(keys()).map(key -> new RepositoryPredicate.Order(key, false)).toList(),
                    0, locked, uniqueRejection));
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot query APP DDL table " + name(), failure);
        }
    }

    /** The row of a primary key (the key values in key order), read with the emitted select of that shape. */
    public final List<Row> rowsByKey(List<?> keyValues, boolean locked) {
        var parameters = new ArrayList<Object>(keyValues.size());
        for (int i = 0; i < keyValues.size(); i++) parameters.add(columnValue(keys()[i], RowValues.query(keyValues.get(i))));
        return select(selects[locked ? BY_KEY_LOCKED : BY_KEY], parameters, 0, null);
    }

    /** Every row of the table, in key order, with the emitted select. */
    public final List<Row> allRows() {
        return select(selects[ALL], List.of(), 0, null);
    }

    private List<Row> select(String sql, List<Object> predicateValues, int limit, String uniqueRejection) {
        try {
            return read(connection -> selectRows(connection, sql, predicateValues, limit, uniqueRejection));
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot query APP DDL table " + name(), failure);
        }
    }

    private static final int MAX_IN_VALUES = 1000;
    private record Candidate(Row row, List<RepositoryPredicate> predicates) { }

    public final List<Row> rowsWhere(String snapshotTable, List<RepositoryPredicate> predicates, int limit, boolean locked) {
        if (predicates.stream().anyMatch(predicate -> predicate.values().isEmpty())) return List.of();
        var orderByColumn = new LinkedHashMap<String, RepositoryPredicate.Order>();
        for (var term : RepositoryPredicate.rangeOrder(predicates)) {
            String column = columnForPath(term.path()).orElseThrow();
            orderByColumn.put(column, new RepositoryPredicate.Order(column, term.descending()));
        }
        for (String key : keys()) orderByColumn.putIfAbsent(key, new RepositoryPredicate.Order(key, false));
        var order = List.copyOf(orderByColumn.values());
        var batches = predicateBatches(predicates);
        try {
            return read(connection -> {
                if (batches.size() == 1 && (!locked || limit == 0))
                    return selectWhere(connection, snapshotTable, batches.getFirst(), order, limit, locked, null);
                // A split or limited locked read selects candidates first. Recheck each row under its lock.
                var candidates = new LinkedHashMap<String, Candidate>();
                var comparator = rowOrder(order);
                for (var batch : batches) {
                    var selected = selectWhere(connection, snapshotTable, batch, order, limit, false, null);
                    for (var row : selected) candidates.putIfAbsent(row.id(), new Candidate(row, batch));
                }
                var selected = candidates.values().stream().sorted(Comparator.comparing(Candidate::row, comparator));
                var limited = (limit > 0 ? selected.limit(limit) : selected).toList();
                if (!locked) return limited.stream().map(Candidate::row).toList();
                var result = new ArrayList<Row>();
                for (var candidate : limited)
                    result.addAll(selectWhere(connection, snapshotTable, candidate.predicates(), order, 0, true, candidate.row()));
                result.sort(comparator);
                return List.copyOf(result);
            });
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot query APP DDL table " + name(), failure);
        }
    }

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

    private static Comparator<Row> rowOrder(List<RepositoryPredicate.Order> columns) {
        return (left, right) -> {
            for (var column : columns) {
                int comparison = column.compareValues(left.columns().get(column.path()), right.columns().get(column.path()));
                if (comparison != 0) return comparison;
            }
            return 0;
        };
    }

    private List<Row> selectWhere(Connection connection, String snapshotTable, List<RepositoryPredicate> predicates,
                                  List<RepositoryPredicate.Order> order, int limit, boolean locked, Row candidate) throws SQLException {
        var conditions = new ArrayList<String>();
        var parameters = new ArrayList<Object>();
        for (var predicate : predicates) {
            var columns = predicate.paths().stream().map(this::predicateColumn).toList();
            var values = predicate.values().stream().map(RowValues::query).toList();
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
            for (String key : keys()) {
                conditions.add("p." + identifier(key) + " = ?");
                parameters.add(candidate.columns().get(key));
            }
        }
        return selectRows(connection, snapshotTable, conditions, parameters, order, limit, locked, null);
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

    private record SelectShape(String snapshotTable, List<String> conditions, List<RepositoryPredicate.Order> order,
                               int limit, boolean locked) { }
    private final java.util.concurrent.ConcurrentHashMap<SelectShape, String> selectSql = new java.util.concurrent.ConcurrentHashMap<>();

    private List<Row> selectRows(Connection connection, String snapshotTable, List<String> conditions, List<Object> predicateValues,
                                 List<RepositoryPredicate.Order> order, int limit, boolean locked, String uniqueRejection) throws SQLException {
        String sql = selectSql.computeIfAbsent(new SelectShape(snapshotTable, List.copyOf(conditions), List.copyOf(order), limit, locked),
                shape -> selectSql(name(), columns(), keys(), versioned(), role(), snapshotTable, conditions, order, limit, locked));
        return selectRows(connection, sql, predicateValues, limit, uniqueRejection);
    }

    private List<Row> selectRows(Connection connection, String sql, List<Object> predicateValues, int limit,
                                 String uniqueRejection) throws SQLException {
        var parameters = new ArrayList<Object>();
        var role = role();
        boolean linked = role != null && !role.performerTable().isBlank();
        if (linked) for (String slot : role.slots()) {
            parameters.add(role.type());
            parameters.add(slot);
        }
        if (!versioned()) parameters.add(businessType());
        parameters.addAll(predicateValues);
        try (var statement = connection.prepareStatement(sql)) {
            if (uniqueRejection != null) statement.setMaxRows(2);
            else if (limit > 0) statement.setMaxRows(limit);
            RowValues.bind(statement, parameters, 1);
            var result = new ArrayList<Row>();
            try (var rows = statement.executeQuery()) {
                int columnCount = columns().length;
                int performers = linked ? role.slots().size() : 0;
                while (rows.next()) {
                    if (uniqueRejection != null && !result.isEmpty()) throw new NonUniqueReadRejection(uniqueRejection);
                    var identity = new ArrayList<Object>(keys().length);
                    for (String key : keys()) identity.add(rows.getObject(index(key) + 1));
                    var columnValues = new LinkedHashMap<String, Object>();
                    for (int i = 0; i < columnCount; i++)
                        columnValues.put(columns()[i], "CLOB".equalsIgnoreCase(types()[i]) ? rows.getString(i + 1) : rows.getObject(i + 1));
                    for (int i = 0; i < performers; i++)
                        columnValues.put(JdbcRoleRelationshipStore.column(role.slots().get(i)), rows.getString(columnCount + 1 + i));
                    String revision = rows.getString(columnCount + performers + 1);
                    result.add(new Row(keys().length == 0 ? null : RowValues.objectId(identity), revision == null ? "0" : revision, columnValues));
                }
            }
            return result;
        }
    }

    /**
     * The select of one query shape of a table. The generator calls it to emit the fixed shapes as constants
     * ({@link #selects()}); the predicate shapes of repository queries still render here, once per shape.
     */
    public static String selectSql(String name, String[] columns, String[] keys, boolean versioned, Role role, String snapshotTable,
                                   List<String> conditions, List<RepositoryPredicate.Order> order, int limit, boolean locked) {
        var projections = new ArrayList<String>();
        if (role != null && !role.performerTable().isBlank()) {
            for (String slot : role.slots())
                projections.add("(select link.performer_key from " + identifier(role.performerTable())
                        + " link where link.role_type=? and link.performer_type=? and link.role_id=p."
                        + identifier(role.primaryKey()) + ") as " + identifier("link_" + slot));
        }
        var keyCasts = java.util.Arrays.stream(keys).map(key -> "cast(p." + identifier(key) + " as varchar)").toList();
        String match = keyCasts.isEmpty() ? "1 = 0" : keyCasts.size() == 1 ? "s.object_id = " + keyCasts.get(0)
                : "s.composite_key = " + keyCasts.stream().map(key -> "replace(replace(" + key + ",'%','%25'),'|','%7C')")
                .collect(java.util.stream.Collectors.joining(" || '|' || "));
        String orderSql = order.isEmpty() ? "" : " order by " + order.stream()
                .map(column -> "p." + identifier(column.path()) + (column.descending() ? " desc" : ""))
                .collect(java.util.stream.Collectors.joining(", "));
        String revision = versioned ? ", p." + VERSION_COLUMN
                : ", (select s.revision_token from " + snapshotTable + " s where s.object_type = ? and " + match + ")";
        var projected = new ArrayList<String>();
        for (String column : columns) projected.add("p." + identifier(column));
        return "select " + String.join(", ", projected) + (projections.isEmpty() ? "" : ", " + String.join(", ", projections))
                + revision + " from " + identifier(name) + " p"
                + (conditions.isEmpty() ? "" : " where " + String.join(" and ", conditions))
                + orderSql + (limit > 0 ? " fetch first " + limit + " rows only" : "")
                + (locked ? " for update" : "");
    }

    /** A new instance of another domain's view of this business type, or null when {@code type} is not one. */
    public abstract Object createView(Class<?> type);

    /** A view of {@code type} filled from one stored row; null when the generator emitted no view of that class. */
    public Object view(Row row, Class<?> type) {
        Object view = createView(type);
        if (view != null) populateView(row, view);
        return view;
    }

    /**
     * Fills another domain's view from one stored row: the facts it shares with the entity (object-backed columns that
     * hold a value), typed column by column; stored-facts columns decode their JSON. Platform columns stay out.
     */
    public final void populateView(Row row, Object target) {
        for (int i = 0; i < columns().length; i++) {
            if (!objectBacked()[i]) continue;
            Object value = row.columns().get(columns()[i]);
            if (value == null) continue;
            if (json()[i]) ParticipantSnapshotJson.hydrate(target, columns()[i], (String) value);
            else write(target, i, value);
        }
    }

    /** Fills a model from one stored row: typed column by column; stored-facts columns decode their JSON. */
    public final void populate(Row row, Object target) {
        for (int i = 0; i < columns().length; i++) {
            Object value = row.columns().get(columns()[i]);
            if (json()[i]) ParticipantSnapshotJson.hydrate(target, columns()[i], (String) value);
            else write(target, i, value);
        }
    }

    /** The facts of a row in the shape the stored image has: object-backed columns by name, stored JSON decoded. */
    public final Map<String, Object> physicalFacts(Row row, com.fasterxml.jackson.databind.ObjectMapper mapper) {
        var facts = new LinkedHashMap<String, Object>();
        for (int i = 0; i < columns().length; i++) {
            if (!objectBacked()[i]) continue;
            Object value = row.columns().get(columns()[i]);
            if (value != null && json()[i]) {
                try { value = ParticipantStoredIdentities.encoded(mapper, (String) value); }
                catch (java.io.IOException failure) { throw new IllegalStateException("PERSISTENCE_FACTS_INVALID", failure); }
            }
            facts.put(columns()[i], value);
        }
        return facts;
    }

    /** The platform (not object-backed, not performer link) columns of a row. */
    public final Map<String, Object> platformColumns(Row row) {
        var platform = new java.util.HashMap<String, Object>();
        for (int i = 0; i < columns().length; i++) {
            Object value = row.columns().get(columns()[i]);
            if (value != null && !objectBacked()[i] && !columns()[i].startsWith("spp_performer_")) platform.put(columns()[i], value);
        }
        return platform;
    }

    public final KeyPredicate keyPredicate(String objectId, Object target) {
        if (keys().length == 0) return new KeyPredicate(List.of(), List.of());
        if (keys().length == 1) return new KeyPredicate(List.of(keys()[0]), List.of(objectId));
        List<String> encodedValues = CompositeObjectId.decode(objectId, keys().length);
        if (!encodedValues.isEmpty()) return new KeyPredicate(List.of(keys()), List.copyOf(encodedValues));
        List<String> columns = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        if (target == null) return new KeyPredicate(columns, values);
        for (String key : keys()) {
            Object value = read(target, index(key));
            if (value != null) {
                columns.add(key);
                values.add(value);
            }
        }
        return new KeyPredicate(List.copyOf(columns), List.copyOf(values));
    }

    private KeyPredicate keyPredicateFromValue(Object value) {
        List<String> columns = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        for (String key : keys()) {
            Object keyValue = read(value, index(key));
            if (keyValue != null) {
                columns.add(key);
                values.add(keyValue);
            }
        }
        return new KeyPredicate(List.copyOf(columns), List.copyOf(values));
    }

    public final Optional<Object> readPlatformColumn(Object value, String columnName) {
        if (value == null || columnName == null) return Optional.empty();
        return readPlatformColumn(keyPredicateFromValue(value), columnName);
    }

    public final Optional<Object> readPlatformColumnByObjectId(String objectId, String columnName) {
        if (objectId == null || columnName == null) return Optional.empty();
        return readPlatformColumn(keyPredicate(objectId, null), columnName);
    }

    private Optional<Object> readPlatformColumn(KeyPredicate keyPredicate, String columnName) {
        int column = index(columnName);
        if (column < 0 || objectBacked()[column] || keyPredicate.values().size() != keys().length) return Optional.empty();
        String sql = "select " + identifier(columnName) + " from " + identifier(name()) + " where " + whereSql(keyPredicate.columns());
        try {
            return read(connection -> {
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    RowValues.bind(statement, keyPredicate.values(), 1);
                    try (ResultSet resultSet = statement.executeQuery()) {
                        if (!resultSet.next()) return Optional.empty();
                        Object result = resultSet.getObject(1);
                        if (resultSet.next()) throw new IllegalStateException("APP DDL table " + name()
                                + " has multiple rows for " + keyPredicate.columns() + ".");
                        return Optional.ofNullable(result);
                    }
                }
            });
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot read APP DDL platform column " + name() + "." + columnName, e);
        }
    }

    private String whereSql(List<String> columns) {
        List<String> where = new ArrayList<>();
        for (String column : columns) where.add(identifier(column) + " = ?");
        return String.join(" and ", where);
    }

    // ----- row writes

    private String wherePrimaryKeys() {
        if (keys().length == 0) throw new IllegalStateException("APP DDL table " + name() + " has no primary key.");
        return whereSql(List.of(keys()));
    }

    private List<String> decodeObjectId(String objectId) {
        if (objectId == null || objectId.isBlank() || keys().length <= 1) return List.of();
        return CompositeObjectId.decode(objectId, keys().length);
    }

    private Object readPrimaryKeyValue(int index, List<String> decodedObjectId, String objectId, Object value) {
        Object fromObject = read(value, index(keys()[index]));
        if (fromObject != null) return fromObject;
        if (!decodedObjectId.isEmpty() && index < decodedObjectId.size()) return decodedObjectId.get(index);
        if (keys().length == 1) return objectId;
        return null;
    }

    private List<Object> primaryKeyValues(String objectId, Object value) {
        List<Object> values = new ArrayList<>();
        List<String> decoded = decodeObjectId(objectId);
        for (int i = 0; i < keys().length; i++) {
            Object keyValue = readPrimaryKeyValue(i, decoded, objectId, value);
            if (keyValue == null) return List.of();
            values.add(RowValues.jdbc(keyValue));
        }
        return values;
    }

    public final String physicalId(String objectId, Object value) {
        var keys = primaryKeyValues(objectId, value);
        if (keys.isEmpty()) throw new IllegalStateException("PERSISTENCE_NATIVE_KEY_MISSING");
        return keys.size() == 1 ? keys.get(0).toString() : CompositeObjectId.encode(keys);
    }

    public final void validateUpdateIdentity(Object before, Object after) {
        for (int i = 0; i < keys().length; i++) {
            int column = index(keys()[i]);
            if (!objectBacked()[column]) continue;
            Object previous = read(before, column), next = read(after, column);
            boolean same = previous instanceof Number && next instanceof Number
                    ? new BigDecimal(previous.toString()).compareTo(new BigDecimal(next.toString())) == 0
                    : java.util.Objects.deepEquals(previous, next);
            if (!same) throw new IllegalStateException("PERSISTENCE_QUERY_IDENTITY_CHANGED");
        }
    }

    /** The keys the object now carries must be the keys of the row it was read as. */
    public final void validateVersionedIdentity(String objectId, Object after) {
        var read = decodeObjectId(objectId);
        for (int i = 0; i < keys().length; i++) {
            Object next = readPrimaryKeyValue(i, List.of(), null, after);
            String previous = keys().length == 1 ? objectId : i < read.size() ? read.get(i) : null;
            if (next == null || previous == null) continue;
            next = RowValues.jdbc(next);
            boolean same;
            try { same = new BigDecimal(previous).compareTo(new BigDecimal(next.toString())) == 0; }
            catch (NumberFormatException text) { same = previous.equals(next.toString()); }
            if (!same) throw new IllegalStateException("PERSISTENCE_QUERY_IDENTITY_CHANGED");
        }
    }

    public final void verifyImage(Object expected, Map<String, Object> current) {
        for (int i = 0; i < columns().length; i++) {
            if (!objectBacked()[i] || java.util.Arrays.asList(keys()).contains(columns()[i])) continue;
            Object previous = read(expected, i);
            Object actual = current.get(columns()[i]);
            boolean same;
            if (json()[i]) {
                same = ParticipantSnapshotJson.matches(previous, (String) actual);
            } else if (actual instanceof java.sql.Date || actual instanceof LocalDate) {
                same = java.util.Objects.equals(RowValues.storedDate(previous), RowValues.storedDate(actual));
            } else {
                Object normalized = RowValues.jdbc(previous);
                if (normalized != null && actual instanceof Number number) {
                    try { same = new BigDecimal(normalized.toString()).compareTo(new BigDecimal(number.toString())) == 0; }
                    catch (NumberFormatException invalid) { same = false; }
                } else same = java.util.Objects.equals(normalized == null ? null : normalized.toString(),
                        actual == null ? null : actual.toString());
            }
            if (!same) throw new IllegalStateException("PERSISTENCE_VERSION_CONFLICT");
        }
    }

    public final long updateChanged(String objectId, Object value, Set<String> paths, Long expectedVersion) {
        boolean versioned = versioned() && expectedVersion != null;
        var assignments = new ArrayList<NativeUpdate.Value>();
        for (int i = 0; i < columns().length; i++) {
            if (!objectBacked()[i] || java.util.Arrays.asList(keys()).contains(columns()[i])
                    || !ParticipantUpdatePatch.affects(columns()[i], paths)) continue;
            Object fact = read(value, i);
            assignments.add(new NativeUpdate.Value(columns()[i], json()[i] ? ParticipantSnapshotJson.encode(fact) : RowValues.jdbc(fact)));
        }
        if (assignments.isEmpty()) return versioned ? expectedVersion : -1;
        var keyValues = primaryKeyValues(objectId, value);
        if (keyValues.isEmpty() || keyValues.size() != keys().length) throw new IllegalStateException("PERSISTENCE_UPDATE_NATIVE_KEY_MISSING");
        var identities = new ArrayList<NativeUpdate.Value>();
        for (int index = 0; index < keyValues.size(); index++) identities.add(new NativeUpdate.Value(keys()[index], keyValues.get(index)));
        var update = new NativeUpdate(name(), assignments, identities, paths, versioned ? expectedVersion : null);
        Connection connection = JdbcTransactionScope.currentConnection(dataSource)
                .orElseThrow(() -> new IllegalStateException("PERSISTENCE_REPOSITORY_NOT_ENLISTED"));
        try {
            if (updates.execute(connection, update) != 1) {
                if (versioned) throw new IllegalStateException(rowExists(connection, keyValues) ? "PERSISTENCE_VERSION_CONFLICT" : "PERSISTENCE_NOT_FOUND");
                throw new IllegalStateException("PERSISTENCE_UPDATE_NATIVE_NOT_FOUND");
            }
        } catch (SQLException failure) { throw new IllegalStateException("PERSISTENCE_UPDATE_NATIVE_FAILED", failure); }
        return versioned ? expectedVersion + 1 : -1;
    }

    private boolean rowExists(Connection connection, List<Object> keyValues) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("select 1 from " + identifier(name()) + " where " + wherePrimaryKeys())) {
            RowValues.bind(statement, keyValues, 1);
            try (ResultSet rows = statement.executeQuery()) { return rows.next(); }
        }
    }

    /**
     * Version-column write of one whole object: {@code update T set c = coalesce(?, c) ..., spp_version = spp_version + 1
     * where key [and spp_version = ?]}. A null property keeps the stored value. Returns false when the row is absent and
     * no version was expected (the caller inserts, at version 0); a version that no longer matches is a conflict.
     */
    public final boolean updateVersioned(String objectId, Object value, Long expectedVersion) {
        try {
            return JdbcTransactionScope.execute(dataSource, connection -> {
                List<Object> keyValues = primaryKeyValues(objectId, value);
                if (keyValues.isEmpty()) return true;
                String sql = versionedUpdateSql(expectedVersion != null);
                if (sql == null) return false;
                List<Object> values = new ArrayList<>();
                for (int i = 0; i < columns().length; i++) {
                    if (java.util.Arrays.asList(keys()).contains(columns()[i])) continue;
                    Object fact = read(value, i);
                    values.add(json()[i] ? ParticipantSnapshotJson.encode(fact) : RowValues.jdbc(fact));
                }
                values.addAll(keyValues);
                if (expectedVersion != null) values.add(expectedVersion);
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    RowValues.bind(statement, values, 1);
                    if (statement.executeUpdate() == 1) return true;
                }
                if (expectedVersion != null) throw new IllegalStateException(rowExists(connection, keyValues)
                        ? "PERSISTENCE_VERSION_CONFLICT" : "PERSISTENCE_NOT_FOUND");
                return false;
            });
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot save APP DDL table " + name(), e);
        }
    }

    private String versionedUpdateSql(boolean checked) {
        if (keys().length == 0) return null;
        List<String> assignments = new ArrayList<>();
        for (int i = 0; i < columns().length; i++) {
            if (java.util.Arrays.asList(keys()).contains(columns()[i])) continue;
            String column = identifier(columns()[i]);
            assignments.add(json()[i] ? column + " = ?" : column + " = coalesce(?, " + column + ")");
        }
        assignments.add(VERSION_COLUMN + " = " + VERSION_COLUMN + " + 1");
        return "update " + identifier(name()) + " set " + String.join(", ", assignments)
                + " where " + wherePrimaryKeys() + (checked ? " and " + VERSION_COLUMN + " = ?" : "");
    }

    public final void delete(String objectId, Object original) {
        List<Object> keyValues = primaryKeyValues(objectId, original);
        if (keyValues.size() != keys().length || keyValues.isEmpty()) throw new IllegalStateException("PERSISTENCE_DELETE_NATIVE_KEY_MISSING");
        Connection connection = JdbcTransactionScope.currentConnection(dataSource)
                .orElseThrow(() -> new IllegalStateException("PERSISTENCE_REPOSITORY_NOT_ENLISTED"));
        try (PreparedStatement statement = connection.prepareStatement("delete from " + identifier(name()) + " where " + wherePrimaryKeys())) {
            RowValues.bind(statement, keyValues, 1);
            if (statement.executeUpdate() != 1) throw new IllegalStateException("PERSISTENCE_DELETE_NATIVE_NOT_FOUND");
        } catch (SQLException failure) {
            throw new IllegalStateException("PERSISTENCE_DELETE_NATIVE_FAILED", failure);
        }
    }

    public final boolean insert(String objectId, Object value, boolean ifAbsent) {
        try {
            return JdbcTransactionScope.execute(dataSource, connection -> {
                var point = ifAbsent ? connection.setSavepoint() : null;
                try {
                    save(objectId, value, false, null);
                    return true;
                } catch (IllegalStateException failure) {
                    if (!(failure.getCause() instanceof SQLException sql) || !"23505".equals(sql.getSQLState())) throw failure;
                    if (!ifAbsent) throw new IllegalStateException("PERSISTENCE_ALREADY_EXISTS", sql);
                    connection.rollback(point);
                    return false;
                } finally {
                    if (point != null) connection.releaseSavepoint(point);
                }
            });
        } catch (SQLException failure) { throw new IllegalStateException("PERSISTENCE_INSERT_FAILED", failure); }
    }

    /** Rewrites a row the caller has just read under its row lock; the locked columns stand in for the existing-values select. */
    public final void saveLocked(String objectId, Object value, Map<String, Object> lockedColumns) {
        save(objectId, value, true, lockedColumns);
    }

    public final void save(String objectId, Object value) { save(objectId, value, true, null); }

    private boolean hasClob() {
        for (String type : types()) if ("CLOB".equalsIgnoreCase(type)) return true;
        return false;
    }

    private void save(String objectId, Object value, boolean replace, Map<String, Object> lockedColumns) {
        try {
            JdbcTransactionScope.execute(dataSource, connection -> {
                List<Object> primaryKeyValues = new ArrayList<>();
                List<String> decoded = decodeObjectId(objectId);
                for (int i = 0; i < keys().length; i++) {
                    Object keyValue = readPrimaryKeyValue(i, decoded, objectId, value);
                    if (keyValue == null) return null;
                    primaryKeyValues.add(RowValues.jdbc(keyValue));
                }
                int count = columns().length;
                List<Object> existing = !replace ? Collections.nCopies(count, null)
                        : lockedColumns != null && !primaryKeyValues.isEmpty() && !hasClob()
                        ? lockedValues(lockedColumns) : existingValues(connection, primaryKeyValues);
                List<Object> columnValues = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    if (json()[i]) {
                        // A snapshot replaces the whole value, including an explicit null.
                        columnValues.add(ParticipantSnapshotJson.encode(read(value, i)));
                        continue;
                    }
                    int keyIndex = java.util.Arrays.asList(keys()).indexOf(columns()[i]);
                    Object columnValue = keyIndex >= 0 && keyIndex < primaryKeyValues.size() ? primaryKeyValues.get(keyIndex)
                            : objectBacked()[i] ? objectBackedValue(value, i, existing.get(i))
                            : platformColumnValue(value, i, existing.get(i));
                    columnValues.add(RowValues.jdbc(columnValue));
                }
                if (replace) {
                    // Rewrite the row in place; insert only when it does not exist.
                    String update = updateSql();
                    if (update != null) {
                        try (PreparedStatement statement = connection.prepareStatement(update)) {
                            List<Object> values = new ArrayList<>();
                            for (int i = 0; i < count; i++)
                                if (!java.util.Arrays.asList(keys()).contains(columns()[i])) values.add(columnValues.get(i));
                            values.addAll(primaryKeyValues);
                            RowValues.bind(statement, values, 1);
                            if (statement.executeUpdate() == 1) return null;
                        }
                    } else {
                        try (PreparedStatement delete = connection.prepareStatement("delete from " + identifier(name()) + " where " + wherePrimaryKeys())) {
                            RowValues.bind(delete, primaryKeyValues, 1);
                            delete.executeUpdate();
                        }
                    }
                }
                try (PreparedStatement insert = connection.prepareStatement(insertSql())) {
                    RowValues.bind(insert, columnValues, 1);
                    insert.executeUpdate();
                }
                return null;
            });
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot save APP DDL table " + name(), e);
        }
    }

    private Object objectBackedValue(Object value, int column, Object existing) {
        Object fromObject = read(value, column);
        return fromObject != null ? fromObject : existing;
    }

    private Object platformColumnValue(Object value, int column, Object existing) {
        Object fromObject = read(value, column);
        if (fromObject != null) return fromObject;
        if (existing == null && "version".equals(columns()[column]) && !objectBacked()[column]) return 0L;
        return existing;
    }

    private List<Object> lockedValues(Map<String, Object> lockedColumns) {
        List<Object> values = new ArrayList<>(columns().length);
        for (String column : columns()) values.add(lockedColumns.get(column));
        return values;
    }

    private List<Object> existingValues(Connection connection, List<Object> primaryKeyValues) throws SQLException {
        List<Object> defaults = new ArrayList<>(Collections.nCopies(columns().length, null));
        if (primaryKeyValues.isEmpty()) return defaults;
        String sql = "select " + columnList() + " from " + identifier(name()) + " where " + wherePrimaryKeys();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            RowValues.bind(statement, primaryKeyValues, 1);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) return defaults;
                List<Object> values = new ArrayList<>();
                for (int i = 0; i < columns().length; i++) values.add(resultSet.getObject(i + 1));
                return values;
            }
        }
    }

    private String columnList() {
        List<String> columns = new ArrayList<>();
        for (String column : columns()) columns.add(identifier(column));
        return String.join(", ", columns);
    }

    private String updateSql() {
        List<String> assignments = new ArrayList<>();
        for (String column : columns())
            if (!java.util.Arrays.asList(keys()).contains(column)) assignments.add(identifier(column) + " = ?");
        if (assignments.isEmpty() || keys().length == 0) return null;
        return "update " + identifier(name()) + " set " + String.join(", ", assignments) + " where " + wherePrimaryKeys();
    }

    private String insertSql() {
        List<String> placeholders = new ArrayList<>();
        for (int i = 0; i < columns().length; i++) placeholders.add("?");
        return "insert into " + identifier(name()) + " (" + columnList() + ") values (" + String.join(", ", placeholders) + ")";
    }

    // ----- platform columns

    public final void adjustPlatformColumn(String objectId, Object value, String columnName, BigDecimal delta) {
        if (!(value != null || objectId != null && !objectId.isBlank()) || columnName == null || delta == null
                || BigDecimal.ZERO.compareTo(delta) == 0) return;
        int column = index(columnName);
        if (column < 0 || objectBacked()[column]) return;
        if (value != null) insert(objectId, value, true);
        try {
            JdbcTransactionScope.execute(dataSource, connection -> {
                List<Object> keyValues = primaryKeyValues(objectId, value);
                if (keyValues.isEmpty()) return null;
                String sql = "update " + identifier(name()) + " set " + identifier(columnName) + " = coalesce("
                        + identifier(columnName) + ", 0) + ? where " + wherePrimaryKeys();
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    statement.setBigDecimal(1, delta);
                    RowValues.bind(statement, keyValues, 2);
                    statement.executeUpdate();
                }
                return null;
            });
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot adjust APP DDL platform column " + name() + "." + columnName, e);
        }
    }

    public final void writePlatformColumn(String objectId, Object value, String columnName, Object columnValue) {
        if (!(value != null || objectId != null && !objectId.isBlank()) || columnName == null) return;
        int column = index(columnName);
        if (column < 0 || objectBacked()[column]) return;
        if (value != null) insert(objectId, value, true);
        try {
            JdbcTransactionScope.execute(dataSource, connection -> {
                List<Object> keyValues = primaryKeyValues(objectId, value);
                if (keyValues.isEmpty()) return null;
                String sql = "update " + identifier(name()) + " set " + identifier(columnName) + " = ? where " + wherePrimaryKeys();
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    statement.setObject(1, RowValues.jdbc(columnValue));
                    RowValues.bind(statement, keyValues, 2);
                    statement.executeUpdate();
                }
                return null;
            });
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot write APP DDL platform column " + name() + "." + columnName, e);
        }
    }

    public final void compareVersion(String objectId, Object value, String columnName, Object expectedVersion) {
        int column = index(columnName);
        if (column < 0 || objectBacked()[column]) throw new IllegalStateException("PLATFORM_VERSION_COLUMN_REQUIRED");
        if (!(expectedVersion instanceof Number)) throw new IllegalStateException("PERSISTENCE_VERSION_REQUIRED");
        long expected = new BigDecimal(expectedVersion.toString()).longValueExact();
        long next = Math.addExact(expected, 1L);
        try {
            JdbcTransactionScope.execute(dataSource, connection -> {
                var keyValues = primaryKeyValues(objectId, value);
                String sql = "update " + identifier(name()) + " set " + identifier(columnName) + " = ? where "
                        + wherePrimaryKeys() + " and " + identifier(columnName) + " = ?";
                try (var statement = connection.prepareStatement(sql)) {
                    statement.setLong(1, next);
                    RowValues.bind(statement, keyValues, 2);
                    statement.setLong(keyValues.size() + 2, expected);
                    if (statement.executeUpdate() != 1) throw new IllegalStateException("PERSISTENCE_VERSION_CONFLICT");
                }
                return null;
            });
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot compare APP platform version " + name() + "." + columnName, e);
        }
    }

    // ----- stored facts (NGR S3 writes): generated decisions for storing a participant of this business type

    /** Facts of this type that its table never stores (the inherited facts a queried role reads from its performer). */
    public String[] excludedFacts() { return new String[0]; }
    /** Facts stored as JSON snapshots, kept whole in the stored image. */
    public String[] snapshotFacts() { return new String[0]; }
    /** True when APP gives the table a query service: a reference to it stores only its keys. */
    public boolean queried() { return false; }
    /** True when the table has APP-only key columns. */
    public boolean platformKeyed() { return false; }
    /** True when the table has object-backed key columns. */
    public boolean objectKeyed() { return true; }
    /** The reference form of a participant of this type: its object-backed key facts as nested facts. */
    public Map<String, Object> referenceKeys(Object model) {
        throw new IllegalStateException("PERSISTENCE_MODEL_NOT_GENERATED: " + model.getClass().getName());
    }
    /** The object-backed key facts of a participant of this type, in key order. */
    public List<Object> keyFacts(Object model) {
        throw new IllegalStateException("PERSISTENCE_MODEL_NOT_GENERATED: " + model.getClass().getName());
    }

    @SuppressWarnings("unchecked")
    protected static Map<String, Object> nested(Map<String, Object> facts, String name) {
        return (Map<String, Object>) facts.computeIfAbsent(name, ignored -> new LinkedHashMap<String, Object>());
    }

    protected static <T> T ownerOf(T owner) {
        if (owner == null) throw new IllegalStateException("PARTICIPANT_IDENTITY_OWNER_REQUIRED");
        return owner;
    }

    protected static String identityOf(Object owner, String type) {
        return RepositoryParticipantSnapshots.objectIdentity(owner, type)
                .orElseThrow(() -> new IllegalStateException("PERSISTENCE_READ_IDENTITY_REQUIRED"));
    }

    /** The private identity of a key owner in a reference: {@code {"$sppStorageIdentity": {type, id}}}. */
    protected static void identityKey(Map<String, Object> facts, String type, Object owner) {
        facts.put(ParticipantStoredIdentities.MARKER, Map.of("type", type, "id", identityOf(owner, type)));
    }
}
