package com.servpp.service.repository;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.function.Function;
import java.util.function.Supplier;

import javax.sql.DataSource;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.servpp.service.Scenario;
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

    /** A check every installed service must pass (the local runtime's PHY backend check, A-433); it never wraps. */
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



    public Service register(DefaultServiceContainer services, Service service) {
        install(service);
        services.registerService(service.getName(), service);
        return service;
    }

    public List<Service> registerFromProperties(DefaultServiceContainer services, String resourceName) {
        Properties properties = loadProperties(resourceName);
        return registerFromProperties(services, properties);
    }

    public Service registerFromProperties(DefaultServiceContainer services, String resourceName, String serviceName) {
        Properties properties = loadProperties(resourceName);
        return registerFromProperties(services, properties, resourceName, serviceName);
    }

    public Service registerFromProperties(DefaultServiceContainer services, InputStream stream, String serviceName) {
        return registerFromProperties(services, loadProperties(stream), "stream", serviceName);
    }

    private Service registerFromProperties(DefaultServiceContainer services, Properties properties,
                                           String sourceName, String serviceName) {
        String className = properties.getProperty(serviceName);
        if (className == null) {
            throw new IllegalStateException("Generated service " + serviceName
                    + " is not declared in " + sourceName);
        }
        return register(services, instantiate(serviceDefinition(serviceName, className)));
    }

    public List<Service> registerFromProperties(DefaultServiceContainer services, InputStream stream) {
        return registerFromProperties(services, loadProperties(stream));
    }

    private Properties loadProperties(String resourceName) {
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        InputStream stream = classLoader == null
                ? GeneratedServiceRuntime.class.getResourceAsStream(resourceName)
                : classLoader.getResourceAsStream(stripLeadingSlash(resourceName));
        if (stream == null) {
            throw new IllegalStateException("Cannot find generated service registry " + resourceName);
        }
        return loadProperties(stream);
    }

    private Properties loadProperties(InputStream stream) {
        Properties properties = new Properties();
        try (InputStream input = stream) {
            properties.load(input);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load generated service registry", e);
        }
        return properties;
    }

    private List<Service> registerFromProperties(DefaultServiceContainer services, Properties properties) {
        List<ServiceDefinition> atomicServices = new ArrayList<>();
        List<ServiceDefinition> scenarioServices = new ArrayList<>();
        for (String serviceName : properties.stringPropertyNames()) {
            ServiceDefinition definition = serviceDefinition(serviceName, properties.getProperty(serviceName));
            if (Scenario.class.isAssignableFrom(definition.type())) {
                scenarioServices.add(definition);
            } else {
                atomicServices.add(definition);
            }
        }
        // Transitional (NGR S7): callees are constructor parameters, so a service is built after the services it calls.
        var byName = new java.util.LinkedHashMap<String, ServiceDefinition>();
        for (var definition : atomicServices) byName.put(definition.serviceName(), definition);
        for (var definition : scenarioServices) byName.put(definition.serviceName(), definition);
        List<ServiceDefinition> ordered = new ArrayList<>();
        var visiting = new java.util.LinkedHashSet<String>();
        var visited = new java.util.HashSet<String>();
        for (var definition : atomicServices) orderByConstructor(definition, byName, visiting, visited, ordered);
        for (var definition : scenarioServices) orderByConstructor(definition, byName, visiting, visited, ordered);
        List<Service> registered = new ArrayList<>();
        for (ServiceDefinition definition : ordered) {
            registered.add(register(services, instantiate(definition)));
        }
        return registered;
    }

    private void orderByConstructor(ServiceDefinition definition, java.util.Map<String, ServiceDefinition> definitions,
                                    java.util.Set<String> visiting, java.util.Set<String> visited,
                                    List<ServiceDefinition> ordered) {
        String name = definition.serviceName();
        if (visited.contains(name)) return;
        if (!visiting.add(name)) throw new IllegalStateException("Cyclic generated service dependencies: " + visiting + " -> " + name);
        for (var constructor : definition.type().getConstructors()) {
            for (Class<?> parameter : constructor.getParameterTypes()) {
                String callee = DefaultServiceContainer.calleeName(parameter);
                var dependency = definitions.get(callee);
                if (dependency == null) dependency = definitions.get(callee.substring(callee.indexOf('.') + 1));
                if (dependency != null) orderByConstructor(dependency, definitions, visiting, visited, ordered);
            }
        }
        visiting.remove(name); visited.add(name); ordered.add(definition);
    }

    /**
     * Installs a generated service (NGR): its generated {@code sppWire} takes the resources its APP rules need, the
     * install check runs, and the service itself is returned. Nothing wraps or decorates it.
     */
    public Service install(Service service) {
        if (service instanceof GeneratedWiring wired)
            wired.sppWire(new ServiceWiring(this::getRepository, roleIdentityResolver, currentObjectResolver));
        com.servpp.service.ngr.QuantumCall.bindPerformerLookup((type, id) -> {
            boolean lock = com.servpp.service.ngr.QuantumStores.process().getQuantumAccessAdapter().locksRepositoryRows();
            if (getRepository() instanceof JdbcObjectRepository jdbc && jdbc.versionedRowExists(type, id, lock)) return true;
            return lock ? getSnapshotStore().findForUpdate(type, id).isPresent() : getSnapshotStore().find(type, id).isPresent();
        });
        installCheck.accept(service);
        return service;
    }


    private ServiceDefinition serviceDefinition(String serviceName, String className) {
        try {
            return new ServiceDefinition(serviceName, Class.forName(className));
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("Cannot load generated service " + serviceName
                    + " from " + className, e);
        }
    }

    private Service instantiate(ServiceDefinition definition) {
        try {
            Object service = DefaultServiceContainer.construct(definition.type(), DefaultServiceContainer.getInstance());
            if (!(service instanceof Service)) {
                throw new IllegalStateException(definition.type().getName() + " is not a Service");
            }
            return (Service) service;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot instantiate generated service " + definition.serviceName()
                    + " from " + definition.type().getName(), e);
        }
    }

    private String stripLeadingSlash(String resourceName) {
        return resourceName.startsWith("/") ? resourceName.substring(1) : resourceName;
    }

    private static String simpleName(String typeName) {
        if (typeName == null || typeName.isBlank()) {
            return "";
        }
        int index = typeName.lastIndexOf('.');
        return index < 0 ? typeName : typeName.substring(index + 1);
    }

    private static String toJson(ObjectMapper objectMapper, Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize generated service object snapshot", e);
        }
    }

    private record ServiceDefinition(String serviceName, Class<?> type) {
    }
}
