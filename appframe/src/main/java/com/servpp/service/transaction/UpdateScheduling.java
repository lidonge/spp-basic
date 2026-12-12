package com.servpp.service.transaction;

import java.util.*;

/**
 * Automatic update scheduling. The official {@link OfficialUpdateScheduling} is the default;
 * a single {@link UpdateSchedulingProvider} registered through {@link ServiceLoader} replaces it.
 */
public final class UpdateScheduling {
    private static final UpdateSchedulingProvider PROVIDER = load();
    private UpdateScheduling() { }
    private static UpdateSchedulingProvider load() {
        var providers = ServiceLoader.load(UpdateSchedulingProvider.class).iterator();
        if (!providers.hasNext()) return new OfficialUpdateScheduling();
        var selected = providers.next();
        if (providers.hasNext()) throw new IllegalStateException("UPDATE_SCHEDULING_PROVIDER_AMBIGUOUS");
        return selected;
    }
    /** The provider in effect for this assembly. */
    public static UpdateSchedulingProvider provider() { return PROVIDER; }
    public static void executePrepared(List<UpdateSchedulingProvider.Work> work) {
        PROVIDER.executePrepared(List.copyOf(work));
    }
}
