package com.servpp.service.scenario;

import com.servpp.service.Service;
import com.servpp.service.runtime.GeneratedServiceKind;
import com.servpp.service.runtime.GeneratedServiceKindProvider;
import com.servpp.service.runtime.QuantumServiceMetadataProvider;
import com.servpp.service.runtime.ScopeMetadataProvider;
import com.servpp.service.transaction.QuantumInvocationBounds;
import com.servpp.service.transaction.ScenarioStages;
import com.servpp.service.transaction.ScenarioTx;
import com.servpp.service.transaction.TransactionMode;
import com.servpp.service.transaction.TransactionalService;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Test support (NGR S2): derives, from hand-made executors, the block plan that TxEmit derives from S++ at generation
 * time (flattening, modes, quantum-first order, resources, stages), then runs it on ScenarioTx / ScenarioStages exactly
 * as generated code does.
 */
public final class TestTransactionBlocks {
    private TestTransactionBlocks() { }

    static void execute(ITransactionGroup group) {
        IExecutor[] services = group.getServices();
        Object[] objects = Arrays.stream(services)
                .flatMap(executor -> Arrays.stream(executor.getArguments() == null ? new Object[0] : executor.getArguments()))
                .toArray();
        if (group.usesSourceTransactionPlan()) {
            sourcePlan(group, services, objects);
            return;
        }
        TransactionMode mode = group.getDeclaredTransactionMode();
        if (mode != null) {
            if (services.length == 0) throw new IllegalStateException("Empty declared transaction " + mode + " group");
            for (IExecutor executor : services) {
                if (executor.getService() instanceof GeneratedServiceKindProvider generated
                        && generated.getGeneratedServiceKind() == GeneratedServiceKind.SCENARIO)
                    throw new IllegalStateException("TRANSACTION_REQUIRES_ATOMIC_SERVICES");
                if (executor.getService() instanceof GeneratedServiceKindProvider generated
                        && (generated.getGeneratedServiceKind() == GeneratedServiceKind.ATOMIC_QUERY
                        || generated.getGeneratedServiceKind() == GeneratedServiceKind.ATOMIC_CHECK
                        || generated.getGeneratedServiceKind() == GeneratedServiceKind.ATOMIC_CALCULATE)) continue;
                if (executor.getService() instanceof TransactionalService transactional && transactional.getTransactionMode() != mode)
                    throw new IllegalStateException("Declared transaction " + mode + " conflicts with service "
                            + executor.getService().getName() + " mode " + transactional.getTransactionMode());
            }
        }
        run(group, mode, false, false, List.of(services), objects);
    }

    /** The group as a source transaction plan (the former {@code SourceTransactionPlan.execute}). */
    public static void executePlan(ITransactionGroup group) {
        sourcePlan(group, group.getServices(), new Object[0]);
    }

    private static void sourcePlan(ITransactionGroup group, IExecutor[] services, Object[] objects) {
        List<IExecutor> calls = new ArrayList<>();
        flatten(services, calls);
        boolean parallel = group.parallelOrdinaryUpdates();
        Set<TransactionMode> modes = new LinkedHashSet<>();
        for (IExecutor call : calls)
            if (!(call instanceof ITransactionGroup) && call.getService() != null && isUpdate(call)) modes.add(mode(call));
        if (group.getDeclaredTransactionMode() != null) modes.add(group.getDeclaredTransactionMode());
        boolean independent = calls.stream().anyMatch(call -> call instanceof ITransactionGroup);
        if (modes.size() <= 1 && !modes.contains(TransactionMode.SAGA)
                && (!independent || modes.isEmpty() || modes.contains(TransactionMode.AT) || modes.contains(TransactionMode.LOCAL))) {
            TransactionMode mode = modes.isEmpty() ? TransactionMode.AT : modes.iterator().next();
            run(group, mode, true, parallel, parallel && mode != TransactionMode.LOCAL ? order(calls) : calls, objects);
            return;
        }
        var planned = parallel ? order(calls) : calls;
        ScenarioStages.run(group.getPropagation(), parallel, objects, stages(planned).toArray(ScenarioStages.Stage[]::new));
    }

    private static void run(ITransactionGroup group, TransactionMode mode, boolean sourcePlan, boolean parallel,
                            List<IExecutor> entries, Object[] objects) {
        List<String> resources = new ArrayList<>(), joins = new ArrayList<>();
        List<TransactionMode> modes = new ArrayList<>(), joinModes = new ArrayList<>();
        List<ScenarioTx.Call> calls = new ArrayList<>();
        for (IExecutor entry : entries) {
            var call = call(entry);
            calls.add(call);
            if (entry.getService() instanceof TransactionalService
                    && (call.mode() == TransactionMode.LOCAL || call.mode() == TransactionMode.QUANTUM)) {
                joins.add(call.resource()); joinModes.add(call.mode());
            }
            if (mode == TransactionMode.LOCAL && (call.flags() & ScenarioTx.LOCAL_SKIP) != 0
                    && (call.flags() & ScenarioTx.QUANTUM_UPDATE) == 0) continue;
            resources.add(call.resource()); modes.add(call.mode());
        }
        var plan = new ScenarioTx.Plan(group.getPropagation(), mode, sourcePlan, parallel,
                resources.toArray(String[]::new), modes.toArray(TransactionMode[]::new),
                joins.toArray(String[]::new), joinModes.toArray(TransactionMode[]::new));
        ScenarioTx.run(plan, quantum(entries, calls), scopes(entries), objects, tx -> {
            for (int index = 0; index < calls.size();) {
                if (parallel && (calls.get(index).flags() & ScenarioTx.PREPARED) != 0) {
                    List<ScenarioTx.Call> batch = new ArrayList<>();
                    while (index < calls.size() && (calls.get(index).flags() & ScenarioTx.PREPARED) != 0) batch.add(calls.get(index++));
                    tx.parallel(batch.toArray(ScenarioTx.Call[]::new));
                } else tx.call(calls.get(index++));
            }
        });
    }

    public static ScenarioTx.Call call(IExecutor executor) {
        return ScenarioTx.Call.of(executor.getService(), executor.getArguments(), executor.getQuantumBounds(),
                executor.getRoleArguments(), executor.isPreparedOrdinaryUpdate(), executor.isQuantumUpdate(),
                executor.getTransactionModeHint(), executor::prepareForParallelExecution, executor::execute);
    }

    private static Service[] scopes(List<IExecutor> entries) {
        return entries.stream().flatMap(entry -> entry.getRepositoryScopeServices().stream()).toArray(Service[]::new);
    }

    private static boolean quantum(List<IExecutor> entries, List<ScenarioTx.Call> calls) {
        for (int i = 0; i < calls.size(); i++) {
            var call = calls.get(i);
            if ((call.flags() & ScenarioTx.MAY_TRANSFER) != 0 || QuantumInvocationBounds.hasLimits(entries.get(i).getQuantumBounds()))
                return true;
            for (Service scope : entries.get(i).getRepositoryScopeServices()) if (ScenarioTx.mayTransferQuantum(scope)) return true;
        }
        return false;
    }

    private static void flatten(IExecutor[] calls, List<IExecutor> result) {
        for (IExecutor call : calls) {
            if (call instanceof ITransactionGroup nested && nested.getPropagation() == com.servpp.service.transaction.TransactionPropagation.REQUIRED)
                flatten(nested.getServices(), result);
            else result.add(call);
        }
    }

    private static boolean quantumCall(IExecutor call) {
        return call.isQuantumUpdate() || call.getService() instanceof QuantumServiceMetadataProvider metadata
                && !metadata.getQuantumAttributeIds().isEmpty();
    }

    private static boolean isUpdate(IExecutor call) {
        return quantumCall(call) || !(call.getService() instanceof GeneratedServiceKindProvider kind)
                || kind.getGeneratedServiceKind() == GeneratedServiceKind.ATOMIC_UPDATE;
    }

    private static TransactionMode mode(IExecutor call) {
        if (call.getTransactionModeHint() != null) return call.getTransactionModeHint();
        if (call.getService() instanceof ScopeMetadataProvider scope && !scope.isLocalScope() && isUpdate(call)
                && !(call.getService() instanceof GeneratedServiceKindProvider kind
                && kind.getGeneratedServiceKind() != GeneratedServiceKind.ATOMIC_UPDATE)) return TransactionMode.SAGA;
        if (call.getService() instanceof GeneratedServiceKindProvider kind
                && kind.getGeneratedServiceKind() != GeneratedServiceKind.ATOMIC_UPDATE && !quantumCall(call)) return TransactionMode.AT;
        return call.getService() instanceof TransactionalService service ? service.getTransactionMode() : TransactionMode.AT;
    }

    private static List<IExecutor> order(List<IExecutor> calls) {
        List<IExecutor> ordered = new ArrayList<>(), ready = new ArrayList<>();
        for (IExecutor call : calls) {
            if (!(call instanceof ITransactionGroup) && (call.isPreparedOrdinaryUpdate() || quantumCall(call))) { ready.add(call); continue; }
            flushReady(ready, ordered);
            ordered.add(call);
        }
        flushReady(ready, ordered);
        return ordered;
    }

    private static void flushReady(List<IExecutor> ready, List<IExecutor> ordered) {
        ready.stream().filter(TestTransactionBlocks::quantumCall).forEach(ordered::add);
        ready.stream().filter(call -> !quantumCall(call)).forEach(ordered::add);
        ready.clear();
    }

    private static List<ScenarioStages.Stage> stages(List<IExecutor> calls) {
        List<ScenarioStages.Stage> result = new ArrayList<>();
        List<IExecutor> ready = new ArrayList<>();
        for (IExecutor call : calls) {
            if (call instanceof ITransactionGroup nested) {
                readyStages(ready, result); ready.clear();
                result.add(ScenarioStages.Stage.independent(nested::execute));
            } else if (call.isPreparedOrdinaryUpdate() || quantumCall(call)) ready.add(call);
            else {
                readyStages(ready, result); ready.clear();
                result.add(stage(mode(call), List.of(call)));
            }
        }
        readyStages(ready, result);
        return result;
    }

    private static void readyStages(List<IExecutor> calls, List<ScenarioStages.Stage> stages) {
        if (calls.isEmpty()) return;
        Map<TransactionMode, List<IExecutor>> groups = new LinkedHashMap<>();
        TransactionMode calculationMode = calls.stream().filter(TestTransactionBlocks::isUpdate).map(TestTransactionBlocks::mode)
                .filter(mode -> mode != TransactionMode.QUANTUM).findFirst().orElse(TransactionMode.QUANTUM);
        for (IExecutor call : calls) groups.computeIfAbsent(isUpdate(call) ? mode(call) : calculationMode, ignored -> new ArrayList<>()).add(call);
        if (groups.containsKey(TransactionMode.QUANTUM)) stages.add(stage(TransactionMode.QUANTUM, groups.remove(TransactionMode.QUANTUM)));
        groups.forEach((mode, members) -> stages.add(stage(mode, members)));
    }

    private static ScenarioStages.Stage stage(TransactionMode mode, List<IExecutor> members) {
        var calls = members.stream().map(TestTransactionBlocks::call).toArray(ScenarioTx.Call[]::new);
        boolean quantum = false;
        for (int i = 0; i < calls.length; i++) {
            quantum |= (calls[i].flags() & ScenarioTx.MAY_TRANSFER) != 0;
            for (Service scope : members.get(i).getRepositoryScopeServices()) quantum |= ScenarioTx.mayTransferQuantum(scope);
        }
        return new ScenarioStages.Stage(mode, quantum, scopes(members), calls, null);
    }
}
