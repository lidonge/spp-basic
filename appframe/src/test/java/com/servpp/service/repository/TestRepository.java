package com.servpp.service.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.runtime.AppDdlCatalog;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Test-only repository: stands in for the generated per-entity tables with tables built from an ad hoc APP catalog, so
 * the repository algorithms can be exercised without running the generator. The facts are read by name from the model.
 */
public final class TestRepository extends JdbcObjectRepository {
    public TestRepository(JdbcObjectSnapshotStore store, ObjectMapper mapper) { super(store, mapper); }

    @Override public JdbcObjectRepository useAppDdlCatalog(AppDdlCatalog catalog) {
        super.useAppDdlCatalog(catalog);
        if (catalog != null) {
            var tables = tables(catalog);
            byType.clear();
            byType.putAll(tables);
            useTables(tables.values());
        }
        return this;
    }

    private final java.util.Map<String, TableOps> byType = new java.util.HashMap<>();

    /** The stand-in table of a business type (test code reaches its emitted constants). */
    TableOps table(String type) { return byType.get(type); }

    /** The test tables of an ad hoc catalog by business type (stand-ins for the generated tables). */
    public static java.util.Map<String, TableOps> tables(AppDdlCatalog catalog) {
        var tables = new java.util.LinkedHashMap<String, TableOps>();
        for (var table : catalog.tables())
            tables.put(table.businessType(), new CatalogTable(table, catalog.roleStorage().get(table.businessType()), catalog));
        return tables;
    }

    /** Whether stored images are projected for this catalog (roles, excluded facts or query services). */
    public static boolean referencing(AppDdlCatalog catalog) {
        return !(catalog.roleStorage().isEmpty() && catalog.tables().stream().allMatch(table -> table.excludedFacts().isEmpty() && table.queryService().isBlank()));
    }

    private static final ObjectMapper FACTS = new ObjectMapper().findAndRegisterModules()
            .configure(com.fasterxml.jackson.databind.SerializationFeature.FAIL_ON_EMPTY_BEANS, false);

    private static final class CatalogTable extends TableOps {
        private final AppDdlCatalog.Table table;
        @Override public boolean readCached() { return table.invocationCache(); }
        @Override public String sharedReadCache() { return table.sharedCache(); }
        private final AppDdlCatalog catalog;
        private final String[] columns, types, normalized, keys, platformKeys;
        private final boolean[] objectBacked, json;
        private final Role role;
        private final Owner[] owners;

        CatalogTable(AppDdlCatalog.Table table, AppDdlCatalog.RoleStorage storage, AppDdlCatalog catalog) {
            this.table = table;
            this.catalog = catalog;
            var cols = new ArrayList<>(table.columns());
            if (storage != null && storage.performerTable().isBlank()) for (var performer : storage.performers()) {
                String column = JdbcRoleRelationshipStore.column(performer.slot());
                if (cols.stream().noneMatch(existing -> existing.name().equals(column)))
                    cols.add(new AppDdlCatalog.Column(column, "CLOB", 0, 0, true, false));
            }
            columns = cols.stream().map(AppDdlCatalog.Column::name).toArray(String[]::new);
            types = cols.stream().map(AppDdlCatalog.Column::type).toArray(String[]::new);
            normalized = java.util.Arrays.stream(columns).map(name -> name.replace("_", "").toLowerCase(java.util.Locale.ROOT)).toArray(String[]::new);
            objectBacked = new boolean[cols.size()];
            json = new boolean[cols.size()];
            for (int i = 0; i < cols.size(); i++) { objectBacked[i] = cols.get(i).objectBacked(); json[i] = cols.get(i).json(table); }
            keys = table.primaryKeys().toArray(String[]::new);
            platformKeys = table.primaryKeys().size() == 1 ? table.platformPrimaryKeys().toArray(String[]::new) : new String[0];
            role = storage == null ? null : new Role(storage.type(), storage.primaryKey(), storage.independent(), storage.performerTable(),
                    storage.performers().stream().map(AppDdlCatalog.Performer::slot).toList());
            var found = new ArrayList<Owner>();
            for (var other : catalog.roleStorage().values()) if (other.independent()) found.add(new Owner(other.type(), other.primaryKey()));
            owners = found.toArray(Owner[]::new);
        }

        @Override public String businessType() { return table.businessType(); }
        @Override public String[] excludedFacts() { return table.excludedFacts().toArray(String[]::new); }
        @Override public String[] snapshotFacts() { return table.snapshotFacts().toArray(String[]::new); }
        @Override public boolean queried() { return !table.queryService().isBlank(); }
        @Override public boolean platformKeyed() { return !table.platformPrimaryKeys().isEmpty(); }
        @Override public boolean objectKeyed() { return !table.objectBackedPrimaryKeys().isEmpty(); }
        /** Test-only: resolves the key paths at run time (the generator resolves them for the generated tables). */
        @SuppressWarnings("unchecked")
        @Override public Map<String, Object> referenceKeys(Object original) {
            Map<String, Object> keys = new java.util.LinkedHashMap<>();
            for (String column : table.objectBackedPrimaryKeys()) {
                String path = TestStorageKeys.path(original, column, catalog);
                String[] parts = path.split("\\.");
                Map<String, Object> cursor = keys;
                for (int i = 0; i < parts.length - 1; i++) cursor = (Map<String, Object>) cursor.computeIfAbsent(parts[i], ignored -> new java.util.LinkedHashMap<>());
                Object identity = ObjectPropertyAccess.read(original, path);
                if ("@storageIdentity".equals(parts[parts.length - 1])) {
                    Object owner = parts.length == 1 ? original : ObjectPropertyAccess.read(original, String.join(".", java.util.Arrays.copyOf(parts, parts.length - 1)));
                    cursor.put(ParticipantStoredIdentities.MARKER, Map.of("type", owner.getClass().getSimpleName(), "id", identity));
                } else cursor.put(parts[parts.length - 1], identity);
            }
            return keys;
        }
        @Override public java.util.List<Object> keyFacts(Object original) {
            var values = new ArrayList<Object>();
            for (String column : table.objectBackedPrimaryKeys())
                values.add(ObjectPropertyAccess.read(original, TestStorageKeys.path(original, column, catalog)));
            return values;
        }
        @Override public String name() { return table.name(); }
        @Override public boolean versioned() { return table.versioned(); }
        @Override protected String[] columns() { return columns; }
        @Override protected String[] types() { return types; }
        @Override protected boolean[] objectBacked() { return objectBacked; }
        @Override protected boolean[] json() { return json; }
        @Override protected String[] keys() { return keys; }
        @Override protected String[] platformKeys() { return platformKeys; }
        @Override protected Role role() { return role; }
        @Override protected Owner[] owners() { return owners; }
        @Override protected String[] normalizedColumns() { return normalized; }
        @Override protected Object read(Object model, int column) {
            if (model instanceof Map<?, ?> facts) return factOf(facts, columns[column]);
            for (String key : platformKeys) if (key.equals(columns[column])) {
                var identity = RepositoryParticipantSnapshots.objectIdentity(model, table.businessType());
                if (identity.isPresent()) return identity.get();
            }
            if (model == null) return null;
            return factOf(FACTS.convertValue(model, Map.class), columns[column]);
        }
        @Override protected void write(Object model, int column, Object value) {
            var nested = new java.util.LinkedHashMap<String, Object>();
            java.util.Map<String, Object> level = nested;
            String[] segments = columns[column].split("_");
            for (int i = 0; i < segments.length - 1; i++) {
                var next = new java.util.LinkedHashMap<String, Object>();
                level.put(segments[i], next);
                level = next;
            }
            level.put(segments[segments.length - 1], value);
            try {
                FACTS.copy().configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
                        .readerForUpdating(model).readValue(FACTS.writeValueAsString(nested));
            } catch (java.io.IOException failure) { throw new IllegalStateException("PERSISTENCE_FACTS_INVALID", failure); }
        }
        @Override public Object create() { throw new UnsupportedOperationException(); }
        @Override public String[] ddl(boolean postgres) { return new String[0]; }
        @Override public Object view(TableOps.Row row, Class<?> type) {
            return FACTS.copy().configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
                    .convertValue(physicalFacts(row, FACTS), type);
        }
        @Override public Object createView(Class<?> type) {
            try { var c = type.getDeclaredConstructor(); c.setAccessible(true); return c.newInstance(); }
            catch (ReflectiveOperationException failure) { return null; }
        }
        @Override protected String selectHead() { return selectSql(List.of(), List.of(), 0, false); }
        @Override protected String orderBy() { return keys.length == 0 ? "" : " order by " + String.join(", ", java.util.Arrays.stream(keys).map(key -> "p." + SqlIdentifiers.render(key)).toList()); }
        @Override protected String[] selects() {
            var conditions = java.util.Arrays.stream(keys).map(key -> "p." + SqlIdentifiers.render(key) + " = ?").toList();
            var order = List.of(keys);
            return new String[]{
                    selectSql(conditions, order, 0, false),
                    selectSql(conditions, order, 0, true),
                    selectSql(List.of(), order, 0, false)};
        }

        /** The select of one query shape (test copy of the generator's renderer). */
        private String selectSql(List<String> conditions, List<String> order, int limit, boolean locked) {
            var projections = new ArrayList<String>();
            if (role != null && !role.performerTable().isBlank()) {
                for (String slot : role.slots())
                    projections.add("(select link.performer_key from " + SqlIdentifiers.render(role.performerTable())
                            + " link where link.role_type=? and link.performer_type=? and link.role_id=p."
                            + SqlIdentifiers.render(role.primaryKey()) + ") as " + SqlIdentifiers.render("link_" + slot));
                }
            var keyCasts = java.util.Arrays.stream(keys).map(key -> "cast(p." + SqlIdentifiers.render(key) + " as varchar)").toList();
            String match = keyCasts.isEmpty() ? "1 = 0" : keyCasts.size() == 1 ? "s.object_id = " + keyCasts.get(0)
                    : "s.composite_key = " + keyCasts.stream().map(key -> "replace(replace(" + key + ",'%','%25'),'|','%7C')")
                    .collect(java.util.stream.Collectors.joining(" || '|' || "));
            String orderSql = order.isEmpty() ? "" : " order by " + order.stream().map(column -> "p." + SqlIdentifiers.render(column))
                    .collect(java.util.stream.Collectors.joining(", "));
            String revision = table.versioned() ? ", p." + VERSION_COLUMN
                    : ", (select s.revision_token from " + SNAPSHOT_TABLE + " s where s.object_type = ? and " + match + ")";
            var projected = new ArrayList<String>();
            for (String column : columns) projected.add("p." + SqlIdentifiers.render(column));
            return "select " + String.join(", ", projected) + (projections.isEmpty() ? "" : ", " + String.join(", ", projections))
                    + revision + " from " + SqlIdentifiers.render(table.name()) + " p"
                    + (conditions.isEmpty() ? "" : " where " + String.join(" and ", conditions))
                    + orderSql + (limit > 0 ? " fetch first " + limit + " rows only" : "")
                    + (locked ? " for update" : "");
        }
        @Override public Class<?> modelClass() { return Void.class; }
    }
    /** Test performers have no generated table: construct the catalog's Java type (test code). */
    @Override protected Object newPerformer(AppDdlCatalog.Performer performer) {
        try { return Class.forName(performer.javaType(), true, Thread.currentThread().getContextClassLoader()).getConstructor().newInstance(); }
        catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
    }
}
