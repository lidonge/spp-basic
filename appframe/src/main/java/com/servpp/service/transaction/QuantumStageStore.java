package com.servpp.service.transaction;

/** A remote quantum store whose receipt can compensate an entire group, including membership changes. */
public interface QuantumStageStore extends QuantumAccessAdapter, AutoCloseable {
    /** One application-side Saga scope. The command is posted by commit, before entering the AT stage. */
    interface Receipt {
        void witness(java.sql.Connection connection) throws java.sql.SQLException;
        void done();
        /** Returns true if a posted command was reversed. */
        boolean reverse();
    }

    ScopedValue<Receipt> CURRENT = ScopedValue.newInstance();
    Receipt beginStage();

    /** Resolve interrupted mixed transactions before accepting new work on the store. */
    void recover(JdbcQuantumJournalStore journal);
    @Override void close();
}
