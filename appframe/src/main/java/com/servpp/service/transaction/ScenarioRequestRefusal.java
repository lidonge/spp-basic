package com.servpp.service.transaction;

import java.util.Collections;
import java.util.IdentityHashMap;

/**
 * Refuses the whole request (a scenario loop over more elements than its bound). Unlike a business rejection it is not
 * a transaction failure: no failure handler, serial block, guard or nested boundary takes it over; the enclosing
 * transactions roll back and the scenario answers with its code.
 */
public final class ScenarioRequestRefusal extends BusinessTransactionRejection {
    public ScenarioRequestRefusal(String code) { super(code); }

    /** The refusal behind a failure (itself or a cause), or null. */
    public static ScenarioRequestRefusal of(Throwable failure) {
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        for (var current = failure; current != null && seen.add(current); current = current.getCause())
            if (current instanceof ScenarioRequestRefusal refusal) return refusal;
        return null;
    }
}
