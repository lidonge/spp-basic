package com.servpp.service.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.servpp.service.Service;
import com.servpp.service.idempotency.BusinessIdempotencyManager;
import com.servpp.service.repository.GeneratedServiceRuntime;
import com.servpp.service.repository.GeneratedWiring;
import com.servpp.service.repository.JdbcObjectRepository;
import com.servpp.service.repository.JdbcObjectSnapshotStore;
import com.servpp.service.repository.ServiceWiring;
import com.servpp.service.server.DefaultServiceContainer;
import java.util.List;
import java.util.function.Function;
import javax.sql.DataSource;

/** JDBC handles passed to the generated application's DataSources and configure methods. */
public final class LocalResources {
    private final LocalPhysicalRuntime physicalRuntime;
    private final GeneratedServiceRuntime generatedServiceRuntime;
    private final ObjectMapper snapshotMapper;
    private final DataSource localTestDataSource;
    private List<String> bypassServices = List.of();

    public LocalResources(DataSource source, ObjectMapper mapper, Function<String, Object> resolver) {
        this(source, mapper, resolver, null);
    }

    private LocalResources(DataSource source, ObjectMapper mapper, Function<String, Object> resolver, DataSource injected) {
        physicalRuntime = LocalPhysicalRuntime.jdbc(source);
        generatedServiceRuntime = GeneratedServiceRuntime.jsonSnapshots(source, mapper, resolver);
        // Dates in snapshot maps use the same ISO representation as generated models.
        snapshotMapper = mapper.copy().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .registerModule(SppDateTimeJson.outputModule());
        localTestDataSource = injected;
    }

    /** Redirect every configured JDBC resource to one isolated test database. */
    public static LocalResources forLocalTests(DataSource source, ObjectMapper mapper) {
        return new LocalResources(source, mapper, ignored -> null, java.util.Objects.requireNonNull(source));
    }

    public LocalPhysicalRuntime getPhysicalRuntime() { return physicalRuntime; }
    public GeneratedServiceRuntime getGeneratedServiceRuntime() { return generatedServiceRuntime; }
    public ServiceWiring wiring() { return generatedServiceRuntime.wiring(); }

    /** Explicit test injection supplied to the generated DataSources constructor. */
    public DataSource testDataSource() { return localTestDataSource; }

    public void bypassServices(List<String> services) { bypassServices = List.copyOf(services); }

    public void install() {
        physicalRuntime.install();
        BusinessIdempotencyManager.setFrameworkBypassServices(bypassServices);
    }

    public void clear() {
        physicalRuntime.clear();
        generatedServiceRuntime.getSnapshotStore().clear();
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

    /** Publish already-wired services for adapters that use the process container. */
    public void install(GeneratedApplication application) {
        install();
        var container = DefaultServiceContainer.getInstance();
        for (var service : application.services().values()) generatedServiceRuntime.register(container, service);
    }

    /** Unit fixtures that construct individual services must supply their wiring explicitly. */
    public List<Service> installServices(List<? extends Service> services) {
        var wiring = wiring();
        for (Service service : services)
            if (service instanceof GeneratedWiring wired) wired.sppWire(wiring);
        install();
        var container = DefaultServiceContainer.getInstance();
        for (var service : services) generatedServiceRuntime.register(container, service);
        return List.copyOf(services);
    }
}
