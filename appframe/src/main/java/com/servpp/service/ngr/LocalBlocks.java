package com.servpp.service.ngr;

import com.servpp.service.Service;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.repository.RepositoryParticipantSnapshots;
import com.servpp.service.transaction.QuantumBoundaries;
import com.servpp.service.transaction.QuantumStageStore;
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

    /**
     * Attribute of a quantum frame's context: the names of the bound hosted-push updates QService ran and committed
     * on their own in the frame. A local failure of the block cannot undo them.
     */
    public static final String HOSTED_PUSH_COMMITTED = LocalBlocks.class.getName() + ".HostedPushCommitted";
    /** Attribute of a quantum frame's context: the frame ran another update besides its bound hosted pushes. */
    private static final String OTHER_UPDATE = LocalBlocks.class.getName() + ".OtherUpdate";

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

    /** The bound hosted pushes committed in the quantum frame of {@code context} (empty when none). */
    public static List<String> hostedPushesCommitted(TransactionContext context) {
        List<String> names = context == null ? null : context.getAttribute(HOSTED_PUSH_COMMITTED);
        if (names == null) return List.of();
        synchronized (names) { return List.copyOf(names); }
    }

    private static void hostedPushCommitted(TransactionContext context, String name) {
        List<String> names = context.getOrCreateAttribute(HOSTED_PUSH_COMMITTED, () -> Collections.synchronizedList(new ArrayList<String>()));
        names.add(name);
    }

    private static void otherUpdate(TransactionContext context) { context.getOrCreateAttribute(OTHER_UPDATE, () -> Boolean.TRUE); }

    /**
     * The frame committed a bound hosted push and ran another update (before or after it): its failure reverses what
     * it can, but the push stays, so the block is not rolled back. A frame whose only update is the push keeps its
     * earlier result.
     */
    private static boolean leftHostedPush(TransactionContext context) {
        return !hostedPushesCommitted(context).isEmpty() && Boolean.TRUE.equals(context.getAttribute(OTHER_UPDATE));
    }

    /** The failure left committed hosted pushes: the outcome is UNKNOWN / RECOVERY_REQUIRED and the trace names the pushes. */
    private static void unreversed(Throwable failure, List<String> pushes) {
        TransactionOutcomes.recordUnreversed(failure);
        com.servpp.service.transaction.SagaLogManager.appendCurrentTrace("hostedPush", "RECOVERY_REQUIRED",
                "HOSTED_PUSH_NOT_REVERSED: " + String.join(",", pushes));
    }

    /** The context of the open quantum frame of this thread, or null. */
    public static TransactionContext activeQuantumContext() { Quantum frame = FRAME.get(); return frame == null ? null : frame.context; }

    /** Runs independently committed work: it joins neither the open quantum frame nor the open block. */
    public static void independently(Runnable action) {
        Quantum frame = FRAME.get();
        FRAME.remove();
        TransactionContext last = LAST_CONTEXT.get();
        LAST_CONTEXT.remove();
        try { action.run(); }
        finally { set(FRAME, frame); set(LAST_CONTEXT, last); }
    }

    /**
     * Undo for a rollback of the enclosing block: the open quantum frame's. Without a frame the enclosing LocalTx holds
     * the request restores (LocalTx#onRollback); nothing else keeps an undo list.
     */
    public static void onRollback(Consumer<Throwable> action) {
        Quantum frame = FRAME.get();
        if (frame != null) frame.root().undo.add(action);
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
        if (service instanceof RoleAttaching roles)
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
                || service instanceof LocalTxBody
                ? null : ArgumentRestore.capture(arguments);
        Quantum open = FRAME.get();
        if (open != null && open.mode == mode) {
            if (resource != null) QuantumBoundaries.enlist(open.context, resource, mode);
            if (restore != null) open.root().undo.add(cause -> restore.run());
            open.call(service, flags, bounds, body);
            if (after != null) after.run();
            return;
        }
        boolean quantum = quantumUpdate || mayTransfer(service, 0)
                || QuantumInvocationBounds.hasLimits(bounds == null ? QuantumInvocationBounds.current() : bounds);
        boolean writes = com.servpp.service.repository.RepositoryWriteRuleProvider.transactionResource(service) != null;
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
        if (q != null && updates.length > 0) otherUpdate(q.context);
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

    /** A committed stage; {@code hostedPushes}: bound hosted pushes its quantum frame committed in QService. */
    private record Committed(Stage stage, String quantumPayload, TransactionContext context, SagaStageImages images,
                             List<String> hostedPushes) { }

    /**
     * A source block whose calls use several local modes (e.g. AT and QUANTUM), staged by the generator: the quantum
     * stage first. LOCAL and XA promise atomicity, so their stages do not commit on their own: they share one LocalTx
     * on the JDBC data source of their updates ({@link Held}, as a localBlock), opened when the block starts and
     * committed after every other stage; an AT stage on that data source joins it as well (one local JDBC
     * transaction). The other stages (QUANTUM, SAGA, AT on another data source, a stage without a JDBC repository) each
     * commit on their own LocalTx. If a stage or the shared commit fails, the
     * shared LocalTx rolls back and the committed stages are reversed newest first: a quantum stage by reverse
     * transfers of its committed boundary (rollback = reverse transfers); a committed SAGA or AT stage by automatic
     * technical compensation ({@link SagaStageImages}: the rows its generated writes found are put back on a LocalTx of
     * its own, unless they changed after it committed; irreversible calls are left to the business fail path), and the
     * failure is then a clean rollback. A compensation that fails makes the outcome UNKNOWN with the reason suppressed
     * on the failure. LOCAL / XA stages on more than one data source fail before anything runs (Community has no
     * two-phase commit). Frames as the old staged engine.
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

    /**
     * The generated QUANTUM -> AT pair has just one independent commit to compensate. The store keeps
     * its receipt (also for link-only commands). The last stage needs no row images or Saga table:
     * all its calls join one JDBC transaction, including the application commit witness.
     */
    private static void quantumThenAt(QuantumStageStore store, Stage quantum, Stage ordinary, javax.sql.DataSource source) {
        var receipt = store.beginStage();
        try {
            TransactionOutcomes.observeIndependent(() -> SourceTransactionBoundary.executeStage(quantum.mode(),
                    () -> ScopedValue.where(QuantumStageStore.CURRENT, receipt)
                            .run(() -> openLocal(quantum.mode(), true, quantum.body()))));
            SourceTransactionBoundary.executeStage(ordinary.mode(), () -> {
                try (LocalTx tx = LocalTx.begin(source)) {
                    try {
                        openLocal(ordinary.mode(), true, ordinary.body());
                        SourceTransactionBoundary.assertCommittable();
                        receipt.witness(tx.connection());
                        tx.commit();
                    } catch (java.sql.SQLException | RuntimeException | Error failure) {
                        tx.fail(failure);
                        throw failure;
                    }
                } catch (java.sql.SQLException failure) {
                    throw new IllegalStateException("Cannot execute repository transaction", failure);
                }
            });
        } catch (RuntimeException | Error failure) {
            var outcome = TransactionOutcomes.outcome(failure);
            if (outcome != TransactionOutcomes.Outcome.UNKNOWN && outcome != TransactionOutcomes.Outcome.COMMITTED) {
                try {
                    TransactionOutcomes.observeIndependent(() -> {
                        if (receipt.reverse())
                            com.servpp.service.transaction.TransactionFailureHandling.recordReversed(failure);
                    });
                    TransactionOutcomes.record(failure, TransactionOutcomes.Outcome.ROLLED_BACK);
                } catch (RuntimeException | Error recovery) {
                    recoveryRequired(failure, recovery, null);
                }
            }
            throw failure;
        }
        receipt.done();
    }

    private static void runStages(Stage[] stages) {
        if (stages.length == 2 && stages[0].mode() == TransactionMode.QUANTUM && stages[1].mode() == TransactionMode.AT
                && QuantumStores.current().getQuantumAccessAdapter() instanceof QuantumStageStore store) {
            var sources = Held.dataSources(stages[1]);
            if (sources.size() == 1) {
                quantumThenAt(store, stages[0], stages[1], sources.iterator().next());
                return;
            }
        }
        List<Committed> completed = new ArrayList<>();
        Held held = Held.open(stages);
        Stage running = null;
        SagaStageImages pending = null;
        try {
            for (Stage stage : stages) {
                boolean joins = held.joins(stage);
                String[] evidence = {null};
                TransactionContext[] context = {null};
                SagaStageImages images = !joins && (stage.mode() == TransactionMode.SAGA || stage.mode() == TransactionMode.AT)
                        ? new SagaStageImages(stage.mode()) : null;
                running = stage;
                pending = images;
                TransactionContext lastBefore = LAST_CONTEXT.get();
                SourceTransactionBoundary.executeStage(stage.mode(), () -> {
                    Runnable body = () -> SagaStageImages.run(images, () -> openLocal(stage.mode(), true, stage.body()));
                    if (joins) held.runStage(body); else body.run();
                    if (stage.mode() == TransactionMode.QUANTUM) {
                        context[0] = LAST_CONTEXT.get();
                        evidence[0] = QuantumBoundaries.committedPayload().orElse(null);
                    } else if (joins && LAST_CONTEXT.get() != lastBefore && QuantumBoundaries.localJournalDataSource() == null) {
                        // A quantum frame of a shared stage settled outside the shared transaction (no local JDBC
                        // journal): if the block fails later, its transfers are reversed like a quantum stage's.
                        context[0] = LAST_CONTEXT.get();
                        evidence[0] = QuantumBoundaries.committedPayload().orElse(null);
                    }
                });
                running = null;
                pending = null;
                List<String> pushes = hostedPushesCommitted(context[0]);
                if (!joins) completed.add(new Committed(stage, evidence[0], context[0], images, pushes));
                else if (evidence[0] != null || !pushes.isEmpty())
                    completed.add(new Committed(new Stage(TransactionMode.QUANTUM, stage.updates(), null), evidence[0], context[0], null, pushes));
                com.servpp.service.transaction.SagaLogManager.appendCurrentTrace("sourceTransactionPlan",
                        joins ? "STAGE_JOINED" : "STAGE_COMMITTED", stage.mode().name(), evidence[0]);
            }
            held.commit();
        } catch (RuntimeException | Error failure) {
            // Committed shared transaction (a cleanup failed after it): nothing to reverse.
            if (held.committed) throw failure;
            // The shared LOCAL / XA transaction is the newest: it rolls back first (a failed commit records UNKNOWN).
            held.fail(failure);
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
                    recoveryRequired(failure, recovery, committed.quantumPayload());
                }
                // A hosted push of the stage committed in QService: no reverse transfer undoes it.
                if (!committed.hostedPushes().isEmpty()) unreversed(failure, committed.hostedPushes());
            }
            // A failed stage can have already called an external service. A local rollback cannot certify its outcome.
            if (running != null && irreversibleWrites(running, pending)) {
                recoveryRequired(failure, new IllegalStateException("IRREVERSIBLE_STAGE_OUTCOME_UNKNOWN"), null);
            }
            if (!completed.isEmpty() && TransactionOutcomes.outcome(failure) != TransactionOutcomes.Outcome.UNKNOWN)
                com.servpp.service.transaction.TransactionFailureHandling.recordReversed(failure);
            // Nothing committed on its own, or every committed SAGA / AT stage compensated: a clean rollback.
            if ((completed.isEmpty() || compensated) && TransactionOutcomes.outcome(failure) == TransactionOutcomes.Outcome.UNREPORTED)
                TransactionOutcomes.record(failure, TransactionOutcomes.Outcome.ROLLED_BACK);
            throw failure;
        }
    }

    /**
     * The LocalTx per data source the LOCAL and XA stages of a staged block share (opened before the first stage, off
     * the caller's connections as every stage is; committed after the last). Community has no two-phase commit, so
     * these stages may use one JDBC data source only.
     */
    private static final class Held {
        private static final Held NONE = new Held(List.of());
        private final List<LocalTx> owners;
        private boolean committed;

        private Held(List<LocalTx> owners) { this.owners = owners; }

        static Held open(Stage[] stages) {
            java.util.Map<javax.sql.DataSource, TransactionMode> sources = new java.util.LinkedHashMap<>();
            for (Stage stage : stages)
                if (stage.mode() == TransactionMode.LOCAL || stage.mode() == TransactionMode.XA)
                    for (var source : dataSources(stage)) sources.merge(source, stage.mode(), (a, b) -> a == TransactionMode.XA ? a : b);
            if (sources.isEmpty()) return NONE;
            if (sources.size() > 1) {
                var failure = sources.containsValue(TransactionMode.XA)
                        ? new IllegalStateException("SPP_XA_MULTI_DATASOURCE: the LOCAL / XA updates of a staged block use "
                            + sources.size() + " data sources. The Community build runs them as one local transaction and has no"
                            + " two-phase commit across databases: use the Enterprise transaction coordinator (Seata/DTM), or"
                            + " merge the resources into a single data source.")
                        : new IllegalStateException("LOCAL_TRANSACTION_REQUIRES_SHARED_JDBC_RESOURCE");
                SourceTransactionBoundary.markRollbackOnly(failure);
                throw failure;
            }
            List<LocalTx> owners = new ArrayList<>(1);
            JdbcTransactionScope.suspend(() -> {
                for (var source : sources.keySet()) {
                    try { owners.add(LocalTx.beginShared(source)); }
                    catch (java.sql.SQLException failure) { throw new IllegalStateException("Cannot execute repository transaction", failure); }
                }
            });
            return new Held(owners);
        }

        /**
         * A LOCAL, XA or AT stage whose updates' JDBC data sources are all held (one transaction, no own commit). A stage
         * whose data source is not known up front (no JDBC repository) commits on its own as before.
         */
        boolean joins(Stage stage) {
            if (owners.isEmpty()) return false;
            if (stage.mode() != TransactionMode.LOCAL && stage.mode() != TransactionMode.XA && stage.mode() != TransactionMode.AT)
                return false;
            var sources = dataSources(stage);
            if (sources.isEmpty()) return false;
            for (var source : sources) if (owners.stream().noneMatch(owner -> owner.dataSource() == source)) return false;
            return true;
        }

        void run(Runnable body) { JdbcTransactionScope.resume(owners, body); }

        void runStage(Runnable body) {
            var before = RepositoryParticipantSnapshots.checkpoint();
            run(body);
            var after = RepositoryParticipantSnapshots.checkpoint();
            owners.getFirst().onRollback(() -> RepositoryParticipantSnapshots.restoreChanges(before, after));
        }

        void commit() {
            if (owners.isEmpty()) return;
            run(() -> {
                try {
                    for (LocalTx owner : owners) owner.commit();
                    committed = true;
                } catch (java.sql.SQLException failure) {
                    throw new IllegalStateException("PERSISTENCE_TRANSACTION_FAILED", failure);
                }
                close(null);
            });
        }

        void fail(Throwable failure) {
            if (owners.isEmpty()) return;
            run(() -> {
                for (LocalTx owner : owners) owner.fail(failure);
                close(failure);
            });
        }

        private void close(Throwable failure) {
            for (LocalTx owner : owners) {
                try { owner.close(); }
                catch (java.sql.SQLException | RuntimeException | Error cleanup) {
                    if (failure == null) {
                        if (cleanup instanceof RuntimeException runtime) throw runtime;
                        if (cleanup instanceof Error error) throw error;
                        throw new IllegalStateException("PERSISTENCE_TRANSACTION_FAILED", cleanup);
                    }
                    if (cleanup != failure) failure.addSuppressed(cleanup);
                }
            }
        }

        private static java.util.Set<javax.sql.DataSource> dataSources(Stage stage) {
            java.util.Set<javax.sql.DataSource> sources = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (Service update : stage.updates())
                if (com.servpp.service.repository.RepositoryWriteRuleProvider.transactionResource(update) instanceof javax.sql.DataSource source)
                    sources.add(source);
            return sources;
        }
    }

    private static void recoveryRequired(Throwable failure, Throwable recovery, String payload) {
        if (recovery != failure) failure.addSuppressed(recovery);
        // A definitive refusal covers only its own command. Earlier effects still need recovery.
        TransactionOutcomes.recordUnreversed(failure);
        com.servpp.service.transaction.SagaLogManager.appendCurrentTrace("sourceTransactionPlan",
                "RECOVERY_REQUIRED", recovery.getMessage(), payload);
    }

    /** A declaration or an observed skipped image can identify an external effect before the stage returns. */
    private static boolean irreversibleWrites(Stage stage, SagaStageImages images) {
        if (images != null && images.irreversibleWrites()) return true;
        if (stage.updates() != null)
            for (Service update : stage.updates())
                if (com.servpp.service.transaction.SourceSagaCompensation.isIrreversible(update)) return true;
        return false;
    }

    private static void reverse(Committed committed) {
        if (committed.stage().mode() == TransactionMode.QUANTUM) {
            if (committed.quantumPayload() == null) {
                // Only hosted pushes: nothing booked locally to reverse (reported by the caller).
                if (!committed.hostedPushes().isEmpty()) return;
                throw new IllegalStateException("QUANTUM_REVERSAL_EVIDENCE_REQUIRED");
            }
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

    /** Whether a hand-written caller's service can take part in a quantum transfer (read from the callee). */
    private static boolean mayTransfer(Service service, int depth) {
        if (service == null || depth > 8) return false;
        if (service instanceof com.servpp.service.runtime.QuantumServiceMetadataProvider metadata
                && (!metadata.getQuantumAttributeIds().isEmpty() || metadata.hasQuantumTransfers())) return true;
        if (service instanceof com.servpp.service.transaction.TransactionalService transactional
                && transactional.getTransactionMode() == TransactionMode.QUANTUM) return true;
        if (service instanceof com.servpp.service.runtime.LocalServiceDelegateProvider delegate)
            return mayTransfer(com.servpp.service.server.DefaultServiceContainer.getInstance()
                    .getService(delegate.getLocalDelegateServiceName()), depth + 1);
        return false;
    }

    private static void openLocal(TransactionMode mode, boolean join, Runnable body) {
        if (mode == TransactionMode.LOCAL && planActive() && JdbcTransactionScope.currentConnections().size() > 1) {
            var failure = new IllegalStateException("LOCAL_TRANSACTION_REQUIRES_SHARED_JDBC_RESOURCE");
            SourceTransactionBoundary.markRollbackOnly(failure);
            throw failure;
        }
        Quantum open = FRAME.get();
        if (join && open != null && open.mode == mode) {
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
     * Inside an open frame of its mode it joins that context and leaves validation and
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
            return new Quantum(frame.context, frame, null, mode, null);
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
        var own = new Quantum(context, null, journal, mode, frame);
        if (nested) { own.nested = true; own.previousLast = previousLast; }
        FRAME.set(own);
        tx.attachQuantum(context);
        return own;
    }

    /** See {@link #quantum}. */
    public static final class Quantum implements AutoCloseable {
        private final TransactionContext context;
        /** Joined frames: the frame that owns the context (null: this frame owns it). */
        private final Quantum parentFrame;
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

        private Quantum(TransactionContext context, Quantum parentFrame, LocalTx journal, TransactionMode mode, Quantum outer) {
            this.context = context; this.parentFrame = parentFrame; this.journal = journal;
            this.mode = mode; this.outer = outer;
            boolean own = parentFrame == null;
            this.tracked = own ? Collections.synchronizedList(new ArrayList<>()) : null;
            this.undo = own ? Collections.synchronizedList(new ArrayList<>()) : null;
        }

        private boolean own() { return parentFrame == null; }

        private Quantum root() { return parentFrame == null ? this : parentFrame.root(); }

        public TransactionContext context() { return context; }

        /** One update of the block, under its call-site bounds (null: the bounds in force). */
        public void call(Service service, int flags, List<QuantumInvocationBounds.Bound> bounds, Runnable body) {
            if ((flags & ORDINARY_UPDATE) != 0) {
                QuantumBoundaries.settleLocal(context, root().tracked);
            }
            List<QuantumInvocationBounds.Bound> callBounds = bounds == null ? QuantumInvocationBounds.current() : bounds;
            if (com.servpp.service.runtime.GeneratedServiceEntry.hasHostedPushBinding(service)) {
                // A bound hosted-push update books in QService (bounds travel with the call): nothing local to track.
                // It commits there on its own; the frame keeps its name (a later local failure cannot undo it).
                if (!hostedPushesCommitted(context).isEmpty()) otherUpdate(context);
                QuantumInvocationBounds.execute(callBounds, body);
                hostedPushCommitted(context, service.getName());
                return;
            }
            if ((flags & (QUANTUM_UPDATE | ORDINARY_UPDATE)) != 0
                    || service instanceof com.servpp.service.runtime.QuantumServiceMetadataProvider updates
                        && !updates.getQuantumAttributeIds().isEmpty())
                otherUpdate(context);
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
            QuantumBoundaries.settleLocal(context, root().tracked);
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
            // The caller's frame (if any) now holds this block's committed hosted pushes and other updates.
            Quantum caller = FRAME.get();
            if (caller != null) {
                TransactionContext into = caller.root().context;
                List<String> pushes = hostedPushesCommitted(context);
                if (!pushes.isEmpty() && !hostedPushesCommitted(into).isEmpty()) otherUpdate(into);
                for (String push : pushes) hostedPushCommitted(into, push);
                if (Boolean.TRUE.equals(context.getAttribute(OTHER_UPDATE))) otherUpdate(into);
            }
            for (var action : handed) onRollback(action);
            if (payload != null) onRollback(cause -> {
                try {
                    QuantumBoundaries.reverseCommitted(stores, payload, null);
                } catch (RuntimeException | Error recovery) {
                    recoveryRequired(cause, recovery, payload);
                }
            });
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
            } catch (RuntimeException | Error thrown) {
                // The rollback step's failure is what propagates: it carries the unreversed outcome too.
                if (thrown != cause && leftHostedPush(context)) TransactionOutcomes.recordUnreversed(thrown);
                throw thrown;
            } finally {
                // Even when a rollback step throws: a committed hosted push stays and is reported.
                try { if (leftHostedPush(context)) unreversed(cause, hostedPushesCommitted(context)); }
                finally {
                    try { if (journal != null) journal.fail(cause); }
                    finally { pop(); }
                }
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
