package com.servpp.generated;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.env.MapPropertySource;

/** Give each generated Spring test context a fresh schema on the requested PostgreSQL server. */
public final class DateTimePgInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override public void initialize(ConfigurableApplicationContext context) {
        String url = System.getenv("SPP_DATETIME_PG_URL");
        String schema = "spp_dt_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(url); var statement = connection.createStatement();
             var session = statement.executeQuery("SHOW TimeZone")) {
            if (!session.next() || !TimeZone.getDefault().getID().equals(session.getString(1))) {
                throw new IllegalStateException("PostgreSQL and the test JVM must use the same non-UTC timezone");
            }
            statement.execute("CREATE SCHEMA " + schema);
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot initialize the DateTime PostgreSQL test schema", failure);
        }
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("dateTimePg", Map.of(
                "spring.datasource.url", url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema,
                "spring.datasource.driver-class-name", "org.postgresql.Driver",
                "spring.sql.init.mode", "always")));
        context.addApplicationListener(event -> {
            if (event instanceof ContextClosedEvent closed && closed.getApplicationContext() == context) {
                try (var connection = DriverManager.getConnection(url); var statement = connection.createStatement()) {
                    statement.execute("DROP SCHEMA " + schema + " CASCADE");
                } catch (SQLException failure) {
                    throw new IllegalStateException("Cannot remove the DateTime PostgreSQL test schema", failure);
                }
            }
        });
    }
}
