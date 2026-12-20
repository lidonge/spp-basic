import java.util.List;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Shared ordinary row images with quantum facts reloaded on a hit. A table with quantum attributes is never served
 * by reference (P-7, A-213: quantum values never enter the cache): a hit is a private copy of the ordinary image that
 * the refresh fills with the current quantum values.
 */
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
        return image.cached() ? refresh.apply(ordinary.apply(image.row())) : image.row();
    }

    public static <T> List<T> readList(String table, List<Object> key, Supplier<List<T>> load,
                                       UnaryOperator<T> ordinary, UnaryOperator<List<T>> refresh) {
        var images = SppReadCache.readList(table, key,
                () -> load.get().stream().map(row -> new Image<>(row, false)).toList(),
                image -> new Image<>(ordinary.apply(image.row()), true));
        if (images.isEmpty() || !images.getFirst().cached()) return images.stream().map(Image::row).toList();
        return refresh.apply(images.stream().map(image -> ordinary.apply(image.row())).toList());
    }

    public static void written(String table) {
        SppReadCache.written(table);
    }

    public static void written(String table, List<Object> key) {
        SppReadCache.written(table, key);
    }
}
