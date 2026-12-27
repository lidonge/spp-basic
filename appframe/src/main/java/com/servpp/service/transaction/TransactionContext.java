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

    /** Current time in epoch microseconds, the unit used for client request timestamps. */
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
        return reversal(id, globalSerialNumber, quantumResourceIds, quantumJournalStore, null);
    }

    /** A reversal context rebuilt from a committed payload; {@code settleKey} (if any) is the key its original settled under. */
    static TransactionContext reversal(String id,
                                       String globalSerialNumber,
                                       List<String> quantumResourceIds,
                                       QuantumJournalStore quantumJournalStore,
                                       String settleKey) {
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
        if (settleKey != null && !settleKey.isBlank()) rebuilt.settleKey = settleKey;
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

    /** The settlement key of this context once drawn (or restored for a rebuilt reversal); null before. */
    private String settleKey;

    static final String REVERSAL_SUFFIX = ":reversal";

    /**
     * The request key this context settles under at a settlement service of {@code namespace}, and its reversal names:
     * drawn at the first settlement command built for the context (a context that never settles takes no number), then
     * the same for every resend and for the reversal. Derived from the trace only: without a serial the context id;
     * with one, {@link #settleKey(String, String)} of the serial and the occurrence marker
     * ({@link BusinessTraceContext#nextSettlementOccurrence}) of this settlement in the request attempt, so the first context
     * that settles keeps an unreserved plain serial and a repeated attempt derives the same keys in the same order. For the
     * settlement adapters of the runtime; {@link #getTraceId()} keeps its meaning.
     */
    public synchronized String getSettleKey(String namespace) {
        if (settleKey == null) {
            if (globalSerialNumber == null || globalSerialNumber.isBlank()) settleKey = id;
            else {
                // A marker of another request's scope would number this one: none outside its own scope.
                String marker = BusinessTraceContext.currentGlobalSerialNumber().filter(globalSerialNumber::equals).isPresent()
                        ? BusinessTraceContext.nextSettlementOccurrence(namespace == null ? "" : namespace) : null;
                settleKey = settleKey(globalSerialNumber, marker);
            }
        }
        return settleKey;
    }

    /** The settlement key if one was drawn or restored, else null; never draws. */
    synchronized String drawnSettleKey() {
        return settleKey;
    }

    /**
     * A first occurrence ("#0" or absent) keeps the serial when it has no hash or backslash and
     * does not end in the reversal suffix. Otherwise escape hashes and backslashes with a backslash,
     * then append '#' and the marker. The first unescaped '#' separates the serial from the marker.
     */
    static String settleKey(String serial, String marker) {
        boolean plain = serial.indexOf('#') < 0 && serial.indexOf('\\') < 0;
        boolean first = marker == null || marker.equals("#0");
        // SettlementKey trims its input. Encoded forwards always end in the occurrence number.
        if (first && plain && !serial.trim().endsWith(REVERSAL_SUFFIX)) return serial;
        StringBuilder key = new StringBuilder(serial.length() + 8);
        for (int i = 0; i < serial.length(); i++) {
            char c = serial.charAt(i);
            if (c == '#' || c == '\\') key.append('\\');
            key.append(c);
        }
        return key.append('#').append(first ? "#0" : marker).toString();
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
