package com.servpp.service.repository;

import static com.servpp.service.runtime.AppDdlCatalog.RoleStorage.*;

import java.math.BigDecimal;
import java.sql.Connection;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.servpp.service.runtime.AppDdlCatalog;

public class JdbcObjectRepository implements ObjectRepository {
    private final JdbcObjectSnapshotStore store;
    private final ObjectMapper objectMapper;
    private final java.util.Map<String, TableOps> tables;
    private final StoredFacts storedFacts;
    private AppDdlCatalog appDdlCatalog;
    private QuantumRepositoryFacts quantumFacts;
    private JdbcRoleRelationshipStore roleRelationships;
    private NativeUpdateExecutor nativeUpdates = NativeUpdateExecutor.jdbc();
    /** The repository the shared state belongs to (participant revisions name it), and the connection of a bound view. */
    private final JdbcObjectRepository root;
    private final java.sql.Connection bound;
    private enum ReadRoute { DEFAULT, PRIMARY, REPLICA }
    private final ReadRoute route;

    public JdbcObjectRepository useNativeUpdateExecutor(NativeUpdateExecutor executor) {
        nativeUpdates = Objects.requireNonNull(executor);
        tables.values().forEach(table -> table.attach(nativeUpdates, store.getTableName()));
        return this;
    }

    /** The generated stored forms of the APP tables this repository serves (one per business type). */
    public JdbcObjectRepository useTables(java.util.Collection<? extends TableOps> stored) {
        referencing = null;
        for (TableOps table : stored) tables.put(table.businessType(), table.attach(nativeUpdates, store.getTableName()));
        return this;
    }

    /** An empty performer of a stored role relationship: the generated table's typed {@code create()}. */
    protected Object newPerformer(AppDdlCatalog.Performer performer) {
        TableOps table = tables.get(performer.type());
        return table == null ? null : table.create();
    }

    private TableOps ops(String type) {
        TableOps table = tables.get(type);
        if (table == null) throw new IllegalStateException("PERSISTENCE_TABLE_NOT_GENERATED: " + type);
        return table;
    }

    public void useQuantumFacts(com.servpp.service.transaction.QuantumFactLedger ledger, java.util.Collection<String> attributes) {
        quantumFacts = new QuantumRepositoryFacts(objectMapper, ledger, tables::get, attributes, store);
        storedFacts.useQuantum(quantumFacts.attributes());
    }

    /**
     * The committed value of a quantum fact of one stored object, read from the ledger this repository hydrates from
     * (the local journal, or a quantum service), for test expectations; empty when {@code property} is not a quantum
     * fact of {@code type} or the position was never opened.
     */
    public java.util.Optional<java.math.BigDecimal> currentQuantumFact(String type, String objectId, String property) {
        return quantumFacts == null ? java.util.Optional.empty() : quantumFacts.current(type, objectId, property);
    }

    /** Replay durable technical opening tasks after restart or a transient ledger outage. */
    public void recoverQuantumOpenings() { if (quantumFacts != null) quantumFacts.recoverOpenings(); }

    /** The stored image of a participant, decided by the generated tables (no catalog). */
    private Object ordinary(Object value) {
        Object facts = storedFacts.of(value);
        // Stored whole (not projected to columns and keys), a participant is a tree: one that refers back to itself is
        // refused inside the transaction.
        if (facts == value) com.servpp.service.ngr.ModelFacts.requireAcyclic(value);
        return facts;
    }

    private Boolean referencing;

    /** True when some table stores references or keeps facts out: stored images are then projected. */
    private boolean referencing() {
        Boolean known = referencing;
        if (known == null) {
            known = false;
            for (TableOps table : tables.values())
                if (table.role() != null || table.excludedFacts().length > 0 || table.queried()) { known = true; break; }
            referencing = known;
        }
        return known;
    }
    private void hydrateQuantum(ObjectSnapshot snapshot, Object value) {
        if (quantumFacts != null) quantumFacts.hydrate(snapshot.objectType(), snapshot.objectId(), value);
    }

    public JdbcObjectRepository(JdbcObjectSnapshotStore store, ObjectMapper objectMapper) {
        this.store = store;
        this.objectMapper = objectMapper;
        this.tables = new java.util.LinkedHashMap<>();
        this.storedFacts = new StoredFacts(tables::get, fact -> {
            com.servpp.service.ngr.ModelFacts.requireAcyclic(fact);
            return objectMapper.convertValue(fact, Object.class);
        }, this::referencing);
        this.root = this;
        this.bound = null;
        this.route = ReadRoute.DEFAULT;
    }

    /** A view of {@code root} whose reads and writes run on {@code connection} (the caller's {@code LocalTx}). */
    private JdbcObjectRepository(JdbcObjectRepository root, java.sql.Connection connection, ReadRoute route) {
        this.store = root.store; this.objectMapper = root.objectMapper; this.tables = root.tables; this.storedFacts = root.storedFacts;
        this.appDdlCatalog = root.appDdlCatalog; this.quantumFacts = root.quantumFacts; this.roleRelationships = root.roleRelationships;
        this.nativeUpdates = root.nativeUpdates; this.referencing = root.referencing;
        this.root = root; this.bound = connection; this.route = route;
    }

    /** Connection-bound writes and the revisions they advance identify the same repository. */
    JdbcObjectRepository root() { return root; }

    @Override public ObjectRepository on(java.sql.Connection connection) { return new JdbcObjectRepository(root, Objects.requireNonNull(connection), ReadRoute.DEFAULT); }

    @Override public ObjectRepository readView(java.sql.Connection borrowed) {
        return borrowed == null ? new JdbcObjectRepository(root, bound, ReadRoute.PRIMARY)
                : new JdbcObjectRepository(root, borrowed, ReadRoute.REPLICA);
    }

    /**
     * SAGA stage compensation: the object's rows as they are now, under the row lock: its table row (by primary
     * key), its stored snapshot and its role links. Null (not restorable) for a keyless table or a type with quantum
     * facts (their openings are not row state).
     */
    @Override public WriteImage writeImage(String objectType, String objectId, Object value) {
        if (quantumFacts != null && quantumFacts.attributes().containsKey(objectType)) return null;
        var connection = enlisted();
        var parts = new java.util.ArrayList<RowImage>();
        var ids = new java.util.LinkedHashSet<String>();
        ids.add(objectId);
        if (mapped(objectType)) {
            var table = ops(objectType);
            RowImage row = table.rowImage(connection, objectId, value == null ? null : ordinary(value));
            if (row == null) return null;
            parts.add(row);
            if (value != null) {
                try { ids.add(table.physicalId(objectId, ordinary(value))); } catch (IllegalStateException keyless) { return null; }
            }
        }
        for (String id : ids)
            parts.add(RowImage.read(connection, store.getTableName(), List.of("object_type", "object_id"), List.of(objectType, id)));
        String links = roleRelationships == null ? null : roleRelationships.performerTable(objectType);
        if (links != null) for (String id : ids)
            parts.add(RowImage.read(connection, SqlIdentifiers.render(links), List.of(ROLE_TYPE, ROLE_ID), List.of(objectType, id)));
        return new WriteImage(store.getDataSource(), objectType + ":" + objectId, parts);
    }

    public JdbcObjectSnapshotStore getStore() {
        return store;
    }
    @Override public Object transactionResourceIdentity() { return store.getDataSource(); }
    public boolean hasIndependentIdentity(String objectType) {
        TableOps table = tables.get(objectType);
        return table != null && table.role() != null && table.role().independent();
    }

    public JdbcObjectRepository useAppDdlCatalog(AppDdlCatalog catalog) {
        appDdlCatalog = catalog;
        roleRelationships = catalog == null ? null : new JdbcRoleRelationshipStore(catalog,objectMapper,this::newPerformer);
        return this;
    }

    public boolean isAppDdlCatalogEnabled() {
        return !tables.isEmpty();
    }

    public void adjustAppDdlPlatformColumn(String objectType, Object value, String columnName, BigDecimal delta) {
        adjustAppDdlPlatformColumn(objectType, null, value, columnName, delta);
    }

    public void adjustAppDdlPlatformColumn(String objectType, String objectId, Object value,
                                           String columnName, BigDecimal delta) {
        if (mapped(objectType)) {
            var table = ops(objectType);
            if (value != null && delta != null && delta.signum() != 0) {
                if (!table.platformColumn(columnName)) return;
                executeInTransaction(() -> {
                    String id = table.physicalId(objectId, value);
                    save(objectType, id, value);
                    table.adjustPlatformColumn(enlisted(), id, null, columnName, delta);
                });
            } else writing(connection -> table.adjustPlatformColumn(connection, objectId, value, columnName, delta));
        }
    }

    public void writeAppDdlPlatformColumn(String objectType, Object value, String columnName, Object columnValue) {
        writeAppDdlPlatformColumn(objectType, null, value, columnName, columnValue);
    }

    public void writeAppDdlPlatformColumn(String objectType, String objectId, Object value,
                                          String columnName, Object columnValue) {
        if (mapped(objectType)) writing(connection -> ops(objectType).writePlatformColumn(connection, objectId, value, columnName, columnValue));
    }

    public Optional<Object> readAppDdlPlatformColumn(String objectType, Object value, String columnName) {
        if (!mapped(objectType)) return Optional.empty();
        return reading(connection -> ops(objectType).readPlatformColumn(connection, value, columnName));
    }

    public Optional<Object> readAppDdlPlatformColumnByObjectId(String objectType, String objectId, String columnName) {
        if (!mapped(objectType)) return Optional.empty();
        return reading(connection -> ops(objectType).readPlatformColumnByObjectId(connection, objectId, columnName));
    }

    @Override
    public void save(String objectType, String objectId, Object value) {
        saveWritten(objectType, objectId, value);
    }

    /** Each path already knows whether it inserted the row: no statement is added to report it. */
    @Override
    public boolean saveWritten(String objectType, String objectId, Object value) {
        if (!mapped(objectType)) {
            boolean inserted = onOpen(connection -> store.saveWritten(connection, objectType, objectId, ordinary(value)), "Cannot save object snapshot " + objectType + ":" + objectId);
            saveRoleRelationships(objectType, objectId, value);
            return inserted;
        }
        boolean[] inserted = {false};
        executeInTransaction(() -> {
            var table = ops(objectType);
            Object facts = ordinary(value);
            String id = table.physicalId(objectId, facts);
            if (table.versioned()) {
                // Version column (default): one statement that overwrites under the row lock and bumps the version.
                if (!table.updateVersioned(enlisted(), id, facts, null)) {
                    table.insert(enlisted(), id, facts, false);
                    inserted[0] = true;
                }
                saveRoleRelationships(objectType, id, value);
                return;
            }
            var row = physicalRow(objectType, id, true);
            if (row.isPresent()) {
                stored(objectType, id).ifPresent(stored ->
                        table.verifyImage(storedFacts(stored), row.get().columns()));
                table.saveLocked(enlisted(), id, facts, row.get().columns());
            } else {
                table.insert(enlisted(), id, facts, false);
                inserted[0] = true;
            }
            onOpen(connection -> { store.save(connection, objectType, id, facts); return null; }, "Cannot save object snapshot " + objectType + ":" + id);
            saveRoleRelationships(objectType, id, value);
        });
        return inserted[0];
    }

    @Override public void verifyWriteTransaction() {
        if (bound != null) JdbcObjectSnapshotStore.verifyWriteTransaction(bound); else store.verifyWriteTransaction();
    }

    @Override public void insert(String objectType, String objectId, Object value) {
        if (com.servpp.service.runtime.DatabaseInitializationContext.isActive()) {
            insertIfAbsent(objectType, objectId, value);
            return;
        }
        insertFacts(objectType, objectId, value, false);
    }

    @Override public void insertIfAbsent(String objectType, String objectId, Object value) {
        insertFacts(objectType, objectId, value, true);
    }

    @Override public boolean insertIfAbsentWritten(String objectType, String objectId, Object value) {
        return insertFacts(objectType, objectId, value, true);
    }

    private boolean insertFacts(String objectType, String objectId, Object value, boolean ifAbsent) {
        verifyWriteTransaction();
        Object facts = ordinary(value);
        boolean inserted;
        String savedRevision = null;
        if (mapped(objectType)) {
            var table = ops(objectType);
            inserted = table.insert(enlisted(), objectId, facts, ifAbsent, !hasQuantumFacts(objectType));
            if (inserted && !table.versioned()) savedRevision = onOpen(connection -> store.saveInserted(connection, objectType, objectId, facts), "Cannot save object snapshot " + objectType + ":" + objectId);
        } else if (ifAbsent) inserted = store.insertIfAbsent(enlisted(), objectType, objectId, facts);
        else {
            store.insert(enlisted(), objectType, objectId, facts);
            inserted = true;
        }
        if (inserted) {
            saveRoleRelationships(objectType,objectId,value);
            if (quantumFacts != null) quantumFacts.initialize(objectType, objectId, value);
            if (mapped(objectType) && ops(objectType).versioned())
                RepositoryParticipantSnapshots.loadedByInsert(value, root, new ObjectSnapshot(objectType, objectId, null, null, "0"));
            // The snapshot just written: its revision is known, no read back (only the revision is kept).
            else if (savedRevision != null)
                RepositoryParticipantSnapshots.loadedByInsert(value, root, new ObjectSnapshot(objectType, objectId, null, null, savedRevision));
            else stored(objectType, objectId).ifPresent(snapshot -> RepositoryParticipantSnapshots.loadedByInsert(value, root, snapshot));
            acknowledgeAfterCommit(value);
        } else {
            RepositoryParticipantSnapshots.skippedInsert(value, root, objectType, objectId);
            if (com.servpp.service.runtime.DatabaseInitializationContext.isActive() && quantumFacts != null)
                quantumFacts.initialize(objectType, objectId, value);
        }
        return inserted;
    }

    boolean confirmSkippedInsert(ObjectRepository origin, String type, String id) {
        // A mapped insert can violate another unique index. Check the primary key on the write connection.
        return root == origin && (!mapped(type)
                || new JdbcObjectRepository(root, bound, ReadRoute.PRIMARY).physicalRow(type, id, false).isPresent());
    }

    @Override public void update(String objectType, String objectId, Object value) {
        String revision = requiredRevision(value, objectType, objectId);
        String next = persistUpdate(objectType,objectId,value,revision);
        saveRoleRelationships(objectType,objectId,value);
        RepositoryParticipantSnapshots.advanced(value, root, objectType, objectId, next);
    }

    private void acknowledgeAfterCommit(Object value) {
        if (value instanceof com.servpp.service.runtime.ChangeTrackedParticipant)
            com.servpp.service.jdbc.JdbcTransactionScope.afterCommit(store.getDataSource(),
                    com.servpp.service.runtime.PropertyChanges.acknowledgement(value));
    }

    private Object storedFacts(ObjectSnapshot snapshot) {
        try { return ParticipantStoredIdentities.encoded(objectMapper, snapshot.payloadJson()); }
        catch (java.io.IOException failure) { throw new IllegalStateException("PERSISTENCE_FACTS_INVALID", failure); }
    }

    // Hold the physical lock through both the revision CAS and the native write.
    private String prepareMappedUpdate(String type, String id, Object value, String revision) {
        return prepareMappedUpdate(type, id, value, revision, null);
    }

    /** {@code lockedSnapshot[0]} receives the snapshot read under the row lock, when one was read. */
    private String prepareMappedUpdate(String type, String id, Object value, String revision, ObjectSnapshot[] lockedSnapshot) {
        if (!mapped(type)) return revision;
        verifyWriteTransaction();
        // A version-column table needs no lock read: the conditional update is the compare-and-set and takes the lock.
        var table = ops(type);
        if (table.versioned()) return revision;
        var row = physicalRow(type, id, true).orElseThrow(() -> new IllegalStateException("PERSISTENCE_NOT_FOUND"));
        if (revision != null && !revision.equals(row.revision())) throw new IllegalStateException("PERSISTENCE_VERSION_CONFLICT");
        var stored = stored(type, id);
        if (stored.isPresent()) {
            table.verifyImage(storedFacts(stored.get()), row.columns());
            if (lockedSnapshot != null) lockedSnapshot[0] = stored.get();
            return revision;
        }
        // A first writer must also protect the interval between its revision-zero read and this lock.
        Object previous;
        if (revision != null) {
            previous = ordinary(RepositoryParticipantSnapshots.require(value));
            table.verifyImage(previous, row.columns());
        } else {
            Object baseline = table.create();
            table.populate(row, baseline);
            previous = ordinary(baseline);
        }
        store.insert(enlisted(), type, id, previous);
        return stored(type, id).orElseThrow().revision();
    }

    private String persistUpdate(String objectType,String objectId,Object value,String revision) {
        ObjectSnapshot[] locked = new ObjectSnapshot[1];
        revision = prepareMappedUpdate(objectType, objectId, value, revision, locked);
        if (mapped(objectType) && ops(objectType).versioned())
            return persistVersionedUpdate(objectType, objectId, value, revision);
        Object facts = ordinary(value);
        var selectedFields = com.servpp.service.technical.UpdateFieldPlans.fields(value);
        if (selectedFields.isPresent()) {
            // The snapshot read under this transaction's row lock is still current (its writers hold that lock).
            var stored = locked[0] != null ? locked[0]
                    : stored(objectType,objectId).orElseThrow(() -> new IllegalStateException("PERSISTENCE_NOT_FOUND"));
            var patch = ParticipantUpdatePatch.create(facts,stored,selectedFields.get(),objectMapper);
            if (mapped(objectType)) {
                try { ops(objectType).validateUpdateIdentity(objectMapper.readerFor(Object.class).with(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readValue(stored.payloadJson()),patch.facts()); }
                catch (java.io.IOException failure) { throw new IllegalStateException("PERSISTENCE_PATCH_INVALID",failure); }
            }
            String next = writeRevision(objectType,objectId,patch.facts(),revision);
            if (mapped(objectType)) ops(objectType).updateChanged(enlisted(), objectId,patch.facts(),patch.paths(),null);
            com.servpp.service.jdbc.JdbcTransactionScope.afterCommit(store.getDataSource(),
                    com.servpp.service.runtime.PropertyChanges.acknowledgement(value));
            return next;
        }
        validateFullUpdateIdentity(objectType,objectId,facts,locked[0]);
        String next = writeRevision(objectType,objectId,facts,revision);
        updateAllMappedFacts(objectType,objectId,facts);
        acknowledgeAfterCommit(value);
        return next;
    }

    /** Update of a version-column row: {@code ... where key and spp_version = ?}, version + 1; 0 rows is a conflict. */
    private String persistVersionedUpdate(String objectType, String objectId, Object value, String revision) {
        if (revision == null) throw new IllegalStateException("PERSISTENCE_READ_REVISION_REQUIRED");
        long expected = Long.parseLong(revision);
        Object facts = ordinary(value);
        var selectedFields = com.servpp.service.technical.UpdateFieldPlans.fields(value);
        long next;
        if (selectedFields.isPresent()) {
            var patch = ParticipantUpdatePatch.create(facts, new ObjectSnapshot(objectType, objectId, "{}", null, revision), selectedFields.get(), objectMapper);
            ops(objectType).validateVersionedIdentity(objectId, patch.facts());
            next = ops(objectType).updateChanged(enlisted(), objectId, patch.facts(), patch.paths(), expected);
            com.servpp.service.jdbc.JdbcTransactionScope.afterCommit(store.getDataSource(),
                    com.servpp.service.runtime.PropertyChanges.acknowledgement(value));
        } else {
            ops(objectType).validateVersionedIdentity(objectId, facts);
            var fields = new java.util.LinkedHashSet<String>();
            objectMapper.valueToTree(facts).fieldNames().forEachRemaining(fields::add);
            next = ops(objectType).updateChanged(enlisted(), objectId, facts, fields, expected);
            acknowledgeAfterCommit(value);
        }
        return Long.toString(next);
    }

    private void validateFullUpdateIdentity(String objectType,String objectId,Object facts) {
        validateFullUpdateIdentity(objectType, objectId, facts, null);
    }

    /** {@code locked}: the snapshot this transaction already read under the row lock, else null (read here). */
    private void validateFullUpdateIdentity(String objectType,String objectId,Object facts,ObjectSnapshot locked) {
        if (!mapped(objectType)) return;
        var stored = locked != null ? locked
                : stored(objectType,objectId).orElseThrow(() -> new IllegalStateException("PERSISTENCE_NOT_FOUND"));
        try {
            Object previous = objectMapper.readerFor(Object.class)
                    .with(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readValue(stored.payloadJson());
            ops(objectType).validateUpdateIdentity(previous,facts);
        } catch (java.io.IOException failure) { throw new IllegalStateException("PERSISTENCE_FACTS_INVALID",failure); }
    }
    private void updateAllMappedFacts(String objectType,String objectId,Object facts) {
        if (!mapped(objectType)) return;
        var fields = new java.util.LinkedHashSet<String>();
        objectMapper.valueToTree(facts).fieldNames().forEachRemaining(fields::add);
        // Update the existing row, including explicit nulls; do not delete/reinsert identities or foreign-key targets.
        ops(objectType).updateChanged(enlisted(), objectId,facts,fields,null);
    }

    private boolean optimisticConcurrency() {
        return appDdlCatalog == null || appDdlCatalog.optimisticConcurrency();
    }

    private String requiredRevision(Object value, String objectType, String objectId) {
        return optimisticConcurrency() ? RepositoryParticipantSnapshots.requireRevision(value, root, objectType, objectId) : null;
    }

    private String writeRevision(String objectType, String objectId, Object facts, String revision) {
        if (optimisticConcurrency()) return store.updateRevision(enlisted(), objectType, objectId, facts, revision);
        store.update(enlisted(), objectType, objectId, facts, null, null);
        return stored(objectType, objectId).orElseThrow().revision();
    }

    @Override public void updateFromRead(String objectType, String objectId, Object value) {
        update(objectType, objectId, value);
    }

    @Override public void delete(String objectType, String objectId) {
        Object original;
        if (mapped(objectType)) {
            verifyWriteTransaction();
            var row = physicalRow(objectType, objectId, true).orElseThrow(() -> new IllegalStateException("PERSISTENCE_NOT_FOUND"));
            var snapshot = ops(objectType).versioned()
                    ? Optional.<ObjectSnapshot>empty() : stored(objectType, objectId);
            if (snapshot.isPresent()) {
                original = storedFacts(snapshot.get());
                ops(objectType).verifyImage(original, row.columns());
                store.delete(enlisted(), objectType, objectId);
            } else original = row.columns();
        } else {
            store.delete(enlisted(), objectType, objectId);
            if (roleRelationships != null) roleRelationships.delete(enlisted(), objectType, objectId);
            return;
        }
        if (roleRelationships != null) roleRelationships.delete(enlisted(), objectType, objectId);
        if (mapped(objectType)) ops(objectType).delete(enlisted(), objectId, original);
    }

    @Override public void prepareUnidentifiedParticipant(String objectType,Object participant) {
        if (hasIndependentIdentity(objectType))
            RepositoryParticipantSnapshots.prepareTransientIdentity(participant,objectType);
    }

    @Override public java.util.Map<String,Object> platformFacts(String objectType,String objectId) {
        var result = new java.util.HashMap<String,Object>();
        TableOps table = tables.get(objectType);
        if (table != null) for (int i = 0; i < table.columns().length; i++) {
            String column = table.columns()[i];
            if (!table.objectBacked()[i] && !column.startsWith("spp_performer_"))
                readAppDdlPlatformColumnByObjectId(objectType, objectId, column).ifPresent(value -> result.put(column, value));
        }
        return java.util.Map.copyOf(result);
    }
    @Override public void compareAndSetPlatform(String objectType,String objectId,Object value,String column,Object expectedVersion) {
        verifyWriteTransaction();
        if (!mapped(objectType)) throw new IllegalStateException("PLATFORM_VERSION_REQUIRES_APP_DDL");
        String revision = requiredRevision(value, objectType, objectId);
        ops(objectType).compareVersion(enlisted(), objectId, value, column, expectedVersion);
        String next = persistUpdate(objectType,objectId,value,revision);
        saveRoleRelationships(objectType,objectId,value);
        RepositoryParticipantSnapshots.advanced(value, root, objectType, objectId, next);
    }

    @Override public void compareAndSet(String objectType, String objectId, Object value,
                                       String versionPath, Object expectedVersion) {
        if (mapped(objectType) && ops(objectType).versioned()) {
            compareAndSetVersioned(objectType, objectId, value, versionPath, expectedVersion);
            return;
        }
        if (mapped(objectType)) prepareMappedUpdate(objectType, objectId, value, requiredRevision(value, objectType, objectId));
        Object facts = ordinary(value);
        var selectedFields = com.servpp.service.technical.UpdateFieldPlans.fields(value);
        if (selectedFields.isPresent()) {
            var stored = stored(objectType,objectId).orElseThrow(() -> new IllegalStateException("PERSISTENCE_NOT_FOUND"));
            // Explicit APP version advancement occurs after update.before and is always persisted.
            var fields = new java.util.LinkedHashSet<>(selectedFields.get()); fields.add(versionPath);
            var patch = ParticipantUpdatePatch.create(facts,stored,fields,objectMapper);
            if (mapped(objectType)) {
                try { ops(objectType).validateUpdateIdentity(objectMapper.readerFor(Object.class).with(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readValue(stored.payloadJson()),patch.facts()); }
                catch (java.io.IOException failure) { throw new IllegalStateException("PERSISTENCE_PATCH_INVALID",failure); }
            }
            store.update(enlisted(), objectType,objectId,patch.facts(),versionPath,expectedVersion);
            if (mapped(objectType)) ops(objectType).updateChanged(enlisted(), objectId,patch.facts(),patch.paths(),null);
            com.servpp.service.jdbc.JdbcTransactionScope.afterCommit(store.getDataSource(),com.servpp.service.runtime.PropertyChanges.acknowledgement(value));
            stored(objectType,objectId).ifPresent(snapshot -> RepositoryParticipantSnapshots.advanced(value,root,objectType,objectId,snapshot.revision()));
        } else {
            validateFullUpdateIdentity(objectType,objectId,facts);
            store.update(enlisted(), objectType,objectId,facts,versionPath,expectedVersion);
            updateAllMappedFacts(objectType,objectId,facts);
            acknowledgeAfterCommit(value);
        }
        saveRoleRelationships(objectType,objectId,value);
    }

    /** Explicit APP version condition on a version-column row: compare the locked fact, then the versioned write. */
    private void compareAndSetVersioned(String objectType, String objectId, Object value, String versionPath, Object expectedVersion) {
        verifyWriteTransaction();
        var row = physicalRow(objectType, objectId, true).orElseThrow(() -> new IllegalStateException("PERSISTENCE_NOT_FOUND"));
        var table = ops(objectType);
        String column = table.columnForPath(versionPath).orElse(null);
        Object current = column == null ? null : row.columns().get(column);
        boolean same = current instanceof Number a && expectedVersion instanceof Number b
                ? new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString())) == 0 : Objects.equals(current, expectedVersion);
        if (!same) throw new IllegalStateException("PERSISTENCE_VERSION_CONFLICT");
        long expected = Long.parseLong(row.revision());
        Object facts = ordinary(value);
        var selectedFields = com.servpp.service.technical.UpdateFieldPlans.fields(value);
        long next;
        if (selectedFields.isPresent()) {
            var fields = new java.util.LinkedHashSet<>(selectedFields.get()); fields.add(versionPath);
            var patch = ParticipantUpdatePatch.create(facts, new ObjectSnapshot(objectType, objectId, "{}", null, row.revision()), fields, objectMapper);
            next = table.updateChanged(enlisted(), objectId, patch.facts(), patch.paths(), expected);
            com.servpp.service.jdbc.JdbcTransactionScope.afterCommit(store.getDataSource(), com.servpp.service.runtime.PropertyChanges.acknowledgement(value));
            RepositoryParticipantSnapshots.advanced(value, root, objectType, objectId, Long.toString(next));
        } else {
            var names = new java.util.LinkedHashSet<String>();
            objectMapper.valueToTree(facts).fieldNames().forEachRemaining(names::add);
            table.updateChanged(enlisted(), objectId, facts, names, expected);
            acknowledgeAfterCommit(value);
        }
        saveRoleRelationships(objectType, objectId, value);
    }

    @Override
    public Optional<ObjectSnapshot> find(String objectType, String objectId) {
        if (mapped(objectType)) return physicalRow(objectType, objectId, false).map(row -> physicalSnapshot(objectType, row));
        return stored(objectType, objectId);
    }

    @Override
    public <T> Optional<T> findForUpdate(String objectType, String objectId, Class<T> type) {
        verifyWriteTransaction();
        if (mapped(objectType)) return physicalRow(objectType, objectId, true)
                .map(row -> materialize(objectType, row, type));
        return store.findForUpdate(enlisted(), objectType, objectId).map(value -> read(value, type));
    }

    @Override public <T> T withQueryConnection(ConnectionWork<T> work) {
        try {
            var open = transactionConnection();
            if (open.isPresent()) {
                var connection = open.get();
                try { return work.apply(connection); }
                finally { ReadIdentityCache.forgetInserted(connection); }
            }
            try (var connection = store.getDataSource().getConnection()) { return work.apply(connection); }
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException("QUERY_EXECUTION_FAILED", e);
        }
    }

    /** The snapshot of one object, read on the bound or open connection, else on a short-lived one. */
    private Optional<ObjectSnapshot> stored(String objectType, String objectId) {
        return onOpen(connection -> store.find(connection, objectType, objectId), "Cannot query object snapshot " + objectType + ":" + objectId);
    }

    /** Snapshot-store work on the bound or open connection, else in a JDBC transaction of its own. */
    private <T> T onOpen(com.servpp.service.jdbc.JdbcTransactionScope.JdbcWork<T> work, String failure) {
        try {
            var open = transactionConnection();
            return open.isPresent() ? work.execute(open.get()) : com.servpp.service.jdbc.JdbcTransactionScope.execute(store.getDataSource(), work);
        } catch (java.sql.SQLException e) { throw new IllegalStateException(failure, e); }
    }

    /** The connection of the open repository transaction: table writes run only inside one. */
    private java.sql.Connection enlisted() {
        return transactionConnection().orElseThrow(() -> new IllegalStateException("PERSISTENCE_REPOSITORY_NOT_ENLISTED"));
    }

    /** A table read on the open transaction's connection, else on a short-lived connection of its own. */
    private <T> T reading(java.util.function.Function<java.sql.Connection, T> work) {
        var open = transactionConnection();
        if (open.isPresent()) return work.apply(open.get());
        try (var connection = store.getDataSource().getConnection()) { return work.apply(connection); }
        catch (java.sql.SQLException failure) { throw new IllegalStateException("Cannot query APP DDL table", failure); }
    }

    /** A table write in the open transaction, or in a transaction of its own when none is open. */
    private void writing(java.util.function.Consumer<java.sql.Connection> work) {
        if (bound != null) { work.accept(bound); return; }
        try {
            com.servpp.service.jdbc.JdbcTransactionScope.execute(store.getDataSource(), connection -> { work.accept(connection); return null; });
        } catch (java.sql.SQLException failure) { throw new IllegalStateException("Cannot execute repository transaction", failure); }
    }

    @Override public java.util.Optional<java.sql.Connection> transactionConnection() {
        if (bound != null) return Optional.of(bound);
        return com.servpp.service.jdbc.JdbcTransactionScope.currentConnection(store.getDataSource());
    }

    @Override public void executeInTransaction(Runnable action) {
        if (bound != null) { action.run(); return; }
        try {
            com.servpp.service.jdbc.JdbcTransactionScope.execute(store.getDataSource(), connection -> {
                action.run(); return null;
            });
        } catch (java.sql.SQLException failure) {
            throw new IllegalStateException("Cannot execute repository transaction", failure);
        }
    }

    public <T> Optional<T> find(String objectType, String objectId, Class<T> type) {
        if (mapped(objectType)) return physicalRow(objectType, objectId, false)
                .map(row -> materialize(objectType, row, type));
        return stored(objectType, objectId).map(row -> read(row, type));
    }

    public <T> T require(String objectType, String objectId, Class<T> type) {
        return find(objectType, objectId, type)
                .orElseThrow(() -> new IllegalStateException(objectType + " not found: " + objectId));
    }

    private List<ObjectSnapshot> currentRows(String type) {
        if (route == ReadRoute.DEFAULT) return store.findCurrentByType(type);
        return onOpen(connection -> store.findCurrentByType(connection, type), "Cannot read " + type);
    }

    @Override
    public <T> List<T> findAll(String objectType, Class<T> type) {
        if (mapped(objectType)) return physicalValues(objectType, List.of(), List.of(), type, false, null);
        return currentRows(objectType).stream()
                .filter(snapshot -> snapshot.objectType().equals(objectType))
                .map(snapshot -> read(snapshot, type))
                .toList();
    }

    @Override
    public <T> List<T> findBy(String objectType, String keyPath, Object keyValue, Class<T> type) {
        if (objectType == null || keyPath == null || type == null) {
            return List.of();
        }
        if (mapped(objectType)) return physicalValues(objectType, List.of(keyPath), java.util.Collections.singletonList(keyValue), type, false, null);
        return currentRows(objectType).stream()
                .filter(snapshot -> snapshot.objectType().equals(objectType))
                .map(snapshot -> read(snapshot, type))
                .filter(value -> Objects.equals(readPath(completeQueryFacts(objectType, value, List.of(keyPath)), keyPath), keyValue))
                .toList();
    }

    @Override
    public <T> List<T> findBy(String objectType, List<String> keyPaths, List<?> keyValues, Class<T> type) {
        if (objectType == null || keyPaths == null || keyValues == null || keyPaths.size() != keyValues.size()
                || type == null) {
            return List.of();
        }
        if (keyPaths.isEmpty()) {
            return findAll(objectType, type);
        }
        if (keyPaths.size() == 1) {
            return findBy(objectType, keyPaths.get(0), keyValues.get(0), type);
        }
        if (mapped(objectType)) return physicalValues(objectType, keyPaths, keyValues, type, false, null);
        return currentRows(objectType).stream()
                .filter(snapshot -> snapshot.objectType().equals(objectType))
                .map(snapshot -> read(snapshot, type))
                .filter(value -> pathsMatch(completeQueryFacts(objectType, value, keyPaths), keyPaths, keyValues))
                .toList();
    }

    @Override
    public <T> List<T> findWhere(String objectType, TableQuery query, Object[] bound, Class<T> type) {
        var table = ops(objectType);
        if (query.locked()) verifyWriteTransaction();
        Function<Connection, List<TableOps.Row>> load = connection -> table.rowsWhere(connection, store.getTableName(), query, bound);
        var cache = query.singleTable() && !query.locked() ? queryCache(table) : null;
        var rows = cache == null ? reading(load) : cachedQuery(cache, table, query, Arrays.asList(bound), load);
        return rows.stream().map(row -> materialize(objectType, row, type)).toList();
    }

    @Override
    public <T> Optional<T> findUniqueBy(String objectType, List<String> paths, List<?> values, Class<T> type,
                                        String rejectionCode, boolean locked) {
        if (tables.isEmpty()) throw new IllegalStateException("Unique reads require mapped APP columns");
        if (locked) verifyWriteTransaction();
        if (paths.isEmpty() || paths.size() != values.size()) throw new IllegalArgumentException("QUERY_KEY_ARITY");
        return physicalValues(objectType, paths, values, type, locked, rejectionCode).stream().findFirst();
    }

    @Override
    public <T> List<T> findByForUpdate(String objectType, List<String> keyPaths, List<?> keyValues, Class<T> type) {
        verifyWriteTransaction();
        if (keyPaths.size() != keyValues.size()) throw new IllegalArgumentException("QUERY_KEY_ARITY");
        if (mapped(objectType)) return physicalValues(objectType, keyPaths, keyValues, type, true, null);
        // Lock only candidate identities, in stable order, and check their locked values again.
        List<T> values = new java.util.ArrayList<>();
        store.findByType(objectType).stream()
                .filter(snapshot -> pathsMatch(completeQueryFacts(objectType, read(snapshot, type), keyPaths), keyPaths, keyValues))
                .sorted(java.util.Comparator.comparing(ObjectSnapshot::objectId))
                .forEach(snapshot -> findForUpdate(objectType, snapshot.objectId(), type)
                        .filter(value -> pathsMatch(completeQueryFacts(objectType, value, keyPaths), keyPaths, keyValues)).ifPresent(values::add));
        return values;
    }

    private static final ThreadLocal<java.util.Set<List<String>>> QUERY_COMPLETIONS =
            ThreadLocal.withInitial(java.util.HashSet::new);

    /** Conditions on inherited facts must be evaluated after the role's identity query completes its performers. */
    private <T> T completeQueryFacts(String objectType, T value, List<String> paths) {
        if (appDdlCatalog == null) return value;
        var table = appDdlCatalog.tableForBusinessType(objectType).orElse(null);
        if (table == null || table.queryService().isBlank() || paths.stream().noneMatch(path -> {
            String local = path.startsWith(objectType + ".") ? path.substring(objectType.length() + 1) : path;
            return table.excludedFacts().contains(local.split("\\.")[0]);
        })) return value;
        String identity = RepositoryParticipantSnapshots.objectIdentity(value, objectType).orElseThrow();
        var key = List.of(table.queryService(), identity);
        var active = QUERY_COMPLETIONS.get();
        if (!active.add(key)) throw new IllegalStateException("PERSISTENCE_ROLE_QUERY_CYCLE: " + table.queryService());
        try {
            com.servpp.service.runtime.LocalDomainServices.invoke(table.queryService(),
                    new Object[]{value}, new Class<?>[]{value.getClass()},
                    new String[][]{table.excludedFacts().toArray(String[]::new)},
                    new String[][]{new String[0]}, new boolean[]{false}, true);
            com.servpp.service.runtime.PropertyChanges.clean(value);
            return value;
        } finally {
            active.remove(key);
            if (active.isEmpty()) QUERY_COMPLETIONS.remove();
        }
    }

    /** True when {@code type} is a version-column table and its row exists (read under lock when asked). */
    public boolean versionedRowExists(String type, String id, boolean lock) {
        if (!mapped(type) || !ops(type).versioned()) return false;
        return physicalRow(type, id, lock).isPresent();
    }

    /** Stored rows of one type for inspection: the physical rows of a mapped table as facts (the same image {@link #find} gives), else the snapshot images. */
    public List<ObjectSnapshot> storedSnapshots(String objectType) {
        if (mapped(objectType))
            return reading(connection -> ops(objectType).allRows(connection)).stream().map(row -> physicalSnapshot(objectType, row)).toList();
        return store.findByType(objectType);
    }

    /** A physical row as a snapshot: its facts, and the revision token of the row (the version column, or the mirror token of a snapshot table). */
    private ObjectSnapshot physicalSnapshot(String objectType, TableOps.Row row) {
        return new ObjectSnapshot(objectType, row.id(), objectMapper.valueToTree(physicalFacts(objectType, row)).toString(), null, row.revision());
    }

    /** The stored spelling of a type name, ignoring case; the name itself when nothing is stored under it. */
    public String storedTypeName(String name) {
        for (TableOps table : tables.values())
            if (table.businessType().equalsIgnoreCase(name)) return table.businessType();
        for (var snapshot : store.findAll()) if (snapshot.objectType().equalsIgnoreCase(name)) return snapshot.objectType();
        return name;
    }

    boolean mapped(String type) {
        return tables.containsKey(type);
    }

    private Optional<TableOps.Row> physicalRow(String type, String id, boolean locked) {
        var table = ops(type);
        List<String> keys = table.keyColumns().size() == 1 ? List.of(id)
                : CompositeObjectId.decode(id, table.keyColumns().size());
        if (keys.isEmpty()) return Optional.empty();
        var open = transactionConnection();
        if (open.isPresent()) {
            var inserted = table.insertedRow(open.get(), keys);
            if (inserted != null) return Optional.of(inserted);
        }
        if (route == ReadRoute.PRIMARY)
            return reading(connection -> table.rowsByKey(connection, keys, locked)).stream().findFirst();
        if (table.sharedReadCache() != null) return sharedRow(table, keys, locked);
        if (route == ReadRoute.REPLICA || !table.readCached())
            return reading(connection -> table.rowsByKey(connection, keys, locked)).stream().findFirst();
        // APP key readCache: invocation. A row read by key is kept for the rest of the scenario invocation.
        if (!locked) {
            var cached = ReadIdentityCache.get(table.name(), keys);
            if (cached != null) return Optional.of(cached);
        }
        var row = reading(connection -> table.rowsByKey(connection, keys, locked)).stream().findFirst();
        if (row.isPresent()) ReadIdentityCache.put(table.name(), keys, ordinaryRow(table, row.get()));
        return row;
    }

    /**
     * APP key readCache: caffeine|valkey. A read without a lock of a table the open transaction has not written is
     * answered by the shared cache. Only the original repository fills a miss under the lookup epoch.
     * A replica can still be behind the commit that advanced that epoch.
     */
    private Optional<TableOps.Row> sharedRow(TableOps table, List<String> keys, boolean locked) {
        var cache = SharedReadCaches.bind(table);
        var open = transactionConnection();
        if (locked || open.isPresent() && SharedReadCaches.dirty(open.get(), table.name()))
            return reading(connection -> table.rowsByKey(connection, keys, locked)).stream().findFirst();
        if (cache instanceof SharedReadCache.Agreed agreed) {
            var snapshot = agreed.snapshot(SharedReadCaches.normal(table.name()), () -> reading(table::allRows)
                    .stream().map(row -> ordinaryRow(table, row)).toList());
            return Optional.ofNullable(snapshot.get(table.cacheObjectId(keys)));
        }
        var found = SharedReadCaches.lookup(cache, table.name(), keys);
        if (found.row() != null) return Optional.of(found.row());
        var row = reading(connection -> table.rowsByKey(connection, keys, false)).stream().findFirst();
        if (route == ReadRoute.DEFAULT && row.isPresent())
            SharedReadCaches.put(cache, table.name(), found.epoch(), keys, ordinaryRow(table, row.get()));
        return row;
    }

    private <T> List<T> physicalValues(String type, List<String> paths, List<?> values, Class<T> model,
                                        boolean locked, String rejection) {
        var table = ops(type);
        boolean local = paths.stream().allMatch(path -> table.columnForPath(path).isPresent());
        if (!local && rejection != null) throw new IllegalArgumentException("No mapped column for " + paths);
        Function<Connection, List<TableOps.Row>> load = connection -> paths.isEmpty() && !locked && rejection == null
                ? table.allRows(connection)
                : table.rows(connection, store.getTableName(), local ? paths : List.of(), local ? values : List.of(), locked, rejection);
        var cache = local && !locked ? queryCache(table) : null;
        var rows = cache == null ? reading(load)
                : cachedQuery(cache, table, new KeyedQuery(List.copyOf(paths), rejection != null), values, load);
        return rows.stream().map(row -> materialize(type, row, model))
                .filter(value -> local || pathsMatch(completeQueryFacts(type, value, paths), paths, values)).toList();
    }

    private Stream<String> quantumColumns(TableOps table) {
        if (quantumFacts == null) return Stream.empty();
        String type = table.businessType();
        return quantumFacts.attributes().getOrDefault(type, Set.of()).stream()
                .map(property -> table.columnForPath(property)).flatMap(Optional::stream);
    }

    private TableOps.Row ordinaryRow(TableOps table, TableOps.Row row) {
        // The normal JDBC row has no quantum columns. Some store adapters keep them in the same table.
        var columns = quantumColumns(table).toList();
        if (columns.isEmpty()) return row;
        var ordinary = new LinkedHashMap<>(row.columns());
        columns.forEach(ordinary::remove);
        return new TableOps.Row(row.id(), row.revision(), ordinary);
    }

    private boolean hasQuantumFacts(String type) {
        return quantumFacts != null && quantumFacts.attributes().containsKey(type);
    }

    private SharedReadCache.QueryResults queryCache(TableOps table) {
        if (!"caffeine".equals(table.sharedReadCache()) || route == ReadRoute.PRIMARY
                || !table.versioned() || table.role() != null) return null;
        // If an adapter exposes quantum SQL columns, query membership or ordering might depend on them.
        if (quantumColumns(table).findAny().isPresent()) return null;
        for (boolean json : table.json()) if (json) return null;
        var open = transactionConnection();
        if (open.isPresent() && SharedReadCaches.dirty(open.get(), table.name())) return null;
        return SharedReadCaches.bind(table) instanceof SharedReadCache.QueryResults cache ? cache : null;
    }

    private record KeyedQuery(List<String> paths, boolean unique) { }

    private List<TableOps.Row> cachedQuery(SharedReadCache.QueryResults cache, TableOps table, Object query, List<?> terms,
                                           Function<Connection, List<TableOps.Row>> load) {
        var key = List.of(root, query, terms.stream().map(JdbcObjectRepository::queryKeyValue).toList());
        return SharedReadCaches.readQuery(cache, table.name(), key, route == ReadRoute.DEFAULT, () -> reading(load));
    }

    private static Object queryKeyValue(Object value) {
        if (value instanceof List<?> list) return list.stream().map(JdbcObjectRepository::queryKeyValue).toList();
        if (value instanceof java.util.Date date) return List.of(date.getClass(), date.clone());
        if (value instanceof byte[] bytes) return java.nio.ByteBuffer.wrap(bytes.clone()).asReadOnlyBuffer();
        return value;
    }

    private java.util.Map<String,Object> physicalFacts(String type, TableOps.Row row) {
        return ops(type).physicalFacts(row, objectMapper);
    }

    private <T> T materialize(String type, TableOps.Row row, Class<T> model) {
        var table = ops(type);
        if (model != table.modelClass()) {
            Object view = table.view(row, model);
            if (view == null) throw new IllegalStateException("PERSISTENCE_MODEL_NOT_GENERATED: " + model.getName() + " for " + type);
            finishRead(type, row, view);
            return model.cast(view);
        }
        T target = model.cast(table.create());
        populate(type, row, target);
        return target;
    }

    private void populate(String type, TableOps.Row row, Object target) {
        var table = ops(type);
        if (table.modelClass().isInstance(target)) table.populate(row, target);
        else table.populateView(row, target);
        finishRead(type, row, target);
    }

    private void finishRead(String type, TableOps.Row row, Object target) {
        if (row.id() != null) RepositoryParticipantSnapshots.attachIdentity(target, type, row.id());
        var evidence = new ObjectSnapshot(type, row.id(), null, null, row.revision());
        if (quantumFacts != null) quantumFacts.hydrate(type, row.id(), target, true);
        roleRelationships.loadMapped(type, row.columns(), target);
        com.servpp.service.runtime.ParticipantRelationshipQueries.complete(target,appDdlCatalog,tables::get);
        com.servpp.service.runtime.PropertyChanges.clean(target);
        if (row.id() != null) {
            RepositoryParticipantSnapshots.loaded(target, root, evidence, ops(type).platformColumns(row));
        }
    }

    @Override
    public <T> T hydrate(String objectType, String objectId, T target) {
        if (!hydrateIfPresent(objectType,objectId,target)) { throw new IllegalStateException(objectType + " not found: " + objectId); }
        return target;
    }

    @Override
    public <T> boolean hydrateIfPresent(String objectType, String objectId, T target) {
        if (mapped(objectType)) {
            var table = ops(objectType);
            var key = table.keyPredicate(objectId, target);
            if (key.values().isEmpty()) return false;
            var rows = reading(connection -> table.rows(connection, store.getTableName(), key.columns(), key.values(), false, null));
            if (rows.size() > 1) throw new IllegalStateException("APP DDL table " + table.name()
                    + " has multiple rows for " + key.columns() + ".");
            if (rows.isEmpty()) return false;
            populate(objectType, rows.get(0), target);
            return true;
        }
        var snapshot = stored(objectType, objectId);
        snapshot.ifPresent(value -> readInto(value, target));
        return snapshot.isPresent();
    }

    private <T> void readInto(ObjectSnapshot snapshot, T target) {
        try {
            ParticipantStoredIdentities.decodeInto(objectMapper,snapshot.payloadJson(),target);
            // Relationship query keys need the private identity before completing nested facts.
            RepositoryParticipantSnapshots.attachIdentity(target, snapshot.objectType(), snapshot.objectId());
            hydrateQuantum(snapshot, target);
            if (roleRelationships != null) onOpen(connection -> { roleRelationships.load(connection, snapshot.objectType(), snapshot.objectId(), target); return null; }, "ROLE_RELATIONSHIP_READ_FAILED");
            com.servpp.service.runtime.ParticipantRelationshipQueries.complete(target,appDdlCatalog,tables::get);
            com.servpp.service.runtime.PropertyChanges.clean(target);
            RepositoryParticipantSnapshots.loaded(target, root, snapshot);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Cannot hydrate " + snapshot.objectType()
                    + " object " + snapshot.objectId(), e);
        }
    }

    private <T> T read(ObjectSnapshot snapshot, Class<T> type) {
        try {
            T value = ParticipantStoredIdentities.decode(objectMapper,snapshot.payloadJson(),type);
            // Recursive relationship queries must cache this row under its actual private identity.
            RepositoryParticipantSnapshots.attachIdentity(value, snapshot.objectType(), snapshot.objectId());
            hydrateQuantum(snapshot, value);
            if (roleRelationships != null) onOpen(connection -> { roleRelationships.load(connection, snapshot.objectType(), snapshot.objectId(), value); return null; }, "ROLE_RELATIONSHIP_READ_FAILED");
            com.servpp.service.runtime.ParticipantRelationshipQueries.complete(value,appDdlCatalog,tables::get);
            com.servpp.service.runtime.PropertyChanges.clean(value);
            RepositoryParticipantSnapshots.loaded(value, root, snapshot);
            return value;
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Cannot read " + snapshot.objectType()
                    + " object " + snapshot.objectId(), e);
        }
    }

    private void saveRoleRelationships(String type,String identity,Object value) {
        if (roleRelationships != null) roleRelationships.save(enlisted(),type,identity,value);
    }

    private Object readPath(Object value, String keyPath) {
        Object current = value;
        for (String segment : keyPath.split("\\.")) {
            current = readProperty(current, segment);
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    private boolean pathsMatch(Object value, List<String> keyPaths, List<?> keyValues) {
        for (int i = 0; i < keyPaths.size(); i++) {
            if (!Objects.equals(readPath(value, keyPaths.get(i)), keyValues.get(i))) {
                return false;
            }
        }
        return true;
    }

    private Object readProperty(Object value, String propertyName) {
        if (value == null) {
            return null;
        }
        Class<?> type = value.getClass();
        TableOps table = tables.get(type.getSimpleName());
        var storage = table == null ? null : table.role();
        if ("@storageIdentity".equals(propertyName)
                || storage != null && storage.independent() && storage.primaryKey().equalsIgnoreCase(propertyName)) {
            return RepositoryParticipantSnapshots.objectIdentity(value, type.getSimpleName())
                    .orElseThrow(() -> new IllegalStateException("PERSISTENCE_READ_IDENTITY_REQUIRED"));
        }
        return com.servpp.service.ngr.ModelFacts.readLoose(value, propertyName);
    }

    private boolean propertyMatches(String actual, String expected) {
        return normalized(actual).equals(normalized(expected));
    }

    private String normalized(String value) {
        return value == null ? "" : value.replace("_", "").replace(".", "").toLowerCase(Locale.ROOT);
    }
}
