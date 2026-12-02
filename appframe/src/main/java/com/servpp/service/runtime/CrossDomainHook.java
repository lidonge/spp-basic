package com.servpp.service.runtime;

/**
 * Test seam on the domain call boundary ({@link LocalDomainServices#invoke}). A S++ functional test installs a
 * handler that serves faked cross-domain calls and fails the test for an unfaked one. Not installed in production.
 */
public final class CrossDomainHook {
    /** Decides per qualified service name ("domain.service") whether it is served by the test. */
    public interface Handler {
        boolean intercepts(String qualifiedService);
        void call(String qualifiedService, Object[] participants, boolean query);
    }

    private static volatile Handler handler;
    private CrossDomainHook() { }

    public static void install(Handler value) { handler = value; }
    public static void clear() { handler = null; }
    static boolean intercepts(String qualifiedService) { var h = handler; return h != null && h.intercepts(qualifiedService); }
    static void call(String qualifiedService, Object[] participants, boolean query) { handler.call(qualifiedService, participants, query); }
}
