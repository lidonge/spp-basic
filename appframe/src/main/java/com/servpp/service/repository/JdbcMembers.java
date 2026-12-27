package com.servpp.service.repository;

import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.ngr.LocalTx;
import com.servpp.service.ngr.QuantumGraph;
import com.servpp.service.ngr.QuantumStores;
import com.servpp.service.ngr.ModelFacts;
import com.servpp.service.runtime.ParticipantCollections;
import com.servpp.service.transaction.JdbcQuantumJournalStore;
import com.servpp.service.transaction.QuantumMemberStore;

import java.math.BigDecimal;
import java.sql.*;
import java.util.*;
import java.util.function.*;

/** One owner's view of an independently stored member table. Reads are keyed until the program iterates. */
public final class JdbcMembers<T> extends AbstractList<T> {
    private final JdbcQuantumJournalStore store;
    private final QuantumMemberStore remote;
    private final Map<String, Object> versions = new HashMap<>();
    private final TableOps table;
    /** The snapshot store of a table with APP {@code concurrency: snapshot}; null for the default version-column table. */
    private final JdbcObjectSnapshotStore snapshots;
    private final String links, owner, binding;
    private final boolean unique;
    private final Function<T, Object> key, order;
    private final BiConsumer<T, Map<String, BigDecimal>> hydrate;
    private final List<String> attributes, references;
    private final Map<String,T> loaded = new LinkedHashMap<>();
    private final Map<List<?>, Object> identities = ReadIdentityCache.memberIdentities();
    /**
     * The owner column value of an owner-scoped member table (the generated table names its owner column): the owning
     * array (links table) and owner, encoded. A row is then identified by it and the member key; null when the member
     * key is system-wide and identifies the row alone.
     */
    private final String scope;
    private List<T> rows;

    public JdbcMembers(TableOps table, String links, Object owner, Function<T, Object> key, Function<T, Object> order,
                       List<String> attributes, BiConsumer<T, Map<String, BigDecimal>> hydrate, List<String> references,
                       String binding, boolean unique) {
        this(table, links, owner, key, order, attributes, hydrate, references, binding, unique, null);
    }

    /**
     * A member table with APP {@code concurrency: snapshot} has no version column: its revision is the one of
     * the mirror row in the snapshot store of {@code repository}, the repository that serves the read, as for every
     * other table. The generator passes it for such tables only.
     */
    public JdbcMembers(TableOps table, String links, Object owner, Function<T, Object> key, Function<T, Object> order,
                       List<String> attributes, BiConsumer<T, Map<String, BigDecimal>> hydrate, List<String> references,
                       String binding, boolean unique, ObjectRepository repository) {
        this.binding = binding;
        this.unique = unique;
        var stores = QuantumStores.current();
        remote = !attributes.isEmpty() && stores.getQuantumAccessAdapter() instanceof QuantumMemberStore members ? members : null;
        this.store = remote == null ? (JdbcQuantumJournalStore) stores.getQuantumJournalStore() : null;
        this.snapshots = repository == null ? null : repository instanceof JdbcObjectRepository jdbc ? jdbc.getStore()
                : failSnapshotStore(table, repository);
        this.table = table.attach(null, snapshots == null ? table.name() : snapshots.getTableName());
        this.links = links;
        this.owner = Objects.requireNonNull(owner).toString();
        this.scope = table.memberOwnerColumn() == null ? null : scopeOf(links, this.owner);
        this.key = key;
        this.order = order;
        this.hydrate = hydrate;
        this.attributes = attributes;
        this.references = references;
    }

    /** The owner column value of one array of one owner; refused, never cut, when it is longer than the column. */
    static String scopeOf(String links, String owner) {
        String scope = CompositeObjectId.encode(List.of(links, owner));
        if (scope.length() > OWNER_LENGTH) throw new IllegalStateException("MEMBER_OWNER_TOO_LONG: the owner " + owner + " of "
                + links + " encodes to " + scope.length() + " characters; the member table's owner column holds " + OWNER_LENGTH);
        return scope;
    }

    private static final int OWNER_LENGTH = 512;

    /** The identity of the row of member key {@code id} in this view: the key, or the owner column value and the key. */
    private String rowId(String id) {
        return scope == null ? id : CompositeObjectId.encode(List.of(scope, id));
    }

    /** The primary key values of the row of member key {@code id}, in the table's key order. */
    private List<?> keyValues(String id) {
        return scope == null ? List.of(id) : List.of(scope, id);
    }

    private static final String MEMBERSHIPS = "member-memberships";

    /**
     * The arrays an owner-scoped member object is in during the invocation: the owner column values of the views that
     * read it from storage or added it, less those it was removed from. Kept with the member identities, so a rollback
     * forgets it with them.
     */
    @SuppressWarnings("unchecked")
    private static Map<Object, Set<String>> memberships(Map<List<?>, Object> identities) {
        return (Map<Object, Set<String>>) identities.computeIfAbsent(List.of(MEMBERSHIPS),
                k -> Collections.synchronizedMap(new IdentityHashMap<Object, Set<String>>()));
    }

    private static final String HOMES = "member-homes";

    /**
     * The owner column value of the array an owner-scoped member object was last read from or added to. Unlike its
     * memberships it is kept when the member is removed, so a quantum update that removes a member and moves its value
     * in one step still names the position the member's row had.
     */
    @SuppressWarnings("unchecked")
    private static Map<Object, String> homes(Map<List<?>, Object> identities) {
        return (Map<Object, String>) identities.computeIfAbsent(List.of(HOMES),
                k -> Collections.synchronizedMap(new IdentityHashMap<Object, String>()));
    }

    private void joined(Object member) {
        memberships(identities).computeIfAbsent(member, k -> new LinkedHashSet<>()).add(scope);
        homes(identities).put(member, scope);
    }

    private void left(Object member) {
        var scopes = memberships(identities).get(member);
        if (scopes != null) scopes.remove(scope);
    }

    /**
     * The quantum position identity of a member whose key is unique only within its array of its owner: the owner
     * column value of the one array it is in, and its key, as its row is identified. A member just removed keeps the
     * position of the array it left. A member never in an array (a transfer to it before it is added) has no owner to
     * name, and one in two arrays has two: both are refused rather
     * than keyed by the member key alone.
     */
    public static String positionId(Object member, String type, Object key) {
        if (key == null || key.toString().isBlank())
            throw new IllegalStateException("STRUCTURED_QUANTUM_REQUIRES_KEY_VALUE: " + type);
        var identities = ReadIdentityCache.memberIdentities();
        var scopes = memberships(identities).get(member);
        if (scopes == null || scopes.isEmpty()) {
            String home = homes(identities).get(member);
            if (home != null) return CompositeObjectId.encode(List.of(home, key.toString()));
            String copied = copiedOwner(identities, member, key.toString());
            if (copied != null) return CompositeObjectId.encode(List.of(copied, key.toString()));
            throw new IllegalStateException("MEMBER_OWNER_UNKNOWN: a " + type + " (key " + key + ") moves quantum value before it is"
                    + " in an array; its array and owner identify it, so add it to its array before the transfer");
        }
        if (scopes.size() > 1) throw shared(type, key.toString());
        return CompositeObjectId.encode(List.of(scopes.iterator().next(), key.toString()));
    }

    /**
     * The owner of the stored member an argument value copy stands for: the one row of its type and key read in this
     * invocation. A copy shares the stored member's positions (as for system-wide keys); with no such row, or rows of
     * that key under two owners, it has no owner to name.
     */
    private static String copiedOwner(Map<List<?>, Object> identities, Object member, String key) {
        if (!com.servpp.service.ngr.QuantumGraph.isArgument(member)) return null;
        var owners = new LinkedHashSet<String>();
        for (var entry : identities.entrySet()) {
            var value = entry.getValue();
            if (entry.getKey().size() != 3 || value == member || value == null || value.getClass() != member.getClass()) continue;
            var parts = CompositeObjectId.decode(String.valueOf(entry.getKey().get(2)), 2);
            if (parts.size() == 2 && parts.get(1).equals(key)) owners.add(parts.get(0));
        }
        return owners.size() == 1 ? owners.iterator().next() : null;
    }

    private static IllegalStateException shared(String type, String key) {
        return new IllegalStateException("MEMBER_SHARED_WITHOUT_GLOBAL_KEY: a " + type + (key == null ? "" : " (key " + key + ")")
                + " is in two arrays at once;"
                + " its key is unique only within one array of one owner. A member in two arrays at once needs a system-wide key:"
                + " number(...) on the service that appends it, or an APP key");
    }

    /** At commit: an owner-scoped member object in two arrays at once would be two rows of one member. */
    private void checkSharedAtCommit(LocalTx tx) {
        var map = memberships(identities);
        String marker = "member-shared-check:" + System.identityHashCode(map);
        if (identities.putIfAbsent(List.of(marker, tx), Boolean.TRUE) != null) return;
        tx.beforeCommitLast(() -> {
            identities.remove(List.of(marker, tx));
            synchronized (map) {
                for (var entry : map.entrySet())
                    if (entry.getValue().size() > 1) throw shared(entry.getKey().getClass().getSimpleName(), null);
            }
        });
    }

    private static JdbcObjectSnapshotStore failSnapshotStore(TableOps table, ObjectRepository repository) {
        throw new IllegalStateException("MEMBER_SNAPSHOT_STORE_REQUIRED: " + table.name() + " has APP concurrency: snapshot, which needs a JDBC object snapshot store; "
                + repository.getClass().getName() + " has none");
    }

    @FunctionalInterface
    private interface Read<R> { R run(Connection connection) throws SQLException; }

    private <R> R read(Read<R> action) {
        var source = store.getDataSource();
        var enlisted = JdbcTransactionScope.currentConnection(source);
        try (var owned = enlisted.isEmpty() ? source.getConnection() : null) {
            return action.run(enlisted.orElse(owned));
        } catch (SQLException failure) { throw new IllegalStateException("MEMBER_READ_FAILED", failure); }
    }

    @SuppressWarnings("unchecked")
    private T load(Connection connection, String id) {
        var known = loaded.get(id);
        if (known != null) return known;
        // No computeIfAbsent on the identity map: remembering the baseline writes into the same map, and a write
        // from inside the mapping function breaks a ConcurrentHashMap (Recursive update) or a HashMap.
        String rowId = rowId(id);
        var identity = List.of(store, table.name(), rowId);
        var member = (T) identities.get(identity);
        if (member == null) {
            var value = (T) table.create();
            var row = table.rowsByKey(connection, keyValues(id), false).getFirst();
            table.populate(row, value);
            hydrate.accept(value, store.findCurrentValues(attributes, rowId));
            var shared = (T) identities.putIfAbsent(identity, value);
            if (shared == null) {
                ReadIdentityCache.memberRead(value);
                remember(rowId, value, row);
                if (scope != null) joined(value);
                member = value;
            } else {
                member = shared;
            }
        }
        candidates().add(id);
        loaded.put(id, member);
        return member;
    }

    // ----- write-back of changed members (book ch.15: the built-in update saves complete facts)

    /** The member row as this invocation read it, or as its own insert or write-back last wrote it. */
    private record Baseline(Object member, TableOps.Row row) { }

    private static final String BASELINE = "member-baseline", CANDIDATES = "member-candidates";

    /**
     * Baselines and the per-owner candidate keys live in the invocation's member identity scope, with the shared member
     * instances: one baseline per member row however many views reach it, kept when a service re-reads the owner and
     * installs a new view, and discarded together with the identities on a rollback.
     */
    private void remember(String id, Object member, TableOps.Row row) {
        identities.put(List.of(BASELINE, store, table.name(), id), new Baseline(member, row));
    }

    @SuppressWarnings("unchecked")
    private Set<String> candidates() {
        return (Set<String>) identities.computeIfAbsent(List.of(CANDIDATES, store, links, owner), k -> new LinkedHashSet<String>());
    }

    /**
     * Called by the owner's generated built-in update right after the owner row is written, once per stored member
     * collection of the owner: stores every changed member this invocation loaded through the collection. Only a member
     * whose ordinary columns differ from its baseline is written ({@link TableOps#changedColumns}, the comparison of
     * {@link TableOps#verifyImage}), by the member table's key, through {@link TableOps#updateChanged}; quantum attributes
     * are not columns of the member table. Under the same optimistic control as an ordinary update of the table: the
     * version compare-and-set, or the row lock and image check. A member removed from this owner is not a candidate.
     */
    public static <T> void writeBack(List<T> list) {
        if (list instanceof JdbcMembers<T> members) members.writeBack();
    }

    /**
     * The owner's built-in update in the generated form: {@code owner} is the object the update writes and {@code list}
     * its stored collection. {@code view} makes a view of the owner's stored collection (null without an owner key).
     * When the owner is a copy, its collection holds copies of the members, and they are written through that view:
     * {@code copy} for the copy a projected update makes of the stored player, or a call-site copy of a role passed to
     * its player's update. The view shares the invocation's member instances and baselines,
     * so a member read earlier in the invocation keeps its baseline.
     */
    public static <O, T> void writeBack(O owner, List<T> list, boolean copy, java.util.function.Function<O, List<T>> view) {
        if (list instanceof JdbcMembers<T> || owner == null) { writeBack(list); return; }
        // Not a copy: a plain list holds no member read from storage in this invocation.
        if (!copy && com.servpp.service.runtime.RoleArgumentAliases.original(owner) == owner) return;
        writeBack(view.apply(owner), list);
    }

    /**
     * The APP persist upsert: like {@link #writeBack(Object, List, boolean, java.util.function.Function)}, but the owner is
     * the one the request carries, so a member copy is written only if its member was loaded from storage in this
     * invocation (it has a baseline). A copy without one (a member the request carries) is skipped, never adopted and
     * never refused as a changed key.
     */
    public static <O, T> void writeBackLoaded(O owner, List<T> list, boolean copy, java.util.function.Function<O, List<T>> view) {
        if (list instanceof JdbcMembers<T> || owner == null) { writeBack(list); return; }
        if (!copy && com.servpp.service.runtime.RoleArgumentAliases.original(owner) == owner) return;
        var views = view.apply(owner);
        if (views == list) { writeBack(views); return; }
        if (!(views instanceof JdbcMembers<T> members) || members.remote != null) return;
        if (list != null) for (Object copy2 : list) if (copy2 != null) members.adoptLoaded(copy2);
        members.writeBack();
    }

    @SuppressWarnings("unchecked")
    private void adoptLoaded(Object copy) {
        Object current = key.apply((T) copy);
        if (current == null || !(identities.get(List.of(BASELINE, store, table.name(), rowId(current.toString()))) instanceof Baseline)) return;
        adopt((T) copy);
    }

    /**
     * The built-in update of a played role writes a copy of the player: its stored collection holds copies of
     * the members, not the members of the view the player was read with. Each copy's changed ordinary facts are carried
     * onto the view's member of the same key, then the view writes back as above. A copy whose key no longer names a
     * member of the view is refused as a changed key; a copy without a view to write through is refused
     * rather than dropped.
     */
    @SuppressWarnings("unchecked")
    private static <T> void writeBack(List<T> views, List<?> copies) {
        if (views == copies) { writeBack(views); return; }
        if (!(views instanceof JdbcMembers<T> members)) {
            if (copies != null && !copies.isEmpty()) throw new IllegalStateException("MEMBER_WRITEBACK_VIEW_REQUIRED");
            return;
        }
        if (members.remote != null) return;
        if (copies != null) for (Object copy : copies) if (copy != null) members.adopt((T) copy);
        members.writeBack();
    }

    private void adopt(T copy) {
        Object current = key.apply(copy);
        T member = current == null ? null : findByKey(current);
        if (member == null) throw new IllegalStateException("MEMBER_KEY_CHANGED");
        if (member == copy) return;
        String id = current.toString();
        var baseline = identities.get(List.of(BASELINE, store, table.name(), rowId(id))) instanceof Baseline b && b.member() == member ? b : null;
        // An unchanged copy leaves the member as it is (a change made to the member itself is kept).
        // Only the columns where the copy differs from the stored baseline are copied: a field set on the member itself in the same call is kept.
        var changed = baseline == null ? null : table.changedColumns(copy, baseline.row().columns());
        if (changed != null && changed.isEmpty()) return;
        table.copyFacts(copy, member, changed);
    }

    @SuppressWarnings("unchecked")
    private void writeBack() {
        // The remote member store (spp-distributed) keeps its own member state: not written here.
        if (remote != null) return;
        var ids = new LinkedHashSet<String>(loaded.keySet());
        if (identities.get(List.of(CANDIDATES, store, links, owner)) instanceof Set<?> scoped) ids.addAll((Set<String>) scoped);
        LocalTx tx = null;
        for (String id : ids) {
            Object member = identities.get(List.of(store, table.name(), rowId(id)));
            if (member == null) member = loaded.get(id);
            if (member == null) continue;
            Object current = key.apply((T) member);
            if (current == null || !current.toString().equals(id)) throw new IllegalStateException("MEMBER_KEY_CHANGED");
            var baseline = identities.get(List.of(BASELINE, store, table.name(), rowId(id))) instanceof Baseline b && b.member() == member ? b : null;
            if (baseline != null && table.changedColumns(member, baseline.row().columns()).isEmpty()) continue;
            if (tx == null) {
                tx = JdbcTransactionScope.currentOwner(store.getDataSource());
                if (tx == null) throw new IllegalStateException("MEMBER_TRANSACTION_REQUIRED");
            }
            write(tx, id, member, baseline);
        }
    }

    private void write(LocalTx tx, String key, Object member, Baseline baseline) {
        var connection = tx.connection();
        String id = rowId(key);
        beforeStageWrite(tx, connection, key, id, member, false);
        TableOps.Row image;
        Long expected = null;
        if (baseline == null) {
            // No baseline in this invocation (a stored member it did not read through a collection): the row as stored
            // now, under its lock, is the baseline.
            var rows = table.rowsByKey(connection, keyValues(key), true);
            if (rows.isEmpty()) throw new IllegalStateException("PERSISTENCE_NOT_FOUND");
            image = rows.getFirst();
            if (table.changedColumns(member, image.columns()).isEmpty()) { remember(id, member, image); return; }
            if (table.versioned()) expected = Long.valueOf(image.revision());
        } else {
            image = baseline.row();
            if (table.versioned()) expected = Long.valueOf(image.revision());
            else {
                var locked = table.rowsByKey(connection, keyValues(key), true);
                if (locked.isEmpty()) throw new IllegalStateException("PERSISTENCE_NOT_FOUND");
                // As prepareMappedUpdate: the baseline as a model, checked against the row under its lock.
                Object previous = table.create();
                table.populate(image, previous);
                table.verifyImage(previous, locked.getFirst().columns());
            }
        }
        long next = table.updateChanged(connection, id, member, table.changedColumns(member, image.columns()), expected);
        if (snapshots != null) forgetMirror(connection, id);
        remember(id, member, table.memberImage(member, image, expected == null ? image.revision() : Long.toString(next)));
        // The database rollback undoes the write; the baseline, the shared instances and this view go with it (S9).
        tx.onRollback(this::invalidateAfterRollback);
    }

    @SuppressWarnings("unchecked")
    private T load(QuantumMemberStore.Member member) {
        versions.put(member.key(), member.version());
        return loaded.computeIfAbsent(member.key(), id -> (T) identities.computeIfAbsent(List.of(remote, table.name(), id), ignored -> {
            var value = (T) table.create();
            remote.populate(value, member.detail());
            hydrate.accept(value, member.balances());
            return value;
        }));
    }

    // A service can re-read the same book before its single remote group is posted.
    // Share the overlay between views and discard it with the quantum boundary.
    private Map<String,T> edits() {
        var tx = QuantumStores.activeContext();
        if (tx == null) return Collections.emptyMap();
        return tx.getOrCreateAttribute(JdbcMembers.class.getName() + "." + links + ":" + owner, LinkedHashMap::new);
    }

    /**
     * Checkpoint a lazy view without fetching any rows. The invocation shares row identities and write-back
     * baselines across views, even when an owner was read again. Capture that scope once by identity, and
     * let the argument snapshot restore the member objects in place.
     */
    public Runnable checkpoint(Set<Object> capturedScopes, Consumer<Object> capture) {
        var entryLoaded = new LinkedHashMap<>(loaded);
        var entryVersions = new HashMap<>(versions);
        // Only a bound list is edited in place by change().
        var entryRows = rows instanceof spp.lib.SppCollection<T> bound ? bound.copy() : rows;
        var shared = capturedScopes.add(identities) ? checkpointIdentities(capture) : null;
        entryLoaded.values().forEach(capture);
        return () -> {
            if (shared != null) {
                identities.clear();
                identities.putAll(shared);
            }
            loaded.clear();
            loaded.putAll(entryLoaded);
            versions.clear();
            versions.putAll(entryVersions);
            rows = entryRows;
        };
    }

    private Map<List<?>, Object> checkpointIdentities(Consumer<Object> capture) {
        var saved = new HashMap<>(identities);
        // Baselines are replaced on write. The candidate sets and owner indexes are mutated in place.
        saved.replaceAll((key, value) -> {
            if (value instanceof Baseline baseline) capture.accept(baseline.member());
            if (CANDIDATES.equals(key.getFirst()) && value instanceof Set<?> ids) return new LinkedHashSet<>(ids);
            if (VACATED.equals(key.getFirst()) && value instanceof Map<?, ?> rows)
                return Collections.synchronizedMap(new HashMap<>(rows));
            return value;
        });
        if (identities.containsKey(List.of(MEMBERSHIPS))) {
            var copy = new IdentityHashMap<Object, Set<String>>();
            memberships(identities).forEach((member, scopes) -> copy.put(member, new LinkedHashSet<>(scopes)));
            saved.put(List.of(MEMBERSHIPS), Collections.synchronizedMap(copy));
        }
        if (identities.containsKey(List.of(HOMES)))
            saved.put(List.of(HOMES), Collections.synchronizedMap(new IdentityHashMap<>(homes(identities))));
        return saved;
    }

    /** Discard both the shared member baselines and this view's cached objects without loading the list. */
    public void invalidateAfterRollback() {
        identities.clear();
        loaded.clear();
        versions.clear();
        rows = null;
    }

    public T findByKey(Object key) {
        if (key == null) return null;
        String id = key.toString();
        if (remote != null && edits().containsKey(id)) return edits().get(id);
        if (loaded.containsKey(id)) return loaded.get(id);
        if (remote != null) {
            var result = remote.members(links, owner, id);
            return result.isEmpty() ? null : load(result.getFirst());
        }
        return read(connection -> {
            try (var statement = connection.prepareStatement("SELECT member_key FROM " + links + " WHERE owner_key=? AND member_key=?")) {
                statement.setString(1, owner);
                statement.setString(2, id);
                try (var result = statement.executeQuery()) { return result.next() ? load(connection, id) : null; }
            }
        });
    }

    private List<T> rows() {
        if (rows == null && remote != null) {
            var byKey = new LinkedHashMap<String,T>();
            for (var member : remote.members(links, owner, null)) byKey.put(member.key(), load(member));
            var edits = edits();
            edits.forEach((id, value) -> {
                if (value == null) byKey.remove(id);
                else byKey.put(id, value);
            });
            var members = new ArrayList<>(byKey.values());
            if (!edits.isEmpty()) members.sort((a, b) -> compare(order.apply(a), order.apply(b)));
            rows = binding == null ? members : ParticipantCollections.bound(members, order, unique, binding);
        }
        if (rows == null) rows = read(connection -> {
            var members = new ArrayList<T>();
            try (var statement = connection.prepareStatement("SELECT member_key FROM " + links + " WHERE owner_key=? ORDER BY sort_key, ordinal")) {
                statement.setString(1, owner);
                try (var result = statement.executeQuery()) {
                    while (result.next()) members.add(load(connection, result.getString(1)));
                }
            }
            return binding == null ? members : ParticipantCollections.bound(members, order, unique, binding);
        });
        return rows;
    }

    private static int compare(Object a, Object b) {
        if (a instanceof Number && b instanceof Number)
            return new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString()));
        return a.toString().compareTo(b.toString());
    }

    @Override public T get(int index) { return rows().get(index); }
    @Override public int size() { return rows().size(); }

    public static <T> Collection<T> accessed(List<T> list) {
        return list instanceof JdbcMembers<T> members ? members.loaded.values() : list;
    }

    public static <T> void change(List<T> list, T value, boolean add, String number, String prefix, Predicate<T> removable) {
        if (!(list instanceof JdbcMembers<T> members)) throw new IllegalStateException("STORED_COLLECTION_OWNER_REQUIRED");
        if (add && prefix != null) {
            var current = ObjectPropertyAccess.read(value, number);
            if (current == null || current.toString().isBlank()) {
                if (members.remote != null) {
                    ModelFacts.set(value, number, members.remote.number(prefix));
                    QuantumStores.onRollback(cause -> ModelFacts.set(value, number, current));
                } else {
                    var tx = JdbcTransactionScope.currentOwner(members.store.getDataSource());
                    if (tx == null) throw new IllegalStateException("MEMBER_TRANSACTION_REQUIRED");
                    ModelFacts.set(value, number, com.servpp.service.runtime.BusinessNumbering.number(prefix));
                    tx.onRollback(() -> ModelFacts.set(value, number, current));
                }
            }
        }
        members.change(value, add, removable);
    }

    /**
     * The built-in insert of an owner, right after its row: stores the members the request supplied inside the owner's
     * stored collection, each through {@link #change} with {@code add}, the path of {@code +=} (same order key, key
     * across owners and baseline; a member without its key is refused as in {@code +=}, and none is numbered: a
     * {@code number(...)} rule is only accepted on a {@code +=} service). Returns the owner's stored view, which the generated insert installs as the
     * owner's collection, as after a read, also when the request supplied none, so that a later {@code +=} in the same call
     * reaches it; a collection that is already a stored view, or an owner without a key, keeps what it holds.
     */
    public static <O, T> List<T> insertSupplied(O owner, List<T> supplied, Function<O, List<T>> view) {
        if (supplied instanceof JdbcMembers<T>) return supplied;
        var members = view.apply(owner);
        if (members == null) return supplied;
        if (supplied != null)
            for (T member : new ArrayList<>(supplied)) if (member != null) change(members, member, true, null, null, null);
        return members;
    }

    /**
     * The key of a member being added or removed. A member without its key is refused; so is one whose text key is the
     * empty string when it joins the collection (insert, {@code +=}): it could never be addressed again. A {@code -=}
     * of such a key, which an earlier version may have stored, still goes through. Not trimmed: spaces are a key.
     */
    private String memberKey(T value, boolean add) {
        Object id = key.apply(value);
        if (id == null || (add && id instanceof CharSequence text && text.isEmpty()))
            throw new MemberRejection("MEMBER_KEY_REQUIRED", null);
        return id.toString();
    }

    private void change(T value, boolean add, Predicate<T> removable) {
        if (remote != null) {
            var context = Objects.requireNonNull(QuantumStores.activeContext(), "MEMBER_TRANSACTION_REQUIRED");
            String id = memberKey(value, add);
            if (!add && !versions.containsKey(id)) findByKey(id);
            remote.change(context, links, owner, table.businessType(), id, order.apply(value), unique, attributes,
                    value, versions.get(id), add);
            edits().put(id, add ? value : null);
            if (add) {
                identities.put(List.of(remote, table.name(), id), value);
                loaded.put(id, value);
            } else loaded.remove(id);
            rows = null;
            QuantumStores.onRollback(cause -> invalidateAfterRollback());
            return;
        }
        var tx = JdbcTransactionScope.currentOwner(store.getDataSource());
        if (tx == null) throw new IllegalStateException("MEMBER_TRANSACTION_REQUIRED");
        var connection = tx.connection();
        String id = memberKey(value, add);
        String rowId = rowId(id);
        T member = value;
        beforeStageWrite(tx, connection, id, rowId, value, true);
        try {
            if (add && scope != null) addScoped(tx, connection, id, rowId, value);
            else if (add && table.rowsByKey(connection, List.of(id), false).isEmpty()) {
                table.insert(connection, id, value, false);
                remember(id, value, table.memberImage(value, null, "0"));
                com.servpp.service.ngr.QuantumCall.provision(value);
                for (String attribute : attributes)
                    if (!QuantumGraph.opened(value, attribute, id)) store.insertInitialValue(attribute, id, BigDecimal.ZERO);
            } else if (add && !readFromStorage(id, value)) {
                rejectOtherOwner(connection, id);
                // A new object carrying the key of a stored member that another collection holds: the stored row is kept
                // and the new object's values are dropped, as on the Spring and TypeScript targets
                // (docs/reference/app-collection-bindings.md); the owner's update never writes it over the stored row.
                member = load(connection, id);
            }
            String sql = add ? "INSERT INTO " + links + " (owner_key, member_key, sort_key) VALUES (?, ?, ?)"
                    : "DELETE FROM " + links + " WHERE owner_key=? AND member_key=?";
            try (var write = connection.prepareStatement(sql)) {
                write.setString(1, owner);
                write.setString(2, id);
                if (add) write.setObject(3, order.apply(member));
                if (write.executeUpdate() == 0) return;
            } catch (SQLException duplicate) {
                // An owner-scoped array: the links key (owner, member key) and the unique order index both name the
                // member key, so the array already holds it. A system-wide key keeps the write failure of a duplicate.
                if (add && scope != null && duplicate.getSQLState() != null && duplicate.getSQLState().startsWith("23"))
                    throw notUnique(id);
                // Only a duplicate link or order key is a rejection. Other SQL failures keep their cause.
                if (add && scope == null && "23505".equals(duplicate.getSQLState()))
                    throw new MemberRejection("MEMBER_WRITE_FAILED", null);
                throw duplicate;
            }
            if (!add) {
                ParticipantCollections.requireRemovable(value, removable);
                if (scope != null) vacated(tx).put(List.of(store, table.name(), rowId), new Vacated(value, removable));
                com.servpp.service.ngr.SagaStageImages.beforeCommitLast(tx, connection, () -> deleteUnreferenced(connection, id, value, true));
            }
            if (scope != null) {
                if (add) joined(value);
                else left(value);
                checkSharedAtCommit(tx);
            }
            if (add) {
                identities.put(List.of(store, table.name(), rowId), member);
                loaded.put(id, member);
                candidates().add(id);
            } else {
                loaded.remove(id);
                candidates().remove(id);
            }
            if (rows instanceof spp.lib.SppCollection<T> bound) {
                if (add) bound.insertOrdered(member, order, unique);
                else bound.removeIdentity(value);
            } else rows = null;
            tx.onRollback(this::invalidateAfterRollback);
        } catch (SQLException failure) { throw new IllegalStateException("MEMBER_WRITE_FAILED", failure); }
    }

    /**
     * Adds a member to an owner-scoped array: its row is the one of this array and owner and its key. A new row is
     * inserted, with its quantum positions opened at zero (a member moved here from another array opens new positions:
     * a removal requires its values to be zero, so nothing moves outside a quantum update). An existing row is this
     * member only when it is the instance this invocation holds for the row (re-added after a removal in the same
     * transaction); another object with the key violates {@code unique}, unless this transaction removed the row's
     * member from this array: the key is then free again here, and the old row goes before the new one is inserted.
     */
    private void addScoped(LocalTx tx, Connection connection, String id, String rowId, T value) {
        var freed = identities.get(List.of(VACATED, tx)) instanceof Map<?, ?> vacated
                ? (Vacated) vacated.remove(List.of(store, table.name(), rowId)) : null;
        boolean replaced = freed != null && freed.member() != value && replace(connection, id, rowId, freed);
        if (table.rowsByKey(connection, keyValues(id), false).isEmpty()) {
            table.insert(connection, rowId, value, false);
            remember(rowId, value, table.memberImage(value, null, "0"));
            com.servpp.service.ngr.QuantumCall.provision(value);
            // A member that was in another array may come back to a position its earlier stay left at zero; a
            // replaced row leaves its positions at zero to the new member.
            var scopes = memberships(identities).get(value);
            boolean moved = replaced || scopes != null && !scopes.isEmpty() || ReadIdentityCache.wasMemberRead(value);
            Map<String, BigDecimal> left = moved && !attributes.isEmpty() ? store.findCurrentValues(attributes, rowId) : Map.of();
            for (String attribute : attributes)
                if (!QuantumGraph.opened(value, attribute, rowId) && left.get(attribute) == null)
                    store.insertInitialValue(attribute, rowId, BigDecimal.ZERO);
            return;
        }
        if (identities.get(List.of(store, table.name(), rowId)) != value)
            throw notUnique(id);
    }

    private static final String VACATED = "member-vacated";

    /** A member this transaction removed from an owner-scoped array, with the removal rule it passed. */
    private record Vacated(Object member, Predicate<?> removable) { }

    /**
     * The rows of owner-scoped arrays whose member this transaction removed, by row identity. Kept with the member
     * identities under the transaction itself, so no other transaction of the invocation sees them; a rollback clears
     * the identities, and the commit drops them before the rows go.
     */
    @SuppressWarnings("unchecked")
    private Map<List<?>, Vacated> vacated(LocalTx tx) {
        List<?> key = List.of(VACATED, tx);
        var map = (Map<List<?>, Vacated>) identities.get(key);
        if (map == null) {
            map = Collections.synchronizedMap(new HashMap<>());
            identities.put(key, map);
            tx.beforeCommitLast(() -> identities.remove(key));
        }
        return map;
    }

    /**
     * Another object takes the key of a member this transaction removed from this array: the old row goes now, as it
     * would at commit, and the old object is forgotten as the row's member. The database decides: a row this array
     * still links keeps the key taken. Its quantum values must be zero, as at the removal; its positions stay open
     * (this transaction's own movements may still be booked on them) and pass to the new member at zero. Returns
     * whether a row went.
     */
    @SuppressWarnings("unchecked")
    private boolean replace(Connection connection, String id, String rowId, Vacated freed) {
        if (linked(connection, id)) throw notUnique(id);
        T old = (T) freed.member();
        boolean zero = ((Predicate<T>) freed.removable()).test(old);
        if (zero && store != null && !attributes.isEmpty())
            for (var value : store.findCurrentValues(attributes, rowId).values()) zero &= value == null || value.signum() == 0;
        if (!zero) throw new MemberRejection("QUANTUM_REMOVE_NONZERO", null);
        return deleteUnreferenced(connection, id, old, false);
    }

    /** Whether this array and owner still link the member key {@code id}. */
    private boolean linked(Connection connection, String id) {
        try (var statement = connection.prepareStatement("SELECT 1 FROM " + links + " WHERE owner_key=? AND member_key=?")) {
            statement.setString(1, owner);
            statement.setString(2, id);
            try (var rows = statement.executeQuery()) { return rows.next(); }
        } catch (SQLException failure) { throw new IllegalStateException("MEMBER_READ_FAILED", failure); }
    }

    private MemberRejection notUnique(String id) {
        return new MemberRejection("MEMBER_KEY_NOT_UNIQUE", links + " of owner " + owner + " already has a "
                + table.businessType() + " with key " + id);
    }

    /**
     * Whether {@code value} is the member already stored under {@code id}: the instance the identity cache holds for the
     * key, an object a repository read or insert produced (it has a token-bearing baseline, which a rollback restores; a skipped
     * insert or a find miss does not), or a member this invocation built from a storage row. Only another, new object carrying the key is a collision.
     */
    private boolean readFromStorage(String id, T value) {
        return identities.get(List.of(store, table.name(), id)) == value
                || RepositoryParticipantSnapshots.isStoredAs(value, table.businessType(), id) || ReadIdentityCache.wasMemberRead(value);
    }

    /**
     * The default member table identifies a row by its member key alone, so a new member must not take the key of a
     * stored member that another owner of this collection holds: it would be read and written through both owners.
     * A member read from storage is never refused (see {@link #readFromStorage}); that evidence lives in the
     * invocation scope ({@code ReadIdentityCache.execute}, always open in a generated service), so a caller outside
     * one has no evidence and a stored member it holds is treated as new.
     */
    private void rejectOtherOwner(Connection connection, String id) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT owner_key FROM " + links + " WHERE member_key=? AND owner_key<>?")) {
            statement.setString(1, id);
            statement.setString(2, owner);
            try (var attached = statement.executeQuery()) {
                if (attached.next()) throw new MemberRejection("MEMBER_KEY_NOT_UNIQUE_ACROSS_OWNERS", links
                        + " key " + id + " is already attached to owner " + attached.getString(1) + ", cannot attach it to owner " + owner);
            }
        }
    }

    /**
     * A member table with APP {@code concurrency: snapshot}: a repository update of the member checks the row against
     * the image in its mirror row. After a write-back that image is stale, so the mirror row is deleted on the same
     * connection and the row returns to the first-writer state: its revision reads as 0, a reader that saw the old
     * revision gets a conflict, and the next repository update checks its own read image against the row under the row
     * lock and writes a new mirror row.
     */
    private void forgetMirror(Connection connection, String id) {
        try {
            if (snapshots.find(connection, table.businessType(), id).isPresent()) snapshots.delete(connection, table.businessType(), id);
        } catch (SQLException failure) { throw new IllegalStateException("MEMBER_WRITE_FAILED", failure); }
    }

    /**
     * Inside a SAGA or AT stage (automatic technical compensation, {@link com.servpp.service.ngr.SagaStageImages}): the
     * rows of member {@code id} as the stage first finds them, before it changes them: the member row and its mirror row,
     * and with {@code link} this owner's link row (+= / -=; its {@code ordinal} goes back as it was). A member type with
     * quantum facts is recorded as not restorable, as an owner with quantum facts is. Outside a stage it does nothing.
     */
    private void beforeStageWrite(LocalTx tx, Connection connection, String id, String rowId, Object value, boolean link) {
        if (!com.servpp.service.ngr.SagaStageImages.recording()) return;
        String type = table.businessType();
        Runnable invalidate = this::invalidateAfterRollback;
        com.servpp.service.ngr.SagaStageImages.beforeMemberWrite(tx, this, "member:" + table.name() + ":" + rowId, type + ":" + rowId,
                () -> attributes.isEmpty() ? memberImage(connection, rowId, value) : null, invalidate);
        if (link) com.servpp.service.ngr.SagaStageImages.beforeMemberWrite(tx, this,
                "link:" + CompositeObjectId.encode(List.of(links, owner, id)),
                links + ":" + owner + ":" + id, () -> attributes.isEmpty() ? new WriteImage(store.getDataSource(), links + ":" + owner + ":" + id,
                        List.of(RowImage.read(connection, links, List.of("owner_key", "member_key"), List.of(owner, id)))) : null, invalidate);
    }

    private WriteImage memberImage(Connection connection, String rowId, Object value) {
        RowImage row = table.rowImage(connection, rowId, value);
        if (row == null) return null;
        var parts = new ArrayList<RowImage>(2);
        parts.add(row);
        if (snapshots != null) parts.add(RowImage.read(connection, snapshots.getTableName(), List.of("object_type", "object_id"),
                List.of(table.businessType(), rowId)));
        return new WriteImage(store.getDataSource(), table.businessType() + ":" + rowId, parts);
    }

    /**
     * At commit, after a removal: the member row goes when no array still links it. A system-wide key is linked by any
     * owner of any array of the member type; an owner-scoped row only by its own array and owner. A deleted row is no
     * longer the stored member: the invocation forgets the object as read from it and as the row's instance, so the
     * object appended again is a new member (and refused as such where its key is taken).
     */
    private boolean deleteUnreferenced(Connection connection, String id, T value, boolean retire) {
        String rowId = rowId(id);
        if (scope == null) for (String ref : references) {
            try (var statement = connection.prepareStatement("SELECT 1 FROM " + ref + " WHERE member_key=?")) {
                statement.setString(1, id);
                try (var rows = statement.executeQuery()) { if (rows.next()) return false; }
            } catch (SQLException failure) { throw new IllegalStateException("MEMBER_READ_FAILED", failure); }
        } else if (linked(connection, id)) return false;
        if (table.rowsByKey(connection, keyValues(id), false).isEmpty()) return false;
        table.delete(connection, rowId, value);
        // The mirror row carries the revision of the deleted row; a member added again under the key starts without one.
        if (snapshots != null) forgetMirror(connection, rowId);
        identities.remove(List.of(store, table.name(), rowId), value);
        identities.remove(List.of(BASELINE, store, table.name(), rowId));
        if (scope == null || !memberships(identities).containsKey(value) || memberships(identities).get(value).isEmpty())
            ReadIdentityCache.forgetMemberRead(value);
        // An owner-scoped number is reused within its array: the positions the row leaves (at zero, as every removal
        // requires) close with it, so a new member of the number opens them again.
        if (retire && scope != null && store != null) for (String attribute : attributes) store.retireZeroValue(attribute, rowId);
        return true;
    }
}
