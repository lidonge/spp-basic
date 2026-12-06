package com.servpp.lang.models.app.expr;

import com.servpp.calc.CalcTree;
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
        var bind = new StringBuilder();
        var dispatch = new StringBuilder();
        var results = new StringBuilder();
        for (var entry : members.entrySet()) {
            String name = entry.getKey();
            var service = services.get(name);
            if (service == null) throw unsupported("service " + name);
            functions.put(name, service);
            var parameters = service.getServiceBody().getSppLocalVarList();
            var scope = new LinkedHashMap<String, SppLocalVar>();
            var array = new StringJoiner(", ", "new Object[] {", "}");
            var args = new StringJoiner(", ");
            args.add("call");
            counts.append("if (").append(quote(name)).append(".equals(service)) return ").append(parameters.size()).append(";\n");
            bind.append("if (").append(quote(name)).append(".equals(service)) {\n");
            results.append("if (").append(quote(name)).append(".equals(service)) {\n");
            for (int i = 0; i < parameters.size(); i++) {
                var parameter = parameters.get(i);
                if (!participant(parameter.getType()) || parameter.getArrayDimension() != 0)
                    throw unsupported("parameter " + parameter.getName());
                String nameInJava = variable(parameter.getName(), false);
                scope.put(nameInJava, parameter);
                array.add(nameInJava);
                args.add("(Participant) arguments[" + i + "]");
                results.append("Participant ").append(nameInJava).append(" = (Participant) arguments[").append(i).append("];\n");
            }
            var layout = CalcTree.map(entry.getValue());
            bind(bind, parameters, CalcTree.list(layout, "inputs"));
            bind.append("return ").append(array).append(";\n}\n");
            dispatch.append("if (").append(quote(name)).append(".equals(service)) { run_").append(javaName(name))
                    .append("(").append(args).append("); return; }\n");
            for (String path : CalcTree.<String>list(layout, "outputs")) {
                String[] parts = path.split("\\.");
                var root = scope.get(variable(parts[0], false));
                if (root == null) throw unsupported("output " + path);
                results.append("call.output(").append(quote(path)).append(", ")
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
        var retirement = retirementMethods();
        var constants = new StringBuilder();
        numbers.forEach((value, name) -> constants.append("private static final BigDecimal ").append(name)
                .append(" = HostedPushNumbers.literal(").append(quote(value)).append(");\n"));
        String badService = "throw new IllegalArgumentException(\"PUSH_SERVICE_UNKNOWN\");";
        String java = """
                package %s;

                import com.servpp.calc.CalcRejection;
                import com.servpp.hosted.spi.HostedPushInvocation;
                import com.servpp.hosted.spi.HostedPushInvocation.Participant;
                import com.servpp.hosted.spi.HostedPushNumbers;
                import com.servpp.hosted.spi.HostedPushUnit;
                import java.math.BigDecimal;
                import java.math.RoundingMode;
                import java.util.ArrayList;
                import java.util.List;
                import java.util.Objects;

                public final class %s implements HostedPushUnit {
                    %s
                    public int parameterCount(String service) {
                        %s
                        return -1;
                    }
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
                """.formatted(packageName, className, constants, counts, bind, badService, dispatch, badService,
                results, badService, methods, retirement, helpers);
        return new Source(packageName + "." + className, java);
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
            out.append("Participant ").append(variable).append(" = call.");
            if (keys == null) out.append("create(").append(quote(row.getValue().getName())).append(");\n");
            else out.append("keyed(").append(keys.stream().map(HostedPushJava::quote).collect(Collectors.joining(", "))).append(");\n");
            int separator = path.lastIndexOf('.');
            if (separator >= 0)
                out.append("call.write(").append(bindingVariable(path.substring(0, separator))).append(", ")
                        .append(quote(path.substring(separator + 1))).append(", ").append(variable).append(");\n");
        }
        for (var input : inputs) {
            if (input.containsKey("keyOf")) continue;
            String path = CalcTree.text(input, "path");
            int separator = path.lastIndexOf('.');
            if (separator < 0 || CalcTree.integer(input, "dimensions") != 0) throw unsupported("projected input " + path);
            String parent = path.substring(0, separator);
            var field = field(rows.get(parent), path.substring(separator + 1));
            out.append(write(bindingVariable(parent), field, "call.input(" + quote(path) + ")")).append("\n");
        }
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
        statements(out, service.getDeclaredJavaStatements(), scope);
        if (service.isDeclaredQuantumService()) {
            out.append("call.beginRetirement();\n");
            for (var parameter : parameters) {
                if (parameter.getValue().getType() instanceof SppClass type && participant(type))
                    out.append("retire_").append(javaName(type.getName())).append("(call, ").append(parameter.getKey()).append(");\n");
            }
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

    private void collect(SppClass type) {
        if (participants.putIfAbsent(type.getName(), type) != null) return;
        for (var field : type.getSppFieldList()) {
            if (field.getType() instanceof SppClass child && participant(child)) collect(child);
        }
    }

    private String retirementMethods() {
        var out = new StringBuilder();
        for (var type : participants.values()) {
            String name = "retire_" + javaName(type.getName());
            var scope = new LinkedHashMap<String, SppLocalVar>();
            var retired = new SppLocalVar(type, "$sppRetire");
            String row = variable(retired.getName(), false);
            scope.put(row, retired);
            out.append("private static boolean ").append(name).append("(HostedPushInvocation call, Participant ")
                    .append(row).append(") {\nif (").append(row).append(" == null) return false;\n")
                    .append("if (call.visitRetirement(").append(row).append(")) {\n");
            for (var field : type.getSppFieldList()) {
                if (!(field.getType() instanceof SppClass child) || !participant(child)) continue;
                String function = "retire_" + javaName(child.getName());
                if (field.getArrayDimension() == 1) {
                    out.append("for (Participant item : call.retirementElements(").append(row).append(", ")
                            .append(quote(field.getName())).append(")) {\ncall.step();\nif (")
                            .append(function).append("(call, item)) call.remove(").append(row).append(", ")
                            .append(quote(field.getName())).append(", item);\n}\n");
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
        }
        return out.toString();
    }

    private void statements(StringBuilder out, List<IJavaStatement> statements, LinkedHashMap<String, SppLocalVar> scope) {
        for (var statement : statements) {
            out.append("call.step();\n");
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
                    out.append("call.transfer(").append(endpoint(from)).append(", ").append(endpoint(to)).append(", ")
                            .append(expression(transfer.amount(), scope)).append(");\n");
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
                if (control.local.getArrayDimension() == 1) {
                    out.append("Participant ").append(name).append(" = call.create(\"$array\");\n");
                    if (control.condition != null)
                        replace(out, new Address(name, null), expression(control.condition, scope));
                } else {
                    out.append(javaType(control.local.getType())).append(" ").append(name);
                    if (control.condition != null)
                        out.append(" = ").append(convert(control.local, expression(control.condition, scope)));
                    out.append(";\n");
                }
                scope.put(name, control.local);
                statements(out, control.body, scope);
            }
            case EACH -> {
                String name = variable(control.local.getName(), true);
                if (!participant(control.local.getType())) throw unsupported("non-participant foreach");
                out.append("for (Participant ").append(name).append(" : ").append(expression(control.condition, scope))
                        .append(") {\ncall.step();\n");
                var nested = new LinkedHashMap<>(scope);
                nested.put(name, control.local);
                statements(out, control.body, nested);
                out.append("}\n");
            }
            default -> throw unsupported(control.kind.name());
        }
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
        String value = expression(right, scope);
        if (local.getArrayDimension() == 1) {
            if ("+".equals(compound) || "-".equals(compound)) {
                if ("+".equals(compound)) out.append(append(address, value)).append("\n");
                else {
                    String name = "$removed" + temporary++;
                    out.append("Participant ").append(name).append(" = ").append(value).append(";\n");
                    checkRemovable(out, (SppClass) local.getType(), name);
                    out.append("call.remove(").append(address.owner).append(", ").append(address.arrayField())
                            .append(", ").append(name).append(");\n");
                }
            } else replace(out, address, value);
            return;
        }
        if (compound != null && !compound.isBlank()) value = arithmetic(compound, expression(target, scope), value);
        if (field == null) out.append(address.owner).append(" = ").append(convert(local, value)).append(";\n");
        else out.append(write(address.owner, field, value)).append("\n");
    }

    private String append(Address array, String value) {
        var field = array.field;
        String key = field == null ? null : field.getArrayOrderKey();
        String order = key == null ? "null" : readField(value, field((SppClass) field.getType(), key));
        return "call.append(" + array.owner + ", " + array.arrayField() + ", " + value + ", " + order
                + ", " + (field != null && field.isArrayUnique()) + (domain.usesRingArray(field) ? ", true" : "") + ");";
    }

    private void replace(StringBuilder out, Address array, String values) {
        String name = "$elements" + temporary++;
        out.append("{ var ").append(name).append(" = ").append(values).append(";\ncall.clear(")
                .append(array.owner).append(", ").append(array.arrayField()).append(");\n")
                .append("for (Participant item : ").append(name).append(") { call.step(); ")
                .append(append(array, "item")).append(" }\n}\n");
    }

    private void checkRemovable(StringBuilder out, SppClass type, String value) {
        for (var field : type.getSppFieldList()) if (field.isQuantum())
            out.append("if (").append(readField(value, field))
                    .append(".signum() != 0) throw new CalcRejection(\"QUANTUM_ARRAY_ELEMENT_NOT_EMPTY\");\n");
    }

    private String expression(IExpression expression, LinkedHashMap<String, SppLocalVar> scope) {
        return switch (expression) {
            case EnumValue member -> quote(member.getValue());
            case Reference reference -> reference(reference, scope);
            case Literal literal -> literal(literal);
            case ConditionalExpression choice -> "(" + expression(choice.getCondition(), scope) + " ? "
                    + expression(choice.getWhenTrue(), scope) + " : " + expression(choice.getWhenFalse(), scope) + ")";
            case ParticipantConstruction value -> value.isCollection()
                    ? "List.<Participant>of(" + value.getElements().stream().map(item -> expression(item, scope))
                            .collect(Collectors.joining(", ")) + ")"
                    : "call.create(" + quote(value.getReturnType().getName()) + ")";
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
                return "call.elements(" + address.owner + ", \"$items\", false)";
            return address.owner;
        }
        return readField(address.owner, address.field);
    }

    private String selection(ArrayExpression array, LinkedHashMap<String, SppLocalVar> scope) {
        if (array.member != null) {
            String values = expression(array.source, scope);
            return switch (array.member) {
                case "length" -> "BigDecimal.valueOf(" + values + ".size())";
                case "first", "last" -> first(values, array.member.equals("last"));
                default -> throw unsupported("array member " + array.member);
            };
        }
        String method = "filter_" + temporary++;
        String source = expression(array.source, scope);
        var nested = new LinkedHashMap<>(scope);
        String element = variable(array.elementName, false);
        nested.put(element, new SppLocalVar(array.getReturnType(), array.elementName));
        String condition = expression(array.condition, nested);
        helpers.append("private static List<Participant> ").append(method)
                .append("(HostedPushInvocation call, List<Participant> values");
        for (var parameter : scope.entrySet())
            helpers.append(", ").append(parameter.getValue().getArrayDimension() == 1 ? "Participant" : javaType(parameter.getValue().getType()))
                    .append(" ").append(parameter.getKey());
        helpers.append(") { var filtered = new ArrayList<Participant>();\nfor (Participant ").append(element)
                .append(" : values) { call.step(); if (").append(condition).append(") filtered.add(")
                .append(element).append("); } return filtered; }\n");
        return method + "(call, " + source + (scope.isEmpty() ? "" : ", " + String.join(", ", scope.keySet())) + ")";
    }

    private String first(String values, boolean last) {
        String name = last ? "last" : "first";
        String declaration = "private static Participant " + name + "(List<Participant> values)";
        if (helpers.indexOf(declaration) < 0) helpers.append(declaration).append(" { return values.isEmpty() ? null : values.get(")
                .append(last ? "values.size() - 1" : "0").append("); }\n");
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
        String arrayField() { return quote(field == null ? "$items" : field.getName()); }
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

    private static String endpoint(Address address) {
        return address.owner + ", " + quote(address.field.getName()) + ", " + dimensions(address.field);
    }

    private static String readField(String owner, SppField field) {
        String address = owner + ", " + quote(field.getName());
        if (field.isQuantum()) return "call.quantum(" + address + ", " + dimensions(field) + ")";
        if (field.getArrayDimension() == 1) return "call.elements(" + address + ", false)";
        String value = "call.read(" + address + ")";
        if (numeric(field.getType())) return "HostedPushNumbers.decimal(" + value + ")";
        if ("boolean".equals(field.getType().getName())) return "HostedPushNumbers.flag(" + value + ")";
        return "((" + javaType(field.getType()) + ") " + value + ")";
    }

    private static String write(String owner, SppField field, String value) {
        String address = owner + ", " + quote(field.getName());
        if (field.isQuantum()) throw unsupported("assignment to quantum field");
        String converted = convert(field, value);
        if (NumericBinding.dimensions(field.getDeclaredNumericSpecification()) != null && decimal(field.getType()))
            return "call.writeDecimal(" + address + ", " + converted + ", " + dimensions(field) + ");";
        return "call.write(" + address + ", " + converted + ");";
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

    private static String javaType(SppCompilationUnit type) {
        if (participant(type)) return "Participant";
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
