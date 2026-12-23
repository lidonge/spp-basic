package com.servpp.service.repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

import javax.sql.DataSource;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.servpp.service.Service;
import com.servpp.service.server.DefaultServiceContainer;
import com.servpp.service.transaction.TransactionalService;

public class GeneratedServiceRuntime {
    private JdbcObjectSnapshotStore snapshotStore;
    private ObjectRepository objectRepository;
    private final Function<String, Object> currentObjectResolver;

    private java.util.function.Consumer<Service> installCheck = service -> { };
    private RepositoryHydratingServiceProxy.RoleIdentityResolver roleIdentityResolver =
            RepositoryHydratingServiceProxy.RoleIdentityResolver.none();

    public GeneratedServiceRuntime(JdbcObjectSnapshotStore snapshotStore,
                                   JsonObjectSnapshotRepository objectRepository,
                                   Function<String, Object> currentObjectResolver) {
        this(snapshotStore, (ObjectRepository) objectRepository, currentObjectResolver);
    }

    public GeneratedServiceRuntime(JdbcObjectSnapshotStore snapshotStore,
                                   ObjectRepository objectRepository,
                                   Function<String, Object> currentObjectResolver) {
        this.snapshotStore = snapshotStore;
        this.objectRepository = objectRepository;
        this.currentObjectResolver = objectType -> CurrentObjectContext.find(objectType)
                .orElseGet(() -> currentObjectResolver == null ? null : currentObjectResolver.apply(objectType));
    }

    public static GeneratedServiceRuntime jsonSnapshots(DataSource dataSource, ObjectMapper objectMapper,
                                                        Function<String, Object> currentObjectResolver) {
        JdbcObjectSnapshotStore snapshotStore =
                new JdbcObjectSnapshotStore(dataSource, value -> toJson(objectMapper, value));
        return new GeneratedServiceRuntime(snapshotStore,
                new JsonObjectSnapshotRepository(snapshotStore, objectMapper), currentObjectResolver);
    }

    public JdbcObjectSnapshotStore getSnapshotStore() {
        return snapshotStore;
    }

    public ObjectRepository getRepository() {
        return objectRepository;
    }

    public GeneratedServiceRuntime installJsonSnapshotRepository(JdbcObjectSnapshotStore snapshotStore,
                                                                 ObjectMapper objectMapper) {
        this.snapshotStore = snapshotStore;
        this.objectRepository = new JsonObjectSnapshotRepository(snapshotStore, objectMapper);
        return this;
    }

    public GeneratedServiceRuntime installObjectRepository(JdbcObjectSnapshotStore objectStore,
                                                           ObjectMapper objectMapper) {
        this.snapshotStore = objectStore;
        this.objectRepository = new JdbcObjectRepository(objectStore, objectMapper);
        return this;
    }

    public JsonObjectSnapshotRepository getObjectRepository() {
        if (objectRepository instanceof JsonObjectSnapshotRepository repository) {
            return repository;
        }
        throw new IllegalStateException("Object repository is not a JSON snapshot repository: "
                + objectRepository.getClass().getName());
    }

    /** A check every installed service must pass (the local runtime's PHY backend check); it never wraps. */
    public GeneratedServiceRuntime checkInstalledServices(java.util.function.Consumer<Service> installCheck) {
        this.installCheck = installCheck == null ? service -> { } : installCheck;
        return this;
    }

    public GeneratedServiceRuntime resolveRepositoryRoleIdentities(
            RepositoryHydratingServiceProxy.RoleIdentityResolver roleIdentityResolver) {
        this.roleIdentityResolver = roleIdentityResolver == null
                ? RepositoryHydratingServiceProxy.RoleIdentityResolver.none()
                : roleIdentityResolver;
        return this;
    }

    public Optional<Object> findCurrentObject(String objectType) {
        return Optional.ofNullable(currentObjectResolver.apply(objectType));
    }



    /** Registers a service the generated application constructed (and wired) under its own name, after the install check. */
    public Service register(DefaultServiceContainer services, Service service) {
        install(service);
        services.registerService(service.getName(), service);
        return service;
    }

    /** The runtime resources passed to the generated application, which hands them to each service's {@code sppWire}. */
    public ServiceWiring wiring() {
        return new ServiceWiring(this::getRepository, roleIdentityResolver, currentObjectResolver);
    }

    /**
     * Installs a generated service (NGR): the install check runs and the service itself is returned. The generated
     * application already wired it ({@code sppWire}); nothing wraps or decorates it.
     */
    public Service install(Service service) {
        com.servpp.service.ngr.QuantumCall.bindPerformerLookup((type, id) -> {
            boolean lock = com.servpp.service.ngr.QuantumStores.process().getQuantumAccessAdapter().locksRepositoryRows();
            if (getRepository() instanceof JdbcObjectRepository jdbc && jdbc.versionedRowExists(type, id, lock)) return true;
            return lock ? getSnapshotStore().findForUpdate(type, id).isPresent() : getSnapshotStore().find(type, id).isPresent();
        });
        installCheck.accept(service);
        return service;
    }

    private static String simpleName(String typeName) {
        if (typeName == null || typeName.isBlank()) {
            return "";
        }
        int index = typeName.lastIndexOf('.');
        return index < 0 ? typeName : typeName.substring(index + 1);
    }

    private static String toJson(ObjectMapper objectMapper, Object value) {
        com.servpp.service.ngr.ModelFacts.requireAcyclic(value);
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize generated service object snapshot", e);
        }
    }

}
