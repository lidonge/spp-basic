import java.util.List;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/** Shared ordinary row images with quantum facts reloaded on a hit. */
public final class SppQuantumReadCache {
    private record Image<T>(T row, boolean cached) { }

    private SppQuantumReadCache() { }

    public static <T> T read(String table, List<Object> key, Supplier<T> load,
                             UnaryOperator<T> ordinary, UnaryOperator<T> refresh) {
        var image = SppReadCache.read(table, key, () -> {
            T row = load.get();
            return row == null ? null : new Image<>(row, false);
        }, imageToCopy -> new Image<>(ordinary.apply(imageToCopy.row()), true));
        if (image == null) return null;
        return image.cached() ? refresh.apply(image.row()) : image.row();
    }

    public static <T> List<T> readList(String table, List<Object> key, Supplier<List<T>> load,
                                       UnaryOperator<T> ordinary, UnaryOperator<List<T>> refresh) {
        var images = SppReadCache.readList(table, key,
                () -> load.get().stream().map(row -> new Image<>(row, false)).toList(),
                image -> new Image<>(ordinary.apply(image.row()), true));
        var rows = images.stream().map(Image::row).toList();
        return !images.isEmpty() && images.getFirst().cached() ? refresh.apply(rows) : rows;
    }

    public static void written(String table) {
        SppReadCache.written(table);
    }
}
