package com.servpp.service.transaction;

import com.servpp.service.runtime.PlayCodeTable;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import com.servpp.service.repository.CompositeObjectId;
import com.servpp.service.repository.RepositoryHydratingServiceProxy;

public class QuantumConservationParticipant extends ObjectSnapshotTransactionParticipant {
    private static final String LEDGER_ATTRIBUTE = QuantumConservationParticipant.class.getName() + ".ledger";

    private final List<QuantumAttribute> attributes = new ArrayList<>();
    private final List<CollectionAttribute> collectionAttributes = new ArrayList<>();
    public record PlayEndpoint(String attributeId, Map<String, PlayCodeTable<?>> codeTables, String... keyPaths) { }
    private record PerformerKey(String objectType, String objectId) { }
    private record PlayedAttribute(QuantumAttribute logical, List<PlayEndpoint> endpoints) { }
    private final Map<Integer, PlayedAttribute> playedAttributes = new LinkedHashMap<>();
    private final Map<QuantumAttribute, String> bookedObjectIds = new LinkedHashMap<>();
    private final java.util.Set<QuantumAttribute> unsetAtStart = new java.util.LinkedHashSet<>();
    private java.util.function.BiPredicate<String, String> mappedPerformerExists;
    private java.util.function.BiFunction<String, List<String>, java.util.Set<String>> mappedPerformersExist;
    private boolean aggregateTransfers;
    private QuantumParticipantGraph graph;
    private TransactionContext graphContext;
    private static final String GRAPH_IDS = QuantumConservationParticipant.class.getName() + ".graphIds";

    public QuantumConservationParticipant conserveParticipantGraph() {
        graph = new QuantumParticipantGraph();
        return aggregateTransfers();
    }

    public QuantumConservationParticipant trackGraphWrites() {
        graph.trackWrites = true;
        return this;
    }

    void beforeGraphWrite(Object owner, String field) {
        if (graph != null) graph.beforeWrite(owner, field);
    }

    <T> void recordGraphRemoval(List<T> values, int index, T removed) {
        if (graph != null) graph.recordRemoval(values, index, removed);
    }

    java.util.Collection<Object> graphParents(Object member) {
        return graph == null ? List.of() : graph.parents(member);
    }

    boolean checkpointRing(spp.lib.SppCollection<?> ring) {
        if (graph == null || !graph.trackWrites) return false;
        QuantumParticipantGraph.checkpointRing(graphContext, ring);
        return true;
    }

    public QuantumConservationParticipant graphType(Class<?> type, List<String> quantum, List<String> children, List<String> keys) {
        graph.define(type, quantum, children, keys);
        return this;
    }

    private void registerGraphPosition(Object owner, String id, boolean created) {
        String property = id.substring(id.indexOf('.') + 1);
        var attribute = new QuantumAttribute(getResourceId(), id, () -> readNumberProperty(owner, property),
                -1, property, owner);
        attributes.add(attribute);
        String identity;
        if (graphContext.getQuantumJournalStore() instanceof JdbcQuantumJournalStore jdbc) {
            identity = graph.objectId(owner);
            if (bookedObjectIds.entrySet().stream().anyMatch(entry ->
                    entry.getKey().attributeId().equals(id) && entry.getValue().equals(identity)))
                throw new IllegalStateException("STRUCTURED_QUANTUM_DUPLICATE_POSITION: " + id);
            if (created && (pendingValue(graphContext, id, identity).isPresent()
                    || jdbc.findCurrentValueForUpdate(id, identity).isPresent()))
                throw new IllegalStateException("STRUCTURED_QUANTUM_POSITION_ALREADY_EXISTS: " + id);
        } else {
            Map<Object, String> ids = graphContext.getOrCreateAttribute(GRAPH_IDS, java.util.IdentityHashMap::new);
            identity = ids.computeIfAbsent(owner, ignored -> "@graph:" + graphContext.getId() + ":" + ids.size());
        }
        bookedObjectIds.put(attribute, identity);
        if (created) beforeValues.add(new QuantumValue(BigDecimal.ZERO));
    }

    @Override public void rollback(TransactionContext context, Throwable cause) {
        if (graph == null) super.rollback(context, cause);
        else graph.rollback();
    }

    private final Map<QuantumAttribute, String> createdIds = new LinkedHashMap<>();
    /** APP {@code attribute X.q account X.key;}: the business account field of a position, read directly. */
    private Map<QuantumAttribute, String> accountKeys = Map.of();
    /** Identities resolved from the call arguments during one execution; key facts do not change inside a quantum update. */
    private final Map<QuantumAttribute, String> resolvedObjectIds = new java.util.HashMap<>();
    private int scalarAttributeCount;
    private List<QuantumValue> beforeValues = List.of();
    private Object[] arguments = new Object[0];
    private com.servpp.service.runtime.LocalDomainServices.RoleArgument[] roleBindings =
            new com.servpp.service.runtime.LocalDomainServices.RoleArgument[0];
    private RepositoryHydratingServiceProxy.RoleIdentityResolver roleIdentityResolver =
            RepositoryHydratingServiceProxy.RoleIdentityResolver.none();
    private ObjectIdentityResolver objectIdentityResolver = ObjectIdentityResolver.none();

    public QuantumConservationParticipant(String resourceId) {
        super(resourceId);
    }

    public QuantumConservationParticipant aggregateTransfers() {
        aggregateTransfers = true;
        return this;
    }

    boolean aggregatesTransfers() {
        return aggregateTransfers;
    }

    public static List<QuantumConservationRecord> getRecords(TransactionContext context) {
        if (context == null) {
            return List.of();
        }
        return context.getOrCreateAttribute(LEDGER_ATTRIBUTE, ConservationLedger::new).records();
    }

    static Optional<BigDecimal> pendingValue(TransactionContext context, String attributeId, String objectId) {
        return getRecords(context).stream()
                .filter(record -> record.getAttributeId().equals(attributeId) && record.getObjectId().equals(objectId))
                .reduce((previous, next) -> next).map(QuantumConservationRecord::getAfterValue);
    }

    public QuantumConservationParticipant conserve(String groupId, String attributeId, Supplier<? extends Number> reader) {
        attributes.add(new QuantumAttribute(groupId, attributeId, reader, -1, null, null));
        scalarAttributeCount++;
        return this;
    }

    public QuantumConservationParticipant conserveArgument(int argumentIndex, String groupId, String attributeId,
                                                           String propertyName) {
        attributes.add(new QuantumAttribute(groupId, attributeId,
                () -> readNumberProperty(propertyOwner(arguments[argumentIndex], propertyName),
                        actualProperty(argumentIndex, propertyName)),
                argumentIndex, propertyName, null));
        scalarAttributeCount++;
        return this;
    }

    /**
     * APP key {@code attribute Owner.quantity account Owner.field;}: the business account of the attribute added last
     * is the declared field of its owner (no role-identity resolution; the field is the account's business key, and
     * the technical layer maps it to the technical account number).
     */
    public QuantumConservationParticipant accountKey(String property) {
        if (accountKeys.isEmpty()) accountKeys = new java.util.IdentityHashMap<>();
        accountKeys.put(attributes.get(attributes.size() - 1), Objects.requireNonNull(property, "property"));
        return this;
    }

    public QuantumConservationParticipant conservePlayedArgument(int argumentIndex, String groupId,
            String logicalId, String propertyName, PlayEndpoint... endpoints) {
        conserveArgument(argumentIndex, groupId, logicalId, propertyName);
        int index = attributes.size() - 1;
        playedAttributes.put(index, new PlayedAttribute(attributes.get(index), List.of(endpoints)));
        return this;
    }

    /**
     * Each collection member conserves its own group, without cancelling another member's deficit,
     * unless a scalar attribute shares the group: a scalar source funding several members is
     * several ordinary transfers, which the group nets as a whole (many recipients, one source).
     */
    public QuantumConservationParticipant conserveEachArgument(int argumentIndex, String groupId,
                                                               String attributeId, String propertyName) {
        collectionAttributes.add(new CollectionAttribute(argumentIndex, groupId, attributeId, propertyName, null));
        return this;
    }

    /**
     * A collection of roles whose player owns the conserved attribute: every member books the position of its own
     * player, selected like a scalar played argument. Two such collections of one player, or two members of one
     * player collection, form one conserved group netted as a whole.
     */
    public QuantumConservationParticipant conservePlayedEachArgument(int argumentIndex, String groupId,
            String logicalId, String propertyName, PlayEndpoint... endpoints) {
        collectionAttributes.add(new CollectionAttribute(argumentIndex, groupId, logicalId, propertyName, List.of(endpoints)));
        return this;
    }

    public QuantumConservationParticipant resolveRoleIdentities(
            RepositoryHydratingServiceProxy.RoleIdentityResolver roleIdentityResolver) {
        this.roleIdentityResolver = roleIdentityResolver == null
                ? RepositoryHydratingServiceProxy.RoleIdentityResolver.none()
                : roleIdentityResolver;
        return this;
    }

    public QuantumConservationParticipant resolveObjectIdentities(ObjectIdentityResolver objectIdentityResolver) {
        this.objectIdentityResolver = objectIdentityResolver == null
                ? ObjectIdentityResolver.none()
                : objectIdentityResolver;
        return this;
    }

    public QuantumConservationParticipant resolveMappedPerformers(
            java.util.function.BiPredicate<String, String> existsForUpdate) {
        this.mappedPerformerExists = Objects.requireNonNull(existsForUpdate);
        return this;
    }

    /** Answers the existence of several performers of one type at once (null: ask one at a time). */
    public QuantumConservationParticipant resolveMappedPerformersTogether(
            java.util.function.BiFunction<String, List<String>, java.util.Set<String>> existTogether) {
        this.mappedPerformersExist = existTogether;
        return this;
    }

    /** Several positions to test: one existence statement per performer type, locking in key order. */
    private void prefetchPerformers(Map<PerformerKey, Boolean> performers) {
        if (mappedPerformersExist == null || mappedPerformerExists == null) return;
        java.util.TreeSet<PerformerKey> keys = new java.util.TreeSet<>(java.util.Comparator
                .comparing(PerformerKey::objectType).thenComparing(PerformerKey::objectId));
        for (PlayedAttribute played : playedAttributes.values()) {
            if (played.logical().collectionMember() != null && played.endpoints().size() == 1) continue;
            for (var endpoint : played.endpoints()) {
                String id = mappedObjectId(participant(played.logical()), endpoint);
                if (id == null) continue;
                var key = new PerformerKey(objectType(endpoint.attributeId()), id);
                if (!performers.containsKey(key)) keys.add(key);
            }
        }
        if (keys.size() < 2) return;
        Map<String, List<String>> byType = new java.util.TreeMap<>();
        for (PerformerKey key : keys) byType.computeIfAbsent(key.objectType(), type -> new ArrayList<>()).add(key.objectId());
        for (var entry : byType.entrySet()) {
            if (entry.getValue().size() < 2) continue;
            var found = mappedPerformersExist.apply(entry.getKey(), entry.getValue());
            if (found == null) continue;
            for (String id : entry.getValue()) performers.put(new PerformerKey(entry.getKey(), id), found.contains(id));
        }
    }

    @Override
    public void setArguments(Object[] arguments) {
        super.setArguments(arguments);
        this.arguments = arguments == null ? new Object[0] : arguments;
        var bindings = com.servpp.service.runtime.RoleArgumentBindings.current();
        this.roleBindings = bindings == null ? new com.servpp.service.runtime.LocalDomainServices.RoleArgument[0] : bindings;
    }

    /** The call passes a role where the service expects its player: facts are read and written through the role. */
    private com.servpp.service.runtime.LocalDomainServices.RoleArgument roleBinding(int argumentIndex) {
        return argumentIndex >= 0 && argumentIndex < roleBindings.length ? roleBindings[argumentIndex] : null;
    }

    private String actualProperty(int argumentIndex, String property) {
        if (property == null) return null;
        int separator = property.lastIndexOf('.');
        if (separator >= 0) return property.substring(separator + 1);
        var binding = roleBinding(argumentIndex);
        String actual = binding == null ? null : binding.fields().get(property);
        return actual == null ? property : actual;
    }

    @Override
    public void beforeExecute(TransactionContext context) {
        bookedObjectIds.clear();
        createdIds.clear();
        resolvedObjectIds.clear();
        if (graph != null) {
            if (!QuantumTransferExecution.usesLocalJournal(context.getQuantumJournalStore()))
                throw new IllegalStateException("STRUCTURED_QUANTUM_REQUIRES_LOCAL_JOURNAL");
            QuantumParticipantGraph.acquire(context);
            graphContext = context;
            attributes.clear();
            try {
                graph.snapshot(arguments, (owner, id) -> registerGraphPosition(owner, id, false));
                QuantumTransferExecution.bind(this);
                syncCurrentValuesFromStore(context);
                zeroUnsetQuantumProperties();
                beforeValues = new ArrayList<>(readValues());
            } catch (RuntimeException | Error failure) {
                try { graph.rollback(); }
                catch (RuntimeException | Error rollback) { failure.addSuppressed(rollback); }
                throw failure;
            }
            return;
        }
        Map<PerformerKey, Boolean> performers = new LinkedHashMap<>();
        lockPerformers(performers);
        expandCollectionAttributes(performers);
        prefetchPerformers(performers);
        playedAttributes.forEach((index, played) -> selectPerformer(index, played, performers));
        QuantumTransferExecution.bind(this);
        syncCurrentValuesFromStore(context);
        zeroUnsetQuantumProperties();
        super.beforeExecute(context);
        beforeValues = new ArrayList<>(readValues());
    }

    @Override
    public void afterExecute(TransactionContext context) {
        if (graph == null) super.afterExecute(context);
        ConservationLedger ledger = context.getOrCreateAttribute(LEDGER_ATTRIBUTE, ConservationLedger::new);
        List<QuantumValue> afterValues = readValues();
        var amounts = QuantumTransferExecution.takeAmounts();
        if (aggregateTransfers) {
            bookAggregate(context, ledger, amounts, afterValues);
            return;
        }
        Map<Integer, BigDecimal> evaluated = evaluateAmounts(context, amounts, afterValues);
        java.util.Set<String> sharedGroups = wholeGroups();
        for (int i : lockOrder()) {
            QuantumAttribute attribute = attributes.get(i);
            BigDecimal before = beforeValues.get(i).value();
            BigDecimal after = evaluated.getOrDefault(i, afterValues.get(i).value());
            if (evaluated.containsKey(i) && after.compareTo(afterValues.get(i).value()) != 0) {
                // the store's evaluation is authoritative: the participant holds what the store applied
                writeNumberProperty(participant(attribute), actualProperty(attribute.argumentIndex(), attribute.propertyName()), after);
            }
            Object participant = attribute.collectionMember() != null ? attribute.collectionMember()
                    : attribute.isArgumentProperty() ? arguments[attribute.argumentIndex()] : null;
            String actualProperty = actualProperty(attribute.argumentIndex(), attribute.propertyName());
            var bound = QuantumInvocationBounds.find(participant, actualProperty);
            QuantumConservationRecord record = ledger.add(attribute.groupId(), attribute.attributeId(),
                    objectId(attribute), before, after,
                    attribute.collectionMember() != null && !sharedGroups.contains(attribute.groupId()),
                    bound == null ? null : QuantumInvocationBounds.decimal(bound.minimum()),
                    bound == null ? null : QuantumInvocationBounds.decimal(bound.maximum()));
            QuantumParticipantResults.register(context, participant, actualProperty, attribute.attributeId(), objectId(attribute),
                    value -> writeNumberProperty(participant, actualProperty, value));
            QuantumEntanglementBoundary boundary = context.getQuantumEntanglementBoundary();
            if (boundary != null) {
                if (unsetAtStart.contains(attribute)) boundary.addOpening(attribute.attributeId(), objectId(attribute));
                boundary.addRecord(record);
            }
        }
    }

    void initializeGraphMember(Object owner) {
        if (graph != null)
            graph.quantumProperties(owner).forEach(property -> writeNumberProperty(owner, property, BigDecimal.ZERO));
    }

    void openCreated(Object owner, String type, String property, String group) {
        if (createdIds.keySet().stream().anyMatch(attribute ->
                participant(attribute) == owner && attribute.propertyName().equals(property))) return;
        var attribute = new QuantumAttribute(group, type + "." + property,
                () -> readNumberProperty(owner, property), -1, property, owner);
        attributes.add(attribute);
        createdIds.put(attribute, "@created:" + createdIds.size());
        writeNumberProperty(owner, property, BigDecimal.ZERO);
        beforeValues.add(new QuantumValue(BigDecimal.ZERO));
    }

    private void bookAggregate(TransactionContext context, ConservationLedger ledger,
                               List<AmountTransferSpec> amounts, List<QuantumValue> afterValues) {
        Map<AmountTransferSpec.Position, List<Integer>> positions = new LinkedHashMap<>();
        for (int index : lockOrder()) {
            var attribute = attributes.get(index);
            if (participant(attribute) == null) continue;
            var key = new AmountTransferSpec.Position(attribute.attributeId(), objectId(attribute));
            positions.computeIfAbsent(key, ignored -> new ArrayList<>()).add(index);
        }
        // evaluateAmounts looks up the first registration for each logical position.
        positions.values().forEach(aliases -> aliases.sort(Integer::compareTo));
        var combined = new ArrayList<>(afterValues);
        for (var aliases : positions.values()) {
            int first = aliases.getFirst();
            BigDecimal start = beforeValues.get(first).value();
            BigDecimal delta = BigDecimal.ZERO;
            var visited = new java.util.IdentityHashMap<Object, java.util.Set<String>>();
            for (int index : aliases) {
                var attribute = attributes.get(index);
                var properties = visited.computeIfAbsent(participant(attribute), ignored -> new java.util.HashSet<>());
                String property = actualProperty(attribute.argumentIndex(), attribute.propertyName());
                if (beforeValues.get(index).value().compareTo(start) != 0)
                    throw new IllegalStateException("QUANTUM_POSITION_SNAPSHOT_MISMATCH: " + attribute.attributeId());
                if (properties.add(property)) delta = delta.add(afterValues.get(index).value().subtract(start));
            }
            combined.set(first, new QuantumValue(start.add(delta)));
        }
        Map<Integer, BigDecimal> evaluated = evaluateAmounts(context, amounts, combined);
        var boundary = context.getQuantumEntanglementBoundary();
        for (var entry : positions.entrySet()) {
            var key = entry.getKey();
            var aliases = entry.getValue();
            int first = aliases.getFirst();
            BigDecimal before = beforeValues.get(first).value();
            BigDecimal after = evaluated.getOrDefault(first, combined.get(first).value());
            BigDecimal minimum = null, maximum = null;
            for (int index : aliases) {
                var attribute = attributes.get(index);
                Object instance = participant(attribute);
                String property = actualProperty(attribute.argumentIndex(), attribute.propertyName());
                var bound = QuantumInvocationBounds.find(instance, property);
                if (bound != null) {
                    BigDecimal lower = QuantumInvocationBounds.decimal(bound.minimum());
                    BigDecimal upper = QuantumInvocationBounds.decimal(bound.maximum());
                    if (lower != null) minimum = minimum == null ? lower : minimum.max(lower);
                    if (upper != null) maximum = maximum == null ? upper : maximum.min(upper);
                }
                if (after.compareTo(afterValues.get(index).value()) != 0)
                    writeNumberProperty(instance, property, after);
                if (!createdIds.containsKey(attribute))
                    QuantumParticipantResults.register(context, instance, property, key.attributeId(), key.objectId(),
                            value -> writeNumberProperty(instance, property, value));
            }
            var attribute = attributes.get(first);
            if (after.compareTo(before) == 0 && amounts.isEmpty()) {
                if (minimum != null && after.compareTo(minimum) < 0 || maximum != null && after.compareTo(maximum) > 0)
                    throw new QuantumBoundRejection(new QuantumConservationRecord(attribute.groupId(), key.attributeId(),
                            key.objectId(), before, BigDecimal.ZERO, after, minimum, maximum));
                continue;
            }
            if (createdIds.containsKey(attribute)) {
                var owner = participant(attribute);
                CreatedQuantumPositions.add(context, owner, key.attributeId(), id -> {
                    var record = ledger.add(attribute.groupId(), key.attributeId(), id, BigDecimal.ZERO, after,
                            false, null, null);
                    boundary.addRecord(record);
                });
                continue;
            }
            var record = ledger.add(attribute.groupId(), key.attributeId(), key.objectId(), before, after,
                    false, minimum, maximum);
            if (boundary != null) {
                if (aliases.stream().map(attributes::get).anyMatch(unsetAtStart::contains))
                    boundary.addOpening(key.attributeId(), key.objectId());
                boundary.addRecord(record);
            }
        }
    }

    /** The position a transfer endpoint or operand selects: attribute and the identity this transaction books it under. */
    AmountTransferSpec.Position positionOf(Object participant, String property) {
        QuantumAttribute attribute = endpoint(participant, property);
        return new AmountTransferSpec.Position(attribute.attributeId(), objectId(attribute));
    }

    /** The balance a position held when the entanglement was locked, before any leg of the body. */
    BigDecimal startValue(Object participant, String property) {
        QuantumAttribute attribute = endpoint(participant, property);
        for (int i = 0; i < attributes.size(); i++)
            if (attributes.get(i) == attribute) return beforeValues.get(i).value();
        throw new IllegalStateException("QUANTUM_TRANSFER_ENDPOINT_UNBOUND: " + property);
    }

    void applyCheckedValue(Object participant, String property, BigDecimal value) {
        writeNumberProperty(participant, property, value);
    }

    /**
     * Transfers whose amount depends on balances. QService evaluates them itself, so they travel with the boundary
     * and the records stay provisional until the reply. For a LOCAL journal the store evaluates them here, in its
     * locked step: the positions were locked in sorted order before the body ran, the shared evaluator reads the
     * balances they held then, and the records and the participants take the evaluated result.
     *
     * @return position index to the value it holds after the evaluated amounts, empty when the service evaluates
     */
    private Map<Integer, BigDecimal> evaluateAmounts(TransactionContext context, List<AmountTransferSpec> specs,
                                                      List<QuantumValue> afterValues) {
        if (specs.isEmpty()) return Map.of();
        if (QuantumTransferExecution.storeEvaluatesAmounts()) {
            QuantumEntanglementBoundary boundary = context.getQuantumEntanglementBoundary();
            if (boundary == null) throw new IllegalStateException("QUANTUM_TRANSFER_SETTLEMENT_REQUIRED");
            specs.forEach(boundary::addAmountTransfer);
            return Map.of();
        }
        Map<String, Integer> index = new LinkedHashMap<>();
        for (int i = 0; i < attributes.size(); i++) {
            QuantumAttribute attribute = attributes.get(i);
            if (attribute.isArgumentProperty())
                index.putIfAbsent(new AmountTransferSpec.Position(attribute.attributeId(), objectId(attribute)).key(), i);
        }
        List<com.servpp.amount.AmountResolver.Transfer> transfers = new ArrayList<>();
        for (AmountTransferSpec spec : specs) {
            Map<String, String> operands = new LinkedHashMap<>();
            spec.operands().forEach((name, position) -> operands.put(name, position.key()));
            transfers.add(new com.servpp.amount.AmountResolver.Transfer(spec.from().key(), spec.to().key(),
                    com.servpp.amount.AmountExpr.parse(spec.expr()), operands, spec.params()));
        }
        java.util.function.Function<String, BigDecimal> start = key -> {
            Integer position = index.get(key);
            return position == null ? null : beforeValues.get(position).value();
        };
        com.servpp.amount.AmountResolver.Resolution resolution;
        try {
            if (context.getQuantumJournalStore() instanceof JdbcQuantumJournalStore store) {
                resolution = createdIds.isEmpty() ? store.evaluateAmounts(context, transfers, start)
                        : com.servpp.amount.AmountResolver.resolve(transfers, start, QuantumPrefabs.local(), store.amountScale());
            } else {
                resolution = com.servpp.amount.AmountResolver.resolve(transfers, start, QuantumPrefabs.local(), -1);
            }
        } catch (com.servpp.amount.AmountException rejected) {
            var rejection = QuantumAmountRejection.of(rejected);
            SourceTransactionBoundary.markRollbackOnly(rejection);
            throw rejection;
        }
        // fixed part of a position = what the body moved in total minus what its provisional amounts moved
        Map<String, BigDecimal> provisional = new LinkedHashMap<>();
        for (AmountTransferSpec spec : specs) {
            provisional.merge(spec.from().key(), spec.provisional().negate(), BigDecimal::add);
            provisional.merge(spec.to().key(), spec.provisional(), BigDecimal::add);
        }
        Map<Integer, BigDecimal> result = new LinkedHashMap<>();
        for (Map.Entry<String, BigDecimal> touched : provisional.entrySet()) {
            int position = index.get(touched.getKey());
            BigDecimal before = beforeValues.get(position).value();
            BigDecimal fixed = afterValues.get(position).value().subtract(before).subtract(touched.getValue());
            result.put(position, before.add(fixed).add(resolution.deltas().getOrDefault(touched.getKey(), BigDecimal.ZERO)));
        }
        return result;
    }

    @Override
    public void commit(TransactionContext context) {
        super.commit(context);
        ConservationLedger ledger = context.getOrCreateAttribute(LEDGER_ATTRIBUTE, ConservationLedger::new);
        ledger.validate();
    }

    /**
     * The existence test of a played position locks its row. Test every position the call can reach in one
     * order, whatever the loop visits first, so opposite transfers over the same positions cannot deadlock.
     */
    private void lockPerformers(Map<PerformerKey, Boolean> performers) {
        if (collectionAttributes.stream().noneMatch(definition -> definition.endpoints() != null && definition.endpoints().size() > 1)) return;
        if (mappedPerformerExists == null) throw new IllegalStateException("QUANTUM_PLAY_LOOKUP_UNAVAILABLE");
        java.util.TreeSet<PerformerKey> reachable = new java.util.TreeSet<>(java.util.Comparator
                .comparing(PerformerKey::objectType).thenComparing(PerformerKey::objectId));
        playedAttributes.values().forEach(played -> collectPerformers(participant(played.logical()), played.endpoints(), reachable));
        for (CollectionAttribute definition : collectionAttributes) {
            if (definition.endpoints() == null || definition.endpoints().size() == 1) continue;
            for (Object member : members(arguments[definition.argumentIndex()]))
                if (member != null) collectPerformers(member, definition.endpoints(), reachable);
        }
        for (PerformerKey key : reachable)
            performers.computeIfAbsent(key, candidate -> mappedPerformerExists.test(candidate.objectType(), candidate.objectId()));
    }

    private void collectPerformers(Object participant, List<PlayEndpoint> endpoints, java.util.Set<PerformerKey> reachable) {
        if (participant == null) return;
        for (PlayEndpoint endpoint : endpoints) {
            String id = mappedObjectId(participant, endpoint);
            if (id != null) reachable.add(new PerformerKey(objectType(endpoint.attributeId()), id));
        }
    }

    private static List<Object> members(Object collection) {
        List<Object> members = new ArrayList<>();
        if (collection instanceof Iterable<?> values) values.forEach(members::add);
        else if (collection != null && collection.getClass().isArray())
            for (int i = 0; i < java.lang.reflect.Array.getLength(collection); i++)
                members.add(java.lang.reflect.Array.get(collection, i));
        return members;
    }

    private void expandCollectionAttributes(Map<PerformerKey, Boolean> performers) {
        attributes.subList(scalarAttributeCount, attributes.size()).clear();
        java.util.Set<String> identities = new java.util.HashSet<>();
        for (CollectionAttribute definition : collectionAttributes) {
            Object collection = arguments[definition.argumentIndex()];
            if (collection == null) throw new IllegalStateException("QUANTUM_COLLECTION_REQUIRED");
            List<Object> members = new ArrayList<>();
            if (collection instanceof Iterable<?> values) values.forEach(members::add);
            else if (collection.getClass().isArray()) {
                for (int i = 0; i < java.lang.reflect.Array.getLength(collection); i++)
                    members.add(java.lang.reflect.Array.get(collection, i));
            } else throw new IllegalStateException("QUANTUM_COLLECTION_REQUIRED");
            for (Object member : members) {
                if (member == null) throw new IllegalStateException("QUANTUM_PARTICIPANT_REQUIRED");
                Object owner = propertyOwner(member, definition.propertyName());
                if (owner == null && aggregateTransfers) continue;
                QuantumAttribute attribute = new QuantumAttribute(definition.groupId(), definition.attributeId(),
                        () -> readNumberProperty(owner, actualProperty(definition.argumentIndex(), definition.propertyName())),
                        definition.argumentIndex(), definition.propertyName(), member);
                String identity;
                if (definition.endpoints() != null) {
                    var chosen = choosePerformer(attribute, definition.endpoints(), performers);
                    attribute = chosen.attribute();
                    identity = chosen.objectId();
                    bookedObjectIds.put(attribute, identity);
                } else identity = objectId(attribute);
                // One position is one object: a position reached twice would be two diverging copies.
                if (JdbcQuantumJournalStore.DEFAULT_OBJECT_ID.equals(identity)
                        || !aggregateTransfers && !identities.add(attribute.attributeId() + "\u0000" + identity))
                    throw new IllegalStateException("QUANTUM_COLLECTION_IDENTITY_REQUIRED_OR_DUPLICATED");
                attributes.add(attribute);
            }
        }
    }

    /** A collection group is netted as a whole unless its members each carry several attributes of their own. */
    private java.util.Set<String> wholeGroups() {
        java.util.Set<String> whole = new java.util.HashSet<>();
        for (QuantumAttribute scalar : attributes.subList(0, scalarAttributeCount)) whole.add(scalar.groupId());
        Map<String, java.util.Set<Integer>> arguments = new LinkedHashMap<>();
        Map<String, java.util.Set<String>> ids = new LinkedHashMap<>();
        for (CollectionAttribute definition : collectionAttributes) {
            arguments.computeIfAbsent(definition.groupId(), key -> new java.util.HashSet<>()).add(definition.argumentIndex());
            ids.computeIfAbsent(definition.groupId(), key -> new java.util.HashSet<>()).add(definition.attributeId());
        }
        arguments.forEach((group, indices) -> {
            if (indices.size() > 1 || ids.get(group).size() == 1) whole.add(group);
        });
        return whole;
    }

    /**
     * With collections the lock order is every position by attribute then identity, whatever the loop visits first,
     * so two transactions moving between the same positions in opposite directions never wait on each other.
     */
    private List<Integer> lockOrder() {
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < attributes.size(); i++) order.add(i);
        if (collectionAttributes.isEmpty() && graph == null) return order;
        Map<Integer, String> ids = new java.util.HashMap<>();
        for (int i = 0; i < attributes.size(); i++) ids.put(i, attributes.get(i).isArgumentProperty() ? objectId(attributes.get(i)) : "");
        order.sort(java.util.Comparator.<Integer, String>comparing(i -> attributes.get(i).attributeId())
                .thenComparing(ids::get));
        return order;
    }

    private Object participant(QuantumAttribute attribute) {
        Object root = attribute.collectionMember() != null ? attribute.collectionMember() : arguments[attribute.argumentIndex()];
        return propertyOwner(root, attribute.propertyName());
    }

    private static Object propertyOwner(Object root, String path) {
        int separator = path.lastIndexOf('.');
        return root == null || separator < 0 ? root
                : com.servpp.service.repository.ObjectPropertyAccess.read(root, path.substring(0, separator));
    }

    boolean samePosition(Object source, String sourceField, Object destination, String destinationField) {
        QuantumAttribute from = endpoint(source, sourceField);
        QuantumAttribute to = endpoint(destination, destinationField);
        return from.attributeId().equals(to.attributeId()) && objectId(from).equals(objectId(to));
    }

    String traceEndpoint(Object participant, String field) {
        var position = endpoint(participant, field);
        return position.attributeId() + "[" + objectId(position) + "]";
    }

    private QuantumAttribute endpoint(Object instance, String property) {
        // A role passed where its player is expected reaches the body as a projected copy of the tracked participant.
        Object tracked = com.servpp.service.runtime.RoleArgumentAliases.original(instance);
        var endpoint = findEndpoint(instance, tracked, property);
        if (endpoint.isEmpty() && graph != null && QuantumTransferExecution.isCreated(instance)) {
            graph.includeNewMembers(arguments, (owner, id) -> registerGraphPosition(owner, id, true));
            endpoint = findEndpoint(instance, tracked, property);
        }
        return endpoint.orElseThrow(() -> new IllegalStateException("QUANTUM_TRANSFER_ENDPOINT_UNBOUND: " + property));
    }

    private Optional<QuantumAttribute> findEndpoint(Object instance, Object tracked, String property) {
        return attributes.stream().filter(attribute -> attribute.isArgumentProperty()
                && (participant(attribute) == instance || participant(attribute) == tracked)
                && attribute.propertyName().substring(attribute.propertyName().lastIndexOf('.') + 1).equals(property)).findFirst();
    }

    private List<QuantumValue> readValues() {
        List<QuantumValue> values = new ArrayList<>(attributes.size());
        for (QuantumAttribute attribute : attributes) {
            values.add(new QuantumValue(toBigDecimal(attribute.reader().get())));
        }
        return values;
    }

    private BigDecimal toBigDecimal(Number value) {
        if (value == null) {
            return BigDecimal.ZERO;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof BigInteger integer) {
            return new BigDecimal(integer);
        }
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
            return BigDecimal.valueOf(value.longValue());
        }
        return BigDecimal.valueOf(value.doubleValue());
    }

    private Number readNumberProperty(Object argument, String propertyName) {
        if (argument == null) return BigDecimal.ZERO;
        try {
            Object value = readProperty(argument, propertyName);
            if (value == null) {
                return BigDecimal.ZERO;
            }
            if (!(value instanceof Number number)) {
                throw new IllegalStateException("Quantum property " + propertyName + " is not a number");
            }
            return number;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot read quantum property " + propertyName
                    + " on " + argument.getClass().getName(), e);
        }
    }

    /**
     * A participant created by the scenario carries no value for a quantum it does not set; every store mode reads
     * that as zero (the service body adds to and subtracts from the value, which must exist).
     */
    private void zeroUnsetQuantumProperties() {
        unsetAtStart.clear();
        for (QuantumAttribute attribute : attributes) {
            Object participant = attribute.isArgumentProperty() ? participant(attribute) : null;
            if (participant == null) continue;
            String property = actualProperty(attribute.argumentIndex(), attribute.propertyName());
            try {
                if (readProperty(participant, property) == null) {
                    writeNumberProperty(participant, property, BigDecimal.ZERO);
                    unsetAtStart.add(attribute);
                }
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Cannot read quantum property " + property
                        + " on " + participant.getClass().getName(), e);
            }
        }
    }

    private void syncCurrentValuesFromStore(TransactionContext context) {
        if (!(context.getQuantumJournalStore() instanceof JdbcQuantumJournalStore store)) {
            return;
        }
        // Only the local journal store holds the current values; a store settled elsewhere (QService) owns them
        // and returns the settled balances itself, so reading the leftover default journal is a wasted round trip.
        if (!DefaultTransactionManager.getInstance().getQuantumAccessAdapter().locksRepositoryRows()) {
            return;
        }
        var order = lockOrder();
        // Several positions to read and lock: one statement per attribute instead of one per position.
        java.util.Map<String, BigDecimal> locked = java.util.Map.of();
        var toLock = new ArrayList<String[]>();
        for (int position : order) {
            QuantumAttribute attribute = attributes.get(position);
            if (!attribute.isArgumentProperty() || participant(attribute) == null) continue;
            String identity = objectId(attribute);
            if (pendingValue(context, attribute.attributeId(), identity).isEmpty())
                toLock.add(new String[]{attribute.attributeId(), identity});
        }
        if (toLock.size() > 1) locked = store.lockCurrentValues(toLock);
        for (int position : order) {
            QuantumAttribute attribute = attributes.get(position);
            if (!attribute.isArgumentProperty() || participant(attribute) == null) continue;
            String identity = objectId(attribute);
            Optional<BigDecimal> currentValue = pendingValue(context, attribute.attributeId(), identity);
            if (currentValue.isEmpty()) {
                var held = locked.get(attribute.attributeId() + '\u0000' + JdbcQuantumJournalStore.normalizeObjectId(identity));
                currentValue = held != null ? Optional.of(held)
                        : store.findOrOpenForUpdate(attribute.attributeId(), identity, heldValue(attribute));
            }
            if (bookedObjectIds.containsKey(attribute)) {
                writeNumberProperty(participant(attribute), actualProperty(attribute.argumentIndex(), attribute.propertyName()),
                        currentValue.orElse(BigDecimal.ZERO));
            } else {
                currentValue.ifPresent(value -> writeNumberProperty(participant(attribute),
                        actualProperty(attribute.argumentIndex(), attribute.propertyName()), value));
            }
        }
    }

    /** The value the participant holds for the position before the store is consulted; unset counts as zero. */
    private BigDecimal heldValue(QuantumAttribute attribute) {
        return toBigDecimal(attribute.reader().get());
    }

    private void selectPerformer(int index, PlayedAttribute played, Map<PerformerKey, Boolean> performers) {
        var chosen = choosePerformer(played.logical(), played.endpoints(), performers);
        attributes.set(index, chosen.attribute());
        bookedObjectIds.put(chosen.attribute(), chosen.objectId());
    }

    private record ChosenPerformer(QuantumAttribute attribute, String objectId) { }

    private ChosenPerformer choosePerformer(QuantumAttribute logical, List<PlayEndpoint> endpoints,
                                            Map<PerformerKey, Boolean> performers) {
        if (mappedPerformerExists == null) throw new IllegalStateException("QUANTUM_PLAY_LOOKUP_UNAVAILABLE");
        QuantumAttribute selected = null;
        String selectedId = null;
        // A member whose role has one provider needs no existence test to pick it: a position that is not there yet
        // is opened by the credit, as for members of an entity collection.
        boolean sole = logical.collectionMember() != null && endpoints.size() == 1;
        for (var endpoint : endpoints) {
            String id = mappedObjectId(participant(logical), endpoint);
            if (id == null) continue;
            var key = new PerformerKey(objectType(endpoint.attributeId()), id);
            if (!sole && !performers.computeIfAbsent(key, candidate ->
                    mappedPerformerExists.test(candidate.objectType(), candidate.objectId()))) continue;
            if (selected != null)
                throw new IllegalStateException("QUANTUM_PLAY_AMBIGUOUS: " + logical.attributeId());
            selected = new QuantumAttribute(logical.groupId(), endpoint.attributeId(), logical.reader(),
                    logical.argumentIndex(), logical.propertyName(), logical.collectionMember());
            selectedId = id;
        }
        if (selected == null)
            throw new IllegalStateException("QUANTUM_PLAY_POSITION_NOT_FOUND: " + logical.attributeId());
        return new ChosenPerformer(selected, selectedId);
    }

    private String mappedObjectId(Object participant, PlayEndpoint endpoint) {
        List<String> keys = new ArrayList<>();
        for (String path : endpoint.keyPaths()) {
            Object value = PlayCodeTable.encodeField(endpoint.codeTables(), path,
                    com.servpp.service.repository.ObjectPropertyAccess.read(participant, path));
            if (value == null || value.toString().isBlank()) return null;
            keys.add(value.toString());
        }
        return keys.size() == 1 ? keys.get(0) : CompositeObjectId.encode(keys);
    }

    private String objectId(QuantumAttribute attribute) {
        String temporary = createdIds.get(attribute);
        if (temporary != null) return temporary;
        String booked = bookedObjectIds.get(attribute);
        if (booked != null) return booked;
        String resolved = resolvedObjectIds.get(attribute);
        if (resolved != null) return resolved;
        resolved = declaredAccount(attribute);
        if (resolved == null) resolved = resolveObjectId(attribute);
        resolvedObjectIds.put(attribute, resolved);
        return resolved;
    }

    /** The declared business account of the position, or null when none is declared or the field is empty. */
    private String declaredAccount(QuantumAttribute attribute) {
        String property = accountKeys.get(attribute);
        if (property == null || !attribute.isArgumentProperty()) return null;
        Object owner = participant(attribute);
        Object value = owner == null ? null : com.servpp.service.repository.ObjectPropertyAccess.read(owner, property);
        if (value == null) return null;
        String text = value.toString();
        return text.isBlank() ? null : text;
    }

    private String resolveObjectId(QuantumAttribute attribute) {
        String objectType = objectType(attribute.attributeId());
        Object[] identityArguments = arguments;
        if (attribute.isArgumentProperty()) {
            // Keep positional rule indices and supporting facts, but isolate this endpoint from its peers.
            identityArguments = arguments.clone();
            Object instance = participant(attribute);
            var binding = roleBinding(attribute.argumentIndex());
            // The identity is the player's: a role passed for its player is resolved as that player.
            if (instance != null && binding != null && !attribute.propertyName().contains("."))
                instance = com.servpp.service.runtime.LocalDomainServices.roleFacts(instance, binding);
            identityArguments[attribute.argumentIndex()] = instance;
            for (int i = 0; i < identityArguments.length; i++) {
                Object peer = identityArguments[i];
                if (i != attribute.argumentIndex() && peer != null && instance != null
                        && instance.getClass().isInstance(peer)) identityArguments[i] = null;
            }
        }
        Optional<String> objectIdentity = objectIdentityResolver.resolve(objectType, identityArguments)
                .filter(value -> !value.isBlank());
        if (objectIdentity.isPresent()) {
            return objectIdentity.orElseThrow();
        }
        Optional<RepositoryHydratingServiceProxy.RoleIdentity> identity =
                roleIdentityResolver.resolve(objectType, identityArguments)
                        .filter(item -> item.complete() && !item.keyValues().isEmpty());
        if (identity.isEmpty()) {
            return JdbcQuantumJournalStore.DEFAULT_OBJECT_ID;
        }
        List<String> values = new ArrayList<>();
        for (Object value : identity.orElseThrow().keyValues()) {
            if (value == null || value.toString().isBlank()) {
                return JdbcQuantumJournalStore.DEFAULT_OBJECT_ID;
            }
            values.add(value.toString());
        }
        return values.size() == 1 ? values.get(0) : CompositeObjectId.encode(values);
    }

    @FunctionalInterface
    public interface ObjectIdentityResolver {
        Optional<String> resolve(String objectType, Object[] arguments);

        static ObjectIdentityResolver none() {
            return (objectType, arguments) -> Optional.empty();
        }
    }

    private String objectType(String attributeId) {
        int index = attributeId == null ? -1 : attributeId.indexOf('.');
        return index < 0 ? attributeId : attributeId.substring(0, index);
    }

    private void writeNumberProperty(Object argument, String propertyName, BigDecimal value) {
        beforeGraphWrite(argument, propertyName);
        try { writeProperty(argument, propertyName, value); }
        catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot write quantum property " + propertyName
                    + " on " + argument.getClass().getName(), e);
        }
    }

    /** Resolved property accessors per class and property; only successful lookups are kept. */
    private record Accessor(Method getter, com.servpp.service.runtime.FastAccess.Getter read, com.servpp.service.runtime.FastAccess.Setter write) { }
    private static final ClassValue<java.util.concurrent.ConcurrentHashMap<String, Accessor>> ACCESSORS = new ClassValue<>() {
        @Override protected java.util.concurrent.ConcurrentHashMap<String, Accessor> computeValue(Class<?> type) {
            return new java.util.concurrent.ConcurrentHashMap<>();
        }
    };

    private Object readProperty(Object target, String propertyName) throws ReflectiveOperationException {
        var cache = ACCESSORS.get(target.getClass());
        Accessor known = cache.get(propertyName);
        if (known != null) return known.read().get(target);
        try {
            Method getter = target.getClass().getMethod(propertyMethodName("get", propertyName));
            Accessor created = new Accessor(getter, com.servpp.service.runtime.FastAccess.getter(getter), null);
            cache.putIfAbsent(propertyName, created);
            return created.read().get(target);
        } catch (NoSuchMethodException e) {
            Field field = target.getClass().getField(propertyName);
            return field.get(target);
        }
    }

    private void writeProperty(Object target, String propertyName, BigDecimal value) throws ReflectiveOperationException {
        var cache = ACCESSORS.get(target.getClass());
        Accessor known = cache.get(propertyName);
        if (known != null && known.write() != null) {
            known.write().set(target, toPropertyValue(value, known.getter().getReturnType()));
            return;
        }
        try {
            Method getter = target.getClass().getMethod(propertyMethodName("get", propertyName));
            Method setter = target.getClass().getMethod(propertyMethodName("set", propertyName), getter.getReturnType());
            Accessor created = new Accessor(getter, com.servpp.service.runtime.FastAccess.getter(getter), com.servpp.service.runtime.FastAccess.setter(setter));
            cache.put(propertyName, created);
            created.write().set(target, toPropertyValue(value, getter.getReturnType()));
        } catch (NoSuchMethodException e) {
            Field field = target.getClass().getField(propertyName);
            field.set(target, toPropertyValue(value, field.getType()));
        }
    }

    private String propertyMethodName(String prefix, String propertyName) {
        return prefix + Character.toUpperCase(propertyName.charAt(0)) + propertyName.substring(1);
    }

    private Object toPropertyValue(BigDecimal value, Class<?> propertyType) {
        if (propertyType == BigDecimal.class) {
            return value;
        }
        if (propertyType == BigInteger.class) return value.toBigIntegerExact();
        if (propertyType == Double.class || propertyType == double.class) {
            return value.doubleValue();
        }
        if (propertyType == Float.class || propertyType == float.class) {
            return value.floatValue();
        }
        if (propertyType == Long.class || propertyType == long.class) {
            return value.longValueExact();
        }
        if (propertyType == Integer.class || propertyType == int.class) {
            return value.intValueExact();
        }
        if (propertyType == Short.class || propertyType == short.class) {
            return value.shortValueExact();
        }
        if (propertyType == Byte.class || propertyType == byte.class) {
            return value.byteValueExact();
        }
        if (Number.class.isAssignableFrom(propertyType)) {
            return value;
        }
        throw new IllegalStateException("Quantum property type " + propertyType.getName() + " is not supported");
    }

    private record QuantumAttribute(String groupId, String attributeId, Supplier<? extends Number> reader,
                                    int argumentIndex, String propertyName, Object collectionMember) {
        private QuantumAttribute {
            Objects.requireNonNull(groupId, "groupId");
            Objects.requireNonNull(attributeId, "attributeId");
            Objects.requireNonNull(reader, "reader");
        }

        private boolean isArgumentProperty() {
            return propertyName != null && (argumentIndex >= 0 || collectionMember != null);
        }

        /** An attribute is a position in this transaction; the member it wraps is mutable and may hash by value. */
        @Override public boolean equals(Object other) { return this == other; }
        @Override public int hashCode() { return System.identityHashCode(this); }
    }

    private record CollectionAttribute(int argumentIndex, String groupId, String attributeId, String propertyName,
                                       List<PlayEndpoint> endpoints) { }

    private record QuantumValue(BigDecimal value) {
    }

    private static class ConservationLedger {
        private final Map<String, BigDecimal> deltas = new LinkedHashMap<>();
        private final Map<String, Integer> counts = new LinkedHashMap<>();
        private final List<QuantumConservationRecord> records = new ArrayList<>();

        QuantumConservationRecord add(String groupId, String attributeId, String objectId,
                                      BigDecimal before, BigDecimal after, boolean perMember, BigDecimal minimum, BigDecimal maximum) {
            String conservationKey = perMember ? CompositeObjectId.encode(List.of(groupId, objectId)) : groupId;
            BigDecimal delta = after.subtract(before);
            if (QuantumConservationRecord.isConservedGroup(groupId)) {
                deltas.merge(conservationKey, delta, BigDecimal::add);
                counts.merge(conservationKey, 1, Integer::sum);
            }
            QuantumConservationRecord record =
                    new QuantumConservationRecord(groupId, attributeId, objectId, before, delta, after, minimum, maximum);
            records.add(record);
            return record;
        }

        List<QuantumConservationRecord> records() {
            return List.copyOf(records);
        }

        void validate() {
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
    }
}
