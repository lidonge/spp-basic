package com.servpp.service.transaction.dtm;

import java.util.Optional;

/**
 * Durable branch barrier and compensation evidence of the DTM adapter, keyed by (gid, branch, op).
 * It gives DTM's sub-transaction barrier semantics (idempotent replay, empty compensation, suspension of a
 * late action) and lets another process compensate a stage that committed before a crash.
 */
public interface DtmBranchStore {
    String STARTED = "STARTED";
    String DONE = "DONE";
    String FAILED = "FAILED";
    String EMPTY_ROLLBACK = "EMPTY_ROLLBACK";
    String UNKNOWN = "UNKNOWN";

    /** Inserts the row when absent and returns null; otherwise returns the state already stored. */
    String begin(String gid, String branch, String op, String state);

    void set(String gid, String branch, String op, String state);

    Optional<String> state(String gid, String branch, String op);

    /** True when any branch of the global transaction has a row with the given state. */
    boolean any(String gid, String state);

    void putEvidence(String gid, String branch, String evidence);

    Optional<String> evidence(String gid, String branch);
}
