package com.servpp.service.transaction;

import com.servpp.service.quantum.settlement.AmountTransfer;
import com.servpp.service.quantum.settlement.LogicalQuantumKey;
import com.servpp.service.quantum.settlement.ProvisionCommand;
import com.servpp.service.quantum.settlement.ProvisionResponse;
import com.servpp.service.quantum.settlement.QuantumDefinition;
import com.servpp.service.quantum.settlement.QuantumMutation;
import com.servpp.service.quantum.settlement.QuantumSettlementService;
import com.servpp.service.quantum.settlement.SettlementCommand;
import com.servpp.service.quantum.settlement.SettlementKey;
import com.servpp.service.quantum.settlement.SettlementResponse;
import com.servpp.service.quantum.settlement.SettlementResponse.Operation;
import com.servpp.service.quantum.settlement.SettlementResponse.Outcome;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Turns a {@link QuantumEntanglementBoundary} into a {@link SettlementCommand} for any
 * {@link QuantumSettlementService}: it nets the records per logical key, derives the shape and
 * attaches the PHY definitions.
 *
 * <p>Outcomes: SUCCESS marks the boundary. BUSINESS_FAILED, NOT_RECEIVED and UNKNOWN are recorded
 * on the boundary and raised as {@link QuantumServiceOutcomeException}; a service failure or an
 * identity mismatch is UNKNOWN. UNKNOWN is also reported to {@link TransactionOutcomes}, so the request answers
 * {@code 503 SPP_OUTCOME_UNKNOWN}. NOT_RECEIVED is first retried under the same key, up to
 * {@code notReceivedRetries} times (none by default). A SETTLE answered COORDINATOR_RETIRED for a context without a
 * business serial (its key is the random context id, which no fresh context repeats) ends as UNKNOWN instead. A service that settles on the caller's own
 * ledger ({@link LedgerQuantumSettlement}) hands over the boundary itself, and its bound
 * rejection ({@link QuantumBoundRejection}) propagates unchanged, keeping its precedence over
 * ordinary writes.
 */
public class SettlementQuantumAccessAdapter implements QuantumAccessAdapter {
    private final QuantumSettlementService service;
    private final String namespace;
    private final Map<String, QuantumDefinition> definitions;
    private final int notReceivedRetries;
    /**
     * The technical layer's account numbers: business position -> technical account number, learned once per
     * position from the store (the number is born with the binding). Absent numbers are asked again later.
     */
    private final java.util.concurrent.ConcurrentHashMap<LogicalQuantumKey, Long> accountNumbers =
            new java.util.concurrent.ConcurrentHashMap<>();

    public SettlementQuantumAccessAdapter(QuantumSettlementService service, String namespace,
                                          Map<String, QuantumDefinition> definitionsByAttribute) {
        this(service, namespace, definitionsByAttribute, 0);
    }

    public SettlementQuantumAccessAdapter(QuantumSettlementService service, String namespace,
                                          Map<String, QuantumDefinition> definitionsByAttribute,
                                          int notReceivedRetries) {
        this.service = Objects.requireNonNull(service, "service");
        this.namespace = namespace == null ? "" : namespace.trim();
        this.definitions = definitionsByAttribute == null ? Map.of() : Map.copyOf(definitionsByAttribute);
        if (notReceivedRetries < 0) {
            throw new IllegalArgumentException("notReceivedRetries must not be negative");
        }
        this.notReceivedRetries = notReceivedRetries;
    }

    /** LOCAL: today's journal. */
    public static SettlementQuantumAccessAdapter journal(QuantumJournalStore journalStore) {
        return new SettlementQuantumAccessAdapter(new JournalQuantumSettlement(journalStore), "", Map.of());
    }

    public QuantumSettlementService getService() {
        return service;
    }

    @Override
    public boolean supportsInvocationBounds() {
        return service.capabilities().contains(QuantumSettlementService.Capability.INVOCATION_BOUNDS);
    }

    /** Whether the service evaluates a balance-dependent transfer amount itself, inside its locked step. */
    @Override
    public boolean supportsServerSideAmount() {
        return service.capabilities().contains(QuantumSettlementService.Capability.SERVER_SIDE_AMOUNT);
    }

    @Override
    public boolean locksRepositoryRows() {
        return service.locksRepositoryRows();
    }

    /** Whether the committed value of a quantum can be read from the service. */
    public boolean supportsCommittedReads() {
        return service.capabilities().contains(QuantumSettlementService.Capability.COMMITTED_READ);
    }

    /** Whether the settle reply carries the post-settlement balance of each touched position. */
    public boolean supportsSettleBalances() {
        return service.capabilities().contains(QuantumSettlementService.Capability.SETTLE_RETURNS_BALANCES);
    }

    /**
     * The post-settlement balance of a position the running transaction settled, from the reply of
     * that settlement (no read); empty when this transaction did not settle it, or the reply did not carry it.
     */
    public Optional<BigDecimal> settledValue(String attributeId, String objectId) {
        SettledBalances settled = SettledBalances.ofLastTransaction();
        return settled == null ? Optional.empty()
                : settled.after(new LogicalQuantumKey(namespace, attributeId, objectId));
    }

    /** The pre-settlement balance of a settled position: the post-settlement balance minus the command's net delta. */
    public Optional<BigDecimal> settledValueBefore(String attributeId, String objectId) {
        SettledBalances settled = SettledBalances.ofLastTransaction();
        return settled == null ? Optional.empty()
                : settled.before(new LogicalQuantumKey(namespace, attributeId, objectId));
    }

    /** The committed value of one quantum of this namespace; empty when it is not provisioned. */
    public Optional<BigDecimal> readCommitted(String attributeId, String objectId) {
        requireNamespace();
        return service.read(new LogicalQuantumKey(namespace, requireText(attributeId, "attributeId"),
                requireText(objectId, "objectId"))).map(QuantumSettlementService.CommittedValue::value);
    }

    /**
     * Provisions one position on first use. Idempotent: an existing quantum keeps its value, so a
     * replayed or concurrent provisioning never overwrites traded quantity.
     */
    public void provisionIfAbsent(String attributeId, String objectId, BigDecimal initialValue) {
        // A quantum that already moved no longer matches its provisioning fact: opening it again would be refused.
        if (supportsCommittedReads()) {
            requireNamespace();
            var key = new LogicalQuantumKey(namespace, requireText(attributeId, "attributeId"), requireText(objectId, "objectId"));
            if (service.isProvisioned(key)) return;
        }
        provisionObject(objectId, Map.of(attributeId, initialValue));
    }

    @Override
    public void executeInAccessScope(Runnable action) {
        service.executeInAccessScope(action);
    }

    @Override
    public void commit(TransactionContext context, QuantumEntanglementBoundary boundary) {
        if (service instanceof LedgerQuantumSettlement ledger) {
            ledger.settleLedger(context, boundary);
            return;
        }
        submit(Operation.SETTLE, context, boundary);
    }

    @Override
    public void reverse(TransactionContext context, QuantumEntanglementBoundary boundary) {
        if (service instanceof LedgerQuantumSettlement ledger) {
            ledger.reverseLedger(context, boundary);
            return;
        }
        submit(Operation.REVERSE, context, boundary);
    }

    @Override
    public void rollback(TransactionContext context, QuantumEntanglementBoundary boundary) {
        if (boundary != null && boundary.getQuantumServiceOutcome() != null) {
            return;
        }
        QuantumAccessAdapter.super.rollback(context, boundary);
    }

    /** Explicitly provisions the given attributes of one object; the whole request is validated first. */
    public List<ProvisionResponse> provisionObject(String objectId, Map<String, ?> initialValues) {
        requireNamespace();
        if (!service.capabilities().contains(QuantumSettlementService.Capability.PROVISIONING)) {
            throw new IllegalStateException("Quantum settlement service " + service.name()
                    + " does not support provisioning.");
        }
        String stableObjectId = requireText(objectId, "objectId");
        if (initialValues == null) {
            throw new IllegalArgumentException("initialValues must not be null");
        }
        List<ProvisionCommand> commands = new ArrayList<>();
        for (Map.Entry<String, ?> entry : initialValues.entrySet()) {
            String attributeId = requireText(entry.getKey(), "attributeId");
            QuantumDefinition definition = definitions.get(attributeId);
            if (definition == null) {
                throw new IllegalArgumentException("Quantum settlement service " + service.name()
                        + " has no definition for " + attributeId + ".");
            }
            commands.add(new ProvisionCommand(new LogicalQuantumKey(namespace, attributeId, stableObjectId),
                    definition, initialValue(entry.getValue(), attributeId)));
        }
        List<ProvisionResponse> responses = new ArrayList<>();
        for (ProvisionCommand command : commands) {
            responses.add(service.provision(command));
        }
        return List.copyOf(responses);
    }

    /** Opens the positions of owners created in the scenario: the service cannot settle a quantum it has not got. */
    private void openPositions(QuantumEntanglementBoundary boundary) {
        if (boundary.getOpenings().isEmpty()
                || !service.capabilities().contains(QuantumSettlementService.Capability.PROVISIONING)) return;
        for (String[] opening : boundary.getOpenings())
            if (definitions.containsKey(opening[0])) provisionIfAbsent(opening[0], opening[1], BigDecimal.ZERO);
    }

    private void submit(Operation operation, TransactionContext context, QuantumEntanglementBoundary boundary) {
        if (boundary == null) {
            return;
        }
        Optional<SettlementCommand> built = command(operation, context, boundary);
        if (built.isEmpty()) {
            boundary.recordQuantumServiceOutcome(com.servpp.service.quantum.settlement.SettlementResponse.Outcome.SUCCESS);
            mark(operation, boundary);
            return;
        }
        SettlementCommand command = built.get();
        if (operation == Operation.SETTLE) openPositions(boundary);
        SettlementResponse response = null;
        boolean refetched = false;
        // Sticky: once a send was answered COORDINATOR_RETIRED the request stays in doubt until a later send is
        // answered SUCCESS or BUSINESS_FAILED (a later NOT_RECEIVED for another reason does not clear it).
        boolean retiredSeen = false;
        int sends = 0;
        // A send of this command got no usable answer (its outcome then comes from the query under the same key).
        boolean unansweredSend = false;
        for (int attempt = 0; attempt <= notReceivedRetries; attempt++) {
            RuntimeException cause = null;
            sends++;
            try {
                response = operation == Operation.SETTLE ? service.settle(command) : service.reverse(command);
                response.requireIdentity(command, operation);
            } catch (RuntimeException failure) {
                cause = failure;
                response = null;
            }
            if (response == null || response.outcome() == Outcome.UNKNOWN) {
                unansweredSend = true;
                // Never resend after an UNKNOWN: ask under the same key. Only NOT_RECEIVED allows a retry.
                SettlementResponse answer = queryQuietly(command);
                if (answer == null || answer.outcome() == Outcome.UNKNOWN) {
                    boundary.recordQuantumServiceOutcome(com.servpp.service.quantum.settlement.SettlementResponse.Outcome.UNKNOWN);
                    QuantumServiceOutcomeException unknown = new QuantumServiceOutcomeException(
                            com.servpp.service.quantum.settlement.SettlementResponse.Outcome.UNKNOWN,
                            "Quantum settlement " + operation + " result is UNKNOWN for request "
                                    + command.key().requestKey() + ".", cause);
                    // The command may have been applied and the query under its key could not say: not a rejection.
                    TransactionOutcomes.record(unknown, TransactionOutcomes.Outcome.UNKNOWN);
                    throw unknown;
                }
                response = answer;
            }
            if (response.outcome() != Outcome.NOT_RECEIVED) {
                break;
            }
            if (retired(response)) retiredSeen = true;
            if (staleHandle(response)) {
                // The store refused a handle of an earlier generation and applied nothing: drop the cached numbers,
                // ask again and resend under the same key. Once per command; a second refusal is an ordinary
                // NOT_RECEIVED (no loop), and the numbers are dropped again for the next command.
                evictAccountNumbers(command);
                if (!refetched) {
                    refetched = true;
                    command = withFreshAccountNumbers(command);
                    attempt--;
                }
            }
        }
        boolean notReceived = response.outcome() == Outcome.NOT_RECEIVED;
        boolean retired = notReceived && retired(response);
        boolean inDoubt = notReceived && retiredSeen && operation == Operation.SETTLE && !hasBusinessSerial(context);
        if (retired || inDoubt) {
            // After the retries: a distinct line so that reconciliation can find the request by its key.
            LOG.warning("Quantum settlement " + operation + " answered COORDINATOR_RETIRED for request "
                    + command.key().requestKey() + " after " + sends + " send(s): not completed here;"
                    + (inDoubt ? " its outcome is unknown (no business serial, so no later send can reuse this key)"
                            : " it may have been applied by a superseded coordinator, retry only with the same key"));
        }
        if (inDoubt) {
            // The key is the random id of this context (no business serial): a resend from a fresh context would take a
            // new key and could apply the transfer twice, so the request is in doubt and must not be retried.
            boundary.recordQuantumServiceOutcome(com.servpp.service.quantum.settlement.SettlementResponse.Outcome.UNKNOWN);
            QuantumServiceOutcomeException unknown = new QuantumServiceOutcomeException(
                    com.servpp.service.quantum.settlement.SettlementResponse.Outcome.UNKNOWN,
                    "Quantum settlement " + operation + " result is UNKNOWN for request " + command.key().requestKey()
                            + ": COORDINATOR_RETIRED answered and the request has no business serial, so no resend can"
                            + " reuse this key.");
            TransactionOutcomes.record(unknown, TransactionOutcomes.Outcome.UNKNOWN);
            throw unknown;
        }
        com.servpp.service.quantum.settlement.SettlementResponse.Outcome outcome =
                response.outcome();
        boundary.recordQuantumServiceOutcome(outcome);
        if (response.outcome() == Outcome.SUCCESS) {
            if (!response.balances().isEmpty() || context.getAttribute(SettledBalances.ATTRIBUTE) != null) {
                // The reply's balances are this command's post-settlement values; a position it does not
                // carry drops out of the store and is read.
                context.getOrCreateAttribute(SettledBalances.ATTRIBUTE, SettledBalances::new)
                        .record(command.mutations(), response.balances(), response.appliedDeltas(),
                                operation == Operation.SETTLE ? 1 : -1);
            }
            if (!command.transfers().isEmpty()) adoptEvaluatedAmounts(context, boundary, command, response);
            mark(operation, boundary);
            return;
        }
        if (operation == Operation.SETTLE && response.outcome() == Outcome.BUSINESS_FAILED
                && response.failureReason().map(reason -> reason.code().equals("AMOUNT_REJECTED")).orElse(false)) {
            // The service evaluated the amount and refused it: the same exception the LOCAL store raises.
            var rejection = QuantumAmountRejection.fromMessage(response.failureReason().get().message());
            SourceTransactionBoundary.markRollbackOnly(rejection);
            throw rejection;
        }
        if (operation == Operation.SETTLE && response.outcome() == Outcome.BUSINESS_FAILED) {
            QuantumBoundRejection bound = callerBoundRejection(boundary, response);
            if (bound != null) { TransactionOutcomes.recordDefinitiveRollback(bound); throw bound; }
        }
        boolean settleNotReceived = operation == Operation.SETTLE && outcome == Outcome.NOT_RECEIVED;
        // The service itself answered NOT_RECEIVED to every send of this SETTLE: it was not received, and a retry under
        // the same key is allowed (SettlementResponse), so the code makes it a retryable infrastructure failure.
        // Not for REVERSE: a reversal not received leaves the original transfer standing. A REVERSE answered
        // COORDINATOR_RETIRED is the exception: it is not completed here and is retried with its own key.
        String code = settleNotReceived && !unansweredSend ? "QUANTUM_SETTLEMENT_NOT_RECEIVED: "
                : retired && operation != Operation.SETTLE ? "COORDINATOR_RETIRED: " : "";
        QuantumServiceOutcomeException refused = new QuantumServiceOutcomeException(outcome, code + "Quantum settlement "
                + operation + " returned " + outcome + " for request " + command.key().requestKey()
                + (retired ? ": COORDINATOR_RETIRED (" + RETIRED_DETAIL + ")"
                        : response.failureReason().map(reason -> ": " + reason.code()
                        + (reason.message().isBlank() ? "" : " (" + reason.message() + ")")).orElse("")) + ".");
        // The service answered a definitive business refusal to the atomic settle command: nothing of it was applied.
        if (operation == Operation.SETTLE && response.outcome() == Outcome.BUSINESS_FAILED)
            TransactionOutcomes.recordDefinitiveRollback(refused);
        // A send got no usable answer and only the query said NOT_RECEIVED: the query is read-only and does not seal the
        // key, so that send may still arrive and be applied. Neither a rejection nor a safe retry.
        if (settleNotReceived && unansweredSend) TransactionOutcomes.record(refused, TransactionOutcomes.Outcome.UNKNOWN);
        throw refused;
    }

    /**
     * The service evaluated the amounts: the boundary's records become what it applied (the provisional values the
     * body saw are replaced), so the reversal of this command carries the applied deltas, and the scenario's
     * participants receive the settled balances.
     */
    private void adoptEvaluatedAmounts(TransactionContext context, QuantumEntanglementBoundary boundary,
                                       SettlementCommand command, SettlementResponse response) {
        if (response.appliedDeltas().isEmpty() && !command.mutations().stream().allMatch(
                mutation -> mutation.deltaValue().signum() == 0))
            throw new IllegalStateException("QUANTUM_AMOUNT_RESULT_MISSING: " + service.name()
                    + " advertises SERVER_SIDE_AMOUNT but replied without appliedDeltas");
        Map<String, BigDecimal> after = new LinkedHashMap<>();
        List<QuantumConservationRecord> evaluated = new ArrayList<>();
        Map<LogicalQuantumKey, QuantumConservationRecord> first = new LinkedHashMap<>();
        Map<LogicalQuantumKey, BigDecimal[]> bounds = new LinkedHashMap<>();
        for (QuantumConservationRecord record : boundary.getRecords()) {
            LogicalQuantumKey key = new LogicalQuantumKey(namespace, record.getAttributeId(), record.getObjectId());
            first.putIfAbsent(key, record);
            if (record.getMinimum() != null || record.getMaximum() != null)
                bounds.merge(key, new BigDecimal[] {record.getMinimum(), record.getMaximum()}, (a, b) -> new BigDecimal[] {
                        a[0] == null ? b[0] : b[0] == null ? a[0] : a[0].max(b[0]),
                        a[1] == null ? b[1] : b[1] == null ? a[1] : a[1].min(b[1])});
        }
        for (var entry : first.entrySet()) {
            QuantumConservationRecord record = entry.getValue();
            BigDecimal delta = response.appliedDeltas().getOrDefault(entry.getKey(), BigDecimal.ZERO);
            BigDecimal settled = response.balances().get(entry.getKey());
            BigDecimal before = settled == null ? record.getBeforeValue() : settled.subtract(delta);
            BigDecimal[] interval = bounds.get(entry.getKey());
            evaluated.add(new QuantumConservationRecord(record.getGroupId(), record.getAttributeId(), record.getObjectId(),
                    before, delta, before.add(delta), interval == null ? null : interval[0], interval == null ? null : interval[1]));
            after.put(record.getAttributeId() + "\u0000" + record.getObjectId(), before.add(delta));
        }
        boundary.adoptEvaluatedRecords(evaluated);
        if (!response.balances().isEmpty()) QuantumParticipantResults.refillBalances(context, after);
    }

    /**
     * A service rejection on a leg that carried the caller's own interval is the same business
     * rejection the local settlement raises, so the scenario fails with the same code in every
     * environment. Anything else (the binding range, an unattributed failure) stays a service outcome.
     */
    private QuantumBoundRejection callerBoundRejection(QuantumEntanglementBoundary boundary, SettlementResponse response) {
        var reason = response.failureReason().orElse(null);
        if (reason == null || reason.quantum().isEmpty()) return null;
        boolean lower = reason.code().equals("LOWER_BOUND");
        if (!lower && !reason.code().equals("UPPER_BOUND")) return null;
        var key = reason.quantum().get();
        for (QuantumConservationRecord record : boundary.getRecords()) {
            if (record.getAttributeId().equals(key.attributeId()) && record.getObjectId().equals(key.objectId())
                    && (lower ? record.getMinimum() != null : record.getMaximum() != null)) {
                return new QuantumBoundRejection(record);
            }
        }
        return null;
    }

    /** The durable result under the command's key, or null when the service cannot answer. */
    private SettlementResponse queryQuietly(SettlementCommand command) {
        try {
            SettlementResponse answer = service.query(command.key());
            return answer.key().equals(command.key()) ? answer : null;
        } catch (RuntimeException failure) {
            return null;
        }
    }

    private void mark(Operation operation, QuantumEntanglementBoundary boundary) {
        if (operation == Operation.SETTLE) {
            boundary.markCommitted();
        } else {
            boundary.markRolledBack();
        }
    }

    /** Nets per logical key, drops zero-net quantities and derives the shape. Empty when nothing nets. */
    Optional<SettlementCommand> command(Operation operation, TransactionContext context,
                                        QuantumEntanglementBoundary boundary) {
        if (context == null) {
            throw new IllegalArgumentException("transaction context must not be null");
        }
        requireNamespace();
        Map<LogicalQuantumKey, BigDecimal> netDeltas = new LinkedHashMap<>();
        Map<LogicalQuantumKey, BigDecimal[]> bounds = new LinkedHashMap<>();
        List<AmountTransfer> transfers = new ArrayList<>();
        java.util.Set<LogicalQuantumKey> transferKeys = new java.util.LinkedHashSet<>();
        if (operation == Operation.SETTLE && !boundary.getAmountTransfers().isEmpty()) {
            if (!supportsServerSideAmount()) throw new IllegalStateException("QUANTUM_SERVER_SIDE_AMOUNT_UNSUPPORTED");
            for (AmountTransferSpec spec : boundary.getAmountTransfers()) {
                LogicalQuantumKey from = new LogicalQuantumKey(namespace, spec.from().attributeId(), spec.from().objectId());
                LogicalQuantumKey to = new LogicalQuantumKey(namespace, spec.to().attributeId(), spec.to().objectId());
                Map<String, LogicalQuantumKey> operands = new LinkedHashMap<>();
                spec.operands().forEach((name, position) ->
                        operands.put(name, new LogicalQuantumKey(namespace, position.attributeId(), position.objectId())));
                Map<String, String> params = new LinkedHashMap<>();
                spec.params().forEach((name, value) -> params.put(name, value.stripTrailingZeros().toPlainString()));
                transfers.add(new AmountTransfer(from, to, spec.expr(), operands, params));
                transferKeys.add(from);
                transferKeys.add(to);
                transferKeys.addAll(operands.values());
                // the records carry the provisional amount; what travels as fixed is the rest
                netDeltas.merge(from, spec.provisional(), BigDecimal::add);
                netDeltas.merge(to, spec.provisional().negate(), BigDecimal::add);
            }
        }
        for (QuantumConservationRecord record : boundary.getRecords()) {
            LogicalQuantumKey key = new LogicalQuantumKey(namespace, record.getAttributeId(), record.getObjectId());
            netDeltas.merge(key, record.getDeltaValue(), BigDecimal::add);
            if (record.getMinimum() != null || record.getMaximum() != null) {
                // Every leg of one quantum must hold: the interval is the intersection of the legs' own.
                bounds.merge(key, new BigDecimal[] {record.getMinimum(), record.getMaximum()}, (a, b) -> new BigDecimal[] {
                        a[0] == null ? b[0] : b[0] == null ? a[0] : a[0].max(b[0]),
                        a[1] == null ? b[1] : b[1] == null ? a[1] : a[1].min(b[1])});
            }
        }
        List<QuantumMutation> mutations = new ArrayList<>();
        for (LogicalQuantumKey key : transferKeys) netDeltas.putIfAbsent(key, BigDecimal.ZERO);
        for (Map.Entry<LogicalQuantumKey, BigDecimal> entry : netDeltas.entrySet()) {
            if (entry.getValue().signum() == 0 && !transferKeys.contains(entry.getKey())) {
                continue;
            }
            QuantumDefinition definition = definitions.get(entry.getKey().attributeId());
            if (definition == null) {
                throw new IllegalStateException("Quantum service has no binding definition for "
                        + entry.getKey().attributeId() + ".");
            }
            BigDecimal[] interval = bounds.get(entry.getKey());
            mutations.add(new QuantumMutation(entry.getKey(), definition,
                    entry.getValue().stripTrailingZeros().toPlainString(),
                    interval == null ? Optional.empty() : Optional.of(new QuantumMutation.Interval(
                            interval[0] == null ? null : interval[0].stripTrailingZeros().toPlainString(),
                            interval[1] == null ? null : interval[1].stripTrailingZeros().toPlainString())),
                    accountNumber(entry.getKey(), definition)));
        }
        if (mutations.isEmpty() && transfers.isEmpty()) {
            return Optional.empty();
        }
        if (mutations.size() < 2) {
            throw new IllegalStateException("Quantum service boundary has only one non-zero logical mutation.");
        }
        BigDecimal net = mutations.stream().map(QuantumMutation::deltaValue).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (net.signum() != 0) {
            throw new IllegalStateException("Quantum service logical mutations are not conserved: " + net + ".");
        }
        String original = context.getSettleKey(namespace);
        return Optional.of(new SettlementCommand(
                new SettlementKey(namespace, operation == Operation.SETTLE ? original : original + TransactionContext.REVERSAL_SUFFIX),
                operation == Operation.SETTLE ? Optional.empty() : Optional.of(original),
                boundary.getServiceId(), transfers.isEmpty() ? SettlementCommand.deriveShape(mutations)
                        : SettlementCommand.AtomicGroupShape.NETTED, mutations, transfers,
                // Forward: the time the key was minted, identical on every retry. A reversal's own first-issue time
                // is not stored, and the original's would expire a late compensation: send none.
                operation == Operation.SETTLE ? context.requestTimeMicros() : java.util.OptionalLong.empty()));
    }

    private static final java.util.logging.Logger LOG =
            java.util.logging.Logger.getLogger(SettlementQuantumAccessAdapter.class.getName());
    private static final String RETIRED_CODE = "COORDINATOR_RETIRED";
    private static final String RETIRED_DETAIL = "not completed here; retry with the same key";

    private static boolean retired(SettlementResponse response) {
        return response.failureReason().map(reason -> RETIRED_CODE.equals(reason.code())).orElse(false);
    }

    private static boolean hasBusinessSerial(TransactionContext context) {
        String serial = context.getGlobalSerialNumber();
        return serial != null && !serial.isBlank();
    }

    /** The store's refusal code for an account handle of an earlier generation (restart, re-layout). */
    public static final String STALE_ACCOUNT_HANDLE = "STALE_ACCOUNT_HANDLE";

    private static boolean staleHandle(SettlementResponse response) {
        return response.failureReason().map(reason -> STALE_ACCOUNT_HANDLE.equals(reason.code())).orElse(false);
    }

    private void evictAccountNumbers(SettlementCommand command) {
        for (QuantumMutation mutation : command.mutations()) accountNumbers.remove(mutation.key());
    }

    /** The same command (same key, same deltas) with the account numbers asked from the store again. */
    private SettlementCommand withFreshAccountNumbers(SettlementCommand command) {
        List<QuantumMutation> fresh = new ArrayList<>(command.mutations().size());
        for (QuantumMutation m : command.mutations())
            fresh.add(new QuantumMutation(m.key(), m.definition(), m.delta(), m.invocationBounds(),
                    accountNumber(m.key(), m.definition())));
        return new SettlementCommand(command.key(), command.originalRequestKey(), command.resourceName(),
                command.shape(), fresh, command.transfers(), command.requestTimeMicros());
    }

    /** The position's technical account number, asked from the store once and then carried; -1 when it has none. */
    long accountNumber(LogicalQuantumKey key, QuantumDefinition definition) {
        Long known = accountNumbers.get(key);
        if (known != null) return known;
        long number = service.accountNumber(key, definition);
        if (number >= 0) accountNumbers.put(key, number);
        return number < 0 ? -1 : number;
    }

    private void requireNamespace() {
        if (namespace.isBlank()) {
            throw new IllegalStateException("Quantum settlement service " + service.name()
                    + " requires a namespace.");
        }
    }

    private static String initialValue(Object value, String attributeId) {
        if (value == null) {
            throw new IllegalArgumentException("Initial quantum value for " + attributeId + " must not be null.");
        }
        if (value instanceof BigDecimal decimal) {
            return decimal.stripTrailingZeros().toPlainString();
        }
        if (value instanceof BigInteger integer) {
            return integer.toString();
        }
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long
                || value instanceof Float || value instanceof Double || value instanceof CharSequence) {
            return value.toString();
        }
        throw new IllegalArgumentException(
                "Initial quantum value for " + attributeId + " must be a number or decimal string.");
    }

    private static String requireText(String value, String fieldName) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return value.trim();
    }
}
