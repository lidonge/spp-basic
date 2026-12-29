package com.servpp.lang.models;

import com.servpp.lang.models.app.NumericBinding;
import com.servpp.lang.models.app.ServiceScheduleBindings;
import com.servpp.lang.models.app.expr.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/** Request fields and schedule bindings of a checked APP push group. */
public final class PushGroupProjection {
    private PushGroupProjection() { }

    public static Map<String, Object> describe(SppDomain domain) {
        var rules = domain.getRuleBlock();
        if (rules.getPushGroups().isEmpty()) return Map.of();
        var services = new LinkedHashMap<String, SppService>();
        for (var unit : domain.getMapsOfClass().values())
            if (unit instanceof SppService service && (service.isDeclaredQuantumService()
                    || PushGroupChecks.groupCalculate(rules, service)))
                services.put(service.getFuncName(), service);

        var keys = ServiceScheduleBindings.primaryKeys(domain);

        var groups = new LinkedHashMap<String, Object>();
        for (var group : rules.getPushGroups()) {
            var members = new LinkedHashMap<String, Object>();
            for (String name : group.services()) {
                if (PushGroupChecks.step(rules, group, name)) continue;   // runs in the command of the member that schedules it
                var service = services.get(name);
                var projection = new Projection(keys);
                var plan = new PushSchedulePlan(service);
                projection.scan(service, plan);
                var schedule = plan.explicit() ? List.of() : service.scheduleInvocations().stream()
                        .map(invocation -> Map.of("service", invocation.target().getFuncName(),
                                "arguments", invocation.argumentIndices())).toList();
                var entry = new LinkedHashMap<String, Object>();
                entry.put("inputs", projection.inputs.values().stream().toList());
                entry.put("outputs", List.copyOf(projection.outputs.keySet()));
                entry.put("after", schedule);
                if (!projection.results.isEmpty()) {
                    entry.put("scheduleResults", projection.results);
                    entry.put("outputSources", projection.outputs);
                }
                members.put(name, entry);
            }
            groups.put(group.name(), Map.of("encoding", group.encoding(), "services", members));
        }
        return Map.of("version", 1, "domain", domain.getName(), "groups", groups);
    }

    private record Origin(String prefix, SharedPlayerBinding view, Origin source) {
        String resolve(String suffix) {
            if (view != null && !suffix.isEmpty()) suffix = SharedPlayerBinding.sourcePath(view.fields(), suffix);
            if (suffix == null) throw new IllegalArgumentException("PUSH_GROUP_PROJECTION: unmapped calculated role field");
            String path = prefix.isEmpty() ? suffix : suffix.isEmpty() ? prefix : prefix + "." + suffix;
            return source == null ? path : source.resolve(path);
        }
    }

    private static final class Projection {
        private final Map<String, List<String>> keys;
        private final Map<String, SppLocalVar> parameters = new LinkedHashMap<>();
        private final Map<String, Map<String, Object>> inputs = new TreeMap<>();
        private final Map<String, String> outputs = new TreeMap<>();
        private final Map<String, String> results = new TreeMap<>();
        private final Map<String, PushSchedulePlan.Value> scheduledValues = new LinkedHashMap<>();
        private final TreeSet<String> wholeValues = new TreeSet<>();

        Projection(Map<String, List<String>> keys) { this.keys = keys; }

        void scan(SppService service, PushSchedulePlan plan) {
            for (var parameter : service.getServiceBody().getSppLocalVarList())
                parameters.put(parameter.getName(), parameter);
            for (var step : plan.steps()) {
                for (var value : step.newValues()) {
                    scheduledValues.put(value.name(), value);
                    parameters.put(value.name(), value.parameter());
                    if (!value.fresh()) project(value.owner() + "." + value.resident().key(), false);
                    if (value.fresh()) {
                        var type = value.parameter().getType();
                        results.put(value.parameter().getName(), type.getPackageName() + "." + type.getName());
                    }
                }
                var bindings = new LinkedHashMap<String, Origin>();
                var formals = step.service().getServiceBody().getSppLocalVarList();
                for (int i = 0; i < formals.size(); i++)
                    bindings.put(formals.get(i).getName(), new Origin(step.arguments().get(i), null, null));
                statements(step.service().getDeclaredJavaStatements(), bindings);
            }
        }

        private void statements(List<IJavaStatement> statements, Map<String, Origin> bindings) {
            if (statements == null) return;
            for (var statement : statements) {
                switch (statement) {
                    case CalculationRule rule -> {
                        read(rule.getCondition(), bindings);
                        statements(rule.getWhenTrue(), bindings);
                        statements(rule.getWhenFalse(), bindings);
                    }
                    case CalculationControl control -> {
                        read(control.condition, bindings);
                        control.pickKeys.forEach(key -> read(key.match(), bindings));
                        statements(control.children(), bindings);
                    }
                    case CalculationServiceCall call -> {
                        if (call.callee == null) continue;
                        var called = new LinkedHashMap<String, Origin>();
                        var formal = call.callee.getServiceBody().getSppLocalVarList();
                        for (int i = 0; i < formal.size(); i++) {
                            var actual = origin(call.resolvedArguments.get(i), bindings, call.roleBindings.get(i));
                            if (actual != null) called.put(formal.get(i).getName(), actual);
                        }
                        statements(call.callee.getDeclaredJavaStatements(), called);
                    }
                    case RequireStatement require -> {
                        read(require.getCondition(), bindings);
                        read(require.getRejectionCode(), bindings);
                    }
                    case QuantumTransferStatement transfer -> {
                        read(transfer.source(), bindings);
                        read(transfer.destination(), bindings);
                        read(transfer.amount(), bindings);
                    }
                    case IOperationExpression operation when operation.getOperation() instanceof IAssignOperation assignment
                            && operation.getLeft() instanceof Reference target -> {
                        String path = path(target, bindings);
                        if (path != null && !project(path, true)) {
                            int dot = path.indexOf('.');
                            var value = scheduledValues.get(dot < 0 ? path : path.substring(0, dot));
                            String output = value == null ? path : value.parameter().getName()
                                    + (dot < 0 ? "" : path.substring(dot));
                            outputs.put(output, path);
                            String direction = assignment.getAssocOperation();
                            // A report array append is returned as an output append.
                            if ("-".equals(direction) || "+".equals(direction)
                                    && (parameterAt(path) == null || parameterAt(path).getArrayDimension() == 0))
                                project(path, false);
                        }
                        read(operation.getRight(), bindings);
                    }
                    case IExpression expression -> read(expression, bindings);
                    default -> { }
                }
            }
        }

        private void read(IExpression expression, Map<String, Origin> bindings) {
            switch (expression) {
                case Reference reference -> {
                    String path = path(reference, bindings);
                    if (path != null) project(path, false);
                }
                case ArrayExpression array -> {
                    read(array.source, bindings);
                    read(array.condition, bindings);
                }
                case IOperationExpression operation -> {
                    read(operation.getLeft(), bindings);
                    read(operation.getRight(), bindings);
                }
                case CalculationFunction function -> function.getArguments().forEach(value -> read(value, bindings));
                case ConditionalExpression conditional -> {
                    read(conditional.getCondition(), bindings);
                    read(conditional.getWhenTrue(), bindings);
                    read(conditional.getWhenFalse(), bindings);
                }
                case ParticipantConstruction construction -> construction.getElements().forEach(value -> read(value, bindings));
                case EnumConstruction construction -> read(construction.getCode(), bindings);
                case null, default -> { }
            }
        }

        private static String path(Reference reference, Map<String, Origin> bindings) {
            var origin = origin(reference, bindings, null);
            return origin == null ? null : origin.resolve("");
        }

        private static Origin origin(Reference reference, Map<String, Origin> bindings, SharedPlayerBinding view) {
            if (reference instanceof CalculationReference resolved && (resolved.local || resolved.filterReceiver != null)) return null;
            String[] parts = reference.getValue().split("\\.", 2);
            var source = bindings.get(parts[0]);
            return source == null ? null : new Origin(parts.length == 2 ? parts[1] : "", view, source);
        }

        // An array of members with positions belongs to the resident owner, even if
        // the owner has no scalar positions. Both += and -= need that same identity.
        private static boolean ownsPositions(SppField field) {
            return field.isQuantum() || field.isParticipantCollection() && field.getType() instanceof SppClass element
                    && element.getSppFieldList().stream().anyMatch(SppField::isQuantum);
        }

        /** Stop at the first keyed quantum participant, even inside an external wrapper. */
        private boolean project(String path, boolean keyOnly) {
            String[] parts = path.split("\\.");
            var scheduled = scheduledValues.get(parts[0]);
            if (scheduled != null) return !scheduled.fresh();
            SppLocalVar field = parameters.get(parts[0]);
            String prefix = parts[0];
            for (int i = 1; field != null; i++) {
                var type = field.getType();
                var primary = keys.get(type.getName());
                if (field.getArrayDimension() == 0 && primary != null && type instanceof SppClass participant
                        && participant.getSppFieldList().stream().anyMatch(Projection::ownsPositions)) {
                    for (String key : primary) {
                        String keyPath = prefix + "." + key;
                        add(keyPath, parameterAt(keyPath), type.getName(), prefix);
                    }
                    return true;
                }
                if (i == parts.length || field.getArrayDimension() > 0) break;
                field = type instanceof SppClass participant ? participant.getField(parts[i]) : null;
                prefix += "." + parts[i];
            }
            if (!keyOnly && field != null) {
                if (field.getArrayDimension() == 0 && field.getType() instanceof SppClass type && type.getType() != null) {
                    if (wholeValues.add(type.getName())) {
                        for (var member : type.getSppFieldList())
                            if (!member.isSyntheticRolePerformer()) project(prefix + "." + member.getName(), false);
                        wholeValues.remove(type.getName());
                    }
                } else add(prefix, field, null, null);
            }
            return false;
        }

        private SppLocalVar parameterAt(String path) {
            String[] parts = path.split("\\.");
            SppLocalVar field = parameters.get(parts[0]);
            for (int i = 1; i < parts.length; i++)
                field = field != null && field.getType() instanceof SppClass type ? type.getField(parts[i]) : null;
            return field;
        }

        private void add(String path, SppLocalVar field, String keyOf, String keyOwner) {
            var entry = entry(path, field, keyOf, keyOwner);
            // An array of values crosses the wire whole: every field of its element, by the same rule, in name order.
            // Never refused here: a shape the push wire cannot carry is refused by the unit generator and the loaders.
            if (field.getArrayDimension() == 1 && keyOf == null && field.getType() instanceof SppClass element) {
                var elements = new TreeMap<String, Map<String, Object>>();
                for (var member : element.getSppFieldList())
                    if (!member.isSyntheticRolePerformer())
                        elements.put(member.getName(), entry(member.getName(), member, null, null));
                entry.put("elements", List.copyOf(elements.values()));
            }
            inputs.putIfAbsent(path, entry);
        }

        private static boolean nullable(SppLocalVar field) {
            if (field.getArrayDimension() != 0) return true;
            String type = field.getType().getName();
            if (field instanceof SppField member && NumericBinding.isNumeric(type))
                return member.isNullableNumeric();
            return !java.util.Set.of("boolean", "short", "int", "long").contains(type);
        }

        private static Map<String, Object> entry(String path, SppLocalVar field, String keyOf, String keyOwner) {
            var entry = new LinkedHashMap<String, Object>();
            entry.put("path", path);
            entry.put("type", field.getType().getName());
            entry.put("dimensions", field.getArrayDimension());
            entry.put("nullable", keyOf == null && nullable(field));
            if (keyOf != null) {
                entry.put("keyOf", keyOf);
                entry.put("keyOwner", keyOwner);
            }
            var numeric = arithmeticDimensions(field);
            if (numeric != null) {
                entry.put("precision", numeric[0]);
                entry.put("scale", numeric[1]);
            }
            if (field instanceof SppField member && member.getDefaultStringLength() != null)
                entry.put("length", member.getDefaultStringLength());
            if (field.getType() instanceof SppEnum enumeration)
                entry.put("members", enumeration.getItems().stream().map(SppEnumItem::getWireValue)
                        .filter(java.util.Objects::nonNull).toList());
            return entry;
        }
    }

    /** The shape shared by the hosted input schema and generated plan arithmetic. */
    public static int[] arithmeticDimensions(SppLocalVar field) {
        String physical = field.getPhysicalNumericSpecification();
        if (physical != null && field.getDeclaredRoundingMode() == null) {
            int[] dimensions = NumericBinding.dimensions(physical);
            if (dimensions != null) return dimensions;
        }
        return NumericBinding.dimensions(field.getDeclaredNumericSpecification());
    }
}
