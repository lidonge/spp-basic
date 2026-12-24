package com.servpp.service.runtime;

import com.servpp.service.AtomicService;
import com.servpp.service.QuantumService;
import com.servpp.service.Service;
import com.servpp.service.server.DefaultServiceContainer;
import com.servpp.service.transaction.SourceTransactionBoundary;
import com.servpp.service.transaction.TransactionPropagation;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** Executes APP after-schedules on the runtime that owns the trigger. */
public interface ScheduledServices {
    void runScheduledServices(Object[] arguments);

    /** Scope for the APP's local group values and the results of scheduled runs. */
    static Scope open() {
        return new Scope();
    }

    public static Runnable bindWorker(Runnable action) {
        var scope = Invocation.SCOPE.get();
        if (scope == null) return action;
        return () -> {
            var previous = Invocation.SCOPE.get();
            Invocation.SCOPE.set(scope);
            try { action.run(); }
            finally {
                if (previous == null) Invocation.SCOPE.remove();
                else Invocation.SCOPE.set(previous);
            }
        };
    }

    static <T> T resident(String domain, String group, Class<T> type, Object key) {
        var scope = Invocation.SCOPE.get();
        var address = new Scope.Address(domain, group, type, key);
        for (; scope != null; scope = scope.previous) {
            Object value = scope.residents.get(address);
            if (value != null) return type.cast(value);
        }
        throw new IllegalStateException("SCHEDULE_GROUP_VALUE_MISSING: " + domain + "." + group + "." + type.getSimpleName());
    }

    static void publish(String domain, String name, Object result) {
        var scope = Invocation.SCOPE.get();
        if (scope != null) scope.results.put(new Scope.Result(domain, name), result);
    }

    final class Scope implements AutoCloseable {
        private record Address(String domain, String group, Class<?> type, Object key) { }
        private record Result(String domain, String name) { }

        private final Scope previous = Invocation.SCOPE.get();
        private final Map<Address, Object> residents = new ConcurrentHashMap<>();
        private final Map<Result, Object> results = new ConcurrentHashMap<>();

        private Scope() { Invocation.SCOPE.set(this); }

        public <T> void bind(String domain, String group, Class<T> type, Object key, T value) {
            if (key == null) throw new IllegalArgumentException("SCHEDULE_GROUP_KEY_MISSING: " + domain + "." + group + "." + type.getSimpleName());
            residents.put(new Address(domain, group, type, key), java.util.Objects.requireNonNull(value));
        }

        public <T> T result(String domain, String name, Class<T> type) {
            return type.cast(results.get(new Result(domain, name)));
        }

        @Override public void close() {
            if (Invocation.SCOPE.get() != this) throw new IllegalStateException("SCHEDULE_SCOPE_ORDER");
            if (previous == null) Invocation.SCOPE.remove();
            else Invocation.SCOPE.set(previous);
        }
    }

    static void managedCall(Service service, Runnable call) {
        if (!(service instanceof ScheduledServices)) {
            call.run();
            return;
        }
        Service previous = Invocation.MANAGED.get();
        Invocation.MANAGED.set(service);
        try { call.run(); }
        finally { if (previous == null) Invocation.MANAGED.remove(); else Invocation.MANAGED.set(previous); }
    }

    static void afterDirect(AtomicService completed, Object[] arguments) {
        // A managed trigger runs the schedule after its transaction participant has booked the service.
        if (completed != Invocation.MANAGED.get() && completed instanceof ScheduledServices schedules)
            schedules.runScheduledServices(arguments);
    }

    static <T extends AtomicService> void invoke(String domain, String name, Class<T> handler,
                                                  Object[] arguments, Consumer<T> call) {
        var target = DefaultServiceContainer.getInstance().getService(domain, name);
        if (!handler.isInstance(target))
            throw new IllegalStateException("SCHEDULE_REQUIRES_LOCAL_SERVICE: " + domain + "." + name);
        T service = handler.cast(target);
        // The target runs on a LocalTx (joining the open declared transaction / quantum frame), arguments restored on failure.
        Runnable scheduled = () -> com.servpp.service.ngr.LocalBlocks.single(service, arguments,
                com.servpp.service.transaction.QuantumInvocationBounds.current(), service instanceof QuantumService, () -> call.accept(service));
        if (com.servpp.service.ngr.LocalBlocks.activeQuantumContext() == null && service instanceof QuantumService)
            SourceTransactionBoundary.execute(TransactionPropagation.REQUIRED, service.getTransactionMode(), scheduled);
        else scheduled.run();
    }

    final class Invocation {
        private static final ThreadLocal<Scope> SCOPE = new ThreadLocal<>();
        private static final ThreadLocal<Service> MANAGED = new ThreadLocal<>();
        private Invocation() { }
        /** The current Scope's result for a package test; null when the thread has no Scope. */
        static <T> T result(String domain, String name, Class<T> type) {
            var scope = SCOPE.get();
            return scope == null ? null : scope.result(domain, name, type);
        }
    }
}
