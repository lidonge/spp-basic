package com.servpp.service.transaction;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

public class TransactionContext {
    private final String id;
    private final Map<String, TransactionMode> resourceModes;
    private QuantumEntanglementBoundary quantumEntanglementBoundary;
    private final QuantumJournalStore quantumJournalStore;
    // Prefix of the boundary already applied on the owning LOCAL JDBC connection.
    private int settledQuantumRecords;

    int settledQuantumRecords() { return settledQuantumRecords; }
    void settledQuantumRecords(int count) { settledQuantumRecords = count; }
    private final String globalSerialNumber;
    // When this context (so its request key) was first issued, epoch microseconds; 0 = unknown (a reversal rebuilt from a journal).
    private long requestTimeMicros;
    private final Map<String, Object> attributes = new LinkedHashMap<>();

    public TransactionContext(Map<String, TransactionMode> resourceModes) {
        this(resourceModes, new InMemoryQuantumJournalStore());
    }

    public TransactionContext(Map<String, TransactionMode> resourceModes, QuantumJournalStore quantumJournalStore) {
        this(UUID.randomUUID().toString(),
                BusinessTraceContext.currentGlobalSerialNumber().orElse(null),
                resourceModes,
                quantumJournalStore);
        freshId = true;
    }

    /** The id was drawn at random here, so no journal can hold it until this context appends one. */
    private boolean freshId;
    private volatile boolean journalAppended;

    /** Whether a journal written under this id may already exist (a supplied id, or an append already made). */
    boolean journalMayExist() {
        return !freshId || journalAppended;
    }

    void journalAppended() {
        journalAppended = true;
    }

    private TransactionContext(String id,
                               String globalSerialNumber,
                               Map<String, TransactionMode> resourceModes,
                               QuantumJournalStore quantumJournalStore) {
        this.id = id;
        this.resourceModes = new LinkedHashMap<>(resourceModes);
        this.quantumEntanglementBoundary = createQuantumEntanglementBoundary(resourceModes);
        this.quantumJournalStore = quantumJournalStore;
        this.globalSerialNumber = globalSerialNumber;
        this.requestTimeMicros = epochMicros();
    }

    /** Now in epoch microseconds: the unit of the request time a client mints (A-383, F4). */
    static long epochMicros() {
        java.time.Instant now = java.time.Instant.now();
        return now.getEpochSecond() * 1_000_000L + now.getNano() / 1000;
    }

    /** The time the request key of this context was minted, epoch microseconds; a retry within the context resends the same time. */
    public java.util.OptionalLong requestTimeMicros() {
        return requestTimeMicros > 0 ? java.util.OptionalLong.of(requestTimeMicros) : java.util.OptionalLong.empty();
    }

    static TransactionContext reversal(String id,
                                       String globalSerialNumber,
                                       List<String> quantumResourceIds,
                                       QuantumJournalStore quantumJournalStore) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Quantum reversal transaction id must not be blank");
        }
        Map<String, TransactionMode> resourceModes = new LinkedHashMap<>();
        for (String resourceId : quantumResourceIds == null ? List.<String>of() : quantumResourceIds) {
            if (resourceId == null || resourceId.isBlank()) {
                throw new IllegalArgumentException("Quantum reversal resource id must not be blank");
            }
            resourceModes.put(resourceId, TransactionMode.QUANTUM);
        }
        if (resourceModes.isEmpty()) {
            throw new IllegalArgumentException("Quantum reversal requires at least one resource id");
        }
        TransactionContext rebuilt = new TransactionContext(
                id.trim(),
                globalSerialNumber == null || globalSerialNumber.isBlank()
                        ? null
                        : globalSerialNumber.trim(),
                resourceModes,
                quantumJournalStore == null ? new InMemoryQuantumJournalStore() : quantumJournalStore);
        rebuilt.requestTimeMicros = 0; // the first-issue time of a rebuilt reversal is not stored: send none
        return rebuilt;
    }

    public String getId() {
        return id;
    }

    public synchronized Map<String, TransactionMode> getResourceModes() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(resourceModes));
    }

    synchronized void enlistResource(String resource, TransactionMode mode) {
        TransactionMode previous = resourceModes.putIfAbsent(resource, mode);
        if (previous != null && previous != mode)
            throw new IllegalStateException("Resource " + resource + " uses multiple transaction modes: " + previous + " and " + mode);
        if (previous == null && (mode == TransactionMode.LOCAL || mode == TransactionMode.QUANTUM)) {
            if (quantumEntanglementBoundary == null)
                quantumEntanglementBoundary = createQuantumEntanglementBoundary(resourceModes);
            else quantumEntanglementBoundary.enlistResource(resource);
        }
    }

    public synchronized QuantumEntanglementBoundary getQuantumEntanglementBoundary() {
        return quantumEntanglementBoundary;
    }

    public QuantumJournalStore getQuantumJournalStore() {
        return quantumJournalStore;
    }

    public String getGlobalSerialNumber() {
        return globalSerialNumber;
    }

    public String getTraceId() {
        return globalSerialNumber == null || globalSerialNumber.isBlank() ? id : globalSerialNumber;
    }

    @SuppressWarnings("unchecked")
    public synchronized <T> T getAttribute(String name) {
        return (T) attributes.get(name);
    }

    @SuppressWarnings("unchecked")
    public synchronized <T> T getOrCreateAttribute(String name, Supplier<T> factory) {
        return (T) attributes.computeIfAbsent(name, ignored -> factory.get());
    }

    private QuantumEntanglementBoundary createQuantumEntanglementBoundary(Map<String, TransactionMode> resourceModes) {
        List<String> quantumResources = resourceModes.entrySet().stream()
                .filter(entry -> entry.getValue() == TransactionMode.QUANTUM || entry.getValue() == TransactionMode.LOCAL)
                .map(Map.Entry::getKey)
                .toList();
        if (quantumResources.isEmpty()) {
            return null;
        }
        return new QuantumEntanglementBoundary(String.join("+", quantumResources), quantumResources);
    }
}
