package com.servpp.service.repository;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** Coalesce only the ordinary mapped rows of a generated detached insert continuation. */
public final class JdbcInsertBatch {
    private static final ScopedValue<JdbcInsertBatch> CURRENT = ScopedValue.newInstance();
    private final List<List<Object>> rows = new ArrayList<>();
    private TableOps table;
    private Connection connection;

    private JdbcInsertBatch() { }

    public static void run(Runnable writes) {
        var batch = new JdbcInsertBatch();
        ScopedValue.where(CURRENT, batch).run(writes);
        if (batch.table != null) batch.flush();
    }

    static boolean collect(Connection connection, TableOps table, List<Object> values) {
        if (!CURRENT.isBound()) return false;
        var batch = CURRENT.get();
        if (batch.table != null && (batch.table != table || batch.connection != connection))
            throw new IllegalStateException("Detached insert requires a single table and connection");
        batch.connection = connection;
        batch.table = table;
        batch.rows.add(values);
        return true;
    }

    private void flush() {
        try (var statement = connection.prepareStatement(table.insertSql(rows.size()))) {
            int offset = 1;
            for (var row : rows) {
                RowValues.bind(statement, row, offset);
                offset += row.size();
            }
            if (statement.executeUpdate() != rows.size()) throw new IllegalStateException("PERSISTENCE_INSERT_FAILED");
        } catch (SQLException error) {
            throw new IllegalStateException("23505".equals(error.getSQLState())
                    ? "PERSISTENCE_ALREADY_EXISTS" : "PERSISTENCE_INSERT_FAILED", error);
        }
    }
}
