package com.servpp.service.technical;

import com.servpp.service.runtime.GeneratedServiceKind;
import java.util.List;
import java.util.function.Consumer;

/**
 * A before hook that may take ownership of a call. The generated continuation takes a
 * detached argument and returns only after its own transaction commits. It bypasses the
 * hook. Bind once per application instance, before accepting requests or starting replay.
 */
public interface ProceedingService extends TechnicalService, AutoCloseable {
    <T> void bind(String service, Class<T> type, Consumer<T> proceed);

    /** One ordered list per independent transaction. Older hooks still receive single calls. */
    default <T> void bindBatch(String service, Class<T> type, Consumer<List<T>> proceed) {
        bind(service, type, value -> proceed.accept(List.of(value)));
    }

    void awaitIdle();
    @Override void close();

    /** Generated hosts expose a completion barrier to functional test harnesses only. */
    interface Host {
        void awaitProceed();
    }

    /** Single before hook on targets without the native frame emitter. */
    default boolean intercept(String service, Object argument) {
        try (var frame = new TechnicalFrame(service, GeneratedServiceKind.ATOMIC_UPDATE,
                new Object[]{argument}, null, false)) {
            handle(frame.before(false));
            return frame.replayed();
        }
    }
}
