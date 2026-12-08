package com.servpp.generated;

import java.sql.DriverManager;
import java.util.UUID;
import org.springframework.test.context.DynamicPropertyRegistry;

public final class PostgresCaseDatabase {
    private PostgresCaseDatabase() { }

    public static void configure(DynamicPropertyRegistry registry) throws Exception {
        String url = System.getenv("SPP_VERIFY_PG_URL");
        if (url == null) return;
        String user = System.getenv().getOrDefault("SPP_VERIFY_PG_USER", "postgres");
        String password = System.getenv("SPP_VERIFY_PG_PASSWORD");
        String schema = "spp_parity_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(url, user, password);
             var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + schema);
        }
        registry.add("spring.datasource.url", () -> url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema);
        registry.add("spring.datasource.username", () -> user);
        registry.add("spring.datasource.password", () -> password);
        registry.add("spring.sql.init.mode", () -> "always");
    }
}
