package com.servpp.service.transaction;

import com.servpp.service.jdbc.JdbcTransactionScope;
import java.math.BigDecimal;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/** Transfers to new rows wait for the repository to assign the durable key and create the ledger position. */
public final class CreatedQuantumPositions {
    private static final String ATTRIBUTE = CreatedQuantumPositions.class.getName();
    private final Map<Object, Map<String, Consumer<String>>> openings = new IdentityHashMap<>();

    private CreatedQuantumPositions() { }

    public static void add(TransactionContext context, Object owner, String attributeId, Consumer<String> record) {
        var pending = context.getOrCreateAttribute(ATTRIBUTE, CreatedQuantumPositions::new);
        pending.openings.computeIfAbsent(owner, ignored -> new LinkedHashMap<>()).put(attributeId, record);
    }

    static boolean hasPending(TransactionContext context) {
        CreatedQuantumPositions pending = context.getAttribute(ATTRIBUTE);
        return pending != null && !pending.openings.isEmpty();
    }

    static void requireInserted(TransactionContext context) {
        if (hasPending(context)) throw new IllegalStateException("QUANTUM_CREATED_ROW_NOT_INSERTED");
    }

    /** Initialize a funded attribute at zero and bind its staged transfer to the inserted row's key. */
    public static boolean initialize(QuantumFactLedger ledger, String attributeId, String id, Object owner) {
        TransactionContext context = DefaultTransactionManager.getInstance().activeContext();
        CreatedQuantumPositions pending = context == null ? null : context.getAttribute(ATTRIBUTE);
        var row = pending == null ? null : pending.openings.get(owner);
        var record = row == null ? null : row.get(attributeId);
        if (record == null) return false;
        if (DeclaredTransactionContext.currentMode() != TransactionMode.LOCAL
                || !(context.getQuantumJournalStore() instanceof JdbcQuantumJournalStore journal)
                || !(ledger instanceof JdbcQuantumJournalStore repositoryJournal)
                || journal.getDataSource() != repositoryJournal.getDataSource()
                || !journal.getValueTable().equals(repositoryJournal.getValueTable())
                || JdbcTransactionScope.currentConnection(journal.getDataSource()).isEmpty()) {
            throw new IllegalStateException("QUANTUM_TRANSFER_CREATED_REQUIRES_LOCAL_JDBC");
        }
        journal.insertInitialValue(attributeId, id, BigDecimal.ZERO);
        record.accept(id);
        row.remove(attributeId);
        if (row.isEmpty()) pending.openings.remove(owner);
        return true;
    }
}
