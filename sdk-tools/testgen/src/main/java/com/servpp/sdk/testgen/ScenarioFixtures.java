package com.servpp.sdk.testgen;

import com.servpp.lang.antlr.SppParser;
import com.servpp.service.repository.CompositeObjectId;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppRoleMapper;
import com.servpp.lang.models.app.AppTable;
import com.servpp.lang.models.app.RepositoryHydrationRule;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Builds scenario seeds from the compiler's repository bindings. */
final class ScenarioFixtures {
    record Row(String entity, String key, Map<String, Object> fields) { }
    record Setup(Model.Scenario scenario, Map<String, Object> request) { }

    private final Model model;

    ScenarioFixtures(Model model) { this.model = model; }

    List<Row> rows(Model.Scenario scenario, Map<String, Map<String, Object>> request, int profile,
                   Map<String, Object> baseline) {
        var inputs = new LinkedHashMap<SppClass, Map<String, Object>>();
        for (var param : scenario.params()) {
            if (param.type().array() == 0 && param.type().unit() instanceof SppClass cls && request.containsKey(param.name()))
                inputs.putIfAbsent(cls, request.get(param.name()));
        }
        var rows = new LinkedHashMap<String, Row>();
        var active = new LinkedHashSet<String>();
        var computed = new LinkedHashMap<String, Object>();
        for (var call : scenario.calls()) {
            var service = call.getCallee();
            if (service == null) continue;
            var calculation = model.services.get(service.getFuncName());
            if (calculation != null && calculation.kind().equals("calculate")) {
                calculateKeys(call, calculation, request, computed);
                continue;
            }
            if (service.getScopeItem() == null) continue;
            for (var read : service.getScopeItem().getRepositoryHydrationRules()) {
                var entity = model.entities.get(read.objectType());
                if (entity == null) continue;
                var fields = Generator.fieldMap(entity.type(), 2, 0);
                if (profile == 2) fields.replaceAll((k, v) -> v instanceof List<?> ? List.of() : v);
                for (var param : scenario.params()) {
                    if (param.type().unit() != entity.type() || param.type().array() != 0) continue;
                    String prefix = param.name() + ".";
                    baseline.forEach((path, value) -> {
                        if (path.startsWith(prefix) && value != Expr.UNSET)
                            set(fields, path.substring(prefix.length()), value);
                    });
                }
                var input = inputs.get(entity.type());
                if (input != null) copyKeys(entity, input, fields);
                for (var key : read.keyTargets()) {
                    if (key.op() != RepositoryHydrationRule.Op.EQ || key.argumentIndex() < 0
                            || key.argumentIndex() >= call.getSppParameterList().size()
                            || key.getObjectIdPath().contains("@") || key.getRepositoryObjectIdPath().contains("@")) continue;
                    String argument = call.getSppParameterList().get(key.argumentIndex()).getParticipantWireName();
                    String path = argument + "." + key.getObjectIdPath();
                    Object value = computed.getOrDefault(path, at(request, path));
                    if (value == null) continue;
                    String target = key.getRepositoryObjectIdPath();
                    // A platform column may be addressed through a declared business write key.
                    if (!hasFieldPath(entity.type(), target) && entity.keys().contains(key.getObjectIdPath()))
                        target = key.getObjectIdPath();
                    if (hasFieldPath(entity.type(), target)) set(fields, target, value);
                }
                copyReferences(entity.type(), fields, inputs, 0);
                if (profile >= 4)
                    applyRowLiterals(entity.type(), fields, profile - 4, profile != 6, 0);
                seed(entity, fields, rows, active);
            }
        }
        return List.copyOf(rows.values());
    }

    /** Rows with a private generated identity need their normal creator to link them to a parent. */
    Setup setup(Model.Scenario scenario, List<Row> rows) {
        for (var child : List.copyOf(rows)) {
            var childType = model.entities.get(child.entity());
            if (childType == null || !childType.generatedKey() || !childType.keys().isEmpty()) continue;
            var parent = rows.stream().filter(row -> model.entities.get(row.entity()).type().getSppFieldList().stream()
                    .anyMatch(field -> field.getArrayDimension() == 1 && field.getType() == childType.type()
                            && row.fields().get(field.getName()) instanceof List<?> list && !list.isEmpty()))
                    .findFirst().orElse(null);
            if (parent == null) continue;
            var references = childType.type().getSppFieldList().stream()
                    .filter(field -> child.fields().get(field.getName()) instanceof Map<?, ?>
                            && model.entities.containsKey(field.getType().getName()))
                    .map(field -> field.getType().getName()).collect(java.util.stream.Collectors.toSet());
            var creator = model.scenarios.values().stream().filter(s -> !s.name().equals(scenario.name()))
                    .filter(s -> references.stream().allMatch(reference -> s.params().stream()
                            .anyMatch(param -> param.type().array() == 0 && param.typeName().equals(reference))))
                    .filter(s -> buildsMember(s, child.entity()))
                    .filter(s -> s.calls().stream().anyMatch(call -> call.getCallee() != null && call.getCallee().getScopeItem() != null
                            && call.getCallee().getScopeItem().getPersistenceRules().stream().anyMatch(write ->
                            write.objectType().equals(child.entity()) && write.operation().equals("insert"))))
                    .min(java.util.Comparator.comparingInt((Model.Scenario s) -> s.calls().size())
                            .thenComparing(Model.Scenario::name)).orElse(null);
            if (creator == null) continue;
            var request = new LinkedHashMap<String, Object>();
            for (var param : creator.params()) {
                if (param.type().array() != 0 || !(param.type().unit() instanceof SppClass cls)) continue;
                var fields = Generator.fieldMap(cls, 0, 0);
                rows.stream().filter(row -> row.entity().equals(cls.getName())).findFirst()
                        .ifPresent(row -> copyKeys(model.entities.get(row.entity()), row.fields(), fields));
                request.put(param.name(), fields);
            }
            for (var field : model.entities.get(parent.entity()).type().getSppFieldList())
                if (field.getArrayDimension() == 1 && field.getType() == childType.type()) parent.fields().put(field.getName(), List.of());
            rows.remove(child);
            return new Setup(creator, request);
        }
        return null;
    }

    private boolean buildsMember(Model.Scenario scenario, String entity) {
        for (var call : scenario.calls()) {
            if (call.getCallee() == null) continue;
            var service = model.services.get(call.getCallee().getFuncName());
            if (service == null || !service.kind().equals("calculate")) continue;
            var nodes = org.antlr.v4.runtime.tree.Trees.getDescendants(service.tree().calculationBody());
            boolean declaresRows = nodes.stream().filter(SppParser.CalculationLocalContext.class::isInstance)
                    .anyMatch(local -> local.getChildCount() > 3 && local.getChild(0).getText().equals(entity)
                            && local.getChild(1).getText().equals("["));
            if (declaresRows && nodes.stream().anyMatch(SppParser.ObjectLiteralContext.class::isInstance)) return true;
        }
        return false;
    }

    private final Map<String, Map<String, List<String>>> rowLiterals = new LinkedHashMap<>();

    private void applyRowLiterals(SppClass type, Map<String, Object> fields, int variant, boolean nested, int depth) {
        if (depth >= 3) return;
        var entity = model.entities.get(type.getName());
        var literals = rowLiterals.computeIfAbsent(type.getName(), this::findRowLiterals);
        literals.forEach((field, values) -> {
            if (entity == null || !entity.keys().contains(field)) fields.put(field, values.get(Math.min(variant, values.size() - 1)));
        });
        if (!nested) return;
        for (var field : type.getSppFieldList()) {
            if (field.getArrayDimension() != 1 || !(field.getType() instanceof SppClass element)
                    || !(fields.get(field.getName()) instanceof List<?> items)) continue;
            for (var item : items)
                if (item instanceof Map<?, ?> row) applyRowLiterals(element, mutable(row), variant, true, depth + 1);
        }
    }

    private Map<String, List<String>> findRowLiterals(String type) {
        var result = new LinkedHashMap<String, List<String>>();
        for (var service : model.services.values()) {
            if (!service.kind().equals("check")) continue;
            for (var node : org.antlr.v4.runtime.tree.Trees.getDescendants(service.tree().calculationBody())) {
                if (!(node instanceof SppParser.CalculationStatementContext loop) || loop.calculationLocal() == null
                        || !loop.getStart().getText().equals("for") || loop.calculationLocal().getChildCount() != 2
                        || !loop.calculationLocal().getChild(0).getText().equals(type)) continue;
                String prefix = loop.calculationLocal().getChild(1).getText() + ".";
                for (var child : org.antlr.v4.runtime.tree.Trees.getDescendants(loop)) {
                    if (!(child instanceof SppParser.LogicEqualsExprContext equal) || !equal.getChild(1).getText().equals("==")) continue;
                    String path = equal.expression(0).getText(), literal = equal.expression(1).getText();
                    if (!path.startsWith(prefix) || !literal.startsWith("\"")) continue;
                    String field = path.substring(prefix.length());
                    if (!field.matches("[a-zA-Z_][a-zA-Z_0-9]*")) continue;
                    String value = (String) Expr.constant(literal);
                    var values = result.computeIfAbsent(field, ignored -> new ArrayList<>());
                    if (!values.contains(value)) values.add(value);
                }
            }
        }
        return result;
    }

    private void calculateKeys(com.servpp.lang.models.SppServiceCall call, Model.Service service, Map<?, ?> request,
                               Map<String, Object> computed) {
        var arguments = new LinkedHashMap<String, String>();
        for (int i = 0; i < Math.min(service.params().size(), call.getSppParameterList().size()); i++)
            arguments.put(service.params().get(i).name(), call.getSppParameterList().get(i).getParticipantWireName());
        var expr = new Expr(model, service);
        for (var statement : service.tree().calculationBody().calculationStatement()) {
            var assignment = statement.calculationAssignment();
            if (assignment == null || assignment.expression() == null || !assignment.getChild(1).getText().equals("=")) continue;
            String target = boundPath(assignment.qualifiedName().getText(), arguments);
            if (target == null) continue;
            var inputs = new LinkedHashMap<String, Object>();
            try {
                for (var node : org.antlr.v4.runtime.tree.Trees.getDescendants(assignment.expression())) {
                    if (!(node instanceof SppParser.PrimExprContext part)) continue;
                    String field = expr.path(part);
                    if (field == null) continue;
                    String source = boundPath(field, arguments);
                    if (source == null) throw new Expr.Unsupported(field);
                    Object value = computed.getOrDefault(source, at(request, source));
                    if (value == null) throw new Expr.Unsupported(field);
                    inputs.put(field, value);
                }
                computed.put(target, expr.eval(assignment.expression(), inputs));
            } catch (Expr.Unsupported | ArithmeticException unsupported) {
                computed.remove(target);
            }
        }
    }

    private static String boundPath(String path, Map<String, String> arguments) {
        int dot = path.indexOf('.');
        if (dot < 0) return null;
        var argument = arguments.get(path.substring(0, dot));
        return argument == null ? null : argument + path.substring(dot);
    }

    private static boolean hasFieldPath(SppClass owner, String path) {
        var parts = path.split("\\.", 2);
        var field = Model.fieldOf(owner, parts[0]);
        return field != null && (parts.length == 1 || field.getType() instanceof SppClass inner && hasFieldPath(inner, parts[1]));
    }

    private void seed(Model.Entity entity, Map<String, Object> fields, Map<String, Row> rows, Set<String> active) {
        var parts = new ArrayList<String>();
        for (String path : entity.keys()) {
            Object value = path.equals("@singleton") ? "singleton" : at(fields, path);
            if (value == null || value instanceof List<?> || value instanceof Map<?, ?> || value.toString().isBlank()) return;
            parts.add(value.toString());
        }
        String key = switch (parts.size()) {
            case 0 -> entity.generatedKey() ? "generated" : "";
            case 1 -> parts.getFirst();
            default -> CompositeObjectId.encode(parts);
        };
        String identity = entity.type().getName() + " " + key;
        if (key.isEmpty() || rows.containsKey(identity) || !active.add(identity)) return;
        var table = model.domain.resolveAppTable(entity.type().getName());
        if (table != null) {
            for (var field : entity.type().getSppFieldList()) {
                if (!(field.getType() instanceof SppClass nested)
                        || "snapshot".equals(table.getMappedStorageModes().get(field.getName()))) continue;
                var reference = model.entities.get(nested.getName());
                if (reference == null) continue;
                Object value = fields.get(field.getName());
                if (value instanceof Map<?, ?> object) seed(reference, mutable(object), rows, active);
                if (value instanceof List<?> list)
                    for (var item : list) if (item instanceof Map<?, ?> object) seed(reference, mutable(object), rows, active);
            }
        }
        for (var unit : model.domain.getMapsOfClass().values()) {
            if (!(unit instanceof SppRoleMapper mapper) || mapper.getRole() != entity.type()
                    || !mapper.getValueProjection()) continue;
            var performer = model.entities.get(mapper.getValueSourceName());
            if (performer == null) continue;
            var facts = new LinkedHashMap<String, Object>();
            mapper.valueFields().forEach((roleField, performerField) -> {
                Object value = fields.get(roleField.getName());
                if (value != null) facts.put(performerField.getName(), value);
            });
            seed(performer, facts, rows, active);
        }
        rows.put(identity, new Row(entity.type().getName(), key, fields));
        active.remove(identity);
    }

    private void copyReferences(SppClass cls, Map<String, Object> fields,
                                Map<SppClass, Map<String, Object>> inputs, int depth) {
        if (depth >= 3) return;
        for (var field : cls.getSppFieldList()) {
            if (!(field.getType() instanceof SppClass nested)) continue;
            Object value = fields.get(field.getName());
            if (value instanceof Map<?, ?> map) copyReference(nested, mutable(map), inputs, depth + 1);
            if (value instanceof List<?> list) {
                for (var item : list) if (item instanceof Map<?, ?> map) copyReference(nested, mutable(map), inputs, depth + 1);
            }
        }
    }

    private void copyReference(SppClass cls, Map<String, Object> fields,
                               Map<SppClass, Map<String, Object>> inputs, int depth) {
        var entity = model.entities.get(cls.getName());
        var input = inputs.get(cls);
        if (entity != null && input != null) copyKeys(entity, input, fields);
        copyReferences(cls, fields, inputs, depth);
    }

    private static void copyKeys(Model.Entity entity, Map<String, Object> input, Map<String, Object> fields) {
        for (String key : entity.keys()) {
            Object value = at(input, key);
            if (value != null) set(fields, key, value);
            else {
                value = at(fields, key);
                if (value != null) set(input, key, value);
            }
        }
    }

    static Object at(Map<?, ?> fields, String path) {
        Object value = fields;
        for (String part : path.split("\\.")) {
            if (!(value instanceof Map<?, ?> map)) return null;
            value = map.get(part);
            if (value == null && !map.containsKey(part)) {
                for (var entry : map.entrySet()) if (part.equalsIgnoreCase(entry.getKey().toString())) {
                    value = entry.getValue();
                    break;
                }
            }
        }
        return value;
    }

    static void set(Map<String, Object> fields, String path, Object value) {
        String[] parts = path.split("\\.");
        for (int i = 0; i < parts.length - 1; i++) {
            Object child = fields.get(parts[i]);
            if (!(child instanceof Map<?, ?>)) {
                child = new LinkedHashMap<String, Object>();
                fields.put(parts[i], child);
            }
            fields = mutable((Map<?, ?>) child);
        }
        fields.put(parts[parts.length - 1], value);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mutable(Map<?, ?> fields) { return (Map<String, Object>) fields; }

    static void zeroNumbers(Map<String, Object> fields, SppClass cls, AppTable table) {
        for (var field : cls.getSppFieldList()) {
            var type = Model.type(field);
            boolean key = table != null && table.getPrimaryKeys().stream().anyMatch(k -> k.getObjectPath().equals(field.getName()));
            if (type.numeric() && type.array() == 0 && !key)
                fields.put(field.getName(), Expr.scaled(BigDecimal.ZERO, type));
        }
    }
}
