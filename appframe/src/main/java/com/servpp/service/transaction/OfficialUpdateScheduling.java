package com.servpp.service.transaction;

import com.servpp.service.scenario.IExecutor;
import com.servpp.service.runtime.QuantumServiceMetadataProvider;
import java.util.*;

/** Default scheduler: quantum-first ordering and identity-disjoint parallel update batching. */
public final class OfficialUpdateScheduling implements UpdateSchedulingProvider {
    public List<IExecutor> prioritizeReady(List<IExecutor> ready) {
        var result = new ArrayList<IExecutor>();
        ready.stream().filter(OfficialUpdateScheduling::quantum).forEach(result::add);
        ready.stream().filter(call -> !quantum(call)).forEach(result::add);
        return result;
    }
    private static boolean quantum(IExecutor call) {
        return call.isQuantumUpdate() || call.getService() instanceof QuantumServiceMetadataProvider metadata
                && !metadata.getQuantumAttributeIds().isEmpty();
    }
    public void executePrepared(List<Work> work) {
        for (int index = 0; index < work.size();) {
            var batch = new ArrayList<Work>();
            var targets = Collections.newSetFromMap(new IdentityHashMap<Object,Boolean>());
            var rows = new HashSet<String>();
            while (index < work.size()) {
                Work next = work.get(index);
                if (!batch.isEmpty() && (Arrays.stream(next.arguments()).filter(Objects::nonNull).anyMatch(targets::contains)
                        || rowsConflict(rows, next.rows()))) break;
                rows.addAll(next.rows());
                Arrays.stream(next.arguments()).filter(Objects::nonNull).forEach(targets::add);
                batch.add(next); index++;
            }
            batch.forEach(item -> item.prepare().run());
            var actions = batch.stream().map(item -> item.action().get()).toList();
            if (actions.size() == 1) actions.get(0).run();
            else TransactionTasks.run(actions);
        }
    }
    private static boolean rowsConflict(Set<String> taken, Set<String> next) {
        if (taken.isEmpty() || next.isEmpty()) return false;
        if (taken.contains("*") || next.contains("*")) return true;
        for (String row : next) {
            if (taken.contains(row)) return true;
            int cut = row.indexOf('#');
            String type = cut < 0 ? row : row.substring(0, cut + 1);
            if (row.endsWith("#*")) { for (String other : taken) if (other.startsWith(type)) return true; }
            else if (taken.contains(type + "*")) return true;
        }
        return false;
    }
}
