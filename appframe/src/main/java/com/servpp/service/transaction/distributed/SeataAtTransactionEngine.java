package com.servpp.service.transaction.distributed;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Set;

/**
 * SKELETON. A thin AT adapter over Seata's TM API, reached by reflection like the existing
 * {@code ReflectiveSeataGlobalTransactionBridge}, so Basic never links Seata. It only opens, commits and
 * rolls back a global transaction and exposes the xid. Resource enlistment (a Seata-wrapped DataSource and
 * the xid on a remote domain call) is the job of the paid Seata adapter and is NOT implemented here, and no real
 * transaction coordinator has been exercised. Tested with a stand-in class only.
 */
public final class SeataAtTransactionEngine implements TransactionEngineProvider {
    public static final String DEFAULT_CONTEXT_CLASS = "io.seata.tm.api.GlobalTransactionContext";
    private final String contextClass;

    public SeataAtTransactionEngine() { this(DEFAULT_CONTEXT_CLASS); }
    public SeataAtTransactionEngine(String contextClass) { this.contextClass = contextClass; }

    @Override public String name() { return "seata"; }
    @Override public Set<Capability> capabilities() { return Set.of(Capability.AT); }

    @Override public GlobalTransaction beginAt(String businessKey, long timeoutMillis) {
        Object transaction;
        try {
            transaction = Class.forName(contextClass).getMethod("getCurrentOrCreate").invoke(null);
            Method begin = transaction.getClass().getMethod("begin", int.class, String.class);
            begin.invoke(transaction, (int) timeoutMillis, businessKey);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("SEATA_AT_BEGIN_FAILED: " + contextClass, unwrap(failure));
        }
        return new GlobalTransaction() {
            public String xid() { return String.valueOf(call(transaction, "getXid")); }
            public void commit() {
                try { call(transaction, "commit"); }
                catch (IllegalStateException failure) { throw new CommitOutcomeUnknownException("SEATA_AT_COMMIT_UNKNOWN", failure); }
            }
            public void rollback() { call(transaction, "rollback"); }
        };
    }

    private static Object call(Object target, String method) {
        try { return target.getClass().getMethod(method).invoke(target); }
        catch (ReflectiveOperationException failure) { throw new IllegalStateException("SEATA_AT_CALL_FAILED: " + method, unwrap(failure)); }
    }

    private static Throwable unwrap(Throwable failure) {
        return failure instanceof InvocationTargetException invocation && invocation.getCause() != null ? invocation.getCause() : failure;
    }

}
