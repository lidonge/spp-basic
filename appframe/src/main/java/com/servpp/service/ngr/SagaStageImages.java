package com.servpp.service.ngr;

import com.servpp.service.repository.ObjectRepository;
import com.servpp.service.repository.WriteImage;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;

/**
 * Automatic technical compensation of a committed local SAGA or AT stage in Community (NGR, A-453; Saga = automatic
 * technical compensation, A-205 keeps the in-process Saga in Basic; an AT stage of a mixed-mode staged block uses the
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
 */
public final class SagaStageImages {
    private static final ThreadLocal<SagaStageImages> CURRENT = new ThreadLocal<>();

    private final Map<String, WriteImage> images = new LinkedHashMap<>();
    private Runnable restoreCalculation;
    private final List<String> uncompensable = new ArrayList<>();
    private final Map<Connection, List<WriteImage>> pendingAfter = new IdentityHashMap<>();
    /** SAGA or AT: names the conflict ({@code <mode>_COMPENSATION_CONFLICT}). */
    private final String mode;

    SagaStageImages() { this(com.servpp.service.transaction.TransactionMode.SAGA); }

    SagaStageImages(com.servpp.service.transaction.TransactionMode mode) { this.mode = mode.name(); }

    /** Emitted before each generated repository write of an update body; does nothing outside a SAGA / AT stage. */
    public static void beforeWrite(LocalTx tx, Object service, ObjectRepository repository, String objectType, String objectId,
                                   Object value) {
        SagaStageImages stage = CURRENT.get();
        if (stage != null) stage.record(tx, service, repository, objectType, objectId, value);
    }

    /** A calculation runs alone between stages. Restore its inputs on either its own failure or a later reversal. */
    public static void beforeCalculation(LocalTx tx, Runnable restore) {
        tx.onRollback(restore);
        SagaStageImages stage = CURRENT.get();
        if (stage != null) stage.restoreCalculation = restore;
    }

    static SagaStageImages current() { return CURRENT.get(); }

    /** Runs {@code body} with {@code images} recording the writes of this thread (null: none). */
    static void run(SagaStageImages images, Runnable body) {
        SagaStageImages previous = CURRENT.get();
        set(images);
        try { body.run(); } finally { set(previous); }
    }

    static void set(SagaStageImages images) { if (images == null) CURRENT.remove(); else CURRENT.set(images); }

    private synchronized void record(LocalTx tx, Object service, ObjectRepository repository, String objectType, String objectId,
                                     Object value) {
        if (service instanceof com.servpp.service.Service generated
                && com.servpp.service.transaction.SourceSagaCompensation.isIrreversible(generated)) return;
        if (com.servpp.service.runtime.DatabaseInitializationContext.isActive()) return;
        Connection connection = repository == null ? null : repository.transactionConnection().orElse(null);
        String key = System.identityHashCode(connection) + "|" + objectType + ":" + objectId;
        if (images.containsKey(key)) return;
        WriteImage image = connection == null ? null : repository.writeImage(objectType, objectId, value);
        if (image == null) {
            uncompensable.add(objectType + ":" + objectId);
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

    private synchronized void captureAfter(Connection connection) {
        List<WriteImage> pending = pendingAfter.remove(connection);
        if (pending != null) for (WriteImage image : pending) image.captureAfter(connection);
    }

    /** Whether the stage recorded writes to put back. */
    synchronized boolean isEmpty() { return images.isEmpty(); }

    /**
     * Puts back the rows the committed stage wrote: newest object first, one LocalTx per data source (newest data source
     * first). Fails with COMMITTED_STAGE_COMPENSATION_REQUIRED when a write had no image, with
     * {@code <mode>_COMPENSATION_CONFLICT} when a row changed after the stage committed; a failure rolls that LocalTx back.
     */
    synchronized void compensate() {
        if (restoreCalculation != null) restoreCalculation.run();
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
                } catch (SQLException | RuntimeException | Error failure) {
                    tx.fail(failure);
                    throw failure;
                }
            } catch (SQLException failure) {
                throw new IllegalStateException("SAGA_COMPENSATION_FAILED", failure);
            }
        }
    }
}
