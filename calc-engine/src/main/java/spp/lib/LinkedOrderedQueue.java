package spp.lib;

import java.util.*;
import java.util.function.Function;

/**
 * Stable ordered queue. Append at the tail, walk back for an early key, unlink by identity.
 *
 * <p>Key index: {@link #findByKey} is O(1) on average. A hash index maps each order key to the first member in order
 * with that key (members with equal keys are adjacent, so the next node takes over when it is unlinked). This is a
 * business-side prebuilt collection in the APP layer, not the quantum store: no quantum state lives here, so a
 * HashMap is allowed. The index is built from the key function given to {@code insertOrdered}; a collection has one
 * order key per declaration, so {@code findByKey} uses that same key. Semantics are unchanged: first member in order
 * whose key compares equal, duplicates allowed unless {@code unique}. Whenever the index cannot answer exactly
 * (a member added without a key (sticky until the queue is empty), a key type whose equals differs from compareTo, mixed key classes, a null key)
 * lookup falls back to the original scan.
 *
 * <p>The index relies on the language rule that an element's order key is not assigned while the element is a member
 * (remove it, assign, add it back). A hit reads the member's current key once: if it no longer equals the key the
 * member was indexed under, the lookup fails with {@code ORDER_KEY_CHANGED}. This detects a changed key only when it is
 * looked up by its old key; a lookup by the new key misses.
 */
public final class LinkedOrderedQueue<E> extends AbstractList<E> implements SppCollection<E> {
    private static final class Node<T> {
        final T value;
        Node<T> prev, next;
        Object key;       // normalized index key, null when the node is not indexable
        boolean keyed;
        Node(T value) { this.value = value; }
    }

    private final Node<E> root = new Node<>(null);
    private final IdentityHashMap<E, Node<E>> members = new IdentityHashMap<>();
    private final HashMap<Object, Node<E>> byKey = new HashMap<>();
    /** Sticky: set once a member without an index key is linked; lookups scan until the queue is empty again. */
    private boolean scanOnly;
    private boolean restoring;
    private Class<?> keyClass;
    private List<Runnable> undo;

    public LinkedOrderedQueue() { root.next = root.prev = root; }

    @Override public void configure(Map<String, String> params) {
        if (!params.isEmpty()) throw new IllegalArgumentException("Unknown queue parameters: " + params.keySet());
    }

    @Override public int size() { return members.size(); }

    @Override public E get(int index) {
        Objects.checkIndex(index, size());
        Node<E> node = root.next;
        if (index < size() / 2) {
            for (int i = 0; i < index; i++) node = node.next;
        } else {
            node = root.prev;
            for (int i = size() - 1; i > index; i--) node = node.prev;
        }
        return node.value;
    }

    @Override public Iterator<E> iterator() {
        return new Iterator<>() {
            Node<E> node = root.next;
            public boolean hasNext() { return node != root; }
            public E next() {
                if (!hasNext()) throw new NoSuchElementException();
                var current = node;
                node = node.next;
                return current.value;
            }
        };
    }

    /** Index-comparable form of an order key, or null when hash equality could differ from compareTo. */
    private static Object normalize(Object key) {
        if (key instanceof java.math.BigDecimal d) return d.signum() == 0 ? java.math.BigDecimal.ZERO : d.stripTrailingZeros();
        if (key instanceof String || key instanceof Long || key instanceof Integer || key instanceof Short
                || key instanceof Byte || key instanceof Character || key instanceof java.math.BigInteger) return key;
        return null;
    }

    private void link(Node<E> node) {
        node.prev.next = node.next.prev = node;
        members.put(node.value, node);
        if (!node.keyed) {
            scanOnly = true;
            byKey.clear();
        } else if (!scanOnly) {
            if (byKey.isEmpty()) keyClass = node.key.getClass();
            if (node.prev == root || !node.prev.keyed || !node.prev.key.equals(node.key)) byKey.put(node.key, node);
        }
    }

    private void unlink(Node<E> node) {
        node.prev.next = node.next;
        node.next.prev = node.prev;
        members.remove(node.value);
        if (!scanOnly && node.keyed && byKey.get(node.key) == node) {
            var next = node.next;
            if (next != root && next.keyed && next.key.equals(node.key)) byKey.put(node.key, next);
            else byKey.remove(node.key);
        }
        resetIfEmpty();
    }

    /** Back to the indexed mode once the queue is empty; never inside a checkpoint or its rollback (a rollback relinks the old members). */
    private void resetIfEmpty() {
        if (undo != null || restoring || !members.isEmpty()) return;
        scanOnly = false;
        byKey.clear();
    }

    private void index(Node<E> node, Object key) {
        Object normalized = key == null ? null : normalize(key);
        if (normalized != null && (byKey.isEmpty() || normalized.getClass() == keyClass)) {
            node.key = normalized;
            node.keyed = true;
        }
    }

    @Override public void insertOrdered(E value, Function<E, ?> keyOf, boolean unique) {
        Objects.requireNonNull(value, "PARTICIPANT_ARRAY_NULL_ELEMENT");
        if (containsIdentity(value)) throw new IllegalStateException("PARTICIPANT_ARRAY_DUPLICATE_KEY");
        var before = root.prev;
        if (keyOf != null) {
            Object key = keyOf.apply(value);
            while (before != root) {
                int order = AbstractJournaledCollection.compare(keyOf.apply(before.value), key);
                if (unique && order == 0) throw new IllegalStateException("PARTICIPANT_ARRAY_DUPLICATE_KEY");
                if (order <= 0) break;
                before = before.prev;
            }
        }
        var node = new Node<>(value);
        if (keyOf != null) index(node, keyOf.apply(value));
        node.prev = before;
        node.next = before.next;
        link(node);
        if (undo != null) undo.add(() -> unlink(node));
    }

    @Override public boolean add(E value) { insertOrdered(value, null, false); return true; }
    @Override public boolean remove(Object value) { return removeIdentity(value); }
    @Override public void clear() {
        for (var node = root.next; node != root; node = node.next) {
            members.remove(node.value);
            var unlinked = node;
            if (undo != null) undo.add(() -> members.put(unlinked.value, unlinked));
        }
        // relink order on undo: links of the nodes themselves are untouched, only the root is reset
        var first = root.next; var last = root.prev;
        root.next = root.prev = root;
        if (undo != null && first != root) undo.add(() -> { root.next = first; root.prev = last; });
    }
    @Override public boolean containsIdentity(Object value) { return members.containsKey(value); }

    @Override public boolean removeIdentity(Object value) {
        var node = members.get(value);
        if (node == null) return false;
        unlink(node);
        if (undo != null) undo.add(() -> link(node));
        return true;
    }

    @Override public E findByKey(Object key, Function<E, ?> keyOf) {
        if (!scanOnly && key != null) {
            Object normalized = normalize(key);
            if (normalized != null && (byKey.isEmpty() || normalized.getClass() == keyClass)) {
                var node = byKey.get(normalized);
                if (node == null) return null;
                // The language fixes an element's order key while it is a member; an instance the compiler could not
                // see (the same element in another collection) can still be rekeyed. Partial detection: a lookup by
                // the old key fails loudly, a lookup by the new key misses.
                if (!normalized.equals(normalize(keyOf.apply(node.value))))
                    throw new IllegalStateException("ORDER_KEY_CHANGED");
                return node.value;
            }
        }
        for (E value : this) if (AbstractJournaledCollection.compare(keyOf.apply(value), key) == 0) return value;
        return null;
    }

    @Override public Rollback checkpoint() {
        if (undo != null) throw new IllegalStateException("Collection already has a checkpoint");
        undo = new ArrayList<>();
        var changes = undo;
        return commit -> {
            if (undo != changes) throw new IllegalStateException("Inactive collection checkpoint");
            undo = null;
            if (!commit) {
                restoring = true;
                try { for (int i = changes.size() - 1; i >= 0; i--) changes.get(i).run(); }
                finally { restoring = false; }
            }
            resetIfEmpty();
        };
    }

    @Override public SppCollection<E> copy() {
        var result = new LinkedOrderedQueue<E>();
        result.scanOnly = scanOnly;
        for (var node = root.next; node != root; node = node.next) {
            var copy = new Node<>(node.value);
            copy.key = node.key;
            copy.keyed = node.keyed;
            copy.prev = result.root.prev;
            copy.next = result.root;
            result.link(copy);
        }
        return result;
    }
}
