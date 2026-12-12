package com.servpp.service.repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import com.servpp.service.DelegatingService;
import com.servpp.service.runtime.LocalDomainServices;

/**
 * The rule constants of the repository reads emitted into generated services ({@link RepositoryReads}) and the
 * role-identity resolution they share with the transaction participants. (The generic hydrating proxy that used to
 * interpret these rules around a service is gone; NGR S3.)
 */
public final class RepositoryHydratingServiceProxy {
    private RepositoryHydratingServiceProxy() {
    }

    /**
     * The repository a deployed query service hydrates from, for the generated direct scenario path (APP
     * {@code scenarioPath: direct}), or null when the service is not wrapped by a hydrating proxy.
     */
    public static ObjectRepository directRepository(Object service) {
        for (Object current = service; current != null; ) {
            if (current instanceof RepositoryReadsAware reads)
                return reads.repositoryReads() == null ? null : reads.repositoryReads().repository();
            current = current instanceof DelegatingService wrapper ? wrapper.getDelegateService() : null;
        }
        return null;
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

        /** Condition of one key target: equality (default), a range bound or a value-set membership. */
        public enum Condition {
            EQ, IN, GT, GE, LT, LE;

            public boolean range() { return this != EQ && this != IN; }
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

        Class<?> readType(Class<?> targetType) {
            return resultProjection == null ? targetType : resultProjection.rowType();
        }

        Object projectRow(Object row, Class<?> targetType) {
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
                                HydrationRule.Condition condition, boolean tuple,
                                boolean constantTerm, Object constant) {
            public KeyTarget {
                if (condition == null) condition = HydrationRule.Condition.EQ;
            }

            public KeyTarget(int argumentIndex, String objectType, String objectIdPath,
                             String repositoryObjectIdPath, BlankKey blankKey,
                             HydrationRule.Condition condition, boolean tuple) {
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
                        HydrationRule.Condition.EQ, false);
            }

            public KeyTarget condition(String name, boolean tupleMember) {
                return new KeyTarget(argumentIndex, objectType, objectIdPath, repositoryObjectIdPath, blankKey,
                        HydrationRule.Condition.valueOf(name), tupleMember, constantTerm, constant);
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
}
