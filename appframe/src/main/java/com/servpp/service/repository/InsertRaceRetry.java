package com.servpp.service.repository;

/** Tracks the row that a confirmed insert race requires a serial step to read again. */
public final class InsertRaceRetry implements AutoCloseable {
    private static final ThreadLocal<InsertRaceRetry> CURRENT = new ThreadLocal<>();
    private final InsertRaceRetry previous;
    private final Conflict conflict;
    private Read read;

    private InsertRaceRetry(Conflict conflict) {
        this.conflict = conflict;
        previous = CURRENT.get();
        CURRENT.set(this);
    }

    static final class Conflict extends IllegalStateException {
        private final ObjectRepository repository;
        private final String type;
        private final String key;

        Conflict(ObjectRepository repository, String type, String key) {
            super("PERSISTENCE_VERSION_CONFLICT");
            this.repository = repository;
            this.type = type;
            this.key = key;
        }
    }

    /** Use only for the next attempt after the owning transaction confirmed rollback. */
    public static InsertRaceRetry replay(RuntimeException failure) {
        return failure instanceof Conflict race ? new InsertRaceRetry(race) : null;
    }

    public static boolean active() {
        return CURRENT.get() != null;
    }

    public static Read beginRead() {
        var retry = CURRENT.get();
        return retry == null ? null : retry.new Read();
    }

    static void loaded(ObjectRepository repository, ObjectSnapshot row) {
        for (var retry = CURRENT.get(); retry != null; retry = retry.previous) {
            var conflict = retry.conflict;
            if (conflict.repository == repository && conflict.type.equals(row.objectType())
                    && conflict.key.equals(row.objectId())) {
                for (var read = retry.read; read != null; read = read.previousRead) read.matched = true;
            }
        }
    }

    @Override public void close() {
        if (previous == null) CURRENT.remove();
        else CURRENT.set(previous);
    }

    public final class Read implements AutoCloseable {
        private final Read previousRead = read;
        private boolean matched;

        private Read() { read = this; }

        public boolean matched() { return matched; }

        @Override public void close() { read = previousRead; }
    }
}
