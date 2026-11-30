package com.servpp.service.transaction.dtm;

import static org.junit.Assert.*;

import com.servpp.service.transaction.distributed.TransactionEngineProvider;
import com.servpp.service.transaction.distributed.TransactionEngines;
import java.util.Map;
import org.junit.Test;

/** DTM is selected through the one engine registry (PHY {@code coordinator dtm}). */
public class DtmTransactionEngineTest {
    @Test public void registryFindsDtmWithSagaAndRemoteBranches() {
        var engine = TransactionEngines.find("dtm").orElseThrow();
        assertEquals(java.util.Set.of(TransactionEngineProvider.Capability.SAGA), engine.capabilities());
        assertTrue(engine.supportsRemoteBranches());
        assertThrows(UnsupportedOperationException.class, () -> engine.beginAt("k", 1000));
    }

    @Test public void theEngineBuildsItsSagaCoordinatorFromBackendConfig() throws Exception {
        var coordinator = TransactionEngines.find("dtm").orElseThrow()
                .sagaCoordinator(Map.of("dtmServer", "http://127.0.0.1:1")).orElseThrow();
        assertTrue(coordinator instanceof DtmSagaTransactionGroupCoordinator);
        assertFalse(coordinator.requiresBusinessKey());
        ((AutoCloseable) coordinator).close();
    }
}
