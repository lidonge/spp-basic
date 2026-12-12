package com.servpp.service.jdbc;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;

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
        return new CachingConnection(physical, size);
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

    /** The pooled physical connection with its statement cache: plain delegation except the cached calls (NGR S7). */
    private static final class CachingConnection implements Connection {
        private final Connection target;
        private final int size;
        private final LinkedHashMap<String, Entry> cache = new LinkedHashMap<>(16, 0.75f, true);
        private final Connection self = this;

        CachingConnection(Connection target, int size) {
            this.target = target;
            this.size = size;
        }

        @Override public PreparedStatement prepareStatement(String sql) throws SQLException { return checkout(sql); }
        @Override public void close() throws SQLException {
            closeAll();
            target.close();
        }
        @Override public void abort(java.util.concurrent.Executor executor) throws SQLException {
            closeAllQuietly();
            target.abort(executor);
        }
        @Override public <T> T unwrap(Class<T> type) throws SQLException {
            return type.isInstance(this) ? type.cast(this) : target.unwrap(type);
        }
        @Override public boolean isWrapperFor(Class<?> type) throws SQLException {
            return type.isInstance(this) || target.isWrapperFor(type);
        }
        @Override public String toString() { return target.toString(); }
        @Override public boolean getAutoCommit() throws java.sql.SQLException { return target.getAutoCommit(); }
        @Override public boolean isClosed() throws java.sql.SQLException { return target.isClosed(); }
        @Override public boolean isReadOnly() throws java.sql.SQLException { return target.isReadOnly(); }
        @Override public boolean isValid(int a0) throws java.sql.SQLException { return target.isValid(a0); }
        @Override public boolean setShardingKeyIfValid(java.sql.ShardingKey a0, int a1) throws java.sql.SQLException { return target.setShardingKeyIfValid(a0, a1); }
        @Override public boolean setShardingKeyIfValid(java.sql.ShardingKey a0, java.sql.ShardingKey a1, int a2) throws java.sql.SQLException { return target.setShardingKeyIfValid(a0, a1, a2); }
        @Override public int getHoldability() throws java.sql.SQLException { return target.getHoldability(); }
        @Override public int getNetworkTimeout() throws java.sql.SQLException { return target.getNetworkTimeout(); }
        @Override public int getTransactionIsolation() throws java.sql.SQLException { return target.getTransactionIsolation(); }
        @Override public java.lang.String getCatalog() throws java.sql.SQLException { return target.getCatalog(); }
        @Override public java.lang.String getClientInfo(java.lang.String a0) throws java.sql.SQLException { return target.getClientInfo(a0); }
        @Override public java.lang.String getSchema() throws java.sql.SQLException { return target.getSchema(); }
        @Override public java.lang.String nativeSQL(java.lang.String a0) throws java.sql.SQLException { return target.nativeSQL(a0); }
        @Override public java.sql.Array createArrayOf(java.lang.String a0, java.lang.Object[] a1) throws java.sql.SQLException { return target.createArrayOf(a0, a1); }
        @Override public java.sql.Blob createBlob() throws java.sql.SQLException { return target.createBlob(); }
        @Override public java.sql.CallableStatement prepareCall(java.lang.String a0) throws java.sql.SQLException { return target.prepareCall(a0); }
        @Override public java.sql.CallableStatement prepareCall(java.lang.String a0, int a1, int a2) throws java.sql.SQLException { return target.prepareCall(a0, a1, a2); }
        @Override public java.sql.CallableStatement prepareCall(java.lang.String a0, int a1, int a2, int a3) throws java.sql.SQLException { return target.prepareCall(a0, a1, a2, a3); }
        @Override public java.sql.Clob createClob() throws java.sql.SQLException { return target.createClob(); }
        @Override public java.sql.DatabaseMetaData getMetaData() throws java.sql.SQLException { return target.getMetaData(); }
        @Override public java.sql.NClob createNClob() throws java.sql.SQLException { return target.createNClob(); }
        @Override public java.sql.PreparedStatement prepareStatement(java.lang.String a0, int a1) throws java.sql.SQLException { return target.prepareStatement(a0, a1); }
        @Override public java.sql.PreparedStatement prepareStatement(java.lang.String a0, int a1, int a2) throws java.sql.SQLException { return target.prepareStatement(a0, a1, a2); }
        @Override public java.sql.PreparedStatement prepareStatement(java.lang.String a0, int a1, int a2, int a3) throws java.sql.SQLException { return target.prepareStatement(a0, a1, a2, a3); }
        @Override public java.sql.PreparedStatement prepareStatement(java.lang.String a0, int[] a1) throws java.sql.SQLException { return target.prepareStatement(a0, a1); }
        @Override public java.sql.PreparedStatement prepareStatement(java.lang.String a0, java.lang.String[] a1) throws java.sql.SQLException { return target.prepareStatement(a0, a1); }
        @Override public java.sql.SQLWarning getWarnings() throws java.sql.SQLException { return target.getWarnings(); }
        @Override public java.sql.SQLXML createSQLXML() throws java.sql.SQLException { return target.createSQLXML(); }
        @Override public java.sql.Savepoint setSavepoint() throws java.sql.SQLException { return target.setSavepoint(); }
        @Override public java.sql.Savepoint setSavepoint(java.lang.String a0) throws java.sql.SQLException { return target.setSavepoint(a0); }
        @Override public java.sql.Statement createStatement() throws java.sql.SQLException { return target.createStatement(); }
        @Override public java.sql.Statement createStatement(int a0, int a1) throws java.sql.SQLException { return target.createStatement(a0, a1); }
        @Override public java.sql.Statement createStatement(int a0, int a1, int a2) throws java.sql.SQLException { return target.createStatement(a0, a1, a2); }
        @Override public java.sql.Struct createStruct(java.lang.String a0, java.lang.Object[] a1) throws java.sql.SQLException { return target.createStruct(a0, a1); }
        @Override public java.util.Map<java.lang.String, java.lang.Class<?>> getTypeMap() throws java.sql.SQLException { return target.getTypeMap(); }
        @Override public java.util.Properties getClientInfo() throws java.sql.SQLException { return target.getClientInfo(); }
        @Override public void beginRequest() throws java.sql.SQLException { target.beginRequest(); }
        @Override public void clearWarnings() throws java.sql.SQLException { target.clearWarnings(); }
        @Override public void commit() throws java.sql.SQLException { target.commit(); }
        @Override public void endRequest() throws java.sql.SQLException { target.endRequest(); }
        @Override public void releaseSavepoint(java.sql.Savepoint a0) throws java.sql.SQLException { target.releaseSavepoint(a0); }
        @Override public void rollback() throws java.sql.SQLException { target.rollback(); }
        @Override public void rollback(java.sql.Savepoint a0) throws java.sql.SQLException { target.rollback(a0); }
        @Override public void setAutoCommit(boolean a0) throws java.sql.SQLException { target.setAutoCommit(a0); }
        @Override public void setCatalog(java.lang.String a0) throws java.sql.SQLException { target.setCatalog(a0); }
        @Override public void setClientInfo(java.lang.String a0, java.lang.String a1) throws java.sql.SQLClientInfoException { target.setClientInfo(a0, a1); }
        @Override public void setClientInfo(java.util.Properties a0) throws java.sql.SQLClientInfoException { target.setClientInfo(a0); }
        @Override public void setHoldability(int a0) throws java.sql.SQLException { target.setHoldability(a0); }
        @Override public void setNetworkTimeout(java.util.concurrent.Executor a0, int a1) throws java.sql.SQLException { target.setNetworkTimeout(a0, a1); }
        @Override public void setReadOnly(boolean a0) throws java.sql.SQLException { target.setReadOnly(a0); }
        @Override public void setSchema(java.lang.String a0) throws java.sql.SQLException { target.setSchema(a0); }
        @Override public void setShardingKey(java.sql.ShardingKey a0) throws java.sql.SQLException { target.setShardingKey(a0); }
        @Override public void setShardingKey(java.sql.ShardingKey a0, java.sql.ShardingKey a1) throws java.sql.SQLException { target.setShardingKey(a0, a1); }
        @Override public void setTransactionIsolation(int a0) throws java.sql.SQLException { target.setTransactionIsolation(a0); }
        @Override public void setTypeMap(java.util.Map<java.lang.String, java.lang.Class<?>> a0) throws java.sql.SQLException { target.setTypeMap(a0); }

        private PreparedStatement checkout(String sql) throws SQLException {
            Entry entry = cache.get(sql);
            if (entry != null && entry.inUse) return target.prepareStatement(sql);
            if (entry == null) {
                entry = new Entry(sql, target.prepareStatement(sql));
                cache.put(sql, entry);
                evict();
            }
            entry.inUse = true;
            return new CachedStatement(this, entry);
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

    /**
     * A checked-out cached statement: plain delegation (no reflective proxy on the per-statement path), with the
     * settings that change what a fresh statement would do tracked for release.
     */
    private static final class CachedStatement implements PreparedStatement {
        private final CachingConnection connection;
        private final Entry entry;
        private final PreparedStatement target;
        private final List<ResultSet> results = new ArrayList<>(1);
        private boolean closed, configured, batched, limited;

        CachedStatement(CachingConnection connection, Entry entry) {
            this.connection = connection;
            this.entry = entry;
            this.target = entry.statement;
        }

        private void open() throws SQLException {
            if (closed) throw new SQLException("Statement is closed");
        }

        private ResultSet track(ResultSet set) {
            if (set != null) results.add(set);
            return set;
        }

        private void configure() throws SQLException {
            open();
            configured = true;
        }

        @Override public void close() throws SQLException { release(); }
        @Override public boolean isClosed() { return closed; }
        @Override public Connection getConnection() throws SQLException { open(); return connection.self; }
        @Override public void setMaxRows(int max) throws SQLException { open(); limited = true; target.setMaxRows(max); }
        @Override public void addBatch() throws SQLException { open(); batched = true; target.addBatch(); }
        @Override public void addBatch(String sql) throws SQLException { open(); batched = true; target.addBatch(sql); }
        @Override public <T> T unwrap(Class<T> type) throws SQLException {
            return type.isInstance(this) ? type.cast(this) : target.unwrap(type);
        }
        @Override public boolean isWrapperFor(Class<?> type) throws SQLException {
            return type.isInstance(this) || target.isWrapperFor(type);
        }
        @Override public void setFetchSize(int rows) throws SQLException { configure(); target.setFetchSize(rows); }
        @Override public void setFetchDirection(int direction) throws SQLException { configure(); target.setFetchDirection(direction); }
        @Override public void setQueryTimeout(int seconds) throws SQLException { configure(); target.setQueryTimeout(seconds); }
        @Override public void setLargeMaxRows(long max) throws SQLException { configure(); target.setLargeMaxRows(max); }
        @Override public void setEscapeProcessing(boolean enable) throws SQLException { configure(); target.setEscapeProcessing(enable); }
        @Override public void setCursorName(String name) throws SQLException { configure(); target.setCursorName(name); }
        @Override public void setPoolable(boolean poolable) throws SQLException { configure(); target.setPoolable(poolable); }
        @Override public void closeOnCompletion() throws SQLException { configure(); target.closeOnCompletion(); }
        @Override public void setMaxFieldSize(int max) throws SQLException { configure(); target.setMaxFieldSize(max); }
        @Override public String toString() { return target.toString(); }

    @Override public void cancel() throws java.sql.SQLException { open(); target.cancel(); }
    @Override public void clearBatch() throws java.sql.SQLException { open(); target.clearBatch(); }
    @Override public void clearParameters() throws java.sql.SQLException { open(); target.clearParameters(); }
    @Override public void clearWarnings() throws java.sql.SQLException { open(); target.clearWarnings(); }
    @Override public java.lang.String enquoteIdentifier(java.lang.String a0, boolean a1) throws java.sql.SQLException { open(); return target.enquoteIdentifier(a0, a1); }
    @Override public java.lang.String enquoteLiteral(java.lang.String a0) throws java.sql.SQLException { open(); return target.enquoteLiteral(a0); }
    @Override public java.lang.String enquoteNCharLiteral(java.lang.String a0) throws java.sql.SQLException { open(); return target.enquoteNCharLiteral(a0); }
    @Override public int[] executeBatch() throws java.sql.SQLException { open(); return target.executeBatch(); }
    @Override public long[] executeLargeBatch() throws java.sql.SQLException { open(); return target.executeLargeBatch(); }
    @Override public long executeLargeUpdate() throws java.sql.SQLException { open(); return target.executeLargeUpdate(); }
    @Override public long executeLargeUpdate(java.lang.String a0, int[] a1) throws java.sql.SQLException { open(); return target.executeLargeUpdate(a0, a1); }
    @Override public long executeLargeUpdate(java.lang.String a0, java.lang.String[] a1) throws java.sql.SQLException { open(); return target.executeLargeUpdate(a0, a1); }
    @Override public long executeLargeUpdate(java.lang.String a0, int a1) throws java.sql.SQLException { open(); return target.executeLargeUpdate(a0, a1); }
    @Override public long executeLargeUpdate(java.lang.String a0) throws java.sql.SQLException { open(); return target.executeLargeUpdate(a0); }
    @Override public java.sql.ResultSet executeQuery() throws java.sql.SQLException { open(); return track(target.executeQuery()); }
    @Override public java.sql.ResultSet executeQuery(java.lang.String a0) throws java.sql.SQLException { open(); return track(target.executeQuery(a0)); }
    @Override public int executeUpdate() throws java.sql.SQLException { open(); return target.executeUpdate(); }
    @Override public int executeUpdate(java.lang.String a0, int[] a1) throws java.sql.SQLException { open(); return target.executeUpdate(a0, a1); }
    @Override public int executeUpdate(java.lang.String a0, java.lang.String[] a1) throws java.sql.SQLException { open(); return target.executeUpdate(a0, a1); }
    @Override public int executeUpdate(java.lang.String a0, int a1) throws java.sql.SQLException { open(); return target.executeUpdate(a0, a1); }
    @Override public int executeUpdate(java.lang.String a0) throws java.sql.SQLException { open(); return target.executeUpdate(a0); }
    @Override public boolean execute() throws java.sql.SQLException { open(); return target.execute(); }
    @Override public boolean execute(java.lang.String a0, int[] a1) throws java.sql.SQLException { open(); return target.execute(a0, a1); }
    @Override public boolean execute(java.lang.String a0, java.lang.String[] a1) throws java.sql.SQLException { open(); return target.execute(a0, a1); }
    @Override public boolean execute(java.lang.String a0, int a1) throws java.sql.SQLException { open(); return target.execute(a0, a1); }
    @Override public boolean execute(java.lang.String a0) throws java.sql.SQLException { open(); return target.execute(a0); }
    @Override public int getFetchDirection() throws java.sql.SQLException { open(); return target.getFetchDirection(); }
    @Override public int getFetchSize() throws java.sql.SQLException { open(); return target.getFetchSize(); }
    @Override public java.sql.ResultSet getGeneratedKeys() throws java.sql.SQLException { open(); return track(target.getGeneratedKeys()); }
    @Override public long getLargeMaxRows() throws java.sql.SQLException { open(); return target.getLargeMaxRows(); }
    @Override public long getLargeUpdateCount() throws java.sql.SQLException { open(); return target.getLargeUpdateCount(); }
    @Override public int getMaxFieldSize() throws java.sql.SQLException { open(); return target.getMaxFieldSize(); }
    @Override public int getMaxRows() throws java.sql.SQLException { open(); return target.getMaxRows(); }
    @Override public java.sql.ResultSetMetaData getMetaData() throws java.sql.SQLException { open(); return target.getMetaData(); }
    @Override public boolean getMoreResults() throws java.sql.SQLException { open(); return target.getMoreResults(); }
    @Override public boolean getMoreResults(int a0) throws java.sql.SQLException { open(); return target.getMoreResults(a0); }
    @Override public java.sql.ParameterMetaData getParameterMetaData() throws java.sql.SQLException { open(); return target.getParameterMetaData(); }
    @Override public int getQueryTimeout() throws java.sql.SQLException { open(); return target.getQueryTimeout(); }
    @Override public int getResultSetConcurrency() throws java.sql.SQLException { open(); return target.getResultSetConcurrency(); }
    @Override public int getResultSetHoldability() throws java.sql.SQLException { open(); return target.getResultSetHoldability(); }
    @Override public int getResultSetType() throws java.sql.SQLException { open(); return target.getResultSetType(); }
    @Override public java.sql.ResultSet getResultSet() throws java.sql.SQLException { open(); return track(target.getResultSet()); }
    @Override public int getUpdateCount() throws java.sql.SQLException { open(); return target.getUpdateCount(); }
    @Override public java.sql.SQLWarning getWarnings() throws java.sql.SQLException { open(); return target.getWarnings(); }
    @Override public boolean isCloseOnCompletion() throws java.sql.SQLException { open(); return target.isCloseOnCompletion(); }
    @Override public boolean isPoolable() throws java.sql.SQLException { open(); return target.isPoolable(); }
    @Override public boolean isSimpleIdentifier(java.lang.String a0) throws java.sql.SQLException { open(); return target.isSimpleIdentifier(a0); }
    @Override public void setArray(int a0, java.sql.Array a1) throws java.sql.SQLException { open(); target.setArray(a0, a1); }
    @Override public void setAsciiStream(int a0, java.io.InputStream a1, int a2) throws java.sql.SQLException { open(); target.setAsciiStream(a0, a1, a2); }
    @Override public void setAsciiStream(int a0, java.io.InputStream a1, long a2) throws java.sql.SQLException { open(); target.setAsciiStream(a0, a1, a2); }
    @Override public void setAsciiStream(int a0, java.io.InputStream a1) throws java.sql.SQLException { open(); target.setAsciiStream(a0, a1); }
    @Override public void setBigDecimal(int a0, java.math.BigDecimal a1) throws java.sql.SQLException { open(); target.setBigDecimal(a0, a1); }
    @Override public void setBinaryStream(int a0, java.io.InputStream a1, int a2) throws java.sql.SQLException { open(); target.setBinaryStream(a0, a1, a2); }
    @Override public void setBinaryStream(int a0, java.io.InputStream a1, long a2) throws java.sql.SQLException { open(); target.setBinaryStream(a0, a1, a2); }
    @Override public void setBinaryStream(int a0, java.io.InputStream a1) throws java.sql.SQLException { open(); target.setBinaryStream(a0, a1); }
    @Override public void setBlob(int a0, java.io.InputStream a1, long a2) throws java.sql.SQLException { open(); target.setBlob(a0, a1, a2); }
    @Override public void setBlob(int a0, java.io.InputStream a1) throws java.sql.SQLException { open(); target.setBlob(a0, a1); }
    @Override public void setBlob(int a0, java.sql.Blob a1) throws java.sql.SQLException { open(); target.setBlob(a0, a1); }
    @Override public void setBoolean(int a0, boolean a1) throws java.sql.SQLException { open(); target.setBoolean(a0, a1); }
    @Override public void setByte(int a0, byte a1) throws java.sql.SQLException { open(); target.setByte(a0, a1); }
    @Override public void setBytes(int a0, byte[] a1) throws java.sql.SQLException { open(); target.setBytes(a0, a1); }
    @Override public void setCharacterStream(int a0, java.io.Reader a1, int a2) throws java.sql.SQLException { open(); target.setCharacterStream(a0, a1, a2); }
    @Override public void setCharacterStream(int a0, java.io.Reader a1, long a2) throws java.sql.SQLException { open(); target.setCharacterStream(a0, a1, a2); }
    @Override public void setCharacterStream(int a0, java.io.Reader a1) throws java.sql.SQLException { open(); target.setCharacterStream(a0, a1); }
    @Override public void setClob(int a0, java.io.Reader a1, long a2) throws java.sql.SQLException { open(); target.setClob(a0, a1, a2); }
    @Override public void setClob(int a0, java.io.Reader a1) throws java.sql.SQLException { open(); target.setClob(a0, a1); }
    @Override public void setClob(int a0, java.sql.Clob a1) throws java.sql.SQLException { open(); target.setClob(a0, a1); }
    @Override public void setDate(int a0, java.sql.Date a1, java.util.Calendar a2) throws java.sql.SQLException { open(); target.setDate(a0, a1, a2); }
    @Override public void setDate(int a0, java.sql.Date a1) throws java.sql.SQLException { open(); target.setDate(a0, a1); }
    @Override public void setDouble(int a0, double a1) throws java.sql.SQLException { open(); target.setDouble(a0, a1); }
    @Override public void setFloat(int a0, float a1) throws java.sql.SQLException { open(); target.setFloat(a0, a1); }
    @Override public void setInt(int a0, int a1) throws java.sql.SQLException { open(); target.setInt(a0, a1); }
    @Override public void setLong(int a0, long a1) throws java.sql.SQLException { open(); target.setLong(a0, a1); }
    @Override public void setNCharacterStream(int a0, java.io.Reader a1, long a2) throws java.sql.SQLException { open(); target.setNCharacterStream(a0, a1, a2); }
    @Override public void setNCharacterStream(int a0, java.io.Reader a1) throws java.sql.SQLException { open(); target.setNCharacterStream(a0, a1); }
    @Override public void setNClob(int a0, java.io.Reader a1, long a2) throws java.sql.SQLException { open(); target.setNClob(a0, a1, a2); }
    @Override public void setNClob(int a0, java.io.Reader a1) throws java.sql.SQLException { open(); target.setNClob(a0, a1); }
    @Override public void setNClob(int a0, java.sql.NClob a1) throws java.sql.SQLException { open(); target.setNClob(a0, a1); }
    @Override public void setNString(int a0, java.lang.String a1) throws java.sql.SQLException { open(); target.setNString(a0, a1); }
    @Override public void setNull(int a0, int a1, java.lang.String a2) throws java.sql.SQLException { open(); target.setNull(a0, a1, a2); }
    @Override public void setNull(int a0, int a1) throws java.sql.SQLException { open(); target.setNull(a0, a1); }
    @Override public void setObject(int a0, java.lang.Object a1, int a2, int a3) throws java.sql.SQLException { open(); target.setObject(a0, a1, a2, a3); }
    @Override public void setObject(int a0, java.lang.Object a1, int a2) throws java.sql.SQLException { open(); target.setObject(a0, a1, a2); }
    @Override public void setObject(int a0, java.lang.Object a1, java.sql.SQLType a2, int a3) throws java.sql.SQLException { open(); target.setObject(a0, a1, a2, a3); }
    @Override public void setObject(int a0, java.lang.Object a1, java.sql.SQLType a2) throws java.sql.SQLException { open(); target.setObject(a0, a1, a2); }
    @Override public void setObject(int a0, java.lang.Object a1) throws java.sql.SQLException { open(); target.setObject(a0, a1); }
    @Override public void setRef(int a0, java.sql.Ref a1) throws java.sql.SQLException { open(); target.setRef(a0, a1); }
    @Override public void setRowId(int a0, java.sql.RowId a1) throws java.sql.SQLException { open(); target.setRowId(a0, a1); }
    @Override public void setSQLXML(int a0, java.sql.SQLXML a1) throws java.sql.SQLException { open(); target.setSQLXML(a0, a1); }
    @Override public void setShort(int a0, short a1) throws java.sql.SQLException { open(); target.setShort(a0, a1); }
    @Override public void setString(int a0, java.lang.String a1) throws java.sql.SQLException { open(); target.setString(a0, a1); }
    @Override public void setTime(int a0, java.sql.Time a1, java.util.Calendar a2) throws java.sql.SQLException { open(); target.setTime(a0, a1, a2); }
    @Override public void setTime(int a0, java.sql.Time a1) throws java.sql.SQLException { open(); target.setTime(a0, a1); }
    @Override public void setTimestamp(int a0, java.sql.Timestamp a1, java.util.Calendar a2) throws java.sql.SQLException { open(); target.setTimestamp(a0, a1, a2); }
    @Override public void setTimestamp(int a0, java.sql.Timestamp a1) throws java.sql.SQLException { open(); target.setTimestamp(a0, a1); }
    @Override public void setURL(int a0, java.net.URL a1) throws java.sql.SQLException { open(); target.setURL(a0, a1); }
    @Override public void setUnicodeStream(int a0, java.io.InputStream a1, int a2) throws java.sql.SQLException { open(); target.setUnicodeStream(a0, a1, a2); }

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
