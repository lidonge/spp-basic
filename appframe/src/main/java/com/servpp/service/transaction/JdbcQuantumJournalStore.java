package com.servpp.service.transaction;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import javax.sql.DataSource;

import com.servpp.service.jdbc.JdbcTransactionScope;

public class JdbcQuantumJournalStore implements QuantumJournalStore, QuantumFactLedger, com.servpp.service.test.QuantumTestEvidence {
    @Override public void observeTest() { }

    /** Commit evidence only. The remote store owns the positions, including those of a link-only command. */
    public void witness(Connection connection, TransactionContext context) throws SQLException {
        var boundary = context.getQuantumEntanglementBoundary();
        if (boundary.getRecords().isEmpty()) {
            var marker = new QuantumEntanglementBoundary(boundary.getServiceId(), boundary.getResourceIds());
            marker.addRecord(new QuantumConservationRecord("$receipt", "$receipt", BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO));
            marker.markCommitted();
            boundary = marker;
        }
        insertJournal(connection, context, boundary, null);
    }

    private static final String DEFAULT_JOURNAL_TABLE = "quantum_journal";
    private static final String DEFAULT_VALUE_TABLE = "quantum_attribute_value";
    public static final String DEFAULT_OBJECT_ID = "GLOBAL";
    private static final String CREATE_TABLE_TEMPLATE = """
            create table if not exists %s (
                transaction_id varchar(128) not null,
                boundary_service_id varchar(512) not null,
                status varchar(32) not null,
                sequence_no integer not null,
                group_id varchar(256) not null,
                attribute_id varchar(512) not null,
                object_id varchar(512) not null,
                before_value decimal(38, 12) not null,
                delta_value decimal(38, 12) not null,
                after_value decimal(38, 12) not null,
                minimum_value varchar(4096),
                maximum_value varchar(4096),
                request_fingerprint varchar(67),
                primary key (transaction_id, sequence_no)
            )
            """;
    private static final String CREATE_VALUE_TABLE_TEMPLATE = """
            create table if not exists %s (
                attribute_id varchar(512) not null,
                object_id varchar(512) not null,
                group_id varchar(256) not null,
                boundary_service_id varchar(512) not null,
                transaction_id varchar(128) not null,
                current_value decimal(38, 12) not null,
                primary key (attribute_id, object_id)
            )
            """;
    private static final String INSERT_TEMPLATE = """
            insert into %s (
                transaction_id, boundary_service_id, status, sequence_no,
                group_id, attribute_id, object_id, before_value, delta_value, after_value, minimum_value, maximum_value, request_fingerprint
            ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;
    private static final String SELECT_BY_TRANSACTION_TEMPLATE = """
            select transaction_id, boundary_service_id, status, sequence_no,
                   group_id, attribute_id, object_id, before_value, delta_value, after_value, minimum_value, maximum_value, request_fingerprint
              from %s
             where transaction_id = ?
             order by sequence_no
            """;
    private static final String SELECT_ALL_TEMPLATE = """
            select transaction_id, boundary_service_id, status, sequence_no,
                   group_id, attribute_id, object_id, before_value, delta_value, after_value, minimum_value, maximum_value, request_fingerprint
              from %s
             order by transaction_id, sequence_no
            """;
    private static final String DELETE_VALUE_TEMPLATE = "delete from %s where attribute_id = ? and object_id = ?";
    private static final String INSERT_VALUE_TEMPLATE = """
            insert into %s (
                attribute_id, object_id, group_id, boundary_service_id, transaction_id, current_value
            ) values (?, ?, ?, ?, ?, ?)
            """;
    private static final String SELECT_VALUE_TEMPLATE = """
            select current_value
              from %s
             where attribute_id = ?
               and object_id = ?
            """;
    private static final String SELECT_ALL_VALUES_TEMPLATE = """
            select attribute_id, object_id, group_id, boundary_service_id, transaction_id, current_value
              from %s
             order by attribute_id, object_id
            """;

    private final DataSource dataSource;
    private final String journalTable;
    private final String valueTable;
    private final boolean textDecimals;
    private final String journalStorage;
    private final String valueStorage;
    private final String createTable;
    private final String createValueTable;
    private final String insert;
    private final String selectByTransaction;
    private final String selectAll;
    private final String deleteValue;
    private final String insertValue;
    private final String selectValue;
    private final String selectAllValues;
    private final String selectValueForUpdate;
    private final String deleteAll;
    private final String deleteAllValues;
    /** Conditional settle writes, indexed by (minimum present ? 1 : 0) + (maximum present ? 2 : 0). */
    private final String[] conditionalUpdate = new String[4];

    public JdbcQuantumJournalStore(DataSource dataSource) {
        this(dataSource, DEFAULT_JOURNAL_TABLE, DEFAULT_VALUE_TABLE);
    }

    public JdbcQuantumJournalStore(DataSource dataSource, String journalTable, String valueTable) {
        this(dataSource, journalTable, valueTable, "decimal");
    }

    /** Physical representation choice; business arithmetic and rounding remain outside storage. */
    public JdbcQuantumJournalStore(DataSource dataSource, String journalTable, String valueTable, String decimalStorage) {
        this(dataSource, journalTable, valueTable, decimalStorage, "", "");
    }

    /**
     * As above, with PostgreSQL storage parameters for the two tables (PHY keys {@code journalTableStorage} and
     * {@code valueTableStorage}, {@code name=value,...}); other databases ignore them.
     */
    public JdbcQuantumJournalStore(DataSource dataSource, String journalTable, String valueTable, String decimalStorage,
                                   String journalStorage, String valueStorage) {
        if (!java.util.Set.of("decimal", "text").contains(decimalStorage == null ? "" : decimalStorage)) {
            throw new IllegalArgumentException("Unsupported quantum decimalStorage: " + decimalStorage);
        }
        textDecimals = "text".equals(decimalStorage);
        this.dataSource = dataSource;
        this.journalTable = normalizeTableName(journalTable, DEFAULT_JOURNAL_TABLE);
        this.valueTable = normalizeTableName(valueTable, DEFAULT_VALUE_TABLE);
        createTable = decimalSchema(CREATE_TABLE_TEMPLATE).formatted(this.journalTable);
        createValueTable = decimalSchema(CREATE_VALUE_TABLE_TEMPLATE).formatted(this.valueTable);
        insert = INSERT_TEMPLATE.formatted(this.journalTable);
        selectByTransaction = SELECT_BY_TRANSACTION_TEMPLATE.formatted(this.journalTable);
        selectAll = SELECT_ALL_TEMPLATE.formatted(this.journalTable);
        deleteValue = DELETE_VALUE_TEMPLATE.formatted(this.valueTable);
        insertValue = INSERT_VALUE_TEMPLATE.formatted(this.valueTable);
        selectValue = SELECT_VALUE_TEMPLATE.formatted(this.valueTable);
        selectAllValues = SELECT_ALL_VALUES_TEMPLATE.formatted(this.valueTable);
        selectValueForUpdate = selectValue + " for update";
        deleteAll = "delete from " + this.journalTable;
        deleteAllValues = "delete from " + this.valueTable;
        for (int variant = 0; variant < 4; variant++) {
            conditionalUpdate[variant] = "update " + this.valueTable
                    + " set group_id = ?, boundary_service_id = ?, transaction_id = ?, current_value = ?"
                    + " where attribute_id = ? and object_id = ? and current_value = ?"
                    + ((variant & 1) != 0 ? " and ? >= ?" : "") + ((variant & 2) != 0 ? " and ? <= ?" : "");
        }
        this.journalStorage = journalStorage == null ? "" : journalStorage;
        this.valueStorage = valueStorage == null ? "" : valueStorage;
        ensureTable();
    }

    @Override
    public boolean supportsInvocationBounds() { return true; }

    /** The most decimals an amount may carry: the storage scale of the value column, none for text storage. */
    public int amountScale() { return textDecimals ? -1 : 12; }

    @Override
    public void append(TransactionContext context, QuantumEntanglementBoundary boundary) {
        try {
            JdbcTransactionScope.execute(dataSource, connection -> {
                appendInTransaction(connection, context, boundary);
                return null;
            });
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot append quantum journal", e);
        }
    }

    /** Applies the ready quantum records on the connection that owns the source transaction. */
    void settlePending(TransactionContext context, QuantumEntanglementBoundary boundary) {
        int settled = context.settledQuantumRecords();
        List<QuantumConservationRecord> records = boundary.getRecords();
        if (settled == records.size()) return;
        Connection connection = JdbcTransactionScope.currentConnection(dataSource).orElseThrow();
        try {
            upsertValues(connection, context, boundary, records.subList(settled, records.size()));
            context.settledQuantumRecords(records.size());
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot settle quantum values", failure);
        }
    }

    /**
     * Appends a boundary whose transaction id the caller has already looked up inside the same JDBC scope (under the
     * row locks of its positions), so the idempotency lookup is not repeated.
     */
    private void appendChecked(TransactionContext context, QuantumEntanglementBoundary boundary, String fingerprint) {
        try {
            JdbcTransactionScope.execute(dataSource, connection -> {
                insertJournal(connection, context, boundary, fingerprint);
                upsertValues(connection, context, boundary, boundary.getRecords().subList(context.settledQuantumRecords(),
                        boundary.getRecords().size()));
                return null;
            });
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot append quantum journal", e);
        }
    }

    /**
     * The primary key also arbitrates requests with the same key and disjoint position locks. A savepoint
     * lets PostgreSQL read the winner after a duplicate insert without rolling back the owning transaction.
     */
    List<QuantumJournalEntry> appendSettlement(TransactionContext context, QuantumEntanglementBoundary boundary,
                                               String requestFingerprint) {
        try {
            return JdbcTransactionScope.execute(dataSource, connection -> {
                var beforeAppend = connection.setSavepoint();
                boolean journalInserted = false;
                try {
                    insertJournal(connection, context, boundary, requestFingerprint);
                    journalInserted = true;
                    upsertValues(connection, context, boundary, boundary.getRecords());
                } catch (SQLException | RuntimeException failure) {
                    try {
                        connection.rollback(beforeAppend);
                        connection.releaseSavepoint(beforeAppend);
                    } catch (SQLException rollbackFailure) {
                        rollbackFailure.addSuppressed(failure);
                        throw rollbackFailure;
                    }
                    if (!journalInserted && failure instanceof SQLException sql && "23505".equals(sql.getSQLState())) {
                        var prior = findByTransactionId(connection, context.getId());
                        if (!prior.isEmpty()) return prior;
                    }
                    throw failure;
                }
                connection.releaseSavepoint(beforeAppend);
                return List.of();
            });
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot append quantum settlement", e);
        }
    }

    /** The journal entries of a transaction, read on the connection of the running JDBC scope when there is one. */
    List<QuantumJournalEntry> findByTransactionIdInScope(String transactionId) {
        Optional<Connection> current = JdbcTransactionScope.currentConnection(dataSource);
        if (current.isEmpty()) return findByTransactionId(transactionId);
        try {
            return findByTransactionId(current.get(), transactionId);
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot query quantum journal", e);
        }
    }

    @Override
    public List<QuantumJournalEntry> findByTransactionId(String transactionId) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(selectByTransaction)) {
            statement.setString(1, transactionId);
            try (ResultSet resultSet = statement.executeQuery()) {
                return readEntries(resultSet);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot query quantum journal", e);
        }
    }

    public List<QuantumJournalEntry> findAll() {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(selectAll);
             ResultSet resultSet = statement.executeQuery()) {
            return readEntries(resultSet);
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot query quantum journal", e);
        }
    }

    private record Position(String attribute, String object) {
        Position(QuantumConservationRecord record) {
            this(record.getAttributeId(), record.getObjectId());
        }
    }

    private static final class ReversePosition {
        BigDecimal current, minimum, maximum;
        int remaining;

        void include(QuantumConservationRecord source) {
            remaining++;
            if (source.getMinimum() != null)
                minimum = minimum == null ? source.getMinimum() : minimum.max(source.getMinimum());
            if (source.getMaximum() != null)
                maximum = maximum == null ? source.getMaximum() : maximum.min(source.getMaximum());
        }

        QuantumConservationRecord reverse(QuantumConservationRecord source) {
            BigDecimal before = current;
            BigDecimal delta = source.getDeltaValue().negate();
            current = before.add(delta);
            // Preserve per-group evidence, checking the intersected interval at the final net value.
            boolean finalLeg = --remaining == 0;
            var record = new QuantumConservationRecord(source.getGroupId(), source.getAttributeId(), source.getObjectId(),
                    before, delta, current, finalLeg ? minimum : null, finalLeg ? maximum : null);
            // A caller can catch a rejection inside a shared transaction. Check under lock before any journal write.
            if (finalLeg && (minimum != null && current.compareTo(minimum) < 0
                    || maximum != null && current.compareTo(maximum) > 0)) throw new QuantumBoundRejection(record);
            return record;
        }
    }

    static final class ReversalMismatch extends IllegalStateException {
        ReversalMismatch() { super("QUANTUM_REVERSAL_RETRY_MISMATCH"); }
    }

    /** Reverse committed deltas against current values, preserving all later settlements. */
    public void reverseDeltas(TransactionContext context, QuantumEntanglementBoundary original) {
        reverseDeltas(context, original, null);
    }

    void reverseDeltas(TransactionContext context, QuantumEntanglementBoundary original, String fingerprint) {
        executeInTransaction(() -> {
            // Lock once per physical position. A concurrent duplicate must see the first receipt
            // before checking what would now be a second debit.
            var records = original.getRecords();
            var positions = new java.util.TreeMap<Position, ReversePosition>(
                    java.util.Comparator.comparing(Position::attribute).thenComparing(Position::object));
            for (var source : records)
                positions.computeIfAbsent(new Position(source), key -> new ReversePosition()).include(source);
            positions.forEach((key, position) -> position.current = findCurrentValueForUpdate(key.attribute(), key.object())
                    .orElseThrow(() -> new IllegalStateException("QUANTUM_REVERSAL_VALUE_MISSING")));
            List<QuantumJournalEntry> prior = findByTransactionIdInScope(context.getId());
            if (!prior.isEmpty()) {
                // Legacy command receipts without a fingerprint cannot prove which payment was reversed.
                if (prior.size() != records.size()
                        || !java.util.Objects.equals(fingerprint, prior.getFirst().requestFingerprint()))
                    throw new ReversalMismatch();
                for (int index = 0; index < prior.size(); index++) {
                    var done = prior.get(index);
                    var source = records.get(index);
                    if (!done.getBoundaryServiceId().equals(original.getServiceId())
                            || !done.getAttributeId().equals(source.getAttributeId())
                            || !done.getObjectId().equals(source.getObjectId())
                            || !done.getGroupId().equals(source.getGroupId())
                            || done.getDeltaValue().compareTo(source.getDeltaValue().negate()) != 0
                            || done.getStatus() != QuantumEntanglementBoundary.Status.ROLLED_BACK)
                        throw new ReversalMismatch();
                }
                return;
            }
            var reversal = new QuantumEntanglementBoundary(original.getServiceId(), original.getResourceIds());
            for (var source : records)
                reversal.addRecord(positions.get(new Position(source)).reverse(source));
            reversal.validateConservation();
            reversal.markRolledBack();
            appendChecked(context, reversal, fingerprint);
        });
    }

    public Optional<BigDecimal> findCurrentValue(String attributeId) {
        return findCurrentValue(attributeId, DEFAULT_OBJECT_ID);
    }

    public Optional<BigDecimal> findCurrentValue(String attributeId, String objectId) {
        var pending = com.servpp.service.ngr.QuantumStores.pendingLocalQuantumValue(this, attributeId, normalizeObjectId(objectId));
        if (pending.isPresent()) return pending;
        try {
            Optional<Connection> current = JdbcTransactionScope.currentConnection(dataSource);
            if (current.isPresent()) {
                return findCurrentValue(current.get(), attributeId, objectId, false);
            }
            try (Connection connection = dataSource.getConnection()) {
                return findCurrentValue(connection, attributeId, objectId, false);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot query quantum attribute value", e);
        }
    }

    /** Several quantums of one object in one statement; this transaction's pending values first, as per attribute. */
    @Override
    public java.util.Map<String, BigDecimal> findCurrentValues(List<String> attributeIds, String objectId) {
        if (attributeIds.size() < 2) return QuantumFactLedger.super.findCurrentValues(attributeIds, objectId);
        String id = normalizeObjectId(objectId);
        java.util.Map<String, BigDecimal> values = new java.util.HashMap<>();
        List<String> stored = new ArrayList<>(attributeIds.size());
        for (String attributeId : attributeIds) {
            var pending = com.servpp.service.ngr.QuantumStores.pendingLocalQuantumValue(this, attributeId, id);
            if (pending.isPresent()) values.put(attributeId, pending.get()); else stored.add(attributeId);
        }
        if (stored.isEmpty()) return values;
        StringBuilder sql = new StringBuilder("select attribute_id, current_value from ").append(valueTable)
                .append(" where object_id = ? and attribute_id in (");
        for (int i = 0; i < stored.size(); i++) sql.append(i == 0 ? "?" : ", ?");
        sql.append(")");
        try {
            Optional<Connection> current = JdbcTransactionScope.currentConnection(dataSource);
            if (current.isPresent()) readValues(current.get(), sql.toString(), id, stored, values);
            else try (Connection connection = dataSource.getConnection()) { readValues(connection, sql.toString(), id, stored, values); }
            return values;
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot query quantum attribute values", e);
        }
    }

    private static void readValues(Connection connection, String sql, String objectId, List<String> attributeIds,
                                   java.util.Map<String, BigDecimal> values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, objectId);
            for (int i = 0; i < attributeIds.size(); i++) statement.setString(i + 2, attributeIds.get(i));
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) values.put(resultSet.getString(1), resultSet.getBigDecimal(2));
            }
        }
    }

    public Optional<BigDecimal> findCurrentValueForUpdate(String attributeId) {
        return findCurrentValueForUpdate(attributeId, DEFAULT_OBJECT_ID);
    }

    public Optional<BigDecimal> findCurrentValueForUpdate(String attributeId, String objectId) {
        try {
            Optional<Connection> current = JdbcTransactionScope.currentConnection(dataSource);
            if (current.isPresent()) {
                return findCurrentValue(current.get(), attributeId, objectId, true);
            }
            return JdbcTransactionScope.execute(dataSource,
                    connection -> findCurrentValue(connection, attributeId, objectId, true));
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot query quantum attribute value for update", e);
        }
    }

    /**
     * Locks a position for the running transaction. A position that does not exist yet is opened at {@code initial},
     * the value the caller holds for it, and reported as absent (empty), exactly as before: the caller keeps that
     * value as its before-value. A {@code SELECT ... FOR UPDATE} on a missing row locks nothing, so two transactions
     * that both found the position absent would both open it: a duplicate key, or a before-value taken from an absent
     * row that the other transaction has since filled. The insert serialises them on the primary key: the later one
     * waits for the first to commit, then reads and locks the committed row and returns its value. An opened row
     * rolls back with its transaction.
     */
    public Optional<BigDecimal> findOrOpenForUpdate(String attributeId, String objectId, BigDecimal initial) {
        try {
            Optional<Connection> current = JdbcTransactionScope.currentConnection(dataSource);
            if (current.isPresent()) return openAndLock(current.get(), attributeId, objectId, initial);
            return JdbcTransactionScope.execute(dataSource,
                    connection -> openAndLock(connection, attributeId, objectId, initial));
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot lock or open quantum attribute value", e);
        }
    }

    private Optional<BigDecimal> openAndLock(Connection connection, String attributeId, String objectId,
                                             BigDecimal initial) throws SQLException {
        Optional<BigDecimal> value = findCurrentValue(connection, attributeId, objectId, true);
        if (value.isPresent()) return value;
        BigDecimal opening = initial == null ? BigDecimal.ZERO : initial;
        if (!textDecimals) {
            // Not representable: leave it to the settlement, which reports the capacity error.
            if (opening.stripTrailingZeros().scale() > 12 || opening.setScale(12, java.math.RoundingMode.DOWN).precision() > 38)
                return Optional.empty();
            opening = opening.setScale(12, java.math.RoundingMode.UNNECESSARY);
        }
        java.sql.Savepoint savepoint = connection.setSavepoint();
        try (PreparedStatement statement = connection.prepareStatement(insertValue)) {
            statement.setString(1, attributeId); statement.setString(2, normalizeObjectId(objectId));
            statement.setString(3, "opening"); statement.setString(4, ""); statement.setString(5, "");
            if (textDecimals) statement.setString(6, opening.toPlainString()); else statement.setBigDecimal(6, opening);
            statement.executeUpdate();
            connection.releaseSavepoint(savepoint);
            return Optional.empty();
        } catch (SQLException failure) {
            // Another transaction opened the same position first and has committed: read and lock theirs.
            if (failure.getSQLState() == null || !failure.getSQLState().startsWith("23")) throw failure;
            connection.rollback(savepoint);
        }
        return findCurrentValue(connection, attributeId, objectId, true);
    }

    public void executeInTransaction(Runnable action) {
        try {
            JdbcTransactionScope.execute(dataSource, connection -> {
                action.run();
                return null;
            });
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot execute quantum transaction", e);
        }
    }

    private Optional<BigDecimal> findCurrentValue(Connection connection, String attributeId, String objectId,
                                                  boolean forUpdate) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(forUpdate ? selectValueForUpdate : selectValue)) {
            statement.setString(1, attributeId);
            statement.setString(2, normalizeObjectId(objectId));
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return Optional.empty();
                }
                return Optional.of(resultSet.getBigDecimal("current_value"));
            }
        }
    }

    private List<QuantumJournalEntry> readEntries(ResultSet resultSet) throws SQLException {
        List<QuantumJournalEntry> entries = new ArrayList<>();
        while (resultSet.next()) {
            QuantumConservationRecord record = new QuantumConservationRecord(
                    resultSet.getString("group_id"),
                    resultSet.getString("attribute_id"),
                    resultSet.getString("object_id"),
                    resultSet.getBigDecimal("before_value"),
                    resultSet.getBigDecimal("delta_value"),
                    resultSet.getBigDecimal("after_value"),
                    resultSet.getBigDecimal("minimum_value"),
                    resultSet.getBigDecimal("maximum_value"));
            entries.add(new QuantumJournalEntry(
                    resultSet.getString("transaction_id"),
                    resultSet.getString("boundary_service_id"),
                    QuantumEntanglementBoundary.Status.valueOf(resultSet.getString("status")),
                    resultSet.getInt("sequence_no"),
                    record, resultSet.getString("request_fingerprint")));
        }
        return entries;
    }

    public List<QuantumAttributeValue> findCurrentValues() {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(selectAllValues);
             ResultSet resultSet = statement.executeQuery()) {
            List<QuantumAttributeValue> values = new ArrayList<>();
            while (resultSet.next()) {
                values.add(new QuantumAttributeValue(
                        resultSet.getString("attribute_id"),
                        resultSet.getString("object_id"),
                        resultSet.getString("group_id"),
                        resultSet.getString("boundary_service_id"),
                        resultSet.getString("transaction_id"),
                        resultSet.getBigDecimal("current_value")));
            }
            return values;
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot query quantum attribute values", e);
        }
    }

    /** Provision a new participant's facts in the same declared resource transaction. */
    public void insertInitialValue(String attributeId, String objectId, BigDecimal currentValue) {
        Connection connection = JdbcTransactionScope.currentConnection(dataSource)
                .orElseThrow(() -> new IllegalStateException("QUANTUM_PROVISION_RESOURCE_NOT_ENLISTED"));
        BigDecimal stored = currentValue;
        if (!textDecimals) {
            stored = currentValue.setScale(12, java.math.RoundingMode.UNNECESSARY);
            if (stored.precision() > 38) throw new IllegalStateException("QUANTUM_VALUE_STORAGE_OVERFLOW");
        }
        try (PreparedStatement statement = connection.prepareStatement(insertValue)) {
            statement.setString(1, attributeId); statement.setString(2, normalizeObjectId(objectId));
            statement.setString(3, "provisioning"); statement.setString(4, ""); statement.setString(5, "");
            if (textDecimals) statement.setString(6, stored.toPlainString()); else statement.setBigDecimal(6, stored);
            statement.executeUpdate();
        } catch (SQLException failure) { throw new IllegalStateException("QUANTUM_PROVISION_FAILED", failure); }
    }

    /**
     * Closes a quantum left at zero by a member row that is gone, inside the current resource transaction, so a new
     * member of the same identity opens it again (an owner-scoped member number is reused within its array). A quantum
     * that is not zero is kept.
     */
    public void retireZeroValue(String attributeId, String objectId) {
        Connection connection = JdbcTransactionScope.currentConnection(dataSource)
                .orElseThrow(() -> new IllegalStateException("QUANTUM_PROVISION_RESOURCE_NOT_ENLISTED"));
        try {
            var value = findCurrentValue(connection, attributeId, objectId, true);
            if (value.isEmpty() || value.get().signum() != 0) return;
            try (PreparedStatement delete = connection.prepareStatement(deleteValue)) {
                delete.setString(1, attributeId);
                delete.setString(2, normalizeObjectId(objectId));
                delete.executeUpdate();
            }
        } catch (SQLException failure) { throw new IllegalStateException("QUANTUM_RETIRE_FAILED", failure); }
    }

    /** Missing-only technical provisioning; never overwrite previously traded values. */
    public void initializeValueIfAbsent(String attributeId, String objectId, BigDecimal currentValue) {
        if (!com.servpp.service.runtime.DatabaseInitializationContext.isActive())
            throw new IllegalStateException("DATABASE_INITIALIZATION_CONTEXT_REQUIRED");
        provisionMissingValue(attributeId, objectId, currentValue);
    }

    @Override public void replaceFixtureValue(String attributeId, String objectId, BigDecimal value) {
        if (!com.servpp.service.runtime.TestFixtureContext.isActive())
            throw new IllegalStateException("TEST_FIXTURE_CONTEXT_REQUIRED");
        Connection connection = JdbcTransactionScope.currentConnection(dataSource)
                .orElseThrow(() -> new IllegalStateException("QUANTUM_PROVISION_RESOURCE_NOT_ENLISTED"));
        try { upsertValue(connection, null, null, "fixture", attributeId, objectId, value); }
        catch (SQLException failure) { throw new IllegalStateException("QUANTUM_FIXTURE_REPLACEMENT_FAILED", failure); }
    }

    /** A zero fact establishes an address; it transfers no quantity between participants. */
    public void initializeZeroValueIfAbsent(String attributeId, String objectId) {
        try { provisionMissingValue(attributeId, objectId, BigDecimal.ZERO); }
        catch (IllegalStateException failure) {
            // Another technical replay may have inserted the same address concurrently.
            Throwable cause = failure.getCause();
            if (cause instanceof SQLException sql && sql.getSQLState() != null
                    && sql.getSQLState().startsWith("23")
                    && findCurrentValue(attributeId, objectId).isPresent()) return;
            throw failure;
        }
    }

    private void provisionMissingValue(String attributeId, String objectId, BigDecimal currentValue) {
        try {
            JdbcTransactionScope.execute(dataSource, connection -> {
                if (findCurrentValue(connection, attributeId, objectId, false).isEmpty())
                    insertInitialValue(attributeId, objectId, currentValue);
                return null;
            });
        } catch (SQLException failure) {
            throw new IllegalStateException("QUANTUM_INITIALIZATION_FAILED", failure);
        }
    }

    public void seedCurrentValue(String groupId, String attributeId, BigDecimal currentValue) {
        seedCurrentValue(groupId, attributeId, DEFAULT_OBJECT_ID, currentValue);
    }

    public void seedCurrentValue(String groupId, String attributeId, String objectId, BigDecimal currentValue) {
        try (Connection connection = dataSource.getConnection()) {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                upsertValue(connection, null, null, groupId, attributeId, objectId, currentValue);
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            } finally {
                connection.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot seed quantum attribute value", e);
        }
    }

    @Override
    public void clear() {
        try (Connection connection = dataSource.getConnection();
            Statement statement = connection.createStatement()) {
            statement.executeUpdate(deleteAll);
            statement.executeUpdate(deleteAllValues);
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot clear quantum journal", e);
        }
    }

    private String decimalSchema(String template) {
        return textDecimals ? template.replace("decimal(38, 12)", "varchar(4096)") : template;
    }

    private void verifyTextColumns(Statement statement, String table, String columns) throws SQLException {
        try (ResultSet result = statement.executeQuery("select " + columns + " from " + table + " where 1 = 0")) {
            var metadata = result.getMetaData();
            for (int index = 1; index <= metadata.getColumnCount(); index++) {
                int type = metadata.getColumnType(index);
                boolean text = java.util.Set.of(java.sql.Types.CHAR, java.sql.Types.VARCHAR, java.sql.Types.LONGVARCHAR,
                        java.sql.Types.NCHAR, java.sql.Types.NVARCHAR, java.sql.Types.LONGNVARCHAR,
                        java.sql.Types.CLOB, java.sql.Types.NCLOB).contains(type);
                if (!text || metadata.getPrecision(index) < 4096) {
                    throw new IllegalStateException("QUANTUM_DECIMAL_STORAGE_MISMATCH: " + table + "." + metadata.getColumnName(index));
                }
            }
        }
    }

    /** PostgreSQL storage parameters of the two tables (idempotent); a no-op on every other database. */
    private void applyStorage(Connection connection, Statement statement) throws SQLException {
        if (!com.servpp.service.repository.SqlDialect.isPostgres(connection)) return;
        for (String[] table : new String[][] {{journalTable, journalStorage}, {valueTable, valueStorage}}) {
            if (table[1].isEmpty()) continue;
            // The compiler checked the names and values against its whitelist; this only guards the SQL text.
            if (!table[1].matches("[a-z_]+=-?[0-9a-z.]+(,[a-z_]+=-?[0-9a-z.]+)*"))
                throw new IllegalArgumentException("Invalid table storage parameters: " + table[1]);
            statement.execute("alter table " + table[0] + " set (" + table[1].replace(",", ", ") + ")");
        }
    }

    /** Add nullable evidence columns to existing journals. */
    private void ensureEvidenceColumns(Statement statement) throws SQLException {
        var names = new java.util.TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        try (ResultSet columns = statement.executeQuery("select * from " + journalTable + " where 1 = 0")) {
            var metadata = columns.getMetaData();
            for (int i = 1; i <= metadata.getColumnCount(); i++) names.add(metadata.getColumnName(i));
        }
        for (String column : List.of("minimum_value", "maximum_value", "request_fingerprint")) {
            String type = column.equals("request_fingerprint") ? "varchar(67)" : "varchar(4096)";
            if (!names.contains(column))
                statement.execute("alter table " + journalTable + " add column if not exists " + column + " " + type);
        }
    }

    private void ensureTable() {
        try (Connection connection = dataSource.getConnection();
            Statement statement = connection.createStatement()) {
            statement.execute(createTable);
            ensureEvidenceColumns(statement);
            statement.execute(createValueTable);
            if (!journalStorage.isEmpty() || !valueStorage.isEmpty()) applyStorage(connection, statement);
            if (textDecimals) {
                verifyTextColumns(statement, journalTable, "before_value, delta_value, after_value");
                verifyTextColumns(statement, valueTable, "current_value");
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot create quantum journal table", e);
        }
    }

    private List<QuantumJournalEntry> findByTransactionId(Connection connection,
                                                          String transactionId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(selectByTransaction)) {
            statement.setString(1, transactionId);
            try (ResultSet resultSet = statement.executeQuery()) {
                return readEntries(resultSet);
            }
        }
    }

    private void appendInTransaction(Connection connection, TransactionContext context,
                                     QuantumEntanglementBoundary boundary) throws SQLException {
        // A freshly drawn transaction id that has not appended yet cannot have journal entries: skip the lookup.
        if (context.journalMayExist()) {
            List<QuantumJournalEntry> existingEntries = findByTransactionId(connection, context.getId());
            if (!existingEntries.isEmpty()) {
                QuantumJournalIdempotency.requireMatchingRetry(context, boundary, existingEntries);
                return;
            }
        }
        context.journalAppended();
        insertJournal(connection, context, boundary, null);
        List<QuantumConservationRecord> records = boundary.getRecords();
        upsertValues(connection, context, boundary, records.subList(context.settledQuantumRecords(), records.size()));
    }

    private void insertJournal(Connection connection, TransactionContext context,
                               QuantumEntanglementBoundary boundary, String requestFingerprint) throws SQLException {
        List<QuantumConservationRecord> records = boundary.getRecords();
        // A transaction without quantum movements has nothing to journal (an empty batch still costs a driver round).
        if (records.isEmpty()) return;
        try (PreparedStatement statement = connection.prepareStatement(insert)) {
            for (int i = 0; i < records.size(); i++) {
                QuantumConservationRecord record = records.get(i);
                statement.setString(1, context.getId());
                statement.setString(2, boundary.getServiceId());
                statement.setString(3, boundary.getStatus().name());
                statement.setInt(4, i);
                statement.setString(5, record.getGroupId());
                statement.setString(6, record.getAttributeId());
                statement.setString(7, normalizeObjectId(record.getObjectId()));
                statement.setBigDecimal(8, record.getBeforeValue());
                statement.setBigDecimal(9, record.getDeltaValue());
                statement.setBigDecimal(10, record.getAfterValue());
                // Invocation limits may have more fractional digits than the stored balances.
                statement.setString(11, record.getMinimum() == null ? null : record.getMinimum().toString());
                statement.setString(12, record.getMaximum() == null ? null : record.getMaximum().toString());
                statement.setString(13, i == 0 ? requestFingerprint : null);
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private void upsertValues(Connection connection, TransactionContext context, QuantumEntanglementBoundary boundary,
                              List<QuantumConservationRecord> records) throws SQLException {
        // On PostgreSQL the conditional writes of consecutive positions that this transaction has not read as absent
        // go out as one statement (see settleRun); the records are still decided in their own order.
        boolean batched = batchedSettle && records.size() > 1 && postgres(connection);
        List<QuantumConservationRecord> run = batched ? new ArrayList<>() : null;
        java.util.Set<String> runPositions = batched ? new java.util.HashSet<>() : null;
        for (QuantumConservationRecord record : records) {
            // One conditional write carries the before-value check and the bounds, so a position costs one
            // statement; the diagnostic read runs only when the write matched no row. Text storage compares the
            // stored text with the before-value's plain text: a match proves numeric equality, and any other
            // spelling of the same number falls through to the checked (numeric) path below, as before.
            // A position this transaction already read as absent skips the conditional write, which could only match
            // no row; the checked path below decides it exactly as it would after a write that matched none.
            String position = record.getAttributeId() + '\u0000' + normalizeObjectId(record.getObjectId());
            boolean absent = absentPositions(context).contains(position);
            if (batched) {
                // A position met twice in one run is a later leg on a changed value: it waits for the earlier one.
                if (absent || runPositions.contains(position)) { settleRun(connection, context, boundary, run); runPositions.clear(); }
                if (!absent) {
                    // The run's earlier records are decided first, as the capacity check of a record comes after them.
                    try { if (!textDecimals) checkStorageCapacity(record); }
                    catch (IllegalStateException capacity) { settleRun(connection, context, boundary, run); runPositions.clear(); throw capacity; }
                    run.add(record); runPositions.add(position);
                    continue;
                }
            } else if (!absent && settleExisting(connection, context, boundary, record)) continue;
            boolean exists = verifyBeforeValue(connection, record);
            settleValue(connection, context, boundary, record, exists);
        }
        if (batched) settleRun(connection, context, boundary, run);
    }

    private static void checkStorageCapacity(QuantumConservationRecord record) {
        if (record.getAfterValue().setScale(12, java.math.RoundingMode.UNNECESSARY).precision() > 38)
            throw new IllegalStateException("QUANTUM_DECIMAL_STORAGE_CAPACITY_EXCEEDED");
    }

    private volatile Boolean postgres;
    /** Test switch: false keeps the one-statement-per-leg path on PostgreSQL, to compare it with the batched one. */
    volatile boolean batchedSettle = true;
    /** Test counter: multi-position statements sent. */
    final java.util.concurrent.atomic.AtomicInteger batchedStatements = new java.util.concurrent.atomic.AtomicInteger();

    private boolean postgres(Connection connection) throws SQLException {
        Boolean known = postgres;
        if (known == null) postgres = known = "PostgreSQL".equals(connection.getMetaData().getDatabaseProductName());
        return known;
    }

    private static final String RUN_ROW = "(?, ?, ?, ?::numeric, ?, ?, ?::numeric, ?::numeric, ?::numeric)";
    /** Text storage compares the stored text with the before-value's plain text, as the single conditional write does. */
    private static final String RUN_ROW_TEXT = "(?, ?, ?, ?::numeric, ?, ?, ?::text, ?::numeric, ?::numeric)";

    /**
     * The conditional writes of the positions of one run (all different) as one statement. Every position whose row
     * matched is settled; each that did not goes through the checked path in record order, which decides it exactly
     * as after a single conditional write that matched no row. The positions are independent rows, so the writes of
     * the matched ones do not depend on the order in which the unmatched ones are decided.
     */
    private void settleRun(Connection connection, TransactionContext context, QuantumEntanglementBoundary boundary,
                           List<QuantumConservationRecord> run) throws SQLException {
        if (run.isEmpty()) return;
        List<QuantumConservationRecord> pending = new ArrayList<>(run);
        run.clear();
        if (pending.size() == 1) {
            if (settleExisting(connection, context, boundary, pending.get(0))) return;
        } else {
            java.util.Set<String> matched = new java.util.HashSet<>();
            batchedStatements.incrementAndGet();
            String sql = "update " + valueTable + " t set group_id = v.g, boundary_service_id = v.b, transaction_id = v.x, current_value = v.a"
                    + " from (values " + String.join(", ", java.util.Collections.nCopies(pending.size(), textDecimals ? RUN_ROW_TEXT : RUN_ROW))
                    + ") as v(g, b, x, a, at, ob, bef, mn, mx)"
                    + " where t.attribute_id = v.at and t.object_id = v.ob and t.current_value = v.bef"
                    + " and (v.mn is null or v.a >= v.mn) and (v.mx is null or v.a <= v.mx)"
                    + " returning t.attribute_id, t.object_id";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                int index = 1;
                for (QuantumConservationRecord record : pending) {
                    statement.setString(index++, record.getGroupId());
                    statement.setString(index++, boundary.getServiceId());
                    statement.setString(index++, context.getId());
                    statement.setBigDecimal(index++, record.getAfterValue());
                    statement.setString(index++, record.getAttributeId());
                    statement.setString(index++, normalizeObjectId(record.getObjectId()));
                    if (textDecimals) statement.setString(index++, record.getBeforeValue().toPlainString());
                    else statement.setBigDecimal(index++, record.getBeforeValue());
                    if (record.getMinimum() != null) statement.setBigDecimal(index++, record.getMinimum());
                    else statement.setNull(index++, java.sql.Types.NUMERIC);
                    if (record.getMaximum() != null) statement.setBigDecimal(index++, record.getMaximum());
                    else statement.setNull(index++, java.sql.Types.NUMERIC);
                }
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) matched.add(rows.getString(1) + '\u0000' + rows.getString(2));
                }
            }
            if (matched.size() == pending.size()) return;
            pending.removeIf(record -> matched.contains(record.getAttributeId() + '\u0000' + normalizeObjectId(record.getObjectId())));
        }
        for (QuantumConservationRecord record : pending) {
            boolean exists = verifyBeforeValue(connection, record);
            settleValue(connection, context, boundary, record, exists);
        }
    }

    /**
     * Writes the after-value of an existing position when its current value still equals the record's before-value
     * and the after-value lies within the record's bounds. Returns false when no row matched, leaving the decision
     * (absent position, concurrent change or bound rejection) to the checked path.
     */
    private boolean settleExisting(Connection connection, TransactionContext context, QuantumEntanglementBoundary boundary,
                                   QuantumConservationRecord record) throws SQLException {
        return settleExisting(connection, context.getId(), boundary.getServiceId(), record);
    }

    private boolean settleExisting(Connection connection, String transactionId, String boundaryServiceId,
                                   QuantumConservationRecord record) throws SQLException {
        if (!textDecimals) {
            BigDecimal stored = record.getAfterValue().setScale(12, java.math.RoundingMode.UNNECESSARY);
            if (stored.precision() > 38) throw new IllegalStateException("QUANTUM_DECIMAL_STORAGE_CAPACITY_EXCEEDED");
        }
        String sql = conditionalUpdate[(record.getMinimum() != null ? 1 : 0) + (record.getMaximum() != null ? 2 : 0)];
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, record.getGroupId());
            statement.setString(2, boundaryServiceId);
            statement.setString(3, transactionId);
            statement.setBigDecimal(4, record.getAfterValue());
            statement.setString(5, record.getAttributeId());
            statement.setString(6, normalizeObjectId(record.getObjectId()));
            if (textDecimals) statement.setString(7, record.getBeforeValue().toPlainString());
            else statement.setBigDecimal(7, record.getBeforeValue());
            int index = 8;
            if (record.getMinimum() != null) {
                statement.setBigDecimal(index++, record.getAfterValue());
                statement.setBigDecimal(index++, record.getMinimum());
            }
            if (record.getMaximum() != null) {
                statement.setBigDecimal(index++, record.getAfterValue());
                statement.setBigDecimal(index, record.getMaximum());
            }
            return statement.executeUpdate() == 1;
        }
    }

    private static java.util.Set<String> absentPositions(TransactionContext context) {
        return context.getOrCreateAttribute("spp.quantum.absentPositions", java.util.HashSet::new);
    }

    /** The locked before-value supplies the calculation basis; bounds are predicates of the write. */
    private boolean verifyBeforeValue(Connection connection, QuantumConservationRecord record) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(selectValueForUpdate)) {
            statement.setString(1, record.getAttributeId());
            statement.setString(2, normalizeObjectId(record.getObjectId()));
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) return false;
                BigDecimal currentValue = resultSet.getBigDecimal("current_value");
                if (currentValue.compareTo(record.getBeforeValue()) != 0) {
                    throw new IllegalStateException("quantum attribute " + record.getAttributeId()
                            + " object " + record.getObjectId()
                            + " current value " + currentValue + " does not match before value "
                            + record.getBeforeValue());
                }
                return true;
            }
        }
    }

    private void settleValue(Connection connection, TransactionContext context, QuantumEntanglementBoundary boundary,
                             QuantumConservationRecord record, boolean exists) throws SQLException {
        settleValue(connection, context.getId(), boundary.getServiceId(), record, exists);
    }

    private void settleValue(Connection connection, String transactionId, String boundaryServiceId,
                             QuantumConservationRecord record, boolean exists) throws SQLException {
        if (!textDecimals) {
            // A storage codec must not silently change the value whose interval is checked.
            BigDecimal stored = record.getAfterValue().setScale(12, java.math.RoundingMode.UNNECESSARY);
            if (stored.precision() > 38)
                throw new IllegalStateException("QUANTUM_DECIMAL_STORAGE_CAPACITY_EXCEEDED");
        }
        String sql = exists
                ? "update " + valueTable + " set group_id = ?, boundary_service_id = ?, transaction_id = ?, current_value = ?"
                    + " where attribute_id = ? and object_id = ?"
                : "insert into " + valueTable
                    + " (group_id, boundary_service_id, transaction_id, current_value, attribute_id, object_id)"
                    + " select ?, ?, ?, ?, ?, ? where 1 = 1";
        // Compare typed numeric parameters. Never cast text storage to a fixed precision decimal.
        if (record.getMinimum() != null) sql += " and ? >= ?";
        if (record.getMaximum() != null) sql += " and ? <= ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, record.getGroupId());
            statement.setString(2, boundaryServiceId);
            statement.setString(3, transactionId);
            statement.setBigDecimal(4, record.getAfterValue());
            statement.setString(5, record.getAttributeId());
            statement.setString(6, normalizeObjectId(record.getObjectId()));
            int index = 7;
            if (record.getMinimum() != null) {
                statement.setBigDecimal(index++, record.getAfterValue());
                statement.setBigDecimal(index++, record.getMinimum());
            }
            if (record.getMaximum() != null) {
                statement.setBigDecimal(index++, record.getAfterValue());
                statement.setBigDecimal(index++, record.getMaximum());
            }
            if (statement.executeUpdate() != 1)
                throw new QuantumBoundRejection(record);
        }
    }

    private void upsertValue(Connection connection, String transactionId, String boundaryServiceId,
                             String groupId, String attributeId, String objectId,
                             BigDecimal currentValue) throws SQLException {
        try (PreparedStatement delete = connection.prepareStatement(deleteValue);
             PreparedStatement insert = connection.prepareStatement(insertValue)) {
            delete.setString(1, attributeId);
            delete.setString(2, normalizeObjectId(objectId));
            delete.executeUpdate();

            insert.setString(1, attributeId);
            insert.setString(2, normalizeObjectId(objectId));
            insert.setString(3, groupId);
            insert.setString(4, boundaryServiceId == null ? "" : boundaryServiceId);
            insert.setString(5, transactionId == null ? "" : transactionId);
            insert.setBigDecimal(6, currentValue);
            insert.executeUpdate();
        }
    }

    public String getJournalTable() {
        return journalTable;
    }

    public String getValueTable() {
        return valueTable;
    }

    public DataSource getDataSource() {
        return dataSource;
    }

    private static String normalizeObjectId(String objectId) {
        return objectId == null || objectId.isBlank() ? DEFAULT_OBJECT_ID : objectId.trim();
    }

    private static String normalizeTableName(String tableName, String fallback) {
        String value = tableName == null || tableName.isBlank() ? fallback : tableName.trim();
        String[] parts = value.split("\\.");
        for (String part : parts) {
            if (!part.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                throw new IllegalArgumentException("Invalid quantum table name " + value);
            }
        }
        return value;
    }
}
