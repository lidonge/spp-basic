package com.servpp.service.ngr;

import com.servpp.service.transaction.TransactionContext;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * NGR S1: the per-call state of a structured quantum update (a participant graph: quantum facts inside nested rows
 * and collections of the arguments). The generator emits one visitor per graph type (its quantum properties, its key,
 * its children) and one undo per tracked write; this class only holds what the visitors and writes produced during the
 * call: the positions reached, the parents of each member, the undo of each first write, and the ring checkpoints.
 */
public final class QuantumGraph {
    private static final ThreadLocal<QuantumGraph> CURRENT = new ThreadLocal<>();
    private static final String RINGS = QuantumGraph.class.getName() + ".rings";
    private static final String LOCKED = QuantumGraph.class.getName() + ".locked";
    private static final java.util.concurrent.locks.ReentrantLock LOCK = new java.util.concurrent.locks.ReentrantLock();

    private final QuantumCall call;
    private final String group;
    private final Consumer<QuantumGraph> walk;
    private final TransactionContext context;
    private final boolean keyed;
    private final List<Runnable> undo = new ArrayList<>();
    private final Map<Object, Set<String>> written = new IdentityHashMap<>();
    private final Map<Object, Set<Object>> parents = new IdentityHashMap<>();
    private final Set<Object> walked = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Object, Set<String>> registered = new IdentityHashMap<>();
    private Set<Object> seen;
    private Set<Object> members;
    private boolean rescan;
    private final Set<Object> arguments = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Object> stored = Collections.newSetFromMap(new IdentityHashMap<>());

    /** Whether {@code value} is an argument row of the current graph call (a value copy, see {@link #argument}). */
    public static boolean isArgument(Object value) {
        var graph = CURRENT.get();
        return graph != null && value != null && graph.arguments.contains(value);
    }

    /** A value copy can carry its own ordinary facts while sharing the stored member's positions. */
    public <T> T argument(T value) {
        arguments.add(value);
        return value;
    }

    public <T> Collection<T> storedMembers(List<T> list) {
        var values = com.servpp.service.repository.JdbcMembers.accessed(list);
        if (list instanceof com.servpp.service.repository.JdbcMembers<?>) stored.addAll(values);
        return values;
    }

    boolean memberAlias(Object a, Object b) {
        return a.getClass() == b.getClass() && (stored.contains(a) && arguments.contains(b)
                || stored.contains(b) && arguments.contains(a));
    }

    /** Only reuse an opening made by this call for the very same row. */
    public static boolean opened(Object owner, String attribute, String id) {
        var graph = CURRENT.get();
        return graph != null && graph.arguments.contains(owner) && graph.call.opened(owner, attribute, id);
    }

    QuantumGraph(QuantumCall call, String group, Consumer<QuantumGraph> walk, TransactionContext context, boolean keyed) {
        this.call = call; this.group = group; this.walk = walk; this.context = context; this.keyed = keyed;
    }

    /** One structured update at a time (the graph lock), held until the transaction ends. */
    static void acquire(TransactionContext context) {
        context.getOrCreateAttribute(LOCKED, () -> {
            LOCK.lock();
            return new java.util.concurrent.atomic.AtomicBoolean(true);
        });
    }

    /** At the end of the transaction: releases the graph lock and forgets the call. */
    public static void release(TransactionContext context) {
        CURRENT.remove();
        java.util.concurrent.atomic.AtomicBoolean locked = context.getAttribute(LOCKED);
        if (locked != null && locked.compareAndSet(true, false)) LOCK.unlock();
    }

    /** At commit or rollback: the rings mutated in place keep or drop their changes; one failing ring does not skip the others. */
    public static void finishRings(TransactionContext context, boolean commit) {
        Map<spp.lib.SppCollection<?>, spp.lib.Rollback> rings = context.getAttribute(RINGS);
        if (rings == null) return;
        RuntimeException failure = null;
        try {
            for (var checkpoint : rings.values()) {
                try { checkpoint.finish(commit); }
                catch (RuntimeException e) { if (failure == null) failure = e; else failure.addSuppressed(e); }
            }
        } finally {
            rings.clear();
        }
        if (failure != null) throw failure;
    }

    /** The graph of the call stays current until the next graph call or the end of the transaction (retirement runs after booking). */
    void bind() { CURRENT.set(this); }


    /** Runs the emitted visitors over the arguments. */
    void scan(boolean again) {
        rescan = again;
        seen = Collections.newSetFromMap(new IdentityHashMap<>());
        members = Collections.newSetFromMap(new IdentityHashMap<>());
        walk.accept(this);
    }

    /** Enters a row once per scan; {@code member} when it was reached as an element of a collection. */
    public boolean visit(Object value, boolean member) {
        if (value == null || !seen.add(value)) return false;
        if (member) members.add(value);
        walked.add(value);
        return true;
    }

    public void parent(Object member, Object owner) {
        if (member != null) parents.computeIfAbsent(member, k -> Collections.newSetFromMap(new IdentityHashMap<>())).add(owner);
    }

    /**
     * A quantum property of a reached row. On the first scan every one is a position; on a later scan (a transfer
     * reached a row the body created) only a new collection member's properties become positions.
     */
    public void position(Object owner, String attributeId, String property, Supplier<Object> reader,
                         Consumer<BigDecimal> writer, Supplier<String> key) {
        position(owner, attributeId, property, reader, writer, key, false);
    }

    /**
     * {@code moves}: the row is a member identified by its array (its key is unique only within one array of one
     * owner); a move in the body changes its key, which is read again when the call books.
     */
    public void position(Object owner, String attributeId, String property, Supplier<Object> reader,
                         Consumer<BigDecimal> writer, Supplier<String> key, boolean moves) {
        if (!registered.computeIfAbsent(owner, k -> new java.util.HashSet<>()).add(property)) return;
        boolean created = rescan;
        if (created && !(members.contains(owner) && QuantumCall.isCreated(owner))) {
            registered.get(owner).remove(property);
            return;
        }
        String id = keyed ? (moves ? ownerKey(key) : key.get()) : null;
        call.addGraph(group, attributeId, id == null ? temporary(owner) : id, owner, property, reader, writer, created, keyed,
                keyed && moves ? key : null, keyed && id == null);
    }

    /**
     * The key of a member identified by its array, or null while it is in none yet (a collection argument the body
     * appends): its position is then named when the call books, never by its bare key.
     */
    private static String ownerKey(Supplier<String> key) {
        try {
            return key.get();
        } catch (IllegalStateException e) {
            if (e.getMessage() != null && e.getMessage().startsWith("MEMBER_OWNER_UNKNOWN")) return null;
            throw e;
        }
    }

    private String temporary(Object owner) {
        Map<Object, String> ids = context.getOrCreateAttribute(QuantumGraph.class.getName() + ".ids", IdentityHashMap::new);
        return ids.computeIfAbsent(owner, ignored -> "@graph:" + context.getId() + ":" + ids.size());
    }

    /** A transfer reached a row the scan had not: scan again for rows the body created. */
    void includeNew() { scan(true); }

    /** Undo on rollback: the tracked writes, newest first. */
    void rollback() { for (int i = undo.size() - 1; i >= 0; i--) undo.get(i).run(); }

    /** The key of a row with APP key properties; every part must have a value. */
    public static String key(String type, String[] properties, Object... values) {
        if (properties.length == 0) throw new IllegalStateException("STRUCTURED_QUANTUM_REQUIRES_APP_PRIMARY_KEY: " + type);
        List<String> parts = new ArrayList<>(values.length);
        for (int i = 0; i < values.length; i++) {
            if (values[i] == null || values[i].toString().isBlank())
                throw new IllegalStateException("STRUCTURED_QUANTUM_REQUIRES_KEY_VALUE: " + type + "." + properties[i]);
            parts.add(values[i].toString());
        }
        return parts.size() == 1 ? parts.getFirst() : com.servpp.service.repository.CompositeObjectId.encode(parts);
    }

    /** Before the first write of a property of a reached row: its emitted restore joins the undo. */
    public static void undo(Object owner, String property, Runnable restore) {
        QuantumGraph graph = CURRENT.get();
        if (graph == null || owner == null || !graph.walked.contains(owner) || QuantumCall.isCreated(owner)
                || !graph.written.computeIfAbsent(owner, k -> new java.util.HashSet<>()).add(property)) return;
        graph.undo.add(restore);
    }

    public static <T> void removed(List<T> values, int index, T element) {
        QuantumGraph graph = CURRENT.get();
        if (graph != null) graph.undo.add(() -> values.add(index, element));
    }

    public static Collection<Object> parents(Object member) {
        QuantumGraph graph = CURRENT.get();
        return graph == null ? List.of() : graph.parents.getOrDefault(member, Set.of());
    }

    /** A ring of a reached row changes in place under a checkpoint that commit or rollback finishes. */
    public static boolean checkpoint(spp.lib.SppCollection<?> ring) {
        QuantumGraph graph = CURRENT.get();
        if (graph == null) return false;
        Map<spp.lib.SppCollection<?>, spp.lib.Rollback> rings = graph.context.getOrCreateAttribute(RINGS, IdentityHashMap::new);
        rings.computeIfAbsent(ring, spp.lib.SppCollection::checkpoint);
        return true;
    }
}
