package com.servpp.service.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import javax.sql.DataSource;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.servpp.service.Service;
import com.servpp.service.idempotency.BusinessIdempotencyManager;
import com.servpp.service.idempotency.JdbcBusinessIdempotencyStore;
import com.servpp.service.repository.CurrentObjectContext;
import com.servpp.service.repository.GeneratedServiceRuntime;
import com.servpp.service.repository.JdbcObjectRepository;
import com.servpp.service.repository.JdbcObjectSnapshotStore;
import com.servpp.service.repository.JsonObjectSnapshotRepository;
import com.servpp.service.repository.ObjectRepository;
import com.servpp.service.server.DefaultServiceContainer;
import com.servpp.service.transaction.JdbcQuantumJournalStore;
import com.servpp.service.transaction.JdbcSagaLogStore;
import com.servpp.service.transaction.QuantumAttributeValue;
import com.servpp.service.transaction.QuantumJournalEntry;
import com.servpp.service.transaction.SettlementQuantumAccessAdapter;
import com.servpp.service.quantum.settlement.ProvisionResponse;

/** Technical JDBC handles for local hosts. The generated application selects and wires all resources. */
public final class LocalGeneratedServiceRuntime {
    private final LocalPhysicalRuntime physicalRuntime;
    private final GeneratedServiceRuntime generatedServiceRuntime;
    // Snapshot facts state a Date as ISO text, the model's wire form, also when they are held as maps (quantum
    // projection) rather than as annotated models; [y,m,d] arrays never match the APP table image.
    private final ObjectMapper snapshotMapper;
    private final List<Service> registeredGeneratedServices = new ArrayList<>();
    private DataSource localTestDataSource;
    private List<String> bypassServices = List.of();

    public LocalGeneratedServiceRuntime(LocalPhysicalRuntime physicalRuntime,
                                        GeneratedServiceRuntime generatedServiceRuntime) {
        this(physicalRuntime, generatedServiceRuntime, new ObjectMapper());
    }

    private LocalGeneratedServiceRuntime(LocalPhysicalRuntime physicalRuntime,
                                         GeneratedServiceRuntime generatedServiceRuntime,
                                         ObjectMapper objectMapper) {
        this.physicalRuntime = physicalRuntime;
        this.generatedServiceRuntime = generatedServiceRuntime;
        this.snapshotMapper = objectMapper.copy()
                .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    }

    public static LocalGeneratedServiceRuntime jsonSnapshots(DataSource dataSource, ObjectMapper objectMapper,
                                                            Function<String, Object> currentObjectResolver) {
        return new LocalGeneratedServiceRuntime(
                LocalPhysicalRuntime.jdbc(dataSource),
                GeneratedServiceRuntime.jsonSnapshots(dataSource, objectMapper, currentObjectResolver),
                objectMapper);
    }

    /** Redirect all configured JDBC resources to the same private test connection provider. */
    public static LocalGeneratedServiceRuntime forLocalTests(DataSource dataSource, ObjectMapper mapper) {
        var runtime = jsonSnapshots(dataSource, mapper, ignored -> null);
        runtime.localTestDataSource = java.util.Objects.requireNonNull(dataSource);
        return runtime;
    }

    /** @deprecated Only for source compatibility with the pinned spp-distributed client tests.
     * Regenerate the application and call {@link GeneratedApplications#bootLocal} instead. */
    @Deprecated(forRemoval = true)
    public PhysicalRuntimeCatalog loadPhysicalRuntimeCatalog(java.io.InputStream ignored) {
        throw new UnsupportedOperationException("Runtime PHY loading was removed. Regenerate the application and use bootLocal.");
    }

    /** The object repository of this runtime, for S++ test fixtures and assertions. */
    public com.servpp.service.repository.ObjectRepository objectRepository() { return generatedServiceRuntime.getRepository(); }

    /** Explicit test injection supplied to the generated DataSources constructor. */
    public DataSource testDataSource() { return localTestDataSource; }

    public void bypassServices(List<String> services) { bypassServices = List.copyOf(services); }

    public void install() {
        physicalRuntime.install();
        BusinessIdempotencyManager.setFrameworkBypassServices(bypassServices);
    }

    public void clear() {
        physicalRuntime.clear();
        getSnapshotStore().clear();
        BusinessIdempotencyManager.clearFrameworkBypassServices();
    }

    public void snapshots(DataSource source, String table) {
        generatedServiceRuntime.installJsonSnapshotRepository(
                new JdbcObjectSnapshotStore(source, this::toJson, table), snapshotMapper);
    }

    public JdbcObjectRepository jdbcRepository(DataSource source, String table) {
        generatedServiceRuntime.installObjectRepository(
                new JdbcObjectSnapshotStore(source, this::toJson, table), snapshotMapper);
        return (JdbcObjectRepository) generatedServiceRuntime.getRepository();
    }

    private String toJson(Object value) {
        try {
            return snapshotMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("Cannot serialize object snapshot", e);
        }
    }

    /** The runtime resources the generated application passes to each service's generated {@code sppWire}. */
    public com.servpp.service.repository.ServiceWiring wiring() { return generatedServiceRuntime.wiring(); }

    /**
     * Installs the services of a generated application (NGR): the compiler has checked the bindings (A-433).
     */
    public List<Service> install(GeneratedApplication application) {
        return installWired(List.copyOf(application.services().values()));
    }

    /**
     * Installs services a test or host constructed itself (no generated application): each {@link
     * com.servpp.service.repository.GeneratedWiring} service is wired, then registered as above.
     */
    public List<Service> installServices(List<? extends Service> services) {
        var wiring = wiring();
        for (Service service : services)
            if (service instanceof com.servpp.service.repository.GeneratedWiring wired) wired.sppWire(wiring);
        return installWired(List.copyOf(services));
    }

    private List<Service> installWired(List<Service> services) {
        install();
        var container = DefaultServiceContainer.getInstance();
        for (Service service : services) {
            generatedServiceRuntime.register(container, service);
            registeredGeneratedServices.removeIf(item -> item.getName().equals(service.getName()));
            registeredGeneratedServices.add(service);
        }
        return services;
    }

    public List<Service> getRegisteredGeneratedServices() { return List.copyOf(registeredGeneratedServices); }

    public Object executeGeneratedService(String serviceName, Object request) {
        return executeGeneratedService(DefaultServiceContainer.getInstance(), serviceName, request);
    }

    public Object executeGeneratedService(DefaultServiceContainer services, String serviceName, Object request) {
        install();
        Service service = services.getService(serviceName);
        if (service == null) {
            throw new IllegalStateException("Generated S++ service is not registered: " + serviceName);
        }
        if (service instanceof com.servpp.service.ngr.RoleAttaching roles) roles.sppAttachRoles(request);

        return GeneratedServiceEntry.dispatch(service, () -> CurrentObjectContext.withObjects(new Object[] { request }, () -> service.execute(request)));
    }

    public Optional<String> idempotencyKey(String serviceName, Object request) {
        install();
        return BusinessIdempotencyManager.idempotencyKey(serviceName, request);
    }

    public List<QuantumJournalEntry> findQuantumJournalEntries() {
        install();
        return getQuantumJournalStore().findAll();
    }

    public List<QuantumAttributeValue> findCurrentQuantumValues() {
        install();
        return getQuantumJournalStore().findCurrentValues();
    }

    public List<ProvisionResponse> provisionQuantumObject(
            String objectId, Map<String, ?> initialValues) {
        install();
        if (!(physicalRuntime.getQuantumAccessAdapter()
                instanceof SettlementQuantumAccessAdapter adapter)) {
            throw new IllegalStateException(
                    "Runtime quantum access adapter does not support QService provisioning.");
        }
        return adapter.provisionObject(objectId, initialValues);
    }

    public JdbcQuantumJournalStore getQuantumJournalStore() {
        return physicalRuntime.getQuantumJournalStore();
    }

    public JdbcBusinessIdempotencyStore getIdempotencyStore() {
        return physicalRuntime.getIdempotencyStore();
    }

    public JdbcSagaLogStore getSagaLogStore() {
        return physicalRuntime.getSagaLogStore();
    }

    public LocalPhysicalRuntime getPhysicalRuntime() {
        return physicalRuntime;
    }

    public GeneratedServiceRuntime getGeneratedServiceRuntime() {
        return generatedServiceRuntime;
    }

    public JdbcObjectSnapshotStore getSnapshotStore() {
        return generatedServiceRuntime.getSnapshotStore();
    }

    public ObjectRepository getRepository() {
        return generatedServiceRuntime.getRepository();
    }

    public JsonObjectSnapshotRepository getObjectRepository() {
        return generatedServiceRuntime.getObjectRepository();
    }

}
