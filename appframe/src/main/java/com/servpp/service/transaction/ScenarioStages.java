package com.servpp.service.transaction;

import com.servpp.service.Service;
import com.servpp.service.runtime.DatabaseInitializationContext;
import com.servpp.service.runtime.ExampleJdbcFaults;
import com.servpp.service.runtime.ExampleServiceFaults;
import com.servpp.service.runtime.InvocationContext;
import com.servpp.service.runtime.ParticipantCopies;
import com.servpp.service.runtime.ParticipantIdentity;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;

/**
 * A source transaction block whose calls use more than one transaction mode (NGR S2). The generator splits it into
 * stages at generation time (ready updates grouped by mode with the quantum stage first, every other call a stage of
 * its own, independent nested blocks in between); each stage commits on its own and a later failure reverses the
 * committed stages in reverse order: quantum by reverse transfers, local work through its compensation calls.
 */
public final class ScenarioStages {
    /**
     * One generated stage: its mode, whether it may move quantum, the repository scopes it opens and its calls; or an
     * independent nested block ({@code independent} non-null), which commits on its own and is not reversed.
     */
    public record Stage(TransactionMode mode, boolean quantum, Service[] scopes, ScenarioTx.Call[] calls, Runnable independent) {
        public static Stage independent(Runnable block) { return new Stage(null, false, new Service[0], new ScenarioTx.Call[0], block); }
        boolean prepared() {
            for (var call : calls) if (!call.has(ScenarioTx.PREPARED)) return false;
            return true;
        }
    }

    private record Committed(Stage stage, String quantumPayload, TransactionContext context,
                             List<SourceSagaCompensation.Call> compensation) { }

    private ScenarioStages() { }

    /** Runs the staged block: {@code parallel} batches stages of prepared local updates. */
    public static void run(TransactionPropagation propagation, boolean parallel, Object[] objects, Stage... stages) {
        TransactionOutcomes.observe(() -> com.servpp.service.repository.CurrentObjectContext.withObjects(objects, () -> {
            ScenarioTx.enterPlan(() -> {
                if (propagation == TransactionPropagation.NESTED)
                    throw new IllegalStateException("TRANSACTION_PLAN_NESTED_UNSUPPORTED");
                List<Stage> planned = captureStageBounds(stages);
                SourceTransactionBoundary.execute(propagation, TransactionMode.SAGA, () -> {
                    // Startup preparation has missing-only retry semantics, not business compensation.
                    if (!DatabaseInitializationContext.isActive() && !SagaTransactionGroupManager.usesDefaultCoordinator())
                        throw new IllegalStateException("SOURCE_SAGA_COORDINATOR_UNSUPPORTED");
                    executeSaga(planned, parallel);
                });
            });
            return null;
        }));
    }

    private static List<Stage> captureStageBounds(Stage[] stages) {
        // Capture caller intervals before the independently committed stages change participants.
        List<Stage> result = new ArrayList<>();
        for (Stage stage : stages) {
            if (stage.independent() != null || stage.mode() != TransactionMode.QUANTUM) { result.add(stage); continue; }
            var calls = new ScenarioTx.Call[stage.calls().length];
            for (int i = 0; i < calls.length; i++) {
                var call = stage.calls()[i];
                calls[i] = new ScenarioTx.Call(call.service(), call.resource(), call.mode(), call.flags(), call.arguments(),
                        List.copyOf(call.callBounds()), call.roles(), call.prepare(), call.body());
            }
            result.add(new Stage(stage.mode(), stage.quantum(), stage.scopes(), calls, null));
        }
        return result;
    }

    /** A SAGA stage of several local updates commits once per physical transaction resource. */
    private static List<Stage> byResource(Stage stage) {
        if (stage.mode() != TransactionMode.SAGA || stage.calls().length < 2) return List.of(stage);
        List<Stage> result = new ArrayList<>();
        var local = new IdentityHashMap<Object, List<Integer>>();
        List<List<Integer>> groups = new ArrayList<>();
        for (int i = 0; i < stage.calls().length; i++) {
            Object resource = com.servpp.service.repository.RepositoryWriteRuleProvider.transactionResource(stage.calls()[i].service());
            List<Integer> members = resource == null ? null : local.get(resource);
            if (members == null) {
                members = new ArrayList<>();
                if (resource != null) local.put(resource, members);
                groups.add(members);
            }
            members.add(i);
        }
        for (var group : groups) {
            var calls = new ScenarioTx.Call[group.size()];
            var scopes = new ArrayList<Service>();
            for (int i = 0; i < calls.length; i++) {
                calls[i] = stage.calls()[group.get(i)];
                scopes.add(calls[i].service());
            }
            result.add(new Stage(stage.mode(), stage.quantum(), scopes.toArray(Service[]::new), calls, null));
        }
        return result;
    }

    private static void executeSaga(List<Stage> stages, boolean parallel) {
        List<Committed> completed = Collections.synchronizedList(new ArrayList<>());
        List<Stage> segment = new ArrayList<>();
        try {
            for (Stage stage : stages) {
                if (stage.independent() != null) {
                    executeStages(segment, completed, parallel); segment.clear();
                    // An independent boundary is not enlisted in outer recovery.
                    SourceTransactionBoundary.executeIndependent(stage.independent());
                } else segment.addAll(byResource(stage));
            }
            executeStages(segment, completed, parallel);
        } catch (RuntimeException | Error failure) {
            // Startup seeds are technical preparation, not completed business trades.
            // Preserve completed seed stages for a missing-only retry before readiness.
            if (DatabaseInitializationContext.isActive()) throw failure;
            if (TransactionOutcomes.outcome(failure) == TransactionOutcomes.Outcome.UNKNOWN) throw failure;
            for (int index = completed.size() - 1; index >= 0; index--) {
                Committed committed = completed.get(index);
                try {
                    reverse(committed);
                    SagaLogManager.appendCurrentTrace("sourceTransactionPlan", "REVERSED", committed.stage().mode().name());
                } catch (RuntimeException | Error recovery) {
                    if (recovery != failure) failure.addSuppressed(recovery);
                    TransactionOutcomes.record(failure, TransactionOutcomes.Outcome.UNKNOWN);
                    SagaLogManager.appendCurrentTrace("sourceTransactionPlan", "RECOVERY_REQUIRED", recovery.getMessage(), committed.quantumPayload());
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
                ScenarioTx.manager().reverseCommittedQuantumBoundary(committed.quantumPayload(), committed.context());
            } else SourceSagaCompensation.compensate(localResourceStage(committed.stage()), committed.compensation());
        });
    }

    private static boolean localResourceStage(Stage stage) {
        return stage.mode() == TransactionMode.SAGA && stage.calls().length > 0
                && com.servpp.service.repository.RepositoryWriteRuleProvider.transactionResource(stage.calls()[0].service()) != null;
    }

    private static void executeStages(List<Stage> plan, List<Committed> completed, boolean parallel) {
        for (int index = 0; index < plan.size();) {
            Stage stage = plan.get(index);
            if (!parallel || stage.mode() != TransactionMode.SAGA || !stage.prepared()) {
                executeStage(stage, completed, parallel); index++; continue;
            }
            var batch = new ArrayList<Stage>();
            while (index < plan.size() && plan.get(index).mode() == TransactionMode.SAGA && plan.get(index).prepared())
                batch.add(plan.get(index++));
            var header = InvocationContext.current();
            var tasks = new ArrayList<UpdateSchedulingProvider.Work>();
            for (var next : batch) tasks.add(new UpdateSchedulingProvider.Work(
                    Arrays.stream(next.calls()).map(ScenarioTx.Call::arguments).filter(Objects::nonNull).flatMap(Arrays::stream).toArray(),
                    () -> { for (var call : next.calls()) if (call.prepare() != null) call.prepare().run(); },
                    () -> ScenarioTx.bindPlan(ParticipantIdentity.bind(ExampleServiceFaults.bind(ExampleJdbcFaults.bind(
                            com.servpp.service.repository.CurrentObjectContext.bind(() -> InvocationContext.with(header, () -> {
                                executeStage(next, completed, false); return null;
                            })))))),
                    // The stored rows the stage writes: distinct argument objects may still write one row.
                    Arrays.stream(next.calls()).flatMap(call -> ScenarioTx.writtenRows(call).stream())
                            .collect(java.util.stream.Collectors.toSet())));
            UpdateScheduling.executePrepared(tasks);
        }
    }

    private static void executeStage(Stage stage, List<Committed> completed, boolean parallel) {
        String[] evidence = {null}; TransactionContext[] context = {null};
        SourceTransactionBoundary.executeStage(stage.mode(), () -> {
            // Local members share one owner transaction; independent stages may run in parallel.
            Runnable action = () -> ScenarioTx.executePlanned(stage.mode() == TransactionMode.SAGA ? false : parallel,
                    stage.quantum(), stage.scopes(), stage.calls());
            if (stage.mode() == TransactionMode.SAGA)
                com.servpp.service.repository.RepositoryWriteRuleProvider.executeInRepositoryScope(stage.calls()[0].service(), action);
            else action.run();
            context[0] = ScenarioTx.lastContext();
            evidence[0] = ScenarioTx.manager().committedQuantumBoundaryPayload().orElse(null);
        });
        final List<SourceSagaCompensation.Call> recovery;
        try {
            recovery = stage.mode() == TransactionMode.QUANTUM ? List.of() : compensation(stage.calls());
        } catch (RuntimeException failure) {
            TransactionOutcomes.record(failure, TransactionOutcomes.Outcome.UNKNOWN);
            throw failure;
        }
        completed.add(new Committed(stage, evidence[0], context[0], recovery));
        SagaLogManager.appendCurrentTrace("sourceTransactionPlan", "STAGE_COMMITTED", stage.mode().name(), evidence[0]);
    }

    private static List<SourceSagaCompensation.Call> compensation(ScenarioTx.Call[] calls) {
        var result = new ArrayList<SourceSagaCompensation.Call>();
        for (var call : calls) {
            Service service = call.service();
            if (service == null || service instanceof com.servpp.service.runtime.GeneratedServiceKindProvider kind
                    && kind.getGeneratedServiceKind() != com.servpp.service.runtime.GeneratedServiceKind.ATOMIC_UPDATE) continue;
            // An irreversible external call is never compensated by the technical layer.
            if (SourceSagaCompensation.isIrreversible(service)) continue;
            result.add(new SourceSagaCompensation.Call(service.getName(),
                    service instanceof CompensationRuleProvider local ? local.getCompensationServiceNames() : List.of(),
                    service instanceof com.servpp.service.runtime.RemoteCompensationRuleProvider remote
                            ? remote.getRemoteCompensationServiceNames() : List.of(),
                    ParticipantCopies.copy(call.arguments())));
        }
        return List.copyOf(result);
    }
}
