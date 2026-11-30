package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;

import java.math.BigDecimal;
import java.util.List;
import org.junit.Test;

/** The reversal evidence keeps the caller's invocation bounds, or a service that fingerprints them refuses the reversal. */
public class QuantumBoundaryPayloadBoundsTest {
    @Test
    public void committedBoundaryPayloadRoundTripsInvocationBounds() {
        var context = TransactionContext.reversal("tx-1", "trace-1", List.of("ledger"), new InMemoryQuantumJournalStore());
        var boundary = context.getQuantumEntanglementBoundary();
        boundary.addRecord(new QuantumConservationRecord("g", "Position.balance", "A", new BigDecimal("120"),
                new BigDecimal("-120"), BigDecimal.ZERO, BigDecimal.ZERO, null));
        boundary.addRecord(new QuantumConservationRecord("g", "Position.balance", "B", BigDecimal.ZERO,
                new BigDecimal("120"), new BigDecimal("120")));
        boundary.markCommitted();

        String payload = QuantumBoundaryPayloadCodec.encode(context).orElseThrow();
        var decoded = QuantumBoundaryPayloadCodec.decode(payload, new InMemoryQuantumJournalStore()).boundary().getRecords();

        assertEquals(0, BigDecimal.ZERO.compareTo(decoded.get(0).getMinimum()));
        assertEquals(null, decoded.get(0).getMaximum());
        assertEquals(null, decoded.get(1).getMinimum());
    }
}
