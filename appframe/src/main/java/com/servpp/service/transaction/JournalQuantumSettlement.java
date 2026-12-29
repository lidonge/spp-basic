package com.servpp.service.transaction;

import com.servpp.service.quantum.settlement.LogicalQuantumKey;
import com.servpp.service.quantum.settlement.ProvisionCommand;
import com.servpp.service.quantum.settlement.ProvisionResponse;
import com.servpp.service.quantum.settlement.QuantumMutation;
import com.servpp.service.quantum.settlement.QuantumSettlementService;
import com.servpp.service.quantum.settlement.SettlementCommand;
import com.servpp.service.quantum.settlement.SettlementKey;
import com.servpp.service.quantum.settlement.SettlementResponse;
import com.servpp.service.quantum.settlement.SettlementResponse.Operation;
import com.servpp.service.quantum.settlement.SettlementResponse.Outcome;
import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * The LOCAL quantum journal behind the unified settlement interface.
 *
 * <p>The runtime's own settlement ({@link LedgerQuantumSettlement}) is today's journal
 * behaviour, unchanged: it settles on the owning JDBC connection inside
 * {@link #executeInAccessScope}. The command methods settle a netted command against the
 * locked current values of a JDBC journal and journal it under {@code namespace/requestKey}.
 */
public class JournalQuantumSettlement implements QuantumSettlementService, LedgerQuantumSettlement {
    /**
     * Prefab functions are compiled into the generated application, never registered for evaluation here: a settlement
     * command whose amount text calls one is rejected as an unknown function (QService compiles hosted prefabs).
     */
    private static final com.servpp.amount.PrefabRegistry NO_PREFABS = new com.servpp.amount.PrefabRegistry();
    static final String DEFAULT_NAME = "journal";
    private static final String GROUP = "settlement";

    private final String name;
    private final QuantumJournalStore journalStore;

    public JournalQuantumSettlement(QuantumJournalStore journalStore) {
        this(DEFAULT_NAME, journalStore);
    }

    public JournalQuantumSettlement(String name, QuantumJournalStore journalStore) {
        this.name = Objects.requireNonNull(name, "name");
        this.journalStore = Objects.requireNonNull(journalStore, "journalStore");
    }

    public QuantumJournalStore getJournalStore() {
        return journalStore;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Set<Capability> capabilities() {
        Set<Capability> capabilities = EnumSet.of(Capability.ONE_PHASE, Capability.SHARED_LOCAL_TRANSACTION,
                Capability.SERVER_SIDE_AMOUNT);
        if (journalStore.supportsInvocationBounds()) capabilities.add(Capability.INVOCATION_BOUNDS);
        if (journalStore instanceof JdbcQuantumJournalStore) capabilities.add(Capability.PROVISIONING);
        return capabilities;
    }

    @Override
    public void executeInAccessScope(Runnable action) {
        if (journalStore instanceof JdbcQuantumJournalStore jdbcStore) {
            jdbcStore.executeInTransaction(action);
            return;
        }
        action.run();
    }

    @Override
    public void settleLedger(TransactionContext context, QuantumEntanglementBoundary boundary) {
        if (boundary == null) {
            return;
        }
        boundary.markCommitted();
        journalStore.append(context, boundary);
    }

    @Override
    public void reverseLedger(TransactionContext context, QuantumEntanglementBoundary boundary) {
        if (boundary == null) {
            return;
        }
        if (journalStore instanceof JdbcQuantumJournalStore jdbcStore) jdbcStore.reverseDeltas(context, boundary);
        else journalStore.append(context, boundary.negativeDeltaReversal());
        boundary.markRolledBack();
    }

    @Override
    public SettlementResponse settle(SettlementCommand command) {
        command.requireForward();
        JdbcQuantumJournalStore jdbc = jdbc();
        String transactionId = transactionId(command.key());
        // Refused before anything is written, also when only its reversal would not fit: a settlement must stay reversible.
        if (!fits(transactionId + TransactionContext.REVERSAL_SUFFIX))
            return response(command, Operation.SETTLE, Outcome.BUSINESS_FAILED, null, tooLong(transactionId + TransactionContext.REVERSAL_SUFFIX));
        String fingerprint = SettlementRequestFingerprint.of(command);
        SettlementResponse[] replay = new SettlementResponse[1];
        QuantumEntanglementBoundary boundary = new QuantumEntanglementBoundary(
                command.resourceName(), List.of(command.resourceName()));
        TransactionContext context = context(transactionId, command);
        SettlementResponse.FailureReason[] failure = new SettlementResponse.FailureReason[1];
        try {
            jdbc.executeInTransaction(() -> {
                Map<LogicalQuantumKey, BigDecimal> start = new LinkedHashMap<>();
                var lockOrder = command.mutations().stream()
                        .map(QuantumMutation::key).sorted(SettlementRequestFingerprint.POSITION_ORDER).toList();
                for (LogicalQuantumKey key : lockOrder) {
                    start.put(key, jdbc.findCurrentValueForUpdate(key.attributeId(), key.objectId()).orElse(null));
                }
                // The idempotency lookup runs once, under the row locks: a concurrent same-key command waits here.
                List<QuantumJournalEntry> prior = jdbc.findByTransactionIdInScope(transactionId);
                if (!prior.isEmpty()) {
                    replay[0] = replay(command, transactionId, fingerprint, prior);
                    return;
                }
                for (var position : start.entrySet()) {
                    if (position.getValue() == null) throw new NotProvisioned(position.getKey());
                }
                // The store evaluates the amount transfers itself, with the evaluator QService uses, on the locked balances.
                Map<String, BigDecimal> evaluated = new HashMap<>();
                if (!command.transfers().isEmpty()) {
                    Map<String, LogicalQuantumKey> byText = new HashMap<>();
                    List<com.servpp.amount.AmountResolver.Transfer> transfers = new java.util.ArrayList<>();
                    for (var transfer : command.transfers()) {
                        Map<String, String> operands = new HashMap<>();
                        transfer.operands().forEach((name, operand) -> { byText.put(operand.toString(), operand); operands.put(name, operand.toString()); });
                        byText.put(transfer.from().toString(), transfer.from());
                        byText.put(transfer.to().toString(), transfer.to());
                        transfers.add(new com.servpp.amount.AmountResolver.Transfer(transfer.from().toString(),
                                transfer.to().toString(), transfer.expression(), operands, transfer.decimalParams()));
                    }
                    evaluated.putAll(com.servpp.amount.AmountResolver.resolve(transfers, text -> start.get(byText.get(text)),
                            NO_PREFABS, jdbc.amountScale()).deltas());
                }
                for (QuantumMutation mutation : command.mutations()) {
                    LogicalQuantumKey key = mutation.key();
                    BigDecimal before = start.get(key);
                    BigDecimal delta = mutation.deltaValue().add(evaluated.getOrDefault(key.toString(), BigDecimal.ZERO));
                    boundary.addRecord(new QuantumConservationRecord(GROUP, key.attributeId(), key.objectId(),
                            before, delta, before.add(delta),
                            minimum(mutation), maximum(mutation)));
                }
                boundary.validateConservation();
                boundary.markCommitted();
                prior = jdbc.appendSettlement(context, boundary, fingerprint);
                if (!prior.isEmpty()) replay[0] = replay(command, transactionId, fingerprint, prior);
            });
        } catch (QuantumBoundRejection rejected) {
            failure[0] = SettlementResponse.FailureReason.of("QUANTUM_BOUND_REJECTED", rejected.getFailureReason());
        } catch (com.servpp.amount.AmountException rejected) {
            failure[0] = SettlementResponse.FailureReason.of("AMOUNT_REJECTED", rejected.getMessage());
        } catch (NotProvisioned missing) {
            failure[0] = new SettlementResponse.FailureReason("QUANTUM_NOT_PROVISIONED",
                    Optional.of(missing.key), "Quantum is not provisioned: " + missing.key);
        }
        if (replay[0] != null) return replay[0];
        return failure[0] == null
                ? response(command, Operation.SETTLE, Outcome.SUCCESS, transactionId, null)
                : response(command, Operation.SETTLE, Outcome.BUSINESS_FAILED, null, failure[0]);
    }

    private static SettlementResponse replay(SettlementCommand command, String transactionId, String fingerprint,
                                             List<QuantumJournalEntry> prior) {
        var first = prior.getFirst();
        String saved = first.requestFingerprint();
        boolean matches = saved == null ? sameDeltas(prior, command.mutations(), true) : saved.equals(fingerprint);
        return response(command, Operation.SETTLE,
                matches && first.getStatus() == QuantumEntanglementBoundary.Status.COMMITTED
                        ? Outcome.SUCCESS : Outcome.BUSINESS_FAILED,
                transactionId, reason("IDEMPOTENCY_PAYLOAD_MISMATCH"));
    }

    // Binding limits are physical values, invocation limits are already in business units.
    private static BigDecimal minimum(QuantumMutation mutation) {
        var definition = mutation.definition();
        var floor = new BigDecimal(definition.minValue()).movePointLeft(definition.scale());
        return mutation.invocationBounds().map(QuantumMutation.Interval::min).map(BigDecimal::new)
                .map(floor::max).orElse(floor);
    }

    private static BigDecimal maximum(QuantumMutation mutation) {
        var definition = mutation.definition();
        var ceiling = new BigDecimal(definition.maxValue()).movePointLeft(definition.scale());
        return mutation.invocationBounds().map(QuantumMutation.Interval::max).map(BigDecimal::new)
                .map(ceiling::min).orElse(ceiling);
    }

    @Override
    public SettlementResponse reverse(SettlementCommand reversal) {
        reversal.requireReversal();
        JdbcQuantumJournalStore jdbc = jdbc();
        String namespace = reversal.key().namespace();
        String originalId = transactionId(new SettlementKey(namespace, reversal.originalRequestKey().orElseThrow()));
        String reversalId = transactionId(reversal.key());
        if (!fits(reversalId))
            return response(reversal, Operation.REVERSE, Outcome.BUSINESS_FAILED, null, tooLong(reversalId));
        List<QuantumJournalEntry> original = jdbc.findByTransactionId(originalId);
        if (original.isEmpty()) {
            return response(reversal, Operation.REVERSE, Outcome.BUSINESS_FAILED, null, reason("ORIGINAL_NOT_FOUND"));
        }
        if (original.get(0).getStatus() != QuantumEntanglementBoundary.Status.COMMITTED) {
            return response(reversal, Operation.REVERSE, Outcome.BUSINESS_FAILED, null, reason("ORIGINAL_NOT_SUCCESS"));
        }
        if (!sameDeltas(original, reversal.mutations(), false)) {
            return response(reversal, Operation.REVERSE, Outcome.BUSINESS_FAILED, null,
                    reason("ORIGINAL_PAYLOAD_MISMATCH"));
        }
        QuantumEntanglementBoundary boundary = new QuantumEntanglementBoundary(
                original.get(0).getBoundaryServiceId(), List.of(reversal.resourceName()));
        for (QuantumJournalEntry entry : original) {
            // Pre-upgrade command rows have no proof of their limits. Never infer an unlimited reversal.
            if (entry.getMinimum() == null || entry.getMaximum() == null) {
                return response(reversal, Operation.REVERSE, Outcome.BUSINESS_FAILED, null,
                        reason("ORIGINAL_BOUNDS_MISSING"));
            }
            boundary.addRecord(new QuantumConservationRecord(entry.getGroupId(), entry.getAttributeId(),
                    entry.getObjectId(), entry.getBeforeValue(), entry.getDeltaValue(), entry.getAfterValue(),
                    entry.getMinimum(), entry.getMaximum()));
        }
        boundary.markCommitted();
        try {
            jdbc.reverseDeltas(context(reversalId, reversal), boundary, SettlementRequestFingerprint.reversalOf(originalId));
        } catch (JdbcQuantumJournalStore.ReversalMismatch mismatch) {
            // A key-only query would return the other command's receipt as success.
            return response(reversal, Operation.REVERSE, Outcome.BUSINESS_FAILED, null, reason(mismatch.getMessage()));
        } catch (QuantumBoundRejection rejected) {
            return response(reversal, Operation.REVERSE, Outcome.BUSINESS_FAILED, null,
                    SettlementResponse.FailureReason.of("QUANTUM_BOUND_REJECTED", rejected.getFailureReason()));
        }
        return response(reversal, Operation.REVERSE, Outcome.SUCCESS, reversalId, null);
    }

    @Override
    public SettlementResponse query(SettlementKey key) {
        List<QuantumJournalEntry> entries = fits(transactionId(key))
                ? journalStore.findByTransactionId(transactionId(key)) : List.of(); // a refused key was never written
        return new SettlementResponse(key, Optional.empty(), Operation.QUERY,
                entries.isEmpty() ? Outcome.NOT_RECEIVED : Outcome.SUCCESS,
                entries.isEmpty() ? Optional.empty() : Optional.of(transactionId(key)), Optional.empty());
    }

    @Override
    public ProvisionResponse provision(ProvisionCommand command) {
        JdbcQuantumJournalStore jdbc = jdbc();
        LogicalQuantumKey key = command.key();
        BigDecimal initial = new BigDecimal(command.initialValue());
        Optional<BigDecimal> existing = jdbc.findCurrentValue(key.attributeId(), key.objectId());
        Outcome outcome = Outcome.SUCCESS;
        if (existing.isEmpty()) {
            jdbc.executeInTransaction(() -> jdbc.insertInitialValue(key.attributeId(), key.objectId(), initial));
        } else if (existing.get().compareTo(initial) != 0) {
            outcome = Outcome.BUSINESS_FAILED;
        }
        return new ProvisionResponse(key, command.definition(), command.expectedPhysicalInitialValue(), outcome);
    }

    private JdbcQuantumJournalStore jdbc() {
        if (journalStore instanceof JdbcQuantumJournalStore jdbc) {
            return jdbc;
        }
        throw new UnsupportedOperationException(
                "Journal settlement commands require a JDBC journal store: " + name + ".");
    }

    private static String transactionId(SettlementKey key) {
        return key.namespace() + "/" + key.requestKey();
    }

    /** The width of the journal's {@code transaction_id} column. */
    static final int TRANSACTION_ID_LENGTH = 128;

    private static boolean fits(String transactionId) {
        return transactionId.length() <= TRANSACTION_ID_LENGTH;
    }

    private static SettlementResponse.FailureReason tooLong(String transactionId) {
        return SettlementResponse.FailureReason.of("SETTLEMENT_KEY_TOO_LONG", "journal transaction id of "
                + transactionId.length() + " characters exceeds " + TRANSACTION_ID_LENGTH);
    }

    private TransactionContext context(String transactionId, SettlementCommand command) {
        return TransactionContext.reversal(transactionId, null, List.of(command.resourceName()), journalStore);
    }

    private static boolean sameDeltas(List<QuantumJournalEntry> entries, List<QuantumMutation> mutations, boolean checkBounds) {
        Map<String, QuantumMutation> requested = new HashMap<>();
        for (QuantumMutation mutation : mutations)
            requested.put(mutation.key().attributeId() + "\u0000" + mutation.key().objectId(), mutation);
        // Settlement commands are already netted. Only evaluated transfers can have zero entries.
        for (QuantumJournalEntry entry : entries) {
            if (entry.getDeltaValue().signum() == 0) continue;
            var mutation = requested.remove(entry.getAttributeId() + "\u0000" + entry.getObjectId());
            if (mutation == null || mutation.deltaValue().compareTo(entry.getDeltaValue()) != 0) return false;
            if (checkBounds && (entry.getMinimum() == null || entry.getMaximum() == null
                    || minimum(mutation).compareTo(entry.getMinimum()) != 0
                    || maximum(mutation).compareTo(entry.getMaximum()) != 0)) return false;
        }
        return requested.isEmpty();
    }

    private static SettlementResponse.FailureReason reason(String code) {
        return SettlementResponse.FailureReason.of(code, code);
    }

    private static SettlementResponse response(SettlementCommand command, Operation operation, Outcome outcome,
                                               String receipt, SettlementResponse.FailureReason reason) {
        return new SettlementResponse(command.key(), command.originalRequestKey(), operation,
                outcome, Optional.ofNullable(receipt), outcome == Outcome.SUCCESS ? Optional.empty()
                : Optional.ofNullable(reason));
    }

    private static final class NotProvisioned extends RuntimeException {
        private final LogicalQuantumKey key;

        NotProvisioned(LogicalQuantumKey key) {
            super("QUANTUM_NOT_PROVISIONED", null, false, false);
            this.key = key;
        }
    }
}
