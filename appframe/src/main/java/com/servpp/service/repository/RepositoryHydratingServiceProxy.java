package com.servpp.service.repository;

import com.servpp.service.trace.ExecutionTrace;
import com.servpp.service.trace.TraceSite;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Proxy;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

import com.servpp.service.DelegatingService;
import com.servpp.service.Service;
import com.servpp.service.runtime.LocalDomainServices;
import com.servpp.service.runtime.ScopeMetadataProvider;

public final class RepositoryHydratingServiceProxy {
    private RepositoryHydratingServiceProxy() {
    }

    public static Service decorate(Service delegate, ObjectRepository repository,
                                   List<HydrationRule> rules) {
        return decorate(delegate, () -> repository, rules);
    }

    public static Service decorate(Service delegate, Supplier<ObjectRepository> repositorySupplier,
                                   List<HydrationRule> rules) {
        return decorate(delegate, repositorySupplier, rules, RoleIdentityResolver.none());
    }

    public static Service decorate(Service delegate, Supplier<ObjectRepository> repositorySupplier,
                                   List<HydrationRule> rules, RoleIdentityResolver roleIdentityResolver) {
        Set<Class<?>> interfaces = collectInterfaces(delegate.getClass());
        interfaces.add(Service.class);
        interfaces.add(DelegatingService.class);
        List<String> serviceParameterNames = delegate instanceof ScopeMetadataProvider provider
                ? provider.getServiceParameterNames()
                : List.of();
        InvocationHandler handler = new RepositoryHydratingInvocationHandler(delegate, repositorySupplier, rules,
                roleIdentityResolver == null ? RoleIdentityResolver.none() : roleIdentityResolver,
                serviceParameterNames);
        return (Service) Proxy.newProxyInstance(delegate.getClass().getClassLoader(),
                interfaces.toArray(Class[]::new), handler);
    }

    /**
     * The repository a deployed query service hydrates from, for the generated direct scenario path (APP
     * {@code scenarioPath: direct}), or null when the service is not wrapped by a hydrating proxy.
     */
    public static ObjectRepository directRepository(Object service) {
        Object current = service;
        while (current instanceof DelegatingService wrapper && Proxy.isProxyClass(current.getClass())) {
            if (Proxy.getInvocationHandler(current) instanceof RepositoryHydratingInvocationHandler handler)
                return handler.repositorySupplier().get();
            current = wrapper.getDelegateService();
        }
        return null;
    }

    public static Set<Class<?>> collectInterfaces(Class<?> type) {
        Set<Class<?>> interfaces = new LinkedHashSet<>();
        Class<?> current = type;
        while (current != null) {
            collectInterfaces(current, interfaces);
            current = current.getSuperclass();
        }
        return interfaces;
    }

    private static void collectInterfaces(Class<?> type, Set<Class<?>> interfaces) {
        for (Class<?> item : type.getInterfaces()) {
            interfaces.add(item);
            collectInterfaces(item, interfaces);
        }
    }

    @FunctionalInterface
    public interface KeyExpression {
        String resolve(Function<String, String> originalKey);
    }

    public record ResultProjection(Class<?> rowType, Map<String, String> fields) {
        public ResultProjection {
            fields = Map.copyOf(fields);
        }
    }

    public record HydrationRule(String methodName, String objectType, List<KeyTarget> keyTargets,
                                String responseMethodName, String repositoryName, boolean appDdlInferred,
                                String sourceHint, boolean optional, boolean readLocked, Boolean ordinaryRead,
                                Map<String, KeyExpression> keyRewrites, ResultProjection resultProjection,
                                int limit, boolean queryForm, boolean descending) {
        public HydrationRule(String methodName, String objectType, List<KeyTarget> keyTargets,
                             String responseMethodName, String repositoryName, boolean appDdlInferred,
                             String sourceHint, boolean optional, boolean readLocked, Boolean ordinaryRead,
                             Map<String, KeyExpression> keyRewrites, ResultProjection resultProjection) {
            this(methodName, objectType, keyTargets, responseMethodName, repositoryName, appDdlInferred,
                    sourceHint, optional, readLocked, ordinaryRead, keyRewrites, resultProjection, 0, false, false);
        }

        public HydrationRule(String methodName, String objectType, List<KeyTarget> keyTargets,
                             String responseMethodName, String repositoryName, boolean appDdlInferred,
                             String sourceHint, boolean optional, boolean readLocked, Boolean ordinaryRead,
                             Map<String, KeyExpression> keyRewrites, ResultProjection resultProjection,
                             int limit, boolean queryForm) {
            this(methodName, objectType, keyTargets, responseMethodName, repositoryName, appDdlInferred,
                    sourceHint, optional, readLocked, ordinaryRead, keyRewrites, resultProjection, limit, queryForm, false);
        }

        public HydrationRule query(int rowLimit) {
            return query(rowLimit, false);
        }

        public HydrationRule query(int rowLimit, boolean descending) {
            return new HydrationRule(methodName, objectType, keyTargets, responseMethodName, repositoryName,
                    appDdlInferred, sourceHint, optional, readLocked, ordinaryRead, keyRewrites, resultProjection,
                    rowLimit, true, descending);
        }
        public HydrationRule(String methodName, String objectType, List<KeyTarget> keyTargets,
                             String responseMethodName, String repositoryName, boolean appDdlInferred,
                             String sourceHint, boolean optional, boolean readLocked, Boolean ordinaryRead) {
            this(methodName, objectType, keyTargets, responseMethodName, repositoryName, appDdlInferred,
                    sourceHint, optional, readLocked, ordinaryRead, Map.of(), null);
        }
        public HydrationRule(String methodName, String objectType, List<KeyTarget> keyTargets,
                             String responseMethodName, String repositoryName, boolean appDdlInferred,
                             String sourceHint, boolean optional, boolean readLocked) {
            this(methodName, objectType, keyTargets, responseMethodName, repositoryName, appDdlInferred, sourceHint, optional, readLocked, null);
        }
        public HydrationRule transactionRead(boolean ordinaryParticipant) {
            return new HydrationRule(methodName, objectType, keyTargets, responseMethodName, repositoryName,
                    appDdlInferred, sourceHint, optional, readLocked, ordinaryParticipant, keyRewrites, resultProjection, limit, queryForm, descending);
        }
        public HydrationRule(String methodName, String objectType, List<KeyTarget> keyTargets,
                             String responseMethodName, String repositoryName, boolean appDdlInferred,
                             String sourceHint, boolean optional) {
            this(methodName,objectType,keyTargets,responseMethodName,repositoryName,appDdlInferred,sourceHint,optional,false);
        }
        public HydrationRule(String methodName, String objectType, List<KeyTarget> keyTargets,
                             String responseMethodName, String repositoryName, boolean appDdlInferred, String sourceHint) {
            this(methodName,objectType,keyTargets,responseMethodName,repositoryName,appDdlInferred,sourceHint,false);
        }
        public HydrationRule asOptional() {
            return new HydrationRule(methodName, objectType, keyTargets, responseMethodName, repositoryName,
                    appDdlInferred, sourceHint, true, readLocked, ordinaryRead, keyRewrites, resultProjection, limit, queryForm, descending);
        }
        public HydrationRule forUpdate() {
            return new HydrationRule(methodName, objectType, keyTargets, responseMethodName, repositoryName,
                    appDdlInferred, sourceHint, optional, true, ordinaryRead, keyRewrites, resultProjection, limit, queryForm, descending);
        }
        public HydrationRule interceptKeys(Map<String, KeyExpression> rewrites) {
            return new HydrationRule(methodName, objectType, keyTargets, responseMethodName, repositoryName,
                    appDdlInferred, sourceHint, optional, readLocked, ordinaryRead, rewrites, resultProjection, limit, queryForm, descending);
        }
        public HydrationRule projectResult(Class<?> rowType, Map<String, String> fields) {
            return new HydrationRule(methodName, objectType, keyTargets, responseMethodName, repositoryName,
                    appDdlInferred, sourceHint, optional, readLocked, ordinaryRead, keyRewrites,
                    new ResultProjection(rowType, fields), limit, queryForm, descending);
        }

        private Class<?> readType(Class<?> targetType) {
            return resultProjection == null ? targetType : resultProjection.rowType();
        }

        private Object projectRow(Object row, Class<?> targetType) {
            return resultProjection == null ? row : LocalDomainServices.projectRole(row, targetType, resultProjection.fields());
        }

        public HydrationRule {
            if (readLocked && (responseMethodName == null || responseMethodName.isBlank())) {
                throw new IllegalArgumentException("Locked repository query requires an explicit scalar response");
            }
            if ((objectType == null || objectType.isBlank()) && keyTargets != null && !keyTargets.isEmpty()) {
                objectType = keyTargets.get(0).objectType();
            }
            keyTargets = keyTargets == null ? List.of() : List.copyOf(keyTargets);
            keyRewrites = Map.copyOf(keyRewrites);
            sourceHint = sourceHint == null || sourceHint.isBlank() ? null : sourceHint;
        }

        public HydrationRule(String methodName, List<KeyTarget> keyTargets, String responseMethodName,
                             String repositoryName) {
            this(methodName, null, keyTargets, responseMethodName, repositoryName);
        }

        public HydrationRule(String methodName, String objectType, List<KeyTarget> keyTargets,
                             String responseMethodName, String repositoryName) {
            this(methodName, objectType, keyTargets, responseMethodName, repositoryName, false);
        }

        public HydrationRule(String methodName, String objectType, List<KeyTarget> keyTargets,
                             String responseMethodName, String repositoryName, boolean appDdlInferred) {
            this(methodName, objectType, keyTargets, responseMethodName, repositoryName, appDdlInferred, null);
        }

        public HydrationRule(String methodName, int argumentIndex, String objectType,
                             String objectIdPath, String responseMethodName, String repositoryName) {
            this(methodName, objectType, List.of(new KeyTarget(argumentIndex, objectType, objectIdPath)),
                    responseMethodName, repositoryName);
        }

        public HydrationRule(String methodName, int argumentIndex, String objectType,
                             String objectIdPath, String responseMethodName, String repositoryName,
                             boolean appDdlInferred) {
            this(methodName, objectType, List.of(new KeyTarget(argumentIndex, objectType, objectIdPath)),
                    responseMethodName, repositoryName, appDdlInferred);
        }

        public HydrationRule(String methodName, int argumentIndex, String objectType,
                             String objectIdPath, String responseMethodName, String repositoryName,
                             boolean appDdlInferred, String sourceHint) {
            this(methodName, objectType, List.of(new KeyTarget(argumentIndex, objectType, objectIdPath)),
                    responseMethodName, repositoryName, appDdlInferred, sourceHint);
        }

        public HydrationRule(String methodName, int argumentIndex, String objectType,
                             String objectIdPath, String responseMethodName) {
            this(methodName, argumentIndex, objectType, objectIdPath, responseMethodName, null);
        }

        public int argumentIndex() {
            return firstKey().argumentIndex();
        }

        public String objectIdPath() {
            return firstKey().objectIdPath();
        }

        public KeyTarget firstKey() {
            if (keyTargets.isEmpty()) {
                throw new IllegalStateException("Repository hydration rule " + methodName
                        + " must declare at least one key target.");
            }
            return keyTargets.get(0);
        }

        /**
         * One where-term of a repository key. A term with {@code constantTerm} compares the column with {@code constant}
         * (a named business constant) and reads no argument.
         */
        public record KeyTarget(int argumentIndex, String objectType, String objectIdPath,
                                String repositoryObjectIdPath, BlankKey blankKey,
                                RepositoryPredicate.Condition condition, boolean tuple,
                                boolean constantTerm, Object constant) {
            public KeyTarget {
                if (condition == null) condition = RepositoryPredicate.Condition.EQ;
            }

            public KeyTarget(int argumentIndex, String objectType, String objectIdPath,
                             String repositoryObjectIdPath, BlankKey blankKey,
                             RepositoryPredicate.Condition condition, boolean tuple) {
                this(argumentIndex, objectType, objectIdPath, repositoryObjectIdPath, blankKey, condition, tuple, false, null);
            }

            /** The same term compared with a constant value instead of an argument. */
            public KeyTarget constant(Object value) {
                return new KeyTarget(argumentIndex, objectType, objectIdPath, repositoryObjectIdPath, blankKey,
                        condition, tuple, true, value);
            }

            public KeyTarget(int argumentIndex, String objectType, String objectIdPath,
                             String repositoryObjectIdPath, BlankKey blankKey) {
                this(argumentIndex, objectType, objectIdPath, repositoryObjectIdPath, blankKey,
                        RepositoryPredicate.Condition.EQ, false);
            }

            public KeyTarget condition(String name, boolean tupleMember) {
                return new KeyTarget(argumentIndex, objectType, objectIdPath, repositoryObjectIdPath, blankKey,
                        RepositoryPredicate.Condition.valueOf(name), tupleMember, constantTerm, constant);
            }

            public KeyTarget(int argumentIndex, String objectType, String objectIdPath,
                             String repositoryObjectIdPath) {
                this(argumentIndex, objectType, objectIdPath, repositoryObjectIdPath, null);
            }
            public KeyTarget(int argumentIndex, String objectType, String objectIdPath) {
                this(argumentIndex, objectType, objectIdPath, objectIdPath);
            }
        }
    }

    public interface RoleIdentityResolver {
        Optional<RoleIdentity> resolve(String roleType, Object[] arguments);

        static RoleIdentityResolver none() {
            return (roleType, arguments) -> Optional.empty();
        }
    }

    public record RoleIdentity(String roleType, List<String> keyPaths, List<Object> keyValues,
                               List<String> platformColumns, String source, boolean complete) {
        public RoleIdentity {
            keyPaths = keyPaths == null ? List.of() : List.copyOf(keyPaths);
            keyValues = keyValues == null ? List.of() : List.copyOf(keyValues);
            platformColumns = platformColumns == null ? List.of() : List.copyOf(platformColumns);
        }
    }

    private record RepositoryHydratingInvocationHandler(Service delegate,
                                                        Supplier<ObjectRepository> repositorySupplier,
                                                        List<HydrationRule> rules,
                                                        RoleIdentityResolver roleIdentityResolver,
                                                        List<String> serviceParameterNames)
            implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == Object.class) {
                return invokeObject(proxy, method, args);
            }
            if ("getDelegateService".equals(method.getName()) && method.getParameterCount() == 0) {
                return delegate;
            }
            var provider = ExecutionTrace.active() ? TraceSite.provider(delegate) : null;
            if (provider != null && (method.getName().equals("execute") || ruleFor(method) != null)) {
                var site = provider.sppTraceSite();
                Object[] participants = method.getName().equals("execute")
                        ? ExecutionTrace.unwrap(site, (Object[]) args[0]) : args;
                try (var trace = ExecutionTrace.enter(site, participants)) {
                    try { return invokeBusiness(method, args); }
                    catch (Throwable failure) { trace.failed(failure); throw failure; }
                }
            }
            return invokeBusiness(method, args);
        }

        private Object invokeBusiness(Method method, Object[] args) throws Throwable {
            if ("execute".equals(method.getName()) && method.getParameterCount() == 1) {
                return invokeExecuteEnvelope(method, args);
            }
            HydrationRule rule = effectiveReadRule(ruleFor(method), args);
            if (participantTarget(rule)) {
                for (var candidate : rules)
                    if (method.getName().equals(candidate.methodName()) && participantTarget(candidate))
                        hydrateParticipant(effectiveReadRule(candidate, args), args);
                return invokeDelegate(method, args);
            }
            Object hydratedArgument = null;
            Object queryKey = null;
            Method responseWriter = null;
            boolean collectionQuery = false;
            if (rule != null) {
                if (rule.responseMethodName() != null && method.getReturnType() != Void.TYPE) {
                    responseWriter = findResponseWriter(method.getReturnType(), rule.responseMethodName())
                            .orElse(null);
                    collectionQuery = responseWriter != null && isCollectionWriter(responseWriter);
                }
                if (collectionQuery) {
                    if (!rule.queryForm()) queryKey = keyValues(rule, args).getFirst();
                } else {
                    hydratedArgument = hydrateArgument(rule, args);
                }
            }
            Object response;
            try {
                response = method.invoke(delegate, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
            if (rule != null && rule.responseMethodName() != null && response == null) {
                throw new IllegalStateException("Repository query " + rule.methodName()
                        + " returned null response for target " + rule.responseMethodName());
            }
            if (rule != null && rule.responseMethodName() != null) {
                if (collectionQuery) {
                    writeResponse(response, responseWriter, queryCollection(rule, queryKey, responseWriter, args));
                } else {
                    writeResponse(response, rule.responseMethodName(), hydratedArgument);
                }
            }
            return response;
        }

        private Object invokeExecuteEnvelope(Method method, Object[] args) throws Throwable {
            Object request = lastArgument(args);
            if (request == null || serviceParameterNames == null || serviceParameterNames.isEmpty()) {
                return invokeDelegate(method, args);
            }
            if (com.servpp.service.runtime.GeneratedServiceEntry.originalService(delegate) instanceof com.servpp.service.ngr.RoleAttaching roles) roles.sppAttachRoles(request);
            Object[] businessArgs = businessArguments(request);
            List<ResponseWrite> responseWrites = new ArrayList<>();
            for (HydrationRule declaration : rules) {
                HydrationRule rule = effectiveReadRule(declaration, businessArgs);
                if (participantTarget(rule)) { hydrateParticipant(rule, businessArgs); continue; }
                Method responseWriter = null;
                boolean collectionQuery = false;
                if (rule.responseMethodName() != null) {
                    Optional<Method> writer = findResponseWriterByName(rule.responseMethodName());
                    if (writer.isPresent()) {
                        responseWriter = writer.orElseThrow();
                        collectionQuery = isCollectionWriter(responseWriter);
                    }
                }
                if (collectionQuery) {
                    Object key = rule.queryForm() ? null : keyValues(rule, businessArgs).getFirst();
                    responseWrites.add(new ResponseWrite(rule, responseWriter, key, null, true));
                } else {
                    Object hydratedArgument = hydrateArgument(rule, businessArgs);
                    responseWrites.add(new ResponseWrite(rule, responseWriter, null, hydratedArgument, false));
                }
            }
            Object response = invokeDelegate(method, args);
            for (ResponseWrite responseWrite : responseWrites) {
                if (responseWrite.rule().responseMethodName() == null) {
                    continue;
                }
                if (response == null) {
                    throw new IllegalStateException("Repository query " + responseWrite.rule().methodName()
                            + " returned null response for target " + responseWrite.rule().responseMethodName());
                }
                if (responseWrite.collectionQuery()) {
                    Method responseWriter = responseWrite.responseWriter();
                    if (responseWriter == null) {
                        responseWriter = findResponseWriter(response.getClass(),
                                responseWrite.rule().responseMethodName()).orElse(null);
                    }
                    if (responseWriter == null) {
                        throw new IllegalStateException("Cannot find response method "
                                + responseWrite.rule().responseMethodName()
                                + " on " + response.getClass().getName());
                    }
                    writeResponse(response, responseWriter,
                            queryCollection(responseWrite.rule(), responseWrite.queryKey(), responseWriter,
                                    businessArgs));
                } else {
                    writeResponse(response, responseWrite.rule().responseMethodName(),
                            responseWrite.hydratedArgument());
                }
            }
            return response;
        }

        private Object invokeDelegate(Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(delegate, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }

        private Object[] businessArguments(Object request) {
            Object[] values = new Object[serviceParameterNames.size()];
            for (int i = 0; i < serviceParameterNames.size(); i++) {
                values[i] = readProperty(request, serviceParameterNames.get(i));
            }
            return values;
        }

        private Optional<Method> findResponseWriterByName(String methodName) {
            String responseTypeName = delegate.getClass().getPackageName().replace(".service", ".model")
                    + "." + capitalize(delegate.getName()) + "Response";
            try {
                return findResponseWriter(Class.forName(responseTypeName), methodName);
            } catch (ClassNotFoundException ignored) {
                return Optional.empty();
            }
        }

        private static Object lastArgument(Object[] args) {
            if (args == null || args.length == 0) {
                return null;
            }
            Object value = args[args.length - 1];
            if (value instanceof Object[] nestedArgs && nestedArgs.length > 0) {
                return nestedArgs[nestedArgs.length - 1];
            }
            return value;
        }

        private static String capitalize(String value) {
            if (value == null || value.isBlank()) {
                return "";
            }
            return Character.toUpperCase(value.charAt(0)) + value.substring(1);
        }

        private record ResponseWrite(HydrationRule rule, Method responseWriter, Object queryKey,
                                     Object hydratedArgument, boolean collectionQuery) {
        }

        private HydrationRule ruleFor(Method method) {
            for (HydrationRule rule : rules) {
                if (rule.methodName().equals(method.getName())) {
                    return rule;
                }
            }
            return null;
        }

        /**
         * Hydration reads take no row lock, whatever the transaction mode. Rows are locked later and together:
         * quantum attributes at the entanglement step (sorted by attribute and position key), non-quantum facts
         * at the write, where the {@code revision_token} compare-and-set rejects a concurrent change. Only a
         * query the application declared {@code locked} keeps its {@code FOR UPDATE}.
         */
        private HydrationRule effectiveReadRule(HydrationRule rule, Object[] args) {
            return rule;
        }

        private boolean participantTarget(HydrationRule rule) {
            return rule != null && rule.responseMethodName() != null && rule.responseMethodName().startsWith("@participant:");
        }
        private void hydrateParticipant(HydrationRule rule, Object[] args) {
            String[] path = rule.responseMethodName().substring("@participant:".length()).split(":",2);
            Object root = argument(args,Integer.parseInt(path[0]));
            if (root == null) throw new IllegalStateException("PARTICIPANT_INSTANCE_REQUIRED");
            String member = path.length==1 ? "" : path[1];
            Object owner = root, target = root;
            Method writer = null;
            if (!member.isEmpty()) {
                int separator=member.lastIndexOf('.');
                if (separator>=0) owner=ObjectPropertyAccess.read(root,member.substring(0,separator));
                if (owner==null) throw new IllegalStateException("QUERY_PARTICIPANT_OWNER_REQUIRED");
                String property=member.substring(separator+1);
                writer=findResponseWriter(owner.getClass(),property).orElseThrow(() -> new IllegalStateException("QUERY_PARTICIPANT_TARGET_UNWRITABLE"));
                target=ObjectPropertyAccess.read(owner,property);
            }
            if (rule.queryForm()) {
                hydrateQueryParticipant(rule, args, Integer.parseInt(path[0]), owner, target, writer);
                return;
            }
            if (member.isEmpty() && target instanceof List<?> collection && rule.objectIdPath() != null
                    && rule.keyTargets().stream().allMatch(key -> key.argumentIndex() == Integer.parseInt(path[0]))) {
                int index = Integer.parseInt(path[0]);
                List<Object> ordered = new java.util.ArrayList<>();
                for (Object item : collection) {
                    Object[] rowArgs = args.clone(); rowArgs[index] = item;
                    if (missingDefaultKey(rule,rowArgs)) com.servpp.service.runtime.ParticipantIdentity.confirm(item,false);
                    else ordered.add(item);
                }
                ordered.sort(java.util.Comparator.comparing(item -> {
                    Object[] rowArgs = args.clone(); rowArgs[index] = item;
                    return hydrationObjectId(rule, rowArgs);
                }));
                for (Object item : ordered) {
                    Object[] rowArgs = args.clone(); rowArgs[index] = item;
                    hydrateParticipant(rule, rowArgs);
                }
                com.servpp.service.runtime.ParticipantIdentity.confirm(collection,
                        !collection.isEmpty() && collection.stream().allMatch(com.servpp.service.runtime.ParticipantIdentity::isIdentified));
                return;
            }
            UniqueRead unique = UniqueRead.forTarget(target);
            if (unique != null && !unique.primaryKeyCovered) {
                var repository = repositorySupplier.get();
                var found = repository.findUniqueBy(rule.objectType(), unique.paths, unique.values,
                        rule.readType(target.getClass()), unique.rejectionCode, rule.readLocked());
                ExecutionTrace.query(rule.objectType(), unique.values, found.isPresent() ? 1 : 0);
                com.servpp.service.runtime.ParticipantIdentity.confirm(target, found.isPresent());
                unique.recordMatch(found.isPresent());
                if (found.isEmpty()) repository.prepareUnidentifiedParticipant(rule.objectType(), target);
                else {
                    Object row = rule.projectRow(found.orElseThrow(), target.getClass());
                    applyParticipant(rule, target, row, RepositoryParticipantSnapshots.objectIdentity(row, rule.objectType()).orElseThrow());
                }
                return;
            }
            if (missingDefaultKey(rule,args)) {
                ExecutionTrace.query(rule.objectType(), List.of(), 0);
                if (unique != null) unique.recordMatch(false);
                com.servpp.service.runtime.ParticipantIdentity.confirm(target,false);
                return;
            }
            requireAllKeyValues(rule,args);
            if (member.isEmpty() && target instanceof List<?> collection) {
                if (rule.optional()) throw new IllegalStateException("REPOSITORY_SCALAR_QUERY_REQUIRED");
                var values = queryCollectionValues(rule, keyValues(rule,args).get(0), args,
                        entranceCollectionElementType(rule, Integer.parseInt(path[0])));
                com.servpp.service.runtime.ParticipantFacts.hydrateCollection(collection, values);
                com.servpp.service.runtime.ParticipantIdentity.confirmFacts(collection);
                collection.forEach(RepositoryParticipantSnapshots::remember);
                return;
            }
            if(writer!=null && isCollectionWriter(writer)) {
                if(List.class.isAssignableFrom(writer.getParameterTypes()[0])) {
                    var values = queryCollectionValues(rule, keyValues(rule,args).get(0), args, collectionElementType(writer));
                    if(target==null) { target=new java.util.ArrayList<>(); writeResponse(owner,writer,target); }
                    com.servpp.service.runtime.ParticipantFacts.hydrateCollection((List<?>)target,values);
                } else {
                    target = queryCollection(rule,keyValues(rule,args).get(0),writer,args);
                    writeResponse(owner,writer,target);
                }
                com.servpp.service.runtime.ParticipantIdentity.confirm(owner,true);
                com.servpp.service.runtime.ParticipantIdentity.confirmFacts(target);
                if (target instanceof Iterable<?> items) items.forEach(RepositoryParticipantSnapshots::remember);
                else if (target != null && target.getClass().isArray())
                    for (int i = 0; i < Array.getLength(target); i++) RepositoryParticipantSnapshots.remember(Array.get(target, i));
                return;
            }
            if(target==null) throw new IllegalStateException("QUERY_PARTICIPANT_INSTANCE_REQUIRED");
            List<Object> readKeys = keyValues(rule, args);
            String id = hydrationObjectId(readKeys);
            Optional<?> found;
            boolean predicate = "APP_DDL_NAMED_INDEX".equals(rule.sourceHint())
                    || (!rule.appDdlInferred() && !usesRoleParticipantIdentity(rule) && !"@singleton".equals(rule.objectIdPath()));
            if(predicate) {
                // Explicit predicates are filters, even when their value happens to equal another row's ID.
                var matches=queryCollectionValues(rule,keyValues(rule,args).get(0),args,target.getClass());
                if(matches.size()>1) throw new IllegalStateException("REPOSITORY_SCALAR_QUERY_AMBIGUOUS");
                found=matches.isEmpty()?Optional.empty():Optional.of(matches.get(0));
            } else {
                Class<?> valueType = rule.readType(target.getClass());
                Class<?> targetType = target.getClass();
                found = (rule.readLocked() ? repositorySupplier.get().findForUpdate(rule.objectType(), id, valueType)
                        : repositorySupplier.get().find(rule.objectType(), id, valueType))
                        .map(row -> rule.projectRow(row, targetType));
                ExecutionTrace.query(rule.objectType(), readKeys, found.isPresent() ? 1 : 0);
            }
            if (unique != null) {
                found = found.filter(unique::matches);
                unique.recordMatch(found.isPresent());
            }
            com.servpp.service.runtime.ParticipantIdentity.confirm(target,found.isPresent());
            if(found.isEmpty() && predicate)repositorySupplier.get().prepareUnidentifiedParticipant(rule.objectType(),target);
            if (found.isPresent()) applyParticipant(rule, target, found.get(), id);
        }

        private void hydrateQueryParticipant(HydrationRule rule, Object[] args, int resultIndex,
                                             Object owner, Object target, Method writer) {
            if (writer == null && target instanceof List<?> collection) {
                var rows = queryCollectionValues(rule, null, args, entranceCollectionElementType(rule, resultIndex));
                hydrateQueryCollection(collection, rows);
                return;
            }
            if (writer != null && isCollectionWriter(writer)) {
                if (List.class.isAssignableFrom(writer.getParameterTypes()[0])) {
                    var rows = queryCollectionValues(rule, null, args, collectionElementType(writer));
                    if (target == null) {
                        target = new ArrayList<>();
                        writeResponse(owner, writer, target);
                    }
                    hydrateQueryCollection((List<?>) target, rows);
                } else {
                    var array = queryCollection(rule, null, writer, args);
                    writeResponse(owner, writer, array);
                    com.servpp.service.runtime.ParticipantIdentity.confirmFacts(array);
                    for (int i = 0; i < Array.getLength(array); i++) RepositoryParticipantSnapshots.remember(Array.get(array, i));
                }
                com.servpp.service.runtime.ParticipantIdentity.confirm(owner, true);
                return;
            }
            if (target == null) throw new IllegalStateException("QUERY_PARTICIPANT_INSTANCE_REQUIRED");
            UniqueRead unique = UniqueRead.forTarget(target);
            var predicates = queryPredicates(rule, args);
            var rows = queryRows(rule, predicates, target.getClass());
            if (rows.size() > 1) throw new IllegalStateException("REPOSITORY_SCALAR_QUERY_AMBIGUOUS");
            Object row = rows.isEmpty() ? null : rows.getFirst();
            if (unique != null) {
                if (row != null && !unique.matches(row)) row = null;
                unique.recordMatch(row != null);
            }
            com.servpp.service.runtime.ParticipantIdentity.confirm(target, row != null);
            if (row != null) applyParticipant(rule, target, row, null);
            else if (predicates.isPresent()) repositorySupplier.get().prepareUnidentifiedParticipant(rule.objectType(), target);
        }

        private static void hydrateQueryCollection(List<?> collection, List<?> rows) {
            com.servpp.service.runtime.ParticipantFacts.hydrateCollection(collection, rows);
            com.servpp.service.runtime.ParticipantIdentity.confirmFacts(collection);
            collection.forEach(RepositoryParticipantSnapshots::remember);
        }

        private void applyParticipant(HydrationRule rule, Object target, Object row, String id) {
            com.servpp.service.runtime.ParticipantFacts.hydrate(target, row);
            RepositoryParticipantSnapshots.transfer(row, target);
            com.servpp.service.runtime.ParticipantIdentity.confirmFacts(target);
            String readId = RepositoryParticipantSnapshots.objectIdentity(row, rule.objectType()).orElse(id);
            var repository = repositorySupplier.get();
            if (repository instanceof JdbcObjectRepository jdbc && jdbc.mapped(rule.objectType()))
                RepositoryParticipantSnapshots.remember(target);
            else if (readId != null) RepositoryParticipantSnapshots.remember(target, repository, rule.objectType(), readId);
        }

        private Class<?> entranceCollectionElementType(HydrationRule rule, int index) {
            List<Method> methods = new java.util.ArrayList<>();
            for (Class<?> type : collectInterfaces(delegate.getClass())) methods.addAll(java.util.Arrays.asList(type.getMethods()));
            methods.addAll(java.util.Arrays.asList(delegate.getClass().getMethods()));
            for (Method method : methods) {
                if (!method.getName().equals(rule.methodName()) || method.getParameterCount() <= index) continue;
                var type = method.getGenericParameterTypes()[index];
                if (type instanceof java.lang.reflect.ParameterizedType parameterized
                        && parameterized.getActualTypeArguments()[0] instanceof Class<?> element) return element;
            }
            throw new IllegalStateException("QUERY_COLLECTION_ELEMENT_TYPE_REQUIRED");
        }

        private Object hydrateArgument(HydrationRule rule, Object[] args) {
            Object value = argument(args, rule.argumentIndex());
            if (rule.queryForm()) {
                var matches = queryCollectionValues(rule, null, args, value.getClass());
                if (matches.size() > 1) throw new IllegalStateException("REPOSITORY_SCALAR_QUERY_AMBIGUOUS");
                return matches.isEmpty() ? null : matches.getFirst();
            }
            if (missingDefaultKey(rule,args)) {
                ExecutionTrace.query(rule.objectType(), List.of(), 0);
                return null;
            }
            requireAllKeyValues(rule, args);
            List<Object> readKeys = keyValues(rule, args);
            String objectId = hydrationObjectId(readKeys);
            try {
                if (rule.readLocked()) {
                    Optional<?> found = repositorySupplier.get().findForUpdate(rule.objectType(), objectId, value.getClass());
                    ExecutionTrace.query(rule.objectType(), readKeys, found.isPresent() ? 1 : 0);
                    if (found.isEmpty() && !rule.optional()) {
                        throw new IllegalStateException("REPOSITORY_LOCKED_OBJECT_NOT_FOUND");
                    }
                    return found.orElse(null);
                }
                if (rule.optional()) {
                    if (repositorySupplier.get().hydrateIfPresent(rule.objectType(),objectId,value)) {
                        ExecutionTrace.query(rule.objectType(), readKeys, 1);
                        return value;
                    }
                    // An explicit scalar query can select one member of a composite stored key.
                    // Role/DDL identities continue to use their declared complete object identity.
                    if (rule.appDdlInferred() || rule.responseMethodName() == null || usesRoleParticipantIdentity(rule)) {
                        ExecutionTrace.query(rule.objectType(), readKeys, 0);
                        return null;
                    }
                    List<?> matches = queryCollectionValues(rule, keyValues(rule, args).get(0), args, value.getClass());
                    if (matches.size() > 1) { throw new IllegalStateException("REPOSITORY_SCALAR_QUERY_AMBIGUOUS"); }
                    return matches.isEmpty() ? null : matches.get(0);
                }
                repositorySupplier.get().hydrate(rule.objectType(), objectId, value);
                ExecutionTrace.query(rule.objectType(), readKeys, 1);
            } catch (IllegalStateException e) {
                throw new IllegalStateException("Repository query " + rule.methodName()
                        + " cannot hydrate " + rule.objectType() + ":" + objectId, e);
            }
            return value;
        }

        private String hydrationObjectId(HydrationRule rule, Object[] args) {
            return hydrationObjectId(keyValues(rule, args));
        }

        private static String hydrationObjectId(List<Object> keys) {
            return keys.size() == 1 ? keys.getFirst().toString() : CompositeObjectId.encode(keys);
        }

        private void requireAllKeyValues(HydrationRule rule, Object[] args) {
            keyValues(rule, args);
        }

        private boolean missingDefaultKey(HydrationRule rule, Object[] args) {
            if (!rule.appDdlInferred() || roleIdentity(rule,args).isPresent()) return false;
            for (var key : rule.keyTargets()) {
                if ("@singleton".equals(key.objectIdPath())) continue;
                Object value = "@storageIdentity".equals(key.objectIdPath())
                        ? RepositoryParticipantSnapshots.objectIdentity(argument(args,key.argumentIndex()),key.objectType()).orElse(null)
                        : readPath(argument(args,key.argumentIndex()),key.objectIdPath());
                if (key.blankKey() != null && key.blankKey().matches(value)) continue;
                if (value == null || (value.toString().isBlank()
                        && !BlankReadKeys.contains(argument(args, key.argumentIndex()), key.objectIdPath()))) return true;
            }
            return false;
        }

        private List<Object> keyValues(HydrationRule rule, Object[] args) {
            Optional<RoleIdentity> roleIdentity = roleIdentity(rule, args);
            if (roleIdentity.isPresent()) {
                return roleIdentity.orElseThrow().keyValues();
            }
            List<Object> values = new ArrayList<>();
            for (HydrationRule.KeyTarget target : rule.keyTargets()) {
                var rewrite = rule.keyRewrites().get(target.repositoryObjectIdPath());
                if (rewrite == null) {
                    values.add(originalKeyValue(args, target));
                    continue;
                }
                String rewritten = rewrite.resolve(path -> originalTextKeyValue(rule, args, path));
                if (rewritten == null || rewritten.isBlank()) {
                    throw new IllegalStateException(target.repositoryObjectIdPath() + " is required for repository query");
                }
                values.add(rewritten);
            }
            return List.copyOf(values);
        }

        private static String originalTextKeyValue(HydrationRule rule, Object[] args, String path) {
            HydrationRule.KeyTarget source = rule.keyTargets().stream()
                    .filter(target -> path.equals(target.repositoryObjectIdPath()))
                    .findFirst().orElseThrow(() -> new IllegalStateException("Unknown repository key " + path));
            return (String) originalKeyValue(args, source);
        }

        private static Object originalKeyValue(Object[] args, HydrationRule.KeyTarget target) {
            Object source = argument(args, target.argumentIndex());
            return "@storageIdentity".equals(target.objectIdPath())
                    ? RepositoryParticipantSnapshots.objectIdentity(source, target.objectType())
                        .orElseThrow(() -> new IllegalStateException("PERSISTENCE_READ_IDENTITY_REQUIRED"))
                    : readRequiredValue(source, target.objectIdPath(), target.blankKey());
        }

        private Optional<RoleIdentity> roleIdentity(HydrationRule rule, Object[] args) {
            if (!usesRoleParticipantIdentity(rule)) {
                return Optional.empty();
            }
            return roleIdentityResolver.resolve(rule.objectType(), args)
                    .filter(identity -> identity.complete()
                            && identity.keyValues().size() == rule.keyTargets().size());
        }

        private boolean usesRoleParticipantIdentity(HydrationRule rule) {
            String sourceHint = rule.sourceHint();
            return "APP_DDL_ROLE_TAKE".equals(sourceHint)
                    || "APP_DDL_ROLE_TAKE_PRIMARY_KEY".equals(sourceHint);
        }

        private static Object argument(Object[] args, int index) {
            if (args == null || args.length <= index || args[index] == null) {
                throw new IllegalStateException("Argument " + index + " is required for repository query");
            }
            return args[index];
        }

        private static Object readRequiredValue(Object value, String path, BlankKey blankKey) {
            if ("@singleton".equals(path)) return "singleton";
            Object resolved = readPath(value, path);
            if (blankKey != null && blankKey.matches(resolved)) return blankKey.canonical();
            if (resolved == null || (resolved.toString().isBlank() && !BlankReadKeys.contains(value, path))) {
                throw new IllegalStateException(path + " is required for repository query");
            }
            return resolved;
        }

        private static Object readPath(Object value, String path) {
            Object current = value;
            for (String property : path.split("\\.")) {
                if (current == null) {
                    return null;
                }
                current = "@storageIdentity".equals(property)
                        ? RepositoryParticipantSnapshots.objectIdentity(current,current.getClass().getSimpleName()).orElse(null)
                        : readProperty(current, property);
            }
            return current;
        }

        private static Object readProperty(Object value, String property) {
            Class<?> type = value.getClass();
            String accessorSuffix = Character.toUpperCase(property.charAt(0)) + property.substring(1);
            for (String methodName : List.of("get" + accessorSuffix, "is" + accessorSuffix, property)) {
                try {
                    Method method = type.getMethod(methodName);
                    if (method.getParameterCount() == 0) {
                        return method.invoke(value);
                    }
                } catch (ReflectiveOperationException ignored) {
                    // Try the next JavaBean style before falling back to field access.
                }
            }
            Class<?> current = type;
            while (current != null && current != Object.class) {
                try {
                    Field field = current.getDeclaredField(property);
                    field.setAccessible(true);
                    return field.get(value);
                } catch (ReflectiveOperationException ignored) {
                    current = current.getSuperclass();
                }
            }
            throw new IllegalStateException("Cannot read property " + property + " from " + type.getName());
        }

        private static void writeResponse(Object response, String methodName, Object value) {
            Optional<Method> writer = findResponseWriter(response.getClass(), methodName);
            if (writer.isPresent()) {
                writeResponse(response, writer.orElseThrow(), value);
                return;
            }
            throw new IllegalStateException("Cannot find response method " + methodName
                    + " on " + response.getClass().getName());
        }

        private static void writeResponse(Object response, Method method, Object value) {
            try {
                method.invoke(response, value);
            } catch (ReflectiveOperationException | IllegalArgumentException e) {
                throw new IllegalStateException("Cannot write repository query response with "
                        + method.getName(), e);
            }
        }

        private static Optional<Method> findResponseWriter(Class<?> responseType, String methodName) {
            for (Method method : responseType.getMethods()) {
                if (methodName.equals(method.getName()) && method.getParameterCount() == 1) {
                    return Optional.of(method);
                }
            }
            return Optional.empty();
        }

        private Object queryCollection(HydrationRule rule, Object keyValue, Method responseWriter, Object[] args) {
            Class<?> valueType = collectionElementType(responseWriter);
            List<?> values = queryCollectionValues(rule, keyValue, args, valueType);
            Class<?> responseType = responseWriter.getParameterTypes()[0];
            if (responseType.isArray()) {
                Object array = Array.newInstance(responseType.getComponentType(), values.size());
                for (int i = 0; i < values.size(); i++) {
                    Array.set(array, i, values.get(i));
                }
                return array;
            }
            return values;
        }

        private List<?> queryCollectionValues(HydrationRule rule, Object keyValue, Object[] args, Class<?> valueType) {
            if (rule.queryForm()) {
                return queryRows(rule, queryPredicates(rule, args), valueType);
            }
            Class<?> readType = rule.readType(valueType);
            if (rule.keyTargets().size() == 1) {
                HydrationRule.KeyTarget firstKey = rule.firstKey();
                var rows = rule.readLocked()
                        ? repositorySupplier.get().findByForUpdate(rule.objectType(), List.of(firstKey.repositoryObjectIdPath()), List.of(keyValue), readType)
                        : repositorySupplier.get().findBy(rule.objectType(), firstKey.repositoryObjectIdPath(), keyValue, readType);
                ExecutionTrace.query(rule.objectType(), List.of(keyValue), rows.size());
                return projectRows(rule, rows, valueType);
            }
            List<String> repositoryPaths = new ArrayList<>();
            List<Object> keyValues = new ArrayList<>();
            for (int i = 0; i < rule.keyTargets().size(); i++) {
                HydrationRule.KeyTarget target = rule.keyTargets().get(i);
                repositoryPaths.add(target.repositoryObjectIdPath());
                keyValues.add(i == 0 ? keyValue : keyValues(rule, args).get(i));
            }
            var rows = rule.readLocked() ? repositorySupplier.get().findByForUpdate(rule.objectType(), repositoryPaths, keyValues, readType)
                    : repositorySupplier.get().findBy(rule.objectType(), repositoryPaths, keyValues, readType);
            ExecutionTrace.query(rule.objectType(), keyValues, rows.size());
            return projectRows(rule, rows, valueType);
        }

        private List<?> queryRows(HydrationRule rule, Optional<List<RepositoryPredicate>> bound, Class<?> valueType) {
            if (bound.isEmpty()) {
                ExecutionTrace.query(rule.objectType(), List.of(), 0);
                return List.of();
            }
            var predicates = bound.orElseThrow();
            var rows = repositorySupplier.get().findWhere(rule.objectType(), predicates, rule.limit(),
                    rule.readLocked(), rule.readType(valueType));
            if (ExecutionTrace.enabled()) {
                var keys = predicates.stream().flatMap(predicate -> predicate.values().stream()).toList();
                ExecutionTrace.query(rule.objectType(), keys, rows.size());
            }
            return projectRows(rule, rows, valueType);
        }

        private static Optional<List<RepositoryPredicate>> queryPredicates(HydrationRule rule, Object[] args) {
            List<RepositoryPredicate> result = new ArrayList<>();
            List<String> tuplePaths = new ArrayList<>();
            List<Object> tupleValues = new ArrayList<>();
            RepositoryPredicate.Condition tupleCondition = null;
            for (var target : rule.keyTargets()) {
                var condition = target.condition();
                String column = target.repositoryObjectIdPath();
                if (condition == RepositoryPredicate.Condition.IN) {
                    var values = membershipValues(queryArgument(args, target), target.blankKey());
                    if (values.isEmpty()) return Optional.empty();
                    result.add(new RepositoryPredicate(condition, List.of(column), values));
                    continue;
                }
                Object value;
                var rewrite = rule.keyRewrites().get(column);
                if (rewrite == null) {
                    value = boundQueryValue(args, target);
                } else {
                    try {
                        value = rewrite.resolve(path -> {
                            var original = rule.keyTargets().stream()
                                    .filter(key -> path.equals(key.repositoryObjectIdPath())).findFirst().orElseThrow();
                            Object resolved = boundQueryValue(args, original);
                            if (resolved == null) throw new MissingQueryValue();
                            return (String) resolved;
                        });
                    } catch (MissingQueryValue missing) {
                        return Optional.empty();
                    }
                    if (value instanceof String text && text.isBlank()) return Optional.empty();
                }
                if (value == null) return Optional.empty();
                if (target.tuple()) {
                    tuplePaths.add(column);
                    tupleValues.add(value);
                    tupleCondition = condition;
                } else {
                    result.add(new RepositoryPredicate(condition, List.of(column), List.of(value), rule.descending() && condition.range()));
                }
            }
            if (tupleCondition != null) result.add(new RepositoryPredicate(tupleCondition, tuplePaths, tupleValues, rule.descending()));
            return Optional.of(result);
        }

        private static final class MissingQueryValue extends RuntimeException { }

        private static Object boundQueryValue(Object[] args, HydrationRule.KeyTarget target) {
            if (target.constantTerm()) return target.constant();
            Object source = querySource(args, target);
            if (source == null) return null;
            String path = target.objectIdPath();
            Object value = "@value".equals(path) ? source : readPath(source, path);
            return queryValue(value, target.blankKey(), BlankReadKeys.contains(source, path));
        }

        private static Object queryArgument(Object[] args, HydrationRule.KeyTarget target) {
            Object source = querySource(args, target);
            return source == null || "@value".equals(target.objectIdPath()) ? source : readPath(source, target.objectIdPath());
        }

        private static Object querySource(Object[] args, HydrationRule.KeyTarget target) {
            int index = target.argumentIndex();
            return args == null || index < 0 || index >= args.length ? null : args[index];
        }

        private static List<Object> membershipValues(Object source, BlankKey blankKey) {
            if (source == null) return List.of();
            var values = new java.util.LinkedHashSet<Object>();
            if (source instanceof Iterable<?> collection) {
                for (Object value : collection) values.add(queryValue(value, blankKey, false));
            } else if (source.getClass().isArray()) {
                for (int i = 0; i < Array.getLength(source); i++) values.add(queryValue(Array.get(source, i), blankKey, false));
            } else {
                throw new IllegalArgumentException("QUERY_IN_ARGUMENT");
            }
            values.remove(null);
            return List.copyOf(values);
        }

        private static Object queryValue(Object value, BlankKey blankKey, boolean explicitBlank) {
            if (blankKey != null && blankKey.matches(value)) return blankKey.canonical();
            return value instanceof CharSequence text && text.toString().isBlank() && !explicitBlank ? null : value;
        }

        private List<?> projectRows(HydrationRule rule, List<?> rows, Class<?> valueType) {
            if (rule.resultProjection() == null) return rows;
            return rows.stream().map(row -> rule.projectRow(row, valueType)).toList();
        }

        private static boolean isCollectionWriter(Method responseWriter) {
            Class<?> responseType = responseWriter.getParameterTypes()[0];
            return responseType.isArray() || List.class.isAssignableFrom(responseType);
        }

        private static Class<?> collectionElementType(Method responseWriter) {
            Class<?> responseType = responseWriter.getParameterTypes()[0];
            if (responseType.isArray()) {
                return responseType.getComponentType();
            }
            Type genericType = responseWriter.getGenericParameterTypes()[0];
            if (genericType instanceof ParameterizedType parameterizedType) {
                Type argument = parameterizedType.getActualTypeArguments()[0];
                if (argument instanceof Class<?> elementType) {
                    return elementType;
                }
            }
            throw new IllegalStateException("Repository query response method " + responseWriter.getName()
                    + " must declare a concrete List element type.");
        }

        private Object invokeObject(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "toString" -> delegate.toString();
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                default -> throw new IllegalStateException("Unsupported Object method " + method.getName());
            };
        }
    }
}
