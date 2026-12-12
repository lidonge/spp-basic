import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public final class SppCollections {
    private SppCollections() { }

    public static <T> List<T> iterable(List<T> values) {
        return values == null ? List.of() : values;
    }

    public static <T> List<T> iterable(T[] values) {
        return values == null ? List.of() : Arrays.asList(values);
    }

    public static <T> List<T> append(List<T> values, T item) {
        if (item == null) throw new IllegalArgumentException("PARTICIPANT_APPEND_REQUIRES_VALUES");
        var next = values == null ? new ArrayList<T>() : new ArrayList<>(values);
        next.add(item);
        return next;
    }

    /** xs += value for a collection of scalars: a new list, the original is untouched. */
    @SuppressWarnings("unchecked")
    public static <T> T[] insert(T[] values, T item, Class<T> type) {
        Objects.requireNonNull(item, "PARTICIPANT_ARRAY_NULL_ELEMENT");
        int size = values == null ? 0 : values.length;
        T[] next = values == null ? (T[]) java.lang.reflect.Array.newInstance(type, 1) : Arrays.copyOf(values, size + 1);
        next[size] = item;
        return next;
    }

    public static <T> void hydrate(List<T> target, List<T> source) {
        Objects.requireNonNull(target, "PARTICIPANT_COLLECTION_REQUIRED");
        Objects.requireNonNull(source, "PARTICIPANT_COLLECTION_REQUIRED");
        if (target == source) return;
        var next = new ArrayList<T>(source.size());
        for (int index = 0; index < source.size(); index++) {
            T existing = index < target.size() ? target.get(index) : null;
            next.add(SppParticipants.hydrateCopy(existing, source.get(index)));
        }
        target.clear();
        target.addAll(next);
    }

    public static <T> List<T> assign(List<T> target, List<T> source) {
        if (source == null) return target;
        if (target == null) target = new ArrayList<>();
        hydrate(target, source);
        return target;
    }

    public static int length(List<?> values) {
        return iterable(values).size();
    }

    public static int length(Object[] values) {
        return values == null ? 0 : values.length;
    }

    public static <T> T first(List<T> values) {
        return values == null || values.isEmpty() ? null : values.getFirst();
    }

    public static <T> T first(T[] values) {
        return first(iterable(values));
    }

    public static <T> T last(List<T> values) {
        return values == null || values.isEmpty() ? null : values.getLast();
    }

    public static <T> T last(T[] values) {
        return last(iterable(values));
    }
    /** Passes a local into a predicate by value, so the predicate never captures a mutable variable. */
    public static <A, R> R let(A value, java.util.function.Function<A, R> body) { return body.apply(value); }
    /** As let, for chains that yield a list: a definite List type keeps overloaded callers (reverse, filter) unambiguous. */
    public static <A, R> List<R> letList(A value, java.util.function.Function<A, List<R>> body) { return body.apply(value); }

    private static <T> List<T> view(T[] values) { return values == null ? null : java.util.Arrays.asList(values); }

    public static <T> List<T> filter(List<T> values, java.util.function.Predicate<T> condition) {
        var result = new java.util.ArrayList<T>();
        if (values == null) return result;
        for (int i = 0, n = values.size(); i < n; i++) { T item = values.get(i); if (condition == null || condition.test(item)) result.add(item); }
        return result;
    }
    public static <T> List<T> filter(T[] values, java.util.function.Predicate<T> condition) { return filter(view(values), condition); }

    /** a[i]: the element at position i (from 0); a position outside the array is rejected with SPP_ARRAY_RANGE. */
    public static <T> T at(List<T> values, java.math.BigDecimal index) {
        int size = values == null ? 0 : values.size();
        int position;
        try {
            position = index == null ? -1 : index.intValueExact();
        } catch (ArithmeticException notInteger) {
            throw BusinessException.textFailure("SPP_ARRAY_RANGE", "Index " + index.toPlainString() + " is not an integer");
        }
        if (position < 0 || position >= size)
            throw BusinessException.textFailure("SPP_ARRAY_RANGE", "Index " + (index == null ? "null" : index.toPlainString()) + " outside array of length " + size);
        return values.get(position);
    }
    public static <T> T at(T[] values, java.math.BigDecimal index) { return at(view(values), index); }

    public static <T, R> R atOf(List<T> values, java.math.BigDecimal index, java.util.function.Function<T, R> field) {
        T item = at(values, index);
        return item == null ? null : field.apply(item);
    }
    public static <T, R> R atOf(T[] values, java.math.BigDecimal index, java.util.function.Function<T, R> field) { return atOf(view(values), index, field); }

    public static <T> T first(List<T> values, java.util.function.Predicate<T> condition) {
        if (values == null) return null;
        for (int i = 0, n = values.size(); i < n; i++) { T item = values.get(i); if (condition == null || condition.test(item)) return item; }
        return null;
    }
    public static <T> T first(T[] values, java.util.function.Predicate<T> condition) { return first(view(values), condition); }

    public static <T> T last(List<T> values, java.util.function.Predicate<T> condition) {
        if (values == null) return null;
        for (int i = values.size() - 1; i >= 0; i--) { T item = values.get(i); if (condition == null || condition.test(item)) return item; }
        return null;
    }
    public static <T> T last(T[] values, java.util.function.Predicate<T> condition) { return last(view(values), condition); }

    public static <T, R> R firstOf(List<T> values, java.util.function.Predicate<T> condition, java.util.function.Function<T, R> field) {
        T item = first(values, condition);
        return item == null ? null : field.apply(item);
    }
    public static <T, R> R firstOf(T[] values, java.util.function.Predicate<T> condition, java.util.function.Function<T, R> field) { return firstOf(view(values), condition, field); }

    public static <T, R> R lastOf(List<T> values, java.util.function.Predicate<T> condition, java.util.function.Function<T, R> field) {
        T item = last(values, condition);
        return item == null ? null : field.apply(item);
    }
    public static <T, R> R lastOf(T[] values, java.util.function.Predicate<T> condition, java.util.function.Function<T, R> field) { return lastOf(view(values), condition, field); }

    public static <T> boolean exists(List<T> values, java.util.function.Predicate<T> condition) {
        if (values == null) return false;
        for (int i = 0, n = values.size(); i < n; i++) if (condition == null || condition.test(values.get(i))) return true;
        return false;
    }
    public static <T> boolean exists(T[] values, java.util.function.Predicate<T> condition) { return exists(view(values), condition); }

    public static <T> int count(List<T> values, java.util.function.Predicate<T> condition) {
        if (values == null) return 0;
        int count = 0;
        for (int i = 0, n = values.size(); i < n; i++) if (condition == null || condition.test(values.get(i))) count++;
        return count;
    }
    public static <T> int count(T[] values, java.util.function.Predicate<T> condition) { return count(view(values), condition); }

    public static <T, R> List<R> project(List<T> values, java.util.function.Predicate<T> condition, java.util.function.Function<T, R> field) {
        var result = new java.util.ArrayList<R>();
        if (values == null) return result;
        for (int i = 0, n = values.size(); i < n; i++) { T item = values.get(i); if (condition == null || condition.test(item)) result.add(field.apply(item)); }
        return result;
    }
    public static <T, R> List<R> project(T[] values, java.util.function.Predicate<T> condition, java.util.function.Function<T, R> field) { return project(view(values), condition, field); }

    /** The exact decimal sum of the field over the matches; 0 when nothing matches. */
    public static <T> java.math.BigDecimal sum(List<T> values, java.util.function.Predicate<T> condition, java.util.function.Function<T, ?> field) {
        java.math.BigDecimal total = java.math.BigDecimal.ZERO;
        if (values == null) return total;
        for (int i = 0, n = values.size(); i < n; i++) {
            T item = values.get(i);
            if (condition != null && !condition.test(item)) continue;
            Object value = field.apply(item);
            if (value == null) continue;
            total = total.add(value instanceof java.math.BigDecimal decimal ? decimal : value instanceof Integer || value instanceof Long || value instanceof Short
                    ? java.math.BigDecimal.valueOf(((Number) value).longValue()) : new java.math.BigDecimal(value.toString()));
        }
        return total;
    }
    public static <T> java.math.BigDecimal sum(T[] values, java.util.function.Predicate<T> condition, java.util.function.Function<T, ?> field) { return sum(view(values), condition, field); }

    public static <T, R extends Comparable<? super R>> R min(List<T> values, java.util.function.Predicate<T> condition, java.util.function.Function<T, R> field) {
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
    public static <T, R extends Comparable<? super R>> R min(T[] values, java.util.function.Predicate<T> condition, java.util.function.Function<T, R> field) { return min(view(values), condition, field); }

    public static <T, R extends Comparable<? super R>> R max(List<T> values, java.util.function.Predicate<T> condition, java.util.function.Function<T, R> field) {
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
    public static <T, R extends Comparable<? super R>> R max(T[] values, java.util.function.Predicate<T> condition, java.util.function.Function<T, R> field) { return max(view(values), condition, field); }
}
