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

public class JdbcQuantumJournalStore implements QuantumJournalStore, QuantumFactLedger {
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
                group_id, attribute_id, object_id, before_value, delta_value, after_value
            ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;
    private static final String SELECT_BY_TRANSACTION_TEMPLATE = """
            select transaction_id, boundary_service_id, status, sequence_no,
                   group_id, attribute_id, object_id, before_value, delta_value, after_value
              from %s
             where transaction_id = ?
             order by sequence_no
            """;
    private static final String SELECT_ALL_TEMPLATE = """
            select transaction_id, boundary_service_id, status, sequence_no,
                   group_id, attribute_id, object_id, before_value, delta_value, after_value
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
        ensureTable();
    }

    @Override
    public boolean supportsInvocationBounds() { return true; }

    /** The most decimals an amount may carry: the storage scale of the value column, none for text storage. */
    public int amountScale() { return textDecimals ? -1 : 12; }

    /**
     * Evaluates the amount transfers of a command against the balances its positions hold, read here under the
     * row lock of the transaction (the positions are locked in sorted order by the entanglement step), with the same
     * evaluator and rules QService applies. {@code fallback} supplies a balance of a position this store has no row
     * for yet (a position the entanglement opens).
     */
    public com.servpp.amount.AmountResolver.Resolution evaluateAmounts(TransactionContext context,
            List<com.servpp.amount.AmountResolver.Transfer> transfers,
            java.util.function.Function<String, BigDecimal> fallback) {
        return com.servpp.amount.AmountResolver.resolve(transfers, key -> {
            int split = key.indexOf('\u0000');
            String attribute = key.substring(0, split), object = key.substring(split + 1);
            Optional<BigDecimal> value = QuantumConservationParticipant.pendingValue(context, attribute, object);
            if (value.isEmpty()) {
                value = findOrOpenForUpdate(attribute, object, fallback.apply(key));
                if (value.isEmpty()) absentPositions(context).add(attribute + '\u0000' + normalizeObjectId(object));
            }
            return value.orElseGet(() -> fallback.apply(key));
        }, QuantumPrefabs.local(), amountScale());
    }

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
    void appendChecked(TransactionContext context, QuantumEntanglementBoundary boundary) {
        try {
            JdbcTransactionScope.execute(dataSource, connection -> {
                insertJournal(connection, context, boundary);
                upsertValues(connection, context, boundary, boundary.getRecords().subList(context.settledQuantumRecords(),
                        boundary.getRecords().size()));
                return null;
            });
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot append quantum journal", e);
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

    /** Reverse committed deltas against current values, preserving all later settlements. */
    public void reverseDeltas(TransactionContext context, QuantumEntanglementBoundary original) {
        executeInTransaction(() -> {
            List<QuantumJournalEntry> prior = findByTransactionId(context.getId());
            if (!prior.isEmpty()) {
                if (prior.size() != original.getRecords().size()) throw new IllegalStateException("QUANTUM_REVERSAL_RETRY_MISMATCH");
                for (int index = 0; index < prior.size(); index++) {
                    var done = prior.get(index); var source = original.getRecords().get(index);
                    if (!done.getBoundaryServiceId().equals(original.getServiceId()) || !done.getAttributeId().equals(source.getAttributeId()) || !done.getObjectId().equals(source.getObjectId())
                            || !done.getGroupId().equals(source.getGroupId()) || done.getDeltaValue().compareTo(source.getDeltaValue().negate()) != 0
                            || done.getStatus() != QuantumEntanglementBoundary.Status.ROLLED_BACK)
                        throw new IllegalStateException("QUANTUM_REVERSAL_RETRY_MISMATCH");
                }
                return;
            }
            var reversal = new QuantumEntanglementBoundary(original.getServiceId(), original.getResourceIds());
            var pending = new java.util.HashMap<String,BigDecimal>();
            for (var source : original.getRecords()) {
                String key = source.getAttributeId() + ":" + source.getObjectId();
                BigDecimal before = pending.containsKey(key) ? pending.get(key)
                        : findCurrentValueForUpdate(source.getAttributeId(),source.getObjectId()).orElseThrow(
                            () -> new IllegalStateException("QUANTUM_REVERSAL_VALUE_MISSING"));
                BigDecimal delta = source.getDeltaValue().negate();
                BigDecimal after = before.add(delta); pending.put(key,after);
                // Forward bounds are not the business constraints of a reversal. Default reversal is unbounded.
                reversal.addRecord(new QuantumConservationRecord(source.getGroupId(),source.getAttributeId(),source.getObjectId(),before,delta,after));
            }
            reversal.validateConservation(); reversal.markRolledBack(); append(context,reversal);
        });
    }

    public Optional<BigDecimal> findCurrentValue(String attributeId) {
        return findCurrentValue(attributeId, DEFAULT_OBJECT_ID);
    }

    public Optional<BigDecimal> findCurrentValue(String attributeId, String objectId) {
        var pending = DefaultTransactionManager.getInstance().pendingLocalQuantumValue(this, attributeId, normalizeObjectId(objectId));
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

    private final java.util.concurrent.ConcurrentHashMap<Integer, String> lockManySql = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Reads and locks the existing positions among {@code positions} (pairs of attribute id and object id) with one
     * statement per attribute instead of one per position; absent positions are simply missing from the result, and
     * the caller opens them as {@link #findOrOpenForUpdate} does. Rows are locked in object id order.
     *
     * @return current value by {@code attributeId + '\u0000' + normalized object id}
     */
    public java.util.Map<String, BigDecimal> lockCurrentValues(List<String[]> positions) {
        java.util.Map<String, List<String>> byAttribute = new java.util.LinkedHashMap<>();
        for (String[] position : positions)
            byAttribute.computeIfAbsent(position[0], key -> new ArrayList<>()).add(normalizeObjectId(position[1]));
        try {
            Optional<Connection> current = JdbcTransactionScope.currentConnection(dataSource);
            if (current.isPresent()) return lockMany(current.get(), byAttribute);
            return JdbcTransactionScope.execute(dataSource, connection -> lockMany(connection, byAttribute));
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot lock quantum attribute values", e);
        }
    }

    private java.util.Map<String, BigDecimal> lockMany(Connection connection, java.util.Map<String, List<String>> byAttribute)
            throws SQLException {
        java.util.Map<String, BigDecimal> found = new java.util.HashMap<>();
        for (var entry : byAttribute.entrySet()) {
            List<String> ids = entry.getValue().stream().distinct().sorted().toList();
            String sql = lockManySql.computeIfAbsent(ids.size(), count -> "select object_id, current_value from " + valueTable
                    + " where attribute_id = ? and object_id in (" + String.join(", ", java.util.Collections.nCopies(count, "?"))
                    + ") order by object_id for update");
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, entry.getKey());
                for (int i = 0; i < ids.size(); i++) statement.setString(i + 2, ids.get(i));
                try (ResultSet resultSet = statement.executeQuery()) {
                    while (resultSet.next())
                        found.put(entry.getKey() + '\u0000' + resultSet.getString(1), resultSet.getBigDecimal(2));
                }
            }
        }
        return found;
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
                    resultSet.getBigDecimal("after_value"));
            entries.add(new QuantumJournalEntry(
                    resultSet.getString("transaction_id"),
                    resultSet.getString("boundary_service_id"),
                    QuantumEntanglementBoundary.Status.valueOf(resultSet.getString("status")),
                    resultSet.getInt("sequence_no"),
                    record));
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

    /** Missing-only technical provisioning; never overwrite previously traded values. */
    public void initializeValueIfAbsent(String attributeId, String objectId, BigDecimal currentValue) {
        if (!com.servpp.service.runtime.DatabaseInitializationContext.isActive())
            throw new IllegalStateException("DATABASE_INITIALIZATION_CONTEXT_REQUIRED");
        provisionMissingValue(attributeId, objectId, currentValue);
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

    private void ensureTable() {
        try (Connection connection = dataSource.getConnection();
            Statement statement = connection.createStatement()) {
            statement.execute(createTable);
            statement.execute(createValueTable);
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
        insertJournal(connection, context, boundary);
        List<QuantumConservationRecord> records = boundary.getRecords();
        upsertValues(connection, context, boundary, records.subList(context.settledQuantumRecords(), records.size()));
    }

    private void insertJournal(Connection connection, TransactionContext context,
                               QuantumEntanglementBoundary boundary) throws SQLException {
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
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private void upsertValues(Connection connection, TransactionContext context, QuantumEntanglementBoundary boundary,
                              List<QuantumConservationRecord> records) throws SQLException {
        for (QuantumConservationRecord record : records) {
            // Decimal storage: one conditional write carries the before-value check and the bounds, so a position
            // costs one statement; the diagnostic read runs only when the write matched no row.
            // A position this transaction already read as absent skips the conditional write, which could only match
            // no row; the checked path below decides it exactly as it would after a write that matched none.
            if (!textDecimals && !absentPositions(context).contains(record.getAttributeId() + '\u0000'
                    + normalizeObjectId(record.getObjectId())) && settleExisting(connection, context, boundary, record)) continue;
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
        BigDecimal stored = record.getAfterValue().setScale(12, java.math.RoundingMode.UNNECESSARY);
        if (stored.precision() > 38) throw new IllegalStateException("QUANTUM_DECIMAL_STORAGE_CAPACITY_EXCEEDED");
        String sql = conditionalUpdate[(record.getMinimum() != null ? 1 : 0) + (record.getMaximum() != null ? 2 : 0)];
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, record.getGroupId());
            statement.setString(2, boundaryServiceId);
            statement.setString(3, transactionId);
            statement.setBigDecimal(4, record.getAfterValue());
            statement.setString(5, record.getAttributeId());
            statement.setString(6, normalizeObjectId(record.getObjectId()));
            statement.setBigDecimal(7, record.getBeforeValue());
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

    // ---------------------------------------------------------------------------------------------------------------
    // Direct scenario path (APP scenarioPath: direct). The generated code locks, settles and journals the positions of
    // a fixed-amount transfer on the connection of its own JDBC transaction, with the same values and rejections as the
    // generic settlement: the position lock (opening an absent position), the settle write within the bounds, and the
    // journal batch at commit.
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * Locks the positions {@code attributeIds} of one object in one statement, in the given order (rows are locked in
     * the order of the sort), and returns their values; an absent position is then opened at its {@code initial} value
     * and reported null.
     */
    public BigDecimal[] lockOrOpen(Connection connection, String[] attributeIds, String objectId, BigDecimal[] initial)
            throws SQLException {
        var sql = new StringBuilder("select attribute_id, current_value from ").append(valueTable)
                .append(" where object_id = ? and attribute_id in (");
        for (int i = 0; i < attributeIds.length; i++) sql.append(i == 0 ? "?" : ", ?");
        sql.append(") order by case attribute_id");
        for (int i = 0; i < attributeIds.length; i++) sql.append(" when ? then ").append(i);
        sql.append(" end for update");
        BigDecimal[] values = new BigDecimal[attributeIds.length];
        boolean[] found = new boolean[attributeIds.length];
        try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            int index = 1;
            statement.setString(index++, normalizeObjectId(objectId));
            for (String attribute : attributeIds) statement.setString(index++, attribute);
            for (String attribute : attributeIds) statement.setString(index++, attribute);
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    String attribute = resultSet.getString(1);
                    for (int i = 0; i < attributeIds.length; i++)
                        if (attributeIds[i].equals(attribute)) { values[i] = resultSet.getBigDecimal(2); found[i] = true; }
                }
            }
        }
        for (int i = 0; i < attributeIds.length; i++)
            if (!found[i]) values[i] = openAndLock(connection, attributeIds[i], objectId, initial[i]).orElse(null);
        return values;
    }


    /** The committed value of a position read on {@code connection} without a lock (hydration of a quantum fact). */
    public Optional<BigDecimal> readValue(Connection connection, String attributeId, String objectId) throws SQLException {
        return findCurrentValue(connection, attributeId, objectId, false);
    }

    /**
     * Writes the after-value of a position this transaction has locked at {@code record}'s before-value. The bound
     * predicates are part of the write; a write that matches no row raises {@link QuantumBoundRejection}.
     */
    public void settleLocked(Connection connection, String transactionId, String boundaryServiceId,
                             QuantumConservationRecord record) throws SQLException {
        if (!textDecimals) {
            if (settleExisting(connection, transactionId, boundaryServiceId, record)) return;
            boolean exists = verifyBeforeValue(connection, record);
            settleValue(connection, transactionId, boundaryServiceId, record, exists);
            return;
        }
        settleValue(connection, transactionId, boundaryServiceId, record, true);
    }

    /**
     * Writes the after-values of positions this transaction has locked, in one round trip. The bounds are checked on
     * the locked values first, in record order, exactly as the bound predicates of {@link #settleLocked} would reject
     * them (the first record out of bounds raises {@link QuantumBoundRejection}); text decimals only, others settle
     * one by one.
     */
    public void settleLocked(Connection connection, String transactionId, String boundaryServiceId,
                             List<QuantumConservationRecord> records) throws SQLException {
        if (!textDecimals || records.size() < 2) {
            for (var record : records) settleLocked(connection, transactionId, boundaryServiceId, record);
            return;
        }
        for (var record : records) {
            BigDecimal after = record.getAfterValue();
            if (record.getMinimum() != null && after.compareTo(record.getMinimum()) < 0
                    || record.getMaximum() != null && after.compareTo(record.getMaximum()) > 0)
                throw new QuantumBoundRejection(record);
        }
        try (PreparedStatement statement = connection.prepareStatement("update " + valueTable
                + " set group_id = ?, boundary_service_id = ?, transaction_id = ?, current_value = ? where attribute_id = ? and object_id = ?")) {
            for (var record : records) {
                statement.setString(1, record.getGroupId());
                statement.setString(2, boundaryServiceId);
                statement.setString(3, transactionId);
                statement.setBigDecimal(4, record.getAfterValue());
                statement.setString(5, record.getAttributeId());
                statement.setString(6, normalizeObjectId(record.getObjectId()));
                statement.addBatch();
            }
            int[] counts = statement.executeBatch();
            for (int i = 0; i < counts.length; i++) if (counts[i] != 1) throw new QuantumBoundRejection(records.get(i));
        }
    }

    /** Appends the journal entries of a transaction in one batch, numbered in record order. */
    public void journal(Connection connection, String transactionId, String boundaryServiceId, String status,
                        List<QuantumConservationRecord> records) throws SQLException {
        if (records.isEmpty()) return;
        try (PreparedStatement statement = connection.prepareStatement(insert)) {
            for (int i = 0; i < records.size(); i++) {
                QuantumConservationRecord record = records.get(i);
                statement.setString(1, transactionId);
                statement.setString(2, boundaryServiceId);
                statement.setString(3, status);
                statement.setInt(4, i);
                statement.setString(5, record.getGroupId());
                statement.setString(6, record.getAttributeId());
                statement.setString(7, normalizeObjectId(record.getObjectId()));
                statement.setBigDecimal(8, record.getBeforeValue());
                statement.setBigDecimal(9, record.getDeltaValue());
                statement.setBigDecimal(10, record.getAfterValue());
                statement.addBatch();
            }
            statement.executeBatch();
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

    static String normalizeObjectId(String objectId) {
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
