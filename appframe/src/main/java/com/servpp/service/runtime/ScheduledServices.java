package com.servpp.service.runtime;

import com.servpp.service.AtomicService;
import com.servpp.service.QuantumService;
import com.servpp.service.Service;
import com.servpp.service.scenario.IExecutor;
import com.servpp.service.server.DefaultServiceContainer;
import com.servpp.service.transaction.DefaultTransactionManager;
import com.servpp.service.transaction.SourceTransactionBoundary;
import com.servpp.service.transaction.TransactionPropagation;
import java.util.List;
import java.util.function.Consumer;

/** Executes APP after-schedules on the runtime that owns the trigger. */
public interface ScheduledServices {
    void runScheduledServices(DefaultTransactionManager manager, Object[] arguments);

    static void managedCall(Service service, Runnable call) {
        if (!(service instanceof ScheduledServices)) {
            call.run();
            return;
        }
        Service previous = Invocation.MANAGED.get();
        Invocation.MANAGED.set(GeneratedServiceEntry.originalService(service));
        try { call.run(); }
        finally { if (previous == null) Invocation.MANAGED.remove(); else Invocation.MANAGED.set(previous); }
    }

    static void afterDirect(AtomicService completed, Object[] arguments) {
        // A managed trigger runs the schedule after its transaction participant has booked the service.
        if (completed != Invocation.MANAGED.get() && completed instanceof ScheduledServices schedules)
            schedules.runScheduledServices(DefaultTransactionManager.getInstance(), arguments);
    }

    static <T extends AtomicService> void invoke(DefaultTransactionManager manager, String domain, String name, Class<T> handler,
                                                  Object[] arguments, Consumer<T> call) {
        var target = DefaultServiceContainer.getInstance().getService(domain, name);
        if (!handler.isInstance(target) || target instanceof RemoteGeneratedService)
            throw new IllegalStateException("SCHEDULE_REQUIRES_LOCAL_SERVICE: " + domain + "." + name);
        T service = handler.cast(target);
        Runnable scheduled = () -> manager.execute(List.of(new IExecutor() {
            @Override public AtomicService getService() { return service; }
            @Override public Object[] getArguments() { return arguments; }
            @Override public boolean isQuantumUpdate() { return service instanceof QuantumService; }
            @Override public void execute() { call.accept(service); }
        }));
        if (!manager.isExecutingTransaction() && service instanceof QuantumService)
            SourceTransactionBoundary.execute(TransactionPropagation.REQUIRED, service.getTransactionMode(), scheduled);
        else scheduled.run();
    }

    final class Invocation {
        private static final ThreadLocal<Service> MANAGED = new ThreadLocal<>();
        private Invocation() { }
    }
}
