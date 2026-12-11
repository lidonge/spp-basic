package spp.lib;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A parsed APP binding {@code cls;key=value;key=value}: the implementation class and its opaque parameters.
 * Classes need a public no-argument constructor and receive the parameters through {@link SppCollection#configure}.
 */
public final class CollectionBinding {
    private static final ConcurrentHashMap<String, CollectionBinding> CACHE = new ConcurrentHashMap<>();
    private final String descriptor;
    private final Class<?> type;
    private final Map<String, String> params;

    private CollectionBinding(String descriptor) {
        this.descriptor = descriptor;
        String[] parts = descriptor.split(";");
        params = new LinkedHashMap<>();
        for (int i = 1; i < parts.length; i++) {
            int eq = parts[i].indexOf('=');
            params.put(parts[i].substring(0, eq), parts[i].substring(eq + 1));
        }
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        try {
            type = Class.forName(parts[0], true, loader != null ? loader : CollectionBinding.class.getClassLoader());
        } catch (ClassNotFoundException missing) {
            throw new IllegalStateException("COLLECTION_IMPLEMENTATION_NOT_FOUND: " + parts[0], missing);
        }
        if (!SppCollection.class.isAssignableFrom(type))
            throw new IllegalStateException("COLLECTION_IMPLEMENTATION_INVALID: " + parts[0] + " does not implement spp.lib.SppCollection");
    }

    public static CollectionBinding of(String descriptor) { return CACHE.computeIfAbsent(descriptor, CollectionBinding::new); }

    @SuppressWarnings("unchecked")
    public <E> SppCollection<E> create() {
        try {
            var collection = (SppCollection<E>) type.getDeclaredConstructor().newInstance();
            collection.configure(params);
            return collection;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("COLLECTION_IMPLEMENTATION_INVALID: " + descriptor, failure);
        }
    }
}
