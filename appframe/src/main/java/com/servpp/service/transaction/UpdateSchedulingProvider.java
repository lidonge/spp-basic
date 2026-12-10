package com.servpp.service.transaction;

import com.servpp.service.scenario.IExecutor;
import java.util.List;

/**
 * Replaceable automatic update scheduler; {@link OfficialUpdateScheduling} is the default.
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
    /** A ready segment contains no calculation, query or independent-boundary barrier. */
    List<IExecutor> prioritizeReady(List<IExecutor> ready);
    /** Prepare on the owner thread before binding actions; join every started operation even after failure. */
    void executePrepared(List<Work> work);
}
