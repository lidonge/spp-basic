package com.servpp.service.ngr;

import com.servpp.service.repository.JdbcMembers;
import com.servpp.service.runtime.WireMappedEnum;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.temporal.Temporal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Restore of the request data a generated update receives (NGR, LocalTx step 2): {@link #capture} copies the arguments
 * through their generated model accessors and returns the action that puts the copied values back IN PLACE if the
 * transaction does not commit. Every object reachable at capture time is put back as itself: nested objects are restored
 * member by member, a field that now points elsewhere points at its original object again, and a list, set or map whose
 * members changed gets its original members back (restored in place, never a copy), so their identity (and the
 * identity-keyed read snapshots and property changes attached to them) survives. Emitted updates register it with
 * {@code $sppTx.onRollback(ArgumentRestore.capture(...))}; a transaction with a fail block captures its scenario's
 * participants at entry ({@code TransactionFailureHandling.execute}).
 */
public final class ArgumentRestore {
    private final Map<Object, Object> visited = new IdentityHashMap<>();
    private final List<Object> snapshots = new ArrayList<>();
    private final List<Runnable> views = new ArrayList<>();
    private Set<Object> memberScopes;

    private ArgumentRestore() { }

    /** Copies {@code arguments} now; the returned action restores them (one identity map, so shared objects stay shared). */
    public static Runnable capture(Object... arguments) {
        var capture = new ArgumentRestore();
        for (Object argument : arguments) capture.snapshot(argument);
        var snapshots = capture.snapshots;
        var views = capture.views;
        var visited = capture.visited;
        // snapshot -> the object it was copied from: restore puts originals back, never the snapshot or a copy of it
        Map<Object, Object> originals = new IdentityHashMap<>(visited.size());
        visited.forEach((original, snapshot) -> originals.put(snapshot, original));
        return () -> {
            Map<Object, Object> restored = new IdentityHashMap<>();
            for (Object snapshot : snapshots) back(snapshot, originals, restored);
            views.forEach(Runnable::run);
        };
    }

    private void snapshot(Object value) {
        if (!visited.containsKey(value)) snapshots.add(copy(value));
    }

    private Object copy(Object value) {
        if (value == null || immutable(value)) return value;
        Object existing = visited.get(value);
        if (existing != null) return existing;
        if (value instanceof JdbcMembers<?> members) {
            // Keep the lazy view itself. Its loaded members share the argument graph, including aliases and cycles.
            visited.put(value, value);
            if (memberScopes == null) memberScopes = Collections.newSetFromMap(new IdentityHashMap<>());
            views.add(members.checkpoint(memberScopes, this::snapshot));
            return value;
        }
        if (value instanceof Object[] array) {
            Object[] result = array.clone();
            visited.put(value, result);
            for (int i = 0; i < array.length; i++) result[i] = copy(array[i]);
            return result;
        }
        if (value.getClass().isArray()) {
            Object result = primitiveClone(value);
            visited.put(value, result);
            return result;
        }
        if (value instanceof List<?> list) {
            List<Object> result = new ArrayList<>(list.size());
            visited.put(value, result);
            for (Object item : list) result.add(copy(item));
            return result;
        }
        if (value instanceof Set<?> set) {
            Set<Object> result = new LinkedHashSet<>();
            visited.put(value, result);
            for (Object item : set) result.add(copy(item));
            return result;
        }
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> result = new LinkedHashMap<>();
            visited.put(value, result);
            map.forEach((key, item) -> result.put(copy(key), copy(item)));
            return result;
        }
        if (!(value instanceof SppModel model))
            throw new IllegalStateException("Cannot snapshot " + value.getClass().getName() + ": MODEL_ACCESS_MISSING");
        SppModel result = model.sppNew();
        visited.put(value, result);
        model.sppEach((property, fact) -> result.sppSet(property, copy(fact)));
        return result;
    }

    /** The object a snapshot value stands for: its original when it was copied, else the (immutable) value itself. */
    private static Object original(Object snapshot, Map<Object, Object> originals) {
        Object original = snapshot == null ? null : originals.get(snapshot);
        return original == null ? snapshot : original;
    }

    /** Puts the facts of a snapshot back into its original object and returns that object. */
    private static Object back(Object snapshot, Map<Object, Object> originals, Map<Object, Object> visited) {
        Object original = original(snapshot, originals);
        restore(original, snapshot, originals, visited);
        return original;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void restore(Object target, Object snapshot, Map<Object, Object> originals, Map<Object, Object> visited) {
        if (target == snapshot || target == null || snapshot == null || immutable(target)) return;
        if (visited.put(target, snapshot) != null) return;
        if (target instanceof Object[] array && snapshot instanceof Object[] previous) {
            for (int i = 0; i < Math.min(array.length, previous.length); i++) array[i] = back(previous[i], originals, visited);
            return;
        }
        if (target.getClass().isArray()) {
            primitiveRestore(target, snapshot);
            return;
        }
        if (target instanceof List targetList && snapshot instanceof List snapshotList) {
            boolean changed = targetList.size() != snapshotList.size();
            for (int i = 0; !changed && i < targetList.size(); i++)
                changed = targetList.get(i) != original(snapshotList.get(i), originals);
            // Members leave an ordered collection before their facts (an ordering key among them) are put back.
            if (changed) targetList.clear();
            List<Object> members = new ArrayList<>(snapshotList.size());
            for (Object previous : snapshotList) members.add(back(previous, originals, visited));
            if (changed) targetList.addAll(members);
            return;
        }
        if (target instanceof Set targetSet && snapshot instanceof Set snapshotSet) {
            boolean changed = targetSet.size() != snapshotSet.size();
            for (Object previous : snapshotSet) changed |= !targetSet.contains(original(previous, originals));
            if (changed) targetSet.clear();
            List<Object> members = new ArrayList<>(snapshotSet.size());
            for (Object previous : snapshotSet) members.add(back(previous, originals, visited));
            if (changed) targetSet.addAll(members);
            return;
        }
        if (target instanceof Map targetMap && snapshot instanceof Map snapshotMap) {
            targetMap.keySet().retainAll(snapshotMap.keySet());
            for (Object key : snapshotMap.keySet()) {
                Object previous = back(snapshotMap.get(key), originals, visited);
                if (!targetMap.containsKey(key) || targetMap.get(key) != previous) targetMap.put(key, previous);
            }
            return;
        }
        if (target instanceof SppModel into && snapshot instanceof SppModel from)
            for (String property : into.sppProperties()) {
                Object current = into.sppGet(property), previous = back(from.sppGet(property), originals, visited);
                if (current != previous) into.sppSet(property, previous);
            }
    }

    private static Object primitiveClone(Object array) {
        if (array instanceof byte[] a) return a.clone();
        if (array instanceof int[] a) return a.clone();
        if (array instanceof long[] a) return a.clone();
        if (array instanceof double[] a) return a.clone();
        if (array instanceof char[] a) return a.clone();
        if (array instanceof boolean[] a) return a.clone();
        if (array instanceof short[] a) return a.clone();
        return ((float[]) array).clone();
    }

    private static void primitiveRestore(Object target, Object snapshot) {
        if (target instanceof byte[] t) System.arraycopy(snapshot, 0, t, 0, t.length);
        else if (target instanceof int[] t) System.arraycopy(snapshot, 0, t, 0, t.length);
        else if (target instanceof long[] t) System.arraycopy(snapshot, 0, t, 0, t.length);
        else if (target instanceof double[] t) System.arraycopy(snapshot, 0, t, 0, t.length);
        else if (target instanceof char[] t) System.arraycopy(snapshot, 0, t, 0, t.length);
        else if (target instanceof boolean[] t) System.arraycopy(snapshot, 0, t, 0, t.length);
        else if (target instanceof short[] t) System.arraycopy(snapshot, 0, t, 0, t.length);
        else if (target instanceof float[] t) System.arraycopy(snapshot, 0, t, 0, t.length);
    }

    /**
     * Values kept by reference: S++ scalars (numbers, text, booleans, dates, enums) and any other JDK value object a
     * physical type may use (java.util.Date, java.sql.Timestamp, UUID, a plain Object token). S++ replaces such a value,
     * it never changes one in place, so putting the reference back restores it; a snapshot never fails on one.
     */
    private static boolean immutable(Object value) {
        Class<?> type = value.getClass();
        return type.isEnum() || value instanceof Enum<?> || value instanceof WireMappedEnum || value instanceof String
                || value instanceof Number || value instanceof Boolean || value instanceof Character
                || value instanceof BigDecimal || value instanceof BigInteger || value instanceof Temporal
                || type == Object.class || JDK_VALUE.get(type);
    }

    private static final ClassValue<Boolean> JDK_VALUE = new ClassValue<>() {
        @Override protected Boolean computeValue(Class<?> type) {
            return !type.isArray() && type.getName().startsWith("java.") && !java.util.Collection.class.isAssignableFrom(type)
                    && !Map.class.isAssignableFrom(type);
        }
    };
}
