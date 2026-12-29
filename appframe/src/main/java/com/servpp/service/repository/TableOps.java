package com.servpp.service.repository;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The stored form of one APP table. The generator emits one final subclass per table (NGR, docs/ngr/extension-points.md
 * S3): its constants (names, key columns, SQL fragments) and its typed accessors (one switch case per column, no
 * reflection). Everything else here is the per-request data handling of a row: every statement runs on the connection
 * the caller passes (the open transaction's, or a plain read connection), values go through {@link RowValues}.
 */
public abstract class TableOps {
    /** One stored row: identity, physical revision (version column or snapshot token) and the column values by name. */
    public record Row(String id, String revision, Map<String, Object> columns) { }
    public record KeyPredicate(List<String> columns, List<Object> values) { }
    /** Performer link of a role table: the slots whose identities the role carries. */
    public record Role(String type, String primaryKey, boolean independent, String performerTable, List<String> slots) { }
    /** An independent-identity role table: its type and key column name (resolves {@code @storageIdentity} paths). */
    public record Owner(String type, String primaryKey) { }

    protected static final String VERSION_COLUMN = com.servpp.service.runtime.AppDdlCatalog.Table.VERSION_COLUMN;
    private NativeUpdateExecutor updates = NativeUpdateExecutor.jdbc();

    /** Business type to the lower-cased single platform key columns of its table (an independent identity is a platform key). */
    private static final java.util.concurrent.ConcurrentHashMap<String, Set<String>> PLATFORM_KEYS = new java.util.concurrent.ConcurrentHashMap<>();

    /** Stands for the snapshot table name (PHY) in the emitted select of a table without a version column. */
    public static final String SNAPSHOT_TABLE = "{snapshot}";
    private static final int BY_KEY = 0, BY_KEY_LOCKED = 1, ALL = 2;
    private String[] selects;

    private static final java.util.concurrent.ConcurrentHashMap<String, TableOps> BY_TYPE = new java.util.concurrent.ConcurrentHashMap<>();

    /** A platform (APP-only) key column of a table: its name, whether it holds numbers, the longest text it holds. */
    public record PlatformKey(String column, boolean numeric, int length) { }

    /**
     * The platform key columns of the table of a business type (read-only metadata of the attached generated table;
     * test tooling gives such participants a key of their own). Empty when the type has no table or no platform key.
     */
    public static List<PlatformKey> platformKeyColumns(String businessType) {
        TableOps table = BY_TYPE.get(businessType);
        if (table == null) return List.of();
        var result = new java.util.ArrayList<PlatformKey>();
        String create = table.ddl(false).length == 0 ? "" : table.ddl(false)[0];
        for (String key : table.platformKeys()) {
            int index = java.util.Arrays.asList(table.columns()).indexOf(key);
            String type = index < 0 ? "VARCHAR" : table.types()[index].toUpperCase(Locale.ROOT);
            boolean numeric = !(type.contains("CHAR") || type.contains("TEXT") || type.contains("CLOB") || type.contains("UUID"));
            var length = java.util.regex.Pattern.compile("\"?" + java.util.regex.Pattern.quote(key) + "\"?\\s+(?:var)?char\\s*\\((\\d+)\\)",
                    java.util.regex.Pattern.CASE_INSENSITIVE).matcher(create);
            result.add(new PlatformKey(key, numeric, length.find() ? Integer.parseInt(length.group(1)) : Integer.MAX_VALUE));
        }
        return result;
    }

    public final TableOps attach(NativeUpdateExecutor updates, String snapshotTable) {
        this.updates = updates == null ? NativeUpdateExecutor.jdbc() : updates;
        String[] emitted = selects();
        selects = new String[emitted.length];
        for (int i = 0; i < emitted.length; i++) selects[i] = emitted[i].replace(SNAPSHOT_TABLE, snapshotTable);
        var keys = new java.util.HashSet<String>();
        for (String key : platformKeys()) keys.add(key.toLowerCase(Locale.ROOT));
        PLATFORM_KEYS.put(businessType(), keys);
        BY_TYPE.put(businessType(), this);
        return this;
    }

    /** The emitted select of the table up to its where clause (the snapshot table stands as {@link #SNAPSHOT_TABLE}). */
    protected abstract String selectHead();

    /** The emitted order-by clause of the key columns (empty for a table without keys). */
    protected abstract String orderBy();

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
        String wanted = normalized(name);
        for (var entry : facts.entrySet())
            if (entry.getKey() instanceof String key && normalized(key).equals(wanted)) return entry.getValue();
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

    /** Upgrade an existing versioned table created before the version column was required. */
    public static String addVersionColumnSql(String tableName) {
        if (!SqlIdentifiers.simple(tableName)) throw new IllegalArgumentException("Invalid APP table name " + tableName);
        return "alter table " + SqlIdentifiers.render(tableName) + " add column if not exists "
                + VERSION_COLUMN + " bigint default 0 not null";
    }

    /** Runs the emitted DDL of {@code tables} on {@code dataSource} (start-up schema creation, idempotent statements). */
    public static void createTables(DataSource dataSource, java.util.Collection<? extends TableOps> tables) {
        if (tables.isEmpty()) return;
        try (Connection connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            boolean postgres = SqlDialect.isPostgres(connection);
            for (TableOps table : tables) requireMemberLayout(connection, table);
            for (TableOps table : tables) {
                String name = table.name();
                // The version-column upgrade statement is not run when the table already has the column.
                // The statement is recognised by its text (it is generated by addVersionColumnSql).
                boolean hasVersion = false;
                if (table.versioned() && SqlIdentifiers.simple(name)) {
                    String physicalTable = SqlIdentifiers.physicalName(name);
                    // The version is unquoted. Never add a parallel counter to a quoted PostgreSQL schema.
                    String upper = SqlIdentifiers.physicalName(VERSION_COLUMN);
                    if (postgres && JdbcObjectSnapshotStore.hasColumn(connection, physicalTable, upper, true))
                        throw new IllegalStateException("Unexpected " + physicalTable + "." + upper
                                + ". See sdk-tools/docs/user-guide.md#upgrade-note-app-schema-names");
                    hasVersion = JdbcObjectSnapshotStore.hasColumn(connection, physicalTable,
                            connection.getMetaData().storesUpperCaseIdentifiers() ? upper : VERSION_COLUMN, true);
                }
                for (String ddl : table.ddl(postgres)) {
                    if (hasVersion && ddl.equals(addVersionColumnSql(name))) continue;
                    statement.execute(ddl);
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot create APP DDL repository tables", e);
        }
    }

    /**
     * A default member table (SPP_...) kept from an earlier build whose key layout no longer matches: keyed by owner and
     * number (SPP_OWNER, key) where the member now has a system-wide key, or the other way round. Its rows cannot be
     * converted (an old row does not know its owner), so startup stops instead of failing on the first insert.
     */
    private static void requireMemberLayout(Connection connection, TableOps table) throws SQLException {
        String name = table.name();
        if (name == null || !name.toUpperCase(java.util.Locale.ROOT).startsWith("SPP_")) return;
        var keys = new java.util.HashSet<String>();
        var metadata = connection.getMetaData();
        String schema = connection.getSchema();
        for (String candidate : new java.util.LinkedHashSet<>(List.of(name, name.toUpperCase(java.util.Locale.ROOT), name.toLowerCase(java.util.Locale.ROOT)))) {
            try (var rows = metadata.getPrimaryKeys(null, schema, candidate)) {
                while (rows.next()) keys.add(rows.getString("COLUMN_NAME").toUpperCase(java.util.Locale.ROOT));
            }
            if (!keys.isEmpty()) break;
        }
        if (keys.isEmpty()) return;
        boolean scoped = table.memberOwnerColumn() != null;
        if (keys.contains(MEMBER_OWNER_COLUMN) == scoped) return;
        throw new IllegalStateException("MEMBER_TABLE_LAYOUT_CHANGED: drop and rebuild " + name + " (development database): it is keyed by "
                + keys + " but this build keys it by " + (scoped ? "owner and number (" + MEMBER_OWNER_COLUMN + ", key)" : "its system-wide key alone")
                + "; rows of the old layout cannot be converted. Also drop its links tables.");
    }

    private static final String MEMBER_OWNER_COLUMN = "SPP_OWNER";

    /** The primary key columns, in key order. */
    public final List<String> keyColumns() { return List.of(keys()); }

    /** True when {@code column} is a platform column: stored but not a fact of the model. */
    public final boolean platformColumn(String column) {
        for (int i = 0; i < columns().length; i++) if (columns()[i].equals(column)) return !objectBacked()[i];
        return false;
    }
    public abstract Class<?> modelClass();

    // ----- row reads

    public final Optional<String> columnForPath(String keyPath) {
        return columnFor(keyPath, businessType(), owners(), columns(), normalizedColumns());
    }

    /** The column a key path of a table names (the generator resolves query paths with it too). */
    public static Optional<String> columnFor(String keyPath, String businessType, Owner[] owners, String[] columns, String[] normalizedColumns) {
        if (keyPath.equals("@storageIdentity") || keyPath.endsWith(".@storageIdentity")) {
            String prefix = keyPath.substring(0, keyPath.length() - "@storageIdentity".length()).replace('.', '_');
            var matches = new java.util.LinkedHashSet<String>();
            for (var owner : owners) {
                if (prefix.isEmpty() && !owner.type().equals(businessType)) continue;
                String candidate = normalized(prefix + owner.primaryKey());
                for (int i = 0; i < columns.length; i++)
                    if (normalizedColumns[i].equals(candidate)) matches.add(columns[i]);
            }
            if (matches.size() == 1) return Optional.of(matches.iterator().next());
            if (matches.size() > 1) throw new IllegalStateException("PERSISTENCE_QUERY_IDENTITY_COLUMN_AMBIGUOUS");
        }
        String normalizedPath = normalized(keyPath);
        for (int i = 0; i < columns.length; i++)
            if (normalizedColumns[i].equals(normalizedPath)) return Optional.of(columns[i]);
        return Optional.empty();
    }

    /** Normalized names are schema and fact names, a small fixed set: kept once instead of rebuilt per fact and column. */
    private static final java.util.concurrent.ConcurrentHashMap<String, String> NORMALIZED = new java.util.concurrent.ConcurrentHashMap<>();

    private static String normalized(String value) {
        if (value == null) return "";
        String known = NORMALIZED.get(value);
        if (known != null) return known;
        String result = value.replace("_", "").replace(".", "").toLowerCase(Locale.ROOT);
        if (NORMALIZED.size() < 65_536) NORMALIZED.put(value, result);
        return result;
    }

    private int index(String column) {
        for (int i = 0; i < columns().length; i++) if (columns()[i].equals(column)) return i;
        return -1;
    }

    private static String identifier(String name) {
        if (!SqlIdentifiers.simple(name)) throw new IllegalArgumentException("APP DDL name is not a safe SQL identifier: " + name);
        return SqlIdentifiers.render(name);
    }

    /**
     * Binds a textual key to its column's declared type. A composite storage identity carries every key part as text
     * (CompositeObjectId), so a boolean or numeric part arrives as a string. Strict databases reject integer = varchar,
     * and H2 accepts boolean = varchar only until it recompiles the cached statement (concurrent schema or statistics
     * changes), when it fails with "BOOLEAN and CHARACTER VARYING are not comparable".
     */
    private Object columnValue(String path, Object value) {
        if (!(value instanceof String text)) return value;
        String name = columnForPath(path).orElse(null);
        return name == null ? value : typedColumnValue(index(name), text);
    }

    private Object typedColumnValue(int column, String text) {
        if (column < 0) return text;
        String type = types()[column] == null ? "" : types()[column].toUpperCase(Locale.ROOT);
        try {
            switch (type) {
                case "INTEGER", "INT", "SMALLINT" -> { return Integer.valueOf(text.trim()); }
                case "BIGINT" -> { return Long.valueOf(text.trim()); }
                case "DECIMAL", "NUMERIC" -> { return new BigDecimal(text.trim()); }
                case "BOOLEAN", "BIT" -> {
                    String flag = text.trim();
                    if (flag.equalsIgnoreCase("true")) return Boolean.TRUE;
                    if (flag.equalsIgnoreCase("false")) return Boolean.FALSE;
                    return text;
                }
                default -> { return text; }
            }
        } catch (NumberFormatException notNumeric) {
            return text;
        }
    }

    /** {@link #typedColumnValue} for the values of the named columns, in order. */
    private List<Object> typedColumnValues(List<String> columns, List<?> values) {
        var typed = new ArrayList<Object>(values.size());
        for (int i = 0; i < values.size(); i++)
            typed.add(values.get(i) instanceof String text && i < columns.size() ? typedColumnValue(index(columns.get(i)), text) : values.get(i));
        return typed;
    }

    private String predicateColumn(String path) {
        return "p." + identifier(columnForPath(path).orElseThrow());
    }

    public final List<Row> rows(Connection connection, String snapshotTable, List<String> paths, List<?> values, boolean locked, String uniqueRejection) {
        var conditions = new StringBuilder();
        var parameters = new ArrayList<Object>();
        for (int i = 0; i < paths.size(); i++) {
            String column = predicateColumn(paths.get(i));
            conditions.append(i == 0 ? " where " : " and ");
            if (values.get(i) == ObjectRepository.NullPredicate.IS_NULL) conditions.append(column).append(" is null");
            else {
                conditions.append(column).append(" = ?");
                parameters.add(columnValue(paths.get(i), RowValues.query(values.get(i))));
            }
        }
        if (paths.size() == keys().length && parameters.size() == keys().length
                && keys().length > 0 && ReadIdentityCache.hasInsertImages()) {
            var byColumn = new LinkedHashMap<String, Object>();
            for (int i = 0; i < paths.size(); i++)
                byColumn.put(columnForPath(paths.get(i)).orElseThrow(), parameters.get(i));
            var key = java.util.Arrays.stream(keys()).map(byColumn::get).toList();
            if (key.stream().noneMatch(java.util.Objects::isNull)) {
                Row inserted = insertedRow(connection, key);
                if (inserted != null) return List.of(inserted);
            }
        }
        String sql = (selectHead() + conditions + orderBy() + (locked ? " for update" : "")).replace(SNAPSHOT_TABLE, snapshotTable);
        return select(connection, sql, parameters, 0, uniqueRejection);
    }

    /** The row of a primary key (the key values in key order), read with the emitted select of that shape. */
    /** APP key {@code readCache: invocation}: rows read by primary key may be reused within one invocation (default: never). */
    public boolean readCached() { return false; }

    /** APP key {@code readCache: caffeine|valkey}: the shared cache provider that serves this table (default: none). */
    public String sharedReadCache() { return null; }

    public final List<Row> rowsByKey(Connection connection, List<?> keyValues, boolean locked) {
        return select(connection, selects[locked ? BY_KEY_LOCKED : BY_KEY], keyParameters(keyValues), 0, null);
    }

    final Row insertedRow(Connection connection, List<?> keyValues) {
        if (!ReadIdentityCache.hasInsertImages()) return null;
        return ReadIdentityCache.inserted(connection, name(), insertKey(keyParameters(keyValues)));
    }

    private static List<?> insertKey(List<?> key) {
        return key.stream().map(value -> value instanceof BigDecimal decimal ? decimal.stripTrailingZeros()
                : RowValues.jdbc(value)).toList();
    }

    private List<Object> keyParameters(List<?> keyValues) {
        var parameters = new ArrayList<Object>(keyValues.size());
        for (int i = 0; i < keyValues.size(); i++) parameters.add(columnValue(keys()[i], RowValues.query(keyValues.get(i))));
        return parameters;
    }

    String cacheObjectId(List<?> keyValues) {
        return RowValues.objectId(keyParameters(keyValues));
    }

    /** Every row of the table, in key order, with the emitted select. */
    public final List<Row> allRows(Connection connection) {
        return select(connection, selects[ALL], List.of(), 0, null);
    }

    private List<Row> select(Connection connection, String sql, List<Object> predicateValues, int limit, String uniqueRejection) {
        try {
            return selectRows(connection, sql, predicateValues, limit, uniqueRejection);
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot query APP DDL table " + name(), failure);
        }
    }

    private record Candidate(Row row, Object[] terms) { }

    /** Runs a generated query with the terms its service binder produced. */
    public final List<Row> rowsWhere(Connection connection, String snapshotTable, TableQuery query, Object[] bound) {
        String[] sql = query.sql(snapshotTable);
        var batches = query.batches(bound);
        int limit = query.limit();
        try {
            if (batches.size() == 1 && (!query.locked() || limit == 0)) {
                var terms = batches.getFirst();
                return selectRows(connection, query.sql(query.locked() ? sql[1] : sql[0], terms), query.parameters(terms), limit, null);
            }
            // A split or limited locked read selects candidates first. Recheck each row under its lock.
            var candidates = new LinkedHashMap<String, Candidate>();
            for (var terms : batches)
                for (var row : selectRows(connection, query.sql(sql[0], terms), query.parameters(terms), limit, null))
                    candidates.putIfAbsent(row.id(), new Candidate(row, terms));
            var selected = candidates.values().stream().sorted(Comparator.comparing(Candidate::row, query::compareRows));
            var limited = (limit > 0 ? selected.limit(limit) : selected).toList();
            if (!query.locked()) return limited.stream().map(Candidate::row).toList();
            var result = new ArrayList<Row>();
            for (var candidate : limited) {
                var parameters = query.parameters(candidate.terms());
                for (String key : keys()) parameters.add(candidate.row().columns().get(key));
                result.addAll(selectRows(connection, query.sql(sql[2], candidate.terms()), parameters, 0, null));
            }
            result.sort(query::compareRows);
            return List.copyOf(result);
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot query APP DDL table " + name(), failure);
        }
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
                int performers = linked ? role.slots().size() : 0;
                while (rows.next()) {
                    if (uniqueRejection != null && !result.isEmpty()) throw new NonUniqueReadRejection(uniqueRejection);
                    result.add(readRow(rows, performers));
                }
            }
            return result;
        }
    }

    private Row readRow(ResultSet rows, int performers) throws SQLException {
        int columnCount = columns().length;
        var identity = new ArrayList<Object>(keys().length);
        for (String key : keys()) identity.add(rows.getObject(index(key) + 1));
        var columnValues = new LinkedHashMap<String, Object>();
        for (int i = 0; i < columnCount; i++)
            columnValues.put(columns()[i], "CLOB".equalsIgnoreCase(types()[i]) ? rows.getString(i + 1)
                    // an instant is read at its offset, never through java.sql.Timestamp and the JVM calendar
                    : instantColumn(i) ? rows.getObject(i + 1, java.time.OffsetDateTime.class) : rows.getObject(i + 1));
        for (int i = 0; i < performers; i++)
            columnValues.put(JdbcRoleRelationshipStore.column(role().slots().get(i)), rows.getString(columnCount + 1 + i));
        String revision = rows.getString(columnCount + performers + 1);
        return new Row(keys().length == 0 ? null : RowValues.objectId(identity), revision == null ? "0" : revision, columnValues);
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
            if (value instanceof java.time.OffsetDateTime || value instanceof java.sql.Timestamp && instantColumn(i))
                value = com.servpp.service.runtime.SppDateTimes.text(RowValues.storedInstant(value));
            facts.put(columns()[i], value);
        }
        return facts;
    }

    private boolean instantColumn(int i) {
        String type = types()[i] == null ? "" : types()[i].toUpperCase(java.util.Locale.ROOT);
        return type.contains("TIMEZONE") || type.contains("TIME ZONE");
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

    public final Optional<Object> readPlatformColumn(Connection connection, Object value, String columnName) {
        if (value == null || columnName == null) return Optional.empty();
        return readPlatformColumn(connection, keyPredicateFromValue(value), columnName);
    }

    public final Optional<Object> readPlatformColumnByObjectId(Connection connection, String objectId, String columnName) {
        if (objectId == null || columnName == null) return Optional.empty();
        return readPlatformColumn(connection, keyPredicate(objectId, null), columnName);
    }

    private Optional<Object> readPlatformColumn(Connection connection, KeyPredicate keyPredicate, String columnName) {
        int column = index(columnName);
        if (column < 0 || objectBacked()[column] || keyPredicate.values().size() != keys().length) return Optional.empty();
        String sql = "select " + identifier(columnName) + " from " + identifier(name()) + " where " + whereSql(keyPredicate.columns());
        try {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                RowValues.bind(statement, typedColumnValues(keyPredicate.columns(), keyPredicate.values()), 1);
                try (ResultSet resultSet = statement.executeQuery()) {
                    if (!resultSet.next()) return Optional.empty();
                    Object result = resultSet.getObject(1);
                    if (resultSet.next()) throw new IllegalStateException("APP DDL table " + name()
                            + " has multiple rows for " + keyPredicate.columns() + ".");
                    return Optional.ofNullable(result);
                }
            }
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

    /** The key values as bound to SQL: a part decoded from the identity text takes its column's type. */
    private List<Object> primaryKeyValues(String objectId, Object value) {
        var values = new ArrayList<Object>(primaryKeyTexts(objectId, value));
        for (int i = 0; i < values.size(); i++)
            if (values.get(i) instanceof String text) values.set(i, typedColumnValue(index(keys()[i]), text));
        return values;
    }

    /** The key values as the identity text spells them (decoded parts stay text). */
    private List<Object> primaryKeyTexts(String objectId, Object value) {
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
        var keys = primaryKeyTexts(objectId, value);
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
        if (!changedColumns(expected, current).isEmpty()) throw new IllegalStateException("PERSISTENCE_VERSION_CONFLICT");
    }

    /**
     * The ordinary columns (object-backed, not a key) whose fact on {@code expected} (a model or a stored-facts map) is
     * not the value of the stored row {@code current}. {@link #verifyImage} and the member write-back
     * (JdbcMembers) share this one comparison.
     */
    public final Set<String> changedColumns(Object expected, Map<String, Object> current) {
        Set<String> changed = new LinkedHashSet<>();
        for (int i = 0; i < columns().length; i++) {
            if (!objectBacked()[i] || java.util.Arrays.asList(keys()).contains(columns()[i])) continue;
            Object previous = read(expected, i);
            Object actual = current.get(columns()[i]);
            boolean same;
            if (json()[i]) {
                same = ParticipantSnapshotJson.matches(previous, (String) actual);
            } else if (actual instanceof java.time.OffsetDateTime || actual instanceof java.sql.Timestamp && previous instanceof java.time.Instant) {
                same = java.util.Objects.equals(RowValues.storedInstant(previous), RowValues.storedInstant(actual));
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
            if (!same) changed.add(columns()[i]);
        }
        return changed;
    }

    /**
     * The stored image of {@code value} as a write leaves the row: {@code previous} (null for a row just inserted) with
     * its object-backed columns taken from {@code value}, encoded as the writes encode them, at {@code revision}.
     */
    final Row memberImage(Object value, Row previous, String revision) {
        var columns = previous == null ? new LinkedHashMap<String, Object>() : new LinkedHashMap<>(previous.columns());
        for (int i = 0; i < columns().length; i++) {
            if (!objectBacked()[i]) continue;
            if (previous != null && java.util.Arrays.asList(keys()).contains(columns()[i])) continue;
            Object fact = read(value, i);
            columns.put(columns()[i], json()[i] ? ParticipantSnapshotJson.encode(fact) : RowValues.jdbc(fact));
        }
        return new Row(previous == null ? null : previous.id(), revision, columns);
    }

    /**
     * Copies the ordinary (object-backed, non-key) facts of one model of this table onto another, encoded and decoded as
     * a write followed by a read would carry them (a played-role copy of a stored member).
     * With {@code only} set, just those columns are copied (the others keep the target's value).
     */
    final void copyFacts(Object source, Object target, Set<String> only) {
        for (int i = 0; i < columns().length; i++) {
            if (!objectBacked()[i] || java.util.Arrays.asList(keys()).contains(columns()[i])) continue;
            if (only != null && !only.contains(columns()[i])) continue;
            Object fact = read(source, i);
            if (json()[i]) ParticipantSnapshotJson.hydrate(target, columns()[i], ParticipantSnapshotJson.encode(fact));
            else write(target, i, RowValues.jdbc(fact));
        }
    }

    public final long updateChanged(Connection connection, String objectId, Object value, Set<String> paths, Long expectedVersion) {
        ReadIdentityCache.invalidate(name());
        SharedReadCaches.written(connection, this);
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
    public final boolean updateVersioned(Connection connection, String objectId, Object value, Long expectedVersion) {
        ReadIdentityCache.invalidate(name());
        SharedReadCaches.written(connection, this);
        try {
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

    /**
     * The row of {@code objectId} (keys from {@code value} first, as the writes take them) read under the row lock, for
     * SAGA stage compensation; null for a table without a primary key or an object without its key values.
     */
    public final RowImage rowImage(Connection connection, String objectId, Object value) {
        List<Object> keyValues = primaryKeyValues(objectId, value);
        if (keys().length == 0 || keyValues.size() != keys().length) return null;
        List<String> keyColumns = new ArrayList<>();
        for (String key : keys()) keyColumns.add(identifier(key));
        return RowImage.read(connection, identifier(name()), keyColumns, keyValues);
    }

    public final void delete(Connection connection, String objectId, Object original) {
        ReadIdentityCache.invalidate(name());
        SharedReadCaches.written(connection, this);
        List<Object> keyValues = primaryKeyValues(objectId, original);
        if (keyValues.size() != keys().length || keyValues.isEmpty()) throw new IllegalStateException("PERSISTENCE_DELETE_NATIVE_KEY_MISSING");
        try (PreparedStatement statement = connection.prepareStatement("delete from " + identifier(name()) + " where " + wherePrimaryKeys())) {
            RowValues.bind(statement, keyValues, 1);
            if (statement.executeUpdate() != 1) throw new IllegalStateException("PERSISTENCE_DELETE_NATIVE_NOT_FOUND");
        } catch (SQLException failure) {
            throw new IllegalStateException("PERSISTENCE_DELETE_NATIVE_FAILED", failure);
        }
    }

    public final boolean insert(Connection connection, String objectId, Object value, boolean ifAbsent) {
        return insert(connection, objectId, value, ifAbsent, false);
    }

    final boolean insert(Connection connection, String objectId, Object value, boolean ifAbsent, boolean capture) {
        try {
            var point = ifAbsent ? connection.setSavepoint() : null;
            try {
                save(connection, objectId, value, false, null, capture);
                return true;
            } catch (IllegalStateException failure) {
                if (!(failure.getCause() instanceof SQLException sql) || !"23505".equals(sql.getSQLState())) throw failure;
                if (!ifAbsent) throw new IllegalStateException("PERSISTENCE_ALREADY_EXISTS", sql);
                connection.rollback(point);
                return false;
            } finally {
                if (point != null) connection.releaseSavepoint(point);
            }
        } catch (SQLException failure) { throw new IllegalStateException("PERSISTENCE_INSERT_FAILED", failure); }
    }

    /** Rewrites a row the caller has just read under its row lock; the locked columns stand in for the existing-values select. */
    public final void saveLocked(Connection connection, String objectId, Object value, Map<String, Object> lockedColumns) {
        save(connection, objectId, value, true, lockedColumns, false);
    }

    public final void save(Connection connection, String objectId, Object value) {
        save(connection, objectId, value, true, null, false);
    }

    private boolean hasClob() {
        for (String type : types()) if ("CLOB".equalsIgnoreCase(type)) return true;
        return false;
    }

    private void save(Connection connection, String objectId, Object value, boolean replace, Map<String, Object> lockedColumns,
                      boolean capture) {
        if (replace) ReadIdentityCache.invalidate(name());
        else ReadIdentityCache.invalidateReads(name());
        SharedReadCaches.written(connection, this);
        try {
            List<Object> primaryKeyValues = primaryKeyValues(objectId, value);
            if (primaryKeyValues.size() != keys().length) return;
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
                        if (statement.executeUpdate() == 1) return;
                    }
                } else {
                    try (PreparedStatement delete = connection.prepareStatement("delete from " + identifier(name()) + " where " + wherePrimaryKeys())) {
                        RowValues.bind(delete, primaryKeyValues, 1);
                        delete.executeUpdate();
                    }
                }
            }
            if (!replace && JdbcInsertBatch.collect(connection, this, columnValues)) return;
            insertRow(connection, columnValues, capture && versioned() && role() == null
                    && keys().length > 0 && ReadIdentityCache.tracksInserts());
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot save APP DDL table " + name(), e);
        }
    }

    private void insertRow(Connection connection, List<Object> values, boolean capture) throws SQLException {
        String sql = insertSql(versioned());
        boolean returning = false;
        if (capture) {
            var metadata = connection.getMetaData();
            returning = "PostgreSQL".equals(metadata.getDatabaseProductName());
            capture = returning || metadata.supportsGetGeneratedKeys();
        }
        if (!capture) {
            try (PreparedStatement insert = connection.prepareStatement(sql)) {
                RowValues.bind(insert, values, 1);
                insert.executeUpdate();
            }
            return;
        }
        var labels = new ArrayList<>(List.of(columns()));
        labels.add(VERSION_COLUMN);
        try (PreparedStatement insert = returning
                ? connection.prepareStatement(sql + " returning " + columnList() + ", " + VERSION_COLUMN)
                : connection.prepareStatement(sql, labels.toArray(String[]::new))) {
            RowValues.bind(insert, values, 1);
            if (!returning && insert.executeUpdate() != 1) return;
            try (ResultSet rows = returning ? insert.executeQuery() : insert.getGeneratedKeys()) {
                if (!rows.next() || rows.getMetaData().getColumnCount() != labels.size()) return;
                Row image = readRow(rows, 0);
                var key = java.util.Arrays.stream(keys()).map(image.columns()::get).toList();
                ReadIdentityCache.inserted(connection, name(), insertKey(key), image);
            }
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
                for (int i = 0; i < columns().length; i++)
                    values.add(instantColumn(i) ? resultSet.getObject(i + 1, java.time.OffsetDateTime.class) : resultSet.getObject(i + 1));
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

    final String insertSql(int count) { return insertSql(count, versioned()); }

    private String insertSql(boolean version) { return insertSql(1, version); }

    private String insertSql(int count, boolean version) {
        List<String> placeholders = new ArrayList<>();
        for (int i = 0; i < columns().length; i++) placeholders.add("?");
        String tuple = "(" + String.join(", ", placeholders) + (version ? ", 0" : "") + ")";
        return "insert into " + identifier(name()) + " (" + columnList() + (version ? ", " + VERSION_COLUMN : "")
                + ") values " + (count == 1 ? tuple : String.join(", ", Collections.nCopies(count, tuple)));
    }

    // ----- platform columns

    public final void adjustPlatformColumn(Connection connection, String objectId, Object value, String columnName, BigDecimal delta) {
        ReadIdentityCache.invalidate(name());
        SharedReadCaches.written(connection, this);
        if (!(value != null || objectId != null && !objectId.isBlank()) || columnName == null || delta == null
                || BigDecimal.ZERO.compareTo(delta) == 0) return;
        int column = index(columnName);
        if (column < 0 || objectBacked()[column]) return;
        if (value != null) insert(connection, objectId, value, true);
        try {
            List<Object> keyValues = primaryKeyValues(objectId, value);
            if (keyValues.isEmpty()) return;
            String sql = "update " + identifier(name()) + " set " + identifier(columnName) + " = coalesce("
                    + identifier(columnName) + ", 0) + ? where " + wherePrimaryKeys();
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setBigDecimal(1, delta);
                RowValues.bind(statement, keyValues, 2);
                statement.executeUpdate();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot adjust APP DDL platform column " + name() + "." + columnName, e);
        }
    }

    public final void writePlatformColumn(Connection connection, String objectId, Object value, String columnName, Object columnValue) {
        ReadIdentityCache.invalidate(name());
        SharedReadCaches.written(connection, this);
        if (!(value != null || objectId != null && !objectId.isBlank()) || columnName == null) return;
        int column = index(columnName);
        if (column < 0 || objectBacked()[column]) return;
        if (value != null) insert(connection, objectId, value, true);
        try {
            List<Object> keyValues = primaryKeyValues(objectId, value);
            if (keyValues.isEmpty()) return;
            String sql = "update " + identifier(name()) + " set " + identifier(columnName) + " = ? where " + wherePrimaryKeys();
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setObject(1, RowValues.jdbc(columnValue));
                RowValues.bind(statement, keyValues, 2);
                statement.executeUpdate();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot write APP DDL platform column " + name() + "." + columnName, e);
        }
    }

    public final void compareVersion(Connection connection, String objectId, Object value, String columnName, Object expectedVersion) {
        ReadIdentityCache.invalidate(name());
        int column = index(columnName);
        if (column < 0 || objectBacked()[column]) throw new IllegalStateException("PLATFORM_VERSION_COLUMN_REQUIRED");
        if (!(expectedVersion instanceof Number)) throw new IllegalStateException("PERSISTENCE_VERSION_REQUIRED");
        long expected = new BigDecimal(expectedVersion.toString()).longValueExact();
        long next = Math.addExact(expected, 1L);
        try {
            var keyValues = primaryKeyValues(objectId, value);
            String sql = "update " + identifier(name()) + " set " + identifier(columnName) + " = ? where "
                    + wherePrimaryKeys() + " and " + identifier(columnName) + " = ?";
            try (var statement = connection.prepareStatement(sql)) {
                statement.setLong(1, next);
                RowValues.bind(statement, keyValues, 2);
                statement.setLong(keyValues.size() + 2, expected);
                if (statement.executeUpdate() != 1) throw new IllegalStateException("PERSISTENCE_VERSION_CONFLICT");
            }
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

    /**
     * The owner column of a default member table whose member key is unique only within one array of one owner: the
     * row is identified by that column (the owning array and owner) and the member key. Null for every other table.
     */
    public String memberOwnerColumn() { return null; }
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
