import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

import org.springframework.core.Ordered;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The rows one source transaction has locked or written, so each row is locked at most once per transaction, and the
 * pending quantum updates and transfer journal, written together before it commits.
 *
 * <p>A row read with {@code FOR UPDATE}, updated or inserted stays locked by the transaction until it ends, so no other
 * transaction changes it: the image read under the lock is the current state of the row until this transaction writes
 * it again. The registry keeps that image and what the transaction did to the row since: quantum movements as
 * per-column deltas, ordinary writes as a stale flag. A later read takes the image when what it needs is still valid,
 * reads the row again without a lock otherwise (it is already locked), and locks it only if the transaction has not.
 * The registry lives for one physical transaction: it is suspended with a {@code REQUIRES_NEW} transaction, rolled back
 * with a savepoint, and dropped when the transaction completes.
 */
public final class SppTxRows {
    /** The image must hold the current quantum balances once the deltas are added; ordinary facts may be stale. */
    public static final int QUANTUM = 0;
    /** The image must hold the current revision and ordinary facts; quantum balances may be stale. */
    public static final int ORDINARY = 1;
    /** The image must be the current row. */
    public static final int FULL = 2;

    private static final int JOURNAL_CHUNK = 1000;

    /** One row of the transfer journal. */
    public record JournalRow(String source, String sourceKey, String destination, String destinationKey, String amount) { }

    private static final class Entry {
        private Object image;
        private boolean ordinaryValid;
        private boolean inserted;
        private Map<String, BigDecimal> deltas;
        // A writer means these deltas are still pending. Extension-owned writes are already in the database.
        private ToIntFunction<Map<String, BigDecimal>> update;

        private Entry copy() {
            var copy = new Entry();
            copy.image = image;
            copy.update = update;
            copy.ordinaryValid = ordinaryValid;
            copy.inserted = inserted;
            copy.deltas = deltas == null ? null : new HashMap<>(deltas);
            return copy;
        }
    }

    private record Row(String table, List<Object> key) { }

    /** The state of the registry at a savepoint (see {@link #mark()}). */
    public static final class Mark {
        private final Map<Row, Entry> rows;
        private final int journal;

        private Mark(Map<Row, Entry> rows, int journal) {
            this.rows = rows;
            this.journal = journal;
        }
    }

    private final Map<Row, Entry> rows = new LinkedHashMap<>();
    private final List<JournalRow> journal = new ArrayList<>();
    private Consumer<List<JournalRow>> writer;

    private SppTxRows() {
    }

    /** The registry of the current source transaction, or {@code null} outside one. */
    private static SppTxRows current() {
        if (!TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.isActualTransactionActive()) return null;
        var bound = (SppTxRows) TransactionSynchronizationManager.getResource(SppTxRows.class);
        if (bound != null) return bound;
        var created = new SppTxRows();
        TransactionSynchronizationManager.bindResource(SppTxRows.class, created);
        TransactionSynchronizationManager.registerSynchronization(created.new Synchronization());
        return created;
    }

    /** The identity of a row: its key parts, numbers compared by value. */
    public static List<Object> key(Object... parts) {
        var key = new ArrayList<Object>(parts.length);
        for (Object part : parts) key.add(part instanceof BigDecimal decimal ? decimal.stripTrailingZeros() : part);
        return key;
    }

    /**
     * The image of a row this transaction locks: read with {@code lock} the first time, then reused while it holds what
     * {@code need} asks for, else read again with {@code read} (the row is already locked). Outside a transaction it
     * always runs {@code lock}.
     */
    public static <T> T row(String table, List<Object> key, int need, Supplier<T> lock, Supplier<T> read) {
        var registry = current();
        if (registry == null) return lock.get();
        var row = new Row(table, key);
        var entry = registry.rows.get(row);
        if (entry == null) {
            T image = lock.get();
            if (image != null) registry.loaded(row, image);
            return image;
        }
        boolean valid = entry.image != null && switch (need) {
            case QUANTUM -> true;
            case ORDINARY -> entry.ordinaryValid;
            default -> entry.ordinaryValid && (entry.update != null || entry.deltas == null || entry.deltas.isEmpty());
        };
        @SuppressWarnings("unchecked")
        T image = valid ? (T) entry.image : read.get();
        if (!valid) {
            if (image == null) registry.rows.remove(row);
            else registry.loaded(row, image);
        }
        return image;
    }

    private void loaded(Row row, Object image) {
        // A new SELECT sees ordinary writes, but none of our pending quantum movements.
        var entry = rows.computeIfAbsent(row, unused -> new Entry());
        if (entry.update == null) entry.deltas = null;
        entry.image = image;
        entry.ordinaryValid = true;
    }

    /**
     * Rows a list or unique-lookup select returned: with {@code locked} the transaction now holds each of them and the
     * select read its current image, so later reads by key reuse it instead of locking the row again.
     */
    public static <T> List<T> held(boolean locked, String table, List<T> rows, java.util.function.Function<T, List<Object>> key) {
        var registry = locked ? current() : null;
        if (registry != null) for (T image : rows) registry.loaded(new Row(table, key.apply(image)), image);
        return rows;
    }

    /** A quantum balance of a row read with {@link #row}: the value in its image plus the movements since. */
    public static BigDecimal balance(String table, List<Object> key, String column, BigDecimal imageValue) {
        var registry = current();
        if (registry == null || imageValue == null) return imageValue;
        var entry = registry.rows.get(new Row(table, key));
        BigDecimal delta = entry == null || entry.deltas == null ? null : entry.deltas.get(column);
        return delta == null ? imageValue : imageValue.add(delta);
    }

    /** The unflushed changes to overlay on a fresh database image. */
    public static Map<String, BigDecimal> pending(String table, List<Object> key) {
        var registry = current();
        var entry = registry == null ? null : registry.rows.get(new Row(table, key));
        return entry == null || entry.update == null ? null : entry.deltas;
    }

    // SPP_UPDATE_MERGE_BEGIN
    private boolean flushing;

    /** Run pending SQL before any mapper statement that needs the physical database image. */
    public static void flushBeforeSql() {
        var registry = (SppTxRows) TransactionSynchronizationManager.getResource(SppTxRows.class);
        if (registry != null) registry.flushUpdates();
    }

    private void flushUpdates() {
        if (flushing) return;
        flushing = true;
        try {
            for (var entry : rows.values()) {
                if (entry.update == null) continue;
                if (entry.update.applyAsInt(entry.deltas) != 1)
                    throw BusinessException.executionFailure("PERSISTENCE_NOT_FOUND");
                // A fresh database image includes all of these writes. The transaction still holds the lock.
                entry.image = null;
                entry.ordinaryValid = false;
                entry.deltas = null;
                entry.update = null;
            }
        } finally {
            flushing = false;
        }
    }

    /** Keep the checked ordinary image and its revision available for the next write of the locked row. */
    public static <T> int stageUpdate(String table, List<Object> key, java.util.function.UnaryOperator<T> writeImage,
                                      ToIntFunction<Map<String, BigDecimal>> update) {
        var registry = current();
        if (registry == null) return update.applyAsInt(Map.of());
        var entry = registry.rows.get(new Row(table, key));
        if (entry == null || entry.image == null) return update.applyAsInt(Map.of());
        @SuppressWarnings("unchecked")
        T image = (T) entry.image;
        entry.image = writeImage.apply(image);
        entry.ordinaryValid = true;
        if (entry.deltas == null) entry.deltas = new HashMap<>();
        entry.update = update;
        return 1;
    }

    // SPP_UPDATE_MERGE_END
    /** Check the proposed balance at the transfer, including earlier movements of this transaction. */
    public static boolean within(BigDecimal value, BigDecimal minimum, BigDecimal maximum) {
        return (minimum == null || value.compareTo(minimum) >= 0)
                && (maximum == null || value.compareTo(maximum) <= 0);
    }

    /** Queue an already checked delta. The mapper captures the typed key, never the mutable participant. */
    public static int move(String table, List<Object> key, String column, BigDecimal delta,
                           ToIntFunction<Map<String, BigDecimal>> update) {
        var registry = current();
        if (registry == null) return update.applyAsInt(Map.of(column, delta));
        var entry = registry.rows.get(new Row(table, key));
        // SPP_UPDATE_MERGE_MOVE_BEGIN
        if (entry == null || entry.image == null) throw BusinessException.executionFailure("PERSISTENCE_NOT_FOUND");
        // SPP_UPDATE_MERGE_MOVE_END
        if (entry.update == null) {
            entry.update = update;
            entry.deltas = new HashMap<>();
        }
        entry.deltas.merge(column, delta, BigDecimal::add);
        return 1;
    }

    /** Records a quantum movement that updated {@code count} rows; returns {@code count}. */
    public static int moved(int count, String table, List<Object> key, String column, BigDecimal delta) {
        var registry = current();
        if (registry != null && count == 1) {
            var entry = registry.rows.get(new Row(table, key));
            if (entry != null) {
                if (entry.deltas == null) entry.deltas = new HashMap<>();
                entry.deltas.merge(column, delta, BigDecimal::add);
            }
        }
        return count;
    }

    /** The transaction updated the ordinary facts of a row, which stays locked; its image no longer holds them. */
    public static void written(String table, List<Object> key) {
        var registry = current();
        if (registry == null) return;
        var entry = registry.rows.computeIfAbsent(new Row(table, key), unused -> new Entry());
        entry.ordinaryValid = false;
    }

    /** The transaction inserted a row: it holds the row, which has no image yet. */
    public static void inserted(String table, List<Object> key) {
        inserted(table, key, null);
    }

    /** The inserted image is held under the write lock for the rest of this transaction. */
    public static void inserted(String table, List<Object> key, Object image) {
        var registry = current();
        if (registry == null) return;
        var entry = new Entry();
        entry.image = image;
        entry.ordinaryValid = image != null;
        entry.inserted = image != null;
        registry.rows.put(new Row(table, key), entry);
    }

    /** Reads without a lock can also use the insertion image. Never load a new locked row here. */
    public static <T> T readInserted(String table, List<Object> key, Supplier<T> read) {
        var registry = (SppTxRows) TransactionSynchronizationManager.getResource(SppTxRows.class);
        var entry = registry == null ? null : registry.rows.get(new Row(table, key));
        if (entry == null || !entry.inserted || !entry.ordinaryValid
                || entry.update == null && entry.deltas != null && !entry.deltas.isEmpty()) return read.get();
        @SuppressWarnings("unchecked")
        T image = (T) entry.image;
        return image;
    }

    /** The transaction deleted a row. */
    public static void deleted(String table, List<Object> key) {
        var registry = current();
        if (registry != null) registry.rows.remove(new Row(table, key));
    }

    /**
     * The read baseline of a row this transaction has just written with {@code revision}. With deferral the row is
     * read only when a later write of the same participant checks it (see {@link Deferred}); without, it is read now.
     */
    public static <T> Object writtenBaseline(boolean defer, String revision, List<Object> key, Supplier<T> read,
                                             BiFunction<T, String, T> withRevision,
                                             java.util.function.Function<T, String> revisionOf) {
        if (!defer) return read.get();
        @SuppressWarnings("unchecked")
        var deferred = new Deferred(revision, key, (Supplier<Object>) read,
                (BiFunction<Object, String, Object>) withRevision, (java.util.function.Function<Object, String>) revisionOf);
        return deferred;
    }

    /**
     * The baseline of a participant written in this transaction, read when it is needed. The row stays locked by the
     * transaction, so its image read later is the image after the write unless the transaction wrote the row again;
     * every write sets a new revision, so a different revision shows that, and the baseline then keeps the revision of
     * the write, as an image read right after it would.
     */
    public static final class Deferred {
        private final String revision;
        private final List<Object> key;
        private final Supplier<Object> read;
        private final BiFunction<Object, String, Object> withRevision;
        private final java.util.function.Function<Object, String> revisionOf;

        private Deferred(String revision, List<Object> key, Supplier<Object> read,
                         BiFunction<Object, String, Object> withRevision,
                         java.util.function.Function<Object, String> revisionOf) {
            this.revision = revision;
            this.key = key;
            this.read = read;
            this.withRevision = withRevision;
            this.revisionOf = revisionOf;
        }

        /** The image after the write, or a {@link Gone} marker (with the key as written) when the row was deleted since. */
        public Object resolve() {
            Object image = read.get();
            if (image == null) return new Gone(key);
            return Objects.equals(revisionOf.apply(image), revision) ? image : withRevision.apply(image, revision);
        }
    }

    /** The baseline of a written row that the same transaction has deleted since. */
    public record Gone(List<Object> key) { }

    /**
     * Rejects a check against a written row deleted since, with the outcome of a check against the image read right
     * after the write: the row is missing, unless the participant now names another row.
     */
    public static void rejectGone(Object baseline, Object... key) {
        if (!(baseline instanceof Gone gone)) return;
        if (!gone.key().equals(Arrays.asList(key))) throw BusinessException.executionFailure("PERSISTENCE_READ_REVISION_REQUIRED");
        throw BusinessException.executionFailure("PERSISTENCE_NOT_FOUND");
    }

    /** Adds a transfer to the journal of the transaction, written in one statement (or chunks) before it commits. */
    public static void journal(Consumer<List<JournalRow>> writer, JournalRow row) {
        var registry = current();
        if (registry == null) {
            writer.accept(List.of(row));
            return;
        }
        if (registry.writer == null) registry.writer = writer;
        registry.journal.add(row);
    }

    /** Before a savepoint: the state to return to if it rolls back. */
    public static Mark mark() {
        var registry = TransactionSynchronizationManager.isSynchronizationActive()
                ? (SppTxRows) TransactionSynchronizationManager.getResource(SppTxRows.class) : null;
        if (registry == null) return null;
        var rows = new LinkedHashMap<Row, Entry>();
        registry.rows.forEach((row, entry) -> rows.put(row, entry.copy()));
        return new Mark(rows, registry.journal.size());
    }

    /** After a savepoint rolled back: forget what the transaction did since {@code mark}. */
    public static void reset(Mark mark) {
        var registry = TransactionSynchronizationManager.isSynchronizationActive()
                ? (SppTxRows) TransactionSynchronizationManager.getResource(SppTxRows.class) : null;
        if (registry == null) return;
        registry.rows.clear();
        if (mark == null) {
            registry.journal.clear();
            return;
        }
        registry.rows.putAll(mark.rows);
        registry.journal.subList(mark.journal, registry.journal.size()).clear();
    }

    private void writeJournal() {
        if (journal.isEmpty()) return;
        var pending = new ArrayList<>(journal);
        journal.clear();
        for (int start = 0; start < pending.size(); start += JOURNAL_CHUNK)
            writer.accept(pending.subList(start, Math.min(pending.size(), start + JOURNAL_CHUNK)));
    }

    private final class Synchronization implements TransactionSynchronization, Ordered {
        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }

        @Override
        public void suspend() {
            TransactionSynchronizationManager.unbindResource(SppTxRows.class);
        }

        @Override
        public void resume() {
            TransactionSynchronizationManager.bindResource(SppTxRows.class, SppTxRows.this);
        }

        @Override
        public void beforeCommit(boolean readOnly) {
            // SPP_UPDATE_MERGE_COMMIT_BEGIN
            for (var entry : rows.values()) {
                if (entry.update != null && entry.update.applyAsInt(entry.deltas) != 1)
                    throw BusinessException.executionFailure("QUANTUM_GUARD_MISMATCH");
            }
            // SPP_UPDATE_MERGE_COMMIT_END
            SppTxRows.this.writeJournal();
        }

        @Override
        public void afterCompletion(int status) {
            TransactionSynchronizationManager.unbindResourceIfPossible(SppTxRows.class);
        }
    }

    /** Returns the key parts as a list for diagnostics. */
    @Override
    public String toString() {
        return "SppTxRows" + Arrays.toString(rows.keySet().toArray());
    }
}
