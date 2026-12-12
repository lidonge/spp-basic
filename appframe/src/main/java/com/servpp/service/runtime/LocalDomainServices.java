package com.servpp.service.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.Service;
import com.servpp.service.repository.BlankReadKeys;
import com.servpp.service.scenario.IExecutor;
import com.servpp.service.server.DefaultServiceContainer;
import com.servpp.service.transaction.DefaultTransactionManager;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** APP-bound local delegation to an actual generated provider, with explicit fact projection. */
public final class LocalDomainServices {
    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();
    private static final ThreadLocal<java.util.Map<Object,java.util.Map<String,Object>>> PROJECTIONS = ThreadLocal.withInitial(LocalDomainServices::newScope);
    private static java.util.Map<Object,java.util.Map<String,Object>> newScope() {
        return java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<>());
    }
    private LocalDomainServices() { }
    public static void executeScope(Runnable action) {
        var previous = PROJECTIONS.get(); PROJECTIONS.set(newScope());
        try { DomainServiceRouter.executeScope(action); } finally { PROJECTIONS.set(previous); }
    }
    public static Runnable bindScope(Runnable action) {
        var shared = PROJECTIONS.get();
        return () -> { var previous = PROJECTIONS.get(); PROJECTIONS.set(shared); try { DomainServiceRouter.executeScope(action); } finally { PROJECTIONS.set(previous); } };
    }
    /** A call-site view of a participant with a compiler-validated target-to-source fact map. */
    public record RoleArgument(Class<?> type, Class<?> sourceType, Map<String, String> fields, boolean player,
                               java.util.function.Function<Object, Object> projector) {
        public RoleArgument(Class<?> type, Class<?> sourceType, Map<String, String> fields) { this(type, sourceType, fields, false); }
        public RoleArgument(Class<?> type, Class<?> sourceType, Map<String, String> fields, boolean player) {
            this(type, sourceType, fields, player, null);
        }
    }

    public static void withRoleArguments(Object[] arguments, RoleArgument[] roles, java.util.function.Consumer<Object[]> call) {
        withRoleArguments(arguments, roles, false, call);
    }

    public static void withRoleArguments(Object[] arguments, RoleArgument[] roles, boolean query,
                                         java.util.function.Consumer<Object[]> call) {
        Object[] actual = arguments.clone();
        var original = new java.util.IdentityHashMap<Object, Object>();
        for (int index = 0; index < actual.length; index++) {
            var role = roles[index];
            if (role == null || arguments[index] == null) continue;
            if (arguments[index] instanceof List<?> list) {
                List<Object> members = new ArrayList<>();
                for (Object participant : list) members.add(projectArgument(participant, role, original));
                actual[index] = members;
            } else actual[index] = projectArgument(arguments[index], role, original);
        }
        Runnable invocation = () -> RoleArgumentAliases.run(original, () -> call.accept(actual));
        Runnable bound = carryBlankKeys(arguments, actual, roles, invocation);
        com.servpp.service.repository.TransactionQueryReads.project(arguments, actual, bound);
        for (int index = 0; index < actual.length; index++) {
            var role = roles[index];
            if (role == null || actual[index] == null) continue;
            if (arguments[index] instanceof List<?> list && actual[index] instanceof List<?> members) {
                mergeRoleArgumentList(list, members, role, original, query);
            } else {
                mergeRoleArgument(arguments[index], actual[index], role, query);
            }
        }
    }

    private static Object projectArgument(Object source, RoleArgument role, Map<Object, Object> originals) {
        if (source == null) return null;
        Object target = role.projector() == null ? projectRole(source, role.type(), role.fields()) : role.projector().apply(source);
        if (role.projector() != null) {
            projectMetadata(source, target);
            com.servpp.service.repository.RepositoryParticipantSnapshots.transfer(source, target, role.projector()::apply);
        }
        originals.put(target, source);
        return target;
    }

    /**
     * An explicit BLANK key binding names the caller participant; the callee receives a projection of it,
     * so the binding moves to the projection under the entity-side names of the bound fields.
     */
    private static Runnable carryBlankKeys(Object[] arguments, Object[] actual, RoleArgument[] roles, Runnable invocation) {
        var intent = BlankReadKeys.capture(arguments);
        if (intent == null) return invocation;
        int index = intent.argument();
        var role = roles[index];
        if (role == null || actual[index] == arguments[index] || actual[index] instanceof List<?>) return invocation;
        var carried = new java.util.HashSet<String>();
        for (String path : intent.paths()) {
            int dot = path.indexOf('.');
            String root = dot < 0 ? path : path.substring(0, dot), rest = dot < 0 ? "" : path.substring(dot);
            role.fields().forEach((target, field) -> { if (field.equals(root)) carried.add(target + rest); });
        }
        if (carried.isEmpty()) return invocation;
        return () -> BlankReadKeys.execute(actual[index], carried, invocation);
    }

    /** The facts of a role as an instance of its player type, without call-site bookkeeping. */
    public static <T> T roleFacts(Object source, RoleArgument role) {
        if (role.projector() != null) {
            @SuppressWarnings("unchecked") T value = (T) role.projector().apply(source);
            return value;
        }
        @SuppressWarnings("unchecked") Class<T> type = (Class<T>) role.type();
        return projectRoleFacts(source, type, role.fields());
    }

    public static <T> T projectRole(Object source, Class<T> type, Map<String, String> fields) {
        if (source == null) return null;
        T target = projectRoleFacts(source, type, fields);
        projectMetadata(source, target);
        com.servpp.service.repository.RepositoryParticipantSnapshots.transfer(source, target,
                baseline -> projectRoleFacts(baseline, type, fields));
        return target;
    }

    private static <T> T projectRoleFacts(Object source, Class<T> type, Map<String, String> fields) {
        var values = new LinkedHashMap<String, Object>();
        fields.forEach((target, field) -> values.put(target, read(source, field)));
        return MAPPER.convertValue(values, type);
    }

    public static <T> List<T> projectRoleCollection(Object source, Class<T> type, Map<String, String> fields) {
        if (source == null) return null;
        List<T> projected = new ArrayList<>();
        for (Object participant : ParticipantCollections.list(source))
            projected.add(projectRole(participant, type, fields));
        return projected;
    }

    public static <S, T> List<T> projectTakeCollection(Object source, java.util.function.Function<S, T> projection) {
        if (source == null) return null;
        List<T> result = new ArrayList<>();
        for (S item : ParticipantCollections.<S>list(source)) result.add(projection.apply(item));
        return result;
    }

    @SuppressWarnings("unchecked")
    private static void mergeRoleArgumentList(List<?> original, List<?> members, RoleArgument role,
                                              Map<Object, Object> originals, boolean query) {
        var target = (List<Object>) original;
        var output = new ArrayList<>();
        for (Object member : members) {
            if (member == null) { output.add(null); continue; }
            Object destination = originals.get(member);
            if (destination == null) {
                destination = MAPPER.convertValue(Map.of(), role.sourceType());
                originals.put(member, destination);
            }
            mergeRoleArgument(destination, member, role, query);
            output.add(destination);
        }
        if (target.size() != output.size() || java.util.stream.IntStream.range(0, target.size())
                .anyMatch(index -> target.get(index) != output.get(index))) {
            target.clear();
            target.addAll(output);
        }
    }

    private static void mergeRoleArgument(Object target, Object source, RoleArgument role, boolean query) {
        mergeRole(target, source, role.fields());
        if (query && target != null && source != null) {
            carryRoleRead(target, source, role.fields());
            ParticipantIdentity.restore(target, ParticipantIdentity.snapshot(source));
        }
        if (role.player() && target != null && source != null) bindPerformer(target, source, role.sourceType());
    }

    /** A role handed to a call as its own player: the player that took part is the role's performer. */
    private static void bindPerformer(Object role, Object player, Class<?> roleType) {
        String name = roleType.getSimpleName();
        var performers = new ArrayList<Object>(RoleIdentityContext.performers(role, name).orElse(List.of()));
        performers.removeIf(existing -> existing == player || existing.getClass() == player.getClass());
        performers.add(player);
        RoleIdentityContext.attachPerformers(role, name, performers.toArray());
    }

    public static void mergeRole(Object target, Object source, Map<String, String> fields) {
        if (target == null || source == null) return;
        var changed = new LinkedHashMap<String, Object>();
        fields.forEach((field, original) -> {
            Object value = read(source, field);
            if (!java.util.Objects.deepEquals(value, read(target, original))) changed.put(original, value);
        });
        if (!changed.isEmpty())
            copyFacts(target, changed, target.getClass(), changed.keySet().toArray(String[]::new), new String[0], false, false);
    }

    private static void carryRoleRead(Object target, Object source, Map<String, String> fields) {
        var reverse = new LinkedHashMap<String, String>();
        fields.forEach((field, original) -> reverse.put(original, field));
        com.servpp.service.repository.RepositoryParticipantSnapshots.adoptRoleRead(source, target,
                baseline -> projectRoleFacts(baseline, target.getClass(), reverse));
    }

    static Object roleView(Object participant, Class<?> type) {
        var views = PROJECTIONS.get().computeIfAbsent(participant, ignored -> new java.util.concurrent.ConcurrentHashMap<>());
        return views.computeIfAbsent("roleView:" + type.getName(), ignored -> {
            try { return type.getConstructor().newInstance(); }
            catch (ReflectiveOperationException failure) { throw new IllegalStateException("ROLE_VIEW_CONSTRUCTION_FAILED", failure); }
        });
    }
    static Object roleProjection(Object participant, Class<?> type) {
        if (type.isInstance(participant)) return participant;
        Object view = roleView(participant, type);
        try {
            String[] facts = java.util.Arrays.stream(BeanProperties.of(type))
                    .filter(property -> property.getReadMethod() != null && property.getWriteMethod() != null)
                    .map(java.beans.PropertyDescriptor::getName).toArray(String[]::new);
            copyFacts(view, participant, type, facts, new String[0], false, false);
            RoleIdentityContext.performers(participant, type.getSimpleName()).ifPresent(actors ->
                    RoleIdentityContext.attachPerformers(view, type.getSimpleName(), actors.toArray()));
            return view;
        } catch (java.beans.IntrospectionException failure) {
            throw new IllegalStateException("ROLE_PROJECTION_FAILED", failure);
        }
    }
    static void mergeRoleProjection(Object target, Object source, boolean query) {
        if (target == source) return;
        try {
            String[] facts = java.util.Arrays.stream(BeanProperties.of(target.getClass()))
                    .filter(property -> property.getReadMethod() != null && property.getWriteMethod() != null)
                    .map(java.beans.PropertyDescriptor::getName).toArray(String[]::new);
            copyFacts(target, source, target.getClass(), facts, new String[0], false, query);
        } catch (java.beans.IntrospectionException failure) {
            throw new IllegalStateException("ROLE_PROJECTION_FAILED", failure);
        }
    }
    static Object queryPlay(Object participant, ParticipantRoleQueries.Play play) {
        var blankPaths = new java.util.HashSet<String>();
        for (String path : play.keyPaths()) {
            Object roleValue = com.servpp.service.repository.ObjectPropertyAccess.read(participant, path);
            Object value = PlayCodeTable.encodeField(play.codeTables(), path, roleValue);
            if (value == null) return null;
            if (value.toString().isBlank()) {
                if (!(roleValue instanceof WireMappedEnum) && !BlankReadKeys.contains(participant, path)) return null;
                int dot = path.indexOf('.');
                String root = dot < 0 ? path : path.substring(0, dot);
                blankPaths.add(play.fields().get(root) + (dot < 0 ? "" : path.substring(dot)));
            }
        }
        var values = new LinkedHashMap<String, Object>();
        play.fields().forEach((roleField, providerField) -> {
            Object value = com.servpp.service.repository.ObjectPropertyAccess.read(participant, roleField);
            values.put(providerField, PlayCodeTable.encodeField(play.codeTables(), roleField, value));
        });
        Object performer = MAPPER.convertValue(values, play.performer());
        String[] fields = play.fields().values().toArray(String[]::new);
        Runnable query = () -> com.servpp.service.repository.TransactionQueryReads.project(new Object[]{participant}, new Object[]{performer},
                () -> invoke(play.provider(), new Object[]{performer}, new Class<?>[]{play.performer()},
                        new String[][]{fields}, new String[][]{new String[0]}, new boolean[]{false}, true));
        if (blankPaths.isEmpty()) query.run();
        else BlankReadKeys.execute(performer, blankPaths, query);
        return ParticipantIdentity.isIdentified(performer) ? performer : null;
    }

    public static boolean playedBy(Object participant, String provider) {
        var views = PROJECTIONS.get().get(participant);
        return views != null && provider.equals(views.get("playProvider"));
    }

    static void copyPlayResult(Object participant, ParticipantRoleQueries.Play play, Object performer) {
        var values = new LinkedHashMap<String, Object>();
        play.fields().forEach((roleField, providerField) -> {
            Object value = com.servpp.service.repository.ObjectPropertyAccess.read(performer, providerField);
            var decoder = play.codeTables().get(roleField);
            values.put(roleField, decoder == null ? value : decoder.decode((String) value));
        });
        copyPlayValues(participant, values);
        com.servpp.service.repository.RepositoryParticipantSnapshots.transfer(performer, participant);
        PROJECTIONS.get().computeIfAbsent(participant, ignored -> new java.util.concurrent.ConcurrentHashMap<>())
                .put("playProvider", play.provider());
        // The player stays reachable so a built-in role update can write back to its own row and baseline.
        PROJECTIONS.get().get(participant).put("playPerformer", performer);
    }

    /** The player a role was hydrated from by an APP play, or null. */
    public static Object playedPerformer(Object participant) {
        var views = PROJECTIONS.get().get(participant);
        return views == null ? null : views.get("playPerformer");
    }

    static void clearAbsentPlay(Object participant, String[] fields) {
        var values = new LinkedHashMap<String, Object>();
        var views = PROJECTIONS.get().get(participant);
        if (views != null) { views.remove("playProvider"); views.remove("playPerformer"); }
        for (String field : fields) values.put(field, java.math.BigDecimal.ZERO);
        copyPlayValues(participant, values);
    }

    private static void copyPlayValues(Object participant, java.util.Map<String, Object> values) {
        copyFacts(participant, values, participant.getClass(), values.keySet().toArray(String[]::new),
                new String[0], false, false);
        PropertyChanges.clean(participant);
    }

    private record ProviderKey(Class<?> type, String name, int count) { }
    private static final java.util.concurrent.ConcurrentHashMap<ProviderKey, java.util.Optional<Method>> PROVIDER_METHODS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** The provider method of a service class; the declared methods of a class do not change, so each lookup is made once. */
    private static Method providerMethod(Class<?> type, String name, int count) {
        return PROVIDER_METHODS.computeIfAbsent(new ProviderKey(type, name, count),
                key -> java.util.Optional.ofNullable(findProviderMethod(key.type(), key.name(), key.count()))).orElse(null);
    }

    private static Method findProviderMethod(Class<?> type, String name, int count) {
        for (Class<?> contract : type.getInterfaces()) {
            Method declared = findProviderMethod(contract, name, count);
            if (declared != null) return declared;
        }
        return java.util.Arrays.stream(type.getDeclaredMethods()).filter(candidate -> candidate.getName().equals(name) && candidate.getParameterCount() == count).findFirst().orElse(null);
    }
    /**
     * Serves a call the generated direct path would make from the fake a test installed on {@link CrossDomainHook}:
     * the views of the provider model are filled in place, as the generic path fills its projected participants.
     */
    public static void serveFake(String qualifiedService, Object[] views, boolean query) {
        var fake = CrossDomainHook.handlerFor(qualifiedService);
        if (fake == null) throw new IllegalStateException("LOCAL_FAKE_MISSING: " + qualifiedService);
        Service service = DefaultServiceContainer.getInstance().getService(qualifiedService);
        if (service == null) throw new IllegalStateException("LOCAL_PROVIDER_NOT_DEPLOYED: " + qualifiedService);
        String name = qualifiedService.substring(qualifiedService.lastIndexOf('.') + 1);
        Method method = providerMethod(service.getClass(), name, views.length);
        if (method == null) throw new IllegalStateException("LOCAL_PROVIDER_METHOD_MISSING: " + qualifiedService);
        Type[] types = method.getGenericParameterTypes();
        var names = service instanceof ScopeMetadataProvider metadata
                ? metadata.getServiceParameterNames() : java.util.List.<String>of();
        var provider = com.servpp.service.trace.TraceSite.provider(service);
        if (provider == null) {
            fake.call(qualifiedService, views, query, types, names);
        } else try (var trace = com.servpp.service.trace.ExecutionTrace.enter(provider.sppTraceSite(), views)) {
            try { fake.call(qualifiedService, views, query, types, names); }
            catch (RuntimeException | Error failure) { trace.failed(failure); throw failure; }
        }
    }
    private static void fakeCall(Service service, CrossDomainHook.Handler fake, String qualifiedService, Object[] projected, boolean query, Type[] types) {
        var names = service instanceof ScopeMetadataProvider metadata ? metadata.getServiceParameterNames() : java.util.List.<String>of();
        var provider = com.servpp.service.trace.TraceSite.provider(service);
        if (provider == null) { fake.call(qualifiedService, projected, query, types, names); return; }
        try (var trace = com.servpp.service.trace.ExecutionTrace.enter(provider.sppTraceSite(), projected)) {
            try { fake.call(qualifiedService, projected, query, types, names); }
            catch (RuntimeException | Error failure) { trace.failed(failure); throw failure; }
        }
    }

    public static void invoke(String qualifiedService, Object[] participants, Class<?>[] participantTypes, String[][] facts, String[][] identities, boolean[] existing, boolean query) {
        if (participants.length != facts.length) throw new IllegalArgumentException("LOCAL_SERVICE_PARTICIPANT_MAPPING_REQUIRED");
        boolean remote = DomainServiceRouter.isRemote(qualifiedService);
        Service service = remote ? DomainServiceRouter.prototype(qualifiedService) : DefaultServiceContainer.getInstance().getService(qualifiedService);
        if (service == null) throw new IllegalStateException("LOCAL_PROVIDER_NOT_DEPLOYED: " + qualifiedService);
        String name = qualifiedService.substring(qualifiedService.lastIndexOf('.') + 1);
        Method method = providerMethod(service.getClass(), name, participants.length);
        if (method == null) throw new IllegalStateException("LOCAL_PROVIDER_METHOD_MISSING: " + qualifiedService);
        Type[] types = method.getGenericParameterTypes();
        Object[] projected = new Object[participants.length];
        for (int index = 0; index < participants.length; index++) {
            if (participants[index] == null) throw new IllegalArgumentException("LOCAL_SERVICE_PARTICIPANT_REQUIRED");
            var type = MAPPER.getTypeFactory().constructType(types[index]);
            Object fresh = MAPPER.convertValue(select(participants[index], facts[index]), type);
            projectMetadata(participants[index], fresh);
            var views = PROJECTIONS.get().computeIfAbsent(participants[index], ignored -> new java.util.concurrent.ConcurrentHashMap<>());
            Object previous = views.get(types[index].getTypeName());
            if (previous != null) {
                copyFacts(previous, fresh, type.isCollectionLikeType() ? type.getContentType().getRawClass() : type.getRawClass(), facts[index], identities[index], false, false);
                fresh = previous;
            }
            views.put(types[index].getTypeName(), fresh);
            projectMetadata(participants[index], fresh);
            ParticipantIdentity.confirm(fresh,ParticipantIdentity.isIdentified(participants[index]));
            projected[index] = fresh;
        }
        var blankKeys = BlankReadKeys.capture(participants);
        var fake = CrossDomainHook.handlerFor(qualifiedService);
        Runnable action = () -> BlankReadKeys.project(blankKeys, projected, () -> {
            if (fake != null && service instanceof com.servpp.service.ngr.QuantumEnvelope envelope) {
                // NGR S1: a faked straight quantum provider books its positions around the fake, as its own body would.
                envelope.$quantum(projected, () -> fakeCall(service, fake, qualifiedService, projected, query, types));
                return;
            }
            if (fake != null) {
                var names = service instanceof ScopeMetadataProvider metadata
                        ? metadata.getServiceParameterNames() : java.util.List.<String>of();
                var provider = com.servpp.service.trace.TraceSite.provider(service);
                if (provider == null) {
                    fake.call(qualifiedService, projected, query, types, names);
                } else try (var trace = com.servpp.service.trace.ExecutionTrace.enter(provider.sppTraceSite(), projected)) {
                    try { fake.call(qualifiedService, projected, query, types, names); }
                    catch (RuntimeException | Error failure) { trace.failed(failure); throw failure; }
                }
                return;
            }
            try (var ignored = GeneratedServiceEntry.hydration(query)) { method.invoke(service, projected); }
            catch (InvocationTargetException failure) {
                Throwable cause = failure.getCause();
                if (cause instanceof RuntimeException runtime) throw runtime;
                if (cause instanceof Error error) throw error;
                throw new IllegalStateException("LOCAL_PROVIDER_FAILED", cause);
            } catch (ReflectiveOperationException failure) { throw new IllegalStateException("LOCAL_PROVIDER_INVOCATION_FAILED", failure); }
        });
        var bounds = com.servpp.service.transaction.QuantumInvocationBounds.project(participants, projected);
        var manager = DefaultTransactionManager.getInstance();
        if (remote && fake == null) {
            Object[] returned = DomainServiceRouter.invoke(qualifiedService,service,projected,types,blankKeys);
            for (int index = 0; index < projected.length; index++) {
                projected[index] = returned[index];
                PROJECTIONS.get().get(participants[index]).put(types[index].getTypeName(),returned[index]);
            }
        } else if (manager.isExecutingTransaction()) {
            Runnable invocation = () -> manager.execute(List.of(new IExecutor() {
                public Service getService() { return service; }
                public Object[] getArguments() { return projected; }
                public List<com.servpp.service.transaction.QuantumInvocationBounds.Bound> getQuantumBounds() { return bounds; }
                public void execute() { com.servpp.service.repository.TransactionQueryReads.project(participants, projected, action); }
            }));
            if (com.servpp.service.transaction.DeclaredTransactionContext.currentMode() == com.servpp.service.transaction.TransactionMode.SAGA
                    && service instanceof com.servpp.service.repository.RepositoryWriteRuleProvider)
                com.servpp.service.repository.RepositoryWriteRuleProvider.executeInRepositoryScope(service, invocation);
            else invocation.run();
        } else com.servpp.service.repository.TransactionQueryReads.project(participants, projected, action);
        for (int index = 0; index < participants.length; index++) copyFacts(participants[index], projected[index], participantTypes[index], facts[index], identities[index], existing[index], query);
    }
    /** Complete an identified role through its owning domain, without replacing the role instance. */
    public static void hydrateRole(String provider, Object participant, Class<?> roleType, String[] facts) {
        if (participant instanceof Iterable<?> collection) {
            for (Object role : collection) hydrateRole(provider, role, roleType, facts);
            return;
        }
        if (participant == null || !ParticipantIdentity.isIdentified(participant)) return;
        invoke(provider, new Object[]{participant}, new Class<?>[]{roleType},
                new String[][]{facts}, new String[][]{new String[0]}, new boolean[]{false}, true);
    }
    private static Object select(Object participant, String[] facts) {
        if (participant instanceof Iterable<?> collection) {
            List<Object> selected = new ArrayList<>();
            for (Object item : collection) selected.add(select(item, facts));
            return selected;
        }
        var selected = new LinkedHashMap<String,Object>();
        for (String fact : facts) selected.put(fact, read(participant, fact));
        return selected;
    }
    @SuppressWarnings("unchecked")
    private static void copyFacts(Object target, Object source, Class<?> element, String[] facts, String[] identity, boolean existingOnly, boolean query) {
        if (target instanceof List<?> list && source instanceof List<?> values) {
            List<Object> output = (List<Object>) list;
            List<Object> hydrated = new ArrayList<>();
            var byIdentity = new java.util.LinkedHashMap<List<Object>,Object>();
            for (Object item : output) {
                var key = java.util.Arrays.stream(identity).map(fact -> com.servpp.service.repository.ObjectPropertyAccess.read(item, fact)).toList();
                if (byIdentity.putIfAbsent(key, item) != null) throw new IllegalStateException("LOCAL_COLLECTION_IDENTITY_DUPLICATE");
            }
            var returned = new java.util.HashSet<List<Object>>();
            for (Object item : values) {
                var key = java.util.Arrays.stream(identity).map(fact -> com.servpp.service.repository.ObjectPropertyAccess.read(item, fact)).toList();
                if (!returned.add(key)) throw new IllegalStateException("LOCAL_PROVIDER_COLLECTION_IDENTITY_DUPLICATE");
                Object targetItem = byIdentity.get(key);
                if (targetItem == null) {
                    if (existingOnly) continue;
                    targetItem = MAPPER.convertValue(select(item, facts), element);
                }
                copyFacts(targetItem, item, element, facts, identity, false, query);
                hydrated.add(targetItem);
            }
            if (existingOnly) {
                for (var entry : byIdentity.entrySet()) if (!returned.contains(entry.getKey()) && query)
                    ParticipantIdentity.confirm(entry.getValue(), false);
            } else { output.clear(); output.addAll(hydrated); }
            if (query) ParticipantIdentity.confirm(target, ParticipantIdentity.isIdentified(source));
            return;
        }
        try {
            for (var property : BeanProperties.of(target.getClass())) {
                if (!java.util.Arrays.asList(facts).contains(property.getName()) || property.getWriteMethod() == null) continue;
                Object incoming = read(source, property.getName());
                var propertyType = MAPPER.getTypeFactory().constructType(
                        property.getWriteMethod().getGenericParameterTypes()[0]);
                Object converted = incoming instanceof WireMappedEnum && propertyType.getRawClass().isInstance(incoming)
                        ? incoming : MAPPER.convertValue(incoming, propertyType);
                projectMetadata(incoming, converted);
                Object current = property.getReadMethod() == null ? null : property.getReadMethod().invoke(target);
                if (current != null && converted != null && current.getClass().equals(converted.getClass())
                        && !current.getClass().getName().startsWith("java.") && !(current instanceof Enum<?>) && !(current instanceof WireMappedEnum)) {
                    ParticipantFacts.hydrate(current, converted);
                    projectMetadata(incoming, current);
                    converted = current;
                }
                Object projectedValue = converted;
                PropertyChanges.mapped(source,property.getName(),target,property.getName(), () -> {
                    try { property.getWriteMethod().invoke(target, projectedValue); }
                    catch (ReflectiveOperationException failure) { throw new IllegalStateException("LOCAL_PARTICIPANT_FACT_HYDRATION_FAILED", failure); }
                });
                com.servpp.service.transaction.QuantumParticipantResults.link(source,target,property.getName(), value -> {
                    try { property.getWriteMethod().invoke(target,MAPPER.convertValue(value,propertyType)); }
                    catch (ReflectiveOperationException failure) { throw new IllegalStateException("QUANTUM_REFILL_FAILED",failure); }
                });
            }
            if (query) {
                ParticipantIdentity.confirm(target, ParticipantIdentity.isIdentified(source));
            }
            com.servpp.service.repository.RepositoryParticipantSnapshots.transfer(source, target);
            transferPerformers(source, target);
        } catch (ReflectiveOperationException | java.beans.IntrospectionException failure) {
            throw new IllegalStateException("LOCAL_PARTICIPANT_FACT_HYDRATION_FAILED", failure);
        }
    }
    /** JSON projects declared facts; private storage identity and confirmation travel out of band. */
    private static void projectMetadata(Object source, Object target) {
        projectMetadata(source, target, new java.util.IdentityHashMap<>());
    }
    private static void projectMetadata(Object source, Object target, java.util.IdentityHashMap<Object,java.util.Set<Object>> visited) {
        if (source == null || target == null) return;
        var targets = visited.computeIfAbsent(source, ignored -> java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));
        if (!targets.add(target)) return;
        if (source instanceof List<?> inputs && target instanceof List<?> outputs) {
            for (int index = 0; index < Math.min(inputs.size(), outputs.size()); index++)
                projectMetadata(inputs.get(index), outputs.get(index), visited);
        } else if (!source.getClass().getName().startsWith("java.") && !(source instanceof Enum<?>) && !(source instanceof WireMappedEnum)) {
            try {
                var inputs = new java.util.HashMap<String,Method>();
                for (var property : BeanProperties.of(source.getClass()))
                    if (property.getReadMethod() != null) inputs.put(property.getName(), property.getReadMethod());
                for (var property : BeanProperties.of(target.getClass())) {
                    Method input = inputs.get(property.getName());
                    if (input != null && property.getReadMethod() != null)
                        projectMetadata(input.invoke(source), property.getReadMethod().invoke(target), visited);
                }
            } catch (ReflectiveOperationException | java.beans.IntrospectionException failure) {
                throw new IllegalStateException("LOCAL_PARTICIPANT_METADATA_PROJECTION_FAILED", failure);
            }
        } else return;
        PropertyChanges.project(source,target);
        if (source.getClass().getSimpleName().equals(target.getClass().getSimpleName()))
            com.servpp.service.repository.RepositoryParticipantSnapshots.replaceMetadata(source, target);
        else com.servpp.service.repository.RepositoryParticipantSnapshots.transfer(source, target);
        ParticipantIdentity.restore(target, ParticipantIdentity.snapshot(source));
        transferPerformers(source, target);
    }
    private static void transferPerformers(Object source, Object target) {
        if (!source.getClass().getSimpleName().equals(target.getClass().getSimpleName())) return;
        String role = source.getClass().getSimpleName();
        RoleIdentityContext.performers(source, role).ifPresent(actors ->
                RoleIdentityContext.attachPerformers(target, role, actors.toArray()));
    }
    private static Object read(Object bean, String propertyName) {
        if (bean instanceof Map<?, ?> facts) return facts.get(propertyName);
        try {
            for (var property : BeanProperties.of(bean.getClass()))
                if (property.getName().equals(propertyName) && property.getReadMethod() != null)
                    return property.getReadMethod().invoke(bean);
        } catch (ReflectiveOperationException | java.beans.IntrospectionException failure) {
            throw new IllegalStateException("LOCAL_PARTICIPANT_FACT_READ_FAILED", failure);
        }
        throw new IllegalArgumentException("LOCAL_PARTICIPANT_FACT_MISSING: " + propertyName);
    }
}
