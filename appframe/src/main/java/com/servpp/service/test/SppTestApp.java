package com.servpp.service.test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.GeneratedApplication;
import com.servpp.service.runtime.GeneratedApplications;
import com.servpp.service.runtime.LocalResources;
import com.servpp.service.runtime.SppDateTimeJson;
import com.servpp.service.server.DefaultServiceContainer;
import java.util.UUID;

/**
 * The generated application booted in-process on a private in-memory H2 store for each test case: the generated
 * {@code <App>Application} constructs and wires every service; nothing is discovered from catalogs.
 * H2 must be available on the test classpath.
 */
public final class SppTestApp implements AutoCloseable {
    private static final java.util.concurrent.locks.ReentrantLock RUNTIME = new java.util.concurrent.locks.ReentrantLock();
    public final ObjectMapper mapper = com.servpp.service.ngr.CycleCut.on(com.servpp.service.interfaces.DecimalJson.configure(
            new ObjectMapper().findAndRegisterModules().registerModule(SppDateTimeJson.outputModule())));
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
            observeTest();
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

    /** Tells the evidence source a test begins; an adapter that exposes none has nothing to tell. */
    private void observeTest() {
        var evidence = journal();
        if (evidence != null) evidence.observeTest();
    }

    /** The quantum evidence of this test, or null when the quantum access adapter exposes none. */
    QuantumTestEvidence journal() {
        var adapter = runtime.getPhysicalRuntime().getQuantumAccessAdapter();
        if (!(adapter instanceof QuantumTestEvidence)) runtime.install();
        return evidenceFor(adapter, () -> runtime.getPhysicalRuntime().getQuantumJournalStore());
    }

    /** The quantum access adapter of this test, for messages. */
    String adapterName() {
        return runtime.getPhysicalRuntime().getQuantumAccessAdapter().getClass().getName();
    }

    private static boolean isLocalJournal(com.servpp.service.transaction.QuantumAccessAdapter adapter) {
        return adapter instanceof com.servpp.service.transaction.SettlementQuantumAccessAdapter settlement
                && settlement.getService() instanceof com.servpp.service.transaction.JournalQuantumSettlement
                || adapter instanceof com.servpp.service.extension.MissingQuantumStoreAdapter;
    }

    /**
     * The quantum movements and balances a test is checked against: the local journal for a local journal adapter,
     * the adapter's own for one that exposes {@link QuantumTestEvidence}, otherwise null. An adapter that settles
     * outside the local journal (a quantum service, TCC) leaves it empty, so reading it would prove nothing.
     */
    static QuantumTestEvidence evidenceFor(com.servpp.service.transaction.QuantumAccessAdapter adapter,
                                           java.util.function.Supplier<? extends QuantumTestEvidence> local) {
        if (adapter instanceof QuantumTestEvidence external) return external;
        return isLocalJournal(adapter) ? local.get() : null;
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
