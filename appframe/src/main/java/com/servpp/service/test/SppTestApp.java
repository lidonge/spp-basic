package com.servpp.service.test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.GeneratedApplicationDeployment;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.server.DefaultServiceContainer;
import java.io.IOException;
import java.util.Properties;
import java.util.UUID;

/**
 * The generated application booted in-process on a private in-memory H2 store for each test case.
 * H2 must be available on the test classpath.
 */
public final class SppTestApp implements AutoCloseable {
    private static final java.util.concurrent.locks.ReentrantLock RUNTIME = new java.util.concurrent.locks.ReentrantLock();
    public final ObjectMapper mapper = com.servpp.service.interfaces.DecimalJson.configure(
            new ObjectMapper().findAndRegisterModules());
    public final String domain;
    public final String jdbcUrl;
    public final LocalGeneratedServiceRuntime runtime;
    /** Domains deployed with the application under test; null when the test runs a single generated domain. */
    public final java.util.List<String> deployedDomains;
    private final String urlProperty;
    private final String previousUrl;
    private boolean closed;

    private SppTestApp(String domain, String application, String urlProperty) {
        this.domain = domain;
        String selected = application == null ? defaultApplication(domain) : application;
        this.urlProperty = urlProperty == null || urlProperty.isBlank()
                ? "spp." + (selected == null ? domain : selected) + ".datasource-url" : urlProperty;
        this.jdbcUrl = "jdbc:h2:mem:spptest_" + UUID.randomUUID().toString().replace('-', '_') + ";DB_CLOSE_DELAY=-1";
        this.previousUrl = System.getProperty(this.urlProperty);
        System.setProperty(this.urlProperty, jdbcUrl);
        DefaultServiceContainer.getInstance().clear();
        runtime = LocalGeneratedServiceRuntime.forLocalTests(
                new DriverManagerJdbcDataSource("org.h2.Driver", jdbcUrl, null, null), mapper);
        java.util.List<String> deployed = null;
        try {
            if (GeneratedApplicationDeployment.isPresent()) {
                var deployment = GeneratedApplicationDeployment.install(runtime, selected);
                deployed = java.util.List.of(deployment.getProperty("domains").split(","));
                if (!deployed.contains(domain))
                    throw new IllegalArgumentException("Domain " + domain + " is not deployed in application " + selected);
            } else {
                runtime.loadPhysicalRuntimeCatalog("/META-INF/spp/physical.properties");
                runtime.registerGeneratedServices("/META-INF/spp/services.properties");
            }
            installGeneratedCatalogs();
        } catch (RuntimeException | Error failure) {
            cleanup();
            throw failure;
        }
        this.deployedDomains = deployed;
    }

    /** Interim spptest host: installs the typed catalogs the compiler listed (S8's test facade replaces this with direct calls). */
    public static void installGeneratedCatalogs() {
        try (var input = SppTestApp.class.getResourceAsStream("/META-INF/spp/catalogs.txt")) {
            if (input == null) return;
            for (String name : new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\\R")) {
                if (name.isBlank()) continue;
                ((com.servpp.service.interfaces.GeneratedCatalog) Class.forName(name.trim()).getConstructor().newInstance()).install();
            }
        } catch (IOException | ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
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

    private static String defaultApplication(String domain) {
        if (!GeneratedApplicationDeployment.isPresent()) return null;
        var applications = properties("/META-INF/spp/applications.properties");
        String name = null;
        for (int index = 0; index < Integer.parseInt(applications.getProperty("application.count", "0")); index++) {
            String prefix = "application." + index + ".";
            if (!java.util.List.of(applications.getProperty(prefix + "domains").split(",")).contains(domain)) continue;
            if (name != null) throw new IllegalArgumentException(
                    "Domain " + domain + " has multiple deployments. Declare application <name> in the test file.");
            name = applications.getProperty(prefix + "name");
        }
        if (name == null) throw new IllegalArgumentException("No application deploys domain " + domain);
        return name;
    }

    /** Service catalogue of one domain: qualified name to implementing class name. */
    public static Properties catalogue(String domain) {
        return properties(GeneratedApplicationDeployment.isPresent()
                ? "/META-INF/spp/domains/" + domain + "/services.properties" : "/META-INF/spp/services.properties");
    }

    private static Properties properties(String resource) {
        var values = new Properties();
        try (var input = SppTestApp.class.getResourceAsStream(resource)) {
            if (input == null) throw new IllegalArgumentException("Missing generated catalogue " + resource);
            values.load(input);
        } catch (IOException failure) { throw new IllegalStateException(failure); }
        return values;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try { cleanup(); }
        finally { RUNTIME.unlock(); }
    }

    private void cleanup() {
        com.servpp.service.transaction.DefaultTransactionManager.clearLastContext();
        DefaultServiceContainer.getInstance().clear();
        com.servpp.service.runtime.CrossDomainHook.clear();
        if (previousUrl == null) System.clearProperty(urlProperty); else System.setProperty(urlProperty, previousUrl);
        try (var connection = java.sql.DriverManager.getConnection(jdbcUrl); var statement = connection.createStatement()) {
            statement.execute("SHUTDOWN");
        } catch (java.sql.SQLException ignored) { /* best effort: the in-memory store is private to this test */ }
    }
}
