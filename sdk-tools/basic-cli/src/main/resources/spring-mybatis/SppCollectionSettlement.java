import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.ToIntFunction;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;

public final class SppCollectionSettlement<T> {
    public record Balances(int source, int destination) { }

    private static final class Movement {
        private Balances before;
        private Balances after;
        private BigDecimal amount = BigDecimal.ZERO;
    }

    private final JdbcTemplate jdbc;
    private final Function<String, T> lockRow;
    private final ToIntFunction<T> source;
    private final ToIntFunction<T> destination;
    private final TreeMap<String, Movement> rows = new TreeMap<>();

    public SppCollectionSettlement(Function<String, T> lockRow,
                                   ToIntFunction<T> source, ToIntFunction<T> destination) {
        this(null, lockRow, source, destination);
    }

    public SppCollectionSettlement(JdbcTemplate jdbc, Function<String, T> lockRow,
                            ToIntFunction<T> source, ToIntFunction<T> destination) {
        this.jdbc = jdbc;
        this.lockRow = lockRow;
        this.source = source;
        this.destination = destination;
    }

    public void include(String key) {
        if (key == null || key.isBlank())
            throw BusinessException.executionFailure("QUANTUM_COLLECTION_IDENTITY_REQUIRED_OR_DUPLICATED");
        rows.computeIfAbsent(key, unused -> new Movement());
    }

    public void lock() {
        rows.forEach((key, movement) -> {
            T row = lockRow.apply(key);
            if (row == null) throw new BusinessException("PERSISTENCE_NOT_FOUND");
            movement.before = new Balances(source.applyAsInt(row), destination.applyAsInt(row));
        });
    }

    public void stage(String key, BigDecimal amount) {
        if (amount == null || amount.signum() < 0) throw new BusinessException("QUANTUM_TRANSFER_INVALID_AMOUNT");
        var movement = rows.get(key);
        movement.amount = movement.amount.add(amount.setScale(0, java.math.RoundingMode.UNNECESSARY));
    }

    public void apply(BiConsumer<String, BigDecimal> move, BigDecimal sourceMinimum, BigDecimal sourceMaximum,
                      BigDecimal destinationMinimum, BigDecimal destinationMaximum, String sourceAttribute,
                      String destinationAttribute) {
        prepare(sourceMinimum, sourceMaximum, destinationMinimum, destinationMaximum);
        for (var movement : rows.values())
            check(movement.after, sourceMinimum, sourceMaximum, destinationMinimum, destinationMaximum,
                    sourceAttribute, destinationAttribute);
        rows.forEach((key, movement) -> move.accept(key, movement.amount));
    }

    private void prepare(BigDecimal sourceMinimum, BigDecimal sourceMaximum,
                         BigDecimal destinationMinimum, BigDecimal destinationMaximum) {
        checkInterval(sourceMinimum, sourceMaximum);
        checkInterval(destinationMinimum, destinationMaximum);
        for (var movement : rows.values()) {
            long amount = movement.amount.longValueExact();
            int debit = Math.toIntExact(Math.subtractExact(movement.before.source(), amount));
            int credit = Math.toIntExact(Math.addExact(movement.before.destination(), amount));
            movement.after = new Balances(debit, credit);
        }
    }

    private static void check(Balances row, BigDecimal sourceMinimum, BigDecimal sourceMaximum,
                              BigDecimal destinationMinimum, BigDecimal destinationMaximum,
                              String sourceAttribute, String destinationAttribute) {
        var sourceValue = BigDecimal.valueOf(row.source());
        if (!SppTxRows.within(sourceValue, sourceMinimum, sourceMaximum))
            throw BusinessException.quantumBound(sourceAttribute, sourceValue, sourceMinimum, sourceMaximum);
        var destinationValue = BigDecimal.valueOf(row.destination());
        if (!SppTxRows.within(destinationValue, destinationMinimum, destinationMaximum))
            throw BusinessException.quantumBound(destinationAttribute, destinationValue,
                    destinationMinimum, destinationMaximum);
    }

    /** Retain guarded SQL for deployments claimed by an extension. */
    public void apply(String sql, BigDecimal sourceMinimum, BigDecimal sourceMaximum,
                      BigDecimal destinationMinimum, BigDecimal destinationMaximum, String sourceAttribute,
                      String destinationAttribute) {
        prepare(sourceMinimum, sourceMaximum, destinationMinimum, destinationMaximum);
        if (rows.isEmpty()) return;
        var parameters = new ArrayList<Object[]>(rows.size());
        rows.forEach((key, movement) -> {
            long amount = movement.amount.longValueExact();
            parameters.add(new Object[] { movement.after.source(), movement.after.destination(), key,
                    bound(sourceMinimum), amount, bound(sourceMinimum),
                    bound(sourceMaximum), amount, bound(sourceMaximum),
                    bound(destinationMinimum), amount, bound(destinationMinimum),
                    bound(destinationMaximum), amount, bound(destinationMaximum) });
        });
        int[] counts = jdbc.batchUpdate(sql, parameters);
        if (counts.length != parameters.size())
            throw BusinessException.executionFailure("QUANTUM_BATCH_COUNT_MISMATCH");
        var movements = rows.values().iterator();
        for (int count : counts) {
            var movement = movements.next();
            if (count == 0) {
                check(movement.after, sourceMinimum, sourceMaximum, destinationMinimum, destinationMaximum,
                        sourceAttribute, destinationAttribute);
                throw BusinessException.executionFailure("QUANTUM_BATCH_GUARD_MISMATCH");
            }
            if (count != 1) throw BusinessException.executionFailure("QUANTUM_BATCH_COUNT_MISMATCH");
        }
    }

    private static SqlParameterValue bound(BigDecimal value) {
        return new SqlParameterValue(java.sql.Types.DECIMAL, value);
    }

    private static void checkInterval(BigDecimal minimum, BigDecimal maximum) {
        if (minimum != null && maximum != null && minimum.compareTo(maximum) > 0)
            throw new BusinessException("QUANTUM_INTERVAL_INVALID");
    }

    public void journal(BiConsumer<String, String> append) {
        rows.forEach((key, movement) -> {
            if (movement.amount.signum() != 0) append.accept(key, movement.amount.toPlainString());
        });
    }

    /** The net amount moved from the source to the destination balance of a row. */
    public BigDecimal amount(String key) {
        return rows.get(key).amount;
    }

    public Balances result(String key) {
        return rows.get(key).after;
    }
}
