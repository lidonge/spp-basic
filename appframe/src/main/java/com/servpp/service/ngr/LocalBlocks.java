package com.servpp.service.ngr;

import com.servpp.service.Service;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.transaction.QuantumBoundaries;
import com.servpp.service.transaction.QuantumInvocationBounds;
import com.servpp.service.transaction.SourceTransactionBoundary;
import com.servpp.service.transaction.TransactionContext;
import com.servpp.service.transaction.TransactionMode;
import com.servpp.service.transaction.TransactionOutcomes;
import com.servpp.service.transaction.TransactionPropagation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/**
 * The request frames of an emitted LocalTx block (NGR LocalTx): {@link #localPlan} (outcome observation, current
 * objects, plan depth, declared mode and rollback-only, undo of request data if the block fails) and the quantum frame
 * {@link #quantum} of a block that moves quantum. Generated code opens them around its
 * {@code try (LocalTx tx = ...)}; they decide nothing from metadata.
 */
public final class LocalBlocks {
    /** A call the update scheduler may batch with its neighbours (flags of {@link Quantum#call}). */
    public static final int PREPARED = 1;
    /** An update of quantum positions. */
    public static final int QUANTUM_UPDATE = 2;
    /** An atomic update without quantum positions: pending local quantum settles before it runs. */
    public static final int ORDINARY_UPDATE = 4;

    private static final ThreadLocal<Integer> PLAN_DEPTH = new ThreadLocal<>();
    private static final ThreadLocal<TransactionContext> LAST_CONTEXT = new ThreadLocal<>();
    private static final ThreadLocal<Quantum> FRAME = new ThreadLocal<>();

    private LocalBlocks() { }

    // ------------------------------------------------------------------------------------------- thread state

    /** Runs {@code action} as a source transaction plan of this thread (nesting counted). */
    public static void enterPlan(Runnable action) {
        Integer depth = PLAN_DEPTH.get();
        PLAN_DEPTH.set(depth == null ? 1 : depth + 1);
        try { action.run(); }
        finally { if (depth == null) PLAN_DEPTH.remove(); else PLAN_DEPTH.set(depth); }
    }

    /** Whether a source transaction plan is running on this thread. */
    public static boolean planActive() { Integer depth = PLAN_DEPTH.get(); return depth != null && depth > 0; }

    /** Carries the plan depth, last context and open quantum frame of this thread to a worker. */
    public static Runnable bindThreadState(Runnable action) {
        Integer depth = PLAN_DEPTH.get();
        TransactionContext last = LAST_CONTEXT.get();
        Quantum frame = FRAME.get();
        SagaStageImages stage = SagaStageImages.current();
        return () -> {
            Integer previousDepth = PLAN_DEPTH.get();
            TransactionContext previousLast = LAST_CONTEXT.get();
            Quantum previousFrame = FRAME.get();
            SagaStageImages previousStage = SagaStageImages.current();
            set(PLAN_DEPTH, depth); set(LAST_CONTEXT, last); set(FRAME, frame); SagaStageImages.set(stage);
            try { action.run(); }
            finally {
                set(PLAN_DEPTH, previousDepth); set(LAST_CONTEXT, previousLast); set(FRAME, previousFrame);
                SagaStageImages.set(previousStage);
            }
        };
    }

    /** As {@link #bindThreadState}, also carrying the startup-preparation state. */
    public static Runnable bindPlan(Runnable action) {
        boolean initialization = com.servpp.service.runtime.DatabaseInitializationContext.isActive();
        return bindThreadState(() -> {
            if (initialization) com.servpp.service.runtime.DatabaseInitializationContext.execute(action); else action.run();
        });
    }

    private static <T> void set(ThreadLocal<T> local, T value) { if (value == null) local.remove(); else local.set(value); }

    /** The context of the last block opened on this thread (quantum results, settled balances, saga trace). */
    public static TransactionContext lastContext() { return LAST_CONTEXT.get(); }

    public static void setLastContext(TransactionContext context) { set(LAST_CONTEXT, context); }

    public static void clearLastContext() { LAST_CONTEXT.remove(); }

    /** The holder itself, shared with the transaction package's blocks. */
    public static ThreadLocal<TransactionContext> lastContextHolder() { return LAST_CONTEXT; }

    /** The context of the open quantum frame of this thread, or null. */
    public static TransactionContext activeQuantumContext() { Quantum frame = FRAME.get(); return frame == null ? null : frame.context; }

    /** Runs independently committed work: it joins neither the open quantum frame nor the open block. */
    public static void independently(Runnable action) {
        Quantum frame = FRAME.get();
        FRAME.remove();
        try { com.servpp.service.transaction.ScenarioTx.independently(action); }
        finally { set(FRAME, frame); }
    }

    /** Undo for a rollback of the enclosing block: the open quantum frame's, else the open ScenarioTx block's. */
    public static void onRollback(Consumer<Throwable> action) {
        Quantum frame = FRAME.get();
        if (frame != null) frame.root().undo.add(action);
        else com.servpp.service.transaction.ScenarioTx.onRollback(action);
    }

    /**
     * The failure of a block whose transaction mode needs the S++ Enterprise transaction coordinator (TCC through
     * Seata/DTM). The Community generator refuses such blocks; code generated without that check throws this instead of
     * running the block as a local transaction.
     */
    public static IllegalStateException enterpriseOnly(TransactionMode mode) {
        return new IllegalStateException("TRANSACTION_MODE_REQUIRES_ENTERPRISE: " + mode
                + " transactions need the S++ Enterprise transaction coordinator (Seata/DTM); the Community build does not run them");
    }

    // ------------------------------------------------------------------------------------------- managed updates

    /**
     * The body of an update with APP after-schedules or quantum constraints, called by a LocalTx block (inside its
     * call-site bounds): the body runs as the schedules' managed trigger, then the constraints are validated. A
     * hosted-push update bound to QService validated them there.
     */
    public static void managed(Service service, Object[] arguments, Runnable body) {
        com.servpp.service.runtime.ScheduledServices.managedCall(service, body);
        if (service instanceof com.servpp.service.transaction.QuantumConstraintProvider constraints
                && !com.servpp.service.runtime.GeneratedServiceEntry.hasHostedPushBinding(service))
            constraints.validateQuantumConstraints(roleAttached(service, arguments));
    }

    /** The APP after-schedules of an update a LocalTx block called (after its bounds); QService runs a bound group's. */
    public static void schedules(Service service, Object[] arguments) {
        if (service instanceof com.servpp.service.runtime.ScheduledServices schedules
                && !com.servpp.service.runtime.GeneratedServiceEntry.hasHostedPushBinding(service))
            schedules.runScheduledServices(roleAttached(service, arguments));
    }

    private static Object[] roleAttached(Service service, Object[] arguments) {
        if (com.servpp.service.runtime.GeneratedServiceEntry.originalService(service) instanceof RoleAttaching roles)
            for (Object argument : arguments) roles.sppAttachRoles(argument);
        return arguments;
    }

    // ------------------------------------------------------------------------------------------- blocks

    /**
     * A plain LOCAL source block: the emitted body opens its own {@code try (LocalTx tx = ...)} and calls the updates'
     * {@code $body(tx, ...)}; this keeps only the request frames the callees still read and the undo of the request
     * data if the block fails inside an enclosing transaction.
     */
    public static void localPlan(Object[] objects, Runnable body) { localPlan(TransactionMode.LOCAL, objects, body); }

    /**
     * A source block of another mode run on a LocalTx (AT, XA, QUANTUM: Community runs them as local JDBC
     * transactions, one connection per data source, see {@link LocalTx#alongside}); same frames, declared {@code mode}.
     */
    public static void localPlan(TransactionMode mode, Object[] objects, Runnable body) {
        localPlan(TransactionPropagation.REQUIRED, mode, objects, body);
    }

    /**
     * A source block of {@code propagation} run on a LocalTx. REQUIRES_NEW: the boundary suspends the caller's JDBC
     * connections and quantum frame, so the block opens its own LocalTx and commits on its own (an enclosing failure
     * does not undo it). NESTED: the block runs inside a savepoint of the caller's connection; its failure undoes only
     * its own restores and rows. Neither joins an open block of the same mode.
     */
    public static void localPlan(TransactionPropagation propagation, TransactionMode mode, Object[] objects, Runnable body) {
        TransactionOutcomes.observe(() -> com.servpp.service.repository.CurrentObjectContext.withObjects(objects, () -> {
            enterPlan(() -> SourceTransactionBoundary.execute(propagation, mode,
                    () -> openLocal(mode, propagation == TransactionPropagation.REQUIRED, body)));
            return null;
        }));
    }

    /**
     * A declared block of an app without a transactions policy run on a LocalTx: as {@link #localPlan} without the
     * source-plan depth (frames in the order the old unplanned block opened them).
     */
    public static void localBlock(TransactionMode mode, Object[] objects, Runnable body) {
        localBlock(TransactionPropagation.REQUIRED, mode, objects, body);
    }

    /** As {@link #localBlock(TransactionMode, Object[], Runnable)} for {@code propagation} (see {@link #localPlan}). */
    public static void localBlock(TransactionPropagation propagation, TransactionMode mode, Object[] objects, Runnable body) {
        TransactionOutcomes.observe(() -> SourceTransactionBoundary.execute(propagation, mode,
                () -> com.servpp.service.repository.CurrentObjectContext.withObjects(objects, () -> {
                    openLocal(mode, propagation == TransactionPropagation.REQUIRED, body);
                    return null;
                })));
    }

    /**
     * As {@link #single(Service, List, boolean, Runnable)} with the call's {@code arguments}: an update with quantum
     * constraints runs its body as the schedules' managed trigger, validates them under the bounds, then runs its
     * schedules inside the transaction (as a generated block does); other updates run their schedules from the body.
     */
    public static void single(Service service, Object[] arguments, List<QuantumInvocationBounds.Bound> bounds,
                              boolean quantumUpdate, Runnable body) {
        if (!(service instanceof com.servpp.service.transaction.QuantumConstraintProvider)) {
            single(service, arguments, bounds, quantumUpdate, body, null);
            return;
        }
        single(service, arguments, bounds, quantumUpdate, () -> managed(service, arguments, body), () -> schedules(service, arguments));
    }

    /**
     * One update called by a hand-written caller (a spptest of one atomic update, a scheduled service) inside the
     * declared transaction it opened: it joins the open quantum frame of that mode, else runs as a transaction of its
     * own on a LocalTx (the update's repository data source, or the quantum journal's) with a quantum frame when it may
     * move quantum or carries bounds. {@code body} calls the update's interface method, which joins the LocalTx. The
     * facts are read from the callee because no generator planned the call. Inside an open declared transaction the
     * call takes that transaction's mode (an update of another mode or a scheduled calculate joins it, as the old engine's
     * block did); outside one, the callee's. A callee without a LocalTx body (a calculate, an update writing no
     * repository) has its {@code arguments} restored if the transaction fails; a LocalTx body restores its own.
     */
    public static void single(Service service, List<QuantumInvocationBounds.Bound> bounds, boolean quantumUpdate, Runnable body) {
        single(service, null, bounds, quantumUpdate, body, null);
    }

    private static void single(Service service, Object[] arguments, List<QuantumInvocationBounds.Bound> bounds, boolean quantumUpdate,
                               Runnable body, Runnable after) {
        var transactional = service instanceof com.servpp.service.transaction.TransactionalService t ? t : null;
        TransactionMode declared = com.servpp.service.transaction.DeclaredTransactionContext.currentMode();
        TransactionMode mode = declared != null ? declared : transactional != null ? transactional.getTransactionMode() : TransactionMode.AT;
        String resource = transactional != null ? transactional.getTransactionResourceId() : null;
        boolean ids = service instanceof com.servpp.service.runtime.QuantumServiceMetadataProvider metadata
                && !metadata.getQuantumAttributeIds().isEmpty();
        boolean update = service instanceof com.servpp.service.runtime.GeneratedServiceKindProvider kind
                && kind.getGeneratedServiceKind() == com.servpp.service.runtime.GeneratedServiceKind.ATOMIC_UPDATE;
        int flags = quantumUpdate ? QUANTUM_UPDATE : ids || !update ? 0 : ORDINARY_UPDATE;
        Runnable restore = arguments == null || arguments.length == 0
                || com.servpp.service.runtime.GeneratedServiceEntry.originalService(service) instanceof LocalTxBody
                ? null : ArgumentRestore.capture(arguments);
        Quantum open = FRAME.get();
        if (open != null && open.mode == mode) {
            if (resource != null) QuantumBoundaries.enlist(open.context, resource, mode);
            if (restore != null) open.root().undo.add(cause -> restore.run());
            open.call(service, flags, bounds, body);
            if (after != null) after.run();
            return;
        }
        boolean quantum = quantumUpdate || com.servpp.service.transaction.ScenarioTx.mayTransferQuantum(service)
                || QuantumInvocationBounds.hasLimits(bounds == null ? QuantumInvocationBounds.current() : bounds);
        boolean writes = com.servpp.service.repository.RepositoryWriteRuleProvider.transactionResource(service) != null;
        // Joining an open ScenarioTx block without a frame: its pending local quantum settles before an ordinary update.
        var parent = com.servpp.service.transaction.ScenarioTx.current();
        if (!quantum && (flags & ORDINARY_UPDATE) != 0 && parent != null && parent.mode() == mode) parent.settleLocalQuantum();
        openLocal(mode, true, () -> {
            try (LocalTx tx = writes ? LocalTx.forService(service) : quantumTx();
                 Quantum q = quantum ? quantum(tx, mode, resource == null ? new String[0] : new String[]{resource}) : null) {
                try {
                    if (restore != null) tx.onRollback(restore);
                    if (q != null) q.call(service, flags, bounds, body);
                    else QuantumInvocationBounds.execute(bounds == null ? QuantumInvocationBounds.current() : bounds, body);
                    if (after != null) after.run();
                    SourceTransactionBoundary.assertCommittable();
                    if (q != null) q.commit();
                    tx.commit();
                } catch (java.sql.SQLException | RuntimeException | Error failure) {
                    com.servpp.service.transaction.TransactionFailureHandling.recordOrigin(failure, service.getName(), resource, "EXECUTION");
                    tx.fail(failure);
                    if (q != null) q.fail(failure);
                    throw failure;
                }
            } catch (java.sql.SQLException sql) {
                throw new IllegalStateException("Cannot execute repository transaction", sql);
            }
        });
    }

    /**
     * One prepared ordinary update of a LocalTx block batched by {@link #parallel}: the callee and its arguments (the
     * scheduler keeps updates of the same objects or stored rows apart), the business numbering to assign on the
     * caller's thread first, and the emitted call of its {@code $body(tx, ...)}.
     */
    public record Update(Service service, Object[] arguments, Runnable prepare, Runnable body) { }

    /**
     * Consecutive prepared ordinary updates of a LocalTx block whose APP asks {@code ordinaryUpdates: PARALLEL}: the
     * update scheduler runs disjoint ones concurrently and joins all of them before the block goes on (no fixed order;
     * the block's LocalTx and frames are carried to each worker). With pending or settled local quantum in the block's
     * quantum frame {@code q} they run one by one, in order. A failure of any update fails the block after all joined.
     */
    public static void parallel(Quantum q, Update... updates) {
        if (q != null && !q.batchable()) {
            for (Update update : updates) {
                if (update.prepare() != null) update.prepare().run();
                update.body().run();
            }
            return;
        }
        var work = new ArrayList<com.servpp.service.transaction.UpdateSchedulingProvider.Work>(updates.length);
        for (Update update : updates)
            work.add(new com.servpp.service.transaction.UpdateSchedulingProvider.Work(update.arguments(),
                    update.prepare() == null ? () -> { } : update.prepare(), () -> bindWorker(update.body()), writtenRows(update)));
        com.servpp.service.transaction.UpdateScheduling.executePrepared(work);
    }

    /** Stored rows the update writes, so a delete and a re-insert of the same row are never run concurrently. */
    private static java.util.Set<String> writtenRows(Update update) {
        if (update.service() instanceof com.servpp.service.repository.RepositoryWriteRuleProvider writer)
            return writer.repositoryFootprint(update.arguments());
        return java.util.Set.of();
    }

    /**
     * Carries the request state of the caller's thread to a worker of {@link #parallel}: declared mode, invocation
     * header, quantum stores, startup preparation, plan depth / quantum frame, JDBC connections and owners, transaction
     * boundary, current objects, participant identity, example fault hooks and scheduled-service state.
     */
    public static Runnable bindWorker(Runnable action) {
        var declared = com.servpp.service.transaction.DeclaredTransactionContext.currentMode();
        var header = com.servpp.service.runtime.InvocationContext.current();
        var stores = QuantumStores.current();
        boolean initialization = com.servpp.service.runtime.DatabaseInitializationContext.isActive();
        Runnable inherited = bindThreadState(() -> {
            Runnable run = () -> com.servpp.service.transaction.DeclaredTransactionContext.execute(declared, () ->
                    com.servpp.service.runtime.InvocationContext.with(header, () -> { action.run(); return null; }));
            QuantumStores.with(stores, () -> {
                if (initialization) com.servpp.service.runtime.DatabaseInitializationContext.execute(run); else run.run();
            });
        });
        return JdbcTransactionScope.bindWorker(SourceTransactionBoundary.bind(
                com.servpp.service.repository.CurrentObjectContext.bind(
                com.servpp.service.runtime.ParticipantIdentity.bind(
                com.servpp.service.runtime.ExampleServiceFaults.bind(com.servpp.service.runtime.ExampleJdbcFaults.bind(
                com.servpp.service.runtime.ScheduledServices.bindWorker(inherited)))))));
    }

    /**
     * One stage of a generated staged block ({@link #staged}): its mode, the updates whose committed effects a later
     * failure would have to compensate, and the emitted {@code try (LocalTx tx = ...)} body of the stage.
     */
    public record Stage(TransactionMode mode, Service[] updates, Runnable body) { }

    private record Committed(Stage stage, String quantumPayload, TransactionContext context, SagaStageImages images) { }

    /**
     * A source block whose calls use several local modes (e.g. AT and QUANTUM), staged by the generator: the quantum
     * stage first, each stage a LocalTx block that commits on its own. If a later stage fails, the committed stages are
     * reversed newest first: a quantum stage by reverse transfers of its committed boundary (rollback = reverse
     * transfers); a committed SAGA stage by automatic technical compensation ({@link SagaStageImages}: the rows its
     * generated writes found are put back on a LocalTx of its own; irreversible calls are left to the business fail
     * path), and the failure is then a clean rollback; a committed local stage of another mode (mixed-mode blocks) is
     * not compensated and makes the outcome UNKNOWN with COMMITTED_STAGE_COMPENSATION_REQUIRED, as before. A
     * compensation that fails makes the outcome UNKNOWN with the reason suppressed on the failure. Frames as the old
     * staged engine.
     */
    public static void staged(TransactionPropagation propagation, Object[] objects, Stage... stages) {
        TransactionOutcomes.observe(() -> com.servpp.service.repository.CurrentObjectContext.withObjects(objects, () -> {
            enterPlan(() -> {
                if (propagation == TransactionPropagation.NESTED)
                    throw new IllegalStateException("TRANSACTION_PLAN_NESTED_UNSUPPORTED");
                SourceTransactionBoundary.execute(propagation, TransactionMode.SAGA, () -> runStages(stages));
            });
            return null;
        }));
    }

    private static void runStages(Stage[] stages) {
        List<Committed> completed = new ArrayList<>();
        try {
            for (Stage stage : stages) {
                String[] evidence = {null};
                TransactionContext[] context = {null};
                SagaStageImages images = stage.mode() == TransactionMode.SAGA ? new SagaStageImages() : null;
                SourceTransactionBoundary.executeStage(stage.mode(), () -> {
                    SagaStageImages.run(images, () -> openLocal(stage.mode(), true, stage.body()));
                    if (stage.mode() == TransactionMode.QUANTUM) {
                        context[0] = LAST_CONTEXT.get();
                        evidence[0] = QuantumBoundaries.committedPayload().orElse(null);
                    }
                });
                completed.add(new Committed(stage, evidence[0], context[0], images));
                com.servpp.service.transaction.SagaLogManager.appendCurrentTrace("sourceTransactionPlan", "STAGE_COMMITTED", stage.mode().name(), evidence[0]);
            }
        } catch (RuntimeException | Error failure) {
            // Startup seeds are technical preparation; an unknown outcome is not reversed blindly.
            if (com.servpp.service.runtime.DatabaseInitializationContext.isActive()) throw failure;
            if (TransactionOutcomes.outcome(failure) == TransactionOutcomes.Outcome.UNKNOWN) throw failure;
            boolean compensated = false;
            for (int index = completed.size() - 1; index >= 0; index--) {
                Committed committed = completed.get(index);
                try {
                    TransactionOutcomes.observeIndependent(() -> reverse(committed));
                    compensated |= committed.images() != null;
                    com.servpp.service.transaction.SagaLogManager.appendCurrentTrace("sourceTransactionPlan", "REVERSED", committed.stage().mode().name());
                } catch (RuntimeException | Error recovery) {
                    if (recovery != failure) failure.addSuppressed(recovery);
                    TransactionOutcomes.record(failure, TransactionOutcomes.Outcome.UNKNOWN);
                    com.servpp.service.transaction.SagaLogManager.appendCurrentTrace("sourceTransactionPlan", "RECOVERY_REQUIRED", recovery.getMessage(), committed.quantumPayload());
                }
            }
            if (!completed.isEmpty() && TransactionOutcomes.outcome(failure) != TransactionOutcomes.Outcome.UNKNOWN)
                com.servpp.service.transaction.TransactionFailureHandling.recordReversed(failure);
            // Nothing committed, or every committed SAGA stage compensated: a clean rollback.
            if ((completed.isEmpty() || compensated) && TransactionOutcomes.outcome(failure) == TransactionOutcomes.Outcome.UNREPORTED)
                TransactionOutcomes.record(failure, TransactionOutcomes.Outcome.ROLLED_BACK);
            throw failure;
        }
    }

    private static void reverse(Committed committed) {
        if (committed.stage().mode() == TransactionMode.QUANTUM) {
            if (committed.quantumPayload() == null) throw new IllegalStateException("QUANTUM_REVERSAL_EVIDENCE_REQUIRED");
            QuantumBoundaries.reverseCommitted(QuantumStores.current(), committed.quantumPayload(), committed.context());
            return;
        }
        List<com.servpp.service.transaction.SourceSagaCompensation.Call> calls = new ArrayList<>();
        for (Service update : committed.stage().updates())
            if (!com.servpp.service.transaction.SourceSagaCompensation.isIrreversible(update)
                    && (committed.images() == null || !imaged(update)))
                calls.add(new com.servpp.service.transaction.SourceSagaCompensation.Call(update.getName(), new Object[0]));
        com.servpp.service.transaction.SourceSagaCompensation.compensate(false, calls);
        if (committed.images() != null) committed.images().compensate();
    }

    /** A generated update whose repository writes record their row images ({@link SagaStageImages#beforeWrite}). */
    private static boolean imaged(Service update) {
        return update instanceof LocalTxBody || update instanceof com.servpp.service.repository.RepositoryWriteRuleProvider;
    }

    private static void openLocal(TransactionMode mode, boolean join, Runnable body) {
        if (mode == TransactionMode.LOCAL && planActive() && JdbcTransactionScope.currentConnections().size() > 1) {
            var failure = new IllegalStateException("LOCAL_TRANSACTION_REQUIRES_SHARED_JDBC_RESOURCE");
            SourceTransactionBoundary.markRollbackOnly(failure);
            throw failure;
        }
        var parent = com.servpp.service.transaction.ScenarioTx.current();
        Quantum open = FRAME.get();
        if (join && (open != null && open.mode == mode || parent != null && parent.mode() == mode)) {
            try { body.run(); }
            catch (RuntimeException | Error failure) { SourceTransactionBoundary.markRollbackOnly(failure); throw failure; }
            return;
        }
        var queryBaselines = com.servpp.service.repository.RepositoryParticipantSnapshots.checkpoint();
        var restores = LocalTx.mark();
        var modifiedProperties = com.servpp.service.runtime.PropertyChanges.checkpoint(queryBaselines.keySet());
        try { body.run(); }
        catch (RuntimeException | Error failure) {
            try { restores.rewind(failure); }
            finally {
                com.servpp.service.repository.RepositoryParticipantSnapshots.restore(queryBaselines);
                com.servpp.service.runtime.PropertyChanges.restoreCheckpoint(modifiedProperties);
            }
            throw failure;
        }
    }

    /**
     * The boundary of a LocalTx block of quantum updates only: on the local quantum journal's data source when it is
     * JDBC-backed (the journal rows are the block's only writes), else detached.
     */
    public static LocalTx quantumTx() throws java.sql.SQLException {
        var journal = QuantumBoundaries.localJournalDataSource();
        return journal != null ? LocalTx.begin(journal) : LocalTx.detached();
    }

    /**
     * The quantum frame of a quantum LOCAL block run on a LocalTx, opened right after the LocalTx: quantum updates book
     * their positions into its context (carried on the LocalTx), {@link Quantum#commit} validates conservation and
     * settles the journal on the LocalTx's connection before the LocalTx commits; on failure the LocalTx reverses the
     * request data (rollback = reverse transfers, nothing pending) and {@link Quantum#fail} reverses the boundary.
     * Inside an open frame (or an open LOCAL ScenarioTx block) it joins that context and leaves validation and
     * settlement to it.
     */
    public static Quantum quantum(LocalTx tx, String resource) throws java.sql.SQLException {
        return quantum(tx, TransactionMode.LOCAL, new String[]{resource});
    }

    /**
     * As {@link #quantum(LocalTx, String)} for a block of {@code mode} enlisting {@code resources}. Outside LOCAL the
     * journal may sit on another data source: it then settles on a connection of its own, committed just before the
     * block's (as the old access scope did); a LOCAL block refuses that.
     */
    public static Quantum quantum(LocalTx tx, TransactionMode mode, String[] resources) throws java.sql.SQLException {
        Quantum frame = FRAME.get();
        if (frame != null && frame.mode == mode) {
            for (String resource : resources) QuantumBoundaries.enlist(frame.context, resource, mode);
            tx.attachQuantum(frame.context);
            return new Quantum(frame.context, frame, null, null, mode, null);
        }
        var parent = com.servpp.service.transaction.ScenarioTx.current();
        if (parent != null && parent.mode() == mode) {
            for (String resource : resources) QuantumBoundaries.enlist(parent.context(), resource, mode);
            tx.attachQuantum(parent.context());
            return new Quantum(parent.context(), null, parent, null, mode, null);
        }
        return own(tx, mode, resources, false);
    }

    /**
     * As {@link #quantum(LocalTx, TransactionMode, String[])} for a block of {@code propagation}. A NESTED block opens a
     * frame of its own even inside an open frame of its mode: it validates conservation and settles its own boundary
     * when it commits (inside the caller's savepoint), so its failure reverses only its own transfers. When it commits,
     * its undo joins the caller's; a settlement the caller's JDBC transaction does not hold (a journal that is not the
     * local JDBC one) is reversed by reverse transfers if the caller fails later (rollback = reverse transfers).
     */
    public static Quantum quantum(LocalTx tx, TransactionPropagation propagation, TransactionMode mode, String[] resources) throws java.sql.SQLException {
        if (propagation != TransactionPropagation.NESTED) return quantum(tx, mode, resources);
        return own(tx, mode, resources, true);
    }

    private static Quantum own(LocalTx tx, TransactionMode mode, String[] resources, boolean nested) throws java.sql.SQLException {
        Quantum frame = FRAME.get();
        LocalTx journal = null;
        // The local journal settles inside the repository transaction: on the LocalTx's own connection.
        var journalSource = QuantumBoundaries.localJournalDataSource();
        if (journalSource != null) {
            if (tx.connection() == null) journal = LocalTx.begin(journalSource);
            else if (journalSource != tx.dataSource()) {
                if (mode != TransactionMode.LOCAL) journal = LocalTx.begin(journalSource);
                else {
                    var failure = new IllegalStateException("LOCAL_TRANSACTION_REQUIRES_SHARED_JDBC_RESOURCE");
                    SourceTransactionBoundary.markRollbackOnly(failure);
                    throw failure;
                }
            }
        }
        TransactionContext context = QuantumBoundaries.newContext(mode, resources);
        TransactionContext previousLast = LAST_CONTEXT.get();
        LAST_CONTEXT.set(context);
        var own = new Quantum(context, null, null, journal, mode, frame);
        if (nested) { own.nested = true; own.previousLast = previousLast; }
        FRAME.set(own);
        tx.attachQuantum(context);
        return own;
    }

    /** See {@link #quantum}. */
    public static final class Quantum implements AutoCloseable {
        private final TransactionContext context;
        /** Joined frames: the frame or the ScenarioTx block that owns the context (both null: this frame owns it). */
        private final Quantum parentFrame;
        private final com.servpp.service.transaction.ScenarioTx parentTx;
        private final LocalTx journal;
        private final TransactionMode mode;
        /** The frame of another mode this own frame was opened inside (restored when it pops). */
        private final Quantum outer;
        private final List<Service> tracked;
        private final List<Consumer<Throwable>> undo;
        private boolean popped;
        /** A NESTED block's own frame: on commit its undo joins the caller's, and the caller's last context comes back. */
        private boolean nested;
        private TransactionContext previousLast;

        private Quantum(TransactionContext context, Quantum parentFrame, com.servpp.service.transaction.ScenarioTx parentTx,
                        LocalTx journal, TransactionMode mode, Quantum outer) {
            this.context = context; this.parentFrame = parentFrame; this.parentTx = parentTx; this.journal = journal;
            this.mode = mode; this.outer = outer;
            boolean own = parentFrame == null && parentTx == null;
            this.tracked = own ? Collections.synchronizedList(new ArrayList<>()) : null;
            this.undo = own ? Collections.synchronizedList(new ArrayList<>()) : null;
        }

        private boolean own() { return parentFrame == null && parentTx == null; }

        private Quantum root() { return parentFrame == null ? this : parentFrame.root(); }

        public TransactionContext context() { return context; }

        /** One update of the block, under its call-site bounds (null: the bounds in force). */
        public void call(Service service, int flags, List<QuantumInvocationBounds.Bound> bounds, Runnable body) {
            if ((flags & ORDINARY_UPDATE) != 0) {
                if (parentTx != null) parentTx.settleLocalQuantum();
                else QuantumBoundaries.settleLocal(context, root().tracked);
            }
            List<QuantumInvocationBounds.Bound> callBounds = bounds == null ? QuantumInvocationBounds.current() : bounds;
            if (com.servpp.service.runtime.GeneratedServiceEntry.hasHostedPushBinding(service)) {
                // A bound hosted-push update books in QService (bounds travel with the call): nothing local to track.
                QuantumInvocationBounds.execute(callBounds, body);
                return;
            }
            boolean limits = QuantumInvocationBounds.hasLimits(callBounds);
            if (limits && !QuantumBoundaries.supportsInvocationBounds())
                throw new IllegalStateException("QUANTUM_INVOCATION_BOUNDS_UNSUPPORTED");
            if (own() && ((flags & QUANTUM_UPDATE) != 0 || limits
                    || service instanceof com.servpp.service.runtime.QuantumServiceMetadataProvider metadata
                        && !metadata.getQuantumAttributeIds().isEmpty()))
                track(service, 0);
            QuantumInvocationBounds.execute(callBounds, body);
        }

        /** A delegate's local provider is the service that books the positions (settlement failure origin). */
        private void track(Service service, int depth) {
            if (service == null || depth > 8) return;
            tracked.add(service);
            if (service instanceof com.servpp.service.runtime.LocalServiceDelegateProvider delegate)
                track(com.servpp.service.server.DefaultServiceContainer.getInstance()
                        .getService(delegate.getLocalDelegateServiceName()), depth + 1);
        }

        /** Settles pending local quantum, then whether prepared ordinary updates may be batched ({@link #parallel}). */
        boolean batchable() {
            if (parentTx != null) parentTx.settleLocalQuantum();
            else QuantumBoundaries.settleLocal(context, root().tracked);
            return QuantumBoundaries.batchable(context);
        }

        /** Conservation, then the boundary settles (journal rows on the LocalTx's connection); the LocalTx commits next. */
        public void commit() throws java.sql.SQLException {
            if (!own()) return;
            QuantumBoundaries.validate(context);
            QuantumBoundaries.commit(context, tracked);
            QuantumGraph.finishRings(context, true);
            if (journal != null) journal.commit();
            if (!nested) { pop(); return; }
            // The settlement stays in the caller's JDBC transaction when the journal is the local JDBC one; else it
            // is already applied and a later failure of the caller reverses it.
            String payload = QuantumBoundaries.localJournalDataSource() == null ? QuantumBoundaries.committedPayload().orElse(null) : null;
            var stores = QuantumStores.current();
            List<Consumer<Throwable>> handed = new ArrayList<>(undo);
            pop();
            for (var action : handed) onRollback(action);
            if (payload != null) onRollback(cause -> QuantumBoundaries.reverseCommitted(stores, payload, null));
        }

        /** The block failed: the boundary is reversed (the LocalTx has already reversed the request data). */
        public void fail(Throwable cause) {
            if (!own()) return;
            try {
                for (int i = undo.size() - 1; i >= 0; i--) {
                    try { undo.get(i).accept(cause); }
                    catch (RuntimeException | Error failure) { if (failure != cause) cause.addSuppressed(failure); }
                }
                QuantumBoundaries.rollback(context, cause);
                QuantumGraph.finishRings(context, false);
            } finally {
                try { if (journal != null) journal.fail(cause); }
                finally { pop(); }
            }
        }

        private void pop() {
            if (popped) return;
            popped = true;
            set(FRAME, outer);
            if (nested) set(LAST_CONTEXT, previousLast);
        }

        @Override
        public void close() throws java.sql.SQLException {
            if (!own()) return;
            try { QuantumBoundaries.close(context); }
            finally {
                pop();
                if (journal != null) journal.close();
            }
        }
    }
}
