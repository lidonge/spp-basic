package com.servpp.service.ngr;

import com.servpp.service.repository.ObjectRepository;
import com.servpp.service.repository.RepositoryParticipantSnapshots;
import com.servpp.service.repository.RepositoryParticipantSnapshots.Row;
import com.servpp.service.repository.WriteImage;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;

/**
 * Automatic technical compensation of a committed local SAGA or AT stage in Community (NGR; Saga = automatic
 * technical compensation keeps the in-process Saga in Basic; an AT stage of a mixed-mode staged block uses the
 * same row images, as Seata AT does with its before/after images and dirty-write check). While such a stage of
 * {@link LocalBlocks#staged} runs, every generated repository write first calls {@link #beforeWrite} (emitted at the
 * write site): the object's stored rows are read under the row lock (the first time the stage touches the object) and
 * read again just before the stage commits. If a later stage fails, {@link #compensate} puts the earlier rows back,
 * newest object first, on a LocalTx of its own per data source, and only while the rows are still exactly as the stage
 * committed them (else SAGA_COMPENSATION_CONFLICT / AT_COMPENSATION_CONFLICT: the outcome is UNKNOWN).
 *
 * <p>Not compensated technically: writes of services APP marks {@code irreversible} (they keep the business
 * {@code fail} path), and writes or calls this stage cannot restore (a repository without row images, a service whose
 * writes are not generated): those make the compensation fail with COMMITTED_STAGE_COMPENSATION_REQUIRED, and the
 * outcome is UNKNOWN. No undo log and no two-phase: the images live in the request only.
 *
 * <p>Stored member collections ({@code JdbcMembers}) record their rows the same way through {@link #beforeMemberWrite}:
 * the member row with its mirror row and the owner's link row, before {@code +=} / {@code -=} or a write-back first
 * changes them in the stage. A member type with quantum facts cannot be restored (as for an owner, its openings are
 * not row state). Compensation also drops the in-memory member views of the stage, as a rollback of the stage would.
 */
public final class SagaStageImages {
    private static final ThreadLocal<SagaStageImages> CURRENT = new ThreadLocal<>();

    private final Map<String, WriteImage> images = new LinkedHashMap<>();
    /** A repository image can have several writers; member and link images use their view invalidation instead. */
    private record Reads(Row row, Set<Object> writers) { }
    private final Map<WriteImage, Reads> reads = new IdentityHashMap<>();
    private Runnable restoreCalculation;
    private final List<String> uncompensable = new ArrayList<>();
    private final Map<Connection, List<WriteImage>> pendingAfter = new IdentityHashMap<>();
    /** Commit-time deletes of removed members, run on their connection just before its after images are read. */
    private final Map<Connection, List<Runnable>> deletesBeforeAfter = new IdentityHashMap<>();
    /** Per member view of the stage: drops its loaded members and baselines once the stage is compensated. */
    private final Map<Object, Runnable> invalidations = new IdentityHashMap<>();
    /** The read baselines (revisions) of the participants when the stage began, put back with its rows. */
    private Map<Object, Object> baselines;
    /** Whether the stage wrote through an irreversible service: those rows stay, and so do the revisions read from them. */
    private boolean irreversibleWrites;
    /** Whether the generated update now writing on this thread is irreversible (its member write-backs are not recorded). */
    private static final ThreadLocal<Boolean> IRREVERSIBLE_WRITER = new ThreadLocal<>();
    /** SAGA or AT: names the conflict ({@code <mode>_COMPENSATION_CONFLICT}). */
    private final String mode;

    SagaStageImages() { this(com.servpp.service.transaction.TransactionMode.SAGA); }

    SagaStageImages(com.servpp.service.transaction.TransactionMode mode) { this.mode = mode.name(); }

    /** Emitted before each generated repository write of an update body; does nothing outside a SAGA / AT stage. */
    public static void beforeWrite(LocalTx tx, Object service, ObjectRepository repository, String objectType, String objectId,
                                   Object value) {
        SagaStageImages stage = CURRENT.get();
        if (stage == null) return;
        // The member write-backs that follow this owner write belong to the same update (JdbcMembers).
        if (service instanceof com.servpp.service.Service generated
                && com.servpp.service.transaction.SourceSagaCompensation.isIrreversible(generated)) IRREVERSIBLE_WRITER.set(Boolean.TRUE);
        else IRREVERSIBLE_WRITER.remove();
        stage.record(tx, service, repository, objectType, objectId, value);
    }

    /**
     * Called by a stored member collection before it first changes the rows of one member in this stage: {@code key}
     * names the rows, {@code image} reads them under the row lock (null: they cannot be restored). The member's own
     * service decides: a {@code +=} of a calculation is recorded, a write-back is skipped when the update writing the
     * owner is irreversible. {@code view} and {@code invalidate}: the member view and how it forgets its members, run
     * when the stage is compensated. Does nothing outside a SAGA / AT stage.
     */
    public static void beforeMemberWrite(LocalTx tx, Object view, String key, String label,
                                         java.util.function.Supplier<WriteImage> image, Runnable invalidate) {
        SagaStageImages stage = CURRENT.get();
        if (stage != null) stage.recordMember(tx, view, key, label, image, invalidate);
    }

    /**
     * A stored member's delete at commit ({@code -=}): in a stage that reads after images on {@code connection}, it runs
     * there just before them, so the after image sees the row gone; otherwise on {@code tx} as before.
     */
    public static void beforeCommitLast(LocalTx tx, Connection connection, Runnable action) {
        SagaStageImages stage = CURRENT.get();
        if (stage == null || !stage.beforeAfterImages(connection, action)) tx.beforeCommitLast(action);
    }

    /** A calculation runs alone between stages. Restore its inputs on either its own failure or a later reversal. */
    public static void beforeCalculation(LocalTx tx, Runnable restore) {
        tx.onRollback(restore);
        SagaStageImages stage = CURRENT.get();
        if (stage != null) stage.restoreCalculation = restore;
    }

    static SagaStageImages current() { return CURRENT.get(); }

    /** Whether a SAGA / AT stage records the writes of this thread (lets a caller skip building its keys outside one). */
    public static boolean recording() { return CURRENT.get() != null; }

    /** Runs {@code body} with {@code images} recording the writes of this thread (null: none). */
    static void run(SagaStageImages images, Runnable body) {
        SagaStageImages previous = CURRENT.get();
        if (images != null) images.baselines = RepositoryParticipantSnapshots.checkpoint();
        set(images);
        try { body.run(); } finally { set(previous); }
    }

    static void set(SagaStageImages images) {
        IRREVERSIBLE_WRITER.remove();
        if (images == null) CURRENT.remove(); else CURRENT.set(images);
    }

    private synchronized void record(LocalTx tx, Object service, ObjectRepository repository, String objectType, String objectId,
                                     Object value) {
        if (service instanceof com.servpp.service.Service generated
                && com.servpp.service.transaction.SourceSagaCompensation.isIrreversible(generated)) {
            irreversibleWrites = true;
            return;
        }
        if (com.servpp.service.runtime.DatabaseInitializationContext.isActive()) return;
        Connection connection = repository == null ? null : repository.transactionConnection().orElse(null);
        String key = System.identityHashCode(connection) + "|" + objectType + ":" + objectId;
        if (!images.containsKey(key)) {
            WriteImage image = connection == null ? null : repository.writeImage(objectType, objectId, value);
            keep(tx, connection, key, objectType + ":" + objectId, image);
            if (image == null) return;
            reads.put(image, new Reads(new Row(repository, objectType, objectId),
                    Collections.newSetFromMap(new IdentityHashMap<>())));
        }
        Reads participants = reads.get(images.get(key));
        if (participants != null && value != null) participants.writers().add(value);
    }

    private synchronized void recordMember(LocalTx tx, Object view, String rows, String label,
                                           java.util.function.Supplier<WriteImage> read, Runnable invalidate) {
        if (Boolean.TRUE.equals(IRREVERSIBLE_WRITER.get())) {
            irreversibleWrites = true;
            return;
        }
        if (com.servpp.service.runtime.DatabaseInitializationContext.isActive()) return;
        invalidations.putIfAbsent(view, invalidate);
        Connection connection = tx.connection();
        String key = System.identityHashCode(connection) + "|" + rows;
        if (images.containsKey(key)) return;
        keep(tx, connection, key, label, connection == null ? null : read.get());
    }

    private void keep(LocalTx tx, Connection connection, String key, String label, WriteImage image) {
        if (image == null) {
            uncompensable.add(label);
            images.put(key, null);
            return;
        }
        images.put(key, image);
        List<WriteImage> pending = pendingAfter.get(connection);
        if (pending == null) {
            List<WriteImage> created = new ArrayList<>();
            pendingAfter.put(connection, created);
            tx.beforeCommitLast(() -> captureAfter(connection));
            pending = created;
        }
        pending.add(image);
    }

    private synchronized boolean beforeAfterImages(Connection connection, Runnable action) {
        if (!pendingAfter.containsKey(connection)) return false;
        deletesBeforeAfter.computeIfAbsent(connection, ignored -> new ArrayList<>()).add(action);
        return true;
    }

    private synchronized void captureAfter(Connection connection) {
        List<Runnable> deletes = deletesBeforeAfter.remove(connection);
        if (deletes != null) for (Runnable delete : deletes) delete.run();
        List<WriteImage> pending = pendingAfter.remove(connection);
        if (pending != null) for (WriteImage image : pending) image.captureAfter(connection);
    }

    /** Whether the stage recorded writes to put back. */
    synchronized boolean isEmpty() { return images.isEmpty(); }

    /** Whether the stage skipped the row images of an irreversible service's writes. */
    synchronized boolean irreversibleWrites() { return irreversibleWrites; }

    /**
     * Put back the stage's rows, newest first. Only after each data source commits can its participants use the
     * revisions from before the stage. An irreversible write has no image and keeps its own baseline.
     */
    synchronized void compensate() {
        if (restoreCalculation != null) restoreCalculation.run();
        // The stage committed, so its rollback restores never ran: member views read again from the rows.
        for (Runnable invalidate : invalidations.values()) invalidate.run();
        if (!uncompensable.isEmpty())
            throw new IllegalStateException("COMMITTED_STAGE_COMPENSATION_REQUIRED: " + String.join(", ", uncompensable));
        Map<DataSource, List<WriteImage>> bySource = new LinkedHashMap<>();
        for (WriteImage image : images.values()) bySource.computeIfAbsent(image.dataSource(), ignored -> new ArrayList<>()).add(image);
        List<DataSource> sources = new ArrayList<>(bySource.keySet());
        Collections.reverse(sources);
        for (DataSource source : sources) {
            List<WriteImage> newestFirst = new ArrayList<>(bySource.get(source));
            Collections.reverse(newestFirst);
            try (LocalTx tx = LocalTx.begin(source)) {
                try {
                    for (WriteImage image : newestFirst) image.restore(tx.connection(), mode);
                    tx.commit();
                    restoreReads(newestFirst);
                } catch (SQLException | RuntimeException | Error failure) {
                    tx.fail(failure);
                    throw failure;
                }
            } catch (SQLException failure) {
                throw new IllegalStateException("SAGA_COMPENSATION_FAILED", failure);
            }
        }
    }

    private void restoreReads(List<WriteImage> restored) {
        Set<Row> compensated = new java.util.HashSet<>();
        Set<Object> written = Collections.newSetFromMap(new IdentityHashMap<>());
        for (WriteImage image : restored) {
            Reads participants = reads.get(image);
            if (participants == null) continue;
            compensated.add(participants.row());
            written.addAll(participants.writers());
        }
        RepositoryParticipantSnapshots.restoreRows(baselines, compensated, written);
    }
}
