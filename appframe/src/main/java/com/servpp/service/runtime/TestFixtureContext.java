package com.servpp.service.runtime;

/** Marks a native spptest fixture write, including replacement of an earlier given. */
public final class TestFixtureContext {
    private static final ThreadLocal<Boolean> ACTIVE = new ThreadLocal<>();
    private TestFixtureContext() { }
    public static boolean isActive() { return Boolean.TRUE.equals(ACTIVE.get()); }
    public static void execute(Runnable action) {
        Boolean previous = ACTIVE.get();
        ACTIVE.set(true);
        try { action.run(); }
        finally { if (previous == null) ACTIVE.remove(); else ACTIVE.set(previous); }
    }
}
