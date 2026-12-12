package example.technical;

import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.transaction.BusinessTransactionRejection;
import com.servpp.service.transaction.DeclaredTransactionContext;
import com.servpp.service.transaction.TransactionMode;
import example.generated.ledger.model.TransferWalletRequest;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * PROTOTYPE of what the generator emits for scenario ledger.transferWallet (LOCAL, one quantum move
 * moveWallet(origin, destination, transfer) with origin.amount >= 0 and destination.amount <= 10).
 * One method, one connection, constant statements, per-call state in locals: no proxies, no interceptor chain,
 * no reflection, no participant objects, no generic transaction manager.
 *
 * TODO (features the generator must still emit for this service, not covered by the prototype):
 *  - technical interceptors (callCounter BEFORE/AFTER/FAILURE) as direct calls around the body;
 *  - TCC / XA / AT / physical backend variants of the transaction boundary;
 *  - idempotency key and duplicate guard (system idempotency is enabled for this scenario), partial-update guard;
 *  - saga log / SagaExecutionContext, TransactionContext (getLastTransactionContext), trace sites (ExecutionTrace);
 *  - writing the booked values back into origin.amount / destination.amount on the request and restoring them on failure;
 *  - a missing value row (open at the held value) and the same-position-twice combinations beyond A->A;
 *  - role materialisation / hydration of origin and destination from the repository;
 *  - REST / entry binding (this class is called directly instead of through executeGeneratedService).
 */
public final class StraightLineTransferWallet {
    private static final String LOCK_WALLETS =
            "select p.wallet from LOCAL_WALLETS p where p.wallet in (?, ?) order by p.wallet for update";
    private static final String LOCK_VALUES =
            "select object_id, current_value from transfer_values where attribute_id = ? and object_id in (?, ?) order by object_id for update";
    private static final String INSERT_JOURNAL = "insert into transfer_journal (\n    transaction_id, boundary_service_id, status, sequence_no,\n"
            + "    group_id, attribute_id, object_id, before_value, delta_value, after_value\n) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    private static final String SETTLE_MIN = "update transfer_values set group_id = ?, boundary_service_id = ?, transaction_id = ?, current_value = ?"
            + " where attribute_id = ? and object_id = ? and current_value = ? and ? >= ?";
    private static final String SETTLE_MAX = "update transfer_values set group_id = ?, boundary_service_id = ?, transaction_id = ?, current_value = ?"
            + " where attribute_id = ? and object_id = ? and current_value = ? and ? <= ?";
    private static final String ATTRIBUTE = "LocalWallet.amount", GROUP = "moveWallet", BOUNDARY = "ledgerResource";
    private static final BigDecimal MIN_ORIGIN = BigDecimal.ZERO, MAX_DESTINATION = new BigDecimal("10");

    private final DataSource dataSource;

    public StraightLineTransferWallet(DataSource dataSource) { this.dataSource = dataSource; }

    public Object execute(TransferWalletRequest request) {
        BusinessChecks.restoreCheckResult(null);
        BusinessChecks.restoreScenarioResult(null);
        try {
            DeclaredTransactionContext.execute(TransactionMode.LOCAL, () -> {
                try { JdbcTransactionScope.execute(dataSource, connection -> { move(connection, request); return null; }); }
                catch (SQLException failure) { throw new IllegalStateException(failure); }
            });
        } catch (BusinessTransactionRejection rejected) {
            if (rejected.getSuppressed().length != 0) throw rejected;
            BusinessChecks.recordRejection(rejected.getMessage());
        }
        return null;
    }

    private static void move(Connection connection, TransferWalletRequest request) throws SQLException {
        String origin = request.getOrigin().getWallet(), destination = request.getDestination().getWallet();
        BigDecimal amount = request.getTransfer().getAmount();
        // positions exist (rows locked in key order)
        boolean hasOrigin = false, hasDestination = false;
        try (PreparedStatement statement = connection.prepareStatement(LOCK_WALLETS)) {
            statement.setString(1, origin); statement.setString(2, destination);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    String id = rows.getString(1);
                    hasOrigin |= id.equals(origin); hasDestination |= id.equals(destination);
                }
            }
        }
        if (!hasOrigin) throw new IllegalStateException("QUANTUM_PLAY_POSITION_NOT_FOUND: OriginWallet.amount");
        if (!hasDestination) throw new IllegalStateException("QUANTUM_PLAY_POSITION_NOT_FOUND: DestinationWallet.amount");
        // current values (rows locked)
        BigDecimal before = null, after = null;
        try (PreparedStatement statement = connection.prepareStatement(LOCK_VALUES)) {
            statement.setString(1, ATTRIBUTE); statement.setString(2, origin); statement.setString(3, destination);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    String id = rows.getString(1);
                    if (id.equals(origin)) before = rows.getBigDecimal(2);
                    if (id.equals(destination)) after = rows.getBigDecimal(2);
                }
            }
        }
        if (before == null || after == null) throw new IllegalStateException("TODO: quantum position without a value row");
        if (amount == null || amount.signum() < 0) throw new BusinessTransactionRejection("QUANTUM_TRANSFER_INVALID_AMOUNT");
        if (origin.equals(destination))
            throw new IllegalStateException("QUANTUM_SELF_TRANSFER: both endpoints resolve to the same quantum position");
        BigDecimal originAfter = before.subtract(amount), destinationAfter = after.add(amount);
        if (originAfter.compareTo(MIN_ORIGIN) < 0 || destinationAfter.compareTo(MAX_DESTINATION) > 0)
            throw new BusinessTransactionRejection("QUANTUM_BOUND_REJECTED");
        String transaction = UUID.randomUUID().toString();
        try (PreparedStatement statement = connection.prepareStatement(INSERT_JOURNAL)) {
            journal(statement, transaction, 0, origin, before, amount.negate(), originAfter);
            journal(statement, transaction, 1, destination, after, amount, destinationAfter);
            statement.executeBatch();
        }
        settle(connection, SETTLE_MIN, transaction, origin, before, originAfter, MIN_ORIGIN);
        settle(connection, SETTLE_MAX, transaction, destination, after, destinationAfter, MAX_DESTINATION);
        request.getOrigin().setAmount(originAfter);
        request.getDestination().setAmount(destinationAfter);
    }

    private static void journal(PreparedStatement statement, String transaction, int sequence, String object,
                                BigDecimal before, BigDecimal delta, BigDecimal after) throws SQLException {
        statement.setString(1, transaction); statement.setString(2, BOUNDARY); statement.setString(3, "COMMITTED");
        statement.setInt(4, sequence); statement.setString(5, GROUP); statement.setString(6, ATTRIBUTE);
        statement.setString(7, object); statement.setBigDecimal(8, before); statement.setBigDecimal(9, delta);
        statement.setBigDecimal(10, after);
        statement.addBatch();
    }

    private static void settle(Connection connection, String sql, String transaction, String object,
                               BigDecimal before, BigDecimal after, BigDecimal bound) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, GROUP); statement.setString(2, BOUNDARY); statement.setString(3, transaction);
            statement.setBigDecimal(4, after); statement.setString(5, ATTRIBUTE); statement.setString(6, object);
            statement.setBigDecimal(7, before); statement.setBigDecimal(8, after); statement.setBigDecimal(9, bound);
            if (statement.executeUpdate() != 1) throw new IllegalStateException("QUANTUM_CONCURRENT_CHANGE");
        }
    }
}
