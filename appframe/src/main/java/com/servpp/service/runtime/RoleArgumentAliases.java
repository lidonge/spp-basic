package com.servpp.service.runtime;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Call-site views of role participants. A service called with a role where it expects the role's player
 * works on a projected copy; the transaction still tracks the role the caller passed. The alias lets
 * runtime checks (quantum endpoints) resolve the copy back to that participant.
 */
public final class RoleArgumentAliases {
    record Alias(Object participant, Map<String, String> fields) { }

    private static final ThreadLocal<Map<Object, Alias>> CURRENT = new ThreadLocal<>();
    private RoleArgumentAliases() { }

    /** The immediate caller's participant, when this argument is a call-site projection. */
    public static Object caller(Object view) {
        var aliases = CURRENT.get();
        Alias alias = aliases == null ? null : aliases.get(view);
        return alias == null ? null : alias.participant();
    }

    /** The participant a projected view was made from, or the object itself. */
    public static Object original(Object view) {
        var aliases = CURRENT.get();
        Object result = view;
        while (aliases != null && aliases.containsKey(result)) result = aliases.get(result).participant();
        return result;
    }

    /** Whether the view's field came from the given call-site field, through any nested projections. */
    public static boolean matches(Object view, String property, Object participant, String sourceProperty) {
        var aliases = CURRENT.get();
        while (true) {
            if (view == participant && property.equals(sourceProperty)) return true;
            Alias alias = aliases == null ? null : aliases.get(view);
            if (alias == null) return false;
            property = alias.fields().get(property);
            if (property == null) return false;
            view = alias.participant();
        }
    }

    static void run(Map<Object, Alias> views, Runnable action) {
        var previous = CURRENT.get();
        var merged = new IdentityHashMap<Object, Alias>();
        if (previous != null) merged.putAll(previous);
        merged.putAll(views);
        CURRENT.set(merged);
        try { action.run(); }
        finally { if (previous == null) CURRENT.remove(); else CURRENT.set(previous); }
    }
}
