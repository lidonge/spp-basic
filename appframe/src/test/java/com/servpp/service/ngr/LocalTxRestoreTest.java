package com.servpp.service.ngr;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.servpp.service.jdbc.JdbcTransactionScope;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;

/** LocalTx step 2: argument restores in place, joined boundaries hand restores to the owner, marks rewind inner ones. */
public class LocalTxRestoreTest {
    public static class Line extends TestModel { public Integer quantity; }
    public static class Order extends TestModel { public String state; public Line line; public List<Line> lines = new ArrayList<>(); }

    private static JdbcDataSource dataSource() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:localtx_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    private static Order order() {
        Order order = new Order();
        order.state = "NEW"; order.line = new Line(); order.line.quantity = 1;
        Line extra = new Line(); extra.quantity = 2; order.lines.add(extra);
        return order;
    }

    @Test
    public void restoreKeepsNestedIdentity() {
        Order order = order();
        Line nested = order.line, member = order.lines.get(0);
        Runnable restore = ArgumentRestore.capture(order);
        order.state = "PAID"; order.line.quantity = 9; order.lines.get(0).quantity = 8;
        restore.run();
        assertEquals("NEW", order.state);
        assertSame(nested, order.line);
        assertEquals(Integer.valueOf(1), nested.quantity);
        assertSame(member, order.lines.get(0));
        assertEquals(Integer.valueOf(2), member.quantity);
    }

    @Test
    public void joinedBoundaryHandsRestoresToOwner() throws Exception {
        JdbcDataSource ds = dataSource();
        Order order = order();
        try (LocalTx owner = LocalTx.begin(ds)) {
            assertSame(owner, JdbcTransactionScope.currentOwner(ds));
            try (LocalTx joined = LocalTx.begin(ds)) {
                joined.onRollback(ArgumentRestore.capture(order));
                order.state = "PAID";
                joined.commit();
            }
            assertEquals("PAID", order.state);
        }
        assertEquals("NEW", order.state);
    }

    @Test
    public void markRewindsOnlyLaterRestores() throws Exception {
        JdbcDataSource ds = dataSource();
        Order outer = order(), inner = order();
        try (LocalTx owner = LocalTx.begin(ds)) {
            owner.onRollback(ArgumentRestore.capture(outer));
            outer.state = "OUTER";
            LocalTx.Mark mark = LocalTx.mark();
            owner.onRollback(ArgumentRestore.capture(inner));
            inner.state = "INNER";
            mark.rewind(new IllegalStateException("inner block failed"));
            assertEquals("NEW", inner.state);
            assertEquals("OUTER", outer.state);
            owner.commit();
        }
        assertEquals("OUTER", outer.state);
    }

    @Test
    public void detachedBoundaryRestoresWithoutConnection() throws Exception {
        Order order = order();
        try (LocalTx tx = LocalTx.detached()) {
            assertTrue(tx.connection() == null);
            tx.onRollback(ArgumentRestore.capture(order));
            order.state = "PAID";
        }
        assertEquals("NEW", order.state);
    }
}
