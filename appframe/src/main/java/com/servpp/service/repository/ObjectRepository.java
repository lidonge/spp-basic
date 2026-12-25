package com.servpp.service.repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Objects;

public interface ObjectRepository {
    /** Identity of the resource whose local transaction is shared by repository calls.
     * Implementations return the same object only when executeInTransaction actually joins
     * that resource's current transaction. Unknown resources must not be coalesced. */
    default Object transactionResourceIdentity() { return null; }

    /** Execute a local Saga stage against this repository's own resource. */
    default void executeInTransaction(Runnable action) { action.run(); }

    /** This repository with its reads and writes on {@code connection}, the caller's transaction (NGR LocalTx). */
    default ObjectRepository on(java.sql.Connection connection) { return this; }

    /** Invocation-local reads. A null connection requests the original resource, including any open transaction. */
    default ObjectRepository readView(java.sql.Connection borrowed) {
        if (borrowed == null) return this;
        throw new UnsupportedOperationException("QUERY_SOURCE_UNSUPPORTED");
    }

    /** The JDBC connection of the business transaction in progress on this repository's resource, if any. */
    default java.util.Optional<java.sql.Connection> transactionConnection() { return java.util.Optional.empty(); }

    /**
     * The stored state of one object before a SAGA stage writes it, read on the transaction in progress (NGR),
     * or null when this repository cannot put it back (the committed stage then needs compensation it cannot get).
     */
    default WriteImage writeImage(String objectType, String objectId, Object value) { return null; }

    @FunctionalInterface
    interface ConnectionWork<T> { T apply(java.sql.Connection connection) throws java.sql.SQLException; }

    /** Run read-only SQL on the open business transaction's connection, or on a short-lived one when none is open. */
    default <T> T withQueryConnection(ConnectionWork<T> work) {
        throw new UnsupportedOperationException("QUERY_CONNECTION_UNSUPPORTED");
    }

    void save(String objectType, String objectId, Object value);

    /** {@link #save}, reporting whether this call inserted the row (false: it overwrote the stored one). */
    default boolean saveWritten(String objectType, String objectId, Object value) {
        throw new UnsupportedOperationException("Repository does not report whether a save inserted");
    }

    default void verifyWriteTransaction() {
        throw new UnsupportedOperationException("Repository has no declared-transaction write support");
    }

    default void insert(String objectType, String objectId, Object value) {
        throw new UnsupportedOperationException("Repository does not support insert-only writes");
    }

    default void insertIfAbsent(String objectType, String objectId, Object value) {
        throw new UnsupportedOperationException("Repository does not support insert-if-absent writes");
    }

    /** {@link #insertIfAbsent}, reporting whether this call inserted the row (false: it was already there, nothing written). */
    default boolean insertIfAbsentWritten(String objectType, String objectId, Object value) {
        throw new UnsupportedOperationException("Repository does not support insert-if-absent writes");
    }

    default void update(String objectType, String objectId, Object value) {
        throw new UnsupportedOperationException("Repository does not support update-only writes");
    }

    /** Default APP updates require a reliable query revision and an atomic conditional write. */
    default void updateFromRead(String objectType, String objectId, Object value) {
        throw new UnsupportedOperationException("PERSISTENCE_OPTIMISTIC_UPDATE_UNSUPPORTED");
    }

    default void delete(String objectType, String objectId) {
        throw new UnsupportedOperationException("Repository does not support delete-only writes");
    }

    default void compareAndSet(String objectType, String objectId, Object value,
                               String versionPath, Object expectedVersion) {
        throw new UnsupportedOperationException("Repository does not support atomic version-checked writes");
    }

    /** Prepare only transient metadata after a predicate miss; this does not identify or persist the participant. */
    default void prepareUnidentifiedParticipant(String objectType,Object participant) { }

    default java.util.Map<String,Object> platformFacts(String objectType,String objectId) { return java.util.Map.of(); }
    default void compareAndSetPlatform(String objectType,String objectId,Object value,String column,Object expectedVersion) {
        throw new UnsupportedOperationException("Repository does not support APP platform version checks");
    }

    Optional<?> find(String objectType, String objectId);

    /** Lock an exact identity in the caller's existing declared transaction. */
    default <T> Optional<T> findForUpdate(String objectType, String objectId, Class<T> type) {
        throw new UnsupportedOperationException("Repository does not support declared-transaction locked reads");
    }

    default <T> Optional<T> find(String objectType, String objectId, Class<T> type) {
        return find(objectType, objectId).map(value -> {
            if (!type.isInstance(value)) {
                throw new IllegalStateException(objectType + " " + objectId
                        + " is not a " + type.getName() + ": " + value.getClass().getName());
            }
            return type.cast(value);
        });
    }

    default <T> T require(String objectType, String objectId, Class<T> type) {
        return find(objectType, objectId, type)
                .orElseThrow(() -> new IllegalStateException(objectType + " not found: " + objectId));
    }

    default <T> List<T> findAll(String objectType, Class<T> type) {
        throw new UnsupportedOperationException("Object repository does not support collection query.");
    }

    default <T> List<T> findBy(String objectType, String keyPath, Object keyValue, Class<T> type) {
        throw new UnsupportedOperationException("Object repository does not support filtered collection query.");
    }

    default <T> List<T> findBy(String objectType, List<String> keyPaths, List<?> keyValues, Class<T> type) {
        if (keyPaths == null || keyValues == null || keyPaths.size() != keyValues.size()) {
            throw new IllegalArgumentException("Object repository composite query keys and values must match.");
        }
        if (keyPaths.isEmpty()) {
            return findAll(objectType, type);
        }
        List<T> values = findBy(objectType, keyPaths.get(0), keyValues.get(0), type);
        if (keyPaths.size() == 1 || values.isEmpty()) {
            return values;
        }
        List<T> filtered = new ArrayList<>();
        for (T value : values) {
            boolean matches = true;
            for (int i = 1; i < keyPaths.size(); i++) {
                if (!Objects.equals(readPath(value, keyPaths.get(i)), keyValues.get(i))) {
                    matches = false;
                    break;
                }
            }
            if (matches) {
                filtered.add(value);
            }
        }
        return List.copyOf(filtered);
    }

    /** Runs a generated query ({@link TableQuery}) with the terms its service binder produced. */
    default <T> List<T> findWhere(String objectType, TableQuery query, Object[] bound, Class<T> type) {
        throw new UnsupportedOperationException("PERSISTENCE_TABLE_NOT_GENERATED: " + objectType);
    }

    /** Explicit null match in a bounded lookup, distinct from a missing input. */
    enum NullPredicate { IS_NULL }

    default <T> Optional<T> findUniqueBy(String objectType, List<String> paths, List<?> values, Class<T> type,
                                         String rejectionCode, boolean locked) {
        throw new UnsupportedOperationException("Repository does not support bounded unique reads");
    }

    default <T> List<T> findByForUpdate(String objectType, List<String> keyPaths, List<?> keyValues, Class<T> type) {
        throw new UnsupportedOperationException("Repository does not support transaction-protected filtered reads");
    }

    /** Missing data returns false without modifying the lookup target; storage failures still throw. */
    default <T> boolean hydrateIfPresent(String objectType, String objectId, T target) {
        throw new UnsupportedOperationException("Repository does not support optional hydration");
    }

    <T> T hydrate(String objectType, String objectId, T target);

    private static Object readPath(Object value, String keyPath) {
        Object current = value;
        for (String segment : keyPath.split("\\.")) {
            current = readProperty(current, segment);
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    private static Object readProperty(Object value, String propertyName) {
        if (value == null || propertyName == null || propertyName.isBlank()) {
            return null;
        }
        Class<?> type = value.getClass();
        return com.servpp.service.ngr.ModelFacts.readLoose(value, propertyName);
    }

    private static boolean propertyMatches(String actual, String expected) {
        return normalized(actual).equals(normalized(expected));
    }

    private static String normalized(String value) {
        return value == null ? "" : value.replace("_", "").replace(".", "").toLowerCase(Locale.ROOT);
    }
}
