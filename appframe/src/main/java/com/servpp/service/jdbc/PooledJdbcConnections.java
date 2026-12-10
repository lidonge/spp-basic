package com.servpp.service.jdbc;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import javax.sql.DataSource;

/**
 * Connection pooling for JDBC resources named by URL (APP/PHY technical layer, HikariCP).
 * <p>
 * One pool per connection identity (URL, user, password, schema) is shared by every data source that names it,
 * so a JVM never holds more than {@code spp.jdbc.pool.maxSize} connections per database. Pooling never changes
 * what a transaction sees: the pool resets auto-commit, isolation, read-only and schema when a connection returns.
 * Databases whose lifetime is tied to their connections stay unpooled: private or closing H2 in-memory databases
 * and embedded H2 files (tests delete and recreate them). PHY {@code config connectionPool = "false"} turns it
 * off for one resource, {@code -Dspp.jdbc.pool=false} for the JVM; {@code connectionPoolMaxSize} sizes it.
 * Each pooled physical connection keeps its prepared statements ({@code statementCacheSize}, default 64, 0 = off).
 */
public final class PooledJdbcConnections {
    private static final Map<String, DataSource> POOLS = new ConcurrentHashMap<>();
    private static final DataSource UNPOOLED = new Unpooled();

    private PooledJdbcConnections() {}

    static DataSource pool(String url, String username, String password, String schema, int maxSize) {
        return pool(url, username, password, schema, maxSize, -1);
    }

    /** {@code statementCacheSize} below zero takes the JVM default (see {@link StatementCachingConnections}). */
    static DataSource pool(String url, String username, String password, String schema, int maxSize, int statementCacheSize) {
        if (!poolable(url)) return null;
        String key = url + "|" + username + "|" + password + "|" + schema;
        DataSource pool = POOLS.get(key);
        if (pool == null) pool = POOLS.computeIfAbsent(key, ignored -> create(url, username, password, schema, maxSize,
                statementCacheSize));
        return pool == UNPOOLED ? null : pool;
    }

    static boolean poolable(String url) {
        if (!Boolean.parseBoolean(System.getProperty("spp.jdbc.pool", "true"))) return false;
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.startsWith("jdbc:h2:")) {
            // Only a named in-memory database that outlives its connections keeps the same meaning when pooled.
            return lower.startsWith("jdbc:h2:mem:") && !lower.startsWith("jdbc:h2:mem:;")
                    && !lower.equals("jdbc:h2:mem:") && lower.contains("db_close_delay=-1");
        }
        return !lower.startsWith("jdbc:sqlite:") && !lower.startsWith("jdbc:derby:");
    }

    private static DataSource create(String url, String username, String password, String schema, int maxSize,
                                     int statementCacheSize) {
        try {
            Class.forName("com.zaxxer.hikari.HikariDataSource");
        } catch (ClassNotFoundException absent) {
            return UNPOOLED;
        }
        var physical = new DriverManagerJdbcDataSource(null, url, username, password, schema);
        HikariConfig config = new HikariConfig();
        config.setDataSource(new PhysicalConnections(physical, StatementCachingConnections.configuredSize(statementCacheSize)));
        config.setPoolName("spp-jdbc-" + POOLS.size());
        config.setMaximumPoolSize(maxSize > 0 ? maxSize : Integer.getInteger("spp.jdbc.pool.maxSize", 32));
        config.setMinimumIdle(Integer.getInteger("spp.jdbc.pool.minIdle", 2));
        config.setAutoCommit(true);
        config.setConnectionTimeout(Long.getLong("spp.jdbc.pool.connectionTimeoutMs", 30_000L));
        config.setIdleTimeout(Long.getLong("spp.jdbc.pool.idleTimeoutMs", 60_000L));
        config.setInitializationFailTimeout(-1);
        config.setRegisterMbeans(false);
        return new HikariDataSource(config);
    }

    /** Hands Hikari physical connections opened exactly as an unpooled data source opens them. */
    private record PhysicalConnections(DriverManagerJdbcDataSource physical, int statementCacheSize) implements DataSource {
        @Override public Connection getConnection() throws SQLException {
            return StatementCachingConnections.wrap(physical.openConnection(), statementCacheSize);
        }
        @Override public Connection getConnection(String user, String pass) throws SQLException { return physical.getConnection(user, pass); }
        @Override public PrintWriter getLogWriter() { return null; }
        @Override public void setLogWriter(PrintWriter out) { }
        @Override public void setLoginTimeout(int seconds) { }
        @Override public int getLoginTimeout() { return 0; }
        @Override public Logger getParentLogger() throws SQLFeatureNotSupportedException { throw new SQLFeatureNotSupportedException(); }
        @Override public <T> T unwrap(Class<T> iface) throws SQLException { throw new SQLException("Not a wrapper"); }
        @Override public boolean isWrapperFor(Class<?> iface) { return false; }
    }

    private static final class Unpooled implements DataSource {
        @Override public Connection getConnection() { throw new UnsupportedOperationException(); }
        @Override public Connection getConnection(String user, String pass) { throw new UnsupportedOperationException(); }
        @Override public PrintWriter getLogWriter() { return null; }
        @Override public void setLogWriter(PrintWriter out) { }
        @Override public void setLoginTimeout(int seconds) { }
        @Override public int getLoginTimeout() { return 0; }
        @Override public Logger getParentLogger() throws SQLFeatureNotSupportedException { throw new SQLFeatureNotSupportedException(); }
        @Override public <T> T unwrap(Class<T> iface) throws SQLException { throw new SQLException("Not a wrapper"); }
        @Override public boolean isWrapperFor(Class<?> iface) { return false; }
    }
}
