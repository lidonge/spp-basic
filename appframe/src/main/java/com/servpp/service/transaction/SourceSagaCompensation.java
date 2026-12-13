package com.servpp.service.transaction;

import com.servpp.service.Service;
import com.servpp.service.repository.RepositoryWriteRuleProvider;
import java.util.List;

/**
 * Recovery contract of a committed stage. Community generates no APP compensation rules (NGR S6: they are a
 * generation-time diagnostic): a committed SAGA stage is compensated technically from the row images its generated
 * writes recorded ({@link com.servpp.service.ngr.SagaStageImages}, A-453); a call it cannot restore (not irreversible,
 * writes not generated) and a committed local stage of another mode report COMMITTED_STAGE_COMPENSATION_REQUIRED;
 * quantum stages are reversed by reverse transfers.
 */
public final class SourceSagaCompensation {
    public record Call(String service, Object[] arguments) {
        public Call {
            arguments = arguments == null ? new Object[0] : arguments.clone();
        }
    }
    private SourceSagaCompensation() { }

    public static boolean isIrreversible(Service service) {
        return service instanceof com.servpp.service.runtime.ScopeMetadataProvider scope && scope.isIrreversibleExternal();
    }

    public static void compensate(boolean atomicLocal, List<Call> calls) {
        if (!calls.isEmpty())
            throw new IllegalStateException("COMMITTED_STAGE_COMPENSATION_REQUIRED: " + calls.get(0).service());
    }
}
