package com.servpp.service.runtime;

import java.util.function.Supplier;

/**
 * Technical-layer (APP Java) entry for repository hydration outside a scenario, for example maintenance code that
 * reads a participant through the repository.
 *
 * <p>S++ keeps P0-b: only a front-end dispatch of a scenario may reach atomic services. Hydrating a participant
 * through the repository invokes generated query services on the repository's behalf; inside a technical scope those
 * query invocations, and only those, are admitted without a scenario. Updates, checks and calculations, and any direct
 * call of an atomic service, are still refused. The scope is per thread and does not extend to other threads.
 */
public final class TechnicalHydration {
    private static final ThreadLocal<Integer> DEPTH = new ThreadLocal<>();
    private TechnicalHydration() { }

    static boolean isOpen() { return DEPTH.get() != null; }

    public static <T> T run(Supplier<T> action) {
        Integer previous = DEPTH.get();
        DEPTH.set(previous == null ? 1 : previous + 1);
        try { return action.get(); }
        finally { if (previous == null) DEPTH.remove(); else DEPTH.set(previous); }
    }

    public static void run(Runnable action) { run(() -> { action.run(); return null; }); }
}
