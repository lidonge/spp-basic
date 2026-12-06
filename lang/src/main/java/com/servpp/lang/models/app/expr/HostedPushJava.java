package com.servpp.lang.models.app.expr;

import com.servpp.calc.CalcTree;
import com.servpp.lang.models.PushSchedulePlan;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppCompilationUnit;
import com.servpp.lang.models.SppConstant;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppEnum;
import com.servpp.lang.models.SppField;
import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.app.NumericBinding;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.stream.Collectors;

/** Lowers checked quantum-update statements to the hosted push invocation SPI. */
public final class HostedPushJava {
    public record Source(String className, String java) { }

    private final SppDomain domain;
    private final Map<String, SppService> services = new LinkedHashMap<>();
    private final Map<String, SppClass> participants = new LinkedHashMap<>();
    private final Map<String, SppService> functions = new LinkedHashMap<>();
    private final StringBuilder helpers = new StringBuilder();
    private final Map<String, String> numbers = new LinkedHashMap<>();
    private Set<SppLocalVar> assignedLocals = Set.of();
    private int temporary;

    private HostedPushJava(SppDomain domain) {
        this.domain = domain;
        for (var unit : domain.getMapsOfClass().values()) {
            if (unit instanceof SppService service && service.hasBusinessImplementation())
                services.put(service.getFuncName(), service);
        }
    }

    public static Source generate(SppDomain domain, String group, Map<String, Object> projection) {
        return new HostedPushJava(domain).source(domain.getName(), group, projection);
    }

    private Source source(String domain, String group, Map<String, Object> projection) {
        String packageName = "spp.gen." + javaName(domain);
        String className = "Push_" + javaName(group);
        var members = CalcTree.map(projection, "services");
        var methods = new StringBuilder();
        var counts = new StringBuilder();
        var bindingCounts = new StringBuilder();
        var bind = new StringBuilder();
        var dispatch = new StringBuilder();
        var results = new StringBuilder();
        for (var entry : members.entrySet()) {
            String name = entry.getKey();
            var service = services.get(name);
            if (service == null) throw unsupported("service " + name);
            functions.put(name, service);
            var parameters = service.getServiceBody().getSppLocalVarList();
            var plan = new PushSchedulePlan(service);
            var scope = new LinkedHashMap<String, SppLocalVar>();
            var array = new StringJoiner(", ", "new Object[] {", "}");
            var args = new StringJoiner(", ");
            args.add("call");
            counts.append("if (").append(quote(name)).append(".equals(service)) return ").append(parameters.size()).append(";\n");
            if (plan.resultCount() > 0)
                bindingCounts.append("if (").append(quote(name)).append(".equals(service)) return ")
                        .append(parameters.size() + plan.resultCount()).append(";\n");
            bind.append("if (").append(quote(name)).append(".equals(service)) {\n");
            results.append("if (").append(quote(name)).append(".equals(service)) {\n");
            for (int i = 0; i < parameters.size(); i++) {
                var parameter = parameters.get(i);
                if (!participant(parameter.getType()) || parameter.getArrayDimension() != 0)
                    throw unsupported("parameter " + parameter.getName());
                String nameInJava = variable(parameter.getName(), false);
                scope.put(nameInJava, parameter);
                array.add(nameInJava);
                String type = javaType(parameter.getType());
                args.add("(" + type + ") arguments[" + i + "]");
                results.append(type).append(" ").append(nameInJava).append(" = (").append(type)
                        .append(") arguments[").append(i).append("];\n");
            }
            var layout = CalcTree.map(entry.getValue());
            bind(bind, parameters, CalcTree.list(layout, "inputs"));
            for (var value : plan.values()) {
                String variable = variable(value.name(), false);
                scope.put(variable, value.parameter());
                if (value.fresh()) {
                    array.add("null");
                    String type = javaType(value.parameter().getType());
                    results.append(type).append(" ").append(variable).append(" = (").append(type)
                            .append(") arguments[").append(parameters.size() + value.resultIndex()).append("];\n");
                }
            }
            bind.append("return ").append(array).append(";\n}\n");
            dispatch.append("if (").append(quote(name)).append(".equals(service)) {");
            if (plan.explicit()) {
                dispatch.append("\n");
                dispatch(dispatch, parameters, plan, scope);
            } else {
                dispatch.append(" run_").append(javaName(name)).append("(").append(args).append("); ");
            }
            dispatch.append("return; }\n");
            var outputSources = layout.containsKey("outputSources") ? CalcTree.map(layout, "outputSources") : Map.of();
            int outputSlot = 0;
            for (String path : CalcTree.<String>list(layout, "outputs")) {
                String[] parts = outputSources.getOrDefault(path, path).toString().split("\\.");
                var root = scope.get(variable(parts[0], false));
                if (root == null) throw unsupported("output " + path);
                results.append("call.output(").append(outputSlot++).append(", ")
                        .append(read(root, variable(parts[0], false), parts, 1)).append(");\n");
            }
            results.append("return;\n}\n");
        }
        var generated = new java.util.HashSet<String>();
        while (generated.size() < functions.size()) {
            var next = functions.entrySet().stream().filter(entry -> !generated.contains(entry.getKey())).findFirst().orElseThrow();
            method(methods, next.getValue());
            generated.add(next.getKey());
        }
        var retiring = retirementTypes();
        var retirement = retirementMethods(retiring);
        var layouts = layouts(retiring);
        var constants = new StringBuilder();
        numbers.forEach((value, name) -> constants.append("private static final BigDecimal ").append(name)
                .append(" = HostedPushNumbers.literal(").append(quote(value)).append(");\n"));
        String badService = "throw new IllegalArgumentException(\"PUSH_SERVICE_UNKNOWN\");";
        String bindingMethod = bindingCounts.isEmpty() ? "" : """
                    public int bindingCount(String service) {
                        %s
                        return parameterCount(service);
                    }
                """.formatted(bindingCounts);
        String java = """
                package %s;

                import com.servpp.calc.CalcRejection;
                import com.servpp.hosted.spi.HostedPushInvocation;
                import com.servpp.hosted.spi.HostedPushRow;
                import com.servpp.hosted.spi.HostedPushRow.LocalArray;
                import com.servpp.hosted.spi.PushDecimal;
                import com.servpp.hosted.spi.HostedPushNumbers;
                import com.servpp.hosted.spi.HostedPushUnit;
                import java.math.BigDecimal;
                import java.math.RoundingMode;
                import java.util.ArrayList;
                import java.util.List;
                import java.util.Objects;

                public final class %s implements HostedPushUnit {
                    %s
                    %s
                    public int parameterCount(String service) {
                        %s
                        return -1;
                    }
                    %s
                    public Object[] bind(String service, HostedPushInvocation call) {
                        %s
                        %s
                    }
                    public void execute(String service, Object[] arguments, HostedPushInvocation call) {
                        %s
                        %s
                    }
                    public void results(String service, Object[] arguments, HostedPushInvocation call) {
                        %s
                        %s
                    }
                    %s
                    %s
                    %s
                }
                """.formatted(packageName, className, constants, layouts, counts, bindingMethod, bind, badService, dispatch, badService,
                results, badService, methods, retirement, helpers);
        return new Source(packageName + "." + className, java);
    }

    private void dispatch(StringBuilder out, List<SppLocalVar> parameters, PushSchedulePlan plan,
                          Map<String, SppLocalVar> scope) {
        for (int i = 0; i < parameters.size(); i++) {
            var parameter = parameters.get(i);
            String type = javaType(parameter.getType());
            out.append(type).append(" ").append(variable(parameter.getName(), false)).append(" = (").append(type)
                    .append(") arguments[").append(i).append("];\n");
        }
        for (var step : plan.steps()) {
            for (var value : step.newValues()) {
                String type = javaType(value.parameter().getType());
                String name = variable(value.name(), false);
                if (value.fresh()) {
                    out.append(type).append(" ").append(name).append(" = call.create(new ").append(type).append("());\n");
                    out.append("arguments[").append(parameters.size() + value.resultIndex()).append("] = ").append(name).append(";\n");
                } else {
                    String key = "null";
                    if (value.owner() != null) {
                        String owner = variable(value.owner(), false);
                        var field = field((SppClass) scope.get(owner).getType(), value.resident().key());
                        key = name + "_key";
                        out.append("Object ").append(key).append(" = ").append(owner).append(".field(")
                                .append(slot(field)).append(");\n");
                        out.append("if (").append(key).append(" == null) throw new CalcRejection(\"PUSH_PARTICIPANT_NOT_FOUND\");\n");
                    }
                    out.append(type).append(" ").append(name).append(" = (").append(type).append(") call.resident(")
                            .append(quote(value.resident().type())).append(", ").append(key).append(");\n");
                }
            }
            out.append("run_").append(javaName(step.service().getFuncName())).append("(call");
            for (String name : step.arguments()) out.append(", ").append(variable(name, false));
            out.append(");\n");
        }
    }

    private void bind(StringBuilder out, List<SppLocalVar> parameters, List<Map<String, Object>> inputs) {
        var owners = new LinkedHashMap<String, List<String>>();
        var rows = new LinkedHashMap<String, SppClass>();
        for (var parameter : parameters) rows.put(parameter.getName(), (SppClass) parameter.getType());
        for (var input : inputs) {
            String path = CalcTree.text(input, "path");
            String[] parts = path.split("\\.");
            String parent = parts[0];
            for (int i = 1; i <= parts.length; i++) {
                var type = rows.get(parent);
                if (input.containsKey("keyOf") && type != null && type.getName().equals(input.get("keyOf"))) {
                    owners.computeIfAbsent(parent, ignored -> new ArrayList<>()).add(path);
                    break;
                }
                if (i == parts.length - 1) break;
                var child = field(type, parts[i]);
                if (child.getArrayDimension() != 0 || !(child.getType() instanceof SppClass model))
                    throw unsupported("projected input " + path);
                parent += "." + child.getName();
                rows.putIfAbsent(parent, model);
            }
        }
        for (var row : rows.entrySet()) {
            String path = row.getKey();
            String variable = bindingVariable(path);
            var keys = owners.get(path);
            String type = javaType(row.getValue());
            out.append(type).append(" ").append(variable).append(" = ");
            if (keys == null) out.append("call.create(new ").append(type).append("());\n");
            else if (keys.size() == 1) out.append("(").append(type).append(") call.keyed(")
                    .append(indexOf(inputs, keys.get(0))).append(", ").append(typeId(row.getValue())).append(");\n");
            else out.append("(").append(type).append(") call.keyed(")
                    .append(keys.stream().map(HostedPushJava::quote).collect(Collectors.joining(", "))).append(");\n");
            int separator = path.lastIndexOf('.');
            if (separator >= 0) {
                String parent = path.substring(0, separator);
                var destination = field(rows.get(parent), path.substring(separator + 1));
                out.append(write(bindingVariable(parent), destination, variable)).append("\n");
            }
        }
        for (var input : inputs) {
            if (input.containsKey("keyOf")) continue;
            String path = CalcTree.text(input, "path");
            int separator = path.lastIndexOf('.');
            if (separator < 0 || CalcTree.integer(input, "dimensions") != 0) throw unsupported("projected input " + path);
            String parent = path.substring(0, separator);
            var field = field(rows.get(parent), path.substring(separator + 1));
            out.append(bindWrite(bindingVariable(parent), rows.get(parent), field, "call.input(" + indexOf(inputs, path) + ")"))
                    .append("\n");
        }
    }

    private static int indexOf(List<Map<String, Object>> inputs, String path) {
        for (int index = 0; index < inputs.size(); index++)
            if (path.equals(CalcTree.text(inputs.get(index), "path"))) return index;
        throw new IllegalStateException("Unknown projected input " + path);
    }

    private int typeId(SppClass type) {
        int index = 0;
        for (var candidate : participants.values()) {
            if (candidate == type || candidate.getName().equals(type.getName())) return index;
            index++;
        }
        throw new IllegalStateException("Unknown participant " + type.getName());
    }

    /** A bind-time row is not linked anywhere yet, so scalar inputs are plain field stores. */
    private String bindWrite(String owner, SppClass type, SppField field, String value) {
        boolean leaf = type != null && type.getRetireCondition() == null
                && type.getSppFieldList().stream().noneMatch(member -> participant(member.getType()) || member.getArrayDimension() != 0);
        if (!leaf || field.isQuantum() || participant(field.getType()) || field.getArrayDimension() != 0)
            return write(owner, field, value);
        String source = numeric(field.getType()) ? "HostedPushNumbers.decimal(" + value + ")" : value;
        if (compact(field)) return owner + "." + member(field) + " = " + word(field, source, rounding(field)) + ";";
        return "{ Object value = " + value + "; " + owner + "." + member(field) + " = " + restoreField(field) + "; }";
    }

    private void method(StringBuilder out, SppService service) {
        var scope = new LinkedHashMap<String, SppLocalVar>();
        out.append("private static void run_").append(javaName(service.getFuncName())).append("(HostedPushInvocation call");
        for (var parameter : service.getServiceBody().getSppLocalVarList()) {
            String name = variable(parameter.getName(), false);
            if (parameter.getArrayDimension() != 0) throw unsupported("calculate collection parameter");
            out.append(", ").append(javaType(parameter.getType())).append(" ").append(name);
            scope.put(name, parameter);
            if (parameter.getType() instanceof SppClass type && participant(type)) collect(type);
        }
        out.append(") {\n");
        var parameters = List.copyOf(scope.entrySet());
        var statements = service.getDeclaredJavaStatements();
        assignedLocals = new java.util.HashSet<>();
        collectLocalAssignments(statements, assignedLocals);
        statements(out, statements, scope);
        if (service.isDeclaredQuantumService()) {
            boolean retires = parameters.stream().anyMatch(parameter -> parameter.getValue().getType() instanceof SppClass type
                    && participant(type) && mayRetire(type, new java.util.HashSet<>()));
            if (retires) out.append("if (call.fast()) call.retireWritten(); else {\ncall.beginRetirement();\n");
            for (var parameter : parameters) {
                if (parameter.getValue().getType() instanceof SppClass type && participant(type)
                        && mayRetire(type, new java.util.HashSet<>()))
                    out.append("retire_").append(javaName(type.getName())).append("(call, ").append(parameter.getKey()).append(");\n");
            }
            if (retires) out.append("}\n");
        }
        String checkName = domain.getRuleBlock().getPushRollbackChecks().get(service.getFuncName());
        if (checkName != null) {
            var check = services.get(checkName);
            functions.put(checkName, check);
            var arguments = com.servpp.lang.models.app.ServiceScheduleBindings.arguments(service, check, new ArrayList<>());
            out.append("try { run_").append(javaName(checkName)).append("(call");
            for (int index : arguments) out.append(", ").append(parameters.get(index).getKey());
            out.append("); } catch (CalcRejection rejection) { call.rollback(); }\n");
        }
        out.append("}\n");
    }

    private boolean mayRetire(SppClass type, Set<SppClass> seen) {
        if (type.getRetireCondition() != null) return true;
        if (!seen.add(type)) return false;
        for (var field : type.getSppFieldList())
            if (field.getType() instanceof SppClass child && participant(child) && mayRetire(child, seen)) return true;
        return false;
    }

    private void collect(SppClass type) {
        if (participants.putIfAbsent(type.getName(), type) != null) return;
        for (var field : type.getSppFieldList()) {
            if (field.getType() instanceof SppClass child && participant(child)) collect(child);
        }
    }

    private Set<SppClass> retirementTypes() {
        var retiring = new java.util.HashSet<SppClass>();
        for (var type : participants.values())
            if (type.getRetireCondition() != null) retiring.add(type);
        while (retiring.addAll(participants.values().stream().filter(type -> type.getSppFieldList().stream()
                .anyMatch(field -> retiring.contains(field.getType()))).toList())) {
            // Propagate to every ancestor, including classes in mutually recursive layouts.
        }
        return retiring;
    }

    private static boolean localRetirementPredicate(IExpression expression) {
        return switch (expression) {
            case null -> true;
            case Literal ignored -> true;
            case EnumValue ignored -> true;
            case CalculationReference reference -> {
                String path = reference.getValue();
                String root = "$sppRetire.";
                if (path.startsWith(root)) path = path.substring(root.length());
                if ("length".equals(reference.collectionMember)) path = path.substring(0, path.lastIndexOf('.'));
                yield reference.filterReceiver == null && path.indexOf('.') < 0;
            }
            case ConditionalExpression choice -> localRetirementPredicate(choice.getCondition())
                    && localRetirementPredicate(choice.getWhenTrue()) && localRetirementPredicate(choice.getWhenFalse());
            case IOperationExpression operation -> localRetirementPredicate(operation.getLeft())
                    && localRetirementPredicate(operation.getRight());
            default -> false;
        };
    }

    private String retirementMethods(Set<SppClass> retiring) {
        var out = new StringBuilder();
        for (var type : participants.values()) {
            String name = "retire_" + javaName(type.getName());
            var scope = new LinkedHashMap<String, SppLocalVar>();
            var retired = new SppLocalVar(type, "$sppRetire");
            String row = variable(retired.getName(), false);
            scope.put(row, retired);
            out.append("private static boolean ").append(name).append("(HostedPushInvocation call, ").append(javaType(type)).append(" ")
                    .append(row).append(") {\nif (").append(row).append(" == null) return false;\n")
                    .append("if (call.visitRetirement(").append(row).append(")) {\n");
            for (var field : type.getSppFieldList()) {
                if (!(field.getType() instanceof SppClass child) || !retiring.contains(child)) continue;
                String function = "retire_" + javaName(child.getName());
                if (field.getArrayDimension() == 1) {
                    String childType = javaType(child);
                    out.append("for (int index = 0, count = call.retirementCount(").append(row).append(", ").append(slot(field))
                            .append("); index < count; index++) {\n").append(childType)
                            .append(" item = (").append(childType).append(") call.retirementCandidate(")
                            .append(row).append(", ").append(slot(field)).append(", index);\nif (")
                            .append(function).append("(call, item)) call.remove(")
                            .append(row).append(", ").append(slot(field)).append(", item);\n}\n");
                } else if (field.getArrayDimension() == 0) {
                    out.append(function).append("(call, ").append(readField(row, field)).append(");\n");
                }
            }
            out.append("}\n");
            if (type.getRetireCondition() == null) out.append("return false;\n");
            else {
                out.append("if (!(").append(expression(type.getRetireCondition(), scope)).append(")) return false;\n");
                checkRemovable(out, type, row);
                out.append("return true;\n");
            }
            out.append("}\n");
            if (type.getRetireCondition() != null) {
                out.append("private static boolean retirable_").append(javaName(type.getName())).append("(")
                        .append(javaType(type)).append(" ").append(row).append(") {\n");
                out.append("if (!(").append(expression(type.getRetireCondition(), scope)).append(")) return false;\n");
                checkRemovable(out, type, row);
                out.append("return true;\n}\n");
            }
        }
        return out.toString();
    }

    private void statements(StringBuilder out, List<IJavaStatement> statements, LinkedHashMap<String, SppLocalVar> scope) {
        for (var statement : statements) {
            switch (statement) {
                case CalculationRule rule -> {
                    out.append("if (").append(expression(rule.getCondition(), scope)).append(") {\n");
                    statements(out, rule.getWhenTrue(), new LinkedHashMap<>(scope));
                    out.append("} else {\n");
                    statements(out, rule.getWhenFalse(), new LinkedHashMap<>(scope));
                    out.append("}\n");
                }
                case CalculationControl control -> control(out, control, scope);
                case QuantumTransferStatement transfer -> {
                    var from = address(transfer.source(), scope);
                    var to = address(transfer.destination(), scope);
                    transfer(out, from, to, transfer.amount(), scope);
                }
                case RequireStatement require -> out.append("if (!(").append(expression(require.getCondition(), scope))
                        .append(")) throw new CalcRejection(").append(expression(require.getRejectionCode(), scope)).append(");\n");
                case CalculationServiceCall call -> {
                    if (call.callee == null || !call.roleBindings.isEmpty()) throw unsupported("calculate role binding");
                    functions.putIfAbsent(call.callee.getFuncName(), call.callee);
                    out.append("run_").append(javaName(call.callee.getFuncName())).append("(call");
                    for (var argument : call.resolvedArguments) out.append(", ").append(expression(argument, scope));
                    out.append(");\n");
                }
                case IOperationExpression operation when operation.getOperation() instanceof IAssignOperation assignment
                        && operation.getLeft() instanceof Reference target ->
                        assign(out, target, operation.getRight(), assignment.getAssocOperation(), scope);
                default -> throw unsupported(statement.getClass().getSimpleName());
            }
        }
    }

    private static void collectLocalAssignments(List<IJavaStatement> statements, Set<SppLocalVar> assigned) {
        for (var statement : statements) {
            switch (statement) {
                case CalculationRule rule -> {
                    collectLocalAssignments(rule.getWhenTrue(), assigned);
                    collectLocalAssignments(rule.getWhenFalse(), assigned);
                }
                case CalculationControl control -> collectLocalAssignments(control.body, assigned);
                case IOperationExpression operation when operation.getOperation() instanceof IAssignOperation
                        && operation.getLeft() instanceof CalculationReference target && target.local
                        && target.field == target.root -> assigned.add(target.root);
                default -> { }
            }
        }
    }

    private SppLocalVar localStorage(CalculationControl control, LinkedHashMap<String, SppLocalVar> scope) {
        var local = control.local;
        if (control.condition == null || !decimal(local.getType()) || precision(local) != 0
                || assignedLocals.contains(local)) return local;
        Integer scale = unitsScale(control.condition, scope);
        if (scale == null) return local;
        Word initializer = wordExpression(control.condition, scope, scale, true);
        if (initializer == null || initializer.digits > 18) return local;
        var storage = new SppLocalVar(local.getType(), local.getName());
        storage.setDeclaredNumericSpecification(local.getType().getName() + "(18," + scale + ")");
        return storage;
    }

    private void control(StringBuilder out, CalculationControl control, LinkedHashMap<String, SppLocalVar> scope) {
        switch (control.kind) {
            case EMPTY -> { }
            case BREAK -> out.append("break;\n");
            case CONTINUE -> out.append("continue;\n");
            case BLOCK -> {
                out.append("{\n");
                statements(out, control.body, new LinkedHashMap<>(scope));
                out.append("}\n");
            }
            case LOCAL -> {
                String name = variable(control.local.getName(), true);
                var local = control.local.getArrayDimension() == 0 ? localStorage(control, scope) : control.local;
                if (control.local.getArrayDimension() == 1) {
                    String element = javaType(control.local.getType());
                    out.append("LocalArray<").append(element).append("> ").append(name)
                            .append(" = call.localArray();\n");
                    if (control.condition != null)
                        replace(out, new Address(name, null), expression(control.condition, scope));
                } else {
                    boolean compact = compact(local);
                    out.append(compact ? "long" : javaType(local.getType())).append(" ").append(name);
                    if (control.condition != null) {
                        String value = compact ? units(control.condition, scope, scale(local), true) : null;
                        if (value != null) value = "HostedPushNumbers.fitWord(" + value + ", " + limit(local) + ")";
                        else {
                            value = expression(control.condition, scope);
                            value = compact ? word(local, value, rounding(local)) : convert(local, value);
                        }
                        out.append(" = ").append(value);
                    }
                    out.append(";\n");
                }
                scope.put(name, local);
                statements(out, control.body, scope);
            }
            case EACH -> {
                String name = variable(control.local.getName(), true);
                if (!participant(control.local.getType())) throw unsupported("non-participant foreach");
                String iterator = foreachIterator(control, scope);
                if (iterator == null) {
                    out.append("for (").append(javaType(control.local.getType())).append(" ").append(name)
                            .append(" : ").append(expression(control.condition, scope)).append(") {\n");
                } else {
                    String cursor = "$cursor" + temporary++;
                    out.append("for (var ").append(cursor).append(" = ").append(iterator).append("; ")
                            .append(cursor).append(".hasNext();) {\nvar ").append(name).append(" = ")
                            .append(cursor).append(".next();\n");
                }
                var nested = new LinkedHashMap<>(scope);
                nested.put(name, control.local);
                statements(out, control.body, nested);
                out.append("}\n");
            }
            default -> throw unsupported(control.kind.name());
        }
    }

    private String foreachIterator(CalculationControl control, LinkedHashMap<String, SppLocalVar> scope) {
        IExpression source = control.condition;
        boolean reverse = source instanceof OperationExpression operation && operation.collectionDimension == 1
                && operation.getLeft() == null && "-".equals(operation.getOperation().getOperator());
        if (reverse) source = ((OperationExpression) source).getRight();
        if (!(source instanceof ArrayExpression filter) || filter.member != null) return null;
        var range = range(filter, scope);
        if (range == null || !domain.usesRingArray(range.array.field)
                || mayModifyCollection(control.body, range.array.field)) return null;

        String method = "iterate_" + temporary++;
        String fallback = filter(filter, scope, true);
        if (reverse) fallback += ".reversed()";
        helpers.append("private static java.util.Iterator<").append(javaType(filter.getReturnType()))
                .append("> ").append(method).append("(HostedPushInvocation call");
        helperParameters(scope);
        helpers.append(") {\nvar ordered = ").append(range.array.owner).append(".").append(member(range.array.field))
                .append(";\nif (ordered == null || ordered.elements().isEmpty()) return List.<")
                .append(javaType(filter.getReturnType())).append(">of().iterator();\n")
                .append("var cursor = ordered.orderIterator(").append(quote(range.comparison)).append(", ")
                .append(orderBound(range, scope)).append(", ").append(reverse)
                .append(");\nreturn cursor == null ? ").append(fallback).append(".iterator() : cursor; }\n");
        return method + "(call, " + String.join(", ", scope.keySet()) + ")";
    }

    private static boolean mayModifyCollection(List<IJavaStatement> statements, SppField collection) {
        for (var statement : statements) {
            boolean modifies = switch (statement) {
                case CalculationRule rule -> mayModifyCollection(rule.getWhenTrue(), collection)
                        || mayModifyCollection(rule.getWhenFalse(), collection);
                case CalculationControl control -> mayModifyCollection(control.children(), collection);
                case CalculationServiceCall call -> true;
                case IOperationExpression operation when operation.getOperation() instanceof IAssignOperation ->
                        !(operation.getLeft() instanceof CalculationReference target) || target.field == collection;
                default -> false;
            };
            if (modifies) return true;
        }
        return false;
    }

    private void assign(StringBuilder out, Reference target, IExpression right, String compound,
                        LinkedHashMap<String, SppLocalVar> scope) {
        var address = address(target, scope);
        var field = address.field;
        var local = field == null ? scope.get(address.owner) : field;
        // An array change can also be spelled as an assignment of an array expression.
        if (local.getArrayDimension() == 1 && compound == null && right instanceof OperationExpression change
                && change.collectionDimension == 1 && change.getLeft() instanceof Reference source
                && source.getValue().equals(target.getValue())) {
            compound = change.getOperation().getOperator();
            right = change.getRight();
        }
        if (compact(local)) {
            String value = units(right, scope, scale(local), compound == null);
            if (value != null && (compound == null || "+".equals(compound) || "-".equals(compound)
                    || "%".equals(compound))) {
                if (compound != null) {
                    String left = units(target, scope, scale(local), false);
                    value = "(" + left + " " + compound + " " + value + ")";
                }
                writeWord(out, address, local, "HostedPushNumbers.fitWord(" + value + ", " + limit(local) + ")");
                return;
            }
            String product = compound == null || "+".equals(compound) || "-".equals(compound)
                    ? productArguments(right, scope) : null;
            if (product != null) {
                String operation = compound == null ? "productWord(" : "accumulateProductWord("
                        + units(target, scope, scale(local), false) + ", " + "-".equals(compound) + ", ";
                writeWord(out, address, local, "HostedPushNumbers." + operation + product
                        + ", " + scale(local) + ", " + limit(local) + ", RoundingMode." + rounding(local) + ")");
                return;
            }
        }
        if (field != null && compound == null && local.getArrayDimension() == 0 && wide(field) && !field.isQuantum()) {
            String mulAdd = wideMulAdd(right, scope);
            if (mulAdd != null) {
                out.append("call.writeField(").append(address.owner).append(", ").append(slot(field)).append(", ")
                        .append(mulAdd).append(");\n");
                return;
            }
        }
        String value = expression(right, scope);
        if (local.getArrayDimension() == 1) {
            if ("+".equals(compound) || "-".equals(compound)) {
                if ("+".equals(compound)) out.append(append(address, value)).append("\n");
                else {
                    String name = "$removed" + temporary++;
                    out.append(javaType(local.getType())).append(" ").append(name).append(" = ").append(value).append(";\n");
                    checkRemovable(out, (SppClass) local.getType(), name);
                    if (field == null) out.append(address.owner).append(".remove(").append(name).append(");\n");
                    else out.append("call.remove(").append(address.owner).append(", ").append(address.arrayField())
                                .append(", ").append(name).append(");\n");
                }
            } else replace(out, address, value);
            return;
        }
        if (compound != null && !compound.isBlank()) value = arithmetic(compound, expression(target, scope), value);
        if (field == null && compact(local))
            writeWord(out, address, local, word(local, value, rounding(local)));
        else if (field == null) out.append(address.owner).append(" = ").append(convert(local, value)).append(";\n");
        else out.append(write(address.owner, field, value)).append("\n");
    }

    private record Scaled(String code, int scale) { }

    /**
     * A transfer amount as an exact scaled word, built from word fields and BigDecimal locals with + - * only.
     * Overflow or an inexact scale reduction throws, and the caller then evaluates the BigDecimal expression.
     */
    private String amountWord(IExpression expr, LinkedHashMap<String, SppLocalVar> scope, int target) {
        var result = amountTerm(expr, scope, target);
        if (result == null || result.scale > target) return null;
        return rescaleWord(result, target);
    }

    private static String rescaleWord(Scaled word, int scale) {
        if (word.scale == scale) return word.code;
        return "Math.multiplyExact(" + word.code + ", 1" + "0".repeat(scale - word.scale) + "L)";
    }

    private Scaled amountTerm(IExpression expr, LinkedHashMap<String, SppLocalVar> scope, int target) {
        expr = unwrap(expr);
        Integer sourceScale = unitsScale(expr, scope);
        if (sourceScale != null) {
            String code = units(expr, scope, sourceScale, false);
            return code == null ? null : new Scaled(code, sourceScale);
        }
        if (expr instanceof IOperationExpression operation && operation.getLeft() != null) {
            String operator = operation.getOperation().getOperator();
            var left = amountTerm(operation.getLeft(), scope, target);
            var right = amountTerm(operation.getRight(), scope, target);
            if (left == null || right == null) return null;
            switch (operator) {
                case "+", "-" -> {
                    int common = Math.max(left.scale, right.scale);
                    String method = "+".equals(operator) ? "addExact" : "subtractExact";
                    return new Scaled("Math." + method + "(" + rescaleWord(left, common) + ", " + rescaleWord(right, common) + ")", common);
                }
                case "*" -> {
                    int scale = left.scale + right.scale;
                    if (scale > target)
                        return new Scaled("HostedPushNumbers.mulDownWord(" + left.code + ", " + right.code + ", " + (scale - target) + ")", target);
                    return new Scaled("Math.multiplyExact(" + left.code + ", " + right.code + ")", scale);
                }
                default -> { return null; }
            }
        }
        if (expr instanceof Reference reference && numericExpression(reference)
                && !(reference instanceof CalculationReference resolved
                && (resolved.field instanceof SppConstant || resolved.collectionMember != null))) {
            return new Scaled("HostedPushNumbers.exactWord(" + expression(expr, scope) + ", " + target + ")", target);
        }
        return null;
    }

    private static IExpression unwrap(IExpression expr) {
        while (expr instanceof IOperationExpression operation && operation.getLeft() == null
                && "(".equals(operation.getOperation().getOperator())) expr = operation.getRight();
        return expr;
    }

    /** A long field as a Java long, or null when the expression is not a plain integer field reference. */
    private String longField(IExpression expr, LinkedHashMap<String, SppLocalVar> scope) {
        expr = unwrap(expr);
        if (!(expr instanceof Reference reference) || !numericExpression(reference)) return null;
        if (reference instanceof CalculationReference resolved
                && (resolved.field instanceof SppConstant || resolved.collectionMember != null)) return null;
        var address = address(reference, scope);
        if (address.field == null || address.field.getArrayDimension() != 0) return null;
        if (!"Long".equals(storageType(address.field))) return null;
        return address.owner + "." + member(address.field);
    }

    /** a * K + b over long fields and an unsigned 64-bit constant, evaluated in 128 bits without BigInteger. */
    private String wideMulAdd(IExpression expr, LinkedHashMap<String, SppLocalVar> scope) {
        expr = unwrap(expr);
        if (!(expr instanceof IOperationExpression sum) || sum.getLeft() == null || !"+".equals(sum.getOperation().getOperator()))
            return null;
        var product = unwrap(sum.getLeft());
        if (!(product instanceof IOperationExpression times) || times.getLeft() == null
                || !"*".equals(times.getOperation().getOperator())) return null;
        String a = longField(times.getLeft(), scope);
        String b = longField(sum.getRight(), scope);
        var constant = unwrap(times.getRight());
        String text = switch (constant) {
            case CalculationReference reference when reference.field instanceof SppConstant c && numeric(c.getType()) -> c.getLiteral();
            case Literal literal when numericExpression(literal) -> literal.getValue();
            default -> null;
        };
        if (a == null || b == null || text == null) return null;
        try {
            var base = new java.math.BigDecimal(NumericJavaRenderer.normalizeLiteral(text)).toBigIntegerExact();
            if (base.signum() < 0 || base.bitLength() > 64) return null;
            return "HostedPushNumbers.wideMulAdd(" + a + ", " + Long.toString(base.longValue()) + "L, " + b + ")";
        } catch (ArithmeticException | NumberFormatException notInteger) {
            return null;
        }
    }

    private static void writeWord(StringBuilder out, Address address, SppLocalVar target, String value) {
        if (target.isQuantum()) throw unsupported("assignment to quantum field");
        if (address.field == null) out.append(address.owner).append(" = ").append(value).append(";\n");
        else out.append(address.owner).append(".write_").append(member(address.field))
                .append("(call, ").append(value).append(");\n");
    }

    private String productArguments(IExpression value, LinkedHashMap<String, SppLocalVar> scope) {
        if (!(value instanceof IOperationExpression product) || !"*".equals(product.getOperation().getOperator()))
            return null;
        var leftScale = unitsScale(product.getLeft(), scope);
        var rightScale = unitsScale(product.getRight(), scope);
        if (leftScale == null || rightScale == null) return null;
        String left = units(product.getLeft(), scope, leftScale, false);
        String right = units(product.getRight(), scope, rightScale, false);
        return left == null || right == null ? null : left + ", " + leftScale + ", " + right + ", " + rightScale;
    }

    private String append(Address array, String value) {
        var field = array.field;
        if (field == null) return array.owner + ".append(" + value + ");";
        String key = field.getArrayOrderKey();
        var keyField = key == null ? null : field((SppClass) field.getType(), key);
        String order = key == null ? "null" : wide(keyField) ? value + "." + member(keyField)
                : readField(value, keyField);
        if (keyField != null && compact(keyField) && domain.usesRingArray(field))
            return "call.appendWord(" + array.owner + ", " + array.arrayField() + ", " + value + ", HostedPushNumbers.requiredWord("
                    + value + "." + member(keyField) + "), " + scale(keyField) + ", " + field.isArrayUnique() + ", true);";
        return "call.append(" + array.owner + ", " + array.arrayField() + ", " + value + ", " + order
                + ", " + field.isArrayUnique() + ", " + domain.usesRingArray(field) + ");";
    }

    private void replace(StringBuilder out, Address array, String values) {
        if (array.field == null) {
            out.append(array.owner).append(".replace(").append(values).append(");\n");
            return;
        }
        String name = "$elements" + temporary++;
        out.append("{ var ").append(name).append(" = ").append(values).append(";\ncall.clear(")
                .append(array.owner).append(", ").append(array.arrayField()).append(");\n")
                .append("for (var item : ").append(name).append(") { ")
                .append(append(array, "item")).append(" }\n}\n");
    }

    private void checkRemovable(StringBuilder out, SppClass type, String value) {
        for (var field : type.getSppFieldList()) {
            if (!field.isQuantum()) continue;
            String quantity = compact(field) ? "HostedPushNumbers.zeroWord(" + value + "." + member(field) + ")"
                    : wide(field) ? "HostedPushNumbers.signWide(" + value + "." + member(field) + ")"
                    : readField(value, field) + ".signum()";
            out.append("if (").append(quantity)
                    .append(" != 0) throw new CalcRejection(\"QUANTUM_ARRAY_ELEMENT_NOT_EMPTY\");\n");
        }
    }

    private String expression(IExpression expression, LinkedHashMap<String, SppLocalVar> scope) {
        return switch (expression) {
            case EnumValue member -> quote(member.getValue());
            case Reference reference -> reference(reference, scope);
            case Literal literal -> literal(literal);
            case ConditionalExpression choice -> "(" + expression(choice.getCondition(), scope) + " ? "
                    + expression(choice.getWhenTrue(), scope) + " : " + expression(choice.getWhenFalse(), scope) + ")";
            case ParticipantConstruction value -> value.isCollection()
                    ? "List.<" + javaType(value.getReturnType()) + ">of(" + value.getElements().stream().map(item -> expression(item, scope))
                            .collect(Collectors.joining(", ")) + ")"
                    : "call.create(new " + javaType(value.getReturnType()) + "())";
            case ArrayExpression array -> selection(array, scope);
            case CalculationFunction function -> function(function, scope);
            case IOperationExpression operation -> operation(operation, scope);
            case null, default -> throw unsupported("expression " + expression);
        };
    }

    private String reference(Reference reference, LinkedHashMap<String, SppLocalVar> scope) {
        if (reference instanceof CalculationReference resolved && resolved.field instanceof SppConstant constant)
            return numeric(constant.getType()) ? number(constant.getLiteral()) : constant.getLiteral();
        if (reference instanceof CalculationReference selected && selected.collectionMember != null) {
            var path = new CalculationReference();
            path.setValue(reference.getValue().substring(0, reference.getValue().lastIndexOf('.')));
            path.local = selected.local;
            String values = reference(path, scope);
            return switch (selected.collectionMember) {
                case "length" -> "BigDecimal.valueOf(" + values + ".size())";
                case "first", "last" -> first(values, selected.collectionMember.equals("last"));
                default -> throw unsupported("collection member " + selected.collectionMember);
            };
        }
        var address = address(reference, scope);
        if (address.field == null) {
            var parameter = scope.get(address.owner);
            if (parameter.getArrayDimension() == 1)
                return address.owner + ".elements()";
            if (compact(parameter))
                return "HostedPushNumbers.decimal(" + address.owner + ", " + scale(parameter) + ")";
            return address.owner;
        }
        return readField(address.owner, address.field);
    }

    private String selection(ArrayExpression array, LinkedHashMap<String, SppLocalVar> scope) {
        if (array.member != null) {
            if (("first".equals(array.member) || "last".equals(array.member))
                    && array.source instanceof ArrayExpression filter && filter.member == null) {
                var ordered = range(filter, scope);
                if (ordered != null && "==".equals(ordered.comparison))
                    return orderLookup(filter, ordered, scope, "last".equals(array.member));
            }
            String values = array.source instanceof ArrayExpression filter && filter.member == null
                    ? filter(filter, scope, false) : expression(array.source, scope);
            return switch (array.member) {
                case "length" -> "BigDecimal.valueOf(" + values + ".size())";
                case "first", "last" -> first(values, array.member.equals("last"));
                default -> throw unsupported("array member " + array.member);
            };
        }
        return filter(array, scope, true);
    }

    private record Range(Address array, String comparison, IExpression bound) { }

    private Range range(ArrayExpression filter, LinkedHashMap<String, SppLocalVar> scope) {
        if (!(filter.source instanceof Reference source)
                || !(filter.condition instanceof IOperationExpression condition)) return null;
        var array = address(source, scope);
        String key = array.field == null ? null : array.field.getArrayOrderKey();
        if (key == null) return null;
        String comparison = condition.getOperation().getOperator();
        if (!List.of("==", "<", "<=", ">", ">=").contains(comparison)) return null;
        var left = condition.getLeft();
        var right = condition.getRight();
        if (isOrderKey(left, filter, key) && independentBound(right))
            return new Range(array, comparison, right);
        if (isOrderKey(right, filter, key) && independentBound(left)) {
            return new Range(array, switch (comparison) {
                case "<" -> ">";
                case "<=" -> ">=";
                case ">" -> "<";
                case ">=" -> "<=";
                default -> "==";
            }, left);
        }
        return null;
    }

    private static boolean isOrderKey(IExpression value, ArrayExpression filter, String key) {
        return value instanceof CalculationReference reference && key.equals(reference.getValue())
                && filter.elementName.equals(reference.filterReceiver);
    }

    private static boolean independentBound(IExpression value) {
        return value instanceof Literal literal && !"null".equals(literal.getValue())
                || value instanceof CalculationReference reference && reference.filterReceiver == null
                    && reference.collectionMember == null;
    }

    private String orderLookup(ArrayExpression array, Range range, LinkedHashMap<String, SppLocalVar> scope,
                               boolean last) {
        String method = "lookup_" + temporary++;
        String fallback = first(filter(array, scope, false), last);
        helpers.append("private static ").append(javaType(array.getReturnType())).append(" ").append(method)
                .append("(HostedPushInvocation call");
        helperParameters(scope);
        helpers.append(") {\nvar ordered = ").append(range.array.owner).append(".").append(member(range.array.field))
                .append(";\nif (ordered == null || ordered.elements().isEmpty()) return null;\n")
                .append(orderLookupCode(range, scope, last))
                .append("return ").append(fallback).append("; }\n");
        return method + "(call, " + String.join(", ", scope.keySet()) + ")";
    }

    /** The compact order-key field of the array's element, or null when keys are not scaled words. */
    private SppField wordKey(Range range) {
        String key = range.array.field.getArrayOrderKey();
        if (key == null || !(range.array.field.getType() instanceof SppClass element)) return null;
        var keyField = field(element, key);
        return compact(keyField) ? keyField : null;
    }

    /** Bound argument(s) for orderIterator: a scaled word plus its scale when the bound is a word expression. */
    private String orderBound(Range range, LinkedHashMap<String, SppLocalVar> scope) {
        var keyField = wordKey(range);
        if (keyField != null) {
            String word = units(range.bound, scope, scale(keyField), false);
            if (word != null) return word + ", " + scale(keyField);
        }
        return expression(range.bound, scope);
    }

    private String orderLookupCode(Range range, LinkedHashMap<String, SppLocalVar> scope, boolean last) {
        var keyField = wordKey(range);
        if (keyField != null) {
            String word = units(range.bound, scope, scale(keyField), false);
            if (word != null)
                return "if (ordered.hasOrderLookup()) return ordered.orderLookup(" + word + ", " + scale(keyField) + ", " + last + ");\n";
        }
        return "if (ordered.hasOrderLookup()) { Object key = " + expression(range.bound, scope)
                + "; if (key != null) return ordered.orderLookup(key, " + last + "); }\n";
    }

    private void helperParameters(LinkedHashMap<String, SppLocalVar> scope) {
        for (var parameter : scope.entrySet())
            helpers.append(", ").append(parameter.getValue().getArrayDimension() == 1
                    ? "LocalArray<" + javaType(parameter.getValue().getType()) + ">"
                    : compact(parameter.getValue()) ? "long" : javaType(parameter.getValue().getType()))
                    .append(" ").append(parameter.getKey());
    }

    private String filter(ArrayExpression array, LinkedHashMap<String, SppLocalVar> scope, boolean snapshot) {
        String method = "filter_" + temporary++;
        String source = expression(array.source, scope);
        var range = range(array, scope);
        var nested = new LinkedHashMap<>(scope);
        String element = variable(array.elementName, false);
        nested.put(element, new SppLocalVar(array.getReturnType(), array.elementName));
        String condition = expression(array.condition, nested);
        String type = javaType(array.getReturnType());
        helpers.append("private static List<").append(type).append("> ").append(method)
                .append("(HostedPushInvocation call, List<").append(type).append("> values");
        helperParameters(scope);
        helpers.append(") {\n");
        if (range != null) {
            helpers.append("if (values.isEmpty()) return values;\nvar range = ").append(range.array.owner)
                    .append(".").append(member(range.array.field)).append(".range(")
                    .append(quote(range.comparison)).append(", ").append(expression(range.bound, scope))
                    .append(", ").append(snapshot).append(");\nif (range != null) return range;\n");
        }
        helpers.append("var filtered = new ArrayList<").append(type).append(">();\nfor (")
                .append(type).append(" ").append(element).append(" : values) { if (").append(condition).append(") filtered.add(")
                .append(element).append("); } return filtered; }\n");
        return method + "(call, " + source + (scope.isEmpty() ? "" : ", " + String.join(", ", scope.keySet())) + ")";
    }

    private String first(String values, boolean last) {
        String name = last ? "last" : "first";
        String declaration = "private static <E extends HostedPushRow> E " + name + "(List<E> values)";
        if (helpers.indexOf(declaration) < 0) helpers.append(declaration).append(" { return values.isEmpty() ? null : values.")
                .append(last ? "getLast()" : "getFirst()").append("; }\n");
        return name + "(" + values + ")";
    }

    private String operation(IOperationExpression operation, LinkedHashMap<String, SppLocalVar> scope) {
        var left = operation.getLeft();
        var right = operation.getRight();
        String operator = operation.getOperation().getOperator();
        String b = expression(right, scope);
        if (left == null) return switch (operator) {
            case "(" -> "(" + b + ")";
            case "!" -> "!(" + b + ")";
            case "+" -> b;
            case "-" -> operation instanceof OperationExpression array && array.collectionDimension == 1
                    ? "(" + b + ").reversed()" : "(" + b + ").negate()";
            default -> throw unsupported("operator " + operator);
        };
        String a = expression(left, scope);
        if ("(".equals(operator)) return "(" + b + ")";
        if ("&&".equals(operator) || "||".equals(operator)) return "((" + a + ") " + operator + " (" + b + "))";
        if (List.of("==", "!=", "<", "<=", ">", ">=").contains(operator)) {
            var leftField = numericField(left, scope);
            var rightField = numericField(right, scope);
            if (leftField != null && rightField != null) {
                var x = leftField.owner + "." + member(leftField.field);
                var y = rightField.owner + "." + member(rightField.field);
                if (integer(leftField.field) && integer(rightField.field))
                    return "(HostedPushNumbers.integerWord(" + x + ") " + operator
                            + " HostedPushNumbers.integerWord(" + y + "))";
                if (wide(leftField.field) && wide(rightField.field) && scale(leftField.field) == scale(rightField.field))
                    return "(HostedPushNumbers.compareWide(" + x + ", " + leftField.field.isQuantum() + ", "
                            + y + ", " + rightField.field.isQuantum() + ") " + operator + " 0)";
            }
            if (leftField != null && leftField.field.isQuantum() && wide(leftField.field)
                    && "0L".equals(units(right, scope, 0, false)))
                return "(HostedPushNumbers.signWide(" + leftField.owner + "." + member(leftField.field) + ") " + operator + " 0)";
            if (rightField != null && rightField.field.isQuantum() && wide(rightField.field)
                    && "0L".equals(units(left, scope, 0, false)))
                return "(0 " + operator + " HostedPushNumbers.signWide(" + rightField.owner + "." + member(rightField.field) + "))";
            var leftScale = unitsScale(left, scope);
            var rightScale = unitsScale(right, scope);
            Integer scale = leftScale == null ? rightScale : rightScale == null ? leftScale
                    : Integer.valueOf(Math.max(leftScale, rightScale));
            if (scale != null) {
                String aUnits = units(left, scope, scale, false);
                String bUnits = units(right, scope, scale, false);
                if (aUnits != null && bUnits != null) return "(" + aUnits + " " + operator + " " + bUnits + ")";
            }
            if (numericExpression(left) && numericExpression(right) && !"null".equals(a) && !"null".equals(b))
                return "((" + a + ").compareTo(" + b + ") " + operator + " 0)";
            if ("==".equals(operator) || "!=".equals(operator))
                return ("!=".equals(operator) ? "!" : "") + "Objects.equals(" + a + ", " + b + ")";
            if (operation instanceof OperationExpression order && order.ordering == OperationExpression.Ordering.TEXT)
                return "((" + a + ").compareTo(" + b + ") " + operator + " 0)";
            throw unsupported("comparison " + operator);
        }
        if (!numericExpression(left) || !numericExpression(right))
            throw unsupported("non-numeric " + operator + " (" + left.getExpr() + ", " + right.getExpr() + ")");
        return arithmetic(operator, a, b);
    }

    private Address numericField(IExpression expression, LinkedHashMap<String, SppLocalVar> scope) {
        if (!(expression instanceof CalculationReference ref) || !(ref.field instanceof SppField field)
                || field.getArrayDimension() != 0 || !numeric(field.getType())) return null;
        return address(ref, scope);
    }

    private static boolean integer(SppField field) {
        return switch (field.getType().getName()) {
            case "short", "int", "long" -> true;
            default -> false;
        };
    }

    private String function(CalculationFunction function, LinkedHashMap<String, SppLocalVar> scope) {
        var args = function.getArguments();
        String name = function.getName();
        if (List.of("abs", "min", "max").contains(name))
            return "(" + expression(args.getFirst(), scope) + ")." + name + "("
                    + (args.size() == 1 ? "" : expression(args.get(1), scope)) + ")";
        String mode = switch (name) {
            case "roundDown" -> "DOWN";
            case "roundUp" -> "UP";
            case "roundHalfUp" -> "HALF_UP";
            case "roundHalfEven" -> "HALF_EVEN";
            case "floor" -> "FLOOR";
            case "ceil" -> "CEILING";
            default -> throw unsupported("function " + name);
        };
        var value = args.getFirst();
        while (value instanceof IOperationExpression brackets && "(".equals(brackets.getOperation().getOperator()))
            value = brackets.getRight();
        String scale = args.size() == 1 ? "0" : "(" + expression(args.get(1), scope) + ").intValueExact()";
        String rounding = scale + ", RoundingMode." + mode;
        if (value instanceof IOperationExpression division && "/".equals(division.getOperation().getOperator()))
            return "(" + expression(division.getLeft(), scope) + ").divide(" + expression(division.getRight(), scope) + ", " + rounding + ")";
        return "(" + expression(value, scope) + ").setScale(" + rounding + ")";
    }

    private static String arithmetic(String operator, String a, String b) {
        if ("/".equals(operator)) return "HostedPushNumbers.divide(" + a + ", " + b + ")";
        String name = switch (operator) {
            case "+" -> "add";
            case "-" -> "subtract";
            case "*" -> "multiply";
            case "%" -> "remainder";
            default -> throw unsupported("arithmetic operator " + operator);
        };
        return "(" + a + ")." + name + "(" + b + ")";
    }

    private record Address(String owner, SppField field) {
        int arrayField() { return field == null ? 0 : slot(field); }
    }

    private Address address(Reference reference, LinkedHashMap<String, SppLocalVar> scope) {
        String[] path = reference.getValue().split("\\.");
        var resolved = reference instanceof CalculationReference binding ? binding : null;
        if (resolved != null && resolved.collectionMember != null)
            throw unsupported("collection member " + resolved.collectionMember);
        int start = resolved != null && resolved.filterReceiver != null ? 0 : 1;
        String root = start == 0 ? resolved.filterReceiver : path[0];
        String owner = variable(root, start != 0 && resolved != null && resolved.local);
        var parameter = scope.get(owner);
        if (parameter == null) throw unsupported("reference " + reference.getValue());
        if (start == path.length) return new Address(owner, null);
        for (int i = start; i < path.length; i++) {
            var field = field((SppClass) parameter.getType(), path[i]);
            if (i == path.length - 1) return new Address(owner, field);
            owner = readField(owner, field);
            parameter = field;
        }
        throw unsupported("reference " + reference.getValue());
    }

    private String read(SppLocalVar root, String variable, String[] parts, int start) {
        for (int i = start; i < parts.length; i++) {
            var field = field((SppClass) root.getType(), parts[i]);
            variable = readField(variable, field);
            root = field;
        }
        return variable;
    }

    private static SppField field(SppClass type, String name) {
        if (type == null || type.getField(name) == null) throw unsupported("field " + name);
        return type.getField(name);
    }

    private static int slot(SppField field) {
        return field.getParent().getSppFieldList().indexOf(field);
    }

    private static String member(SppField field) { return "field_" + javaName(field.getName()); }

    private String readField(String owner, SppField field) {
        String member = owner + "." + member(field);
        if (field.getArrayDimension() == 1)
            return "HostedPushRow.elements(" + member + ")";
        if (compact(field) || wide(field)) {
            String value = "HostedPushNumbers.decimal(" + member + ", " + scale(field) + ")";
            return field.isQuantum() ? "HostedPushNumbers.zero(" + value + ", " + scale(field) + ")" : value;
        }
        if (field.isQuantum()) return "HostedPushNumbers.zero(" + member + ", " + scale(field) + ")";
        if ("boolean".equals(field.getType().getName())) return "HostedPushNumbers.flag(" + member + ")";
        if (numeric(field.getType())) return "HostedPushNumbers.decimal(" + member + ")";
        return member;
    }

    private String write(String owner, SppField field, String value) {
        if (field.isQuantum()) throw unsupported("assignment to quantum field");
        String source = numeric(field.getType()) ? "HostedPushNumbers.decimal(" + value + ")" : value;
        if (compact(field))
            return owner + ".write_" + member(field) + "(call, " + word(field, source, rounding(field)) + ");";
        return "call.writeField(" + owner + ", " + slot(field) + ", " + convert(field, value) + ");";
    }

    private void transfer(StringBuilder out, Address from, Address to, IExpression expression,
                          LinkedHashMap<String, SppLocalVar> scope) {
        var debit = from.field;
        var credit = to.field;
        boolean sameSlot = debit.getParent() == credit.getParent() && slot(debit) == slot(credit);
        if (wide(debit) && wide(credit) && scale(debit) == scale(credit)) {
            transferWide(out, from, to, expression, scope, sameSlot);
            return;
        }
        String primitive = null;
        if (compact(debit) && compact(credit) && scale(debit) == scale(credit)) {
            int scale = scale(debit);
            primitive = units(expression, scope, scale, false);
            String product = primitive == null && !sameSlot ? productArguments(expression, scope) : null;
            if (product != null) primitive = "HostedPushNumbers.transferProductWord(" + product + ", " + scale + ")";
        }
        String value = primitive == null ? expression(expression, scope) : primitive;
        String exact = null;
        if (primitive == null && compact(debit) && compact(credit) && scale(debit) == scale(credit))
            exact = amountWord(expression, scope, scale(debit));
        String source = "$source" + temporary++;
        String target = "$target" + temporary++;
        String amount = "$amount" + temporary++;
        out.append("{ var ").append(source).append(" = ").append(from.owner).append("; var ")
                .append(target).append(" = ").append(to.owner).append("; ");
        if (exact != null)
            out.append("long ").append(amount).append("; try { ").append(amount).append(" = ").append(exact)
                    .append("; } catch (ArithmeticException $exact) { ").append(amount)
                    .append(" = HostedPushNumbers.amountWord(").append(value).append(", ").append(scale(debit)).append("); }\n");
        else out.append("var ").append(amount).append(" = ").append(value).append(";\n");
        out.append("if (HostedPushNumbers.transferSign(").append(amount).append(") != 0");
        if (sameSlot)
            out.append(" && ").append(source).append(" != ").append(target);
        out.append(") {\n");
        String nextDebit = "$debit" + temporary++;
        String nextCredit = "$credit" + temporary++;
        out.append("var ").append(nextDebit).append(" = ").append(nextQuantum(source, debit, amount, true)).append(";\n")
                .append("var ").append(nextCredit).append(" = ").append(nextQuantum(target, credit, amount, false)).append(";\n");
        if (compact(debit) && compact(credit)) {
            String debitField = source + "." + member(debit);
            String creditField = target + "." + member(credit);
            out.append("call.beforeTransfer(").append(source).append(", ").append(slot(debit)).append(", ")
                    .append(debitField).append(", ").append(target).append(", ").append(slot(credit)).append(", ")
                    .append(creditField).append(");\n")
                    .append(debitField).append(" = ").append(nextDebit).append(";\n")
                    .append(creditField).append(" = ").append(nextCredit).append(";\n");
        } else {
            quantumWrite(out, source, debit, nextDebit);
            quantumWrite(out, target, credit, nextCredit);
        }
        out.append("} }\n");
    }

    private String nextQuantum(String owner, SppField field, String amount, boolean debit) {
        if (compact(field))
            return "HostedPushNumbers.moveWord(" + owner + "." + member(field) + ", " + amount + ", "
                    + scale(field) + ", " + limit(field) + ", " + debit + ")";
        if (wide(field))
            return "HostedPushNumbers.moveWide(" + owner + "." + member(field) + ", " + amount + ", "
                    + dimensions(field) + ", " + debit + ")";
        return "HostedPushNumbers.store(" + readField(owner, field) + (debit ? ".subtract(" : ".add(")
                + amount + "), " + dimensions(field) + ", RoundingMode.UNNECESSARY)";
    }

    private static void quantumWrite(StringBuilder out, String owner, SppField field, String value) {
        if (compact(field))
            out.append(owner).append(".write_").append(member(field)).append("(call, ").append(value).append(");\n");
        else if (wide(field))
            out.append("call.writeWide(").append(owner).append(", ").append(slot(field)).append(", ")
                    .append(owner).append(".").append(member(field)).append(", ").append(value).append(");\n");
        else
            out.append("call.writeField(").append(owner).append(", ").append(slot(field)).append(", ").append(value).append(");\n");
    }

    private void transferWide(StringBuilder out, Address from, Address to, IExpression expr,
                              LinkedHashMap<String, SppLocalVar> scope, boolean sameSlot) {
        int scale = scale(from.field);
        var scaled = wideAmountTerm(expr, scope, scale);
        String decimal = expression(expr, scope);
        String source = "$source" + temporary++;
        String target = "$target" + temporary++;
        String amount = "$wideAmount" + temporary++;
        String fallback = "$amount" + temporary++;
        out.append("{ var ").append(source).append(" = ").append(from.owner).append("; var ")
                .append(target).append(" = ").append(to.owner).append(";\n");
        out.append("PushDecimal.Int128 ").append(amount).append(" = null;\n");
        if (scaled != null) {
            out.append("try { ").append(amount).append(" = ").append(rescaleWide(scaled, scale))
                    .append("; } catch (ArithmeticException $exact) { }\n");
        }
        out.append("BigDecimal ").append(fallback).append(" = ").append(amount).append(" == null ? ")
                .append(decimal).append(" : null;\n");
        out.append("if ((").append(amount).append(" == null ? HostedPushNumbers.transferSign(")
                .append(fallback).append(") : HostedPushNumbers.transferSign(").append(amount).append(")) != 0");
        if (sameSlot) out.append(" && ").append(source).append(" != ").append(target);
        out.append(") {\n");
        out.append("if (").append(amount).append(" == null) ").append(amount)
                .append(" = HostedPushNumbers.transferWideAmount(").append(fallback).append(", ").append(scale).append(");\n");
        String nextDebit = "$debit" + temporary++;
        String nextCredit = "$credit" + temporary++;
        out.append(wideTransferResult(source, from.field, amount, fallback, nextDebit, true));
        out.append(wideTransferResult(target, to.field, amount, fallback, nextCredit, false));
        quantumWrite(out, source, from.field, nextDebit);
        quantumWrite(out, target, to.field, nextCredit);
        out.append("} }\n");
    }

    private String wideTransferResult(String owner, SppField field, String amount, String fallback, String name, boolean debit) {
        String value = owner + "." + member(field);
        return "var " + name + " = " + amount + " == null ? HostedPushNumbers.moveBeyondWide("
                + value + ", " + fallback + ", " + dimensions(field) + ", " + debit + ")"
                + " : HostedPushNumbers.moveWide(" + value + ", " + amount + ", " + precision(field) + ", " + debit + ");\n";
    }

    private Scaled wideAmountTerm(IExpression expr, LinkedHashMap<String, SppLocalVar> scope, int target) {
        expr = unwrap(expr);
        var numeric = numericField(expr, scope);
        if (numeric != null && wide(numeric.field)) {
            String value = numeric.owner + "." + member(numeric.field);
            if (numeric.field.isQuantum()) value = "HostedPushNumbers.zeroWide(" + value + ")";
            else value = "Objects.requireNonNull(" + value + ")";
            return new Scaled(value, scale(numeric.field));
        }
        Integer compactScale = unitsScale(expr, scope);
        int wordScale = compactScale == null ? target : compactScale;
        String word = units(expr, scope, wordScale, false);
        if (word != null)
            return new Scaled("HostedPushNumbers.widenWord(" + word + ")", wordScale);
        if (expr instanceof IOperationExpression operation && operation.getLeft() != null) {
            var left = wideAmountTerm(operation.getLeft(), scope, target);
            var right = wideAmountTerm(operation.getRight(), scope, target);
            if (left == null || right == null) return null;
            return switch (operation.getOperation().getOperator()) {
                case "+", "-" -> {
                    int common = Math.max(left.scale, right.scale);
                    String method = "+".equals(operation.getOperation().getOperator()) ? "add" : "subtract";
                    yield new Scaled(rescaleWide(left, common) + "." + method + "(" + rescaleWide(right, common) + ")", common);
                }
                case "*" -> new Scaled("HostedPushNumbers.productWide(" + left.code + ", "
                        + right.code + ")", left.scale + right.scale);
                default -> null;
            };
        }
        return null;
    }

    private static String rescaleWide(Scaled value, int scale) {
        return value.scale == scale ? value.code
                : "HostedPushNumbers.scaleWide(" + value.code + ", " + (scale - value.scale) + ")";
    }

    private Integer unitsScale(IExpression expr, LinkedHashMap<String, SppLocalVar> scope) {
        if (lengthExpression(expr)) return 0;
        if (expr instanceof Reference reference && numericExpression(reference)
                && !(reference instanceof CalculationReference resolved
                && (resolved.field instanceof SppConstant || resolved.collectionMember != null))) {
            var address = address(reference, scope);
            var field = address.field == null ? scope.get(address.owner) : address.field;
            if (compact(field)) return scale(field);
        }
        if (expr instanceof ConditionalExpression choice) {
            var first = unitsScale(choice.getWhenTrue(), scope);
            var second = unitsScale(choice.getWhenFalse(), scope);
            return first == null || second == null ? null : Math.max(first, second);
        }
        if (expr instanceof IOperationExpression operation && operation.getLeft() == null
                && List.of("(", "+", "-").contains(operation.getOperation().getOperator())) {
            return unitsScale(operation.getRight(), scope);
        }
        if (expr instanceof CalculationFunction function && List.of("abs", "min", "max").contains(function.getName())) {
            Integer scale = unitsScale(function.getArguments().getFirst(), scope);
            if (function.getArguments().size() == 1) return scale;
            Integer other = unitsScale(function.getArguments().get(1), scope);
            return scale == null || other == null ? null : Math.max(scale, other);
        }
        return null;
    }

    private static boolean lengthExpression(IExpression value) {
        return value instanceof CalculationReference reference && "length".equals(reference.collectionMember)
                || value instanceof ArrayExpression array && "length".equals(array.member);
    }

    private record Word(String code, int digits) { }

    private String units(IExpression expr, LinkedHashMap<String, SppLocalVar> scope, int scale, boolean nullable) {
        var result = wordExpression(expr, scope, scale, nullable);
        return result == null ? null : result.code;
    }

    private Word wordExpression(IExpression expr, LinkedHashMap<String, SppLocalVar> scope, int scale, boolean nullable) {
        if (lengthExpression(expr)) {
            if (scale > 8) return null;
            String length = collectionLength(expr, scope);
            return new Word(scale == 0 ? "(long) (" + length + ")"
                    : "(" + length + " * 1" + "0".repeat(scale) + "L)", 10 + scale);
        }
        String text = switch (expr) {
            case Literal literal when numericExpression(literal) -> literal.getValue();
            case CalculationReference reference when reference.field instanceof SppConstant constant
                    && numeric(constant.getType()) -> constant.getLiteral();
            default -> null;
        };
        if (text != null) {
            try {
                long value = new java.math.BigDecimal(NumericJavaRenderer.normalizeLiteral(text))
                        .movePointRight(scale).longValueExact();
                if (value <= -1_000_000_000_000_000_000L || value >= 1_000_000_000_000_000_000L) return null;
                return new Word(value + "L", Long.toString(Math.abs(value)).length());
            } catch (ArithmeticException oversized) {
                return null;
            }
        }
        if (expr instanceof Reference reference) {
            Integer sourceScale = unitsScale(expr, scope);
            if (sourceScale == null || sourceScale > scale) return null;
            var address = address(reference, scope);
            var field = address.field == null ? scope.get(address.owner) : address.field;
            int extra = scale - sourceScale;
            int digits = precision(field) + extra;
            if (digits > 18) return null;
            String value = address.field == null ? address.owner : address.owner + "." + member(address.field);
            if (field.isQuantum()) value = "HostedPushNumbers.zeroWord(" + value + ")";
            else if (!nullable) value = "HostedPushNumbers.requiredWord(" + value + ")";
            if (extra != 0)
                value = "HostedPushNumbers.rescaleWord(" + value + ", 1" + "0".repeat(extra) + "L)";
            return new Word(value, digits);
        }
        if (expr instanceof ConditionalExpression choice) {
            var first = wordExpression(choice.getWhenTrue(), scope, scale, nullable);
            var second = wordExpression(choice.getWhenFalse(), scope, scale, nullable);
            if (first != null && second != null)
                return new Word("(" + expression(choice.getCondition(), scope) + " ? " + first.code + " : " + second.code + ")",
                        Math.max(first.digits, second.digits));
        }
        if (expr instanceof CalculationFunction function && List.of("abs", "min", "max").contains(function.getName())) {
            var first = wordExpression(function.getArguments().getFirst(), scope, scale, false);
            if (first == null) return null;
            if (function.getName().equals("abs")) return new Word("HostedPushNumbers.absWord(" + first.code + ")", first.digits);
            var second = wordExpression(function.getArguments().get(1), scope, scale, false);
            if (second == null) return null;
            return new Word("HostedPushNumbers." + function.getName() + "Word(" + first.code + ", " + second.code + ")",
                    Math.max(first.digits, second.digits));
        }
        if (expr instanceof IOperationExpression operation) {
            String operator = operation.getOperation().getOperator();
            if (operation.getLeft() != null) {
                if (!List.of("+", "-", "%").contains(operator)) return null;
                var left = wordExpression(operation.getLeft(), scope, scale, false);
                var right = wordExpression(operation.getRight(), scope, scale, false);
                if (left == null || right == null) return null;
                if (left.digits > 18 || right.digits > 18) return null;
                int digits = "%".equals(operator) ? left.digits : Math.max(left.digits, right.digits) + 1;
                return new Word("(" + left.code + " " + operator + " " + right.code + ")", digits);
            }
            return switch (operation.getOperation().getOperator()) {
                case "(", "+" -> wordExpression(operation.getRight(), scope, scale, nullable);
                case "-" -> {
                    var value = wordExpression(operation.getRight(), scope, scale, false);
                    yield value == null ? null : new Word("(-" + value.code + ")", value.digits);
                }
                default -> null;
            };
        }
        return null;
    }

    private String collectionLength(IExpression expr, LinkedHashMap<String, SppLocalVar> scope) {
        if (expr instanceof ArrayExpression array) {
            String values = array.source instanceof ArrayExpression selection && selection.member == null
                    ? filter(selection, scope, false) : expression(array.source, scope);
            return values + ".size()";
        }
        var reference = (CalculationReference) expr;
        var path = new CalculationReference();
        path.setValue(reference.getValue().substring(0, reference.getValue().lastIndexOf('.')));
        path.local = reference.local;
        return reference(path, scope) + ".size()";
    }

    private static int precision(SppLocalVar field) {
        var specification = NumericBinding.dimensions(field.getDeclaredNumericSpecification());
        return specification == null || !decimal(field.getType()) ? 0 : specification[0];
    }

    private static int scale(SppLocalVar field) {
        var specification = NumericBinding.dimensions(field.getDeclaredNumericSpecification());
        return specification == null ? 0 : specification[1];
    }

    private static boolean compact(SppLocalVar field) {
        return field.getArrayDimension() == 0 && precision(field) > 0 && precision(field) <= 18;
    }

    private static boolean wide(SppField field) { return precision(field) > 18 && precision(field) <= 38; }

    private static String limit(SppLocalVar field) { return "1" + "0".repeat(precision(field)) + "L"; }

    private static String rounding(SppLocalVar field) {
        return field.getDeclaredRoundingMode() == null ? "DOWN" : field.getDeclaredRoundingMode().name();
    }

    private static String word(SppLocalVar field, String source, String rounding) {
        return "HostedPushNumbers.word(" + source + ", " + scale(field) + ", " + limit(field)
                + ", RoundingMode." + rounding + ")";
    }

    private String storageType(SppField field) {
        if (field.getArrayDimension() == 1) return "Array<" + javaType(field.getType()) + ">";
        if (compact(field)) return "long";
        if (wide(field)) return "PushDecimal.Int128";
        return switch (field.getType().getName()) {
            case "boolean" -> "Boolean";
            case "short", "int" -> "Integer";
            case "long" -> "Long";
            default -> javaType(field.getType());
        };
    }

    private String restoreField(SppField field) {
        if (compact(field)) return word(field, "HostedPushNumbers.decimal(value)", "UNNECESSARY");
        if (wide(field)) return "HostedPushNumbers.wideValue(value, " + dimensions(field) + ")";
        return switch (storageType(field)) {
            case "Long" -> "HostedPushNumbers.longValue(value)";
            case "Integer" -> "HostedPushNumbers.intValue(value)";
            default -> "(" + storageType(field) + ") value";
        };
    }

    private String layouts(Set<SppClass> retiring) {
        var out = new StringBuilder("""
                public boolean typedStorage() { return true; }
                public HostedPushRow newRow(String type) {
                """);
        for (var type : participants.values())
            out.append("if (").append(quote(type.getName())).append(".equals(type)) return new ")
                    .append(javaType(type)).append("();\n");
        out.append("return null; }\npublic String[] storageTypes() { return new String[] {")
                .append(participants.values().stream().map(type -> quote(type.getName())).collect(Collectors.joining(", ")))
                .append("}; }\npublic boolean acyclicStorage() { return ").append(acyclicStorage()).append("; }\n");
        boolean localRetirement = participants.values().stream()
                .allMatch(type -> localRetirementPredicate(type.getRetireCondition()));
        out.append("public boolean fastStorage() { return ").append(acyclicStorage() && localRetirement).append("; }\n");
        for (var type : participants.values()) layout(out, type, !localRetirement || retiring.contains(type));
        return out.toString();
    }

    private boolean acyclicStorage() {
        var visited = new java.util.HashSet<SppClass>();
        var visiting = new java.util.HashSet<SppClass>();
        return participants.values().stream().allMatch(type -> acyclicStorage(type, visited, visiting));
    }

    private boolean acyclicStorage(SppClass type, java.util.Set<SppClass> visited, java.util.Set<SppClass> visiting) {
        if (visiting.contains(type)) return false;
        if (!visited.add(type)) return true;
        visiting.add(type);
        boolean acyclic = type.getSppFieldList().stream().filter(field -> participant(field.getType()))
                .allMatch(field -> acyclicStorage((SppClass) field.getType(), visited, visiting));
        visiting.remove(type);
        return acyclic;
    }

    private void layout(StringBuilder out, SppClass type, boolean tracksRetirement) {
        var fields = type.getSppFieldList();
        out.append("private static final class ").append(javaType(type)).append(" extends HostedPushRow {\n");
        if (!tracksRetirement) out.append("public boolean tracksRetirement() { return false; }\n");
        if (type.getRetireCondition() != null)
            out.append("public boolean retirable() { return retirable_").append(javaName(type.getName())).append("(this); }\n");
        out.append("public String storageType() { return ").append(quote(type.getName())).append("; }\n");
        out.append("private static final String[] FIELDS = {")
                .append(fields.stream().map(field -> quote(field.getName())).collect(Collectors.joining(", ")))
                .append("};\npublic String[] fieldNames() { return FIELDS; }\n");
        out.append("private static final int[] LINKS = {")
                .append(fields.stream().filter(field -> participant(field.getType())).map(field -> Integer.toString(slot(field)))
                        .collect(Collectors.joining(", ")))
                .append("};\npublic int[] storageLinks() { return LINKS; }\n");
        for (var field : fields) {
            String member = member(field);
            out.append("private ").append(storageType(field)).append(" ").append(member);
            if (compact(field)) out.append(" = HostedPushNumbers.ABSENT");
            out.append(";\n");
            if (compact(field))
                out.append("private void write_").append(member).append("(HostedPushInvocation call, long value) { ")
                        .append("if (").append(member).append(" == value) { call.touchRow(this); return; } call.beforeWord(this, ")
                        .append(slot(field)).append(", ").append(member).append("); ").append(member).append(" = value; }\n");
        }
        out.append("public Object field(int slot) { switch (slot) {\n");
        for (var field : fields) {
            String member = member(field);
            String value = compact(field) || wide(field)
                    ? "HostedPushNumbers.decimal(" + member + ", " + scale(field) + ")" : member;
            out.append("case ").append(slot(field)).append(": return ").append(value).append(";\n");
        }
        out.append("default: throw new IllegalArgumentException(); } }\n");
        out.append("@SuppressWarnings(\"unchecked\") public void restoreField(int slot, Object value) { switch (slot) {\n");
        for (var field : fields)
            out.append("case ").append(slot(field)).append(": ").append(member(field)).append(" = ")
                    .append(restoreField(field)).append("; return;\n");
        out.append("default: throw new IllegalArgumentException(); } }\n");
        out.append("public void restoreWord(int slot, long value) { switch (slot) {\n");
        for (var field : fields) if (compact(field))
            out.append("case ").append(slot(field)).append(": ").append(member(field)).append(" = value; return;\n");
        out.append("default: throw new IllegalArgumentException(); } }\n");
        metadata(out, fields, "int", "precision", "0", field -> Integer.toString(precision(field)));
        metadata(out, fields, "int", "scale", "0", field -> Integer.toString(scale(field)));
        metadata(out, fields, "boolean", "quantum", "false", field -> Boolean.toString(field.isQuantum()));
        metadata(out, fields, "int", "arrayOrderSlot", "-1", field -> field.getArrayOrderKey() == null ? "-1"
                : Integer.toString(slot(field((SppClass) field.getType(), field.getArrayOrderKey()))));
        out.append("}\n");
    }

    private static void metadata(StringBuilder out, List<SppField> fields, String type, String name,
                                 String defaultValue, java.util.function.Function<SppField, String> read) {
        out.append("public ").append(type).append(" ").append(name).append("(int slot) { switch (slot) {\n");
        for (var field : fields) {
            String value = read.apply(field);
            if (!value.equals(defaultValue))
                out.append("case ").append(slot(field)).append(": return ").append(value).append(";\n");
        }
        out.append("default: return ").append(defaultValue).append("; } }\n");
    }

    private static String convert(SppLocalVar field, String value) {
        if (!numeric(field.getType())) return value;
        String source = "HostedPushNumbers.decimal(" + value + ")";
        if (decimal(field.getType())) {
            if (NumericBinding.dimensions(field.getDeclaredNumericSpecification()) == null) return source;
            String mode = field.getDeclaredRoundingMode() == null ? "DOWN" : field.getDeclaredRoundingMode().name();
            return "HostedPushNumbers.store(" + source + ", " + dimensions(field) + ", RoundingMode." + mode + ")";
        }
        String method = switch (field.getType().getName()) {
            case "int" -> "intValueExact";
            case "long" -> "longValueExact";
            case "short" -> "shortValueExact";
            default -> throw unsupported("numeric type " + field.getType().getName());
        };
        return "BigDecimal.valueOf(" + source + "." + method + "())";
    }

    private static String dimensions(SppLocalVar field) {
        int[] dimensions = NumericBinding.dimensions(field.getDeclaredNumericSpecification());
        if (dimensions == null) throw unsupported("decimal dimensions for " + field.getName());
        return dimensions[0] + ", " + dimensions[1];
    }

    private String literal(Literal literal) {
        String value = literal.getValue();
        if (List.of("null", "true", "false").contains(value) || value.startsWith("\"")) return value;
        return number(value);
    }

    private String number(String value) {
        String normalized = NumericJavaRenderer.normalizeLiteral(value);
        return numbers.computeIfAbsent(normalized, ignored -> "$decimal" + numbers.size());
    }

    private String javaType(SppCompilationUnit type) {
        if (participant(type)) {
            collect((SppClass) type);
            return "Row_" + javaName(type.getName());
        }
        if (numeric(type)) return "BigDecimal";
        if (type instanceof SppEnum) return "String";
        return switch (type.getName()) {
            case "String", "char" -> "String";
            case "boolean" -> "boolean";
            default -> throw unsupported("type " + type.getName());
        };
    }

    private static boolean participant(SppCompilationUnit type) {
        return type instanceof SppClass && type.getType() != null;
    }
    private static boolean numeric(SppCompilationUnit type) { return type != null && NumericBinding.isNumeric(type.getName()); }
    private static boolean numericExpression(IExpression expression) {
        if (numeric(expression.getReturnType())) return true;
        return switch (expression) {
            case Literal literal -> !List.of("null", "true", "false").contains(literal.getValue())
                    && !literal.getValue().startsWith("\"") && !literal.getValue().startsWith("'");
            case CalculationFunction ignored -> true;
            case ConditionalExpression choice -> numericExpression(choice.getWhenTrue()) && numericExpression(choice.getWhenFalse());
            case IOperationExpression operation -> List.of("+", "-", "*", "/", "%", "(")
                    .contains(operation.getOperation().getOperator())
                    && (!(operation instanceof OperationExpression array) || array.collectionDimension == 0)
                    && (operation.getLeft() == null || numericExpression(operation.getLeft()))
                    && numericExpression(operation.getRight());
            default -> false;
        };
    }
    private static boolean decimal(SppCompilationUnit type) {
        return List.of("BigDecimal", "java.math.BigDecimal", "decimal").contains(type.getName());
    }
    private static String javaName(String name) { return name.replaceAll("[^a-zA-Z0-9_$]", "_"); }
    private static String variable(String name, boolean local) { return (local ? "local_" : "parameter_") + javaName(name); }
    private static String bindingVariable(String path) { return "parameter_" + javaName(path); }
    private static String quote(String value) { return EnumValue.javaLiteral(value); }
    private static IllegalArgumentException unsupported(String feature) {
        return new IllegalArgumentException("PUSH_GROUP_CODEGEN_UNSUPPORTED: " + feature);
    }
}
