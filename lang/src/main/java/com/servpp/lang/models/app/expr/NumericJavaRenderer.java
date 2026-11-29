package com.servpp.lang.models.app.expr;

import com.servpp.lang.general.NameUtil;
import com.servpp.lang.models.SharedPlayerBinding;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppEnum;
import com.servpp.lang.models.SppEnumItem;
import com.servpp.lang.models.SppField;
import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.SppParameter;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.app.NumericBinding;

/** Lowers the original mathematical AST using the selected physical field types. */
public final class NumericJavaRenderer {
    private static final String NUMBERS = "com.servpp.service.numeric.ExactNumbers";
    private final SppService service;
    private int temporary;
    private int loopDepth;

    public NumericJavaRenderer(SppService service) { this.service = service; }

    public String statement(IJavaStatement statement) {
        if (statement instanceof QuantumTransferStatement transfer) { return transfer(transfer); }
        if (statement instanceof OrderStatement order) { return order(order); }
        if (statement instanceof CalculationServiceCall call) {
            String type = call.callee.getBasePackage() + "." + call.callee.getDomainName() + ".handler." + call.callee.getName();
            var args = call.resolvedArguments.stream().map(reference -> {
                String value = expression(reference);
                if (reference.field != null && reference.field.isParticipantCollection())
                    return "com.servpp.service.runtime.ParticipantCollections.list(" + value + ")";
                if (reference.field != null && reference.field.getArrayDimension() == 1 && reference.getValue().contains("."))
                    return "(" + reference.field.getType().getPackageName() + "." + reference.field.getJavaType()
                            + "[]) com.servpp.service.runtime.ParticipantCollections.array(" + value + ", "
                            + reference.field.getType().getPackageName() + "." + reference.field.getJavaType() + ".class)";
                return value;
            }).toList();
            String receiver = "((" + type + ") com.servpp.service.server.DefaultServiceContainer.getInstance().getService(\""
                    + service.getDomainName() + "\", \"" + call.name + "\"))." + call.name;
            return SharedPlayerBinding.invocation(receiver, args, call.callee.getServiceBody().getSppLocalVarList(),
                    call.roleBindings) + ";";
        }
        if (statement instanceof CalculationControl control) { return control(control); }
        if (statement instanceof CalculationRule rule) {
            String result = "if (" + condition(rule.getCondition()) + ") {\n" + statements(rule.getWhenTrue()) + "}";
            if (!rule.getWhenFalse().isEmpty()) { result += " else {\n" + statements(rule.getWhenFalse()) + "}"; }
            return result;
        }
        if (statement instanceof RequireStatement require) {
            if (service.isDeclaredQuantumService()) return "com.servpp.service.transaction.QuantumConstraintProvider.check("
                    + condition(require.getCondition()) + ", " + require.getMessage() + ");";
            return "if (!(" + condition(require.getCondition()) + ")) { com.servpp.service.runtime.BusinessChecks.fail("
                    + require.renderMessage(this::expression) + "); return; }";
        }
        if (statement instanceof IOperationExpression operation) { return expression(operation) + ";"; }
        return statement.getJavaStatement();
    }

    private String transfer(QuantumTransferStatement transfer) {
        String name = temporary("$sppTransferAmount");
        var target = new CalculationReference();
        target.setValue(name);
        target.field = new SppLocalVar(new SppClass("decimal"), name);
        target.field.setPhysicalJavaType("java.math.BigDecimal");
        return "{\njava.math.BigDecimal " + name + " = " + decimal(transfer.amount()) + ";\n"
                + "com.servpp.service.transaction.QuantumConstraintProvider.check("
                + name + " != null && " + name + ".signum() >= 0, \"QUANTUM_TRANSFER_INVALID_AMOUNT\");\n"
                + "com.servpp.service.transaction.QuantumTransferExecution.requireDistinct("
                + endpointArguments(transfer.source()) + ", " + endpointArguments(transfer.destination()) + ");\n"
                + String.join("\n", transfer.movements(target).stream().map(this::statement).toList())
                // In a loop every leg stands alone: its bounds hold after it, not only after the whole loop.
                + (loopDepth > 0 ? "\ncom.servpp.service.transaction.QuantumTransferExecution.leg("
                        + endpointArguments(transfer.source()) + ", " + endpointArguments(transfer.destination()) + ");" : "")
                + "\ncom.servpp.service.transaction.QuantumTransferExecution.applied();\n}";
    }

    private static final String ORDER = "com.servpp.service.quantum.order.";

    /** Lowers the order statement to a call of the order port runtime and fills the result slots in place. */
    private String order(OrderStatement order) {
        var binding = service.getMarketBinding();
        // The missing binding is reported as APP_MARKET_BINDING_MISSING before generation; the placeholder only keeps early passes total.
        if (binding == null || !order.isCancel() && binding.position == null || !bindingComplete(order, binding))
            return "throw new IllegalStateException(\"APP_MARKET_BINDING_MISSING\");";
        var java = new StringBuilder("{\n");
        String marketVariable = service.getLocalVar(order.market()).getName();
        String result = order.clause("result").text;
        String ticket = service.getLocalVar(result).getName();
        String space = ORDER + "OrderCommand.Space";
        java.append(space).append(" $space = new ").append(space).append("(")
                .append(factText(marketVariable, binding.keyFact)).append(", ")
                .append(factText(marketVariable, binding.paymentFact)).append(", ")
                .append(factText(marketVariable, binding.commodityFact)).append(", ")
                .append(factDecimal(service.getLocalVar(marketVariable), binding.priceTickFact)).append(", ")
                .append(factDecimal(service.getLocalVar(marketVariable), binding.quantityTickFact)).append(");\n");
        String call;
        if (order.isCancel()) {
            call = ORDER + "QuantumOrderExecution.cancel(getTransactionResourceId(), $space, " + text(order.clause("order").expression)
                    + ", " + text(order.clause("owner").expression) + ")";
        } else {
            String position = ORDER + "OrderCommand.Position";
            for (var endpoint : new String[]{"pay", "receive"}) {
                var reference = endpoint.equals("pay") ? order.pay() : order.receive();
                String participant = service.getLocalVar(reference.getValue().split("\\.")[0]).getName();
                java.append(position).append(" $").append(endpoint).append(" = new ").append(position).append("(")
                        .append(factText(participant, binding.position.keyFact)).append(", ")
                        .append(factText(participant, binding.position.ownerFact)).append(", ")
                        .append(factText(participant, binding.position.assetFact)).append(");\n");
            }
            String[] payPath = order.pay().getValue().split("\\.");
            String payParticipant = service.getLocalVar(payPath[0]).getName();
            String common = "getTransactionResourceId(), $space, $pay, $receive, " + ORDER + "QuantumOrderExecution.payBound("
                    + payParticipant + ", \"" + payPath[1] + "\")";
            if (order.kind() == OrderStatement.Kind.LIMIT) {
                var tif = order.clause("tif");
                String tifValue = tif.expression == null ? "\"" + tif.text.toUpperCase() + "\""
                        : ORDER + "QuantumOrderExecution.enumName(" + expression(tif.expression) + ")";
                call = ORDER + "QuantumOrderExecution.limit(" + common + ", " + orderNumber(order.clause("quantity").expression)
                        + ", " + orderNumber(order.clause("price").expression) + ", " + tifValue + ", "
                        + orderNumber(order.clause("makerRate").expression) + ", " + orderNumber(order.clause("takerRate").expression) + ")";
            } else {
                var budget = order.clause("budget");
                var quantity = order.clause("quantity");
                call = ORDER + "QuantumOrderExecution.market(" + common + ", " + (budget == null ? "null" : orderNumber(budget.expression))
                        + ", " + (quantity == null ? "null" : orderNumber(quantity.expression)) + ", "
                        + orderNumber(order.clause("takerRate").expression) + ")";
            }
        }
        java.append(ORDER).append("OrderResult $result = ").append(call).append(";\n");
        var type = (SppClass) service.getLocalVar(result).getType();
        java.append(resultSetter(ticket, type.getField("orderId"), "$result.orderId()"));
        var status = type.getField("status");
        java.append(NameUtil.getNameCall(ticket + ".status", true)).append("(switch ($result.status()) {\n");
        for (String member : new String[]{"NEW", "PARTIALLY_FILLED", "FILLED", "CANCELED", "REJECTED"})
            java.append("case ").append(member).append(" -> ").append(localType(status)).append(".").append(member).append(";\n");
        java.append("});\n");
        java.append(resultSetter(ticket, type.getField("remaining"), "$result.remaining()"));
        var fills = type.getField("fills");
        var fillType = (SppClass) fills.getType();
        String element = localType(new SppLocalVar(fillType, "fill"));
        java.append("java.util.List<").append(element).append("> $fills = new java.util.ArrayList<>();\n")
                .append("for (").append(ORDER).append("OrderResult.Fill $fill : $result.fills()) {\n")
                .append(element).append(" $element = new ").append(element).append("();\n");
        for (String slot : new String[]{"price", "quantity", "amount", "fee"})
            java.append(resultSetter("$element", fillType.getField(slot), "$fill." + slot + "()"));
        java.append(resultSetter("$element", fillType.getField("feeAsset"), "$fill.feeAsset()"))
                .append("$fills.add($element);\n}\n")
                .append(NameUtil.getNameCall(ticket + ".fills", true)).append("($fills);\n");
        return java.append("}").toString();
    }

    /** Every fact the lowering reads exists; an incomplete binding is reported by the domain validation. */
    private boolean bindingComplete(OrderStatement order, com.servpp.lang.models.app.MarketBinding binding) {
        var market = service.getLocalVar(order.market());
        if (market == null || !(market.getType() instanceof SppClass marketType)) return false;
        for (String fact : new String[]{binding.keyFact, binding.paymentFact, binding.commodityFact, binding.priceTickFact, binding.quantityTickFact})
            if (fact == null || marketType.getField(fact) == null) return false;
        if (order.isCancel()) return true;
        for (var endpoint : new Reference[]{order.pay(), order.receive()}) {
            var local = service.getLocalVar(endpoint.getValue().split("\\.")[0]);
            if (local == null || !(local.getType() instanceof SppClass type)) return false;
            for (String fact : new String[]{binding.position.keyFact, binding.position.ownerFact, binding.position.assetFact})
                if (fact == null || type.getField(fact) == null) return false;
        }
        return true;
    }

    private String resultSetter(String participant, SppLocalVar field, String value) {
        String converted = "String".equals(field.getType().getName()) ? value
                : assignmentValue(value, null, field);
        return NameUtil.getNameCall(participant + "." + field.getName(), true) + "(" + converted + ");\n";
    }

    private String factText(String participant, String fact) {
        return ORDER + "QuantumOrderExecution.text(" + NameUtil.getNameCall(participant + "." + fact) + ")";
    }

    private String factDecimal(SppLocalVar participant, String fact) {
        var field = ((SppClass) participant.getType()).getField(fact);
        String value = NameUtil.getNameCall(participant.getName() + "." + fact);
        String adapter = field.getNumericAdapter();
        return adapter == null ? ORDER + "QuantumOrderExecution.decimal(" + value + ")" : adapterDecimal(value, adapter);
    }

    /** A numeric clause value as BigDecimal; an absent (null) fact stays null for the engine to judge. */
    private String orderNumber(IExpression expression) {
        String value = decimal(expression);
        if (expression instanceof CalculationReference reference && reference.field instanceof SppField)
            return "(" + reference.getExpr() + " == null ? null : " + value + ")";
        return value;
    }

    private String text(IExpression expression) {
        return ORDER + "QuantumOrderExecution.text(" + expression(expression) + ")";
    }

    private String endpointArguments(Reference reference) {
        String[] path = reference.getValue().split("\\.");
        String participant = reference instanceof CalculationReference resolved && resolved.local
                ? "$sppLocal_" + path[0] : path[0];
        return participant + ", \"" + path[1] + "\"";
    }

    public String boundEndpoint(IExpression expression, SppLocalVar field) {
        if (isNull(expression)) return "null";
        if (expression instanceof ConditionalExpression choice)
            return "(" + condition(choice.getCondition()) + " ? " + boundEndpoint(choice.getWhenTrue(), field)
                    + " : " + boundEndpoint(choice.getWhenFalse(), field) + ")";
        String value = field.getNumericAdapter() == null ? decimal(expression) : adapted(expression, field.getNumericAdapter());
        if (expression instanceof CalculationReference reference && reference.field instanceof SppField)
            return "(" + reference.getExpr() + " == null ? null : " + value + ")";
        return value;
    }
    public String boundAdapter(SppLocalVar field) {
        return field.getNumericAdapter() == null ? "null" : adapterCall(field.getNumericAdapter());
    }
    public String condition(IExpression expression) {
        if (expression instanceof IOperationExpression brackets && "(".equals(brackets.getOperation().getOperator()))
            return "(" + condition(brackets.getRight()) + ")";
        if (expression instanceof CalculationReference ref && ref.field != null && ref.field.getArrayDimension() == 0
                && ref.field.getType() instanceof com.servpp.lang.models.SppClass
                && ref.field.getType().getType() != null) {
            return "com.servpp.service.runtime.ParticipantIdentity.isIdentified(" + expression(expression) + ")";
        }
        return expression(expression);
    }

    private String temporary(String prefix) {
        String result;
        do { result = prefix + temporary++; } while (service.getLocalVar(result) != null);
        return result;
    }
    private String referenceName(Reference reference) {
        return reference instanceof CalculationReference ref && ref.local ? "$sppLocal_" + reference.getValue() : reference.getValue();
    }
    private String receiver(Reference ref) {
        if (ref == null) return null;
        String path = referenceName(ref);
        int dot = path.lastIndexOf('.');
        return dot < 0 ? null : NameUtil.getNameCall(path.substring(0, dot));
    }
    private String localType(SppLocalVar local) {
        if ("char".equals(local.getType().getName())) { return "String" + local.getArrayString(); }
        if ("boolean".equals(local.getType().getName()) || "String".equals(local.getType().getName())) {
            return local.getJavaType() + local.getArrayString();
        }
        String type = local.getJavaType();
        if ((local.getType() instanceof SppClass || local.getType() instanceof com.servpp.lang.models.SppEnum) && local.getType().getBasePackage() != null
                && !NumericBinding.isNumeric(local.getType().getName())) {
            type = local.getType().getPackageName() + "." + type;
        }
        return type + local.getArrayString();
    }
    private String declaration(CalculationControl control) {
        String result = localType(control.local) + " $sppLocal_" + control.local.getName();
        if (control.condition == null) { return result; }
        CalculationReference target = new CalculationReference(); target.setValue(control.local.getName());
        target.local = true; target.field = control.local; target.root = control.local; target.setReturnType(control.local.getType());
        AssignExpression assignment = new AssignExpression(); AssignOperation operator = new AssignOperation();
        operator.setType(IOperation.Opers_Type.Double); assignment.setOperation(operator);
        assignment.setLeft(target); assignment.setRight(control.condition);
        return localType(control.local) + " " + expression(assignment);
    }
    private String header(java.util.List<IJavaStatement> statements) {
        return statements.stream().map(item -> {
            if (!(item instanceof CalculationControl c)) { return expression((IExpression)item); }
            String result = declaration(c);
            for (var child : c.body) {
                CalculationControl variable = (CalculationControl)child;
                result += ", " + declaration(variable).substring(localType(variable.local).length() + 1);
            }
            return result;
        }).collect(java.util.stream.Collectors.joining(", "));
    }
    private String control(CalculationControl control) {
        boolean loop = control.kind == CalculationControl.Kind.WHILE || control.kind == CalculationControl.Kind.FOR
                || control.kind == CalculationControl.Kind.EACH;
        if (loop) loopDepth++;
        try { return controlText(control); } finally { if (loop) loopDepth--; }
    }
    private String controlText(CalculationControl control) {
        return switch (control.kind) {
            case BLOCK -> "{\n" + statements(control.body) + "}";
            case LOCAL -> declaration(control) + ";\n" + statements(control.body);
            case WHILE -> "while (" + expression(control.condition) + ") {\n" + statements(control.body) + "}";
            case FOR -> "{ for (" + header(control.init) + "; "
                    + (control.condition == null ? "true" : expression(control.condition)) + "; "
                    + header(control.update) + ") {\n" + statements(control.body) + "} }";
            case EACH -> each(control);
            case PICK -> pick(control);
            case SWITCH -> switchStatement(control);
            case BREAK -> "break;";
            case CONTINUE -> "continue;";
            case EMPTY -> ";";
            default -> throw new IllegalArgumentException("Unexpected business control " + control.kind);
        };
    }
    /** pick lowers to the for-each it abbreviates, plus the match-count check of its mode. */
    private String pick(CalculationControl control) {
        String element = temporary("$sppElement"), count = temporary("$sppMatches");
        String local = "$sppLocal_" + control.local.getName();
        boolean quantum = service.isDeclaredQuantumService();
        boolean counted = control.pickMode == CalculationControl.PickMode.ONE || quantum;
        StringBuilder condition = new StringBuilder();
        StringBuilder keys = new StringBuilder();
        for (var key : control.pickKeys) {
            String value = expression(key.value());
            // A null key value matches nothing, not the elements whose field is null.
            condition.append("java.util.Objects.nonNull(").append(value).append(") && ")
                    .append(condition(key.match())).append(" && ");
            keys.append(keys.length() == 0 ? "" : ", ").append('"').append(key.field()).append("\", ").append(value);
        }
        condition.setLength(condition.length() - 4);
        String type = localType(control.local);
        String hidden = type + " $sppLocal_" + CalculationControl.PICK_ELEMENT + " = " + element + ";\n";
        StringBuilder result = new StringBuilder(type + " " + local + " = null;\n");
        if (counted) result.append("int ").append(count).append(" = 0;\n");
        result.append("for (var ").append(element).append(" : ").append(expression(control.condition)).append(") {\n")
                .append(hidden).append("if (").append(condition).append(") {\n").append(local).append(" = ").append(element).append(";\n");
        if (counted) result.append(count).append("++;\n");
        if (control.pickMode == CalculationControl.PickMode.FIRST) result.append("break;\n");
        result.append("}\n}\n");
        String collection = "\"" + control.collectionName + "\"";
        if (control.pickMode == CalculationControl.PickMode.ONE)
            result.append("com.servpp.service.transaction.PickMatch.exactlyOne(").append(count).append(", ").append(quantum)
                    .append(", ").append(collection).append(", ").append(keys).append(");\n");
        else if (quantum)
            result.append("com.servpp.service.transaction.PickMatch.atLeastOne(").append(count).append(", ")
                    .append(collection).append(", ").append(keys).append(");\n");
        return result.toString();
    }

    private String each(CalculationControl control) {
        String element = temporary("$sppElement");
        String value = element;
        if (NumericBinding.isNumeric(control.local.getType().getName())) {
            String sourceAdapter = resolve((Reference)control.condition).getNumericAdapter();
            String targetAdapter = control.local.getNumericAdapter();
            if (targetAdapter != null) {
                value = convertAdapter(element, sourceAdapter, targetAdapter);
            } else if (sourceAdapter == null) {
                value = NUMBERS + ".decimal(" + element + ")";
            }
            value = assignmentValue(value, targetAdapter == null ? sourceAdapter : targetAdapter, control.local);
        } else if ("char".equals(control.local.getType().getName())) { value = "String.valueOf(" + element + ")"; }
        String local = "$sppLocal_" + control.local.getName();
        String body = statements(control.body);
        if (control.condition.getReturnType() instanceof SppClass from && control.local.getType() instanceof SppClass to) {
            var binding = SharedPlayerBinding.resolve(service.getDeclaringDomain(), from, to);
            if (binding != null) {
                value = binding.projectJava(element, to, 0);
                String view = temporary("$sppRoleView");
                body = "var " + view + " = " + local + ";\ntry {\n" + body + "} finally {\n"
                        + "com.servpp.service.runtime.LocalDomainServices.mergeRole("
                        + element + ", " + view + ", " + binding.javaFields() + ");\n}\n";
            }
        }
        return "for (var " + element + " : " + expression(control.condition) + ") {\n"
                + localType(control.local) + " " + local + " = " + value + ";\n"
                + body + "}";
    }

    private String switchStatement(CalculationControl control) {
        if (control.condition.getReturnType() instanceof SppEnum enumeration) {
            String enumerationSwitch = enumSwitch(control, enumeration);
            if (enumerationSwitch != null) return enumerationSwitch;
        }
        String selectorName = temporary("$sppSelector"), caseName = temporary("$sppCase");
        String adapter = findAdapter(control.condition);
        boolean number = numeric(control.condition);
        String selected = number ? (adapter == null ? decimal(control.condition) : adapted(control.condition, adapter))
                : nonNumericSwitchSelector(control.condition);
        SppLocalVar field = new SppLocalVar(control.condition.getReturnType() == null
                ? new SppClass("double") : control.condition.getReturnType(), selectorName);
        field.setPhysicalJavaType(number && adapter == null ? "java.math.BigDecimal" : "String");
        field.setNumericAdapter(adapter);
        CalculationReference reference = new CalculationReference(); reference.setValue(selectorName); reference.field = field;
        reference.setReturnType(field.getType());
        StringBuilder result = new StringBuilder("{\nvar " + selectorName + " = " + selected + ";\nint " + caseName + " = -1;\n");
        int index = 0, defaultIndex = -1;
        for (IJavaStatement item : control.body) {
            CalculationControl entry = (CalculationControl)item;
            if (entry.condition == null) { defaultIndex = index; }
            else {
                OperationExpression comparison = new OperationExpression(); LogicOperation operator = new LogicOperation();
                operator.setOperator("=="); operator.setType(IOperation.Opers_Type.Double);
                comparison.setOperation(operator); comparison.setLeft(reference); comparison.setRight(entry.condition);
                result.append("if (").append(caseName).append(" == -1 && (").append(expression(comparison))
                        .append(")) ").append(caseName).append(" = ").append(index).append(";\n");
            }
            index++;
        }
        if (defaultIndex >= 0) { result.append("if (").append(caseName).append(" == -1) ").append(caseName).append(" = ").append(defaultIndex).append(";\n"); }
        result.append("switch (").append(caseName).append(") {\n"); index = 0;
        for (IJavaStatement item : control.body) {
            result.append("case ").append(index++).append(":\n").append(statements(((CalculationControl)item).body));
        }
        return result.append("}\n}").toString();
    }

    private String enumSwitch(CalculationControl control, SppEnum enumeration) {
        StringBuilder result = new StringBuilder("switch ((")
                .append(nonNumericSwitchSelector(control.condition)).append(")")
                .append(enumeration.preservesUnknownWireValues() ? ".getMemberValue()" : ".getValue()")
                .append(") {\n");
        for (IJavaStatement item : control.body) {
            CalculationControl entry = (CalculationControl) item;
            if (entry.condition == null) {
                result.append("default:\n");
            } else {
                SppEnumItem member = enumCaseMember(enumeration, entry.condition);
                if (member == null) return null;
                String labels = enumeration.preservesUnknownWireValues() ? EnumValue.javaLiteral(member.getWireValue())
                        : member.getWireValues().stream().map(EnumValue::javaLiteral)
                                .collect(java.util.stream.Collectors.joining(", "));
                result.append("case ").append(labels).append(":\n");
            }
            result.append(statements(entry.body));
        }
        return result.append("}").toString();
    }

    private SppEnumItem enumCaseMember(SppEnum enumeration, IExpression condition) {
        if (condition instanceof EnumValue value) {
            return enumeration.getWireItem(value.getValue());
        }
        if (condition instanceof Literal literal && literal.getValue().startsWith("\"")) {
            String value = literal.getValue();
            return enumeration.getWireItem(value.substring(1, value.length() - 1));
        }
        return null;
    }

    private String nonNumericSwitchSelector(IExpression selector) {
        String value = expression(selector);
        if (selector.getReturnType() instanceof SppEnum enumeration && enumeration.getMissingItem() != null) {
            return scalarEnumReference(selector) ? value : withEnumFallback(enumeration, value);
        }
        return "java.util.Objects.requireNonNull(" + value + ")";
    }

    private boolean scalarEnumReference(IExpression expression) {
        return expression instanceof CalculationReference reference && reference.root != null
                && reference.field != null && reference.field.getArrayDimension() == 0
                && reference.getReturnType() instanceof SppEnum;
    }

    private String withEnumFallback(SppEnum enumeration, String value) {
        var fallback = enumeration.getMissingItem();
        return fallback == null ? value
                : "java.util.Objects.requireNonNullElse(" + value + ", " + new EnumValue(enumeration, fallback).getExpr() + ")";
    }

    public String expression(IExpression expression) {
        if (expression instanceof EnumConstruction construction) {
            return construction.render(this::expression);
        }
        if (expression instanceof CalculationReference reference && reference.field instanceof com.servpp.lang.models.SppConstant constant)
            return constant.getJavaValue();
        if (scalarEnumReference(expression)) {
            return withEnumFallback((SppEnum) expression.getReturnType(), expression.getExpr());
        }
        if (expression instanceof ParticipantConstruction construction) {
            return "new " + construction.getJavaType() + (construction.isCollection()
                    ? "[] {" + construction.getElements().stream().map(this::expression).collect(java.util.stream.Collectors.joining(", ")) + "}"
                    : "()");
        }
        // OpenAPI models represent business char fields as strings. Primitive parameters stay char.
        if (service.hasBusinessImplementation() && expression instanceof Literal literal && literal.getValue().startsWith("'")) {
            return "String.valueOf(" + literal.getValue() + ")";
        }
        if (service.hasBusinessImplementation() && expression instanceof Reference reference
                && reference.getReturnType() != null && "char".equals(reference.getReturnType().getName())
                && !reference.getValue().contains(".")) {
            return "String.valueOf(" + reference.getExpr() + ")";
        }
        if (expression instanceof ConditionalExpression conditional) {
            if (numeric(conditional)) { return decimal(conditional); }
            return "(" + condition(conditional.getCondition()) + " ? " + expression(conditional.getWhenTrue())
                    + " : " + expression(conditional.getWhenFalse()) + ")";
        }
        if (expression instanceof CalculationFunction function) {
            if (function.getName().equals("append")) {
                return "com.servpp.service.runtime.ParticipantCollections.append(" + expression(function.getArguments().get(0))
                        + ", " + roleValue(function.getArguments().get(1), function.getReturnType(), 0) + ")";
            }
            if (function.getName().equals("sameFacts")) { return factsComparison(function); }
            if (function.getName().equals("copy")) {
                return "com.servpp.service.runtime.ParticipantCopies.copy(" + expression(function.getArguments().get(0)) + ")";
            }
            if (java.util.Set.of("isGregorianDate", "isAsciiDigits").contains(function.getName())) { return function(function, null); }
            String adapter = findAdapter(function);
            return adapter == null ? decimal(function) : adapted(function, adapter);
        }
        if (expression instanceof IOperationExpression operation) {
            String operator = operation.getOperation().getOperator();
            IExpression left = operation.getLeft(), right = operation.getRight();
            if ("==".equals(operator) || "!=".equals(operator)) {
                var lhs = BlankLiteral.unwrap(left);
                var rhs = BlankLiteral.unwrap(right);
                if (lhs instanceof BlankLiteral || rhs instanceof BlankLiteral) {
                    BlankLiteral blank = (BlankLiteral) (lhs instanceof BlankLiteral ? lhs : rhs);
                    var operand = lhs instanceof BlankLiteral ? rhs : lhs;
                    var ref = operand instanceof CalculationReference reference ? reference : null;
                    return ("!=".equals(operator) ? "!" : "") + blank.matches(expression(operand),
                            ref == null ? null : ref.field, receiver(ref));
                }
            }
            if (operation.getOperation() instanceof IAssignOperation assignment && numeric(left)) {
                if (!(left instanceof Reference reference)) {
                    throw new IllegalArgumentException("PHY numeric assignment requires a field or parameter target.");
                }
                if (isNull(right) && assignment.getAssocOperation() == null && reference.getValue().contains("."))
                    return NameUtil.getNameCall(referenceName(reference), true) + "(null)";
                SppLocalVar target = resolve(reference);
                String adapter = target.getNumericAdapter();
                if (adapter == null) { adapter = findAdapter(right); }
                String value = adapter == null ? decimal(right) : adapted(right, adapter);
                String compound = assignment.getAssocOperation();
                if (compound != null && !compound.isBlank()) {
                    value = adapter == null ? arithmetic(compound, decimal(left), value)
                            : adapterCall(adapter) + "." + arithmeticMethod(compound) + "(" + adapted(left, adapter) + ", " + value + ")";
                }
                String converted = assignmentValue(value, adapter, target);
                if (reference.getValue().contains(".") && "short".equals(target.getJavaType())) {
                    converted = "(int) (" + converted + ")";
                }
                return reference.getValue().contains(".")
                        ? NameUtil.getNameCall(referenceName(reference), true) + "(" + converted + ")"
                        : referenceName(reference) + " = " + converted;
            }
            if (operation.getOperation() instanceof IAssignOperation && left instanceof Reference reference) {
                if (entranceCollection(reference))
                    return "com.servpp.service.runtime.ParticipantFacts.hydrateCollection(" + expression(left)
                            + ", com.servpp.service.runtime.ParticipantCollections.list(" + roleValue(right, left.getReturnType(), 1) + "))";
                String value = BlankLiteral.unwrap(right) instanceof BlankLiteral blank ? blank.write(resolve(reference), receiver(reference))
                        : right instanceof Literal && left.getReturnType() instanceof com.servpp.lang.models.SppEnum
                        ? new AssignOperation().getRightExpr(left, right)
                        : roleValue(right, left.getReturnType(), resolve(reference) == null ? 0 : resolve(reference).getArrayDimension());
                boolean projected = roleBinding(right, left.getReturnType()) != null;
                if (resolve(reference) != null && resolve(reference).getArrayDimension() == 1
                        && reference.getValue().contains(".") && rootArray(right) && !projected) {
                    value = "com.servpp.service.runtime.ParticipantCollections.list(" + value + ")";
                } else if (resolve(reference) != null && resolve(reference).getArrayDimension() == 1
                        && !reference.getValue().contains(".") && (modelCollection(right) || projected)) {
                    String arrayType=localType(resolve(reference));
                    String componentType=arrayType.substring(0,arrayType.length()-2);
                    value="(" + arrayType + ") com.servpp.service.runtime.ParticipantCollections.array(" + value + ", " + componentType + ".class)";
                }
                if (right instanceof Reference && reference.getValue().contains(".") && resolve(reference) != null && resolve(reference).getArrayDimension() == 0
                        && resolve(reference).getType() instanceof SppClass && resolve(reference).getType().getType() != null)
                    value = "com.servpp.service.runtime.ParticipantFacts.assign(" + expression(left) + ", " + value + ")";
                if (operation.getOperation() instanceof IAssignOperation assignment
                        && assignment.getAssocOperation() != null && !assignment.getAssocOperation().isBlank()) {
                    value = "(" + expression(left) + " " + assignment.getAssocOperation() + " " + value + ")";
                }
                return reference.getValue().contains(".")
                        ? NameUtil.getNameCall(referenceName(reference), true) + "(" + value + ")"
                        : referenceName(reference) + " = " + value;
            }
            if (operation instanceof OperationExpression comparison && comparison.ordering != null) {
                if (comparison.ordering == OperationExpression.Ordering.TEXT) return textOrdering(left, right, operator);
                return enumOrderOperand(left) + ".compareTo(" + enumOrderOperand(right) + ") " + operator + " 0";
            }
            if (isComparison(operator) && numeric(left) && numeric(right)) {
                String adapter = findAdapter(left);
                if (adapter == null) { adapter = findAdapter(right); }
                if (adapter != null) {
                    return adapterCall(adapter) + ".compare(" + adapted(left, adapter) + ", " + adapted(right, adapter) + ") " + operator + " 0";
                }
                return "(" + decimal(left) + ").compareTo(" + decimal(right) + ") " + operator + " 0";
            }
            if (numeric(operation)) { return decimal(operation); }
            if ("(".equals(operator)) { return "(" + expression(right) + ")"; }
            if ("&&".equals(operator) || "||".equals(operator)) {
                return "(" + condition(left) + ") " + operator + " (" + condition(right) + ")";
            }
            if ("!".equals(operator)) { return "!(" + condition(right) + ")"; }
            if ("+".equals(operator) && (!numeric(left) || !numeric(right))) {
                return "(" + expression(left) + " + " + expression(right) + ")";
            }
            if (isComparison(operator) && (isNull(left) || isNull(right))) {
                return "(" + expression(left) + " " + operator + " " + expression(right) + ")";
            }
            if (("==".equals(operator) || "!=".equals(operator)) && left != null && right != null
                    && left.getReturnType() instanceof SppClass participant && participant.getType() != null
                    && right.getReturnType() instanceof SppClass other && other.getType() != null) {
                String same = participant.getIdentityPaths().isEmpty()
                        ? factsComparison(new CalculationFunction("sameFacts", java.util.List.of(left, right)))
                        : "com.servpp.service.runtime.ParticipantFacts.sameIdentity("+expression(left)+", "+expression(right)+", java.util.List.of("
                            +participant.getIdentityPaths().stream().map(path -> "\""+path+"\"").collect(java.util.stream.Collectors.joining(", "))+"))";
                return "!=".equals(operator) ? "!(" + same + ")" : same;
            }
            if ("==".equals(operator) || "!=".equals(operator)) {
                String a = expression(left), b = expression(right);
                SppEnum enumeration = null;
                if (left.getReturnType() instanceof SppEnum leftEnum) {
                    enumeration = leftEnum;
                    if (right instanceof Literal) b = new AssignOperation().getRightExpr(left, right);
                } else if (right.getReturnType() instanceof SppEnum rightEnum) {
                    enumeration = rightEnum;
                    if (left instanceof Literal) a = new AssignOperation().getRightExpr(right, left);
                }
                if (enumeration != null && enumeration.preservesUnknownWireValues()) {
                    return ("!=".equals(operator) ? "!" : "") + EnumValue.javaType(enumeration)
                            + ".sameMember(" + a + ", " + b + ")";
                }
                if (!valueEquality(left) && !valueEquality(right)) { return "(" + a + " " + operator + " " + b + ")"; }
                return ("!=".equals(operator) ? "!" : "") + "java.util.Objects.equals(" + a + ", " + b + ")";
            }
            if (containsNumeric(operation) && !"=".equals(operator)) {
                throw new IllegalArgumentException("PHY numeric operator " + operator + " has no exact implementation.");
            }
        }
        return expression.getExpr();
    }

    private String textOrdering(IExpression left, IExpression right, String operator) {
        left = BlankLiteral.unwrap(left);
        right = BlankLiteral.unwrap(right);
        String a = textOrderOperand(left);
        String b = textOrderOperand(right);
        if (left instanceof BlankLiteral blank && !(right instanceof BlankLiteral)) b = blankOrderOperand(blank, right, b);
        if (right instanceof BlankLiteral blank && !(left instanceof BlankLiteral)) a = blankOrderOperand(blank, left, a);
        String runtime = "com.servpp.service.runtime.TextOrdering";
        return runtime + ".compareText(" + a + ", " + b + ", " + runtime + ".Collation."
                + service.getStringCollation().name() + ") " + operator + " 0";
    }

    private String blankOrderOperand(BlankLiteral blank, IExpression operand, String javaValue) {
        var ref = operand instanceof CalculationReference reference ? reference : null;
        return blank.orderingValue(javaValue, ref == null ? null : ref.field, receiver(ref));
    }

    private String textOrderOperand(IExpression operand) {
        operand = BlankLiteral.unwrap(operand);
        if (operand instanceof BlankLiteral) return "\"\"";
        if (operand instanceof ConditionalExpression conditional) {
            return "(" + condition(conditional.getCondition()) + " ? " + textOrderOperand(conditional.getWhenTrue())
                    + " : " + textOrderOperand(conditional.getWhenFalse()) + ")";
        }
        return expression(operand);
    }

    private String enumOrderOperand(IExpression operand) {
        SppEnum enumeration = (SppEnum) BlankLiteral.unwrap(operand).getReturnType();
        String value = expression(BlankLiteral.unwrap(operand));
        return enumeration.preservesUnknownWireValues() ? "(" + value + ").kind()" : "(" + value + ")";
    }

    private String decimal(IExpression expression) {
        if (!numeric(expression)) { throw new IllegalArgumentException("PHY numeric operand must be a number."); }
        if (expression instanceof Reference reference) {
            String value = reference.getExpr();
            if (resolve(reference).getNumericAdapter() != null) { return adapterDecimal(value, resolve(reference).getNumericAdapter()); }
            return "java.math.BigDecimal".equals(resolve(reference).getJavaType())
                    ? "(" + value + ")" : NUMBERS + ".decimal(" + value + ")";
        }
        if (expression instanceof Literal literal) {
            return "new java.math.BigDecimal(\"" + normalizeLiteral(literal.getValue()) + "\")";
        }
        if (expression instanceof ConditionalExpression conditional) {
            return "(" + condition(conditional.getCondition()) + " ? " + decimal(conditional.getWhenTrue())
                    + " : " + decimal(conditional.getWhenFalse()) + ")";
        }
        if (expression instanceof CalculationFunction function) { return function(function, null); }
        IOperationExpression operation = (IOperationExpression) expression;
        String operator = operation.getOperation().getOperator();
        if ("(".equals(operator)) { return "(" + decimal(operation.getRight()) + ")"; }
        if (operation.getLeft() == null && ("+".equals(operator) || "-".equals(operator))) {
            String value = decimal(operation.getRight());
            return "-".equals(operator) ? "(" + value + ").negate()" : value;
        }
        return arithmetic(operator, decimal(operation.getLeft()), decimal(operation.getRight()));
    }

    private String arithmetic(String operator, String left, String right) {
        if ("/".equals(operator)) return NUMBERS + ".divide(" + left + ", " + right + ")";
        String method = arithmeticMethod(operator);
        return "(" + left + ")." + method + "(" + right + ")";
    }

    private String arithmeticMethod(String operator) {
        return switch (operator) {
            case "+" -> "add";
            case "-" -> "subtract";
            case "*" -> "multiply";
            case "/" -> "divideIntermediate";
            case "%" -> "remainder";
            default -> throw new IllegalArgumentException("PHY numeric operator " + operator + " has no exact implementation.");
        };
    }

    public static String convertNumber(String value, String targetType) {
        String result = convert(NUMBERS + ".decimal(" + value + ")", targetType);
        return "short".equals(targetType) ? "(int) (" + result + ")" : result;
    }

    public static String convertNumber(String value, com.servpp.lang.models.SppParameter source,
                                       com.servpp.lang.models.SppParameter target) {
        String sourceAdapter = source.getNumericAdapter();
        String targetAdapter = target.getNumericAdapter();
        if (targetAdapter != null) {
            return convertAdapter(value, sourceAdapter, targetAdapter);
        }
        String decimal = sourceAdapter == null ? NUMBERS + ".decimal(" + value + ")"
                : "com.servpp.service.numeric.NumericAdapters.toDecimal(" + value
                    + ", com.servpp.service.numeric.NumericAdapters.get(" + sourceAdapter + ".class))";
        String result = convertSpecification(decimal, target);
        return "short".equals(target.getJavaType()) ? "(int) (" + result + ")" : result;
    }

    private static String convertAdapter(String value, String sourceAdapter, String targetAdapter) {
        return adapterCall(targetAdapter) + ".convert("
                + (sourceAdapter == null ? NUMBERS + ".decimal(" + value + ")" : value)
                + ", " + adapterCall(sourceAdapter == null ? "com.servpp.service.numeric.DecimalNumericAdapter" : sourceAdapter) + ")";
    }

    private String assignmentValue(String value, String adapter, SppLocalVar target) {
        var declaredMode = target.getDeclaredRoundingMode();
        String mode = "java.math.RoundingMode." + (declaredMode == null ? "DOWN" : declaredMode.name());
        Integer declaredScale = target.getDeclaredNumericScale();
        if (target.getNumericAdapter() != null) {
            return declaredMode == null ? value
                    : adapterCall(adapter) + ".round(" + value + ", " + declaredScale + ", " + mode + ")";
        }
        if (adapter != null) value = adapterDecimal(value, adapter);
        String spec = target.getPhysicalNumericSpecification();
        int[] physical = NumericBinding.dimensions(spec == null ? target.getDeclaredNumericSpecification() : spec);
        // Preserve legacy capacity when PHY replaces a decimal declaration without a business rounding mode.
        Integer scale = declaredMode != null ? declaredScale
                : physical != null ? Integer.valueOf(physical[1])
                : integralRepresentation(target.getJavaType()) ? declaredScale : null;
        if (scale != null) {
            if (physical != null && physical[1] == scale) {
                value = NUMBERS + ".specification(" + value + ", " + physical[0] + ", " + scale + ", " + mode + ")";
                return convert(value, target.getJavaType());
            }
            value = "(" + value + ").setScale(" + scale + ", " + mode + ")";
        }
        return convertSpecification(value, target);
    }

    private static boolean integralRepresentation(String type) {
        return switch (type) {
            case "short", "int", "long", "BigInteger", "java.math.BigInteger" -> true;
            default -> false;
        };
    }

    private static String convertSpecification(String value, SppParameter field) {
        String spec = field.getPhysicalNumericSpecification();
        int[] dimensions = spec == null ? null : NumericBinding.dimensions(spec);
        if (dimensions != null) value = NUMBERS + ".specification(" + value + ", " + dimensions[0] + ", " + dimensions[1] + ")";
        return convert(value, field.getJavaType());
    }

    private static String convert(String value, String type) {
        return switch (type) {
            case "java.math.BigDecimal", "BigDecimal", "decimal" -> value;
            case "java.math.BigInteger", "BigInteger" -> "(" + value + ").toBigIntegerExact()";
            case "short", "int", "long" -> "(" + value + ")." + type + "ValueExact()";
            case "float", "double" -> NUMBERS + "." + type + "Exact(" + value + ")";
            default -> throw new IllegalArgumentException("Unsupported PHY numeric target " + type);
        };
    }

    private boolean numeric(IExpression expression) {
        if (expression instanceof CalculationFunction function) { return !java.util.Set.of("copy", "append", "isGregorianDate", "isAsciiDigits", "sameFacts").contains(function.getName()); }
        if (expression instanceof ConditionalExpression conditional) {
            return numeric(conditional.getWhenTrue()) && numeric(conditional.getWhenFalse());
        }
        if (expression instanceof Reference reference) {
            SppLocalVar field = resolve(reference);
            return field != null && field.getArrayDimension() == 0 && NumericBinding.isNumeric(field.getType().getName());
        }
        if (expression instanceof Literal literal) {
            try { normalizeLiteral(literal.getValue()); return true; }
            catch (NumberFormatException e) { return false; }
        }
        if (expression instanceof IOperationExpression operation) {
            String operator = operation.getOperation().getOperator();
            if ("(".equals(operator)) { return numeric(operation.getRight()); }
            return java.util.Set.of("+", "-", "*", "/", "%").contains(operator)
                    && (operation.getLeft() == null || numeric(operation.getLeft())) && numeric(operation.getRight());
        }
        return false;
    }

    private String statements(java.util.List<IJavaStatement> statements) {
        return statements.stream().map(this::statement).collect(java.util.stream.Collectors.joining("\n", "", "\n"));
    }

    private static String adapterCall(String adapter) { return "com.servpp.service.numeric.NumericAdapters.get(" + adapter + ".class)"; }
    private String adapterDecimal(String value, String adapter) {
        return "com.servpp.service.numeric.NumericAdapters.toDecimal(" + value + ", " + adapterCall(adapter) + ")";
    }
    private String findAdapter(IExpression expression) {
        if (expression instanceof Reference reference) { return resolve(reference) == null ? null : resolve(reference).getNumericAdapter(); }
        if (expression instanceof CalculationFunction function) {
            for (IExpression argument : function.getArguments()) { String found = findAdapter(argument); if (found != null) { return found; } }
        }
        if (expression instanceof ConditionalExpression conditional) {
            String found = findAdapter(conditional.getWhenTrue()); return found == null ? findAdapter(conditional.getWhenFalse()) : found;
        }
        if (expression instanceof IOperationExpression operation) {
            String found = findAdapter(operation.getLeft()); return found == null ? findAdapter(operation.getRight()) : found;
        }
        return null;
    }
    private String adapted(IExpression expression, String adapter) {
        String call = adapterCall(adapter);
        if (expression instanceof Reference reference) {
            String sourceAdapter = resolve(reference).getNumericAdapter();
            if (adapter.equals(sourceAdapter)) { return reference.getExpr(); }
            return call + ".convert(" + (sourceAdapter == null ? decimal(reference) : reference.getExpr()) + ", "
                    + adapterCall(sourceAdapter == null ? "com.servpp.service.numeric.DecimalNumericAdapter" : sourceAdapter) + ")";
        }
        if (expression instanceof Literal literal) { return call + ".literal(\"" + normalizeLiteral(literal.getValue()) + "\")"; }
        if (expression instanceof ConditionalExpression conditional) {
            return "(" + condition(conditional.getCondition()) + " ? " + adapted(conditional.getWhenTrue(), adapter)
                    + " : " + adapted(conditional.getWhenFalse(), adapter) + ")";
        }
        if (expression instanceof CalculationFunction function) { return function(function, adapter); }
        IOperationExpression operation = (IOperationExpression) expression;
        String operator = operation.getOperation().getOperator();
        if (operator.equals("(")) { return "(" + adapted(operation.getRight(), adapter) + ")"; }
        if (operation.getLeft() == null) {
            String right = adapted(operation.getRight(), adapter);
            return operator.equals("-") ? call + ".negate(" + right + ")" : right;
        }
        return call + "." + arithmeticMethod(operator) + "(" + adapted(operation.getLeft(), adapter) + ", " + adapted(operation.getRight(), adapter) + ")";
    }

    private String function(CalculationFunction function, String adapter) {
        var args = function.getArguments();
        String name = function.getName();
        if (java.util.Set.of("isAsciiDigits", "parseUnsignedInteger").contains(name)) {
            if (args.size() != 1) { throw new IllegalArgumentException(name + " requires one String argument."); }
            String value = "com.servpp.service.numeric.AsciiIntegerText." + name + "(" + expression(args.get(0)) + ")";
            return adapter == null || name.equals("isAsciiDigits") ? value
                    : adapterCall(adapter) + ".literal((" + value + ").toPlainString())";
        }
        if (name.equals("addUtcMonths")) {
            if (args.size() != 2) throw new IllegalArgumentException("addUtcMonths requires two arguments.");
            String value = "com.servpp.service.calendar.GregorianDates.addUtcMonths(" + decimal(args.get(0)) + ", " + decimal(args.get(1)) + ")";
            return adapter == null ? value : adapterCall(adapter) + ".literal((" + value + ").toPlainString())";
        }
        if (java.util.Set.of("isGregorianDate", "dateYear", "dateMonth", "dateDay", "dateEpochDay").contains(name)) {
            if (args.size() != 1) { throw new IllegalArgumentException(name + " requires one encoded date."); }
            String value = "com.servpp.service.calendar.GregorianDates." + name + "(" + decimal(args.get(0)) + ")";
            return adapter == null || name.equals("isGregorianDate") ? value
                    : adapterCall(adapter) + ".literal((" + value + ").toPlainString())";
        }
        int expected = java.util.Set.of("abs", "floor", "ceil").contains(name) ? 1 : 2;
        if (args.size() != expected) { throw new IllegalArgumentException(name + " requires " + expected + " arguments."); }
        java.util.function.Function<IExpression, String> render = value -> adapter == null ? decimal(value) : adapted(value, adapter);
        String value = render.apply(args.get(0));
        String call = adapterCall(adapter == null ? "com.servpp.service.numeric.DecimalNumericAdapter" : adapter);
        if (name.equals("abs")) { return call + ".abs(" + value + ")"; }
        if (name.equals("min") || name.equals("max")) { return call + "." + name + "(" + value + ", " + render.apply(args.get(1)) + ")"; }
        String mode = switch (name) {
            case "roundHalfUp" -> "HALF_UP";
            case "roundHalfEven" -> "HALF_EVEN";
            case "roundDown" -> "DOWN";
            case "roundUp" -> "UP";
            case "floor" -> "FLOOR";
            case "ceil" -> "CEILING";
            default -> throw new IllegalArgumentException("Unknown business function " + name);
        };
        String places = args.size() == 1 ? "0" : "(" + decimal(args.get(1)) + ").intValueExact()";
        IExpression input = args.get(0);
        while (input instanceof IOperationExpression brackets && brackets.getOperation().getOperator().equals("(")) { input = brackets.getRight(); }
        if (input instanceof IOperationExpression division && division.getOperation().getOperator().equals("/")) {
            return call + ".divideRounded(" + render.apply(division.getLeft()) + ", " + render.apply(division.getRight())
                    + ", " + places + ", java.math.RoundingMode." + mode + ")";
        }
        return call + ".round(" + value + ", " + places + ", java.math.RoundingMode." + mode + ")";
    }

    private String factsComparison(CalculationFunction function) {
        var arguments = function.getArguments();
        if (arguments.size() != 2 || !(arguments.get(0).getReturnType() instanceof SppClass model)) {
            throw new IllegalArgumentException("sameFacts requires two typed participants.");
        }
        java.util.Map<String, SppClass> types = new java.util.LinkedHashMap<>();
        collectFactTypes(model, types);
        String runtime = "com.servpp.service.runtime.ParticipantFacts";
        java.util.List<String> schemas = new java.util.ArrayList<>();
        for (SppClass type : types.values()) {
            java.util.List<String> fields = new java.util.ArrayList<>();
            for (var field : type.getSppFieldList()) {
                if (field.isSyntheticRolePerformer()) { continue; }
                String getter = "get" + NameUtil.firstToLowerCase(field.getName(), false);
                fields.add("new " + runtime + ".Field(\"" + getter + "\""
                        + (field.getNumericAdapter() == null ? "" : ", " + adapterCall(field.getNumericAdapter())) + ")");
            }
            schemas.add("new " + runtime + ".Type(\"" + type.getName() + "\", java.util.List.of(" + String.join(", ", fields) + "))");
        }
        return runtime + ".same(" + expression(arguments.get(0)) + ", " + expression(arguments.get(1))
                + ", " + String.join(", ", schemas) + ")";
    }

    private void collectFactTypes(SppClass type, java.util.Map<String, SppClass> result) {
        if (result.putIfAbsent(type.getName(), type) != null) { return; }
        for (var field : type.getSppFieldList()) {
            if (!field.isSyntheticRolePerformer() && field.getNumericAdapter() == null
                    && field.getType() instanceof SppClass nested
                    && !(nested instanceof SppService)) {
                collectFactTypes(nested, result);
            }
        }
    }

    private boolean containsNumeric(IExpression expression) {
        if (numeric(expression)) { return true; }
        if (expression instanceof IOperationExpression operation) {
            return containsNumeric(operation.getLeft()) || containsNumeric(operation.getRight());
        }
        return false;
    }

    private boolean isNull(IExpression expression) {
        return expression instanceof Literal literal && "null".equals(literal.getValue());
    }

    private boolean valueEquality(IExpression expression) {
        if (expression instanceof Literal literal) {
            return literal.getValue().startsWith("\"") || literal.getValue().startsWith("'")
                    || literal.getValue().equals("true") || literal.getValue().equals("false");
        }
        return expression != null && expression.getReturnType() != null
                && (expression.getReturnType() instanceof com.servpp.lang.models.SppEnum
                    || java.util.Set.of("String", "char", "boolean").contains(expression.getReturnType().getName()));
    }

    private boolean isComparison(String operator) {
        return java.util.Set.of("<", "<=", ">", ">=", "==", "!=").contains(operator);
    }

    private SharedPlayerBinding roleBinding(IExpression value, com.servpp.lang.models.SppCompilationUnit target) {
        return value.getReturnType() instanceof SppClass from && target instanceof SppClass to
                ? SharedPlayerBinding.resolve(service.getDeclaringDomain(), from, to) : null;
    }

    private String roleValue(IExpression value, com.servpp.lang.models.SppCompilationUnit target, int dimensions) {
        var binding = roleBinding(value, target);
        return binding == null ? expression(value) : binding.projectJava(expression(value), (SppClass) target, dimensions);
    }

    private boolean entranceCollection(Reference reference) {
        return !reference.getValue().contains(".") && !(reference instanceof CalculationReference ref && ref.local)
                && service.getServiceBody().getSppLocalVarList().stream()
                    .anyMatch(parameter -> parameter.getName().equals(reference.getValue()) && parameter.isParticipantCollection());
    }
    private boolean modelCollection(IExpression value) {
        if (value instanceof CalculationFunction function && function.getName().equals("append")) { return true; }
        if (value instanceof CalculationFunction function && function.getName().equals("copy")) {
            return modelCollection(function.getArguments().get(0));
        }
        return value instanceof Reference reference && (reference.getValue().contains(".") || entranceCollection(reference))
                && resolve(reference) != null && resolve(reference).getArrayDimension() == 1;
    }
    private boolean rootArray(IExpression value) {
        if (value instanceof ParticipantConstruction construction) { return construction.isCollection(); }
        if (value instanceof CalculationFunction function && function.getName().equals("copy")) {
            return rootArray(function.getArguments().get(0));
        }
        return value instanceof Reference reference && !reference.getValue().contains(".") && !entranceCollection(reference)
                && resolve(reference) != null && resolve(reference).getArrayDimension() == 1;
    }

    private SppLocalVar resolve(Reference reference) {
        if (reference instanceof CalculationReference ref && ref.field != null) { return ref.field; }
        String[] path = reference.getValue().split("\\.");
        SppLocalVar current = service.getServiceBody().getSppLocalVarList().stream()
                .filter(parameter -> parameter.getName().equals(path[0])).findFirst().orElse(null);
        for (int i = 1; i < path.length && current != null; i++) {
            current = current.getType() instanceof SppClass cls ? cls.getField(path[i]) : null;
        }
        return current;
    }

    public static String normalizeLiteral(String source) {
        if (source.startsWith("-") || source.startsWith("+")) {
            String value = normalizeLiteral(source.substring(1));
            return source.startsWith("-") ? new java.math.BigDecimal(value).negate().toString() : value;
        }
        String value = source.replace("_", "");
        if (value.matches("(?i)0x[0-9a-f]+[l]?")) {
            return new java.math.BigInteger(value.replaceAll("[lL]$", "").substring(2), 16).toString();
        }
        if (value.matches("(?i)0b[01]+[l]?")) {
            return new java.math.BigInteger(value.replaceAll("[lL]$", "").substring(2), 2).toString();
        }
        if (value.matches("0[0-7]+[lL]?")) {
            return new java.math.BigInteger(value.replaceAll("[lL]$", ""), 8).toString();
        }
        value = value.replaceAll("[fFdDlL]$", "");
        return new java.math.BigDecimal(value).toString();
    }
}
