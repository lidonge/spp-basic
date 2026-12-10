package com.servpp.service.jdbc;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/**
 * Prepared-statement cache of one pooled physical connection (PHY {@code statementCacheSize}, default 64; 0 turns it
 * off; {@code -Dspp.jdbc.statementCacheSize} for the JVM).
 * <p>
 * The generated runtime prepares the same few statements for every call. Drivers such as H2 re-parse a statement on
 * every {@code prepareStatement} unless it is cached (H2's own query cache skips {@code FOR UPDATE} selects), so the
 * pool keeps the prepared statements of each physical connection, as the statement caches of other pools and drivers
 * do. It changes no result: a statement returned to the cache has its parameters, batch and row limit cleared and its
 * open results closed; a statement whose other settings were changed (fetch size, timeout, ...) is closed for real;
 * a statement already checked out is prepared afresh instead of shared. Only {@code prepareStatement(String)} is
 * cached.
 */
final class StatementCachingConnections {
    private StatementCachingConnections() { }

    static int configuredSize(int phySize) {
        return phySize >= 0 ? phySize : Integer.getInteger("spp.jdbc.statementCacheSize", 64);
    }

    static Connection wrap(Connection physical, int size) {
        if (size <= 0) return physical;
        return (Connection) Proxy.newProxyInstance(StatementCachingConnections.class.getClassLoader(),
                new Class<?>[]{Connection.class}, new ConnectionHandler(physical, size));
    }

    private static Object call(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private static final class Entry {
        final String sql;
        final PreparedStatement statement;
        boolean inUse;

        Entry(String sql, PreparedStatement statement) {
            this.sql = sql;
            this.statement = statement;
        }
    }

    private static final class ConnectionHandler implements InvocationHandler {
        private final Connection target;
        private final int size;
        private final LinkedHashMap<String, Entry> cache = new LinkedHashMap<>(16, 0.75f, true);
        private Connection self;

        ConnectionHandler(Connection target, int size) {
            this.target = target;
            this.size = size;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            self = (Connection) proxy;
            String name = method.getName();
            if (name.equals("prepareStatement") && args != null && args.length == 1 && args[0] instanceof String sql)
                return checkout(sql);
            if (name.equals("close") && (args == null || args.length == 0)) {
                closeAll();
                return call(target, method, args);
            }
            if (name.equals("abort")) closeAllQuietly();
            if (name.equals("unwrap") && args != null && args[0] instanceof Class<?> type && type.isInstance(proxy))
                return proxy;
            if (name.equals("isWrapperFor") && args != null && args[0] instanceof Class<?> type && type.isInstance(proxy))
                return true;
            if (name.equals("equals") && args != null && args.length == 1) return proxy == args[0];
            if (name.equals("hashCode") && (args == null || args.length == 0)) return System.identityHashCode(proxy);
            return call(target, method, args);
        }

        private PreparedStatement checkout(String sql) throws SQLException {
            Entry entry = cache.get(sql);
            if (entry != null && entry.inUse) return target.prepareStatement(sql);
            if (entry == null) {
                entry = new Entry(sql, target.prepareStatement(sql));
                cache.put(sql, entry);
                evict();
            }
            entry.inUse = true;
            return (PreparedStatement) Proxy.newProxyInstance(StatementCachingConnections.class.getClassLoader(),
                    new Class<?>[]{PreparedStatement.class}, new StatementHandler(this, entry));
        }

        private void evict() {
            if (cache.size() <= size) return;
            for (Iterator<Entry> it = cache.values().iterator(); it.hasNext() && cache.size() > size; ) {
                Entry eldest = it.next();
                if (eldest.inUse) continue;
                it.remove();
                try { eldest.statement.close(); } catch (SQLException ignored) { /* the statement is discarded */ }
            }
        }

        void discard(Entry entry) {
            if (cache.get(entry.sql) == entry) cache.remove(entry.sql);
        }

        private void closeAll() throws SQLException {
            SQLException failure = null;
            for (Entry entry : List.copyOf(cache.values())) {
                try { entry.statement.close(); } catch (SQLException e) { if (failure == null) failure = e; }
            }
            cache.clear();
            if (failure != null) throw failure;
        }

        private void closeAllQuietly() {
            try { closeAll(); } catch (SQLException ignored) { /* the connection is being aborted */ }
        }
    }

    /** Setters after which a statement no longer matches a freshly prepared one; such a statement is not reused. */
    private static final Set<String> CONFIGURING = Set.of("setFetchSize", "setFetchDirection", "setQueryTimeout",
            "setLargeMaxRows", "setEscapeProcessing", "setCursorName", "setPoolable", "closeOnCompletion",
            "setMaxFieldSize");

    private static final class StatementHandler implements InvocationHandler {
        private final ConnectionHandler connection;
        private final Entry entry;
        private final PreparedStatement target;
        private final List<ResultSet> results = new ArrayList<>(1);
        private boolean closed, configured, batched, limited;

        StatementHandler(ConnectionHandler connection, Entry entry) {
            this.connection = connection;
            this.entry = entry;
            this.target = entry.statement;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if (name.equals("close") && (args == null || args.length == 0)) {
                release();
                return null;
            }
            if (name.equals("isClosed") && (args == null || args.length == 0)) return closed;
            if (name.equals("equals") && args != null && args.length == 1) return proxy == args[0];
            if (name.equals("hashCode") && (args == null || args.length == 0)) return System.identityHashCode(proxy);
            if (name.equals("toString") && (args == null || args.length == 0)) return target.toString();
            if (closed) throw new SQLException("Statement is closed");
            if (name.equals("getConnection")) return connection.self;
            if (name.equals("unwrap") && args != null && args[0] instanceof Class<?> type && type.isInstance(proxy))
                return proxy;
            if (name.equals("isWrapperFor") && args != null && args[0] instanceof Class<?> type && type.isInstance(proxy))
                return true;
            if (CONFIGURING.contains(name)) configured = true;
            else if (name.equals("setMaxRows")) limited = true;
            else if (name.equals("addBatch")) batched = true;
            Object result = call(target, method, args);
            if (result instanceof ResultSet set) results.add(set);
            return result;
        }

        private void release() throws SQLException {
            if (closed) return;
            closed = true;
            try {
                for (ResultSet set : results) set.close();
                results.clear();
                if (configured) {
                    connection.discard(entry);
                    target.close();
                    return;
                }
                target.clearParameters();
                if (batched) target.clearBatch();
                if (limited) target.setMaxRows(0);
                target.clearWarnings();
                entry.inUse = false;
            } catch (SQLException | RuntimeException failure) {
                connection.discard(entry);
                try { target.close(); } catch (SQLException ignored) { failure.addSuppressed(ignored); }
                throw failure;
            }
        }
    }
}
