package com.servpp.service.ngr;

import com.servpp.service.transaction.SourceTransactionBoundary;

import java.sql.SQLException;

/**
 * Test support (NGR LocalTx): runs a body in the shape TxEmit emits for a LOCAL source block (compare any generated
 * {@code Simple<Scenario>.java}): {@code LocalBlocks.localPlan(objects, () -> try (LocalTx tx = ...; Quantum q = ...)
 * { calls; assertCommittable(); q.commit(); tx.commit(); } catch { tx.fail; q.fail; })}. Hand-written services stand in
 * for the generated callees, and receive the block's {@link LocalTx} as a generated {@code $body(tx, ..)} does.
 */
public final class EmittedBlock {
    private EmittedBlock() { }

    public interface Opener { LocalTx open() throws SQLException; }

    public interface Body { void run(LocalTx tx) throws SQLException; }

    /** A block whose first callee writes a repository: {@code LocalTx.forService(firstCallee)}. */
    public static void local(Object[] objects, Object firstCallee, String quantumResource, Body body) {
        run(objects, () -> LocalTx.forService(firstCallee), quantumResource, body);
    }

    /** A block of quantum updates only: {@code LocalBlocks.quantumTx()}. */
    public static void quantumOnly(Object[] objects, String quantumResource, Body body) {
        run(objects, LocalBlocks::quantumTx, quantumResource, body);
    }

    public static void run(Object[] objects, Opener opener, String quantumResource, Body body) {
        LocalBlocks.localPlan(objects, () -> {
            try (LocalTx tx = opener.open();
                 LocalBlocks.Quantum q = quantumResource == null ? null : LocalBlocks.quantum(tx, quantumResource)) {
                try {
                    body.run(tx);
                    SourceTransactionBoundary.assertCommittable();
                    if (q != null) q.commit();
                    tx.commit();
                } catch (SQLException | RuntimeException | Error failure) {
                    tx.fail(failure);
                    if (q != null) q.fail(failure);
                    throw failure;
                }
            } catch (SQLException failure) {
                throw new IllegalStateException("Cannot execute repository transaction", failure);
            }
        });
    }
}
