package com.servpp.service.transaction;

import com.servpp.service.Service;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.runtime.LocalDomainServices;
import com.servpp.service.ngr.QuantumGraph;
import com.servpp.service.ngr.RoleAttaching;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * One S++ transaction block of a generated scenario (NGR S2). The generator decides at generation time what the block
 * is: its propagation, mode, the resources it enlists, the services whose repositories it opens, whether it may move
 * quantum, and the call sites in source order (grouping and quantum-first scheduling already applied). The emitted code
 * opens the block with {@link #run} and calls {@link #call}, {@link #parallel}, {@link #join} and {@link #opaque} on the
 * open block; this class only performs them: participant phases, local quantum settlement, conservation check, commit
 * or rollback. It reads no metadata to decide the plan.
 */
public final class ScenarioTx {
    /** A call the update scheduler may batch with its neighbours (an ordinary update without business code). */
    public static final int PREPARED = 1;
    /** An update of quantum positions. */
    public static final int QUANTUM_UPDATE = 2;
    /** An atomic update without quantum positions: pending local quantum settles before it runs. */
    public static final int ORDINARY_UPDATE = 4;
    /** The callee declares quantum attributes. */
    public static final int QUANTUM_ATTRIBUTES = 8;
    /** A query, calculate or check callee: a LOCAL transaction does not enlist its resource. */
    public static final int LOCAL_SKIP = 16;
    /** The callee (or the local provider it delegates to) can take part in a quantum transfer. */
    public static final int MAY_TRANSFER = 32;

    /**
     * Generation-time facts of one block: the resources and modes the transaction context starts with (and those it
     * enlists into an enclosing block it joins), whether the block runs as a source transaction plan, batches prepared
     * updates, and may move quantum (a LOCAL block that cannot is a plain JDBC transaction).
     */
    public record Plan(TransactionPropagation propagation, TransactionMode mode, boolean sourcePlan, boolean parallel,
                       String[] resources, TransactionMode[] modes, String[] joinResources,
                       TransactionMode[] joinModes) {
        Map<String, TransactionMode> resourceModes() {
            Map<String, TransactionMode> map = new LinkedHashMap<>();
            for (int i = 0; i < resources.length; i++) {
                TransactionMode previous = map.putIfAbsent(resources[i], modes[i]);
                if (previous != null && previous != modes[i])
                    throw new IllegalStateException("Resource " + resources[i] + " uses multiple transaction modes: "
                            + previous + " and " + modes[i]);
            }
            return map;
        }
    }

    /** One call site: the callee, its resource and mode, flags, arguments, call-site bounds (null: the current ones). */
    public record Call(Service service, String resource, TransactionMode mode, int flags, Object[] arguments,
                       List<QuantumInvocationBounds.Bound> bounds, LocalDomainServices.RoleArgument[] roles,
                       Runnable prepare, Runnable body) {
        boolean has(int flag) { return (flags & flag) != 0; }

        /**
         * A call of a hand-written caller (cross-domain provider call, scheduled service, test of one atomic update):
         * its facts are read from the callee because no generator planned it. Generated scenarios never use this.
         */
        public static Call of(Service service, Object[] arguments, List<QuantumInvocationBounds.Bound> bounds,
                              LocalDomainServices.RoleArgument[] roles, boolean prepared, boolean quantumUpdate,
                              TransactionMode modeHint, Runnable prepare, Runnable body) {
            String resource = service == null ? "unknown" : service.getName();
            TransactionMode mode = TransactionMode.AT;
            if (service instanceof TransactionalService transactional) {
                resource = transactional.getTransactionResourceId();
                mode = transactional.getTransactionMode();
            }
            boolean quantumIds = service instanceof com.servpp.service.runtime.QuantumServiceMetadataProvider metadata
                    && !metadata.getQuantumAttributeIds().isEmpty();
            var kind = service instanceof com.servpp.service.runtime.GeneratedServiceKindProvider provider
                    ? provider.getGeneratedServiceKind() : null;
            int flags = 0;
            if (prepared) flags |= PREPARED;
            if (quantumUpdate) flags |= QUANTUM_UPDATE;
            if (!quantumUpdate && !quantumIds && kind == com.servpp.service.runtime.GeneratedServiceKind.ATOMIC_UPDATE) flags |= ORDINARY_UPDATE;
            if (quantumIds) flags |= QUANTUM_ATTRIBUTES;
            if (kind == com.servpp.service.runtime.GeneratedServiceKind.ATOMIC_QUERY
                    || kind == com.servpp.service.runtime.GeneratedServiceKind.ATOMIC_CALCULATE
                    || kind == com.servpp.service.runtime.GeneratedServiceKind.ATOMIC_CHECK) flags |= LOCAL_SKIP;
            if (quantumUpdate || modeHint == TransactionMode.QUANTUM || mayTransfer(service, 0)) flags |= MAY_TRANSFER;
            return new Call(service, resource, mode, flags, arguments, bounds, roles, prepare, body);
        }

        static boolean mayTransfer(Service service, int depth) {
            if (service == null || depth > 8) return false;
            if (service instanceof com.servpp.service.runtime.QuantumServiceMetadataProvider metadata
                    && (!metadata.getQuantumAttributeIds().isEmpty() || metadata.hasQuantumTransfers())) return true;
            if (service instanceof TransactionalService transactional && transactional.getTransactionMode() == TransactionMode.QUANTUM) return true;
            if (service instanceof com.servpp.service.runtime.LocalServiceDelegateProvider delegate)
                return mayTransfer(com.servpp.service.server.DefaultServiceContainer.getInstance()
                        .getService(delegate.getLocalDelegateServiceName()), depth + 1);
            return false;
        }
        List<QuantumInvocationBounds.Bound> callBounds() { return bounds == null ? QuantumInvocationBounds.current() : bounds; }
    }

    private record Entry(Call call, TransactionParticipant participant) {
        void begin(TransactionContext context) { participant.begin(context); }
        void beforeExecute(TransactionContext context) { participant.beforeExecute(context); }
        void afterExecute(TransactionContext context) { participant.afterExecute(context); }
        void commit(TransactionContext context) { participant.commit(context); }
        void rollback(TransactionContext context, Throwable cause) { participant.rollback(context, cause); }
    }

    private static final ThreadLocal<ScenarioTx> CURRENT = new ThreadLocal<>();
    private static final ThreadLocal<TransactionContext> LAST_CONTEXT = new ThreadLocal<>();
    private static final ThreadLocal<Integer> PLAN_DEPTH = new ThreadLocal<>();
    private static final ThreadLocal<DefaultTransactionManager> MANAGER = new ThreadLocal<>();

    private final TransactionContext context;
    private final List<Entry> executed;
    private final TransactionMode mode;
    private final List<Consumer<Throwable>> undo;
    private final boolean parallel;
    /** Updates of a quantum LOCAL block run on a LocalTx (no entries): the candidates of a settlement failure. */
    private List<Service> tracked;

    private ScenarioTx(TransactionContext context, List<Entry> executed, TransactionMode mode,
                       List<Consumer<Throwable>> undo, boolean parallel) {
        this.context = context; this.executed = executed; this.mode = mode; this.undo = undo; this.parallel = parallel;
    }

    // ------------------------------------------------------------------------------------------- thread state

    /** The store holder of this thread: the process one unless a hand-written caller runs its own instance. */
    static DefaultTransactionManager manager() {
        DefaultTransactionManager bound = MANAGER.get();
        return bound == null ? DefaultTransactionManager.getInstance() : bound;
    }

    /** Runs {@code action} with {@code manager}'s journal store and access adapter. */
    static void withManager(DefaultTransactionManager manager, Runnable action) {
        DefaultTransactionManager previous = MANAGER.get();
        if (manager == DefaultTransactionManager.getInstance()) MANAGER.remove(); else MANAGER.set(manager);
        try { action.run(); }
        finally { if (previous == null) MANAGER.remove(); else MANAGER.set(previous); }
    }

    /** The open block on this thread, or null. */
    public static ScenarioTx current() { return CURRENT.get(); }

    public static TransactionContext lastContext() { return LAST_CONTEXT.get(); }

    public static void clearLastContext() { LAST_CONTEXT.remove(); }

    public TransactionContext context() { return context; }

    public TransactionMode mode() { return mode; }

    /** Undo the running service registers for a rollback of the open block. */
    public static void onRollback(Consumer<Throwable> action) {
        ScenarioTx tx = CURRENT.get();
        if (tx != null) tx.undo.add(action);
    }

    /** Runs {@code action} as a source transaction plan of this thread (nesting counted). */
    static void enterPlan(Runnable action) {
        Integer depth = PLAN_DEPTH.get();
        PLAN_DEPTH.set(depth == null ? 1 : depth + 1);
        try { action.run(); }
        finally { if (depth == null) PLAN_DEPTH.remove(); else PLAN_DEPTH.set(depth); }
    }

    /** Carries the plan depth and startup-preparation state of this thread to a worker. */
    static Runnable bindPlan(Runnable action) {
        Integer depth = PLAN_DEPTH.get();
        boolean initialization = com.servpp.service.runtime.DatabaseInitializationContext.isActive();
        return () -> {
            Integer previous = PLAN_DEPTH.get();
            if (depth == null) PLAN_DEPTH.remove(); else PLAN_DEPTH.set(depth);
            try { if (initialization) com.servpp.service.runtime.DatabaseInitializationContext.execute(action); else action.run(); }
            finally { if (previous == null) PLAN_DEPTH.remove(); else PLAN_DEPTH.set(previous); }
        };
    }

    /** Whether a source transaction plan is running on this thread. */
    public static boolean planActive() { Integer depth = PLAN_DEPTH.get(); return depth != null && depth > 0; }

    /** Runs independently committed work: it does not join the open block nor its undo. */
    public static void independently(Runnable action) {
        ScenarioTx tx = CURRENT.get();
        TransactionContext last = LAST_CONTEXT.get();
        CURRENT.remove(); LAST_CONTEXT.remove();
        try { action.run(); }
        finally {
            if (tx == null) CURRENT.remove(); else CURRENT.set(tx);
            if (last == null) LAST_CONTEXT.remove(); else LAST_CONTEXT.set(last);
        }
    }

    // ------------------------------------------------------------------------------------------- blocks

    /** Opens the block the generator planned and runs its emitted body on it. */
    public static void run(Plan plan, boolean quantum, Service[] scopes, Object[] objects, Consumer<ScenarioTx> body) {
        // A cross-process saga engine (DTM) is Enterprise: the generator rejects a PHY coordinator (NGR S6).
        if (plan.sourcePlan()) {
            TransactionOutcomes.observe(() -> com.servpp.service.repository.CurrentObjectContext.withObjects(objects, () -> {
                enterPlan(() -> {
                    if (plan.propagation() == TransactionPropagation.NESTED)
                        throw new IllegalStateException("TRANSACTION_PLAN_NESTED_UNSUPPORTED");
                    SourceTransactionBoundary.execute(plan.propagation(), plan.mode(), () -> manage(plan, quantum, scopes, body));
                });
                return null;
            }));
            return;
        }
        TransactionOutcomes.observe(() -> SourceTransactionBoundary.execute(plan.propagation(), plan.mode(),
                () -> com.servpp.service.repository.CurrentObjectContext.withObjects(objects, () -> {
                    manage(plan, quantum, scopes, body);
                    return null;
                })));
    }

    /**
     * A plain LOCAL source block (no quantum, writing updates only): the emitted body opens its own
     * {@code try (LocalTx tx = ...)} and calls the updates' {@code $body(tx, ...)}; this keeps only the request frames
     * the callees still read (outcome observation, current objects, plan depth, declared mode / rollback-only) and the
     * undo of the request data if the block fails inside an enclosing transaction.
     */
    public static void localPlan(Object[] objects, Runnable body) {
        TransactionOutcomes.observe(() -> com.servpp.service.repository.CurrentObjectContext.withObjects(objects, () -> {
            enterPlan(() -> SourceTransactionBoundary.execute(TransactionPropagation.REQUIRED, TransactionMode.LOCAL,
                    () -> openLocal(body)));
            return null;
        }));
    }

    private static void openLocal(Runnable body) {
        ScenarioTx parent = CURRENT.get();
        if (planActive() && JdbcTransactionScope.currentConnections().size() > 1) {
            var failure = new IllegalStateException("LOCAL_TRANSACTION_REQUIRES_SHARED_JDBC_RESOURCE");
            SourceTransactionBoundary.markRollbackOnly(failure);
            throw failure;
        }
        if (parent != null && parent.mode == TransactionMode.LOCAL) {
            try { body.run(); }
            catch (RuntimeException | Error failure) { SourceTransactionBoundary.markRollbackOnly(failure); throw failure; }
            return;
        }
        var queryBaselines = com.servpp.service.repository.RepositoryParticipantSnapshots.checkpoint();
        var restores = com.servpp.service.ngr.LocalTx.mark();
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
     * The quantum frame of a quantum LOCAL source block run on a {@link com.servpp.service.ngr.LocalTx} (NGR LocalTx
     * (c)). The emitted body opens it right after the LocalTx: quantum updates book their positions into its context
     * (carried on the LocalTx), {@link Quantum#commit} validates conservation and settles the journal on the LocalTx's
     * connection before the LocalTx commits; on failure the LocalTx reverses the request data (rollback = reverse
     * transfers, nothing pending) and {@link Quantum#fail} reverses the boundary. Inside an open LOCAL block it joins
     * that block's context and leaves validation and settlement to it.
     */
    public static Quantum quantum(com.servpp.service.ngr.LocalTx tx, String resource) throws java.sql.SQLException {
        ScenarioTx parent = CURRENT.get();
        if (parent != null && parent.mode == TransactionMode.LOCAL) {
            parent.context.enlistResource(resource, TransactionMode.LOCAL);
            tx.attachQuantum(parent.context);
            return new Quantum(tx, parent, null, null);
        }
        var adapter = manager().getQuantumAccessAdapter();
        com.servpp.service.ngr.LocalTx journal = null;
        // The local journal settles inside the repository transaction: on the LocalTx's own connection.
        if (adapter instanceof SettlementQuantumAccessAdapter settlement
                && settlement.getService() instanceof JournalQuantumSettlement local
                && local.getJournalStore() instanceof JdbcQuantumJournalStore jdbc) {
            if (tx.connection() == null) journal = com.servpp.service.ngr.LocalTx.begin(jdbc.getDataSource());
            else if (jdbc.getDataSource() != tx.dataSource()) {
                var failure = new IllegalStateException("LOCAL_TRANSACTION_REQUIRES_SHARED_JDBC_RESOURCE");
                SourceTransactionBoundary.markRollbackOnly(failure);
                throw failure;
            }
        }
        Map<String, TransactionMode> resources = new LinkedHashMap<>();
        resources.put(resource, TransactionMode.LOCAL);
        TransactionContext context = new TransactionContext(resources, manager().getQuantumJournalStore());
        LAST_CONTEXT.set(context);
        var scenario = new ScenarioTx(context, Collections.synchronizedList(new ArrayList<>()), TransactionMode.LOCAL,
                Collections.synchronizedList(new ArrayList<>()), false);
        scenario.tracked = Collections.synchronizedList(new ArrayList<>());
        CURRENT.set(scenario);
        tx.attachQuantum(context);
        return new Quantum(tx, parent, scenario, journal);
    }

    /**
     * The boundary of a LocalTx block of quantum updates only: on the local quantum journal's data source when it is
     * JDBC-backed (the journal rows are the block's only writes), else detached.
     */
    public static com.servpp.service.ngr.LocalTx quantumTx() throws java.sql.SQLException {
        if (manager().getQuantumAccessAdapter() instanceof SettlementQuantumAccessAdapter settlement
                && settlement.getService() instanceof JournalQuantumSettlement local
                && local.getJournalStore() instanceof JdbcQuantumJournalStore jdbc)
            return com.servpp.service.ngr.LocalTx.begin(jdbc.getDataSource());
        return com.servpp.service.ngr.LocalTx.detached();
    }

    /** See {@link #quantum}. */
    public static final class Quantum implements AutoCloseable {
        private final com.servpp.service.ngr.LocalTx tx;
        private final ScenarioTx parent, own;
        private final com.servpp.service.ngr.LocalTx journal;
        private boolean popped;

        private Quantum(com.servpp.service.ngr.LocalTx tx, ScenarioTx parent, ScenarioTx own, com.servpp.service.ngr.LocalTx journal) {
            this.tx = tx; this.parent = parent; this.own = own; this.journal = journal;
        }

        public TransactionContext context() { return own == null ? parent.context : own.context; }

        /** One update of the block, under its call-site bounds (null: the bounds in force). */
        public void call(Service service, int flags, List<QuantumInvocationBounds.Bound> bounds, Runnable body) {
            ScenarioTx block = own == null ? parent : own;
            if ((flags & ORDINARY_UPDATE) != 0) block.settleLocalQuantum();
            List<QuantumInvocationBounds.Bound> callBounds = bounds == null ? QuantumInvocationBounds.current() : bounds;
            boolean limits = QuantumInvocationBounds.hasLimits(callBounds);
            if (limits && !manager().getQuantumAccessAdapter().supportsInvocationBounds())
                throw new IllegalStateException("QUANTUM_INVOCATION_BOUNDS_UNSUPPORTED");
            if (own != null && ((flags & QUANTUM_UPDATE) != 0 || limits
                    || service instanceof com.servpp.service.runtime.QuantumServiceMetadataProvider metadata
                        && !metadata.getQuantumAttributeIds().isEmpty()))
                track(own, service, 0);
            QuantumInvocationBounds.execute(callBounds, body);
        }

        /** A delegate's local provider is the service that books the positions (settlement failure origin). */
        private static void track(ScenarioTx block, Service service, int depth) {
            if (service == null || depth > 8) return;
            block.tracked.add(service);
            if (service instanceof com.servpp.service.runtime.LocalServiceDelegateProvider delegate)
                track(block, com.servpp.service.server.DefaultServiceContainer.getInstance()
                        .getService(delegate.getLocalDelegateServiceName()), depth + 1);
        }

        /** Conservation, then the boundary settles (journal rows on the LocalTx's connection); the LocalTx commits next. */
        public void commit() throws java.sql.SQLException {
            if (own == null) return;
            validateQuantumBoundary(own.context);
            own.commitQuantumBoundary();
            QuantumGraph.finishRings(own.context, true);
            if (journal != null) journal.commit();
            pop();
        }

        /** The block failed: the boundary is reversed (the LocalTx has already reversed the request data). */
        public void fail(Throwable cause) {
            if (own == null) return;
            try {
                own.rollback(cause);
                QuantumGraph.finishRings(own.context, false);
            } finally {
                try { if (journal != null) journal.fail(cause); }
                finally { pop(); }
            }
        }

        private void pop() {
            if (popped) return;
            popped = true;
            if (parent == null) CURRENT.remove(); else CURRENT.set(parent);
        }

        @Override
        public void close() throws java.sql.SQLException {
            if (own == null) return;
            try {
                SettledBalances settled = own.context.getAttribute(SettledBalances.ATTRIBUTE);
                if (settled != null) settled.close();
                QuantumGraph.release(own.context);
            } finally {
                pop();
                if (journal != null) journal.close();
            }
        }
    }

    /**
     * Calls outside a planned block (an update selected inside a branch or checked body of a block, a cross-domain
     * provider call, a scheduled service): they join the open block of the same mode or run as a transaction of their own.
     */
    public static void execute(boolean parallel, Call... calls) {
        Service[] scopes = new Service[calls.length];
        for (int i = 0; i < calls.length; i++) scopes[i] = calls[i].service();
        execute(parallel, scopes, calls);
    }

    /** As {@link #execute(boolean, Call...)} with the repository scopes the calls open. */
    public static void execute(boolean parallel, Service[] scopes, Call... calls) {
        boolean quantum = false;
        for (Service scope : scopes) quantum |= scope != null && Call.mayTransfer(scope, 0);
        for (Call call : calls) quantum |= call.has(MAY_TRANSFER) || call.mode() == TransactionMode.QUANTUM;
        executePlanned(parallel, quantum, scopes, calls);
    }

    /** Calls whose static facts the generator decided (a stage of a staged block); bounds are checked here. */
    static void executePlanned(boolean parallel, boolean quantum, Service[] scopes, Call... calls) {
        TransactionMode declared = DeclaredTransactionContext.currentMode();
        List<String> resources = new ArrayList<>(), joinResources = new ArrayList<>();
        List<TransactionMode> modes = new ArrayList<>(), joinModes = new ArrayList<>();
        for (Call call : calls) {
            if (!(declared == TransactionMode.LOCAL && call.has(LOCAL_SKIP) && !call.has(QUANTUM_UPDATE))) {
                resources.add(call.resource()); modes.add(call.mode());
            }
            if (call.service() instanceof TransactionalService
                    && (call.mode() == TransactionMode.LOCAL || call.mode() == TransactionMode.QUANTUM)) {
                joinResources.add(call.resource()); joinModes.add(call.mode());
            }
            quantum |= QuantumInvocationBounds.hasLimits(call.callBounds());
        }
        var plan = new Plan(TransactionPropagation.REQUIRED, declared, false, parallel,
                resources.toArray(String[]::new), modes.toArray(TransactionMode[]::new),
                joinResources.toArray(String[]::new), joinModes.toArray(TransactionMode[]::new));
        manage(plan, quantum, scopes, tx -> {
            if (parallel) tx.parallel(calls);
            else for (Call call : calls) tx.call(call);
        });
    }

    /** Whether a hand-written caller's service can take part in a quantum transfer (read from the callee). */
    public static boolean mayTransferQuantum(Service service) { return Call.mayTransfer(service, 0); }

    /** An update inside a branch, failure handler or checked body of a source transaction block. */
    public static void update(Call call) {
        requireUpdateMode(call);
        execute(false, call);
    }

    /** Consecutive prepared updates there: the scheduler may batch them. */
    public static void updateParallel(Call... calls) {
        for (Call call : calls) requireUpdateMode(call);
        execute(true, calls);
    }

    private static void requireUpdateMode(Call call) {
        TransactionMode mode = DeclaredTransactionContext.currentMode();
        if (mode != TransactionMode.LOCAL && mode != TransactionMode.XA && mode != TransactionMode.AT && mode != TransactionMode.QUANTUM)
            throw new IllegalStateException("UNSUPPORTED_SOURCE_CONDITIONAL_TRANSACTION_MODE");
        if (call.mode() != mode) throw new IllegalStateException("SOURCE_UPDATE_TRANSACTION_MODE_MISMATCH");
    }

    /** The members of an S++ parallel group, each on its own thread; the first failed check result wins. */
    public static void concurrently(Runnable... members) {
        var outcomes = new com.servpp.service.runtime.BusinessChecks.Result[members.length];
        var futures = new java.util.concurrent.CompletableFuture<?>[members.length];
        for (int i = 0; i < members.length; i++) {
            int index = i;
            futures[i] = java.util.concurrent.CompletableFuture.runAsync(com.servpp.service.runtime.ParticipantIdentity.bind(() -> {
                var previous = com.servpp.service.runtime.BusinessChecks.scenarioResult();
                com.servpp.service.runtime.BusinessChecks.restoreScenarioResult(null);
                try {
                    members[index].run();
                    outcomes[index] = com.servpp.service.runtime.BusinessChecks.scenarioResult();
                } finally { com.servpp.service.runtime.BusinessChecks.restoreScenarioResult(previous); }
            }));
        }
        try {
            java.util.concurrent.CompletableFuture.allOf(futures).join();
            for (var outcome : outcomes)
                if (outcome != null && !outcome.passed()) {
                    com.servpp.service.runtime.BusinessChecks.restoreScenarioResult(outcome);
                    break;
                }
        } catch (java.util.concurrent.CompletionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtimeException) throw runtimeException;
            if (cause instanceof Error error) throw error;
            throw e;
        }
    }

    private static void manage(Plan plan, boolean quantum, Service[] scopes, Consumer<ScenarioTx> body) {
        if (DeclaredTransactionContext.currentMode() == TransactionMode.SAGA) {
            // Saga nodes own their explicitly declared local transactions.
            open(plan, body);
            return;
        }
        // A LOCAL transaction without any quantum transfer is a plain JDBC transaction on the repository data
        // source(s): the quantum journal (possibly on another bootstrap data source) is not enlisted.
        boolean plainLocal = DeclaredTransactionContext.currentMode() == TransactionMode.LOCAL && !quantum;
        var adapter = manager().getQuantumAccessAdapter();
        withRepositoryScopes(scopes, 0, plainLocal,
                plainLocal ? () -> open(plan, body) : () -> adapter.executeInAccessScope(() -> open(plan, body)));
    }

    private static void withRepositoryScopes(Service[] services, int index, boolean plainLocal, Runnable action) {
        if (index == services.length) { action.run(); return; }
        var service = services[index];
        if (service == null) { withRepositoryScopes(services, index + 1, plainLocal, action); return; }
        // A plain LOCAL transaction does not open the quantum access scope for a local hydration or query service that
        // owns no repository scope.
        if (plainLocal && !(service instanceof com.servpp.service.repository.RepositoryWriteRuleProvider)
                && !(service instanceof com.servpp.service.runtime.LocalServiceDelegateProvider)) {
            withRepositoryScopes(services, index + 1, plainLocal, action);
            return;
        }
        com.servpp.service.repository.RepositoryWriteRuleProvider.executeInRepositoryScope(
                service, () -> withRepositoryScopes(services, index + 1, plainLocal, action));
    }

    private static boolean joinable(TransactionMode mode) {
        return mode == TransactionMode.LOCAL || mode == TransactionMode.XA || mode == TransactionMode.AT
                || mode == TransactionMode.QUANTUM;
    }

    private static void open(Plan plan, Consumer<ScenarioTx> body) {
        ScenarioTx parent = CURRENT.get();
        TransactionMode executionMode = DeclaredTransactionContext.currentMode();
        if (executionMode == TransactionMode.LOCAL && planActive() && JdbcTransactionScope.currentConnections().size() > 1) {
            var failure = new IllegalStateException("LOCAL_TRANSACTION_REQUIRES_SHARED_JDBC_RESOURCE");
            SourceTransactionBoundary.markRollbackOnly(failure);
            throw failure;
        }
        if (parent != null && executionMode == parent.mode && joinable(executionMode)) {
            try {
                for (int i = 0; i < plan.joinResources().length; i++)
                    parent.context.enlistResource(plan.joinResources()[i], plan.joinModes()[i]);
                body.accept(parent.withParallel(plan.parallel()));
            } catch (RuntimeException | Error failure) {
                SourceTransactionBoundary.markRollbackOnly(failure);
                throw failure;
            }
            return;
        }
        var queryBaselines = com.servpp.service.repository.RepositoryParticipantSnapshots.checkpoint();
        var restores = com.servpp.service.ngr.LocalTx.mark();
        var modifiedProperties = com.servpp.service.runtime.PropertyChanges.checkpoint(queryBaselines.keySet());
        var manager = manager();
        TransactionContext context = new TransactionContext(plan.resourceModes(), manager.getQuantumJournalStore());
        LAST_CONTEXT.set(context);
        var tx = new ScenarioTx(context, Collections.synchronizedList(new ArrayList<>()), executionMode,
                Collections.synchronizedList(new ArrayList<>()), plan.parallel());
        CURRENT.set(tx);
        try {
            body.accept(tx);
            SourceTransactionBoundary.assertCommittable();
            validateQuantumBoundary(context);
            for (Entry entry : tx.executed) entry.commit(context);
            tx.commitQuantumBoundary();
            QuantumGraph.finishRings(context, true);
            if (parent != null && parent.mode == executionMode && joinable(executionMode))
                parent.undo.add(cause -> { tx.rollbackNested(cause); tx.rollback(cause); });
        } catch (RuntimeException | Error failure) {
            tx.rollbackNested(failure);
            try {
                restores.rewind(failure);
                tx.rollback(failure);
                QuantumGraph.finishRings(context, false);
            } finally {
                com.servpp.service.repository.RepositoryParticipantSnapshots.restore(queryBaselines);
                com.servpp.service.runtime.PropertyChanges.restoreCheckpoint(modifiedProperties);
            }
            throw failure;
        } finally {
            SettledBalances settled = context.getAttribute(SettledBalances.ATTRIBUTE);
            if (settled != null) settled.close();
            QuantumGraph.release(context);
            if (parent == null) CURRENT.remove(); else CURRENT.set(parent);
        }
    }

    private ScenarioTx withParallel(boolean parallelUpdates) {
        return parallelUpdates == parallel ? this : new ScenarioTx(context, executed, mode, undo, parallelUpdates);
    }

    // ------------------------------------------------------------------------------------------- calls

    /** A call of the block. */
    public void call(Call call) {
        if (call.has(ORDINARY_UPDATE)) settleLocalQuantum();
        executeEntry(entry(call));
    }

    /** Consecutive prepared updates: batched by the update scheduler when nothing quantum is pending, else one by one. */
    public void parallel(Call... calls) {
        for (int index = 0; index < calls.length;) {
            Call call = calls[index];
            if (call.has(ORDINARY_UPDATE)) settleLocalQuantum();
            if (!parallel || context.settledQuantumRecords() != 0
                    || CreatedQuantumPositions.hasPending(context) || !call.has(PREPARED)) {
                executeEntry(entry(call)); index++; continue;
            }
            var batch = new ArrayList<UpdateSchedulingProvider.Work>();
            while (index < calls.length && calls[index].has(PREPARED)) {
                Entry next = entry(calls[index]);
                Runnable prepare = next.call().prepare() == null ? () -> { } : next.call().prepare();
                batch.add(new UpdateSchedulingProvider.Work(next.call().arguments(), prepare,
                        () -> bindWorker(() -> executeEntry(next)), writtenRows(next.call())));
                index++;
            }
            UpdateScheduling.executePrepared(batch);
        }
    }

    /** A statement that is not a call, as a call of a staged block (no callee: resource "unknown", mode AT). */
    public static Call opaqueCall(Runnable statement) {
        return new Call(null, "unknown", TransactionMode.AT, 0, new Object[0], null, null, null, statement);
    }

    /** A statement of the block that is not a call (a branch, a failure handler, a checked body). */
    public void opaque(Runnable statement) {
        try {
            var bounds = QuantumInvocationBounds.current();
            if (QuantumInvocationBounds.hasLimits(bounds)
                    && !manager().getQuantumAccessAdapter().supportsInvocationBounds())
                throw new IllegalStateException("QUANTUM_INVOCATION_BOUNDS_UNSUPPORTED");
            QuantumInvocationBounds.execute(bounds, () -> {
                executed.add(new Entry(null, TransactionParticipant.noop("unknown")));
                statement.run();
            });
        } catch (RuntimeException | Error failure) {
            TransactionFailureHandling.recordOrigin(failure, "", "unknown", "EXECUTION");
            throw failure;
        }
    }

    private Entry entry(Call call) {
        Service service = call.service();
        TransactionParticipant participant;
        if (service instanceof TransactionalService transactional) {
            participant = com.servpp.service.runtime.GeneratedServiceEntry.hasHostedPushBinding(service)
                    ? TransactionParticipant.noop(call.resource()) : transactional.getTransactionParticipant();
            if (participant instanceof ArgumentAwareTransactionParticipant argumentAware) {
                Object[] arguments = transactionArguments(service, call);
                com.servpp.service.runtime.RoleArgumentBindings.during(call.roles(), () -> argumentAware.setArguments(arguments));
            }
        } else participant = TransactionParticipant.noop(call.resource());
        Entry entry = new Entry(call, participant);
        entry.begin(context);
        return entry;
    }

    private static Object[] transactionArguments(Service service, Call call) {
        Object[] arguments = call.arguments() == null ? new Object[0] : call.arguments();
        if (com.servpp.service.runtime.GeneratedServiceEntry.originalService(service) instanceof RoleAttaching roles)
            for (Object argument : arguments) roles.sppAttachRoles(argument);
        return arguments;
    }

    private void executeEntry(Entry entry) {
        try {
            executeEntryBody(entry);
        } catch (RuntimeException | Error failure) {
            TransactionFailureHandling.recordOrigin(failure,
                    entry.call().service() == null ? "" : entry.call().service().getName(), entry.call().resource(), "EXECUTION");
            throw failure;
        }
    }

    private void executeEntryBody(Entry entry) {
        Call call = entry.call();
        Service service = call.service();
        var bounds = call.callBounds();
        if (com.servpp.service.runtime.GeneratedServiceEntry.hasHostedPushBinding(service)) {
            QuantumInvocationBounds.execute(bounds, call.body());
            return;
        }
        if (QuantumInvocationBounds.hasLimits(bounds)) {
            if (!manager().getQuantumAccessAdapter().supportsInvocationBounds())
                throw new IllegalStateException("QUANTUM_INVOCATION_BOUNDS_UNSUPPORTED");
        }
        QuantumInvocationBounds.execute(bounds, () -> {
            entry.beforeExecute(context);
            executed.add(entry);
            com.servpp.service.runtime.ScheduledServices.managedCall(service, call.body());
            entry.afterExecute(context);
            if (service instanceof QuantumConstraintProvider constraints)
                constraints.validateQuantumConstraints(transactionArguments(service, call));
        });
        if (service instanceof com.servpp.service.runtime.ScheduledServices schedules)
            schedules.runScheduledServices(transactionArguments(service, call));
    }

    /** Stored rows the update writes, so a delete and a re-insert of the same row are never run in parallel. */
    static java.util.Set<String> writtenRows(Call call) {
        if (call.service() instanceof com.servpp.service.repository.RepositoryWriteRuleProvider writer)
            return writer.repositoryFootprint(call.arguments());
        return java.util.Set.of();
    }

    private Runnable bindWorker(Runnable action) {
        ScenarioTx tx = this;
        var last = LAST_CONTEXT.get();
        var declared = DeclaredTransactionContext.currentMode();
        var header = com.servpp.service.runtime.InvocationContext.current();
        Integer depth = PLAN_DEPTH.get();
        var manager = MANAGER.get();
        boolean initialization = com.servpp.service.runtime.DatabaseInitializationContext.isActive();
        Runnable inherited = () -> {
            var previousTx = CURRENT.get(); var previousLast = LAST_CONTEXT.get(); var previousDepth = PLAN_DEPTH.get();
            var previousManager = MANAGER.get();
            CURRENT.set(tx); LAST_CONTEXT.set(last);
            if (manager == null) MANAGER.remove(); else MANAGER.set(manager);
            if (depth == null) PLAN_DEPTH.remove(); else PLAN_DEPTH.set(depth);
            Runnable run = () -> DeclaredTransactionContext.execute(declared, () ->
                    com.servpp.service.runtime.InvocationContext.with(header, () -> { action.run(); return null; }));
            try { if (initialization) com.servpp.service.runtime.DatabaseInitializationContext.execute(run); else run.run(); }
            finally {
                if (previousTx == null) CURRENT.remove(); else CURRENT.set(previousTx);
                if (previousLast == null) LAST_CONTEXT.remove(); else LAST_CONTEXT.set(previousLast);
                if (previousDepth == null) PLAN_DEPTH.remove(); else PLAN_DEPTH.set(previousDepth);
                if (previousManager == null) MANAGER.remove(); else MANAGER.set(previousManager);
            }
        };
        return JdbcTransactionScope.bindWorker(SourceTransactionBoundary.bind(
                com.servpp.service.repository.CurrentObjectContext.bind(
                com.servpp.service.runtime.ParticipantIdentity.bind(
                com.servpp.service.runtime.ExampleServiceFaults.bind(com.servpp.service.runtime.ExampleJdbcFaults.bind(
                com.servpp.service.runtime.ScheduledServices.bindWorker(inherited)))))));
    }

    private static void validateQuantumBoundary(TransactionContext context) {
        CreatedQuantumPositions.requireInserted(context);
        QuantumEntanglementBoundary boundary = context.getQuantumEntanglementBoundary();
        if (boundary != null) boundary.validateConservation();
    }

    private void settleLocalQuantum() {
        if (CreatedQuantumPositions.hasPending(context)) return;
        var adapter = manager().getQuantumAccessAdapter();
        if (DeclaredTransactionContext.currentMode() != TransactionMode.LOCAL
                || !(context.getQuantumJournalStore() instanceof JdbcQuantumJournalStore jdbc)
                || adapter.getClass() != SettlementQuantumAccessAdapter.class
                || !(((SettlementQuantumAccessAdapter) adapter).getService() instanceof JournalQuantumSettlement journal)
                || journal.getJournalStore() != jdbc) return;
        QuantumEntanglementBoundary boundary = context.getQuantumEntanglementBoundary();
        if (boundary == null || boundary.recordCount() == context.settledQuantumRecords()) return;
        SourceTransactionBoundary.assertCommittable();
        settleQuantum(boundary, () -> jdbc.settlePending(context, boundary));
    }

    private void commitQuantumBoundary() {
        QuantumEntanglementBoundary boundary = context.getQuantumEntanglementBoundary();
        // A LOCAL transaction entered without the quantum access scope must stay quantum-free when the journal is
        // JDBC-backed: settling would use a connection outside the repository transaction.
        if (boundary != null && boundary.recordCount() > 0 && DeclaredTransactionContext.currentMode() == TransactionMode.LOCAL
                && context.getQuantumJournalStore() instanceof JdbcQuantumJournalStore jdbc
                && JdbcTransactionScope.currentConnection(jdbc.getDataSource()).isEmpty()) {
            var failure = new IllegalStateException("LOCAL_TRANSACTION_REQUIRES_SHARED_JDBC_RESOURCE");
            SourceTransactionBoundary.markRollbackOnly(failure);
            throw failure;
        }
        var adapter = manager().getQuantumAccessAdapter();
        if (boundary != null) settleQuantum(boundary, () -> adapter.commit(context, boundary));
    }

    private void settleQuantum(QuantumEntanglementBoundary boundary, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException | Error failure) {
            String rejectedAttribute = failure instanceof FailureReasonProvider details ? details.getFailureAttribute() : null;
            List<String> candidates = new ArrayList<>();
            if (tracked != null) synchronized (tracked) {
                for (Service service : tracked) {
                    if (rejectedAttribute != null && !(service instanceof com.servpp.service.runtime.QuantumServiceMetadataProvider metadata
                            && metadata.getQuantumAttributeIds().contains(rejectedAttribute))) continue;
                    if (!candidates.contains(service.getName())) candidates.add(service.getName());
                }
            }
            synchronized (executed) {
                for (Entry entry : executed) {
                    Call call = entry.call();
                    if (call == null || call.service() == null) continue;
                    boolean quantum = call.has(QUANTUM_UPDATE)
                            || call.service() instanceof com.servpp.service.runtime.QuantumServiceMetadataProvider metadata
                                && !metadata.getQuantumAttributeIds().isEmpty()
                            || QuantumInvocationBounds.hasLimits(call.callBounds());
                    if (!quantum) continue;
                    if (rejectedAttribute != null && !(call.service() instanceof com.servpp.service.runtime.QuantumServiceMetadataProvider metadata
                            && metadata.getQuantumAttributeIds().contains(rejectedAttribute))) continue;
                    if (!candidates.contains(call.service().getName())) candidates.add(call.service().getName());
                }
            }
            TransactionFailureHandling.recordOrigin(failure, candidates.size() == 1 ? candidates.get(0) : "",
                    String.join(",", boundary.getResourceIds()), "QUANTUM_SETTLEMENT");
            throw failure;
        }
    }

    private void rollbackNested(Throwable cause) {
        for (int i = undo.size() - 1; i >= 0; i--) {
            try { undo.get(i).accept(cause); }
            catch (RuntimeException | Error failure) { if (failure != cause) cause.addSuppressed(failure); }
        }
    }

    private void rollback(Throwable cause) {
        for (int i = executed.size() - 1; i >= 0; i--) {
            try {
                executed.get(i).rollback(context, cause);
            } catch (RuntimeException | Error rollbackFailure) {
                TransactionOutcomes.record(cause, TransactionOutcomes.Outcome.UNKNOWN);
                if (rollbackFailure != cause) cause.addSuppressed(rollbackFailure);
            }
        }
        try {
            QuantumEntanglementBoundary boundary = context.getQuantumEntanglementBoundary();
            if (boundary != null) manager().getQuantumAccessAdapter().rollback(context, boundary);
        } catch (RuntimeException | Error rollbackFailure) {
            TransactionOutcomes.record(cause, TransactionOutcomes.Outcome.UNKNOWN);
            if (rollbackFailure != cause) cause.addSuppressed(rollbackFailure);
        }
    }
}
