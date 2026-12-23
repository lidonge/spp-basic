package spp.lib;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Map;
import java.util.function.Function;

/**
 * Shared behaviour of library collections: key comparison, checkpoint journal, copy. Subclasses supply four
 * primitives that report a position token so that a rollback restores the exact earlier order.
 */
public abstract class AbstractJournaledCollection<E> extends AbstractList<E> implements SppCollection<E> {
    private ArrayList<Object[]> journal;

    @Override public void configure(Map<String, String> params) {
        if (!params.isEmpty()) throw new IllegalArgumentException(getClass().getSimpleName() + " takes no parameter, got " + params.keySet());
    }

    /** Place the element; return a token that {@link #undoInsert} accepts. Throws on a key violation. */
    protected abstract int doInsert(E element, Function<E, ?> key, boolean unique);

    /** Remove the member; return a token for {@link #undoRetire}, or -1 when it is not a member. */
    protected abstract int doRetire(Object element);

    protected abstract void undoInsert(E element, int token);

    protected abstract void undoRetire(E element, int token);

    /** The key the member last retired by {@link #doRetire} was stored under, for a collection that orders by key; else null. */
    protected Object retiredKey() { return null; }

    /** Undo of a retire with the key {@link #retiredKey} reported then; a keyed collection reinserts under it. */
    protected void undoRetire(E element, int token, Object key) { undoRetire(element, token); }

    protected abstract AbstractJournaledCollection<E> emptyLike();

    @Override public final void insertOrdered(E element, Function<E, ?> key, boolean unique) {
        if (element == null) throw new NullPointerException("PARTICIPANT_ARRAY_NULL_ELEMENT");
        if (key == null && unique && containsIdentity(element)) throw new IllegalStateException("PARTICIPANT_ARRAY_DUPLICATE_KEY");
        int token = doInsert(element, key, unique);
        if (journal != null) journal.add(new Object[]{Boolean.TRUE, element, token});
    }

    @Override public final boolean removeIdentity(Object element) {
        int token = doRetire(element);
        if (token == -1) return false;
        @SuppressWarnings("unchecked") E member = (E) element;
        if (journal != null) journal.add(new Object[]{Boolean.FALSE, member, token, retiredKey()});
        return true;
    }

    /** Retires every member through the journal, so a rollback of an open checkpoint puts them all back in order. */
    @Override public void clear() {
        for (E element : new ArrayList<>(this)) removeIdentity(element);
    }

    @Override public final Rollback checkpoint() {
        if (journal != null) throw new IllegalStateException("Collection already has a checkpoint");
        journal = new ArrayList<>();
        var mine = journal;
        return commit -> {
            if (journal != mine) throw new IllegalStateException("Inactive collection checkpoint");
            journal = null;
            if (commit) return;
            for (int i = mine.size() - 1; i >= 0; i--) {
                Object[] change = mine.get(i);
                @SuppressWarnings("unchecked") E element = (E) change[1];
                if (change[0] == Boolean.TRUE) undoInsert(element, (Integer) change[2]);
                else undoRetire(element, (Integer) change[2], change[3]);
            }
        };
    }

    @Override public SppCollection<E> copy() {
        var result = emptyLike();
        for (E element : this) result.doInsert(element, null, false);
        return result;
    }

    @Override public boolean add(E element) { insertOrdered(element, null, false); return true; }

    @Override public boolean remove(Object element) { return removeIdentity(element); }

    @Override public boolean containsIdentity(Object element) {
        for (E member : this) if (member == element) return true;
        return false;
    }

    @Override public E findByKey(Object key, Function<E, ?> keyOf) {
        for (E member : this) if (compare(keyOf.apply(member), key) == 0) return member;
        return null;
    }

    /** Parameters named layoutXxx are hints for the hosted record layout; object-based implementations ignore them. */
    protected static boolean isLayoutHint(String name) { return name.length() > 6 && name.startsWith("layout") && Character.isUpperCase(name.charAt(6)); }

    @SuppressWarnings({"unchecked", "rawtypes"})
    protected static int compare(Object left, Object right) {
        if (left instanceof java.math.BigDecimal a && right instanceof java.math.BigDecimal b) return a.compareTo(b);
        return ((Comparable) left).compareTo(right);
    }
}
