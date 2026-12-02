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
 * The generated application booted in-process on a private in-memory H2 store, as S++ tests run it. One instance per
 * test (functional) or per test class (unit). Needs H2 on the test classpath, like the generated demos.
 */
public final class SppTestApp implements AutoCloseable {
    public final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    public final String domain;
    public final String jdbcUrl;
    public final LocalGeneratedServiceRuntime runtime;
    private final String urlProperty;
    private final String previousUrl;

    private SppTestApp(String domain, String application, String urlProperty) {
        this.domain = domain;
        this.urlProperty = urlProperty == null || urlProperty.isBlank() ? "spp." + application + ".datasource-url" : urlProperty;
        this.jdbcUrl = "jdbc:h2:mem:spptest_" + UUID.randomUUID().toString().replace('-', '_') + ";DB_CLOSE_DELAY=-1";
        this.previousUrl = System.getProperty(this.urlProperty);
        System.setProperty(this.urlProperty, jdbcUrl);
        DefaultServiceContainer.getInstance().clear();
        runtime = LocalGeneratedServiceRuntime.jsonSnapshots(
                new DriverManagerJdbcDataSource("org.h2.Driver", jdbcUrl, null, null), mapper, ignored -> null);
        GeneratedApplicationDeployment.install(runtime, application);
    }

    public static SppTestApp start(String domain, String application, String urlProperty) {
        return new SppTestApp(domain, application, urlProperty);
    }

    /** Service catalogue of one domain: qualified name to implementing class name. */
    public static Properties catalogue(String domain) {
        Properties values = new Properties();
        try (var input = SppTestApp.class.getResourceAsStream("/META-INF/spp/domains/" + domain + "/services.properties")) {
            if (input == null) throw new IllegalStateException("S++ test: domain '" + domain
                    + "' has no generated service catalogue; is the domain name right and the project compiled?");
            values.load(input);
        } catch (IOException failure) { throw new IllegalStateException(failure); }
        return values;
    }

    @Override public void close() {
        com.servpp.service.transaction.DefaultTransactionManager.clearLastContext();
        DefaultServiceContainer.getInstance().clear();
        com.servpp.service.runtime.CrossDomainHook.clear();
        if (previousUrl == null) System.clearProperty(urlProperty); else System.setProperty(urlProperty, previousUrl);
        try (var connection = java.sql.DriverManager.getConnection(jdbcUrl); var statement = connection.createStatement()) {
            statement.execute("SHUTDOWN");
        } catch (java.sql.SQLException ignored) { /* best effort: the in-memory store is private to this test */ }
    }
}
