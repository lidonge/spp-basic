package com.servpp.service.repository;

import java.util.function.Function;
import java.util.function.Supplier;

/** The runtime resources a generated service's {@link GeneratedWiring#sppWire} may take, created once at install. */
public final class ServiceWiring {
    private final Supplier<ObjectRepository> repository;
    private final RepositoryHydratingServiceProxy.RoleIdentityResolver roleIdentities;
    private final Function<String, Object> currentObjects;

    public ServiceWiring(Supplier<ObjectRepository> repository,
                         RepositoryHydratingServiceProxy.RoleIdentityResolver roleIdentities,
                         Function<String, Object> currentObjects) {
        this.repository = repository;
        this.roleIdentities = roleIdentities;
        this.currentObjects = currentObjects;
    }

    /** The object repository of the runtime (resolved at each use: the runtime may replace it). */
    public Supplier<ObjectRepository> repository() { return repository; }

    /** The repository reads of a service with APP repository read rules. */
    public RepositoryReads reads() { return new RepositoryReads(repository, roleIdentities); }

    /** The snapshot writes of an update with APP snapshot rules on transaction resource {@code resourceId}. */
    public SnapshotWrites snapshots(String resourceId) {
        return new SnapshotWrites(resourceId, repository, roleIdentities, currentObjects);
    }
}
