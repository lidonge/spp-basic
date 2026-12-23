package spp.lib;

import java.util.*;
import java.util.function.Function;

/** Stable ordered queue. Append at the tail, walk back for an early key, unlink by identity. */
public final class LinkedOrderedQueue<E> extends AbstractList<E> implements SppCollection<E> {
    private static final class Node<T> {
        final T value;
        Node<T> prev, next;
        Node(T value) { this.value = value; }
    }

    private final Node<E> root = new Node<>(null);
    private final IdentityHashMap<E, Node<E>> members = new IdentityHashMap<>();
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

    private void link(Node<E> node) {
        node.prev.next = node.next.prev = node;
        members.put(node.value, node);
    }

    private void unlink(Node<E> node) {
        node.prev.next = node.next;
        node.next.prev = node.prev;
        members.remove(node.value);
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
            if (!commit) for (int i = changes.size() - 1; i >= 0; i--) changes.get(i).run();
        };
    }

    @Override public SppCollection<E> copy() {
        var result = new LinkedOrderedQueue<E>();
        result.addAll(this);
        return result;
    }
}
