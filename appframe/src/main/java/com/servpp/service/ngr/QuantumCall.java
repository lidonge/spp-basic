package com.servpp.service.ngr;

import com.servpp.service.transaction.JdbcQuantumJournalStore;
import com.servpp.service.transaction.QuantumConservationRecord;
import com.servpp.service.transaction.QuantumEntanglementBoundary;
import com.servpp.service.transaction.QuantumInvocationBounds;
import com.servpp.service.transaction.QuantumParticipantResults;
import com.servpp.service.transaction.SourceTransactionBoundary;
import com.servpp.service.transaction.TransactionContext;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Supplier;
import com.servpp.service.repository.CompositeObjectId;

/**
 * NGR S1: the per-call state of one generated quantum update (ledger entries only). Everything that used to be decided
 * from metadata (which attributes, which endpoints, which identity, which order, which bounds) is emitted into the
 * service as constants and straight-line code; this class only holds the arguments' before-values, books the movements
 * into the transaction's ledger and checks conservation. Interim (until S2 passes the open transaction explicitly):
 * the transaction context and the journal store are the ones of the running managed transaction.
 */
public final class QuantumCall {
    private static final String LEDGER = QuantumCall.class.getName() + ".ledger";
    private static volatile BiPredicate<String, String> performerLookup;

    private final TransactionContext context;
    private final QuantumEntanglementBoundary boundary;
    private final JdbcQuantumJournalStore store;
    private final LocalTx tx;

    private QuantumCall(TransactionContext context, JdbcQuantumJournalStore store, LocalTx tx) {
        this.context = context; this.boundary = context.getQuantumEntanglementBoundary(); this.store = store; this.tx = tx;
    }

    /** Interim bridge: the runtime's existence test (row lock) of a played performer, installed with the runtime. */
    public static void bindPerformerLookup(BiPredicate<String, String> lookup) { performerLookup = lookup; }

    public static QuantumCall open() { return open(null); }

    /**
     * The quantum call of an update's {@code $body} on {@code tx}: it books into the context the block attached to the
     * LocalTx (else the open block's), and its request-data restores run when the LocalTx does not commit.
     */
    public static QuantumCall open(LocalTx tx) {
        TransactionContext context = tx == null ? null : tx.quantumContext();
        if (context == null) context = QuantumStores.lastContext();
        if (context == null || context.getQuantumEntanglementBoundary() == null)
            throw rejection("QUANTUM_TRANSFER_SETTLEMENT_REQUIRED");
        var manager = QuantumStores.current();
        JdbcQuantumJournalStore jdbc = context.getQuantumJournalStore() instanceof JdbcQuantumJournalStore s
                && manager.getQuantumAccessAdapter().locksRepositoryRows() ? s : null;
        return new QuantumCall(context, jdbc, tx);
    }

    public boolean syncs() { return store != null; }

    /** The existence test of a played position: it locks the performer row. */
    public boolean exists(String type, String id) {
        var lookup = performerLookup;
        if (lookup == null) throw new IllegalStateException("QUANTUM_PLAY_LOOKUP_UNAVAILABLE");
        return lookup.test(type, id);
    }

    /**
     * The value the position holds now (this transaction's pending value, else the locked store value; an absent
     * position is opened at {@code held}), or null when the store has none or settles elsewhere.
     */
    public BigDecimal current(String attributeId, String objectId, BigDecimal held) {
        if (store == null) return null;
        Optional<BigDecimal> value = pendingValue(context, attributeId, objectId);
        if (value.isEmpty()) value = store.findOrOpenForUpdate(attributeId, objectId, held);
        return value.orElse(null);
    }

    /** Books the movement of one position (before, after, the bounds of the call site) into the transaction ledger. */
    public void book(String group, String attributeId, String objectId, Object participant, String property, BigDecimal before,
                     BigDecimal after, boolean openedHere, Consumer<BigDecimal> writer) {
        book(group, group, attributeId, objectId, participant, property, before, after, openedHere, writer);
    }

    private void book(String group, String conservationKey, String attributeId, String objectId, Object participant, String property,
                      BigDecimal before, BigDecimal after, boolean openedHere, Consumer<BigDecimal> writer) {
        var bound = QuantumInvocationBounds.find(participant, property);
        var record = new QuantumConservationRecord(group, attributeId, objectId, before, after.subtract(before), after,
                bound == null ? null : decimalOrNull(bound.minimum()), bound == null ? null : decimalOrNull(bound.maximum()));
        ledger(context).add(new Booked(record, conservationKey));
        QuantumParticipantResults.register(context, participant, property, attributeId, objectId, writer);
        if (openedHere) boundary.addOpening(attributeId, objectId);
        boundary.addRecord(record);
    }

    /** The commit-time conservation check of the groups this call moved (a member of a collection may conserve alone). */
    public void conserve() { validate(context); }

    /** The conservation check over everything the transaction's quantum updates booked so far. */
    public static void validate(TransactionContext context) {
        java.util.Map<String, BigDecimal> deltas = new java.util.LinkedHashMap<>();
        java.util.Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        for (Booked booked : ledger(context)) {
            if (!QuantumConservationRecord.isConservedGroup(booked.record().getGroupId())) continue;
            deltas.merge(booked.key(), booked.record().getDeltaValue(), BigDecimal::add);
            counts.merge(booked.key(), 1, Integer::sum);
        }
        for (var entry : deltas.entrySet()) {
            if (counts.getOrDefault(entry.getKey(), 0) < 2)
                throw new IllegalStateException("quantum group " + entry.getKey() + " must contain at least two quantum attributes");
            if (entry.getValue().compareTo(BigDecimal.ZERO) != 0)
                throw new IllegalStateException("quantum group " + entry.getKey() + " is not conserved: " + entry.getValue());
        }
    }

    /**
     * One position of a call whose positions are known only per call (members of a collection argument): the emitted
     * code adds each with its constants (group, attribute, identity, whether it conserves alone) and direct accessors.
     */
    public static final class Position {
        final String group, attributeId, objectId, property;
        final Object owner;
        final Supplier<Object> reader;
        final Consumer<BigDecimal> writer;
        final boolean played, alone;
        int sequence;
        boolean created;
        BigDecimal before;
        boolean unset, opened;
        Position(String group, String attributeId, String objectId, Object owner, String property, Supplier<Object> reader,
                 Consumer<BigDecimal> writer, boolean played, boolean alone) {
            this.group = group; this.attributeId = attributeId; this.objectId = objectId; this.owner = owner;
            this.property = property; this.reader = reader; this.writer = writer; this.played = played; this.alone = alone;
        }
        public String attributeId() { return attributeId; }
        public BigDecimal before() { return before; }
        public String objectId() { return objectId; }
    }

    private List<Position> positions;
    private java.util.Set<String> identities;
    private boolean aggregate, amountsRead, playedAliases;
    private int createdCount;

    /**
     * Transfers whose endpoints are reached through paths or created rows: positions reached twice are one position
     * (aliases), and a new row's position is recorded once the row has its key.
     */
    public QuantumCall aggregate() { aggregate = true; return this; }

    /** Adds a position; a member of a collection must have an identity of its own (one position is one object). */
    public void add(String group, String attributeId, String objectId, Object owner, String property, Supplier<Object> reader,
                    Consumer<BigDecimal> writer, boolean played, boolean alone, boolean member) {
        if (positions == null) { positions = new ArrayList<>(); identities = new java.util.HashSet<>(); }
        if (member && (JdbcQuantumJournalStore.DEFAULT_OBJECT_ID.equals(objectId)
                || !aggregate && !identities.add(attributeId + "\u0000" + objectId)))
            throw new IllegalStateException("QUANTUM_COLLECTION_IDENTITY_REQUIRED_OR_DUPLICATED");
        var position = new Position(group, attributeId, objectId, owner, property, reader, writer, played, alone);
        position.sequence = positions.size();
        positions.add(position);
    }

    /** A transfer to a row the body creates: its position opens at zero under a provisional identity. */
    public void openCreated(Object owner, String property, String attributeId, String group, Supplier<Object> reader,
                            Consumer<BigDecimal> writer) {
        if (positions == null) { positions = new ArrayList<>(); identities = new java.util.HashSet<>(); }
        for (Position position : positions) if (position.owner == owner && position.property.equals(property)) return;
        var position = new Position(group, attributeId, "@created:" + createdCount++, owner, property, reader, writer, false, false);
        position.sequence = positions.size();
        position.created = true;
        writer.accept(BigDecimal.ZERO);
        position.before = BigDecimal.ZERO;
        positions.add(position);
    }

    /** The provider position a played participant selects: the endpoint whose performer exists. */
    public record Chosen(String attributeId, String objectId) { }

    private java.util.Map<String, Boolean> performers;
    private java.util.TreeSet<String> reached;

    /** A performer the call can reach; {@link #lockReached} tests them all in one order. */
    public void reach(String type, String id) {
        if (id == null) return;
        if (reached == null) reached = new java.util.TreeSet<>();
        reached.add(type + "\u0000" + id);
    }

    /** Tests (row-locks) every reached performer in sorted order, so opposite transfers never wait on each other. */
    public void lockReached() {
        if (reached == null) return;
        for (String key : reached) {
            int split = key.indexOf('\u0000');
            performer(key.substring(0, split), key.substring(split + 1));
        }
    }

    private boolean performer(String type, String id) {
        if (performers == null) performers = new java.util.HashMap<>();
        return performers.computeIfAbsent(type + "\u0000" + id, k -> exists(type, id));
    }

    /**
     * Selects the provider endpoint of a played participant: exactly one performer must exist. A member whose role has
     * one provider ({@code sole}) needs no existence test: a position not there yet is opened by the credit.
     */
    public Chosen play(String logical, boolean sole, String[] attributes, String[] ids) {
        var selected = selectPlay(logical, sole, attributes, ids);
        if (selected == null) throw new IllegalStateException("QUANTUM_PLAY_POSITION_NOT_FOUND: " + logical);
        return selected;
    }

    // The generated branch may never use this position. Keep the lock order independent of branch order.
    public Chosen selectPlay(String logical, boolean sole, String[] attributes, String[] ids) {
        Chosen selected = null;
        for (int i = 0; i < attributes.length; i++) {
            if (ids[i] == null) continue;
            String attribute = attributes[i];
            int dot = attribute.indexOf('.');
            if (!sole && !performer(dot < 0 ? attribute : attribute.substring(0, dot), ids[i])) continue;
            if (selected != null) throw new IllegalStateException("QUANTUM_PLAY_AMBIGUOUS: " + logical);
            selected = new Chosen(attribute, ids[i]);
        }
        return selected;
    }

    private record MissingPlay(Object owner, String property, String logical) { }
    private List<MissingPlay> missing;

    public void missingPlay(Object owner, String property, String logical) {
        if (positions == null) { positions = new ArrayList<>(); identities = new java.util.HashSet<>(); }
        if (missing == null) missing = new ArrayList<>();
        missing.add(new MissingPlay(owner, property, logical));
    }

    private record Staged(Position position, int precision, int scale, BigDecimal delta) { }
    private java.util.Map<String, Staged> staged;

    private boolean aliasedLeg, distinctLeg;

    /**
     * One aggregate update nets as a group. A leg between aliases cancels, but cannot constitute a transfer
     * by itself. Defer that decision until all branches and loop iterations have run.
     */
    public boolean netLeg(BigDecimal amount, Position source, Position destination) {
        com.servpp.service.transaction.QuantumConstraintProvider.check(amount != null && amount.signum() >= 0,
                "QUANTUM_TRANSFER_INVALID_AMOUNT");
        if (same(source.attributeId, source.objectId, destination.attributeId, destination.objectId)) {
            aliasedLeg = true;
            return false;
        }
        if (amount.signum() == 0) return false;
        distinctLeg = true;
        return true;
    }

    private void checkAggregate() {
        if (aliasedLeg && !distinctLeg) throw selfTransfer();
    }

    /** A generated pushdown update nets its executed legs before applying any balance. */
    public void stageLeg(com.servpp.calc.CalcBudget budget, BigDecimal amount, Position source, int sourcePrecision, int sourceScale,
                         Position destination, int destinationPrecision, int destinationScale) {
        if (netLeg(amount, source, destination))
            stageMovement(budget, amount, source, sourcePrecision, sourceScale, destination, destinationPrecision, destinationScale);
    }

    /**
     * A standalone pushdown transfer must connect distinct positions, even for a zero amount.
     */
    public void stage(com.servpp.calc.CalcBudget budget, BigDecimal amount, Position source, int sourcePrecision, int sourceScale,
                      Position destination, int destinationPrecision, int destinationScale) {
        com.servpp.service.transaction.QuantumConstraintProvider.check(amount != null && amount.signum() >= 0,
                "QUANTUM_TRANSFER_INVALID_AMOUNT");
        requireDistinct(source.attributeId, source.objectId, destination.attributeId, destination.objectId);
        if (amount.signum() == 0) return;
        stageMovement(budget, amount, source, sourcePrecision, sourceScale, destination, destinationPrecision, destinationScale);
    }

    private void stageMovement(com.servpp.calc.CalcBudget budget, BigDecimal amount, Position source, int sourcePrecision, int sourceScale,
                               Position destination, int destinationPrecision, int destinationScale) {
        budget.transfer();
        com.servpp.calc.CalcNumbers.storage(amount, sourcePrecision, sourceScale, true);
        com.servpp.calc.CalcNumbers.storage(amount, destinationPrecision, destinationScale, true);
        if (staged == null) staged = new java.util.LinkedHashMap<>();
        staged.merge(source.attributeId + "\u0000" + source.objectId, new Staged(source, sourcePrecision, sourceScale, amount.negate()),
                (previous, next) -> new Staged(previous.position(), previous.precision(), previous.scale(), previous.delta().add(next.delta())));
        staged.merge(destination.attributeId + "\u0000" + destination.objectId, new Staged(destination, destinationPrecision,
                destinationScale, amount), (previous, next) -> new Staged(previous.position(), previous.precision(), previous.scale(),
                previous.delta().add(next.delta())));
    }

    /** Applies the staged movements: each position takes its lock-time balance plus its net movement. */
    public void applyStaged() {
        checkAggregate();
        if (staged == null) return;
        java.util.Map<Staged, BigDecimal> values = new java.util.LinkedHashMap<>();
        for (Staged entry : staged.values()) {
            if (entry.delta().signum() == 0) continue;
            values.put(entry, com.servpp.calc.CalcNumbers.storage(entry.position().before.add(entry.delta()), entry.precision(),
                    entry.scale(), false));
        }
        values.forEach((entry, value) -> entry.position().writer.accept(value));
        if (!values.isEmpty()) applied = true;
    }

    private boolean applied;
    private static final ThreadLocal<QuantumCall> ENVELOPE = new ThreadLocal<>();

    /** Runs another body (a test fake of the provider) inside this call; its transfers are checked against these positions. */
    public void envelope(Runnable body) {
        QuantumCall previous = ENVELOPE.get();
        ENVELOPE.set(this);
        try { body.run(); }
        finally { if (previous == null) ENVELOPE.remove(); else ENVELOPE.set(previous); }
    }

    /** The call whose envelope runs a fake body on this thread, or null. */
    public static QuantumCall enveloping() { return ENVELOPE.get(); }

    /** A transfer of an enveloped body between two participants' fields. */
    public void requireDistinct(Object source, String sourceField, Object destination, String destinationField) {
        var from = position(source, sourceField);
        var to = position(destination, destinationField);
        requireDistinct(from.attributeId, from.objectId, to.attributeId, to.objectId);
    }

    /** A transfer of the body ran. */
    public void applied() { applied = true; }

    /** Generated updates can skip journal entries when no transfer branch ran. */
    public boolean hasAppliedTransfer() { return applied; }

    /** Explicit assertion for callers that require movement. */
    public void requireApplied() {
        if (!applied) throw rejection("QUANTUM_TRANSFER_NOT_APPLIED");
    }

    public static void provision(Object owner) {
        var context = QuantumStores.lastContext();
        if (context == null) return;
        java.util.Set<Object> members = context.getOrCreateAttribute(PROVISIONED,
                () -> java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));
        members.add(owner);
    }

    private boolean provisioned(Object owner) {
        java.util.Set<Object> members = context.getAttribute(PROVISIONED);
        return members != null && members.contains(owner);
    }

    private static final String PROVISIONED = QuantumCall.class.getName() + ".provisioned";
    private static final String CREATED = QuantumCall.class.getName() + ".created";

    /** A row the body creates: collection merges keep the instance so its inserted key reaches the staged position. */
    public <T> T created(T owner) {
        java.util.Set<Object> created = context.getOrCreateAttribute(CREATED,
                () -> java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));
        created.add(owner);
        return owner;
    }

    public static boolean isCreated(Object owner) {
        TransactionContext context = QuantumStores.lastContext();
        if (context == null) return false;
        java.util.Set<Object> created = context.getAttribute(CREATED);
        return created != null && created.contains(owner);
    }

    /** Whether two endpoints select one position. */
    public static boolean same(String attributeA, String idA, String attributeB, String idB) {
        return attributeA.equals(attributeB) && idA.equals(idB);
    }

    /** The members of a collection argument, in order. */
    public static List<Object> members(Object collection) {
        if (collection == null) throw new IllegalStateException("QUANTUM_COLLECTION_REQUIRED");
        List<Object> members = new ArrayList<>();
        if (collection instanceof Iterable<?> values) values.forEach(members::add);
        else if (collection instanceof Object[] array) java.util.Collections.addAll(members, array);
        else throw new IllegalStateException("QUANTUM_COLLECTION_REQUIRED");
        for (Object member : members) if (member == null) throw new IllegalStateException("QUANTUM_PARTICIPANT_REQUIRED");
        return members;
    }

    /**
     * Locks every position in one order (attribute, then identity) so opposite transfers over the same positions never
     * wait on each other, takes the current values, opens unset positions at zero and keeps the before-values.
     */
    public void lockPositions() {
        positions.sort(java.util.Comparator.comparing((Position p) -> p.attributeId).thenComparing(p -> p.objectId));
        for (int i = 1; i < positions.size(); i++) {
            var a = positions.get(i - 1);
            var b = positions.get(i);
            if ((a.played || b.played) && same(a.attributeId, a.objectId, b.attributeId, b.objectId))
                playedAliases = true;
        }
        if (syncs()) for (Position position : positions) {
            BigDecimal value = current(position.attributeId, position.objectId, decimal(position.reader.get()));
            position.opened = value == null;
            if (value != null || position.played) position.writer.accept(value == null ? BigDecimal.ZERO : value);
        }
        for (Position position : positions) {
            position.unset = position.reader.get() == null;
            if (position.unset) position.writer.accept(BigDecimal.ZERO);
            position.before = decimal(position.reader.get());
        }
        restoreOnRollback(() -> { for (Position position : positions) position.writer.accept(position.before); });
    }

    /**
     * A-534: the value a read inside the body sees: the balance the position held when the update started, or
     * {@code current} when the row holds no position of this call (nothing of the call can have moved it).
     */
    public BigDecimal snapshot(Object owner, String property, BigDecimal current) {
        Position found = owner == null || positions == null ? null : find(owner, property);
        return found == null ? current : found.before;
    }

    /** The position a transfer endpoint selects inside the body. */
    public Position position(Object owner, String property) {
        Position found = find(owner, property);
        if (found == null && graph != null && isCreated(owner)) {
            graph.includeNew();
            found = find(owner, property);
        }
        if (found == null && missing != null) for (var absent : missing)
            if (absent.owner == owner && absent.property.equals(property))
                throw new IllegalStateException("QUANTUM_PLAY_POSITION_NOT_FOUND: " + absent.logical);
        if (found == null) throw new IllegalStateException("QUANTUM_TRANSFER_ENDPOINT_UNBOUND: " + property);
        return found;
    }

    private Position find(Object owner, String property) {
        for (Position position : positions)
            if (position.owner == owner && position.property.equals(property)) return position;
        return null;
    }

    private QuantumGraph graph;

    /**
     * A structured quantum update: the emitted visitors reach every quantum property of the argument graph (group =
     * the transaction resource); transfers between them aggregate. Only the local journal needs the graph lock.
     */
    public void graph(String group, java.util.function.Consumer<QuantumGraph> walk) {
        var adapter = QuantumStores.current().getQuantumAccessAdapter();
        boolean remote = adapter instanceof com.servpp.service.transaction.QuantumMemberStore;
        if (!remote) {
            if (!(adapter instanceof com.servpp.service.transaction.SettlementQuantumAccessAdapter settlement)
                    || !(settlement.getService() instanceof com.servpp.service.transaction.JournalQuantumSettlement journal)
                    || journal.getJournalStore() != context.getQuantumJournalStore())
                throw new IllegalStateException("STRUCTURED_QUANTUM_REQUIRES_LOCAL_JOURNAL");
            QuantumGraph.acquire(context);
        }
        aggregate = true;
        if (positions == null) { positions = new ArrayList<>(); identities = new java.util.HashSet<>(); }
        graph = new QuantumGraph(this, group, walk, context, remote || context.getQuantumJournalStore() instanceof JdbcQuantumJournalStore);
        graph.bind();
        restoreOnRollback(graph::rollback);
        try { graph.scan(false); }
        catch (RuntimeException | Error failure) {
            try { graph.rollback(); } catch (RuntimeException | Error undo) { failure.addSuppressed(undo); }
            throw failure;
        }
    }

    boolean opened(Object owner, String attribute, String id) {
        for (var position : positions)
            if (position.opened && position.owner == owner && same(position.attributeId, position.objectId, attribute, id))
                return true;
        return false;
    }

    /** A position the graph visitors reached; a row the body created opens at zero and must not exist yet. */
    void addGraph(String group, String attributeId, String objectId, Object owner, String property, Supplier<Object> reader,
                  Consumer<BigDecimal> writer, boolean created, boolean keyed) {
        if (keyed) {
            for (Position seen : positions)
                if (seen.attributeId.equals(attributeId) && seen.objectId.equals(objectId)
                        && (created || !graph.memberAlias(seen.owner, owner)))
                    throw new IllegalStateException("STRUCTURED_QUANTUM_DUPLICATE_POSITION: " + attributeId);
            if (created && store != null && !provisioned(owner) && (pendingValue(context, attributeId, objectId).isPresent()
                    || store.findCurrentValueForUpdate(attributeId, objectId).isPresent()))
                throw new IllegalStateException("STRUCTURED_QUANTUM_POSITION_ALREADY_EXISTS: " + attributeId);
        }
        var position = new Position(group, attributeId, objectId, owner, property, reader, writer, false, false);
        position.sequence = positions.size();
        if (created) position.before = BigDecimal.ZERO;
        positions.add(position);
    }

    /** Books every position in lock order. */
    public void bookPositions() {
        // Scalar role views can resolve to the same provider row. Book its combined movement once.
        if (aggregate || playedAliases) { bookAggregate(); return; }
        for (Position p : positions)
            book(p.group, p.alone ? CompositeObjectId.encode(List.of(p.group, p.objectId)) : p.group, p.attributeId, p.objectId,
                    p.owner, p.property, p.before, decimal(p.reader.get()), p.unset, p.writer);
    }

    private record Booked(QuantumConservationRecord record, String key) { }

    /** One record per position: the movements of its aliases add up; their bounds intersect. */
    private void bookAggregate() {
        checkAggregate();
        List<Position> order = new ArrayList<>(positions);
        order.sort(java.util.Comparator.comparing((Position p) -> p.attributeId).thenComparing(p -> p.objectId));
        java.util.Map<String, List<Position>> keyed = new java.util.LinkedHashMap<>();
        for (Position p : order) keyed.computeIfAbsent(p.attributeId + "\u0000" + p.objectId, k -> new ArrayList<>()).add(p);
        for (List<Position> aliases : keyed.values()) {
            aliases.sort(java.util.Comparator.comparingInt(p -> p.sequence));
            Position first = aliases.getFirst();
            BigDecimal start = first.before, delta = BigDecimal.ZERO;
            var visited = new java.util.IdentityHashMap<Object, java.util.Set<String>>();
            for (Position alias : aliases) {
                if (alias.before.compareTo(start) != 0)
                    throw new IllegalStateException("QUANTUM_POSITION_SNAPSHOT_MISMATCH: " + alias.attributeId);
                if (visited.computeIfAbsent(alias.owner, k -> new java.util.HashSet<>()).add(alias.property))
                    delta = delta.add(decimal(alias.reader.get()).subtract(start));
            }
            BigDecimal before = start, after = start.add(delta), minimum = null, maximum = null;
            boolean memberBound = false;
            for (Position alias : aliases) {
                var bound = QuantumInvocationBounds.find(alias.owner, alias.property);
                if (bound != null) {
                    memberBound |= bound.participant() instanceof com.servpp.service.repository.JdbcMembers<?>;
                    BigDecimal lower = decimalOrNull(bound.minimum()), upper = decimalOrNull(bound.maximum());
                    if (lower != null) minimum = minimum == null ? lower : minimum.max(lower);
                    if (upper != null) maximum = maximum == null ? upper : maximum.min(upper);
                }
                if (after.compareTo(decimal(alias.reader.get())) != 0) alias.writer.accept(after);
                if (!alias.created)
                    QuantumParticipantResults.register(context, alias.owner, alias.property, alias.attributeId, alias.objectId, alias.writer);
            }
            // A later removal must not mask a rejection on the locked member.
            if (memberBound && (minimum != null && after.compareTo(minimum) < 0 || maximum != null && after.compareTo(maximum) > 0))
                throw new com.servpp.service.transaction.QuantumBoundRejection(new QuantumConservationRecord(first.group,
                        first.attributeId, first.objectId, before, delta, after, minimum, maximum));
            if (after.compareTo(before) == 0 && !amountsRead) {
                if (minimum != null && after.compareTo(minimum) < 0 || maximum != null && after.compareTo(maximum) > 0)
                    throw new com.servpp.service.transaction.QuantumBoundRejection(new QuantumConservationRecord(first.group,
                            first.attributeId, first.objectId, before, BigDecimal.ZERO, after, minimum, maximum));
                continue;
            }
            if (first.created) {
                var provisional = new QuantumConservationRecord(first.group, first.attributeId, first.objectId, BigDecimal.ZERO,
                        after, after, null, null);
                ledger(context).add(new Booked(provisional, first.group));
                com.servpp.service.transaction.CreatedQuantumPositions.add(context, first.owner, first.attributeId, id ->
                        boundary.addRecord(new QuantumConservationRecord(first.group, first.attributeId, id, BigDecimal.ZERO,
                                after, after, null, null)));
                continue;
            }
            var record = new QuantumConservationRecord(first.group, first.attributeId, first.objectId, before,
                    after.subtract(before), after, minimum, maximum);
            ledger(context).add(new Booked(record, first.group));
            if (aliases.stream().anyMatch(p -> p.unset)) boundary.addOpening(first.attributeId, first.objectId);
            boundary.addRecord(record);
        }
    }

    /** Undo for the request objects: the quantum properties return to what they held before the call, on rollback. */
    public void restoreOnRollback(Runnable restore) {
        if (tx != null) tx.onRollback(restore);
        else QuantumStores.onRollback(cause -> restore.run());
    }

    /**
     * An amount that reads balances, evaluated against the balances the positions held at lock time: the rules of the
     * shared amount evaluator (not negative, at most its precision, at most the store's decimals) with its rejections.
     */
    public BigDecimal amount(BigDecimal amount) {
        amountsRead = true;
        try {
            if (amount.signum() < 0) throw new com.servpp.amount.AmountException(com.servpp.amount.AmountException.INVALID_AMOUNT,
                    "negative amount " + amount.toPlainString());
            amount = amount.signum() == 0 ? BigDecimal.ZERO : amount.stripTrailingZeros();
            if (amount.scale() < 0) amount = amount.setScale(0);
            if (amount.precision() > com.servpp.amount.AmountExpr.MAX_AMOUNT_PRECISION)
                throw new com.servpp.amount.AmountException(com.servpp.amount.AmountException.ARITHMETIC,
                        "amount exceeds " + com.servpp.amount.AmountExpr.MAX_AMOUNT_PRECISION + " digits");
            int scale = store == null ? -1 : store.amountScale();
            if (scale >= 0 && amount.scale() > scale)
                throw new com.servpp.amount.AmountException(com.servpp.amount.AmountException.SCALE, "amount "
                        + amount.toPlainString() + " has more than " + scale + " decimals; round it explicitly");
            return amount;
        } catch (com.servpp.amount.AmountException rejected) {
            var rejection = com.servpp.service.transaction.QuantumAmountRejection.of(rejected);
            SourceTransactionBoundary.markRollbackOnly(rejection);
            throw rejection;
        }
    }

    public static void requireDistinct(String attributeA, String idA, String attributeB, String idB) {
        if (same(attributeA, idA, attributeB, idB))
            throw selfTransfer();
    }

    private static IllegalStateException selfTransfer() {
        return rejection("QUANTUM_SELF_TRANSFER: both endpoints resolve to the same quantum position");
    }

    public static void check(boolean condition, String code) {
        if (!condition) throw rejection(code);
    }

    /** The records the quantum updates of a transaction booked, in booking order. */
    public static List<QuantumConservationRecord> records(TransactionContext context) {
        if (context == null) return List.of();
        List<Booked> booked = context.getAttribute(LEDGER);
        return booked == null ? List.of() : booked.stream().map(Booked::record).toList();
    }

    /** A pending (uncommitted) value of this transaction for a position: the last booked after-value. */
    public static Optional<BigDecimal> pendingValue(TransactionContext context, String attributeId, String objectId) {
        if (context == null) return Optional.empty();
        List<Booked> records = ledger(context);
        for (int i = records.size() - 1; i >= 0; i--) {
            var record = records.get(i).record();
            if (record.getAttributeId().equals(attributeId) && record.getObjectId().equals(objectId))
                return Optional.of(record.getAfterValue());
        }
        return Optional.empty();
    }

    /** The key text of a position: the value, or the global position when null or blank. */
    public static String key(Object value) {
        if (value == null) return null;
        String text = value.toString();
        return text.isBlank() ? null : text;
    }

    /** A position of a table with a platform key whose row identity is unknown: the APP binding is incomplete. */
    public static String required(String identity, String message) {
        if (identity == null) throw new IllegalStateException(message);
        return identity;
    }

    public static String keyOr(Object value, String fallback) {
        String key = key(value);
        return key == null ? fallback : key;
    }

    public static String composite(Object... values) {
        List<String> parts = new ArrayList<>(values.length);
        for (Object value : values) {
            if (value == null || value.toString().isBlank()) return null;
            parts.add(value.toString());
        }
        return parts.size() == 1 ? parts.get(0) : CompositeObjectId.encode(parts);
    }

    /** A quantum property as a decimal; unset counts as zero. */
    public static BigDecimal decimal(Object value) {
        if (value == null) return BigDecimal.ZERO;
        if (value instanceof BigDecimal decimal) return decimal;
        if (value instanceof BigInteger integer) return new BigDecimal(integer);
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)
            return BigDecimal.valueOf(((Number) value).longValue());
        if (value instanceof Number number) return BigDecimal.valueOf(number.doubleValue());
        throw new IllegalStateException("Quantum property is not a number");
    }

    private static BigDecimal decimalOrNull(Object bound) { return bound == null ? null : QuantumInvocationBounds.decimal(bound); }

    @SuppressWarnings("unchecked")
    private static List<Booked> ledger(TransactionContext context) {
        return context.getOrCreateAttribute(LEDGER, ArrayList::new);
    }

    private static IllegalStateException rejection(String code) {
        var failure = new IllegalStateException(code);
        SourceTransactionBoundary.markRollbackOnly(failure);
        return failure;
    }
}
