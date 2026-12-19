package com.servpp.service.test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.GeneratedApplication;
import com.servpp.service.runtime.GeneratedApplications;
import com.servpp.service.runtime.LocalResources;
import com.servpp.service.server.DefaultServiceContainer;
import java.util.UUID;

/**
 * The generated application booted in-process on a private in-memory H2 store for each test case: the generated
 * {@code <App>Application} constructs and wires every service; nothing is discovered from catalogs.
 * H2 must be available on the test classpath.
 */
public final class SppTestApp implements AutoCloseable {
    private static final java.util.concurrent.locks.ReentrantLock RUNTIME = new java.util.concurrent.locks.ReentrantLock();
    public final ObjectMapper mapper = com.servpp.service.interfaces.DecimalJson.configure(
            new ObjectMapper().findAndRegisterModules());
    public final String domain;
    public final String jdbcUrl;
    public final LocalResources runtime;
    /** The generated application under test. */
    public final GeneratedApplication application;
    /** Every generated service of the project, in every domain (fake diagnostics). */
    public final java.util.Set<String> sourceServices;
    /** Domains deployed with the application under test; null when the test runs a single generated domain. */
    public final java.util.List<String> deployedDomains;
    private final String urlProperty;
    private final String previousUrl;
    private boolean closed;

    private SppTestApp(String domain, String application, String urlProperty) {
        this.domain = domain;
        var index = GeneratedApplications.load();
        String selected = application == null ? index.applicationOf(index.domainCatalogs() ? domain : null) : application;
        this.urlProperty = urlProperty == null || urlProperty.isBlank()
                ? "spp." + selected + ".datasource-url" : urlProperty;
        this.jdbcUrl = "jdbc:h2:mem:spptest_" + UUID.randomUUID().toString().replace('-', '_') + ";DB_CLOSE_DELAY=-1";
        this.previousUrl = System.getProperty(this.urlProperty);
        System.setProperty(this.urlProperty, jdbcUrl);
        com.servpp.service.repository.SharedReadCaches.invalidateAll();
        DefaultServiceContainer.getInstance().clear();
        runtime = LocalResources.forLocalTests(
                new DriverManagerJdbcDataSource("org.h2.Driver", jdbcUrl, null, null), mapper);
        try {
            this.application = index.bootLocal(selected, runtime);
            runtime.install(this.application);
            journal().observeTest();
            if (!this.application.domains().contains(domain))
                throw new IllegalArgumentException("Domain " + domain + " is not deployed in application " + selected);
        } catch (RuntimeException | Error failure) {
            cleanup();
            throw failure;
        }
        this.sourceServices = index.sourceServices();
        this.deployedDomains = index.domainCatalogs() ? this.application.domains() : null;
    }

    com.servpp.service.repository.ObjectRepository repository() {
        return runtime.getGeneratedServiceRuntime().getRepository();
    }

    QuantumTestEvidence journal() {
        if (runtime.getPhysicalRuntime().getQuantumAccessAdapter() instanceof QuantumTestEvidence external) return external;
        runtime.install();
        return runtime.getPhysicalRuntime().getQuantumJournalStore();
    }

    public static SppTestApp start(String domain, String application, String urlProperty) {
        RUNTIME.lock();
        try {
            return new SppTestApp(domain, application, urlProperty);
        } catch (RuntimeException | Error failure) {
            RUNTIME.unlock();
            throw failure;
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try { cleanup(); }
        finally { RUNTIME.unlock(); }
    }

    private void cleanup() {
        try {
            if (application instanceof AutoCloseable resource) resource.close();
        } catch (Exception failure) {
            throw new IllegalStateException("Application shutdown failed", failure);
        } finally {
            cleanupDatabase();
        }
    }

    private void cleanupDatabase() {
        com.servpp.service.ngr.QuantumStores.clearLastContext();
        // The private database of this test goes away: rows a shared read cache (readCache: caffeine) kept are stale.
        com.servpp.service.repository.SharedReadCaches.invalidateAll();
        DefaultServiceContainer.getInstance().clear();
        com.servpp.service.runtime.CrossDomainHook.clear();
        if (previousUrl == null) System.clearProperty(urlProperty); else System.setProperty(urlProperty, previousUrl);
        try (var connection = java.sql.DriverManager.getConnection(jdbcUrl); var statement = connection.createStatement()) {
            statement.execute("SHUTDOWN");
        } catch (java.sql.SQLException ignored) { /* best effort: the in-memory store is private to this test */ }
    }
}
