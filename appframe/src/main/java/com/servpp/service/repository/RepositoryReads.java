package com.servpp.service.repository;

import com.servpp.service.repository.RepositoryHydratingServiceProxy.HydrationRule;
import com.servpp.service.repository.RepositoryHydratingServiceProxy.RoleIdentity;
import com.servpp.service.repository.RepositoryHydratingServiceProxy.RoleIdentityResolver;
import com.servpp.service.runtime.ParticipantFacts;
import com.servpp.service.runtime.ParticipantIdentity;
import com.servpp.service.trace.ExecutionTrace;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The repository reads a generated service runs at the start of its body (NGR S3): every {@code find}/query of the
 * service's S++ scope hydrates its participant. The generator emits one {@link Plan} per read: the read's rule
 * constants, the typed key readers (getter chains on the participant), the element type of a participant collection,
 * and the typed access to a member target. No proxy, no reflection, no property lookup by name.
 */
public final class RepositoryReads {
    /** Typed access to a member target {@code @participant:i:a.b}: the owner {@code a} of the root, then {@code b} on it. */
    public record Member(Function<Object, Object> owner, Function<Object, Object> read, BiConsumer<Object, Object> write,
                         boolean collection, boolean list, Class<?> elementType, java.util.function.IntFunction<Object[]> newArray) { }

    /**
     * One emitted read: {@code keyReaders.get(i)} reads key target {@code i} of {@code rule} from its argument (null
     * for {@code @value}, {@code @singleton}, {@code @storageIdentity} and constant terms); {@code elementType} is the
     * element class when the participant argument is a collection; {@code member} is null for a whole participant.
     * A query-form read carries its generated {@code query} (SQL constants) and {@code binder} (the call's terms, or null
     * when a blank or missing input means the query is not run).
     */
    public record Plan(HydrationRule rule, List<Function<Object, Object>> keyReaders, Class<?> elementType, Member member,
                       TableQuery query, Function<Object[], Object[]> binder) {
        public Plan {
            keyReaders = keyReaders == null ? List.of() : java.util.Collections.unmodifiableList(new ArrayList<>(keyReaders));
        }

        public Plan(HydrationRule rule, List<Function<Object, Object>> keyReaders, Class<?> elementType, Member member) {
            this(rule, keyReaders, elementType, member, null, null);
        }
    }

    private final Supplier<ObjectRepository> repository;
    private final RoleIdentityResolver roleIdentityResolver;

    public RepositoryReads(Supplier<ObjectRepository> repository, RoleIdentityResolver roleIdentityResolver) {
        this.repository = repository;
        this.roleIdentityResolver = roleIdentityResolver == null ? RoleIdentityResolver.none() : roleIdentityResolver;
    }

    public ObjectRepository repository() { return repository.get(); }

    public void hydrate(com.servpp.service.technical.ReadSource source, List<Plan> plans, Object[] args) {
        if (source == null) { hydrate(plans, args); return; }
        try (var lease = com.servpp.service.technical.ReadSource.open(source, repository)) {
            new RepositoryReads(lease.repository(), roleIdentityResolver).hydrate(plans, args);
        }
    }

    /** Runs the reads of a service body in declaration order. */
    public void hydrate(List<Plan> plans, Object[] args) {
        for (Plan plan : plans) hydrateParticipant(plan, args);
    }

    private void hydrateParticipant(Plan plan, Object[] args) {
        HydrationRule rule = plan.rule();
        String[] path = rule.responseMethodName().substring("@participant:".length()).split(":", 2);
        int rootIndex = Integer.parseInt(path[0]);
        Object root = argument(args, rootIndex);
        if (root == null) throw new IllegalStateException("PARTICIPANT_INSTANCE_REQUIRED");
        Member member = plan.member();
        Object owner = root, target = root;
        if (member != null) {
            owner = member.owner().apply(root);
            if (owner == null) throw new IllegalStateException("QUERY_PARTICIPANT_OWNER_REQUIRED");
            target = member.read().apply(owner);
        }
        if (rule.queryForm()) {
            hydrateQueryParticipant(plan, args, owner, target);
            return;
        }
        if (member == null && target instanceof List<?> collection && rule.objectIdPath() != null
                && rule.keyTargets().stream().allMatch(key -> key.argumentIndex() == rootIndex)) {
            List<Object> ordered = new ArrayList<>();
            for (Object item : collection) {
                Object[] rowArgs = args.clone(); rowArgs[rootIndex] = item;
                if (missingDefaultKey(plan, rowArgs)) ParticipantIdentity.confirm(item, false);
                else ordered.add(item);
            }
            ordered.sort(Comparator.comparing(item -> {
                Object[] rowArgs = args.clone(); rowArgs[rootIndex] = item;
                return hydrationObjectId(keyValues(plan, rowArgs));
            }));
            for (Object item : ordered) {
                Object[] rowArgs = args.clone(); rowArgs[rootIndex] = item;
                hydrateParticipant(plan, rowArgs);
            }
            ParticipantIdentity.confirm(collection,
                    !collection.isEmpty() && collection.stream().allMatch(ParticipantIdentity::isIdentified));
            return;
        }
        UniqueRead unique = UniqueRead.forTarget(target);
        if (unique != null && !unique.primaryKeyCovered) {
            var repository = this.repository.get();
            var found = repository.findUniqueBy(rule.objectType(), unique.paths, unique.values,
                    readType(rule, target.getClass()), unique.rejectionCode, rule.readLocked());
            ExecutionTrace.query(rule.objectType(), unique.values, found.isPresent() ? 1 : 0);
            ParticipantIdentity.confirm(target, found.isPresent());
            unique.recordMatch(found.isPresent());
            if (found.isEmpty()) repository.prepareUnidentifiedParticipant(rule.objectType(), target);
            else {
                Object row = projectRow(rule, found.orElseThrow(), target.getClass());
                applyParticipant(rule, target, row, RepositoryParticipantSnapshots.objectIdentity(row, rule.objectType()).orElseThrow());
            }
            return;
        }
        if (missingDefaultKey(plan, args)) {
            ExecutionTrace.query(rule.objectType(), List.of(), 0);
            if (unique != null) unique.recordMatch(false);
            ParticipantIdentity.confirm(target, false);
            return;
        }
        List<Object> readKeys = keyValues(plan, args);
        if (member == null && target instanceof List<?> collection) {
            if (rule.optional()) throw new IllegalStateException("REPOSITORY_SCALAR_QUERY_REQUIRED");
            var values = queryCollectionValues(plan, readKeys.get(0), args, elementType(plan));
            ParticipantFacts.hydrateCollection(collection, values);
            ParticipantIdentity.confirmFacts(collection);
            collection.forEach(RepositoryParticipantSnapshots::remember);
            return;
        }
        if (member != null && member.collection()) {
            var values = queryCollectionValues(plan, readKeys.get(0), args, member.elementType());
            if (member.list()) {
                if (target == null) { target = new ArrayList<>(); member.write().accept(owner, target); }
                ParticipantFacts.hydrateCollection((List<?>) target, values);
            } else {
                target = array(member, values);
                member.write().accept(owner, target);
            }
            ParticipantIdentity.confirm(owner, true);
            ParticipantIdentity.confirmFacts(target);
            remember(target);
            return;
        }
        if (target == null) throw new IllegalStateException("QUERY_PARTICIPANT_INSTANCE_REQUIRED");
        String id = hydrationObjectId(readKeys);
        Optional<?> found;
        boolean predicate = "APP_DDL_NAMED_INDEX".equals(rule.sourceHint())
                || (!rule.appDdlInferred() && !usesRoleParticipantIdentity(rule) && !"@singleton".equals(rule.objectIdPath()));
        if (predicate) {
            // Explicit predicates are filters, even when their value happens to equal another row's ID.
            var matches = queryCollectionValues(plan, readKeys.get(0), args, target.getClass());
            if (matches.size() > 1) throw new IllegalStateException("REPOSITORY_SCALAR_QUERY_AMBIGUOUS");
            found = matches.isEmpty() ? Optional.empty() : Optional.of(matches.get(0));
        } else {
            Class<?> valueType = readType(rule, target.getClass());
            Class<?> targetType = target.getClass();
            found = (rule.readLocked() ? repository.get().findForUpdate(rule.objectType(), id, valueType)
                    : repository.get().find(rule.objectType(), id, valueType))
                    .map(row -> projectRow(rule, row, targetType));
            ExecutionTrace.query(rule.objectType(), readKeys, found.isPresent() ? 1 : 0);
        }
        if (unique != null) {
            found = found.filter(unique::matches);
            unique.recordMatch(found.isPresent());
        }
        ParticipantIdentity.confirm(target, found.isPresent());
        if (found.isEmpty() && predicate) repository.get().prepareUnidentifiedParticipant(rule.objectType(), target);
        if (found.isPresent()) applyParticipant(rule, target, found.get(), id);
    }

    private void hydrateQueryParticipant(Plan plan, Object[] args, Object owner, Object target) {
        HydrationRule rule = plan.rule();
        Member member = plan.member();
        if (member == null && target instanceof List<?> collection) {
            hydrateQueryCollection(collection, queryCollectionValues(plan, null, args, elementType(plan)));
            return;
        }
        if (member != null && member.collection()) {
            var rows = queryCollectionValues(plan, null, args, member.elementType());
            if (member.list()) {
                if (target == null) {
                    target = new ArrayList<>();
                    member.write().accept(owner, target);
                }
                hydrateQueryCollection((List<?>) target, rows);
            } else {
                var array = array(member, rows);
                member.write().accept(owner, array);
                ParticipantIdentity.confirmFacts(array);
                remember(array);
            }
            ParticipantIdentity.confirm(owner, true);
            return;
        }
        if (target == null) throw new IllegalStateException("QUERY_PARTICIPANT_INSTANCE_REQUIRED");
        UniqueRead unique = UniqueRead.forTarget(target);
        var bound = plan.binder().apply(args);
        var rows = queryRows(plan, bound, target.getClass());
        if (rows.size() > 1) throw new IllegalStateException("REPOSITORY_SCALAR_QUERY_AMBIGUOUS");
        Object row = rows.isEmpty() ? null : rows.getFirst();
        if (unique != null) {
            if (row != null && !unique.matches(row)) row = null;
            unique.recordMatch(row != null);
        }
        ParticipantIdentity.confirm(target, row != null);
        if (row != null) applyParticipant(rule, target, row, null);
        else if (bound != null) repository.get().prepareUnidentifiedParticipant(rule.objectType(), target);
    }

    private static void hydrateQueryCollection(List<?> collection, List<?> rows) {
        ParticipantFacts.hydrateCollection(collection, rows);
        ParticipantIdentity.confirmFacts(collection);
        collection.forEach(RepositoryParticipantSnapshots::remember);
    }

    private static void remember(Object target) {
        if (target instanceof Iterable<?> items) items.forEach(RepositoryParticipantSnapshots::remember);
        else if (target instanceof Object[] items) for (Object item : items) RepositoryParticipantSnapshots.remember(item);
    }

    private static Object[] array(Member member, List<?> values) {
        Object[] array = member.newArray().apply(values.size());
        for (int i = 0; i < values.size(); i++) array[i] = values.get(i);
        return array;
    }

    private void applyParticipant(HydrationRule rule, Object target, Object row, String id) {
        ParticipantFacts.hydrate(target, row);
        RepositoryParticipantSnapshots.transfer(row, target);
        ParticipantIdentity.confirmFacts(target);
        String readId = RepositoryParticipantSnapshots.objectIdentity(row, rule.objectType()).orElse(id);
        var repository = this.repository.get();
        if (repository instanceof JdbcObjectRepository jdbc && jdbc.mapped(rule.objectType()))
            RepositoryParticipantSnapshots.remember(target);
        else if (readId != null) RepositoryParticipantSnapshots.remember(target, repository, rule.objectType(), readId);
    }

    private static Class<?> elementType(Plan plan) {
        if (plan.elementType() == null) throw new IllegalStateException("QUERY_COLLECTION_ELEMENT_TYPE_REQUIRED");
        return plan.elementType();
    }

    private static Class<?> readType(HydrationRule rule, Class<?> targetType) {
        return rule.resultProjection() == null ? targetType : rule.resultProjection().rowType();
    }

    private static Object projectRow(HydrationRule rule, Object row, Class<?> targetType) {
        return rule.resultProjection() == null ? row
                : com.servpp.service.runtime.LocalDomainServices.projectRole(row, targetType, rule.resultProjection().fields());
    }

    // ----- keys

    private static String hydrationObjectId(List<Object> keys) {
        return keys.size() == 1 ? keys.getFirst().toString() : CompositeObjectId.encode(keys);
    }

    private boolean missingDefaultKey(Plan plan, Object[] args) {
        HydrationRule rule = plan.rule();
        if (!rule.appDdlInferred() || roleIdentity(rule, args).isPresent()) return false;
        for (int i = 0; i < rule.keyTargets().size(); i++) {
            var key = rule.keyTargets().get(i);
            if ("@singleton".equals(key.objectIdPath())) continue;
            Object source = argument(args, key.argumentIndex());
            Object value = "@storageIdentity".equals(key.objectIdPath())
                    ? RepositoryParticipantSnapshots.objectIdentity(source, key.objectType()).orElse(null)
                    : read(plan, i, source);
            if (key.blankKey() != null && key.blankKey().matches(value)) continue;
            if (value == null || (value.toString().isBlank() && !BlankReadKeys.contains(source, key.objectIdPath()))) return true;
        }
        return false;
    }

    private List<Object> keyValues(Plan plan, Object[] args) {
        HydrationRule rule = plan.rule();
        Optional<RoleIdentity> roleIdentity = roleIdentity(rule, args);
        if (roleIdentity.isPresent()) return roleIdentity.orElseThrow().keyValues();
        List<Object> values = new ArrayList<>();
        for (int i = 0; i < rule.keyTargets().size(); i++) {
            var target = rule.keyTargets().get(i);
            var rewrite = rule.keyRewrites().get(target.repositoryObjectIdPath());
            if (rewrite == null) {
                values.add(originalKeyValue(plan, i, args));
                continue;
            }
            String rewritten = rewrite.resolve(path -> (String) originalKeyValue(plan, keyIndex(rule, path), args));
            if (rewritten == null || rewritten.isBlank())
                throw new IllegalStateException(target.repositoryObjectIdPath() + " is required for repository query");
            values.add(rewritten);
        }
        return List.copyOf(values);
    }

    private static int keyIndex(HydrationRule rule, String repositoryPath) {
        for (int i = 0; i < rule.keyTargets().size(); i++)
            if (repositoryPath.equals(rule.keyTargets().get(i).repositoryObjectIdPath())) return i;
        throw new IllegalStateException("Unknown repository key " + repositoryPath);
    }

    private static Object originalKeyValue(Plan plan, int index, Object[] args) {
        var target = plan.rule().keyTargets().get(index);
        Object source = argument(args, target.argumentIndex());
        if ("@storageIdentity".equals(target.objectIdPath()))
            return RepositoryParticipantSnapshots.objectIdentity(source, target.objectType())
                    .orElseThrow(() -> new IllegalStateException("PERSISTENCE_READ_IDENTITY_REQUIRED"));
        String path = target.objectIdPath();
        if ("@singleton".equals(path)) return "singleton";
        Object resolved = read(plan, index, source);
        var blankKey = target.blankKey();
        if (blankKey != null && blankKey.matches(resolved)) return blankKey.canonical();
        if (resolved == null || (resolved.toString().isBlank() && !BlankReadKeys.contains(source, path)))
            throw new IllegalStateException(path + " is required for repository query");
        return resolved;
    }

    /** The key value of target {@code index} on its source, through the emitted reader. */
    private static Object read(Plan plan, int index, Object source) {
        if (source == null) return null;
        var reader = index < plan.keyReaders().size() ? plan.keyReaders().get(index) : null;
        if (reader == null) throw new IllegalStateException("REPOSITORY_KEY_READER_REQUIRED: " + plan.rule().keyTargets().get(index).objectIdPath());
        return reader.apply(source);
    }

    private Optional<RoleIdentity> roleIdentity(HydrationRule rule, Object[] args) {
        if (!usesRoleParticipantIdentity(rule)) return Optional.empty();
        return roleIdentityResolver.resolve(rule.objectType(), args)
                .filter(identity -> identity.complete() && identity.keyValues().size() == rule.keyTargets().size());
    }

    private static boolean usesRoleParticipantIdentity(HydrationRule rule) {
        String sourceHint = rule.sourceHint();
        return "APP_DDL_ROLE_TAKE".equals(sourceHint) || "APP_DDL_ROLE_TAKE_PRIMARY_KEY".equals(sourceHint);
    }

    private static Object argument(Object[] args, int index) {
        if (args == null || args.length <= index || args[index] == null)
            throw new IllegalStateException("Argument " + index + " is required for repository query");
        return args[index];
    }

    // ----- collection reads and query forms

    private List<?> queryCollectionValues(Plan plan, Object keyValue, Object[] args, Class<?> valueType) {
        HydrationRule rule = plan.rule();
        if (rule.queryForm()) return queryRows(plan, plan.binder().apply(args), valueType);
        Class<?> readType = readType(rule, valueType);
        if (rule.keyTargets().size() == 1) {
            var firstKey = rule.firstKey();
            var rows = rule.readLocked()
                    ? repository.get().findByForUpdate(rule.objectType(), List.of(firstKey.repositoryObjectIdPath()), List.of(keyValue), readType)
                    : repository.get().findBy(rule.objectType(), firstKey.repositoryObjectIdPath(), keyValue, readType);
            ExecutionTrace.query(rule.objectType(), List.of(keyValue), rows.size());
            return projectRows(rule, rows, valueType);
        }
        List<String> repositoryPaths = new ArrayList<>();
        List<Object> keyValues = new ArrayList<>();
        List<Object> all = null;
        for (int i = 0; i < rule.keyTargets().size(); i++) {
            repositoryPaths.add(rule.keyTargets().get(i).repositoryObjectIdPath());
            if (i == 0) keyValues.add(keyValue);
            else {
                if (all == null) all = keyValues(plan, args);
                keyValues.add(all.get(i));
            }
        }
        var rows = rule.readLocked() ? repository.get().findByForUpdate(rule.objectType(), repositoryPaths, keyValues, readType)
                : repository.get().findBy(rule.objectType(), repositoryPaths, keyValues, readType);
        ExecutionTrace.query(rule.objectType(), keyValues, rows.size());
        return projectRows(rule, rows, valueType);
    }

    private List<?> queryRows(Plan plan, Object[] bound, Class<?> valueType) {
        HydrationRule rule = plan.rule();
        if (bound == null) {
            ExecutionTrace.query(rule.objectType(), List.of(), 0);
            return List.of();
        }
        var rows = repository.get().findWhere(rule.objectType(), plan.query(), bound, readType(rule, valueType));
        if (ExecutionTrace.enabled()) ExecutionTrace.query(rule.objectType(), TableQuery.traceKeys(bound), rows.size());
        return projectRows(rule, rows, valueType);
    }

    private static List<?> projectRows(HydrationRule rule, List<?> rows, Class<?> valueType) {
        if (rule.resultProjection() == null) return rows;
        return rows.stream().map(row -> projectRow(rule, row, valueType)).toList();
    }
}
