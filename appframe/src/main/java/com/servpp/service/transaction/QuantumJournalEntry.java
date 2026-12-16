package com.servpp.service.transaction;

import java.math.BigDecimal;

public class QuantumJournalEntry {
    private final String transactionId;
    private final String boundaryServiceId;
    private final QuantumEntanglementBoundary.Status status;
    private final int sequence;
    private final String groupId;
    private final String attributeId;
    private final String objectId;
    private final BigDecimal beforeValue;
    private final BigDecimal deltaValue;
    private final BigDecimal afterValue;
    private final BigDecimal minimum;
    private final BigDecimal maximum;
    private final String requestFingerprint;

    public QuantumJournalEntry(String transactionId, String boundaryServiceId,
                               QuantumEntanglementBoundary.Status status, int sequence,
                               QuantumConservationRecord record) {
        this(transactionId, boundaryServiceId, status, sequence, record, null);
    }

    QuantumJournalEntry(String transactionId, String boundaryServiceId,
                        QuantumEntanglementBoundary.Status status, int sequence,
                        QuantumConservationRecord record, String requestFingerprint) {
        this.transactionId = transactionId;
        this.boundaryServiceId = boundaryServiceId;
        this.status = status;
        this.sequence = sequence;
        this.groupId = record.getGroupId();
        this.attributeId = record.getAttributeId();
        this.objectId = record.getObjectId();
        this.beforeValue = record.getBeforeValue();
        this.deltaValue = record.getDeltaValue();
        this.afterValue = record.getAfterValue();
        this.minimum = record.getMinimum();
        this.maximum = record.getMaximum();
        this.requestFingerprint = requestFingerprint;
    }

    public String getTransactionId() {
        return transactionId;
    }

    public String getBoundaryServiceId() {
        return boundaryServiceId;
    }

    public QuantumEntanglementBoundary.Status getStatus() {
        return status;
    }

    public int getSequence() {
        return sequence;
    }

    public String getGroupId() {
        return groupId;
    }

    public String getAttributeId() {
        return attributeId;
    }

    public String getObjectId() {
        return objectId;
    }

    public BigDecimal getBeforeValue() {
        return beforeValue;
    }

    public BigDecimal getDeltaValue() {
        return deltaValue;
    }

    public BigDecimal getMinimum() { return minimum; }
    public BigDecimal getMaximum() { return maximum; }

    String requestFingerprint() { return requestFingerprint; }

    public BigDecimal getAfterValue() {
        return afterValue;
    }
}
