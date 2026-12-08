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
        if (values == null || item == null) throw new IllegalArgumentException("PARTICIPANT_APPEND_REQUIRES_VALUES");
        var next = new ArrayList<>(values);
        next.add(item);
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
}
