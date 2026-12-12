package com.servpp.service.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.Service;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.repository.RepositoryHydratingServiceProxy.HydrationRule;
import com.servpp.service.repository.RepositoryPredicate.Condition;
import com.servpp.service.runtime.AppDdlCatalog;
import com.servpp.service.transaction.DeclaredTransactionContext;
import com.servpp.service.transaction.TransactionMode;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;
import static org.junit.Assert.*;

public class RepositoryPredicateQueryTest {
    public static class Row extends com.servpp.service.ngr.TestModel {
    public String groupCode;
    public int sequence;
    public int priority;
    public String label;
    public Row() { }
    public Row(String groupCode, int sequence, int priority, String label) { this.groupCode = groupCode; this.sequence = sequence; this.priority = priority; this.label = label; }
    public String groupCode() { return groupCode; }
    public int sequence() { return sequence; }
    public int priority() { return priority; }
    public String label() { return label; }
 }
    public static class Cursor extends com.servpp.service.ngr.TestModel {
    public String groupCode;
    public int sequence;
    public Cursor() { }
    public Cursor(String groupCode, int sequence) { this.groupCode = groupCode; this.sequence = sequence; }
    public String groupCode() { return groupCode; }
    public int sequence() { return sequence; }
 }

    public interface Scan extends Service {
        void scan(Cursor cursor, String[] groups, List<Row> rows);
    }

    public static final class Query implements Scan {
        @Override public String getName() { return "scan"; }
        @Override public void scan(Cursor cursor, String[] groups, List<Row> rows) { }
        @Override public Object execute(Object... args) { throw new UnsupportedOperationException(); }
    }

    private final JdbcDataSource source = new JdbcDataSource();

    private JdbcObjectRepository repository() throws SQLException {
        source.setURL("jdbc:h2:mem:predicate_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        var properties = new Properties();
        properties.setProperty("tables", "ENTRIES");
        properties.setProperty("table.ENTRIES.category", "entities");
        properties.setProperty("table.ENTRIES.businessType", "Row");
        properties.setProperty("table.ENTRIES.primaryKeys", "groupCode,sequence");
        properties.setProperty("table.ENTRIES.columns", "groupCode,sequence,priority,label");
        properties.setProperty("table.ENTRIES.column.groupCode.type", "VARCHAR");
        properties.setProperty("table.ENTRIES.column.sequence.type", "INTEGER");
        properties.setProperty("table.ENTRIES.column.priority.type", "INTEGER");
        properties.setProperty("table.ENTRIES.column.label.type", "VARCHAR");
        var catalog = AppDdlCatalog.fromProperties(properties);
        new JdbcAppDdlSchemaManager(source).ensureTables(catalog);
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            statement.executeUpdate("insert into ENTRIES (groupCode, sequence, priority, label) values "
                    + "('B', 9, 2, 'b9'), ('A', 5, 1, 'a5'), ('A', 2, 2, 'a2'),"
                    + "('B', 1, 3, 'b1'), ('', 1, 4, 'blank')");
        }
        var mapper = new ObjectMapper();
        return new JdbcObjectRepository(new JdbcObjectSnapshotStore(source, row -> mapper.valueToTree(row).toString()),
                mapper).useAppDdlCatalog(catalog);
    }

    private static RepositoryPredicate predicate(Condition condition, String path, Object value) {
        return new RepositoryPredicate(condition, List.of(path), List.of(value));
    }

    private static List<String> labels(List<Row> rows) {
        return rows.stream().map(Row::label).toList();
    }

    @Test public void rangesAndTuplesUseAscendingRangeOrderAndLimits() throws Exception {
        var repository = repository();
        assertEquals(List.of("b1", "b9"), labels(repository.findWhere("Row",
                List.of(new RepositoryPredicate(Condition.GT, List.of("groupCode", "sequence"), List.of("A", 5))),
                0, false, Row.class)));
        assertEquals(List.of("a5", "b1"), labels(repository.findWhere("Row",
                List.of(new RepositoryPredicate(Condition.GE, List.of("groupCode", "sequence"), List.of("A", 5))),
                2, false, Row.class)));
        assertEquals(List.of("blank", "a2"), labels(repository.findWhere("Row",
                List.of(new RepositoryPredicate(Condition.LT, List.of("groupCode", "sequence"), List.of("A", 5))),
                0, false, Row.class)));
        assertEquals(List.of("blank", "a2", "a5"), labels(repository.findWhere("Row",
                List.of(new RepositoryPredicate(Condition.LE, List.of("groupCode", "sequence"), List.of("A", 5))),
                0, false, Row.class)));
        assertEquals(List.of("a2", "b9"), labels(repository.findWhere("Row",
                List.of(predicate(Condition.GT, "priority", 1)), 2, false, Row.class)));
        assertEquals(List.of("a2"), labels(repository.findWhere("Row",
                List.of(predicate(Condition.EQ, "groupCode", "A"), predicate(Condition.LE, "sequence", 2)), 1, false, Row.class)));
        assertEquals(List.of("blank", "a2", "a5", "b1", "b9"),
                labels(repository.findWhere("Row", List.of(), 0, false, Row.class)));
    }

    @Test public void descendingRangeKeepsAscendingPrimaryKeyTiesInLockedReads() throws Exception {
        var repository = repository();
        var range = new RepositoryPredicate(Condition.GE, List.of("priority"), List.of(2), true);
        assertEquals(List.of("blank", "b1", "a2"),
                labels(repository.findWhere("Row", List.of(range), 3, false, Row.class)));
        DeclaredTransactionContext.execute(TransactionMode.LOCAL, () -> {
            try {
                JdbcTransactionScope.execute(source, connection -> {
                    assertEquals(List.of("blank", "b1", "a2"),
                            labels(repository.findWhere("Row", List.of(range), 3, true, Row.class)));
                    return null;
                });
            } catch (SQLException failure) { throw new IllegalStateException(failure); }
        });
    }

    @Test public void splitsMembershipAndAppliesTheLimitToTheMergedResult() throws Exception {
        var repository = repository();
        var values = new ArrayList<>(IntStream.range(0, 1000).mapToObj(i -> "unused" + i).toList());
        values.addFirst("B");
        values.add("A");
        values.add("B");
        var membership = new RepositoryPredicate(Condition.IN, List.of("groupCode"), values);
        assertEquals(List.of("a2", "a5", "b1"), labels(repository.findWhere("Row",
                List.of(membership), 3, false, Row.class)));
    }

    @Test public void aLimitedLockedReadLocksOnlyTheReturnedRowUntilCommit() throws Exception {
        var repository = repository();
        var range = predicate(Condition.GE, "groupCode", "A");
        assertThrows(IllegalStateException.class, () -> repository.findWhere("Row", List.of(range), 1, true, Row.class));
        try (var competing = source.getConnection(); var update = competing.createStatement()) {
            update.execute("set lock_timeout 100");
            DeclaredTransactionContext.execute(TransactionMode.LOCAL, () -> {
                try {
                    JdbcTransactionScope.execute(source, connection -> {
                        assertEquals(List.of("a2"), labels(repository.findWhere("Row", List.of(range), 1, true, Row.class)));
                        assertEquals(1, update.executeUpdate("update ENTRIES set label='free' where groupCode='A' and sequence=5"));
                        assertEquals(50200, assertThrows(SQLException.class, () -> update.executeUpdate(
                                "update ENTRIES set label='blocked' where groupCode='A' and sequence=2")).getErrorCode());
                        return null;
                    });
                } catch (SQLException failure) { throw new IllegalStateException(failure); }
            });
            assertEquals(1, update.executeUpdate("update ENTRIES set label='committed' where groupCode='A' and sequence=2"));
        }
    }

    @Test public void blankInputsDoNotQueryAndBlankableKeysCanonicalizeForEqualityRangeAndIn() throws Exception {
        var repository = repository();
        var counted = new AtomicInteger();
        var blankKey = new BlankKey(true, true, true, "");
        var input = new Cursor("   ", 0);
        var rows = new ArrayList<Row>();
        var equality = new HydrationRule.KeyTarget(0, "Cursor", "groupCode", "groupCode");
        scan(repository, counted, equality).scan(input, null, rows);
        scan(repository, counted, equality).scan(null, null, rows);
        assertEquals(0, counted.get());
        assertTrue(rows.isEmpty());

        var blankEquality = new HydrationRule.KeyTarget(0, "Cursor", "groupCode", "groupCode", blankKey);
        scan(repository, counted, blankEquality).scan(input, null, rows);
        assertEquals(List.of("blank"), labels(rows));
        scan(repository, counted, blankEquality.condition("GT", false)).scan(new Cursor(null, 0), null, rows);
        assertEquals(List.of("a2", "a5", "b1", "b9"), labels(rows));

        var in = new HydrationRule.KeyTarget(1, "String", "@value", "groupCode", blankKey).condition("IN", false);
        var query = scan(repository, counted, in);
        query.scan(null, new String[]{null, "", "   ", "B", "B"}, rows);
        assertEquals(List.of("blank", "b1", "b9"), labels(rows));
        query.scan(null, new String[0], rows);
        assertTrue(rows.isEmpty());
        assertEquals(3, counted.get());
        var plainIn = new HydrationRule.KeyTarget(1, "String", "@value", "groupCode").condition("IN", false);
        scan(repository, counted, plainIn).scan(null, new String[]{null, "", "  "}, rows);
        assertEquals(3, counted.get());
    }

    private static Scan scan(ObjectRepository repository, AtomicInteger calls, HydrationRule.KeyTarget key) {
        var rule = new HydrationRule("scan", "Row", List.of(key), "@participant:2:", null).query(0);
        return (Scan) RepositoryHydratingServiceProxy.decorate(new Query(), () -> {
            calls.incrementAndGet();
            return repository;
        }, List.of(rule));
    }
}
