package com.servpp.service.runtime;

import java.lang.reflect.Array;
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
    public static int length(Object values) {
        if (values == null) return 0;
        if (values instanceof java.util.Collection<?> collection) return collection.size();
        if (values != null && values.getClass().isArray()) return Array.getLength(values);
        throw new IllegalArgumentException("PARTICIPANT_COLLECTION_REQUIRED");
    }
    public static <T> List<T> list(T[] values) { return values == null ? null : new ArrayList<>(Arrays.asList(values)); }
    @SuppressWarnings("unchecked")
    public static <T> List<T> list(Object values) {
        if (values == null) { return null; }
        if (values instanceof List<?> list) return (List<T>) list;
        if (!values.getClass().isArray()) { throw new IllegalArgumentException("PARTICIPANT_COLLECTION_REQUIRES_ARRAY"); }
        List<T> result = new ArrayList<>(Array.getLength(values));
        for (int i=0; i<Array.getLength(values); i++) { result.add((T)Array.get(values,i)); }
        return result;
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

    public static <T> List<T> remove(T[] values, T element, Predicate<T> canRemove) {
        return remove(list(values), element, canRemove);
    }

    public static <T> void requireRemovable(T element, Predicate<T> canRemove) {
        if (!canRemove.test(element)) throw new IllegalStateException("QUANTUM_REMOVE_NONZERO");
    }

    public static boolean zero(Number value) {
        return value == null || new BigDecimal(value.toString()).signum() == 0;
    }

    public static <T> List<T> filter(List<T> values, Predicate<T> condition) {
        return values == null ? List.of() : values.stream().filter(condition).toList();
    }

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

    public static Object array(List<?> values, Class<?> component) {
        if (values == null) { return null; }
        Object result = Array.newInstance(component, values.size());
        for (int i=0; i<values.size(); i++) { Array.set(result,i,values.get(i)); }
        return result;
    }
}
