package com.servpp.service.repository;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;

/** Adapts portable DDL written with H2-style types (clob, double) to the connected database. */
public final class SqlDialect {
    private SqlDialect() { }

    public static boolean isPostgres(Connection connection) throws SQLException {
        String product = connection.getMetaData().getDatabaseProductName();
        return product != null && product.toLowerCase(Locale.ROOT).contains("postgres");
    }

    /** Rewrites the type keywords PostgreSQL lacks (clob to text, double to double precision); other databases are unchanged. */
    public static String adapt(Connection connection, String ddl) throws SQLException {
        if (!isPostgres(connection)) return ddl;
        return ddl.replaceAll("(?i)\\bclob\\b", "text").replaceAll("(?i)\\bdouble\\b(?!\\s+precision)", "double precision");
    }
}
