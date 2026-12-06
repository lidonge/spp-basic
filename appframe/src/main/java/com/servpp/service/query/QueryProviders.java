package com.servpp.service.query;

import java.util.Map;
import java.util.ServiceLoader;
import java.util.concurrent.ConcurrentHashMap;

/** Registry of query providers by name: explicit registrations first, then {@link ServiceLoader}. */
public final class QueryProviders {
    private static final Map<String, QueryProvider> REGISTERED = new ConcurrentHashMap<>();
    private static volatile Map<String, QueryProvider> discovered;

    private QueryProviders() { }

    public static void register(QueryProvider provider) {
        REGISTERED.put(provider.name(), provider);
    }

    public static QueryProvider require(String name) {
        QueryProvider provider = REGISTERED.get(name);
        if (provider == null) provider = discover().get(name);
        if (provider == null) throw new IllegalStateException("QUERY_PROVIDER_UNKNOWN: " + name);
        return provider;
    }

    private static Map<String, QueryProvider> discover() {
        var found = discovered;
        if (found == null) {
            synchronized (QueryProviders.class) {
                if (discovered == null) {
                    var map = new ConcurrentHashMap<String, QueryProvider>();
                    var loader = Thread.currentThread().getContextClassLoader();
                    for (var provider : ServiceLoader.load(QueryProvider.class, loader != null ? loader : QueryProviders.class.getClassLoader()))
                        map.putIfAbsent(provider.name(), provider);
                    for (var provider : ServiceLoader.load(QueryProvider.class, QueryProviders.class.getClassLoader()))
                        map.putIfAbsent(provider.name(), provider);
                    discovered = map;
                }
                found = discovered;
            }
        }
        return found;
    }
}
