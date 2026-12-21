package com.servpp.lang.models.app;

import com.servpp.lang.general.NameUtil;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppField;
import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.app.expr.ParticipantFactFlow;
import com.servpp.lang.models.SppScenario;
import com.servpp.lang.models.SppService;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Resolves APP schedule participants to trigger arguments, group values, or fresh results. */
public final class ServiceScheduleBindings {
    private ServiceScheduleBindings() { }

    public sealed interface Argument permits Trigger, Resident, Fresh { }
    public record Trigger(int index) implements Argument { }
    public record Resident(String group, String type, int ownerIndex, String key) implements Argument { }
    public record Fresh() implements Argument { }
    public record Invocation(SppService target, List<Argument> bindings, boolean explicit) {
        public List<Integer> argumentIndices() {
            return bindings.stream().map(argument -> ((Trigger) argument).index()).toList();
        }
    }

    public static List<String> validate(SppDomain domain) {
        var errors = new ArrayList<String>();
        var keys = primaryKeys(domain);
        var rules = domain.getRuleBlock();
        var values = new LinkedHashMap<List<String>, RuleBlock.GroupValue>();
        for (var value : rules.getGroupValues()) {
            if (!(domain.getSppClass(value.type()) instanceof SppClass type) || type.getType() == null
                    || !(domain.getSppClass(value.owner()) instanceof SppClass owner)
                    || !keys.getOrDefault(value.owner(), List.of()).equals(List.of(value.key()))
                    || owner.getField(value.key()) == null
                    || values.putIfAbsent(List.of(value.group(), value.type()), value) != null) {
                errors.add("Invalid push group value " + value.type() + " in " + value.group()
                        + " on " + value.owner() + "." + value.key() + "; expected a unique group value bound to a primary key");
            }
        }
        var localValues = new LinkedHashMap<>(values);
        localValues.values().removeIf(value -> rules.getPushGroups().stream()
                .anyMatch(group -> group.name().equals(value.group())));
        var edges = new LinkedHashMap<SppService, Set<SppService>>();
        for (var schedule : domain.getRuleBlock().getSchedules()) {
            var target = atomic(domain, schedule.service());
            if (target == null) {
                errors.add("Schedule requires an atomic service: " + schedule.service());
                continue;
            }
            if (schedule.participants() != null) {
                var names = target.getServiceBody().getSppLocalVarList().stream().map(SppLocalVar::getName).toList();
                if (schedule.participants().size() != names.size()
                        || !new HashSet<>(schedule.participants()).equals(new HashSet<>(names))) {
                    errors.add("Schedule " + schedule.service() + " must name each participant exactly once: " + names);
                    continue;
                }
                if (schedule.continuous()) {
                    errors.add("Schedule " + schedule.service() + " with participants requires an after trigger");
                    continue;
                }
            }
            if (schedule.continuous()) target.setContinuousSchedule(true);
            for (var name : new java.util.LinkedHashSet<>(schedule.triggers())) {
                var trigger = atomic(domain, name);
                if (trigger == null) {
                    errors.add("Schedule trigger is not an atomic service: " + name);
                    continue;
                }
                if (!edges.computeIfAbsent(trigger, ignored -> new java.util.LinkedHashSet<>()).add(target)) continue;
                if (schedule.participants() == null) {
                    var arguments = arguments(trigger, target, errors);
                    if (arguments != null) trigger.addScheduleInvocation(new Invocation(target,
                            arguments.stream().<Argument>map(Trigger::new).toList(), false));
                } else {
                    var group = rules.getPushGroups().stream().filter(candidate -> candidate.services().contains(name)
                            && candidate.services().contains(schedule.service())).findFirst().orElse(null);
                    var arguments = explicit(trigger, target, group, keys, group == null ? localValues : values, errors);
                    if (arguments != null) trigger.addScheduleInvocation(new Invocation(target, arguments, true));
                }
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

    public static Map<String, List<String>> primaryKeys(SppDomain domain) {
        var rules = domain.getRuleBlock();
        var keys = new LinkedHashMap<String, List<String>>();
        var primary = rules.getPrimaryKeys();
        if (primary != null) for (var key : primary.getKeys())
            keys.computeIfAbsent(key.getOwnerTypeName(), ignored -> new ArrayList<>()).add(key.getObjectPath());
        for (var tables : rules.getAppTables()) for (var table : tables.getAppTableList())
            if (table.getEntity() != null && !table.getPrimaryKeys().isEmpty())
                keys.put(table.getEntity().getName(), table.getPrimaryKeys().stream()
                        .map(key -> key.getObjectPath()).toList());
        return keys;
    }

    private static List<Argument> explicit(SppService trigger, SppService target, PushGroup group,
                                           Map<String, List<String>> keys, Map<List<String>, RuleBlock.GroupValue> values,
                                           List<String> errors) {
        var source = trigger.getServiceBody().getSppLocalVarList();
        var bindings = new ArrayList<Argument>();
        for (var participant : target.getServiceBody().getSppLocalVarList()) {
            var argument = resolve(target, participant, source, group, keys, values);
            if (argument == null) {
                errors.add("Schedule " + target.getFuncName() + " after " + trigger.getFuncName()
                        + " cannot bind participant " + participant.getName() + " (" + participant.getType().getName()
                        + "); expected (1) trigger participant of the same type and short name, "
                        + "(2) resident push group instance, or (3) output-only participant");
                return null;
            }
            bindings.add(argument);
        }
        return List.copyOf(bindings);
    }

    private static Argument resolve(SppService target, SppLocalVar participant, List<SppLocalVar> source,
                                    PushGroup group, Map<String, List<String>> keys,
                                    Map<List<String>, RuleBlock.GroupValue> values) {
        String type = participant.getType().getName();
        for (int i = 0; i < source.size(); i++) {
            var actual = source.get(i);
            if (actual.getType().getName().equals(type) && actual.getName().equals(participant.getName())
                    && actual.getArrayDimension() == participant.getArrayDimension()) return new Trigger(i);
        }
        if (participant.getArrayDimension() != 0 || !(participant.getType() instanceof SppClass model)
                || model.getType() == null) return null;
        if (group == null) {
            // A local group value carries its own address. Never choose between ambiguous addresses.
            Resident match = null;
            for (var value : values.values()) {
                if (!value.type().equals(type)) continue;
                for (int i = 0; i < source.size(); i++) {
                    var actual = source.get(i);
                    if (actual.getArrayDimension() != 0 || !actual.getType().getName().equals(value.owner())) continue;
                    if (match != null) return null;
                    match = new Resident(value.group(), type, i, value.key());
                }
            }
            if (match != null) return match;
        } else {
            var value = values.get(List.of(group.name(), type));
            if (value != null) {
                var owners = source.stream().filter(actual -> actual.getArrayDimension() == 0
                        && actual.getType().getName().equals(value.owner())).toList();
                if (owners.size() == 1)
                    return new Resident(group.name(), type, source.indexOf(owners.getFirst()), value.key());
            } else if (keys.containsKey(type) && model.getSppFieldList().stream().anyMatch(SppField::isQuantum)) {
                return new Resident(group.name(), type, -1, null);
            }
        }
        return ParticipantFactFlow.isOutputOnly(target, participant.getName()) ? new Fresh() : null;
    }

    private static SppService atomic(SppDomain domain, String name) {
        return domain.getSppClass(NameUtil.firstToLowerCase(name, false)) instanceof SppService service
                && !(service instanceof SppScenario) ? service : null;
    }

    public static List<Integer> arguments(SppService trigger, SppService target, List<String> errors) {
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
