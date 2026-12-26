package com.servpp.service.runtime;

import com.servpp.calc.RingList;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;

/** Bridges source-language collection parameters and generated model properties. */
public final class ParticipantCollections {
    private ParticipantCollections() { }

    /** Marks an array of participants. Only request mappers enforce non-null elements. */
    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    public @interface Items { }

    public static <T> T findByKey(List<T> values, Object key, Function<T, ?> keyOf) {
        if (values instanceof com.servpp.service.repository.JdbcMembers<T> stored) return stored.findByKey(key);
        if (values instanceof spp.lib.SppCollection<T> index) return index.findByKey(key, keyOf);
        return first(values, value -> compare(keyOf.apply(value), key) == 0);
    }
    public static int length(Object values) {
        if (values == null) return 0;
        if (values instanceof java.util.Collection<?> collection) return collection.size();
        if (values != null && values.getClass().isArray()) return com.servpp.service.ngr.ModelFacts.arrayItems(values).size();
        throw new IllegalArgumentException("PARTICIPANT_COLLECTION_REQUIRED");
    }
    public static <T> List<T> list(T[] values) { return values == null ? null : new ArrayList<>(Arrays.asList(values)); }
    @SuppressWarnings("unchecked")
    public static <T> List<T> list(Object values) {
        if (values == null) { return null; }
        if (values instanceof List<?> list) return (List<T>) list;
        if (!values.getClass().isArray()) { throw new IllegalArgumentException("PARTICIPANT_COLLECTION_REQUIRES_ARRAY"); }
        return (List<T>) new ArrayList<>(com.servpp.service.ngr.ModelFacts.arrayItems(values));
    }
    /** Returns a new sequence; neither the input sequence nor its existing elements are mutated. */
    @SuppressWarnings("unchecked")
    public static <T> List<T> append(Object values, T element) {
        if (values == null || element == null) { throw new IllegalArgumentException("PARTICIPANT_APPEND_REQUIRES_VALUES"); }
        List<T> result = values instanceof List<?> list ? new ArrayList<>((List<T>) list) : new ArrayList<>(ParticipantCollections.<T>list(values));
        result.add(element); return result;
    }
    public static <T> List<T> insert(List<T> values, T element, Function<T, ?> key, boolean unique) {
        Objects.requireNonNull(element, "PARTICIPANT_ARRAY_NULL_ELEMENT");
        ArrayRetirement.touch(element);
        List<T> result = values == null ? new ArrayList<>() : new ArrayList<>(values);
        if (key == null) {
            if (unique && result.stream().anyMatch(member -> member == element))
                throw new IllegalStateException("PARTICIPANT_ARRAY_DUPLICATE_KEY");
            result.add(element);
        } else {
            Object elementKey = key.apply(element);
            if (unique && result.stream().anyMatch(member -> compare(key.apply(member), elementKey) == 0))
                throw new IllegalStateException("PARTICIPANT_ARRAY_DUPLICATE_KEY");
            result.add(element);
            result.sort((left, right) -> compare(key.apply(left), key.apply(right)));
        }
        return result;
    }

    public static <T> List<T> insert(T[] values, T element, Function<T, ?> key, boolean unique) {
        return insert(list(values), element, key, unique);
    }

    public static <T> List<T> remove(List<T> values, T element, Predicate<T> canRemove) {
        List<T> result = values == null ? new ArrayList<>() : new ArrayList<>(values);
        for (int i = 0; i < result.size(); i++) {
            if (result.get(i) == element) {
                requireRemovable(element, canRemove);
                result.remove(i);
                break;
            }
        }
        return result;
    }

    public static <T> List<T> ring(List<T> values) {
        return values == null || values instanceof RingList<?> ? values : new RingList<>(values);
    }

    public static <T> List<T> ringInsert(List<T> values, T element, Function<T, ?> key, boolean unique) {
        Objects.requireNonNull(element, "PARTICIPANT_ARRAY_NULL_ELEMENT");
        ArrayRetirement.touch(element);
        var result = values instanceof RingList<T> existing ? existing
                : new RingList<T>(values == null ? List.of() : values);
        int index = result.size();
        if (key != null) {
            Object elementKey = key.apply(element);
            if (!result.isEmpty() && compare(key.apply(result.getLast()), elementKey) >= 0) {
                int candidate = 0;
                for (T member : result) {
                    int order = compare(key.apply(member), elementKey);
                    if (order == 0 && unique) throw new IllegalStateException("PARTICIPANT_ARRAY_DUPLICATE_KEY");
                    if (order > 0) {
                        index = candidate;
                        break;
                    }
                    candidate++;
                }
            }
        } else if (unique && containsIdentity(result, element)) {
            throw new IllegalStateException("PARTICIPANT_ARRAY_DUPLICATE_KEY");
        }
        int position = index;
        if (values == result && !com.servpp.service.ngr.QuantumGraph.checkpoint(result)) {
            var copy = new RingList<>(result);
            copy.add(position, element);
            return copy;
        }
        result.add(position, element);
        return result;
    }

    /** The collection bound by APP {@code bind Type.field implementation "cls"}: descriptor is {@code cls;key=value;...}. */
    public static <T> List<T> bound(List<T> values, Function<T, ?> key, boolean unique, String binding) {
        if (values == null || values instanceof spp.lib.SppCollection<?>) return values;
        var result = spp.lib.CollectionBinding.of(binding).<T>create();
        for (T element : values) result.insertOrdered(element, key, unique);
        return result;
    }

    public static <T> List<T> boundInsert(List<T> values, T element, Function<T, ?> key, boolean unique, String binding) {
        Objects.requireNonNull(element, "PARTICIPANT_ARRAY_NULL_ELEMENT");
        ArrayRetirement.touch(element);
        spp.lib.SppCollection<T> result = values instanceof spp.lib.SppCollection<T> existing ? existing
                : (spp.lib.SppCollection<T>) bound(values == null ? List.of() : values, key, unique, binding);
        if (values == result && !com.servpp.service.ngr.QuantumGraph.checkpoint(result)) result = result.copy();
        result.insertOrdered(element, key, unique);
        return result;
    }

    public static <T> List<T> boundRemove(List<T> values, T element, Predicate<T> canRemove, Function<T, ?> key,
                                          boolean unique, String binding) {
        return ringRemove(bound(values, key, unique, binding), element, canRemove);
    }

    public static <T> List<T> ringRemove(List<T> values, T element, Predicate<T> canRemove) {
        if (!containsIdentity(values, element)) return values;
        requireRemovable(element, canRemove);
        return retire(values, element);
    }

    static boolean containsIdentity(List<?> values, Object candidate) {
        if (values == null) return false;
        if (values instanceof spp.lib.SppCollection<?> ring) return ring.containsIdentity(candidate);
        for (Object element : values) if (element == candidate) return true;
        return false;
    }

    static <T> List<T> retire(List<T> values, Object candidate) {
        if (values instanceof spp.lib.SppCollection<T> ring) {
            if (!ring.containsIdentity(candidate)) return ring;
            spp.lib.SppCollection<T> retained = com.servpp.service.ngr.QuantumGraph.checkpoint(ring) ? ring : ring.copy();
            retained.removeIdentity(candidate);
            return retained;
        }
        int index = 0;
        for (T element : values) {
            if (element == candidate) {
                var retained = new ArrayList<>(values);
                retained.remove(index);
                return retained;
            }
            index++;
        }
        return values;
    }

    public static <T> List<T> remove(T[] values, T element, Predicate<T> canRemove) {
        return remove(list(values), element, canRemove);
    }

    public static <T> void requireRemovable(T element, Predicate<T> canRemove) {
        if (!canRemove.test(element)) throw new IllegalStateException("QUANTUM_REMOVE_NONZERO");
    }

    public static boolean zero(Number value) {
        return value == null || new BigDecimal(value.toString()).signum() == 0;
    }

    /** a[cond]: the matching elements, in order (a plain loop). */
    public static <T> List<T> filter(List<T> values, Predicate<T> condition) {
        if (values == null) return List.of();
        var result = new ArrayList<T>();
        for (int i = 0, n = values.size(); i < n; i++) { T item = values.get(i); if (condition == null || condition.test(item)) result.add(item); }
        return result;
    }

    // Fused chains over a[cond].field.terminal: one loop, no intermediate array. A null predicate matches every element.
    /** Passes a local into a predicate by value, so the predicate never captures a mutable variable. */
    public static <A, R> R let(A value, java.util.function.Function<A, R> body) { return body.apply(value); }
    /** As let, for chains that yield a list: a definite List type keeps overloaded callers (reverse, filter) unambiguous. */
    public static <A, R> List<R> letList(A value, java.util.function.Function<A, List<R>> body) { return body.apply(value); }
    /** Passes 2 locals by value in one call: every argument is evaluated outside the body lambda, so none is captured. */
    public static <A1, A2, R> R let(A1 v1, A2 v2, Fn2<A1, A2, R> body) { return body.apply(v1, v2); }
    public static <A1, A2, R> List<R> letList(A1 v1, A2 v2, Fn2<A1, A2, List<R>> body) { return body.apply(v1, v2); }
    @FunctionalInterface public interface Fn2<A1, A2, R> { R apply(A1 v1, A2 v2); }
    /** Passes 3 locals by value in one call: every argument is evaluated outside the body lambda, so none is captured. */
    public static <A1, A2, A3, R> R let(A1 v1, A2 v2, A3 v3, Fn3<A1, A2, A3, R> body) { return body.apply(v1, v2, v3); }
    public static <A1, A2, A3, R> List<R> letList(A1 v1, A2 v2, A3 v3, Fn3<A1, A2, A3, List<R>> body) { return body.apply(v1, v2, v3); }
    @FunctionalInterface public interface Fn3<A1, A2, A3, R> { R apply(A1 v1, A2 v2, A3 v3); }
    /** Passes 4 locals by value in one call: every argument is evaluated outside the body lambda, so none is captured. */
    public static <A1, A2, A3, A4, R> R let(A1 v1, A2 v2, A3 v3, A4 v4, Fn4<A1, A2, A3, A4, R> body) { return body.apply(v1, v2, v3, v4); }
    public static <A1, A2, A3, A4, R> List<R> letList(A1 v1, A2 v2, A3 v3, A4 v4, Fn4<A1, A2, A3, A4, List<R>> body) { return body.apply(v1, v2, v3, v4); }
    @FunctionalInterface public interface Fn4<A1, A2, A3, A4, R> { R apply(A1 v1, A2 v2, A3 v3, A4 v4); }
    /** Passes 5 locals by value in one call: every argument is evaluated outside the body lambda, so none is captured. */
    public static <A1, A2, A3, A4, A5, R> R let(A1 v1, A2 v2, A3 v3, A4 v4, A5 v5, Fn5<A1, A2, A3, A4, A5, R> body) { return body.apply(v1, v2, v3, v4, v5); }
    public static <A1, A2, A3, A4, A5, R> List<R> letList(A1 v1, A2 v2, A3 v3, A4 v4, A5 v5, Fn5<A1, A2, A3, A4, A5, List<R>> body) { return body.apply(v1, v2, v3, v4, v5); }
    @FunctionalInterface public interface Fn5<A1, A2, A3, A4, A5, R> { R apply(A1 v1, A2 v2, A3 v3, A4 v4, A5 v5); }
    /** Passes 6 locals by value in one call: every argument is evaluated outside the body lambda, so none is captured. */
    public static <A1, A2, A3, A4, A5, A6, R> R let(A1 v1, A2 v2, A3 v3, A4 v4, A5 v5, A6 v6, Fn6<A1, A2, A3, A4, A5, A6, R> body) { return body.apply(v1, v2, v3, v4, v5, v6); }
    public static <A1, A2, A3, A4, A5, A6, R> List<R> letList(A1 v1, A2 v2, A3 v3, A4 v4, A5 v5, A6 v6, Fn6<A1, A2, A3, A4, A5, A6, List<R>> body) { return body.apply(v1, v2, v3, v4, v5, v6); }
    @FunctionalInterface public interface Fn6<A1, A2, A3, A4, A5, A6, R> { R apply(A1 v1, A2 v2, A3 v3, A4 v4, A5 v5, A6 v6); }
    /** Passes 7 locals by value in one call: every argument is evaluated outside the body lambda, so none is captured. */
    public static <A1, A2, A3, A4, A5, A6, A7, R> R let(A1 v1, A2 v2, A3 v3, A4 v4, A5 v5, A6 v6, A7 v7, Fn7<A1, A2, A3, A4, A5, A6, A7, R> body) { return body.apply(v1, v2, v3, v4, v5, v6, v7); }
    public static <A1, A2, A3, A4, A5, A6, A7, R> List<R> letList(A1 v1, A2 v2, A3 v3, A4 v4, A5 v5, A6 v6, A7 v7, Fn7<A1, A2, A3, A4, A5, A6, A7, List<R>> body) { return body.apply(v1, v2, v3, v4, v5, v6, v7); }
    @FunctionalInterface public interface Fn7<A1, A2, A3, A4, A5, A6, A7, R> { R apply(A1 v1, A2 v2, A3 v3, A4 v4, A5 v5, A6 v6, A7 v7); }
    /** Passes 8 locals by value in one call: every argument is evaluated outside the body lambda, so none is captured. */
    public static <A1, A2, A3, A4, A5, A6, A7, A8, R> R let(A1 v1, A2 v2, A3 v3, A4 v4, A5 v5, A6 v6, A7 v7, A8 v8, Fn8<A1, A2, A3, A4, A5, A6, A7, A8, R> body) { return body.apply(v1, v2, v3, v4, v5, v6, v7, v8); }
    public static <A1, A2, A3, A4, A5, A6, A7, A8, R> List<R> letList(A1 v1, A2 v2, A3 v3, A4 v4, A5 v5, A6 v6, A7 v7, A8 v8, Fn8<A1, A2, A3, A4, A5, A6, A7, A8, List<R>> body) { return body.apply(v1, v2, v3, v4, v5, v6, v7, v8); }
    @FunctionalInterface public interface Fn8<A1, A2, A3, A4, A5, A6, A7, A8, R> { R apply(A1 v1, A2 v2, A3 v3, A4 v4, A5 v5, A6 v6, A7 v7, A8 v8); }

    private static <T> List<T> view(T[] values) { return values == null ? null : Arrays.asList(values); }

    /** a[i]: the element at position i (from 0); a position outside the array is rejected with SPP_ARRAY_RANGE. */
    public static <T> T at(List<T> values, java.math.BigDecimal index) {
        int size = values == null ? 0 : values.size();
        int position;
        try {
            position = index == null ? -1 : index.intValueExact();
        } catch (ArithmeticException notInteger) {
            throw new TextRejection(TextRejection.ARRAY_RANGE, "Index " + index.toPlainString() + " is not an integer");
        }
        if (position < 0 || position >= size)
            throw new TextRejection(TextRejection.ARRAY_RANGE, "Index " + (index == null ? "null" : index.toPlainString()) + " outside array of length " + size);
        return values.get(position);
    }
    public static <T> T at(T[] values, java.math.BigDecimal index) { return at(view(values), index); }

    /** a[i].field: the field of the element at position i, or null when the element has no value. */
    public static <T, R> R atOf(List<T> values, java.math.BigDecimal index, Function<T, R> field) {
        T item = at(values, index);
        return item == null ? null : field.apply(item);
    }
    public static <T, R> R atOf(T[] values, java.math.BigDecimal index, Function<T, R> field) { return atOf(view(values), index, field); }

    /** a[cond].first: the first match, or null when nothing matches (the same no-value result as a.first of an empty array). */
    public static <T> T first(List<T> values, Predicate<T> condition) {
        if (values == null) return null;
        for (int i = 0, n = values.size(); i < n; i++) { T item = values.get(i); if (condition == null || condition.test(item)) return item; }
        return null;
    }
    public static <T> T first(T[] values, Predicate<T> condition) { return first(view(values), condition); }

    /** a[cond].last: the last match, or null when nothing matches. */
    public static <T> T last(List<T> values, Predicate<T> condition) {
        if (values == null) return null;
        for (int i = values.size() - 1; i >= 0; i--) { T item = values.get(i); if (condition == null || condition.test(item)) return item; }
        return null;
    }
    public static <T> T last(T[] values, Predicate<T> condition) { return last(view(values), condition); }

    /** a[cond].field.first: the field of the first match, or null. */
    public static <T, R> R firstOf(List<T> values, Predicate<T> condition, Function<T, R> field) {
        T item = first(values, condition);
        return item == null ? null : field.apply(item);
    }
    public static <T, R> R firstOf(T[] values, Predicate<T> condition, Function<T, R> field) { return firstOf(view(values), condition, field); }
    public static <T, R> R lastOf(List<T> values, Predicate<T> condition, Function<T, R> field) {
        T item = last(values, condition);
        return item == null ? null : field.apply(item);
    }
    public static <T, R> R lastOf(T[] values, Predicate<T> condition, Function<T, R> field) { return lastOf(view(values), condition, field); }

    /** a[cond].exists: true when some element matches. */
    public static <T> boolean exists(List<T> values, Predicate<T> condition) {
        if (values == null) return false;
        for (int i = 0, n = values.size(); i < n; i++) if (condition == null || condition.test(values.get(i))) return true;
        return false;
    }
    public static <T> boolean exists(T[] values, Predicate<T> condition) { return exists(view(values), condition); }

    /** a[cond].length: the number of matches. */
    public static <T> int count(List<T> values, Predicate<T> condition) {
        if (values == null) return 0;
        int count = 0;
        for (int i = 0, n = values.size(); i < n; i++) if (condition == null || condition.test(values.get(i))) count++;
        return count;
    }
    public static <T> int count(T[] values, Predicate<T> condition) { return count(view(values), condition); }

    /** a[cond].field: the field values of the matches, in order. */
    public static <T, R> List<R> project(List<T> values, Predicate<T> condition, Function<T, R> field) {
        var result = new ArrayList<R>();
        if (values == null) return result;
        for (int i = 0, n = values.size(); i < n; i++) { T item = values.get(i); if (condition == null || condition.test(item)) result.add(field.apply(item)); }
        return result;
    }
    public static <T, R> List<R> project(T[] values, Predicate<T> condition, Function<T, R> field) { return project(view(values), condition, field); }

    /** a[cond].field.sum: the exact decimal sum; 0 when nothing matches. A null field value counts as 0. */
    public static <T> BigDecimal sum(List<T> values, Predicate<T> condition, Function<T, ?> field) {
        BigDecimal total = BigDecimal.ZERO;
        if (values == null) return total;
        for (int i = 0, n = values.size(); i < n; i++) {
            T item = values.get(i);
            if (condition != null && !condition.test(item)) continue;
            Object value = field.apply(item);
            if (value == null) continue;
            total = total.add(value instanceof BigDecimal decimal ? decimal : value instanceof Integer || value instanceof Long || value instanceof Short
                    ? BigDecimal.valueOf(((Number) value).longValue()) : new BigDecimal(value.toString()));
        }
        return total;
    }
    public static <T> BigDecimal sum(T[] values, Predicate<T> condition, Function<T, ?> field) { return sum(view(values), condition, field); }

    /** a[cond].field.min: the smallest field value, or null when nothing matches (the same no-value result as first). */
    public static <T, R extends Comparable<? super R>> R min(List<T> values, Predicate<T> condition, Function<T, R> field) {
        R best = null;
        if (values == null) return null;
        for (int i = 0, n = values.size(); i < n; i++) {
            T item = values.get(i);
            if (condition != null && !condition.test(item)) continue;
            R value = field.apply(item);
            if (value != null && (best == null || value.compareTo(best) < 0)) best = value;
        }
        return best;
    }
    public static <T, R extends Comparable<? super R>> R min(T[] values, Predicate<T> condition, Function<T, R> field) { return min(view(values), condition, field); }

    /** a[cond].field.max: the largest field value, or null when nothing matches. */
    public static <T, R extends Comparable<? super R>> R max(List<T> values, Predicate<T> condition, Function<T, R> field) {
        R best = null;
        if (values == null) return null;
        for (int i = 0, n = values.size(); i < n; i++) {
            T item = values.get(i);
            if (condition != null && !condition.test(item)) continue;
            R value = field.apply(item);
            if (value != null && (best == null || value.compareTo(best) > 0)) best = value;
        }
        return best;
    }
    public static <T, R extends Comparable<? super R>> R max(T[] values, Predicate<T> condition, Function<T, R> field) { return max(view(values), condition, field); }

    public static <T> List<T> filter(T[] values, Predicate<T> condition) {
        return filter(list(values), condition);
    }

    public static <T> List<T> reverse(List<T> values) {
        return values == null ? List.of() : values.reversed();
    }

    public static <T> List<T> reverse(T[] values) {
        return reverse(list(values));
    }

    public static <T> List<T> iterable(List<T> values) {
        return values == null ? List.of() : values;
    }

    public static <T> List<T> iterable(T[] values) {
        return values == null ? List.of() : Arrays.asList(values);
    }

    public static <T> T first(List<T> values) {
        return values == null || values.isEmpty() ? null : values.getFirst();
    }

    public static <T> T first(T[] values) {
        return values == null || values.length == 0 ? null : values[0];
    }

    public static <T> T last(List<T> values) {
        return values == null || values.isEmpty() ? null : values.getLast();
    }

    public static <T> T last(T[] values) {
        return values == null || values.length == 0 ? null : values[values.length - 1];
    }

    @SuppressWarnings("unchecked")
    private static int compare(Object left, Object right) {
        if (left == right) return 0;
        if (left == null) return -1;
        if (right == null) return 1;
        if (left instanceof Number a && right instanceof Number b)
            return new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString()));
        return ((Comparable<Object>) left).compareTo(right);
    }

    /** A typed array of the list's elements (the generator passes {@code X[]::new}); null stays null. */
    public static <T> T[] array(List<? extends T> values, java.util.function.IntFunction<T[]> make) {
        return values == null ? null : values.toArray(make.apply(values.size()));
    }
    public static long[] longArray(List<?> values) {
        if (values == null) return null;
        long[] result = new long[values.size()];
        for (int i = 0; i < result.length; i++) result[i] = (Long) values.get(i);
        return result;
    }
    public static int[] intArray(List<?> values) {
        if (values == null) return null;
        int[] result = new int[values.size()];
        for (int i = 0; i < result.length; i++) result[i] = (Integer) values.get(i);
        return result;
    }
    public static double[] doubleArray(List<?> values) {
        if (values == null) return null;
        double[] result = new double[values.size()];
        for (int i = 0; i < result.length; i++) result[i] = (Double) values.get(i);
        return result;
    }
    public static float[] floatArray(List<?> values) {
        if (values == null) return null;
        float[] result = new float[values.size()];
        for (int i = 0; i < result.length; i++) result[i] = (Float) values.get(i);
        return result;
    }
    public static short[] shortArray(List<?> values) {
        if (values == null) return null;
        short[] result = new short[values.size()];
        for (int i = 0; i < result.length; i++) result[i] = (Short) values.get(i);
        return result;
    }
    public static byte[] byteArray(List<?> values) {
        if (values == null) return null;
        byte[] result = new byte[values.size()];
        for (int i = 0; i < result.length; i++) result[i] = (Byte) values.get(i);
        return result;
    }
    public static char[] charArray(List<?> values) {
        if (values == null) return null;
        char[] result = new char[values.size()];
        for (int i = 0; i < result.length; i++) result[i] = (Character) values.get(i);
        return result;
    }
    public static boolean[] booleanArray(List<?> values) {
        if (values == null) return null;
        boolean[] result = new boolean[values.size()];
        for (int i = 0; i < result.length; i++) result[i] = (Boolean) values.get(i);
        return result;
    }
}
