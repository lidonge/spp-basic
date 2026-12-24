package com.servpp.service.runtime;

import com.servpp.service.Service;
import com.servpp.service.Scenario;
import java.util.function.Supplier;

/** One front-end dispatch authorizes one generated scenario on this call stack. */
public final class GeneratedServiceEntry {
    private static final ThreadLocal<Service> ENTRY = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> ACTIVE = new ThreadLocal<>();

    private GeneratedServiceEntry() { }

    public static boolean hasHostedPushBinding(Service service) {
        return service instanceof com.servpp.service.transaction.HostedPushBinding.GeneratedService hosted
                && hosted.hasHostedPushBinding();
    }

    /**
     * The service itself: nothing wraps a generated service any more (NGR). Kept only for spp-distributed's
     * DomainServiceProtocol until its next pin; Basic code does not call it.
     */
    @Deprecated(forRemoval = true)
    public static Service originalService(Service service) { return service; }

    static <T> T dispatch(Service service, Supplier<T> action) {
        if (ACTIVE.get() != null || ENTRY.get() != null)
            throw new IllegalStateException("P0-b: a service cannot start another scenario. Invoke it from the front end.");
        Service entry = service;
        if (!(entry instanceof Scenario) && !(entry instanceof GeneratedServiceKindProvider kind
                && kind.getGeneratedServiceKind() == GeneratedServiceKind.SCENARIO))
            throw new IllegalStateException("P0-b: front-end entries must be scenarios. Call the atomic service from its scenario.");
        ENTRY.set(entry);
        // Only a container with scheduling services opens a Scope (decided when they were registered).
        try (var schedules = com.servpp.service.server.DefaultServiceContainer.hasSchedulingServices()
                ? ScheduledServices.Invocation.entry() : null) { return inService(action); }
        finally { ENTRY.remove(); }
    }

    /** Execute the selected application's scenario with the request as its current object. */
    public static Object executeLocal(Service service, Object request) {
        if (service instanceof com.servpp.service.ngr.RoleAttaching roles) roles.sppAttachRoles(request);
        return dispatch(service, () -> com.servpp.service.repository.CurrentObjectContext.withObjects(
                new Object[] { request }, () -> service.execute(request)));
    }

    public static Object executeHttp(String name, Object... arguments) {
        Service service = com.servpp.service.server.DefaultServiceContainer.getInstance().getService(name);
        return dispatch(service, () -> service.execute(arguments));
    }

    public static void enterScenario(Service scenario) {
        if (ENTRY.get() != scenario)
            throw new IllegalStateException("P0-b: invoke the scenario through the front-end entry.");
        ENTRY.remove();
    }

    public static void requireAtomicCaller() {
        if (ACTIVE.get() == null || ENTRY.get() != null)
            throw new IllegalStateException("P0-b: call the atomic service from its scenario.");
    }

    /** Enter a generated, detached persistence body on a worker, without carrying caller state. */
    public static void proceed(Service service, Object argument, java.util.function.Consumer<com.servpp.service.ngr.LocalTx> body) {
        inService(() -> {
            com.servpp.service.repository.RepositoryParticipantSnapshots.execute(() ->
                    com.servpp.service.ngr.LocalBlocks.localPlan(new Object[]{argument}, () -> {
                        try (var tx = com.servpp.service.ngr.LocalTx.forService(service)) {
                            body.accept(tx);
                            tx.commit();
                        } catch (java.sql.SQLException error) {
                            throw new IllegalStateException("PERSISTENCE_TRANSACTION_FAILED", error);
                        }
                    }));
            return null;
        });
    }

    /** S++ tests: run an atomic service directly, as its scenario would (white-box unit test of one atomic service). */
    public static <T> T inTestScenario(Supplier<T> action) { return inService(action); }

    /** Closeable marker with no checked exception, for try-with-resources. */
    interface Scope extends AutoCloseable { @Override void close(); }

    /**
     * The repository invoking a generated query service to hydrate participants. Inside a scenario the call is
     * already authorized. Outside one it is authorized only when the technical layer opened a
     * {@link TechnicalHydration} scope and only for query (hydration) invocations; atomic updates, checks and
     * calculations, and direct calls of any atomic service, still require their scenario (P0-b).
     */
    static Scope hydration(boolean query) {
        if (!query || ACTIVE.get() != null || ENTRY.get() != null || !TechnicalHydration.isOpen()) return () -> { };
        ACTIVE.set(true);
        return ACTIVE::remove;
    }

    static <T> T inService(Supplier<T> action) {
        Boolean previous = ACTIVE.get();
        ACTIVE.set(true);
        try { return action.get(); }
        finally { if (previous == null) ACTIVE.remove(); else ACTIVE.set(previous); }
    }

    static Runnable bind(Runnable task) {
        return ACTIVE.get() == null ? task : () -> inService(() -> { task.run(); return null; });
    }
}
