package com.servpp.service.technical;

import com.servpp.service.runtime.*;
import com.servpp.service.repository.InsertRaceRetry;
import com.servpp.service.technical.TechnicalInvocation.Phase;
import com.servpp.service.technical.TechnicalService.Capability;
import com.servpp.service.transaction.ScenarioCommitEvidence;
import com.servpp.service.transaction.TransactionOutcomes;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Event state for one invocation. Only generated code knows the services, order and business body. */
public final class TechnicalFrame implements AutoCloseable {
    private static final Logger DIAGNOSTICS = Logger.getLogger("spp.technical.interceptors");
    private final String name;
    private final GeneratedServiceKind kind;
    private final InvocationContext.Header header = InvocationContext.current();
    private final long start = System.nanoTime();
    private final TechnicalCall call;
    private InsertRaceRetry.Read retryRead;

    public TechnicalFrame(String name, GeneratedServiceKind kind, Object[] arguments,
                          ScenarioCommitEvidence.Scope evidence, boolean quantum) {
        this.name = name;
        this.kind = kind;
        if (kind == GeneratedServiceKind.SCENARIO) BusinessChecks.restoreScenarioResult(null);
        call = new TechnicalCall(arguments, evidence, quantum);
    }

    public static <T extends TechnicalService> T configured(T service, java.util.Map<String,String> configuration) {
        service.configure(java.util.Map.copyOf(configuration));
        return service;
    }

    /** Called in the generated static initializer, once per binding. */
    public static boolean validate(TechnicalService hook, boolean quantum, boolean queryBefore, boolean hasSelector) {
        var capabilities = hook.capabilities();
        if (quantum && (!capabilities.contains(Capability.QUANTUM_OBSERVER) || hook.critical()))
            throw new IllegalStateException("QUANTUM_OBSERVER_REQUIRED");
        boolean selector = capabilities.contains(Capability.SELECT_READ_SOURCE);
        if (selector && !queryBefore) throw new IllegalStateException("QUERY_BEFORE_REQUIRED");
        if (selector && hasSelector) throw new IllegalStateException("QUERY_SELECTOR_CONFLICT");
        return selector;
    }

    public TechnicalInvocation before(boolean selector) {
        call.phase(Phase.BEFORE);
        call.selecting(selector);
        return new TechnicalInvocation(name, Phase.BEFORE, kind, header, 0, new BusinessChecks.Result(true, ""), null, call);
    }

    public boolean replayed() { return call.replayed(); }
    public Object replay() {
        if (kind == GeneratedServiceKind.ATOMIC_CHECK) BusinessChecks.restoreCheckResult(call.completedBusinessResult());
        else BusinessChecks.restoreScenarioResult(call.completedBusinessResult());
        return call.returnedValue();
    }
    public ReadSource enterBody() {
        call.phase(null);
        if (kind == GeneratedServiceKind.ATOMIC_QUERY) retryRead = InsertRaceRetry.beginRead();
        return call.source();
    }
    public boolean reportAfter() {
        if (kind != GeneratedServiceKind.ATOMIC_QUERY || !InsertRaceRetry.active()) return true;
        if (retryRead == null) return false;
        boolean matched = retryRead.matched();
        closeRetryRead();
        return matched;
    }

    private void closeRetryRead() {
        if (retryRead != null) {
            retryRead.close();
            retryRead = null;
        }
    }
    public TechnicalInvocation after(Object result) {
        call.returned(result);
        call.phase(Phase.AFTER);
        return new TechnicalInvocation(name, Phase.AFTER, kind, header, System.nanoTime() - start,
                kind == GeneratedServiceKind.ATOMIC_CHECK ? BusinessChecks.currentCheckResult() : BusinessChecks.scenarioResult(), null, call);
    }
    public TechnicalInvocation failure(Throwable original) {
        closeRetryRead();
        call.phase(Phase.FAILURE);
        return new TechnicalInvocation(name, Phase.FAILURE, kind, header, System.nanoTime() - start,
                BusinessChecks.scenarioResult(), original, call);
    }
    public void afterFailed(boolean critical, Throwable failure) {
        if (critical) {
            if (call.hasCommittedStage()) TransactionOutcomes.record(failure, TransactionOutcomes.Outcome.UNKNOWN);
            if (failure instanceof Error error) throw error;
            throw (RuntimeException) failure;
        }
        try { DIAGNOSTICS.log(Level.WARNING, "Technical after hook failed for " + name, failure); }
        catch (RuntimeException | Error ignored) { /* Diagnostics must not replace the business outcome. */ }
    }
    @Override public void close() {
        closeRetryRead();
        call.phase(null);
    }
}
