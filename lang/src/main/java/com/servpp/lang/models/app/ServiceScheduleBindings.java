package com.servpp.lang.models.app;

import com.servpp.lang.general.NameUtil;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppEnum;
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
    /** A group-resident instance found by the value of {@code key} on trigger argument {@code ownerIndex}. */
    public record Resident(String group, String type, int ownerIndex, String key) implements Argument {
        public Resident {
            if (ownerIndex < 0 || key == null) throw new IllegalArgumentException("RESIDENT_SOURCE_MISSING: " + type);
        }
    }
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
        for (var value : values.values()) {
            if (rules.getPushGroups().stream().noneMatch(group -> group.name().equals(value.group()))) continue;
            // The pushed fast path finds a resident row by a String key only (an enum travels as its wire String);
            // local groups are not restricted.
            String ownerKey = keyType(domain, value.owner(), value.key());
            if (!stringLike(domain, value.owner(), value.key()))
                errors.add("[" + PUSH_KEY_NOT_STRING + "] Push group " + value.group() + ": the owner key " + value.owner() + "."
                        + value.key() + " of `group value " + value.group() + " " + value.type() + " on " + value.owner() + "."
                        + value.key() + ";` is " + ownerKey + ", but a pushed group looks the resident " + value.type()
                        + " up by a String (or enum) key only. Make " + value.owner() + "." + value.key()
                        + " a String or an enum, or choose a String or enum key as owner."
                        + " Run spp-basic explain " + PUSH_KEY_NOT_STRING + ".");
            var residentKeys = keys.getOrDefault(value.type(), List.of());
            String residentKey = residentKeys.size() == 1 ? keyType(domain, value.type(), residentKeys.getFirst()) : null;
            if (residentKey != null && !stringLike(domain, value.type(), residentKeys.getFirst()))
                errors.add("[" + PUSH_KEY_NOT_STRING + "] Push group " + value.group() + ": the primary key " + value.type() + "."
                        + residentKeys.getFirst() + " of the resident " + value.type() + " is " + residentKey
                        + ", but a pushed group holds a resident by a String (or enum) key only. Make it a String or an enum."
                        + " Run spp-basic explain " + PUSH_KEY_NOT_STRING + ".");
        }
        var localValues = new LinkedHashMap<String, List<RuleBlock.GroupValue>>();
        for (var value : values.values()) {
            if (rules.getPushGroups().stream().noneMatch(group -> group.name().equals(value.group())))
                localValues.computeIfAbsent(value.type(), ignored -> new ArrayList<>()).add(value);
        }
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
                    var arguments = explicit(trigger, target, group, keys, values, localValues, errors);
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
                                           Map<String, List<RuleBlock.GroupValue>> localValues,
                                           List<String> errors) {
        var source = trigger.getServiceBody().getSppLocalVarList();
        var bindings = new ArrayList<Argument>();
        for (var participant : target.getServiceBody().getSppLocalVarList()) {
            String type = participant.getType().getName();
            String subject = "Schedule " + target.getFuncName() + " after " + trigger.getFuncName()
                    + " cannot bind participant " + participant.getName() + " (" + type + ")";
            var argument = resolve(target, participant, source, group, keys,
                    group == null ? null : values.get(List.of(group.name(), type)),
                    localValues.getOrDefault(type, List.of()), subject, errors);
            if (argument == null) return null;
            bindings.add(argument);
        }
        return List.copyOf(bindings);
    }

    private static Argument resolve(SppService target, SppLocalVar participant, List<SppLocalVar> source,
                                    PushGroup group, Map<String, List<String>> keys,
                                    RuleBlock.GroupValue pushedValue, List<RuleBlock.GroupValue> localValues,
                                    String subject, List<String> errors) {
        String type = participant.getType().getName();
        for (int i = 0; i < source.size(); i++) {
            var actual = source.get(i);
            if (actual.getType().getName().equals(type) && actual.getName().equals(participant.getName())
                    && actual.getArrayDimension() == participant.getArrayDimension()) return new Trigger(i);
        }
        if (participant.getArrayDimension() == 0 && participant.getType() instanceof SppClass model
                && model.getType() != null) {
            // O-1221: a keyed type with a quantum field is a group-resident instance; its source must be an explicit
            // `group value`, in push and non-push APPs alike. No by-type lookup and no fall-through to Fresh.
            boolean keyedQuantum = keys.containsKey(type) && model.getSppFieldList().stream().anyMatch(SppField::isQuantum);
            if (group == null) {
                Resident match = null;
                for (var value : localValues) {
                    for (int i = 0; i < source.size(); i++) {
                        var actual = source.get(i);
                        if (actual.getArrayDimension() != 0 || !actual.getType().getName().equals(value.owner())) continue;
                        if (match != null) {
                            errors.add(subject + "; ambiguous local group value bindings: " + match.group() + " on "
                                    + source.get(match.ownerIndex()).getName() + "." + match.key() + " and "
                                    + value.group() + " on " + actual.getName() + "." + value.key());
                            return null;
                        }
                        match = new Resident(value.group(), type, i, value.key());
                    }
                }
                if (match != null) return match;
            } else if (pushedValue != null) {
                var owners = source.stream().filter(actual -> actual.getArrayDimension() == 0
                        && actual.getType().getName().equals(pushedValue.owner())).toList();
                if (owners.size() == 1)
                    return new Resident(group.name(), type, source.indexOf(owners.getFirst()), pushedValue.key());
            } else if (keyedQuantum && !localValues.isEmpty()) {
                errors.add(subject + " in push group " + group.name() + "; found group value in local groups "
                        + localValues.stream().map(RuleBlock.GroupValue::group).toList());
                return null;
            }
            if (keyedQuantum) {
                errors.add("[" + RESIDENT_SOURCE_MISSING + "] " + subject + missingSource(type, source, group, keys, pushedValue));
                return null;
            }
            if (ParticipantFactFlow.isOutputOnly(target, participant.getName())) return new Fresh();
        }
        String resident = group == null ? "local group value" : "resident instance in push group " + group.name();
        errors.add(subject + "; expected (1) trigger participant of the same type and short name, (2) "
                + resident + ", or (3) output-only participant");
        return null;
    }

    public static final String RESIDENT_SOURCE_MISSING = "RESIDENT_SOURCE_MISSING";
    public static final String PUSH_KEY_NOT_STRING = "PUSH_KEY_NOT_STRING";

    /** The declared type name of {@code type.key}, or "unknown" when it cannot be found. */
    private static String keyType(SppDomain domain, String type, String key) {
        var field = domain.getSppClass(type) instanceof SppClass model ? model.getField(key) : null;
        return field == null ? "unknown" : field.getType().getName();
    }

    private static boolean stringLike(SppDomain domain, String type, String key) {
        var field = domain.getSppClass(type) instanceof SppClass model ? model.getField(key) : null;
        return field != null && stringLike(field);
    }

    private static boolean stringKey(SppLocalVar actual, String key) {
        var field = actual.getType() instanceof SppClass model ? model.getField(key) : null;
        return field != null && stringLike(field);
    }

    /** A String, or an enum (it is held by its wire String). */
    private static boolean stringLike(SppLocalVar field) {
        return field.getType() instanceof SppEnum || "String".equals(field.getType().getName());
    }

    /** The hint names Group and Type; Owner.key only when the trigger has exactly one candidate owner (A-579). */
    private static String missingSource(String type, List<SppLocalVar> source, PushGroup group, Map<String, List<String>> keys,
                                        RuleBlock.GroupValue existing) {
        var counts = new LinkedHashMap<String, Integer>();
        for (var actual : source)
            if (actual.getArrayDimension() == 0) counts.merge(actual.getType().getName(), 1, Integer::sum);
        var candidates = new ArrayList<String>();
        counts.forEach((owner, count) -> {
            var key = keys.getOrDefault(owner, List.of());
            if (count == 1 && key.size() == 1 && (group == null || stringKey(
                    source.stream().filter(actual -> actual.getType().getName().equals(owner)).findFirst().orElseThrow(), key.getFirst())))
                candidates.add(owner + "." + key.getFirst());
        });
        if (existing != null) {
            // The push group already has this line (one line per group and type): adding another is a different error.
            return "; push group " + group.name() + " already has `group value " + group.name() + " " + type + " on "
                    + existing.owner() + "." + existing.key() + ";`, but the trigger service has no single parameter of type "
                    + existing.owner() + ". Change the owner of the existing line"
                    + (candidates.isEmpty() ? " (the trigger service has no parameter that can own it)"
                    : " to one of: " + String.join(", ", candidates))
                    + "; do not add a second line. This line is shared by all schedules in the group. Run spp-basic explain " + RESIDENT_SOURCE_MISSING + ".";
        }
        String groupName = group == null ? "<Group>" : group.name();
        String line = "group value " + groupName + " " + type + " on "
                + (candidates.size() == 1 ? candidates.getFirst() : "<Owner>.<key>") + ";";
        String where = group == null ? "a local group (any name that is not a push group)" : "push group " + group.name();
        String owners = candidates.isEmpty()
                ? " The trigger service has no parameter that can own it (a parameter that appears once and whose type has a single"
                + (group == null ? "" : " String") + " primary key)."
                : candidates.size() == 1 ? "" : " Candidate owners: " + String.join(", ", candidates) + "; choose the one the business means.";
        return "; " + type + " has a primary key and a quantum field, so it is a resident instance"
                + " in " + where + " and needs an explicit source. Add to APP: `" + line + "`." + owners
                + (group == null ? "" : " This line is shared by all schedules in the group.")
                + " Run spp-basic explain " + RESIDENT_SOURCE_MISSING + ".";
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
