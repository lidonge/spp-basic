package com.servpp.lang.models.app;

import java.util.List;
import java.util.Map;

public record RepositoryHydrationRule(String objectType,
                                      List<KeyTarget> keyTargets,
                                      String responseMethodName, String repositoryName,
                                      boolean appDdlInferred,
                                      String sourceHint,
                                      Map<String, List<KeyTerm>> keyRewrites,
                                      int limit, boolean queryForm, boolean descending) {
    /** Condition of one key target: equality (default), a range bound or a value-set membership. */
    public enum Op { EQ, IN, GT, GE, LT, LE }

    public RepositoryHydrationRule(String objectType, List<KeyTarget> keyTargets,
                                   String responseMethodName, String repositoryName,
                                   boolean appDdlInferred, String sourceHint,
                                   Map<String, List<KeyTerm>> keyRewrites) {
        this(objectType, keyTargets, responseMethodName, repositoryName, appDdlInferred, sourceHint, keyRewrites, 0, false, false);
    }

    public RepositoryHydrationRule(String objectType, List<KeyTarget> keyTargets,
                                   String responseMethodName, String repositoryName,
                                   boolean appDdlInferred, String sourceHint,
                                   Map<String, List<KeyTerm>> keyRewrites, int limit, boolean queryForm) {
        this(objectType, keyTargets, responseMethodName, repositoryName, appDdlInferred,
                sourceHint, keyRewrites, limit, queryForm, false);
    }

    public RepositoryHydrationRule {
        if ((objectType == null || objectType.isBlank()) && keyTargets != null && !keyTargets.isEmpty()) {
            objectType = keyTargets.get(0).getObjectType();
        }
        keyTargets = keyTargets == null ? List.of() : List.copyOf(keyTargets);
        sourceHint = sourceHint == null || sourceHint.isBlank() ? null : sourceHint;
        keyRewrites = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(keyRewrites));
    }

    public RepositoryHydrationRule(String objectType, List<KeyTarget> keyTargets,
                                   String responseMethodName, String repositoryName,
                                   boolean appDdlInferred, String sourceHint) {
        this(objectType, keyTargets, responseMethodName, repositoryName, appDdlInferred, sourceHint, Map.of());
    }

    public RepositoryHydrationRule withKeyRewrites(Map<String, List<KeyTerm>> rewrites) {
        return new RepositoryHydrationRule(objectType, keyTargets, responseMethodName, repositoryName,
                appDdlInferred, sourceHint, rewrites, limit, queryForm, descending);
    }

    public RepositoryHydrationRule(List<KeyTarget> keyTargets,
                                   String responseMethodName, String repositoryName) {
        this(null, keyTargets, responseMethodName, repositoryName);
    }

    public RepositoryHydrationRule(String objectType,
                                   List<KeyTarget> keyTargets,
                                   String responseMethodName, String repositoryName) {
        this(objectType, keyTargets, responseMethodName, repositoryName, false);
    }

    public RepositoryHydrationRule(String objectType,
                                   List<KeyTarget> keyTargets,
                                   String responseMethodName, String repositoryName,
                                   boolean appDdlInferred) {
        this(objectType, keyTargets, responseMethodName, repositoryName, appDdlInferred, null);
    }

    public RepositoryHydrationRule(int argumentIndex, String objectPath,
                                   String responseMethodName, String repositoryName) {
        this(null, List.of(new KeyTarget(argumentIndex, objectPath)), responseMethodName, repositoryName);
    }

    public RepositoryHydrationRule(int argumentIndex, String objectPath, String responseMethodName) {
        this(argumentIndex, objectPath, responseMethodName, null);
    }

    public int argumentIndex() {
        return firstKey().argumentIndex();
    }

    public String objectPath() {
        return firstKey().objectPath();
    }

    public String getObjectType() {
        return objectType;
    }

    public String getObjectIdPath() {
        return objectIdPath(objectPath());
    }

    public KeyTarget firstKey() {
        if (keyTargets.isEmpty()) {
            throw new IllegalStateException("Repository hydration rule must declare at least one key target.");
        }
        return keyTargets.get(0);
    }

    public static String objectType(String objectPath) {
        int index = objectPath.indexOf('.');
        return index < 0 ? objectPath : objectPath.substring(0, index);
    }

    public static String objectIdPath(String objectPath) {
        int index = objectPath.indexOf('.');
        return index < 0 ? "" : objectPath.substring(index + 1);
    }

    public record KeyTerm(String text, boolean literal) { }

    /**
     * One where-term. {@code constant} is the Java expression of a named business constant the column is compared with
     * (the term then reads no parameter: {@code objectPath} is {@code Type.@constant}), else null.
     */
    public record KeyTarget(int argumentIndex, String objectPath, String repositoryObjectPath, Op op, boolean tuple, String constant) {
        public KeyTarget(int argumentIndex, String objectPath, String repositoryObjectPath, Op op, boolean tuple) {
            this(argumentIndex, objectPath, repositoryObjectPath, op, tuple, null);
        }
        public boolean isConstant() { return constant != null; }
        public KeyTarget(int argumentIndex, String objectPath, String repositoryObjectPath) {
            this(argumentIndex, objectPath, repositoryObjectPath, Op.EQ, false);
        }
        public KeyTarget(int argumentIndex, String objectPath) {
            this(argumentIndex, objectPath, objectPath);
        }
        /** A target written by parameter name; the signature index is not resolved yet. */
        public boolean isUnresolved() { return argumentIndex < 0; }

        public boolean isPlatform() { return getObjectIdPath().startsWith("@platform:"); }
        public boolean isSingleton() { return "@singleton".equals(getObjectIdPath()); }
        public String getObjectType() {
            return objectType(objectPath);
        }

        public String getObjectIdPath() {
            return objectIdPath(objectPath);
        }

        public String getRepositoryObjectIdPath() {
            return objectIdPath(repositoryObjectPath);
        }
    }
}
