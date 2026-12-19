package com.servpp.service.repository;

import com.servpp.service.runtime.WireMappedEnum;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * One repository query of a generated service (NGR S3): the SQL of every execution variant and the shape of its bound
 * values, all emitted by the generator from the S++ query rule and the APP table. The service's emitted binder
 * produces the bound terms; this class only lays them out (membership lists, tuple ranges) and, for a split or limited
 * locked read, orders the candidates. No predicate is built from metadata when the program runs.
 *
 * <p>A bound array holds one entry per term of {@code shape}: {@link #LIST} terms hold a {@link List} of values, every
 * other term holds {@code n} values (one for a scalar, {@code n > 1} for the columns of a tuple range, whose SQL
 * binds each leading column twice).
 */
public final class TableQuery {
    /** Marks a membership list in the emitted SQL: one placeholder, widened to the list size when bound. */
    public static final String LIST_MARK = "/*in*/?";
    /** A term that holds a membership list. */
    public static final int LIST = -1;
    private static final int MAX_IN_VALUES = 1000;

    private final int limit;
    private final boolean locked;
    private final boolean singleTable;
    private final int[] shape;
    private final String[] orderColumns;
    private final boolean[] descending;
    private final String[] sql;
    private volatile Resolved resolved;

    private record Resolved(String snapshotTable, String[] sql) { }

    /** {@code sql} = plain select (with the limit), locked select without limit (or null), locked recheck of one candidate (or null). */
    public TableQuery(int limit, boolean locked, int[] shape, String[] orderColumns, boolean[] descending,
                      String plain, String lockedSql, String recheck) {
        this(limit, locked, shape, orderColumns, descending, plain, lockedSql, recheck, false);
    }

    /** {@code singleTable} marks a query whose result depends only on the selected table. */
    public TableQuery(int limit, boolean locked, int[] shape, String[] orderColumns, boolean[] descending,
                      String plain, String lockedSql, String recheck, boolean singleTable) {
        this.limit = limit;
        this.locked = locked;
        this.singleTable = singleTable;
        this.shape = shape;
        this.orderColumns = orderColumns;
        this.descending = descending;
        this.sql = new String[]{plain, lockedSql, recheck};
    }

    public int limit() { return limit; }
    public boolean locked() { return locked; }
    boolean singleTable() { return singleTable; }

    String[] sql(String snapshotTable) {
        var current = resolved;
        if (current != null && current.snapshotTable.equals(snapshotTable)) return current.sql;
        var all = new String[sql.length];
        for (int i = 0; i < all.length; i++) all[i] = sql[i] == null ? null : sql[i].replace(TableOps.SNAPSHOT_TABLE, snapshotTable);
        resolved = new Resolved(snapshotTable, all);
        return all;
    }

    /** The bound terms as one array per statement: a membership list over {@value #MAX_IN_VALUES} values is split. */
    List<Object[]> batches(Object[] bound) {
        int index = 0;
        for (int term : shape) {
            if (term == LIST && ((List<?>) bound[index]).size() > MAX_IN_VALUES) {
                var values = (List<?>) bound[index];
                var batches = new ArrayList<Object[]>();
                for (int start = 0; start < values.size(); start += MAX_IN_VALUES) {
                    var batch = bound.clone();
                    batch[index] = values.subList(start, Math.min(values.size(), start + MAX_IN_VALUES));
                    batches.add(batch);
                }
                return batches;
            }
            index += term == LIST ? 1 : term;
        }
        return java.util.Collections.singletonList(bound);
    }

    /** The JDBC parameters of one statement, in SQL order. */
    List<Object> parameters(Object[] bound) {
        var values = new ArrayList<Object>();
        int index = 0;
        for (int term : shape) {
            if (term == LIST) {
                for (Object value : (List<?>) bound[index++]) values.add(RowValues.query(value));
                continue;
            }
            for (int i = 0; i < term; i++) {
                Object value = RowValues.query(bound[index++]);
                values.add(value);
                if (i < term - 1) values.add(value);
            }
        }
        return values;
    }

    /** The statement text for the bound terms: every membership mark widened to its list size. */
    String sql(String template, Object[] bound) {
        var out = new StringBuilder(template.length() + 16);
        int from = 0, index = 0;
        for (int term : shape) {
            if (term != LIST) { index += term; continue; }
            int mark = template.indexOf(LIST_MARK, from);
            out.append(template, from, mark).append('?');
            for (int i = 1, n = ((List<?>) bound[index++]).size(); i < n; i++) out.append(", ?");
            from = mark + LIST_MARK.length();
        }
        return out.append(template, from, template.length()).toString();
    }

    /** The values a trace reports for the bound terms. */
    public static List<Object> traceKeys(Object[] bound) {
        var keys = new ArrayList<Object>();
        for (Object term : bound) {
            if (term instanceof List<?> values) keys.addAll(values);
            else keys.add(term);
        }
        return keys;
    }

    /** Orders candidate rows as the SQL does: the range columns, then the key columns. */
    int compareRows(TableOps.Row left, TableOps.Row right) {
        for (int i = 0; i < orderColumns.length; i++) {
            Object a = left.columns().get(orderColumns[i]), b = right.columns().get(orderColumns[i]);
            int comparison = descending[i] ? compare(b, a) : compare(a, b);
            if (comparison != 0) return comparison;
        }
        return 0;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    static int compare(Object left, Object right) {
        if (left == right) return 0;
        if (left == null) return -1;
        if (right == null) return 1;
        left = wireValue(left);
        right = wireValue(right);
        if (left instanceof Number a && right instanceof Number b) {
            return new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString()));
        }
        if (left instanceof Comparable comparable && left.getClass().isInstance(right)) {
            return comparable.compareTo(right);
        }
        return left.toString().compareTo(right.toString());
    }

    private static Object wireValue(Object value) {
        if (value instanceof WireMappedEnum mapped) return mapped.getValue();
        return value instanceof Enum<?> item ? item.name() : value;
    }
}
