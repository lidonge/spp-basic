package com.servpp.service.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.runtime.AppDdlCatalog;
import com.servpp.service.transaction.DeclaredTransactionContext;
import com.servpp.service.transaction.TransactionMode;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.stream.IntStream;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Runs {@link TableQuery} constants as the generator emits them (the SQL shapes written out by hand here; the generated
 * form is covered by GeneratedAppRepositoryQueryTest): ranges and tuples, limits, descending ties, a split membership,
 * and a limited locked read that rechecks each returned row under its lock.
 */
public class TableQueryTest {
    public static class Row extends com.servpp.service.ngr.TestModel {
        public String groupCode;
        public int sequence;
        public int priority;
        public String label;
        public Row() { }
    }

    private static final String GROUP = "p.groupCode", SEQ = "p.sequence", PRIORITY = "p.priority";
    private static final String KEY_ORDER = "p.groupCode, p.sequence";
    private final JdbcDataSource source = new JdbcDataSource();
    private TestRepository repository;
    private TableOps table;

    private void open() throws SQLException {
        source.setURL("jdbc:h2:mem:tablequery_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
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
        repository = new TestRepository(new JdbcObjectSnapshotStore(source, row -> mapper.valueToTree(row).toString()), mapper);
        repository.useAppDdlCatalog(catalog);
        table = repository.table("Row");
    }

    /** A query as the generator emits it: where conditions, order columns (column, descending), limit, shape. */
    private TableQuery query(int limit, boolean locked, int[] shape, String[] order, boolean[] descending, String conditions, String orderSql) {
        String where = conditions.isEmpty() ? "" : " where " + conditions;
        String plain = table.selectHead() + where + " order by " + orderSql + (limit > 0 ? " fetch first " + limit + " rows only" : "");
        String lockedSql = locked && limit == 0 ? table.selectHead() + where + " order by " + orderSql + " for update" : null;
        String recheck = locked ? table.selectHead() + where + (conditions.isEmpty() ? " where " : " and ") + "p.groupCode = ? and p.sequence = ? order by "
                + orderSql + " for update" : null;
        return new TableQuery(limit, locked, shape, order, descending, plain, lockedSql, recheck);
    }

    private List<String> labels(TableQuery query, Object... bound) {
        return repository.findWhere("Row", query, bound, Row.class).stream().map(row -> row.label).toList();
    }

    private static String tuple(String op) {
        return "(" + GROUP + " " + op + " ? or (" + GROUP + " = ? and " + SEQ + " " + op + " ?))";
    }

    @Test public void tuplesAndRangesKeepRangeOrderAndLimits() throws Exception {
        open();
        var keys = new String[]{"groupCode", "sequence"};
        var asc = new boolean[]{false, false};
        assertEquals(List.of("b1", "b9"), labels(query(0, false, new int[]{2}, keys, asc, tuple(">"), KEY_ORDER), "A", 5));
        assertEquals(List.of("a5", "b1"), labels(query(2, false, new int[]{2}, keys, asc,
                "(" + GROUP + " > ? or (" + GROUP + " = ? and " + SEQ + " >= ?))", KEY_ORDER), "A", 5));
        assertEquals(List.of("blank", "a2"), labels(query(0, false, new int[]{2}, keys, asc, tuple("<"), KEY_ORDER), "A", 5));
        assertEquals(List.of("blank", "a2", "a5"), labels(query(0, false, new int[]{2}, keys, asc,
                "(" + GROUP + " < ? or (" + GROUP + " = ? and " + SEQ + " <= ?))", KEY_ORDER), "A", 5));
        assertEquals(List.of("a2", "b9"), labels(query(2, false, new int[]{1}, new String[]{"priority", "groupCode", "sequence"},
                new boolean[]{false, false, false}, PRIORITY + " > ?", PRIORITY + ", " + KEY_ORDER), 1));
        assertEquals(List.of("a2"), labels(query(1, false, new int[]{1, 1}, new String[]{"sequence", "groupCode"},
                new boolean[]{false, false}, GROUP + " = ? and " + SEQ + " <= ?", SEQ + ", " + GROUP), "A", 2));
        assertEquals(List.of("blank", "a2", "a5", "b1", "b9"), labels(query(0, false, new int[0], new String[]{"groupCode", "sequence"}, new boolean[]{false, false}, "", KEY_ORDER)));
    }

    @Test public void descendingRangeKeepsAscendingPrimaryKeyTiesInLockedReads() throws Exception {
        open();
        var order = new String[]{"priority", "groupCode", "sequence"};
        var descending = new boolean[]{true, false, false};
        var unlocked = query(3, false, new int[]{1}, order, descending, PRIORITY + " >= ?", PRIORITY + " desc, " + KEY_ORDER);
        var range = query(3, true, new int[]{1}, order, descending, PRIORITY + " >= ?", PRIORITY + " desc, " + KEY_ORDER);
        assertEquals(List.of("blank", "b1", "a2"), labels(unlocked, 2));
        DeclaredTransactionContext.execute(TransactionMode.LOCAL, () -> {
            try {
                JdbcTransactionScope.execute(source, connection -> {
                    assertEquals(List.of("blank", "b1", "a2"), labels(range, 2));
                    return null;
                });
            } catch (SQLException failure) { throw new IllegalStateException(failure); }
        });
    }

    @Test public void splitsMembershipAndAppliesTheLimitToTheMergedResult() throws Exception {
        open();
        var values = new ArrayList<Object>(IntStream.range(0, 1000).mapToObj(i -> "unused" + i).toList());
        values.addFirst("B");
        values.add("A");
        values.add("B");
        var membership = query(3, false, new int[]{TableQuery.LIST}, new String[]{"groupCode", "sequence"}, new boolean[]{false, false},
                GROUP + " in (" + TableQuery.LIST_MARK + ")", KEY_ORDER);
        assertEquals(List.of("a2", "a5", "b1"), labels(membership, (Object) values));
        assertEquals(List.of("blank"), labels(membership, (Object) List.of("")));
    }

    @Test public void aLimitedLockedReadLocksOnlyTheReturnedRowUntilCommit() throws Exception {
        open();
        var range = query(1, true, new int[]{1}, new String[]{"groupCode", "sequence"}, new boolean[]{false, false}, GROUP + " >= ?", KEY_ORDER);
        assertThrows(IllegalStateException.class, () -> labels(range, "A"));
        try (var competing = source.getConnection(); var update = competing.createStatement()) {
            update.execute("set lock_timeout 100");
            DeclaredTransactionContext.execute(TransactionMode.LOCAL, () -> {
                try {
                    JdbcTransactionScope.execute(source, connection -> {
                        assertEquals(List.of("a2"), labels(range, "A"));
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
}
