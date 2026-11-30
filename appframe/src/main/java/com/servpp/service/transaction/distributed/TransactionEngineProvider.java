package com.servpp.service.transaction.distributed;

import java.util.Set;

/**
 * A pluggable global-transaction engine (direction document: TransactionEngineProvider). This is the smallest
 * slice that a cross-domain scenario transaction needs: begin an AT global transaction for the ordinary writes of several
 * domains. SAGA, TCC and recovery kinds are reserved for the engine work on the saga branch.
 */
public interface TransactionEngineProvider {
    enum Capability { AT, SAGA, TCC, XA }

    /** The name a technical-service binding or PHY backend refers to, for example {@code seata}. */
    String name();

    Set<Capability> capabilities();

    /** Begin an AT global transaction for the ordinary writes of one scenario transaction. */
    GlobalTransaction beginAt(String businessKey, long timeoutMillis);

    /** One global transaction. {@code commit} throws {@link CommitOutcomeUnknownException} when the engine cannot tell. */
    interface GlobalTransaction {
        /** The global transaction id a remote provider call carries (the transaction carrier). */
        String xid();
        void commit();
        void rollback();
    }

    /** The engine lost the answer: rows may or may not be committed, so the quantum must not be reversed blindly. */
    final class CommitOutcomeUnknownException extends RuntimeException {
        public CommitOutcomeUnknownException(String message, Throwable cause) { super(message, cause); }
    }
}
