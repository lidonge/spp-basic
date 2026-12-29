package com.servpp.service.idempotency;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;

/** Explicit APP order keys, independent of the optional transport replay provider.
 * A pending claim is durable before dispatch. Losing the process leaves it in doubt. */
public final class LocalOrderKeys {
    private LocalOrderKeys() {}
    private record Receipt(String key, String action, long until,
                           java.util.concurrent.atomic.AtomicReference<Reply> failedReply) {
        Receipt(String key, String action, long until) {
            this(key, action, until, new java.util.concurrent.atomic.AtomicReference<>());
        }
    }

    /** Retain the unrendered result of a failed HTTP reply only on its completed order receipt.
     * A different caller, serial, route or input keeps the configured order duplicate behavior. */
    public static final class Reply {
        private static final ScopedValue<Reply> CURRENT = ScopedValue.newInstance();
        private final String caller;
        private final String serial;
        private final String operation;
        private final byte[] input;
        private Receipt completed;
        private boolean replayed;
        private boolean committed;
        private Object participants;
        private Object result;

        public Reply(String caller, String serial, String operation, byte[] input) {
            this.caller = caller;
            this.serial = serial;
            this.operation = operation;
            this.input = input;
        }

        public void dispatch(Object request, java.util.function.Supplier<Object> call) {
            participants = request;
            try (var evidence = com.servpp.service.transaction.ScenarioCommitEvidence.begin()) {
                Object value = ScopedValue.where(CURRENT, this).call(call::get);
                if (!replayed) result = value;
                committed = evidence.hasCommittedStage() || completed != null || replayed;
            }
        }

        private boolean replay(Receipt receipt) {
            Reply original = receipt.failedReply.get();
            if (original == null || !original.caller.equals(caller) || !original.serial.equals(serial)
                    || !original.operation.equals(operation) || !java.util.Arrays.equals(original.input, input)) return false;
            participants = original.participants;
            result = original.result;
            replayed = true;
            return true;
        }

        public void failed(Throwable failure) {
            if (!committed) return;
            if (completed != null && !replayed) completed.failedReply.compareAndSet(null, this);
            com.servpp.service.transaction.TransactionOutcomes.recordUnreversed(failure);
        }

        public boolean replayed() { return replayed; }
        public Object participants() { return participants; }
        public Object result() { return result; }
    }
    private static final Map<DataSource, Ring> RINGS = new WeakHashMap<>();
    private record Index(String key, String action) {}
    private static final class Ring {
        private final Receipt[] entries = new Receipt[1024];
        private final Map<Index, Receipt> index = new ConcurrentHashMap<>();
        private int next;
        synchronized void publish(Receipt value) {
            int slot = next++ & (entries.length - 1);
            Receipt old = entries[slot];
            if (old != null) index.remove(new Index(old.key, old.action), old);
            entries[slot] = value;
            index.put(new Index(value.key, value.action), value);
        }
        Receipt find(String key, String action) { return index.get(new Index(key, action)); }
    }

    private static Ring ring(DataSource source) throws SQLException {
        synchronized (RINGS) {
            Ring ring = RINGS.get(source);
            if (ring != null) return ring;
            try (var c = connection(source); var ddl = c.createStatement()) {
                ddl.executeUpdate("CREATE TABLE IF NOT EXISTS SPP_ORDER_KEYS (KEY_ID VARCHAR(64) NOT NULL, "
                        + "OP_NAME VARCHAR(128) NOT NULL, VALID_UNTIL BIGINT NOT NULL, "
                        + "ORDINAL_NO BIGINT NOT NULL, PRIMARY KEY(KEY_ID, OP_NAME))");
            }
            ring = new Ring();
            RINGS.put(source, ring);
            return ring;
        }
    }

    private static Connection connection(DataSource source) throws SQLException {
        Connection c = source.getConnection();
        if (c.getAutoCommit()) return c;
        c.close();
        throw new SQLException("Order claims need an independent auto-commit connection");
    }

    private static String identity(String group, Object[] parts) {
        var data = new StringBuilder(group).append('|');
        for (Object part : parts) {
            if (part == null || part.toString().isBlank()) return null;
            String value = part.toString();
            data.append(value.length()).append(':').append(value);
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(data.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public static Claim begin(DataSource source, String group, String action, String window,
                              String duplicate, Object... parts) {
        return begin(Clock.systemUTC(), source, group, action, window, duplicate, parts);
    }

    static Claim begin(Clock clock, DataSource source, String group, String action, String window,
                       String duplicate, Object... parts) {
        String key = identity(group, parts);
        if (key == null) return Claim.stop("REQUEST_KEY_REQUIRED");
        long now = clock.millis();
        long until = Math.addExact(now, Duration.parse(window).toMillis());
        if (until <= now) return Claim.stop("REQUEST_EXPIRED");
        try {
            Ring ring = ring(source);
            Receipt hit = ring.find(key, action);
            if (hit != null) {
                if (now >= hit.until) return Claim.stop("REQUEST_EXPIRED");
                if (Reply.CURRENT.isBound() && Reply.CURRENT.get().replay(hit)) return Claim.stop("success");
                return Claim.stop(duplicate);
            }
            // A single pending slot serializes actions on one order, even across JVMs.
            try (var c = connection(source)) {
                try (var insert = c.prepareStatement("INSERT INTO SPP_ORDER_KEYS "
                        + "(KEY_ID, OP_NAME, VALID_UNTIL, ORDINAL_NO) VALUES (?, '-', ?, 0)")) {
                    insert.setString(1, key);
                    insert.setLong(2, until);
                    insert.executeUpdate();
                } catch (SQLException conflict) {
                    if ("23505".equals(conflict.getSQLState())) return Claim.stop("REQUEST_RECOVERY_REQUIRED");
                    throw conflict;
                }
                String previous = null;
                long ordinal = 1;
                try (var query = c.prepareStatement("SELECT OP_NAME, VALID_UNTIL, ORDINAL_NO FROM SPP_ORDER_KEYS "
                        + "WHERE KEY_ID = ? AND OP_NAME <> '-' ORDER BY ORDINAL_NO")) {
                    query.setString(1, key);
                    try (var rows = query.executeQuery()) {
                        while (rows.next()) {
                            String name = rows.getString(1);
                            long deadline = rows.getLong(2);
                            ordinal = rows.getLong(3) + 1;
                            if (action.equals(name)) {
                                ring.publish(new Receipt(key, action, deadline));
                                release(c, key);
                                return Claim.stop(now >= deadline ? "REQUEST_EXPIRED" : duplicate);
                            }
                            if (now < deadline) previous = name;
                        }
                    }
                }
                return new Claim(source, ring, new Receipt(key, action, until), previous, ordinal, null);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("ORDER_KEY_STORE_FAILED", e);
        }
    }

    private static void release(Connection c, String key) throws SQLException {
        try (var delete = c.prepareStatement("DELETE FROM SPP_ORDER_KEYS WHERE KEY_ID = ? AND OP_NAME = '-'")) {
            delete.setString(1, key);
            if (delete.executeUpdate() != 1) throw new SQLException("Lost order claim");
        }
    }

    public static final class Claim {
        private final DataSource source;
        private final Ring ring;
        private final Receipt receipt;
        private final String previous;
        private final long ordinal;
        private final String result;
        private boolean finished;
        private Claim(DataSource source, Ring ring, Receipt receipt, String previous, long ordinal, String result) {
            this.source = source;
            this.ring = ring;
            this.receipt = receipt;
            this.previous = previous;
            this.ordinal = ordinal;
            this.result = result;
        }
        private static Claim stop(String result) { return new Claim(null, null, null, null, 0, result); }
        public String previous() { return previous; }
        public String result() { return result; }

        /** Called only for known outcomes. A thrown infrastructure failure leaves the slot pending. */
        public synchronized void finish(boolean applied) {
            if (finished || receipt == null) throw new IllegalStateException("Inactive order claim");
            finished = true;
            try (var c = connection(source)) {
                if (!applied) {
                    release(c, receipt.key);
                    return;
                }
                try (var update = c.prepareStatement("UPDATE SPP_ORDER_KEYS SET OP_NAME = ?, ORDINAL_NO = ? "
                        + "WHERE KEY_ID = ? AND OP_NAME = '-'")) {
                    update.setString(1, receipt.action);
                    update.setLong(2, ordinal);
                    update.setString(3, receipt.key);
                    if (update.executeUpdate() != 1) throw new SQLException("Lost order claim");
                }
                ring.publish(receipt);
                if (Reply.CURRENT.isBound()) Reply.CURRENT.get().completed = receipt;
            } catch (SQLException e) {
                throw new IllegalStateException("ORDER_KEY_COMPLETION_FAILED", e);
            }
        }
    }
}
