package com.servpp.lang.models;

import com.servpp.lang.models.app.ServiceScheduleBindings.*;

import java.util.ArrayList;
import java.util.List;

/** Expands a checked schedule graph in execution order for a push entry point. */
public final class PushSchedulePlan {
    public record Value(SppLocalVar parameter, int index, Resident resident, String owner, int resultIndex) {
        public String name() { return "$sppSchedule" + index; }
        public boolean fresh() { return resident == null; }
    }

    public record Step(SppService service, List<String> arguments, List<Value> newValues) { }

    private final List<Step> steps = new ArrayList<>();
    private final List<Value> values = new ArrayList<>();
    private boolean explicit;
    private int resultCount;

    public PushSchedulePlan(SppService service) {
        expand(service, service.getServiceBody().getSppLocalVarList().stream().map(SppLocalVar::getName).toList(), List.of());
    }

    private void expand(SppService service, List<String> arguments, List<Value> newValues) {
        steps.add(new Step(service, arguments, newValues));
        for (var invocation : service.scheduleInvocations()) {
            explicit |= invocation.explicit();
            var formals = invocation.target().getServiceBody().getSppLocalVarList();
            var scheduled = new ArrayList<String>();
            var bindings = new ArrayList<Value>();
            for (int i = 0; i < formals.size(); i++) {
                var argument = invocation.bindings().get(i);
                if (argument instanceof Trigger trigger) {
                    scheduled.add(arguments.get(trigger.index()));
                } else {
                    var resident = argument instanceof Resident value ? value : null;
                    String owner = resident == null || resident.ownerIndex() == -1
                            ? null : arguments.get(resident.ownerIndex());
                    var value = new Value(formals.get(i), values.size(), resident, owner, resident == null ? resultCount++ : -1);
                    scheduled.add(value.name());
                    bindings.add(value);
                    values.add(value);
                }
            }
            expand(invocation.target(), List.copyOf(scheduled), List.copyOf(bindings));
        }
    }

    public int resultCount() { return resultCount; }
    public boolean explicit() { return explicit; }
    public List<Step> steps() { return List.copyOf(steps); }
    public List<Value> values() { return List.copyOf(values); }
}
