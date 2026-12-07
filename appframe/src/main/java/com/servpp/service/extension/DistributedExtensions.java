package com.servpp.service.extension;

import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;

/**
 * Locates the optional closed extension modules (spp-distributed and the high-performance central store) through
 * {@link ServiceLoader}. Open Basic runs the single-process LOCAL deployment; multi-process deployment, distributed
 * transaction coordinators and the remote QService client are supplied by spp-distributed. When an APP/PHY feature
 * needs such a module and it is not on the classpath, the runtime fails with {@link #required(String)}.
 */
public final class DistributedExtensions {
    /** The closed module that implements multi-process and distributed deployment. */
    public static final String MODULE = "spp-distributed";

    private DistributedExtensions() { }

    /** All providers of {@code type} visible to the context class loader (falling back to this class's loader). */
    public static <T> List<T> load(Class<T> type) {
        List<T> providers = new ArrayList<>();
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) loader = DistributedExtensions.class.getClassLoader();
        for (T provider : ServiceLoader.load(type, loader)) providers.add(provider);
        if (providers.isEmpty() && loader != DistributedExtensions.class.getClassLoader())
            for (T provider : ServiceLoader.load(type, DistributedExtensions.class.getClassLoader())) providers.add(provider);
        return providers;
    }

    /** The clear failure for a deployment feature that needs spp-distributed on the classpath. */
    public static UnsupportedOperationException required(String feature) {
        return new UnsupportedOperationException(feature + " requires " + MODULE
                + " on the classpath (open Basic supports the single-process LOCAL deployment only).");
    }
}
