package com.servpp.service.ngr;

/**
 * Marks a service whose body runs on the caller's {@link LocalTx} ({@code $body(tx, ...)}). Such a callee is only
 * valid on the local JDBC backend: the runtime rejects any other PHY backend binding when the service is installed.
 */
public interface LocalTxBody {
    /** {@code $body(tx, ...)} with the arguments in declaration order (a local provider called through its delegate). */
    void $bodyOf(LocalTx tx, Object[] arguments);
}
