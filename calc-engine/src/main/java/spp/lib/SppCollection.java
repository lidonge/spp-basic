package spp.lib;

import java.util.List;
import java.util.function.Function;

/**
 * The operations S++ semantics allow on a collection declaration ({@code T[] name ordered by key unique}):
 * ordered iteration, find by key, insert by key, first/best, retire by identity, size, and rollback.
 * Implementations are bound in APP ({@code bind Type.field implementation "class"}); the generated per-collection
 * interface extends this one. Every implementation must behave exactly like the default {@code com.servpp.calc.RingList}
 * for valid input; performance hints (grid, capacity) never change results.
 */
public interface SppCollection<E> extends List<E> {
    /** Called once after construction with the parameters from APP (opaque to the compiler). */
    void configure(java.util.Map<String, String> params);

    /** Insert by order key (or append when key is null). A duplicate key in a unique collection fails with PARTICIPANT_ARRAY_DUPLICATE_KEY. */
    void insertOrdered(E element, Function<E, ?> key, boolean unique);

    /** Retire by identity. False when the element is not a member. */
    boolean removeIdentity(Object element);

    boolean containsIdentity(Object element);

    /** The first member in order whose order key equals the given key, or null. */
    E findByKey(Object key, Function<E, ?> keyOf);

    /** First member in order (best on the low side), or null when empty. */
    default E best() { return isEmpty() ? null : getFirst(); }

    /** Last member in order, or null when empty. */
    default E worst() { return isEmpty() ? null : getLast(); }

    /** Begin recording changes; the returned journal is finished with commit or rollback. */
    Rollback checkpoint();

    /** An independent copy with the same members in the same order. */
    SppCollection<E> copy();
}
