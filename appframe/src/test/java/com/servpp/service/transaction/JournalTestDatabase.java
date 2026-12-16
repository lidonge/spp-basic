package com.servpp.service.transaction;

import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.rules.ExternalResource;
import org.postgresql.ds.PGSimpleDataSource;

/** Opts JDBC journal tests into PostgreSQL with a separate schema per test. */
final class JournalTestDatabase extends ExternalResource {
    private PGSimpleDataSource postgres;
    private String schema;

    boolean usesPostgres() {
        return System.getProperty("spp.test.postgres.url") != null;
    }

    DataSource open() throws SQLException {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        if (!usesPostgres()) {
            return new DriverManagerJdbcDataSource("org.h2.Driver",
                    "jdbc:h2:mem:journal_" + suffix + ";DB_CLOSE_DELAY=-1", "sa", "");
        }
        postgres = new PGSimpleDataSource();
        postgres.setUrl(System.getProperty("spp.test.postgres.url"));
        postgres.setUser(System.getProperty("spp.test.postgres.user", "postgres"));
        postgres.setPassword(System.getProperty("spp.test.postgres.password", "postgres"));
        String name = "journal_" + suffix;
        try (var connection = postgres.getConnection(); var sql = connection.createStatement()) {
            sql.execute("create schema " + name);
            schema = name;
        }
        postgres.setCurrentSchema(schema);
        return postgres;
    }

    @Override
    protected void after() {
        if (schema == null) return;
        try (var connection = postgres.getConnection(); var sql = connection.createStatement()) {
            sql.execute("drop schema " + schema + " cascade");
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot remove test schema " + schema, failure);
        }
    }
}
