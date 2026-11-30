package com.servpp.service.transaction.dtm;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

/** Durable barrier store on any JDBC database (H2, MySQL, PostgreSQL); one primary key row per (gid, branch, op). */
public final class JdbcDtmBranchStore implements DtmBranchStore {
    private final String url, user, password, table;

    public JdbcDtmBranchStore(String url, String user, String password, String table, String evidenceType) {
        this.url = url; this.user = user; this.password = password;
        this.table = table == null || table.isBlank() ? "spp_dtm_branch" : table;
        if (!this.table.matches("[A-Za-z_][A-Za-z0-9_]*")) throw new IllegalArgumentException("DTM_STORE_TABLE_INVALID: " + table);
        try (Connection connection = open(); var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS " + this.table + " (gid VARCHAR(128) NOT NULL, branch_id VARCHAR(16) NOT NULL,"
                    + " op VARCHAR(16) NOT NULL, state VARCHAR(24) NOT NULL, evidence "
                    + (evidenceType == null || evidenceType.isBlank() ? "CLOB" : evidenceType)
                    + ", PRIMARY KEY (gid, branch_id, op))");
        } catch (SQLException failure) { throw new IllegalStateException("DTM_STORE_UNAVAILABLE", failure); }
    }

    private Connection open() throws SQLException {
        return user == null || user.isBlank() ? DriverManager.getConnection(url) : DriverManager.getConnection(url, user, password);
    }

    public String begin(String gid, String branch, String op, String state) {
        try (Connection connection = open()) {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO " + table + " (gid, branch_id, op, state) VALUES (?, ?, ?, ?)")) {
                insert.setString(1, gid); insert.setString(2, branch); insert.setString(3, op); insert.setString(4, state);
                insert.executeUpdate();
                return null;
            } catch (SQLException duplicate) {
                return state(connection, gid, branch, op).orElseThrow(() -> new IllegalStateException("DTM_STORE_UNAVAILABLE", duplicate));
            }
        } catch (SQLException failure) { throw new IllegalStateException("DTM_STORE_UNAVAILABLE", failure); }
    }

    public void set(String gid, String branch, String op, String state) {
        try (Connection connection = open(); PreparedStatement update = connection.prepareStatement(
                "UPDATE " + table + " SET state = ? WHERE gid = ? AND branch_id = ? AND op = ?")) {
            update.setString(1, state); update.setString(2, gid); update.setString(3, branch); update.setString(4, op);
            if (update.executeUpdate() == 0) begin(gid, branch, op, state);
        } catch (SQLException failure) { throw new IllegalStateException("DTM_STORE_UNAVAILABLE", failure); }
    }

    public Optional<String> state(String gid, String branch, String op) {
        try (Connection connection = open()) { return state(connection, gid, branch, op); }
        catch (SQLException failure) { throw new IllegalStateException("DTM_STORE_UNAVAILABLE", failure); }
    }

    private Optional<String> state(Connection connection, String gid, String branch, String op) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT state FROM " + table + " WHERE gid = ? AND branch_id = ? AND op = ?")) {
            query.setString(1, gid); query.setString(2, branch); query.setString(3, op);
            try (ResultSet rows = query.executeQuery()) { return rows.next() ? Optional.of(rows.getString(1)) : Optional.empty(); }
        }
    }

    public boolean any(String gid, String state) {
        try (Connection connection = open(); PreparedStatement query = connection.prepareStatement(
                "SELECT 1 FROM " + table + " WHERE gid = ? AND state = ?")) {
            query.setString(1, gid); query.setString(2, state);
            try (ResultSet rows = query.executeQuery()) { return rows.next(); }
        } catch (SQLException failure) { throw new IllegalStateException("DTM_STORE_UNAVAILABLE", failure); }
    }

    public void putEvidence(String gid, String branch, String evidence) {
        try (Connection connection = open(); PreparedStatement update = connection.prepareStatement(
                "UPDATE " + table + " SET evidence = ? WHERE gid = ? AND branch_id = ? AND op = 'action'")) {
            update.setString(1, evidence); update.setString(2, gid); update.setString(3, branch);
            if (update.executeUpdate() == 0) throw new IllegalStateException("DTM_STORE_ACTION_ROW_MISSING");
        } catch (SQLException failure) { throw new IllegalStateException("DTM_STORE_UNAVAILABLE", failure); }
    }

    public Optional<String> evidence(String gid, String branch) {
        try (Connection connection = open(); PreparedStatement query = connection.prepareStatement(
                "SELECT evidence FROM " + table + " WHERE gid = ? AND branch_id = ? AND op = 'action'")) {
            query.setString(1, gid); query.setString(2, branch);
            try (ResultSet rows = query.executeQuery()) { return rows.next() ? Optional.ofNullable(rows.getString(1)) : Optional.empty(); }
        } catch (SQLException failure) { throw new IllegalStateException("DTM_STORE_UNAVAILABLE", failure); }
    }
}
