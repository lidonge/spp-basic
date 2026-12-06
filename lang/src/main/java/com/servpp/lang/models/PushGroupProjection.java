package com.servpp.lang.models;

import com.servpp.lang.models.app.NumericBinding;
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
            if (unit instanceof SppService service && service.isDeclaredQuantumService())
                services.put(service.getFuncName(), service);

        var keys = new TreeMap<String, List<String>>();
        var primary = rules.getPrimaryKeys();
        if (primary != null) for (var key : primary.getKeys())
            keys.computeIfAbsent(key.getOwnerTypeName(), ignored -> new ArrayList<>()).add(key.getObjectPath());
        for (var tableGroup : rules.getAppTables()) for (var table : tableGroup.getAppTableList())
            if (table.getEntity() != null && !table.getPrimaryKeys().isEmpty())
                keys.put(table.getEntity().getName(), table.getPrimaryKeys().stream()
                        .map(key -> key.getObjectPath()).toList());

        var groups = new LinkedHashMap<String, Object>();
        for (var group : rules.getPushGroups()) {
            var members = new LinkedHashMap<String, Object>();
            for (String name : group.services()) {
                var service = services.get(name);
                var projection = new Projection(keys);
                projection.scan(service);
                var schedule = service.scheduleInvocations().stream()
                        .map(invocation -> Map.of("service", invocation.target().getFuncName(),
                                "arguments", invocation.argumentIndices())).toList();
                members.put(name, Map.of("inputs", projection.inputs.values().stream().toList(),
                        "outputs", List.copyOf(projection.outputs), "after", schedule));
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
        private final TreeSet<String> outputs = new TreeSet<>();
        private final TreeSet<String> wholeValues = new TreeSet<>();

        Projection(Map<String, List<String>> keys) { this.keys = keys; }

        void scan(SppService service) {
            var bindings = new LinkedHashMap<String, Origin>();
            for (var parameter : service.getServiceBody().getSppLocalVarList()) {
                parameters.put(parameter.getName(), parameter);
                bindings.put(parameter.getName(), new Origin(parameter.getName(), null, null));
            }
            scan(service, bindings);
        }

        private void scan(SppService service, Map<String, Origin> bindings) {
            statements(service.getDeclaredJavaStatements(), bindings);
            for (var invocation : service.scheduleInvocations()) {
                var actual = service.getServiceBody().getSppLocalVarList();
                var formal = invocation.target().getServiceBody().getSppLocalVarList();
                var scheduled = new LinkedHashMap<String, Origin>();
                for (int i = 0; i < formal.size(); i++) {
                    var origin = bindings.get(actual.get(invocation.argumentIndices().get(i)).getName());
                    if (origin != null) scheduled.put(formal.get(i).getName(), origin);
                }
                scan(invocation.target(), scheduled);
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
                        scan(call.callee, called);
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
                            outputs.add(path);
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

        /** Stop at the first keyed quantum participant, even inside an external wrapper. */
        private boolean project(String path, boolean keyOnly) {
            String[] parts = path.split("\\.");
            SppLocalVar field = parameters.get(parts[0]);
            String prefix = parts[0];
            for (int i = 1; field != null; i++) {
                var type = field.getType();
                var primary = keys.get(type.getName());
                if (field.getArrayDimension() == 0 && primary != null && type instanceof SppClass participant
                        && participant.getSppFieldList().stream().anyMatch(SppField::isQuantum)) {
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
            var entry = new LinkedHashMap<String, Object>();
            entry.put("path", path);
            entry.put("type", field.getType().getName());
            entry.put("dimensions", field.getArrayDimension());
            entry.put("nullable", keyOf == null && (field.getArrayDimension() != 0
                    || !java.util.Set.of("boolean", "short", "int", "long").contains(field.getType().getName())));
            if (keyOf != null) {
                entry.put("keyOf", keyOf);
                entry.put("keyOwner", keyOwner);
            }
            var numeric = NumericBinding.dimensions(field.getDeclaredNumericSpecification());
            if (numeric != null) {
                entry.put("precision", numeric[0]);
                entry.put("scale", numeric[1]);
            }
            if (field instanceof SppField member && member.getDefaultStringLength() != null)
                entry.put("length", member.getDefaultStringLength());
            if (field.getType() instanceof SppEnum enumeration)
                entry.put("members", enumeration.getItems().stream().map(SppEnumItem::getWireValue)
                        .filter(java.util.Objects::nonNull).toList());
            inputs.putIfAbsent(path, entry);
        }
    }
}
