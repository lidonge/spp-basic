package com.servpp.service.test;

import static org.junit.Assert.*;

import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.transaction.*;
import java.util.List;
import java.util.UUID;
import org.junit.Test;

/** In central (quantum service) mode the local journal is empty: a conservation check on it would pass silently. */
public class CentralEvidenceTest {
    /** A quantum-service adapter: settles outside this process and exposes no test evidence. */
    private static class CentralAdapter implements QuantumAccessAdapter {
        @Override public void commit(TransactionContext context, QuantumEntanglementBoundary boundary) { }
    }

    private static final class EvidenceAdapter extends CentralAdapter implements QuantumTestEvidence {
        @Override public void observeTest() { }
        @Override public List<QuantumJournalEntry> findAll() { return List.of(); }
        @Override public List<QuantumAttributeValue> findCurrentValues() { return List.of(); }
    }

    private static JdbcQuantumJournalStore localStore() {
        return new JdbcQuantumJournalStore(new DriverManagerJdbcDataSource("org.h2.Driver",
                "jdbc:h2:mem:central_evidence_" + UUID.randomUUID().toString().replace('-', '_') + ";DB_CLOSE_DELAY=-1", null, null));
    }

    @Test public void centralModeHasNoLocalEvidenceAndSaysSo() {
        var store = localStore();
        var failure = assertThrows(IllegalStateException.class, () -> SppTestApp.evidenceFor(new CentralAdapter(), () -> store));
        assertTrue(failure.getMessage(), failure.getMessage().startsWith("QUANTUM_TEST_EVIDENCE_UNAVAILABLE"));
    }

    @Test public void localJournalAdapterUsesTheLocalJournal() {
        var store = localStore();
        assertSame(store, SppTestApp.evidenceFor(SettlementQuantumAccessAdapter.journal(store), () -> store));
    }

    @Test public void adapterThatExposesEvidenceIsUsedInCentralMode() {
        var adapter = new EvidenceAdapter();
        assertSame(adapter, SppTestApp.evidenceFor(adapter, () -> localStore()));
    }
}
