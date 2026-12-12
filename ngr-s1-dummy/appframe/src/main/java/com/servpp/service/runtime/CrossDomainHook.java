package com.servpp.service.runtime;

/**
 * Test seam on the domain call boundary ({@link LocalDomainServices#invoke}). A S++ functional test installs a
 * handler that serves faked cross-domain calls and fails the test for an unfaked one. Not installed in production.
 */
public final class CrossDomainHook {
    /** Decides per qualified service name ("domain.service") whether it is served by the test. */
    public interface Handler {
        boolean intercepts(String qualifiedService);
        void call(String qualifiedService, Object[] participants, boolean query,
                  java.lang.reflect.Type[] parameterTypes, java.util.List<String> parameterNames);
    }

    private static volatile Handler handler;
    private CrossDomainHook() { }

    public static void install(Handler value) { handler = value; }
    public static void clear() { handler = null; }
    /** True when an installed test handler serves {@code qualifiedService} (the generated direct path then steps aside). */
    public static boolean intercepts(String qualifiedService) { return handlerFor(qualifiedService) != null; }
    static Handler handlerFor(String qualifiedService) {
        var current = handler;
        return current != null && current.intercepts(qualifiedService) ? current : null;
    }
}
