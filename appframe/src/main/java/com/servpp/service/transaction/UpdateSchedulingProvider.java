package com.servpp.service.transaction;

import java.util.List;

/**
 * Replaceable automatic update scheduler; {@link OfficialUpdateScheduling} is the default. The order of updates
 * (quantum first within a segment of ready updates) is fixed by the generator; the provider only runs prepared batches.
 * Register at most one implementation per assembly. Each supplied operation already carries the owner's transaction context.
 */
public interface UpdateSchedulingProvider {
    /**
     * One prepared update. {@code rows} names the stored rows it writes ("type#identity"; "*" = unknown, conflicts with
     * everything). Operations whose arguments are distinct objects but write the same stored row (delete then re-insert
     * of a copied participant) must never run concurrently.
     */
    record Work(Object[] arguments, Runnable prepare, java.util.function.Supplier<Runnable> action, java.util.Set<String> rows) {
        public Work { arguments = arguments == null ? new Object[0] : arguments.clone(); rows = rows == null ? java.util.Set.of() : java.util.Set.copyOf(rows); }
        public Work(Object[] arguments, Runnable prepare, java.util.function.Supplier<Runnable> action) { this(arguments, prepare, action, java.util.Set.of()); }
    }
    /** Prepare on the owner thread before binding actions; join every started operation even after failure. */
    void executePrepared(List<Work> work);
}
