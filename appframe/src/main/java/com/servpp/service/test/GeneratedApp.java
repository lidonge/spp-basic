package com.servpp.service.test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.repository.JdbcObjectSnapshotStore;
import com.servpp.service.repository.ObjectRepository;
import com.servpp.service.runtime.GeneratedApplicationDeployment;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.transaction.JdbcQuantumJournalStore;
import javax.sql.DataSource;

/**
 * The one entry point generator tests, demos and samples use to boot a generated application in-process and call its
 * services. It is the only test-side class that names the application runtime; the generated {@code <App>Application}
 * constructs and wires the services, this class installs them.
 */
public final class GeneratedApp {
    private final LocalGeneratedServiceRuntime runtime;

    private GeneratedApp(LocalGeneratedServiceRuntime runtime) { this.runtime = runtime; }

    /** A runtime over {@code dataSource}; call {@link #install(String)} to deploy an application on it. */
    public static GeneratedApp boot(DataSource dataSource, ObjectMapper mapper) {
        return new GeneratedApp(LocalGeneratedServiceRuntime.jsonSnapshots(dataSource, mapper, ignored -> null));
    }

    /** Boot the generated application {@code applicationName}: its generated class constructs and wires every service. */
    public GeneratedApp install(String applicationName) {
        GeneratedApplicationDeployment.install(runtime, applicationName);
        return this;
    }

    /** The runtime resources a generated {@code <App>Application} constructed by the caller passes to its services. */
    public com.servpp.service.repository.ServiceWiring wiring() { return runtime.wiring(); }

    /** Install the services of a generated application the caller constructed (check and register; no decoration). */
    public GeneratedApp install(com.servpp.service.runtime.GeneratedApplication application) {
        runtime.install(application);
        return this;
    }

    /** Transitional (S7, extension-points section 7): decorate a service the generated Application constructed. */
    public com.servpp.service.Service deploy(com.servpp.service.Service service) { return runtime.deploy(service); }

    /** Drop every deployed service (between test cases). */
    public static void reset() { com.servpp.service.server.DefaultServiceContainer.getInstance().clear(); }

    /** Make the deployed application ready to serve (physical backends). */
    public void install() { runtime.install(); }


    /** Run the service named {@code <domain>.<service>} with a typed request; returns its typed response. */
    public Object execute(String qualifiedService, Object request) {
        return runtime.executeGeneratedService(qualifiedService, request);
    }

    public ObjectRepository repository() { return runtime.getRepository(); }

    public JdbcQuantumJournalStore journal() { return runtime.getQuantumJournalStore(); }

    public JdbcObjectSnapshotStore snapshots() { return runtime.getSnapshotStore(); }

    /** Declared participant (request property) names of a deployed service. */
    public static java.util.List<String> participantNames(String domain, String service) {
        var deployed = com.servpp.service.server.DefaultServiceContainer.getInstance().getService(domain, service);
        return ((com.servpp.service.runtime.ScopeMetadataProvider) deployed).getServiceParameterNames();
    }

    /** Serve {@code request} the way the HTTP ingress would. */
    public Object ingress(String qualifiedService, Object request, String caller, String serial) {
        install();
        return com.servpp.service.runtime.RemoteServiceIngress.execute(
                com.servpp.service.server.DefaultServiceContainer.getInstance().getService(qualifiedService),
                request, caller, serial);
    }

    /** Replace the request-idempotency store of the deployment (null selects the JDBC default). */
    public void requestStore(com.servpp.service.idempotency.RequestIdempotencyStore store) {
        runtime.getPhysicalRuntime().setRequestStore(store);
    }

    /** Run a locally generated atomic service directly (calculation tests). */
    public Object invokeAtomic(String qualifiedService, Object request) {
        return com.servpp.service.runtime.AtomicServiceTesting.invokeAtomic(runtime, qualifiedService, request);
    }
}
