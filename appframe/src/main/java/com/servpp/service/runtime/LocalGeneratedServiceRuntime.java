package com.servpp.service.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.Service;
import com.servpp.service.quantum.settlement.ProvisionResponse;
import com.servpp.service.repository.ObjectRepository;
import com.servpp.service.test.GeneratedApp;
import com.servpp.service.transaction.JdbcQuantumJournalStore;
import com.servpp.service.transaction.SettlementQuantumAccessAdapter;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import javax.sql.DataSource;

/** @deprecated Source compatibility for separately compiled runners. Use GeneratedApp directly. */
@Deprecated(forRemoval = true)
public interface LocalGeneratedServiceRuntime {
    static GeneratedApp jsonSnapshots(DataSource source, ObjectMapper mapper, Function<String, Object> resolver) {
        return new GeneratedApp(new LocalResources(source, mapper, resolver));
    }

    GeneratedApp install(String name);
    LocalResources resources();
    Object execute(String name, Object request);

    default Object executeGeneratedService(String name, Object request) { return execute(name, request); }
    default LocalPhysicalRuntime getPhysicalRuntime() { return resources().getPhysicalRuntime(); }
    default ObjectRepository getRepository() { return resources().getGeneratedServiceRuntime().getRepository(); }
    default JdbcQuantumJournalStore getQuantumJournalStore() { return getPhysicalRuntime().getQuantumJournalStore(); }
    default List<Service> installServices(List<? extends Service> services) { return resources().installServices(services); }

    default List<ProvisionResponse> provisionQuantumObject(String objectId, Map<String, ?> initialValues) {
        resources().install();
        if (!(getPhysicalRuntime().getQuantumAccessAdapter() instanceof SettlementQuantumAccessAdapter adapter))
            throw new IllegalStateException("Runtime quantum access adapter does not support QService provisioning.");
        return adapter.provisionObject(objectId, initialValues);
    }

    default PhysicalRuntimeCatalog loadPhysicalRuntimeCatalog(java.io.InputStream ignored) {
        throw new UnsupportedOperationException("Runtime PHY loading was removed. Regenerate the application and use bootLocal.");
    }
}
