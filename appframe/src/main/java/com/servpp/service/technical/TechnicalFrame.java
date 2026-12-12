package com.servpp.service.technical;

import com.servpp.service.runtime.*;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Frame around one business service invocation. The generated service class owns one static final instance whose
 * hooks are the technical services APP bound to that service, constructed directly in the generated code; a service
 * with no binding has no frame at all.
 */
public final class TechnicalFrame {
    private static final Logger DIAGNOSTICS = Logger.getLogger("spp.technical.interceptors");
    private final TechnicalService[] before, after, failure;
    private final ThreadLocal<Boolean> active = new ThreadLocal<>();
    public TechnicalFrame(TechnicalService[] before, TechnicalService[] after, TechnicalService[] failure) {
        this.before = before; this.after = after; this.failure = failure;
    }
    /** Generated static initialiser: applies the APP configuration (placeholders resolved) to a directly built service. */
    public static <T extends TechnicalService> T configured(T service, java.util.Map<String,String> configuration) {
        var resolved = new java.util.LinkedHashMap<String,String>();
        configuration.forEach((name, value) -> resolved.put(name, PhysicalRuntimeCatalog.resolveConfigValue(value)));
        service.configure(java.util.Map.copyOf(resolved));
        return service;
    }
    private TechnicalService[] hooksFor(TechnicalInvocation.Phase phase) {
        return switch (phase) { case BEFORE -> before; case AFTER -> after; case FAILURE -> failure; };
    }
    public Object invoke(String name, GeneratedServiceKind kind, Object[] arguments, Supplier<Object> action) {
        if (Boolean.TRUE.equals(active.get())) return action.get();
        active.set(true);
        try (var evidence = com.servpp.service.transaction.ScenarioCommitEvidence.begin()) {
            return UpdateFieldPlans.invoke(() -> invokeFrame(name,kind,arguments,action,evidence));
        } finally { active.remove(); }
    }
    private Object invokeFrame(String name, GeneratedServiceKind kind, Object[] arguments, Supplier<Object> action,
                               com.servpp.service.transaction.ScenarioCommitEvidence.Scope evidence) {
        var header = InvocationContext.current();
        var call = new TechnicalCall(arguments,evidence);
        long start = System.nanoTime();
        try {
            try {
                call.phase(TechnicalInvocation.Phase.BEFORE);
                run(new TechnicalInvocation(name, TechnicalInvocation.Phase.BEFORE, kind, header, 0,
                        new BusinessChecks.Result(true, ""), null, call));
                Object result;
                if (call.completed()) {
                    if (kind == GeneratedServiceKind.ATOMIC_CHECK) BusinessChecks.restoreCheckResult(call.completedBusinessResult());
                    else BusinessChecks.restoreScenarioResult(call.completedBusinessResult());
                    result = call.returnedValue();
                } else result = action.get();
                call.returned(result);
                call.phase(TechnicalInvocation.Phase.AFTER);
                run(new TechnicalInvocation(name, TechnicalInvocation.Phase.AFTER, kind, header,
                        System.nanoTime() - start, kind == GeneratedServiceKind.ATOMIC_CHECK
                            ? BusinessChecks.currentCheckResult() : BusinessChecks.scenarioResult(), null, call));
                return result;
            } catch (RuntimeException | Error original) {
                call.phase(TechnicalInvocation.Phase.FAILURE);
                run(new TechnicalInvocation(name, TechnicalInvocation.Phase.FAILURE, kind, header,
                        System.nanoTime() - start, BusinessChecks.scenarioResult(), original, call));
                throw original;
            }
        } finally { call.phase(null); }
    }
    private void run(TechnicalInvocation event) {
        for (var service : hooksFor(event.phase())) {
            try { service.handle(event); }
            catch (RuntimeException | Error failure) {
                if (event.phase() == TechnicalInvocation.Phase.BEFORE) throw failure;
                if (event.phase() == TechnicalInvocation.Phase.AFTER && service.critical()) {
                    if (event.call().hasCommittedStage())
                        com.servpp.service.transaction.TransactionOutcomes.record(failure,
                                com.servpp.service.transaction.TransactionOutcomes.Outcome.UNKNOWN);
                    throw failure;
                }
                if (event.failure() != null) {
                    if (failure != event.failure()) event.failure().addSuppressed(failure);
                } else {
                    // Observer failure cannot turn already committed business into a new failed transaction.
                    try { DIAGNOSTICS.log(Level.WARNING, "Technical after hook failed for " + event.serviceName(), failure); }
                    catch (RuntimeException | Error ignored) { /* Diagnostics must not replace the business outcome. */ }
                }
            }
        }
    }
}
