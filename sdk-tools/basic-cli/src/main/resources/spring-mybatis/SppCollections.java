import java.util.Arrays;
import java.util.List;

final class SppCollections {
    private SppCollections() { }

    static <T> List<T> iterable(List<T> values) {
        return values == null ? List.of() : values;
    }

    static <T> List<T> iterable(T[] values) {
        return values == null ? List.of() : Arrays.asList(values);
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
