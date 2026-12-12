package com.servpp.service.transaction;

import com.servpp.service.scenario.*;
import com.servpp.service.runtime.*;
import java.util.*;

/** Runs homogeneous source transactions and plans recovery for independently committed stages. */
public final class SourceTransactionPlan {
    private record Stage(TransactionMode mode, List<IExecutor> calls) { }
    private record Committed(Stage stage, String quantumPayload, TransactionContext context,
                             List<SourceSagaCompensation.Call> compensation) { }
    private static final ThreadLocal<Integer> DEPTH = ThreadLocal.withInitial(() -> 0);
    static boolean isActive() { return DEPTH.get() > 0; }
    private SourceTransactionPlan() { }
    static Runnable bind(Runnable action) {
        int depth = DEPTH.get();
        boolean initialization = DatabaseInitializationContext.isActive();
        return () -> {
            int previous = DEPTH.get(); DEPTH.set(depth);
            try { if (initialization) DatabaseInitializationContext.execute(action); else action.run(); }
            finally { if (previous == 0) DEPTH.remove(); else DEPTH.set(previous); }
        };
    }
    private static boolean quantum(IExecutor call) {
        return call.isQuantumUpdate() || call.getService() instanceof QuantumServiceMetadataProvider metadata
                && !metadata.getQuantumAttributeIds().isEmpty();
    }

    public static void execute(ITransactionGroup boundary) {
        int previous = DEPTH.get(); DEPTH.set(previous + 1);
        try { executePlan(boundary); }
        finally { if (previous == 0) DEPTH.remove(); else DEPTH.set(previous); }
    }
    private static void executePlan(ITransactionGroup boundary) {
        if (boundary.getPropagation() == TransactionPropagation.NESTED)
            throw new IllegalStateException("TRANSACTION_PLAN_NESTED_UNSUPPORTED");
        List<IExecutor> calls = new ArrayList<>(); flatten(boundary.getServices(),calls);
        boolean parallelUpdates = boundary.parallelOrdinaryUpdates();
        Set<TransactionMode> modes = new LinkedHashSet<>();
        for (IExecutor call : calls)
            if (!(call instanceof ITransactionGroup) && call.getService() != null && isUpdate(call))
                modes.add(mode(call));
        if (boundary.getDeclaredTransactionMode() != null)
            modes.add(boundary.getDeclaredTransactionMode());
        boolean independent = calls.stream().anyMatch(call -> call instanceof ITransactionGroup);
        if (modes.size() <= 1 && !modes.contains(TransactionMode.SAGA)
                && (!independent || modes.isEmpty() || (modes.contains(TransactionMode.AT) || modes.contains(TransactionMode.LOCAL)))) {
            TransactionMode mode = modes.isEmpty() ? TransactionMode.AT : modes.iterator().next();
            // LOCAL calls can consume writes made earlier in the same JDBC transaction.
            var planned = parallelUpdates && mode != TransactionMode.LOCAL ? UpdateScheduling.order(calls) : calls;
            SourceTransactionBoundary.execute(boundary.getPropagation(),mode,
                    () -> DefaultTransactionManager.getInstance().execute(planned,parallelUpdates));
            return;
        }
        var planned = parallelUpdates ? UpdateScheduling.order(calls) : calls;
        if (preparationEnd(planned) < 0) captureStageBounds(planned);
        SourceTransactionBoundary.execute(boundary.getPropagation(),TransactionMode.SAGA, () -> {
            // Startup preparation has missing-only retry semantics, not business compensation.
            if (DatabaseInitializationContext.isActive()) executeSaga(planned, parallelUpdates);
            else SagaTransactionGroupManager.executeSourceStages(boundary.getSourceTransactionId(), () -> sourceStages(planned),
                    () -> executeSaga(planned, parallelUpdates));
        });
    }

    private static void captureStageBounds(List<IExecutor> calls) {
        // Capture caller intervals before the independently committed stages change participants.
        for (int index = 0; index < calls.size(); index++) {
            IExecutor original = calls.get(index);
            if (original instanceof ITransactionGroup || mode(original) != TransactionMode.QUANTUM) continue;
            var bounds = List.copyOf(original.getQuantumBounds());
            calls.set(index, new IExecutor() {
                public com.servpp.service.Service getService() { return original.getService(); }
                public List<com.servpp.service.Service> getRepositoryScopeServices() { return original.getRepositoryScopeServices(); }
                public Object[] getArguments() { return original.getArguments(); }
                public List<QuantumInvocationBounds.Bound> getQuantumBounds() { return bounds; }
                public TransactionMode getTransactionModeHint() { return original.getTransactionModeHint(); }
                public boolean isQuantumUpdate() { return original.isQuantumUpdate(); }
                public boolean isPreparedOrdinaryUpdate() { return original.isPreparedOrdinaryUpdate(); }
                public void prepareForParallelExecution() { original.prepareForParallelExecution(); }
                public void execute() { original.execute(); }
            });
        }
    }

    private static List<SourceSagaStage> sourceStages(List<IExecutor> calls) {
        return stages(calls).stream().map(stage -> (SourceSagaStage)new SourceSagaStage() {
            private String quantumBoundary = "";
            private volatile Committed committed;
            public com.servpp.service.Service getService() { return null; }
            public boolean isIrreversible() {
                return !isIndependentBoundary() && !stage.calls().isEmpty() && stage.calls().stream().allMatch(call ->
                        SourceSagaCompensation.isIrreversible(call.getService()));
            }
            public void compensate() {
                if (isIndependentBoundary() || isIrreversible()) return;
                var done = committed;
                if (done == null) throw new IllegalStateException("SOURCE_SAGA_STAGE_NOT_COMMITTED");
                reverse(done);
            }
            public String compensationEvidence() {
                var done = committed;
                return done == null || isIndependentBoundary() ? "" : evidenceOf(done);
            }
            public TransactionMode getStageMode() { return stage.mode(); }
            public List<IExecutor> getStageCalls() { return List.copyOf(stage.calls()); }
            public boolean isIndependentBoundary() { return stage.calls().get(0) instanceof ITransactionGroup; }
            public String getCommittedQuantumBoundary() { return quantumBoundary; }
            public void execute() {
                if (isIndependentBoundary()) SourceTransactionBoundary.executeIndependent(stage.calls().get(0)::execute);
                else {
                    var completed = new ArrayList<Committed>();
                    executeStage(stage, completed, false);
                    committed = completed.get(0);
                    quantumBoundary = Objects.toString(completed.get(0).quantumPayload(), "");
                }
            }
        }).toList();
    }
    private static void flatten(IExecutor[] calls, List<IExecutor> result) {
        for (IExecutor call : calls) {
            if (call instanceof ITransactionGroup nested && nested.getPropagation() == TransactionPropagation.REQUIRED)
                flatten(nested.getServices(),result);
            else result.add(call);
        }
    }
    private static boolean isUpdate(IExecutor call) {
        return quantum(call) || !(call.getService() instanceof GeneratedServiceKindProvider kind)
                || kind.getGeneratedServiceKind() == GeneratedServiceKind.ATOMIC_UPDATE;
    }
    private static TransactionMode mode(IExecutor call) {
        if (call.getTransactionModeHint() != null) return call.getTransactionModeHint();
        // An external update commits on its own system: it is always a separate saga stage.
        if (call.getService() instanceof ScopeMetadataProvider scope && !scope.isLocalScope() && isUpdate(call)
                && !(call.getService() instanceof GeneratedServiceKindProvider kind
                    && kind.getGeneratedServiceKind() != GeneratedServiceKind.ATOMIC_UPDATE)) return TransactionMode.SAGA;
        if (call.getService() instanceof GeneratedServiceKindProvider kind
                && kind.getGeneratedServiceKind() != GeneratedServiceKind.ATOMIC_UPDATE && !quantum(call)) return TransactionMode.AT;
        return call.getService() instanceof TransactionalService service ? service.getTransactionMode() : TransactionMode.AT;
    }
    private static List<Stage> stages(List<IExecutor> calls) {
        var result = new ArrayList<Stage>();
        int start = 0;
        for (int i = 0; i < calls.size(); i++) {
            var call = calls.get(i);
            if (quantum(call) || calculation(call) || call.isPreparedOrdinaryUpdate()) continue;
            appendPreparedStages(calls.subList(start, i), result);
            result.add(new Stage(mode(call), List.of(call)));
            start = i + 1;
        }
        appendPreparedStages(calls.subList(start, calls.size()), result);
        return result;
    }

    private static void appendPreparedStages(List<IExecutor> calls, List<Stage> stages) {
        int end = preparationEnd(calls);
        if (end < 0) {
            stages.addAll(ordinaryStages(calls));
            return;
        }
        // Keep calculations and transfers in program order inside one settlement.
        // Evaluate bounds at the call, after any calculation supplying its endpoints.
        var settlement = new ArrayList<IExecutor>();
        var remaining = new ArrayList<IExecutor>();
        for (int i = 0; i < calls.size(); i++) {
            IExecutor call = calls.get(i);
            if (i <= end && (quantum(call) || calculation(call))) settlement.add(call);
            else remaining.add(call);
        }
        stages.add(new Stage(TransactionMode.QUANTUM, settlement));
        stages.addAll(ordinaryStages(remaining));
    }

    private static boolean calculation(IExecutor call) {
        return call.getService() instanceof GeneratedServiceKindProvider kind
                && kind.getGeneratedServiceKind() == GeneratedServiceKind.ATOMIC_CALCULATE;
    }

    private static int preparationEnd(List<IExecutor> calls) {
        boolean preparation = false;
        int last = -1;
        for (int i = 0; i < calls.size(); i++) {
            var call = calls.get(i);
            if (calculation(call)) preparation = true;
            else if (quantum(call) && preparation) last = i;
        }
        return last;
    }

    private static List<Stage> ordinaryStages(List<IExecutor> calls) {
        List<Stage> result = new ArrayList<>();
        List<IExecutor> ready = new ArrayList<>();
        for (IExecutor call : calls) {
            if (call.isPreparedOrdinaryUpdate() || quantum(call)) ready.add(call);
            else {
                result.addAll(readyStages(ready)); ready.clear();
                result.add(new Stage(mode(call), List.of(call)));
            }
        }
        result.addAll(readyStages(ready));
        return result;
    }

    private static List<Stage> readyStages(List<IExecutor> calls) {
        Map<TransactionMode,List<IExecutor>> groups = new LinkedHashMap<>();
        TransactionMode calculationMode = calls.stream().filter(SourceTransactionPlan::isUpdate).map(SourceTransactionPlan::mode)
                .filter(mode -> mode != TransactionMode.QUANTUM).findFirst().orElse(TransactionMode.QUANTUM);
        for (IExecutor call : calls) groups.computeIfAbsent(isUpdate(call) ? mode(call) : calculationMode,ignored -> new ArrayList<>()).add(call);
        List<Stage> stages = new ArrayList<>();
        if (groups.containsKey(TransactionMode.QUANTUM)) stages.add(new Stage(TransactionMode.QUANTUM,groups.remove(TransactionMode.QUANTUM)));
        for (var group : groups.entrySet()) {
            if (group.getKey() == TransactionMode.SAGA) {
                // A logical resource name or remote peer does not prove a shared local transaction.
                var local = new IdentityHashMap<Object, List<IExecutor>>();
                for (IExecutor node : group.getValue()) {
                    Object resource = com.servpp.service.repository.RepositoryWriteRuleProvider.transactionResource(node.getService());
                    List<IExecutor> members = resource == null ? null : local.get(resource);
                    if (members == null) {
                        members = new ArrayList<>();
                        if (resource != null) local.put(resource, members);
                        stages.add(new Stage(TransactionMode.SAGA, members));
                    }
                    members.add(node);
                }
            }
            else stages.add(new Stage(group.getKey(),group.getValue()));
        }
        return stages;
    }
    private static void executeSaga(List<IExecutor> calls, boolean parallelUpdates) {
        List<Committed> completed = Collections.synchronizedList(new ArrayList<>());
        List<IExecutor> segment = new ArrayList<>();
        try {
            for (IExecutor call : calls) {
                if (call instanceof ITransactionGroup nested) {
                    executeStages(segment,completed,parallelUpdates); segment.clear();
                    // An independent boundary is not enlisted in outer recovery.
                    SourceTransactionBoundary.executeIndependent(nested::execute);
                } else segment.add(call);
            }
            executeStages(segment,completed,parallelUpdates);
        } catch (RuntimeException | Error failure) {
            // Startup seeds are technical preparation, not completed business trades.
            // Preserve completed seed stages for a missing-only retry before readiness.
            if (DatabaseInitializationContext.isActive()) throw failure;
            if (TransactionOutcomes.outcome(failure) == TransactionOutcomes.Outcome.UNKNOWN) throw failure;
            for (int index = completed.size()-1; index >= 0; index--) {
                Committed committed = completed.get(index);
                try {
                    reverse(committed);
                    SagaLogManager.appendCurrentTrace("sourceTransactionPlan","REVERSED",committed.stage().mode().name());
                } catch (RuntimeException | Error recovery) {
                    if (recovery != failure) failure.addSuppressed(recovery);
                    TransactionOutcomes.record(failure,TransactionOutcomes.Outcome.UNKNOWN);
                    SagaLogManager.appendCurrentTrace("sourceTransactionPlan","RECOVERY_REQUIRED",recovery.getMessage(),committed.quantumPayload());
                }
            }
            if (!completed.isEmpty() && TransactionOutcomes.outcome(failure) != TransactionOutcomes.Outcome.UNKNOWN)
                TransactionFailureHandling.recordReversed(failure);
            // Nothing of this boundary committed before the failing stage: a refusal is a clean rollback in every
            // deployment mode (LOCAL reports it through the JDBC rollback, a service-settled quantum stage has none).
            if (completed.isEmpty() && TransactionOutcomes.outcome(failure) == TransactionOutcomes.Outcome.UNREPORTED)
                TransactionOutcomes.record(failure, TransactionOutcomes.Outcome.ROLLED_BACK);
            throw failure;
        }
    }

    private static void reverse(Committed committed) {
        TransactionOutcomes.observeIndependent(() -> {
            if (committed.stage().mode() == TransactionMode.QUANTUM) {
                if (committed.quantumPayload() == null) throw new IllegalStateException("QUANTUM_REVERSAL_EVIDENCE_REQUIRED");
                DefaultTransactionManager.getInstance().reverseCommittedQuantumBoundary(committed.quantumPayload(),committed.context());
            } else SourceSagaCompensation.compensate(
                    SourceSagaCompensation.localResourceStage(committed.stage().mode(), committed.stage().calls()),
                    committed.compensation());
        });
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper EVIDENCE = new com.fasterxml.jackson.databind.ObjectMapper();

    private static String evidenceOf(Committed committed) {
        var node = EVIDENCE.createObjectNode();
        node.put("version", 1);
        node.put("mode", committed.stage().mode().name());
        node.put("atomicLocal", SourceSagaCompensation.localResourceStage(committed.stage().mode(), committed.stage().calls()));
        if (committed.quantumPayload() != null) node.put("quantum", committed.quantumPayload());
        var calls = node.putArray("calls");
        for (var call : committed.compensation()) {
            var item = calls.addObject();
            item.put("service", call.service());
            var local = item.putArray("local"); call.local().forEach(local::add);
            var remote = item.putArray("remote"); call.remote().forEach(remote::add);
            item.put("arguments", TccRecoveryPayloadCodec.encode(call.arguments()));
        }
        return node.toString();
    }

    /** Compensates a stage that committed in another process (or before a crash) from its persisted evidence. */
    static void compensateFromEvidence(String evidence) {
        if (evidence == null || evidence.isBlank()) throw new IllegalStateException("SOURCE_SAGA_EVIDENCE_REQUIRED");
        try {
            var node = EVIDENCE.readTree(evidence);
            String mode = node.path("mode").asText();
            TransactionOutcomes.observeIndependent(() -> {
                if (TransactionMode.QUANTUM.name().equals(mode)) {
                    if (!node.hasNonNull("quantum")) throw new IllegalStateException("QUANTUM_REVERSAL_EVIDENCE_REQUIRED");
                    DefaultTransactionManager.getInstance().reverseCommittedQuantumBoundary(node.get("quantum").asText(), null);
                    return;
                }
                var calls = new ArrayList<SourceSagaCompensation.Call>();
                for (var item : node.path("calls")) {
                    var local = new ArrayList<String>(); item.path("local").forEach(name -> local.add(name.asText()));
                    var remote = new ArrayList<String>(); item.path("remote").forEach(name -> remote.add(name.asText()));
                    calls.add(new SourceSagaCompensation.Call(item.path("service").asText(), local, remote,
                            TccRecoveryPayloadCodec.decode(item.path("arguments").asText())));
                }
                SourceSagaCompensation.compensate(node.path("atomicLocal").asBoolean(), calls);
            });
        } catch (java.io.IOException unreadable) {
            throw new IllegalStateException("SOURCE_SAGA_EVIDENCE_UNREADABLE", unreadable);
        }
    }
    private static void executeStages(List<IExecutor> calls, List<Committed> completed, boolean parallelUpdates) {
        var plan = stages(calls);
        for (int index = 0; index < plan.size();) {
            Stage stage = plan.get(index);
            if (!parallelUpdates || stage.mode() != TransactionMode.SAGA || !stage.calls().stream().allMatch(IExecutor::isPreparedOrdinaryUpdate)) {
                executeStage(stage, completed, parallelUpdates); index++; continue;
            }
            var batch = new ArrayList<Stage>();
            while (index < plan.size() && plan.get(index).mode() == TransactionMode.SAGA
                    && plan.get(index).calls().stream().allMatch(IExecutor::isPreparedOrdinaryUpdate)) {
                Stage next = plan.get(index);
                batch.add(next); index++;
            }
            var header = InvocationContext.current();
            var tasks = new ArrayList<UpdateSchedulingProvider.Work>();
            for (var next : batch) tasks.add(new UpdateSchedulingProvider.Work(
                    next.calls().stream().map(IExecutor::getArguments).filter(Objects::nonNull).flatMap(Arrays::stream).toArray(),
                    () -> next.calls().forEach(IExecutor::prepareForParallelExecution),
                    () -> bind(ParticipantIdentity.bind(ExampleServiceFaults.bind(ExampleJdbcFaults.bind(
                    com.servpp.service.repository.CurrentObjectContext.bind(() -> InvocationContext.with(header, () -> {
                        executeStage(next, completed, false); return null;
                    })))))),
                    // The stored rows the stage writes: distinct argument objects may still write one row.
                    next.calls().stream().flatMap(call -> DefaultTransactionManager.writtenRows(call).stream())
                            .collect(java.util.stream.Collectors.toSet())));
            UpdateScheduling.executePrepared(tasks);

        }
    }
    private static void executeStage(Stage stage, List<Committed> completed, boolean parallelUpdates) {
        String[] evidence = {null}; TransactionContext[] context = {null};
        SourceTransactionBoundary.executeStage(stage.mode(), () -> {
            // Local members share one owner transaction; independent stages may run in parallel.
            Runnable action = () -> DefaultTransactionManager.getInstance().execute(stage.calls(),
                    stage.mode() == TransactionMode.SAGA ? false : parallelUpdates);
            if (stage.mode() == TransactionMode.SAGA)
                com.servpp.service.repository.RepositoryWriteRuleProvider.executeInRepositoryScope(stage.calls().get(0).getService(), action);
            else action.run();
            context[0] = DefaultTransactionManager.getLastContext();
            evidence[0] = DefaultTransactionManager.getInstance().committedQuantumBoundaryPayload().orElse(null);
        });
        final List<SourceSagaCompensation.Call> recovery;
        try {
            recovery = stage.mode() == TransactionMode.QUANTUM ? List.of()
                    : SourceSagaCompensation.calls(stage.calls()).stream().map(call ->
                            new SourceSagaCompensation.Call(call.service(), call.local(), call.remote(),
                                    ParticipantCopies.copy(call.arguments()))).toList();
        } catch (RuntimeException failure) {
            TransactionOutcomes.record(failure, TransactionOutcomes.Outcome.UNKNOWN);
            throw failure;
        }
        completed.add(new Committed(stage,evidence[0],context[0], recovery));
        SagaLogManager.appendCurrentTrace("sourceTransactionPlan","STAGE_COMMITTED",stage.mode().name(),evidence[0]);
    }
}
