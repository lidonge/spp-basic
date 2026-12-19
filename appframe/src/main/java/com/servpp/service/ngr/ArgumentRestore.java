package com.servpp.service.ngr;

import com.servpp.service.runtime.WireMappedEnum;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.temporal.Temporal;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.RandomAccess;

/**
 * Restore of the request data a generated update receives (NGR, LocalTx step 2): {@link #capture} copies the arguments
 * through their generated model accessors and returns the action that puts the copied values back IN PLACE if the
 * transaction does not commit. Nested objects of the same class are restored member by member, so their identity (and
 * the identity-keyed read snapshots and property changes attached to them) survives; lists of the same size element by
 * element, otherwise cleared and refilled; maps key by key. Emitted updates register it with
 * {@code $sppTx.onRollback(ArgumentRestore.capture(...))}.
 */
public final class ArgumentRestore {
    private ArgumentRestore() { }

    /** Copies {@code arguments} now; the returned action restores them (one identity map, so shared objects stay shared). */
    public static Runnable capture(Object... arguments) {
        Map<Object, Object> visited = new IdentityHashMap<>();
        Object[] snapshots = new Object[arguments.length];
        for (int i = 0; i < arguments.length; i++) snapshots[i] = copy(arguments[i], visited);
        return () -> {
            Map<Object, Object> restored = new IdentityHashMap<>();
            for (int i = 0; i < arguments.length; i++) restore(arguments[i], snapshots[i], restored);
        };
    }

    private static Object copy(Object value, Map<Object, Object> visited) {
        if (value instanceof com.servpp.service.repository.JdbcMembers<?> || value == null || immutable(value)) return value;
        Object existing = visited.get(value);
        if (existing != null) return existing;
        if (value instanceof Object[] array) {
            Object[] result = array.clone();
            visited.put(value, result);
            for (int i = 0; i < array.length; i++) result[i] = copy(array[i], visited);
            return result;
        }
        if (value.getClass().isArray()) return primitiveClone(value);
        if (value instanceof List<?> list) {
            List<Object> result = new ArrayList<>(list.size());
            visited.put(value, result);
            for (Object item : list) result.add(copy(item, visited));
            return result;
        }
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> result = new LinkedHashMap<>();
            visited.put(value, result);
            map.forEach((key, item) -> result.put(copy(key, visited), copy(item, visited)));
            return result;
        }
        if (!(value instanceof SppModel model))
            throw new IllegalStateException("Cannot snapshot " + value.getClass().getName() + ": MODEL_ACCESS_MISSING");
        SppModel result = model.sppNew();
        visited.put(value, result);
        model.sppEach((property, fact) -> result.sppSet(property, copy(fact, visited)));
        return result;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void restore(Object target, Object snapshot, Map<Object, Object> visited) {
        if (target == snapshot || target == null || snapshot == null || immutable(target)) return;
        if (visited.put(target, snapshot) != null) return;
        if (target instanceof Object[] array && snapshot instanceof Object[] previous) {
            for (int i = 0; i < array.length; i++) {
                if (inPlace(array[i], previous[i])) restore(array[i], previous[i], visited);
                else array[i] = copy(previous[i], new IdentityHashMap<>());
            }
            return;
        }
        if (target.getClass().isArray()) {
            primitiveRestore(target, snapshot);
            return;
        }
        if (target instanceof List targetList && snapshot instanceof List snapshotList) {
            if (targetList.size() == snapshotList.size()) {
                for (int i = 0; i < targetList.size(); i++) {
                    Object item = targetList.get(i), previous = snapshotList.get(i);
                    if (inPlace(item, previous)) restore(item, previous, visited);
                    else if (targetList instanceof RandomAccess) targetList.set(i, copy(previous, new IdentityHashMap<>()));
                }
            } else {
                targetList.clear();
                targetList.addAll(snapshotList);
            }
            return;
        }
        if (target instanceof Map targetMap && snapshot instanceof Map snapshotMap) {
            targetMap.keySet().retainAll(snapshotMap.keySet());
            for (Object key : snapshotMap.keySet()) {
                Object current = targetMap.get(key), previous = snapshotMap.get(key);
                if (inPlace(current, previous)) restore(current, previous, visited);
                else targetMap.put(key, copy(previous, new IdentityHashMap<>()));
            }
            return;
        }
        if (target instanceof SppModel into && snapshot instanceof SppModel from)
            for (String property : into.sppProperties()) {
                Object current = into.sppGet(property), previous = from.sppGet(property);
                if (inPlace(current, previous)) restore(current, previous, visited);
                else into.sppSet(property, copy(previous, new IdentityHashMap<>()));
            }
    }

    private static boolean inPlace(Object target, Object snapshot) {
        return target != null && snapshot != null && target.getClass() == snapshot.getClass() && !immutable(target)
                && (!(target instanceof Object[] array) || array.length == ((Object[]) snapshot).length)
                && (target instanceof Object[] || !target.getClass().isArray());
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

    private static boolean immutable(Object value) {
        Class<?> type = value.getClass();
        return type.isEnum() || value instanceof Enum<?> || value instanceof WireMappedEnum || value instanceof String
                || value instanceof Number || value instanceof Boolean || value instanceof Character
                || value instanceof BigDecimal || value instanceof BigInteger || value instanceof Temporal;
    }
}
