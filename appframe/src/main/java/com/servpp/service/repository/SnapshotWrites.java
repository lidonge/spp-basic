package com.servpp.service.repository;

import com.servpp.service.ngr.LocalTx;
import com.servpp.service.transaction.BusinessTraceContext;
import com.servpp.service.transaction.TransactionContext;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The APP scope snapshot writes of a generated update (NGR): the generator emits one call per snapshot rule in the
 * update's {@code $body}, at the rule's timing (before the body, after it, or before the LocalTx commits), with the
 * rule's object type, source and id paths as literals. This class only performs one write: it resolves the object id
 * (the role identity first, as the old snapshot participant did) and saves the object on the update's transaction.
 * The runtime provides the role identity and current-object resolvers when it installs the service ({@link Aware}).
 */
public final class SnapshotWrites {
    /** A generated update with snapshot rules: the runtime hands it its resolvers at install. */
    public interface Aware {
        void configureSnapshotWrites(SnapshotWrites writes);
    }

    /** The stored evidence of a {@code snapshot(transaction)} rule. */
    public record TransactionSnapshotEvidence(String globalSerialNumber, String transactionId, String resourceId, String phase,
                                              long capturedAtEpochMillis) {
        public String traceId() {
            return globalSerialNumber;
        }
    }

    private final String resourceId;
    private final Supplier<ObjectRepository> repositories;
    private final RepositoryHydratingServiceProxy.RoleIdentityResolver roleIdentities;
    private final Function<String, Object> currentObjects;

    public SnapshotWrites(String resourceId, Supplier<ObjectRepository> repositories,
                          RepositoryHydratingServiceProxy.RoleIdentityResolver roleIdentities,
                          Function<String, Object> currentObjects) {
        this.resourceId = resourceId;
        this.repositories = repositories;
        this.roleIdentities = roleIdentities == null ? RepositoryHydratingServiceProxy.RoleIdentityResolver.none() : roleIdentities;
        this.currentObjects = currentObjects == null ? type -> null : currentObjects;
    }

    /** The snapshot repository on the update's LocalTx (no connection: the repository itself). */
    public ObjectRepository on(LocalTx tx) {
        ObjectRepository repository = repositories == null ? null : repositories.get();
        if (repository == null) throw new IllegalStateException("PERSISTENCE_REPOSITORY_NOT_BOUND");
        return tx == null || tx.connection() == null ? repository : repository.on(tx.connection());
    }

    /** {@code snapshot(arg.path...)}: the call argument {@code value}. */
    public void argument(ObjectRepository repository, String objectType, Object value, Object[] arguments, String... idPaths) {
        save(repository, objectType, value, objectId(objectType, value, arguments, idPaths));
    }

    /** {@code snapshot(current(Type.path...))}: the current object of the request. */
    public void current(ObjectRepository repository, String objectType, String idPath, Object[] arguments, String... idPaths) {
        Object value = CurrentObjectContext.find(objectType, idPath).orElseGet(() -> currentObjects.apply(objectType));
        save(repository, objectType, value, value == null ? null : objectId(objectType, value, arguments, idPaths));
    }

    /** {@code snapshot(transaction)}: the transaction evidence of {@code phase}. */
    public void transaction(ObjectRepository repository, LocalTx tx, String phase) {
        TransactionContext context = tx == null ? null : tx.quantumContext();
        String serial = context == null || context.getGlobalSerialNumber() == null
                ? BusinessTraceContext.currentGlobalSerialNumber().orElse(null) : context.getGlobalSerialNumber();
        if (serial == null || serial.isBlank())
            throw new IllegalStateException("Object snapshot TransactionSnapshot requires a current business trace id.");
        var evidence = new TransactionSnapshotEvidence(serial, context == null ? null : context.getId(),
                resourceId, phase, System.currentTimeMillis());
        save(repository, "TransactionSnapshot", evidence, serial);
    }

    private static void save(ObjectRepository repository, String objectType, Object value, String objectId) {
        if (value == null) throw new IllegalStateException("Object snapshot " + objectType + " requires a non-null object.");
        if (objectId == null || objectId.isBlank())
            throw new IllegalStateException("Object snapshot " + objectType + " requires a non-empty object id.");
        repository.save(objectType, objectId, value);
    }

    private String objectId(String objectType, Object value, Object[] arguments, String[] idPaths) {
        Optional<RepositoryHydratingServiceProxy.RoleIdentity> identity = roleIdentities.resolve(objectType, arguments)
                .filter(item -> item.complete() && item.keyValues().size() == idPaths.length);
        if (identity.isPresent()) return join(identity.get().keyValues());
        if (idPaths.length == 1) { Object id = read(value, idPaths[0]); return id == null ? null : id.toString(); }
        List<Object> values = new ArrayList<>();
        for (String path : idPaths) values.add(read(value, path));
        return join(values);
    }

    private static String join(List<Object> values) {
        if (values == null || values.isEmpty()) return null;
        List<String> strings = new ArrayList<>();
        for (Object value : values) {
            if (value == null || value.toString().isBlank()) return null;
            strings.add(value.toString());
        }
        return strings.size() == 1 ? strings.get(0) : CompositeObjectId.encode(strings);
    }

    private static Object read(Object value, String path) {
        Object current = value;
        if (path == null || path.isBlank()) return current;
        for (String property : path.split("\\.")) {
            if (current == null) return null;
            if (!(current instanceof java.util.Map<?, ?>) && !com.servpp.service.ngr.ModelFacts.hasProperty(current, property))
                throw new IllegalStateException("Cannot read property " + property + " from " + current.getClass().getName());
            current = com.servpp.service.ngr.ModelFacts.readOrNull(current, property);
        }
        return current;
    }
}
