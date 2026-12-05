package com.servpp.lang.models.app;

import com.servpp.lang.general.NameUtil;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppScenario;
import com.servpp.lang.models.SppService;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/** Binds the APP trigger to the participants supplied at its atomic service call. */
public final class ServiceScheduleBindings {
    private ServiceScheduleBindings() { }

    public record Invocation(SppService target, List<Integer> argumentIndices) { }

    public static List<String> validate(SppDomain domain) {
        var errors = new ArrayList<String>();
        var edges = new LinkedHashMap<SppService, Set<SppService>>();
        for (var schedule : domain.getRuleBlock().getSchedules()) {
            var target = atomic(domain, schedule.service());
            if (target == null) {
                errors.add("Schedule requires an atomic service: " + schedule.service());
                continue;
            }
            if (schedule.continuous()) target.setContinuousSchedule(true);
            for (var name : new java.util.LinkedHashSet<>(schedule.triggers())) {
                var trigger = atomic(domain, name);
                if (trigger == null) {
                    errors.add("Schedule trigger is not an atomic service: " + name);
                    continue;
                }
                if (!edges.computeIfAbsent(trigger, ignored -> new java.util.LinkedHashSet<>()).add(target)) continue;
                var arguments = arguments(trigger, target, errors);
                if (arguments != null) trigger.addScheduleInvocation(new Invocation(target, arguments));
            }
        }
        for (var trigger : edges.keySet()) {
            var seen = new HashSet<SppService>();
            var pending = new ArrayDeque<>(edges.get(trigger));
            while (!pending.isEmpty()) {
                var next = pending.removeFirst();
                if (next == trigger) {
                    errors.add("Schedule cycle through " + trigger.getFuncName());
                    break;
                }
                if (seen.add(next)) pending.addAll(edges.getOrDefault(next, Set.of()));
            }
        }
        return errors;
    }

    private static SppService atomic(SppDomain domain, String name) {
        return domain.getSppClass(NameUtil.firstToLowerCase(name, false)) instanceof SppService service
                && !(service instanceof SppScenario) ? service : null;
    }

    private static List<Integer> arguments(SppService trigger, SppService target, List<String> errors) {
        var source = trigger.getServiceBody().getSppLocalVarList();
        var indices = new ArrayList<Integer>();
        for (var participant : target.getServiceBody().getSppLocalVarList()) {
            var matches = source.stream().filter(actual -> actual.getType().getName().equals(participant.getType().getName())
                    && actual.getArrayDimension() == participant.getArrayDimension()).toList();
            var named = matches.stream().filter(actual -> actual.getName().equals(participant.getName())).findFirst();
            if (named.isPresent()) indices.add(source.indexOf(named.get()));
            else if (matches.size() == 1) indices.add(source.indexOf(matches.getFirst()));
            else {
                errors.add("Schedule " + target.getFuncName() + " after " + trigger.getFuncName()
                        + " needs a unique trigger participant for " + participant.getName());
                return null;
            }
        }
        return List.copyOf(indices);
    }
}
