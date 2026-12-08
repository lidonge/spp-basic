import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

final class SppCollections {
    private SppCollections() { }

    static <T> List<T> iterable(List<T> values) {
        return values == null ? List.of() : values;
    }

    static <T> List<T> iterable(T[] values) {
        return values == null ? List.of() : Arrays.asList(values);
    }

    static <T> List<T> append(List<T> values, T item) {
        if (values == null || item == null) throw new IllegalArgumentException("PARTICIPANT_APPEND_REQUIRES_VALUES");
        var next = new ArrayList<>(values);
        next.add(item);
        return next;
    }

    static <T> void hydrate(List<T> target, List<T> source) {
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

    static <T> List<T> assign(List<T> target, List<T> source) {
        if (source == null) return target;
        if (target == null) target = new ArrayList<>();
        hydrate(target, source);
        return target;
    }

    static int length(List<?> values) {
        return iterable(values).size();
    }

    static int length(Object[] values) {
        return values == null ? 0 : values.length;
    }

    static <T> T first(List<T> values) {
        return values == null || values.isEmpty() ? null : values.getFirst();
    }

    static <T> T first(T[] values) {
        return first(iterable(values));
    }

    static <T> T last(List<T> values) {
        return values == null || values.isEmpty() ? null : values.getLast();
    }

    static <T> T last(T[] values) {
        return last(iterable(values));
    }
}
