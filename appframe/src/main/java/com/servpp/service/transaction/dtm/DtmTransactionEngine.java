package com.servpp.service.transaction.dtm;

import com.servpp.service.transaction.SagaTransactionGroupCoordinator;
import com.servpp.service.transaction.distributed.TransactionEngineProvider;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** DTM as a transaction engine: SAGA only (AT stays with the Seata adapter); selected in PHY by {@code coordinator dtm}. */
public final class DtmTransactionEngine implements TransactionEngineProvider {
    @Override public String name() { return "dtm"; }
    @Override public Set<Capability> capabilities() { return Set.of(Capability.SAGA); }
    @Override public boolean supportsRemoteBranches() { return true; }
    @Override public Optional<SagaTransactionGroupCoordinator> sagaCoordinator(Map<String, String> config) {
        return Optional.of(new DtmSagaTransactionGroupCoordinator(config));
    }
    @Override public GlobalTransaction beginAt(String businessKey, long timeoutMillis) {
        throw new UnsupportedOperationException("DTM_ENGINE_HAS_NO_AT");
    }
}
