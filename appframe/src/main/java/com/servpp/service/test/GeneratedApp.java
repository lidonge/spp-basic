package com.servpp.service.test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.repository.JdbcObjectSnapshotStore;
import com.servpp.service.repository.ObjectRepository;
import com.servpp.service.runtime.GeneratedApplication;
import com.servpp.service.runtime.GeneratedApplications;
import com.servpp.service.runtime.GeneratedServiceEntry;
import com.servpp.service.runtime.LocalResources;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.transaction.JdbcQuantumJournalStore;
import javax.sql.DataSource;

/** In-process entry point for tests and demos. Each call belongs to the selected generated application. */
@SuppressWarnings("removal")
public final class GeneratedApp implements LocalGeneratedServiceRuntime {
    private final LocalResources resources;
    private GeneratedApplication application;

    public GeneratedApp(LocalResources resources) { this.resources = resources; }

    public LocalResources resources() { return resources; }
    public GeneratedApplication application() { return application; }

    public static GeneratedApp boot(DataSource dataSource, ObjectMapper mapper) {
        return new GeneratedApp(new LocalResources(dataSource, mapper, ignored -> null));
    }

    public GeneratedApp installOnlyApplication() { return install((String) null); }

    /** A missing name is valid only when the generated index declares exactly one application. */
    public GeneratedApp install(String name) {
        var index = GeneratedApplications.load();
        return install(index.bootLocal(name == null ? index.applicationOf(null) : name, resources));
    }

    /** The runtime resources a generated {@code <App>Application} constructed by the caller passes to its services. */
    public com.servpp.service.repository.ServiceWiring wiring() { return resources.wiring(); }

    /** Install the services of a generated application the caller constructed (check and register; no decoration). */
    public GeneratedApp install(GeneratedApplication application) {
        resources.install(application);
        this.application = application;
        return this;
    }

    /** Drop every deployed service (between test cases). */
    public static void reset() { com.servpp.service.server.DefaultServiceContainer.getInstance().clear(); }

    /** Make the deployed application ready to serve (physical backends). */
    public void install() { resources.install(); }

    /** Run the service named {@code <domain>.<service>} with a typed request; returns its typed response. */
    public Object execute(String qualifiedService, Object request) {
        install();
        return GeneratedServiceEntry.executeLocal(service(qualifiedService), request);
    }

    private com.servpp.service.Service service(String name) {
        if (application == null) throw new IllegalStateException("Install a generated application before calling " + name);
        var service = application.services().get(name);
        if (service == null) throw new IllegalStateException("Generated S++ service is not registered: " + name);
        return service;
    }

    public ObjectRepository repository() { return resources.getGeneratedServiceRuntime().getRepository(); }

    public JdbcQuantumJournalStore journal() { return resources.getPhysicalRuntime().getQuantumJournalStore(); }

    public JdbcObjectSnapshotStore snapshots() { return resources.getGeneratedServiceRuntime().getSnapshotStore(); }

    /** Declared participant (request property) names of a deployed service. */
    public static java.util.List<String> participantNames(String domain, String service) {
        var deployed = com.servpp.service.server.DefaultServiceContainer.getInstance().getService(domain, service);
        return ((com.servpp.service.runtime.ScopeMetadataProvider) deployed).getServiceParameterNames();
    }

    /** Serve {@code request} the way the HTTP ingress would. */
    public Object ingress(String qualifiedService, Object request, String caller, String serial) {
        install();
        return com.servpp.service.runtime.RemoteServiceIngress.execute(
                service(qualifiedService),
                request, caller, serial);
    }

    /** Replace the request-idempotency store of the deployment (null selects the JDBC default). */
    public void requestStore(com.servpp.service.idempotency.RequestIdempotencyStore store) {
        resources.getPhysicalRuntime().setRequestStore(store);
    }

    /** Run a locally generated atomic service directly (calculation tests). */
    public Object invokeAtomic(String qualifiedService, Object request) {
        resources.install();
        return com.servpp.service.runtime.AtomicServiceTesting.invokeAtomic(application, qualifiedService, request);
    }
}
