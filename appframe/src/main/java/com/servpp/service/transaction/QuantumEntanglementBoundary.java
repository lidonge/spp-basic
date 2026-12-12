package com.servpp.service.transaction;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class QuantumEntanglementBoundary {
    private final String serviceId;
    private final List<String> resourceIds;
    private final List<QuantumConservationRecord> records = new ArrayList<>();
    private final List<String[]> openings = new ArrayList<>();
    private Status status = Status.OPEN;
    private com.servpp.service.quantum.settlement.SettlementResponse.Outcome quantumServiceOutcome;

    public QuantumEntanglementBoundary(String serviceId, List<String> resourceIds) {
        this.serviceId = serviceId;
        this.resourceIds = new ArrayList<>(resourceIds);
    }

    public String getServiceId() {
        return serviceId;
    }

    public List<String> getResourceIds() {
        return List.copyOf(resourceIds);
    }

    void enlistResource(String resourceId) {
        resourceIds.add(resourceId);
    }

    /**
     * A position whose owner the scenario created: a service-side store has no row for it yet, so it is opened
     * (provisioned at zero) before the first settlement that moves it.
     */
    public void addOpening(String attributeId, String objectId) {
        for (String[] opening : openings) if (opening[0].equals(attributeId) && opening[1].equals(objectId)) return;
        openings.add(new String[] {attributeId, objectId});
    }

    public List<String[]> getOpenings() {
        return List.copyOf(openings);
    }

    public void addRecord(QuantumConservationRecord record) {
        records.add(record);
        if (NGRID) System.out.println("NGRID " + record.getGroupId() + " " + record.getAttributeId() + "[" + record.getObjectId() + "] "
                + record.getBeforeValue() + " " + record.getDeltaValue() + " " + record.getAfterValue());
    }
    private static final boolean NGRID = System.getenv("SPP_NGR_IDLOG") != null; // NGR S1 dev only, removed before merge

    private final List<AmountTransferSpec> amountTransfers = new ArrayList<>();

    /** A transfer whose amount the settlement store evaluates itself (SERVER_SIDE_AMOUNT). */
    public void addAmountTransfer(AmountTransferSpec transfer) {
        amountTransfers.add(transfer);
    }

    public List<AmountTransferSpec> getAmountTransfers() {
        return List.copyOf(amountTransfers);
    }

    /** The store evaluated the transfers: the records now carry the applied values and nothing is left to evaluate. */
    void adoptEvaluatedRecords(List<QuantumConservationRecord> evaluated) {
        records.clear();
        records.addAll(evaluated);
        amountTransfers.clear();
    }

    public List<QuantumConservationRecord> getRecords() {
        return List.copyOf(records);
    }

    int recordCount() {
        return records.size();
    }

    public QuantumEntanglementBoundary negativeDeltaReversal() {
        QuantumEntanglementBoundary reversal = new QuantumEntanglementBoundary(serviceId, resourceIds);
        for (QuantumConservationRecord record : records) {
            reversal.addRecord(new QuantumConservationRecord(
                    record.getGroupId(),
                    record.getAttributeId(),
                    record.getObjectId(),
                    record.getAfterValue(),
                    record.getDeltaValue().negate(),
                    record.getBeforeValue()));
        }
        reversal.markRolledBack();
        return reversal;
    }

    public Status getStatus() {
        return status;
    }

    public boolean isCommitted() {
        return status == Status.COMMITTED;
    }

    public com.servpp.service.quantum.settlement.SettlementResponse.Outcome getQuantumServiceOutcome() {
        return quantumServiceOutcome;
    }

    public void recordQuantumServiceOutcome(com.servpp.service.quantum.settlement.SettlementResponse.Outcome outcome) {
        quantumServiceOutcome = outcome;
    }

    public void validateConservation() {
        Map<String, BigDecimal> deltas = new LinkedHashMap<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (QuantumConservationRecord record : records) {
            if (!QuantumConservationRecord.isConservedGroup(record.getGroupId())) continue;
            deltas.merge(record.getGroupId(), record.getDeltaValue(), BigDecimal::add);
            counts.merge(record.getGroupId(), 1, Integer::sum);
        }
        for (Map.Entry<String, BigDecimal> entry : deltas.entrySet()) {
            String groupId = entry.getKey();
            if (counts.getOrDefault(groupId, 0) < 2) {
                throw new IllegalStateException("quantum group " + groupId
                        + " must contain at least two quantum attributes");
            }
            if (entry.getValue().compareTo(BigDecimal.ZERO) != 0) {
                throw new IllegalStateException("quantum group " + groupId
                        + " is not conserved: " + entry.getValue());
            }
        }
    }

    public void markCommitted() {
        status = Status.COMMITTED;
    }

    public void markRolledBack() {
        status = Status.ROLLED_BACK;
    }

    public enum Status {
        OPEN,
        COMMITTED,
        ROLLED_BACK
    }
}
