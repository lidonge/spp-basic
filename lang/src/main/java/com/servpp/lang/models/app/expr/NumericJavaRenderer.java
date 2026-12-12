package com.servpp.lang.models.app.expr;

import com.servpp.lang.general.NameUtil;
import com.servpp.lang.models.SharedPlayerBinding;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppEnum;
import com.servpp.lang.models.SppEnumItem;
import com.servpp.lang.models.SppField;
import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.SppParameter;
import com.servpp.lang.models.SppRoleMapper;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.SppSourcePosition;
import com.servpp.lang.models.app.NumericBinding;

/** Lowers the original mathematical AST using the selected physical field types. */
public final class NumericJavaRenderer {
    private static final String NUMBERS = "com.servpp.service.numeric.ExactNumbers";
    private static final String MATH = "com.servpp.service.runtime.BusinessChecks";
    private static final String CHECKED = "com.servpp.calc.CalcNumbers";
    private final SppService service;
    private int temporary;

    public NumericJavaRenderer(SppService service) { this.service = service; }

    public String takeAssignment(SppField field, IExpression value) {
        var target = new CalculationReference();
        target.setValue("$sppTakeTarget." + field.getName());
        target.field = field;
        target.setReturnType(field.getType());
        var assignment = new AssignExpression();
        var operator = new AssignOperation();
        operator.setType(IOperation.Opers_Type.Double);
        assignment.setOperation(operator);
        assignment.setLeft(target);
        assignment.setRight(value);
        return expression(assignment) + ";";
    }

    public String statement(IJavaStatement statement) {
        String rendered = renderStatement(statement);
        if (checked() && !(statement instanceof CalculationControl control
                && (control.kind == CalculationControl.Kind.BLOCK || control.kind == CalculationControl.Kind.EMPTY)))
            rendered = "$sppBudget.step();\n" + rendered;
        return SppSourcePosition.wrap(service.sourceOf(statement), rendered);
    }

    private boolean checked() { return service.getPushdownReadLimit() > 0; }

    private String bounded(String value) {
        return checked() ? CHECKED + ".bounded(" + value + ")" : value;
    }

    private String decision(IJavaStatement statement, IExpression expression) {
        return SppSourcePosition.condition(service.sourceOf(statement), condition(expression));
    }

    private String renderStatement(IJavaStatement statement) {
        if (statement instanceof QuantumTransferStatement transfer) { return transfer(transfer); }
        if (statement instanceof CalculationServiceCall call) {
            String type = call.callee.getBasePackage() + "." + call.callee.getDomainName() + ".handler." + call.callee.getName();
            var args = call.resolvedArguments.stream().map(reference -> {
                String value = expression(reference);
                if (reference.field != null && reference.field.isParticipantCollection())
                    return "com.servpp.service.runtime.ParticipantCollections.list(" + value + ")";
                if (reference.field != null && reference.field.getArrayDimension() == 1 && reference.getValue().contains("."))
                {
                    String element = reference.field.getJavaType().contains(".") ? reference.field.getJavaType()
                            : reference.field.getType().getPackageName() + "." + reference.field.getJavaType();
                    return "(" + element + "[]) com.servpp.service.runtime.ParticipantCollections.array(" + value + ", " + element + ".class)";
                }
                return value;
            }).toList();
            String receiver = "((" + type + ") com.servpp.service.server.DefaultServiceContainer.getInstance().getService(\""
                    + service.getDomainName() + "\", \"" + call.name + "\"))." + call.name;
            return SharedPlayerBinding.invocation(receiver, args, call.callee.getServiceBody().getSppLocalVarList(),
                    call.roleBindings) + ";";
        }
        if (statement instanceof CalculationControl control) { return control(control); }
        if (statement instanceof CalculationRule rule) {
            String result = "if (" + decision(rule, rule.getCondition()) + ") {\n" + statements(rule.getWhenTrue()) + "}";
            if (!rule.getWhenFalse().isEmpty()) { result += " else {\n" + statements(rule.getWhenFalse()) + "}"; }
            return result;
        }
        if (statement instanceof RequireStatement require) {
            String result = SppSourcePosition.condition(service.sourceOf(require), condition(require.getCondition()),
                    require.isQuantumConstraint() ? "check" : "require", require.sourceText);
            if (checked()) return "if (!(" + result + ")) { com.servpp.service.transaction.SourceTransactionBoundary.rejectCurrent("
                    + require.renderMessage(this::expression) + "); }";
            if (service.isDeclaredQuantumService()) return "com.servpp.service.transaction.QuantumConstraintProvider.check("
                    + result + ", " + require.getMessage() + ");";
            return "if (!(" + result + ")) { com.servpp.service.runtime.BusinessChecks.fail("
                    + require.renderMessage(this::expression) + "); return; }";
        }
        if (statement instanceof IOperationExpression operation) {
            String value = expression(operation) + ";";
            if (operation.getOperation() instanceof IAssignOperation && operation.getLeft() instanceof Reference target
                    && target.getValue().contains(".") && service.hasBusinessImplementation()) {
                String property = target.getValue().substring(target.getValue().lastIndexOf('.') + 1);
                value = "com.servpp.service.runtime.ArrayRetirement.beforeWrite(" + receiver(target)
                        + ", \"" + property + "\");\n" + value;
                if (com.servpp.lang.emit.native_.QuantumEmit.graph(service)) {
                    String cap = Character.toUpperCase(property.charAt(0)) + property.substring(1);
                    value = "{ final var $sppW = " + receiver(target) + "; final var $sppB = $sppW.get" + cap + "(); "
                            + "com.servpp.service.ngr.QuantumGraph.undo($sppW, \"" + property + "\", () -> $sppW.set" + cap
                            + "($sppB)); }\n" + value;
                }
            }
            return value;
        }
        return statement.getJavaStatement();
    }

    /** NGR S1: whether the amount of this transfer reads a balance (evaluated against the balances held at lock time). */
    public boolean needsStoreAmount(QuantumTransferStatement transfer) {
        return QuantumAmountWire.needsStore(transfer.amount(), amountHost());
    }

    /** NGR S1: the quantum fields the amount of this transfer reads, or null when it calls a prefab. */
    public java.util.List<String> quantumOperands(QuantumTransferStatement transfer) {
        var host = amountHost();
        if (QuantumAmountWire.callsPrefab(transfer.amount(), host)) return null;
        java.util.List<Reference> references = new java.util.ArrayList<>();
        quantumOperands(transfer.amount(), host, references);
        return references.stream().map(Reference::getValue).toList();
    }

    private static void quantumOperands(IExpression expression, QuantumAmountWire.Host host, java.util.List<Reference> paths) {
        if (expression == null) return;
        if (expression instanceof Reference reference) { if (host.isQuantum(reference)) paths.add(reference); return; }
        if (expression instanceof CalculationFunction function) { function.getArguments().forEach(a -> quantumOperands(a, host, paths)); return; }
        if (expression instanceof ConditionalExpression choice) {
            quantumOperands(choice.getCondition(), host, paths);
            quantumOperands(choice.getWhenTrue(), host, paths);
            quantumOperands(choice.getWhenFalse(), host, paths);
            return;
        }
        if (expression instanceof IOperationExpression operation) {
            quantumOperands(operation.getLeft(), host, paths);
            quantumOperands(operation.getRight(), host, paths);
        }
    }

    /** NGR S1: while rendering an amount that reads balances, the balance of each position as held at lock time. */
    private java.util.Map<String, String> startValues;

    /** NGR S1: a fixed-amount transfer between two positions whose identities the service body resolved up front. */
    private String straightTransfer(QuantumTransferStatement transfer) {
        String name = temporary("$sppTransferAmount");
        var target = new CalculationReference();
        target.setValue(name);
        target.field = new SppLocalVar(new SppClass("decimal"), name);
        target.field.setPhysicalJavaType("java.math.BigDecimal");
        String[] from = com.servpp.lang.emit.native_.QuantumEmit.endpoint(service, referenceName(transfer.source()));
        String[] to = com.servpp.lang.emit.native_.QuantumEmit.endpoint(service, referenceName(transfer.destination()));
        var position = service.sourceOf(transfer);
        String observation = "", record = "";
        if (position != null) {
            String tracing = "com.servpp.service.trace.ExecutionTrace";
            String fromValue = decimal(transfer.source()), toValue = decimal(transfer.destination());
            observation = "boolean $sppTraceTransfer = " + tracing + ".enabled();\n"
                    + "var $sppFromBefore = $sppTraceTransfer ? " + fromValue + " : null;\n"
                    + "var $sppToBefore = $sppTraceTransfer ? " + toValue + " : null;\n";
            record = "\nif ($sppTraceTransfer) " + tracing + ".transfer(\"" + position.id() + "\", "
                    + from[0] + " + \"[\" + " + from[1] + " + \"]\", " + to[0] + " + \"[\" + " + to[1] + " + \"]\", " + name
                    + ", $sppFromBefore, " + fromValue + ", $sppToBefore, " + toValue + ");";
        }
        String amount;
        if (needsStoreAmount(transfer) && !com.servpp.lang.emit.native_.QuantumEmit.graph(service)) {
            startValues = new java.util.HashMap<>();
            java.util.List<Reference> operands = new java.util.ArrayList<>();
            quantumOperands(transfer.amount(), amountHost(), operands);
            for (Reference operand : operands)
                startValues.put(operand.getValue(), com.servpp.lang.emit.native_.QuantumEmit.startValue(service, referenceName(operand)));
            try { amount = "$q.amount(" + decimal(transfer.amount()) + ")"; } finally { startValues = null; }
        } else amount = decimal(transfer.amount());
        boolean aggregate = com.servpp.lang.emit.native_.QuantumEmit.aggregates(service);
        String opened = com.servpp.lang.emit.native_.QuantumEmit.openCreated(service, transfer.source(), referenceName(transfer.source()))
                + com.servpp.lang.emit.native_.QuantumEmit.openCreated(service, transfer.destination(), referenceName(transfer.destination()));
        return "{\n" + opened + "java.math.BigDecimal " + name + " = " + amount + ";\n"
                + "com.servpp.service.transaction.QuantumConstraintProvider.check("
                + name + " != null && " + name + ".signum() >= 0, \"QUANTUM_TRANSFER_INVALID_AMOUNT\");\n"
                + (aggregate ? "if (" + name + ".signum() != 0 && !com.servpp.service.ngr.QuantumCall.same(" + from[0] + ", " + from[1]
                        + ", " + to[0] + ", " + to[1] + ")) {\n"
                        : "com.servpp.service.ngr.QuantumCall.requireDistinct(" + from[0] + ", " + from[1] + ", " + to[0] + ", " + to[1] + ");\n")
                + observation + String.join("\n", transfer.movements(target).stream().map(this::statement).toList())
                + (aggregate ? "" : "\n$q.applied();") + record + (aggregate ? "\n}" : "") + "\n}";
    }

    private String transfer(QuantumTransferStatement transfer) {
        if (com.servpp.lang.emit.native_.QuantumEmit.straight(service))
            return checked() ? straightCheckedTransfer(transfer) : straightTransfer(transfer);
        if (checked()) { if (System.getenv("SPP_NGR_SHAPES") != null) System.err.println("NGRSHAPE " + service.getFuncName() + " CHECKED"); return checkedTransfer(transfer); }
        String name = temporary("$sppTransferAmount");
        var target = new CalculationReference();
        target.setValue(name);
        target.field = new SppLocalVar(new SppClass("decimal"), name);
        target.field.setPhysicalJavaType("java.math.BigDecimal");
        var host = amountHost();
        String amount;
        if (!service.usesQuantumParticipantGraph() && QuantumAmountWire.needsStore(transfer.amount(), host)) {
            // The amount reads a balance: the store that holds the positions evaluates it in its locked step.
            var lowered = QuantumAmountWire.lower(transfer.amount(), host);
            if (System.getenv("SPP_NGR_SHAPES") != null) System.err.println("NGRSHAPE " + service.getFuncName() + " AMOUNTEXPR");
            amount = "com.servpp.service.transaction.QuantumTransferExecution.amount(\"" + lowered.expression() + "\", "
                    + endpointArguments(transfer.source()) + ", " + endpointArguments(transfer.destination())
                    + ", new Object[] {" + String.join(", ", lowered.operands()) + "}, new Object[] {"
                    + String.join(", ", lowered.params()) + "})";
        } else amount = decimal(transfer.amount());
        String endpoints = endpointArguments(transfer.source()) + ", " + endpointArguments(transfer.destination());
        var position = service.sourceOf(transfer);
        String observation = "", record = "";
        if (position != null) {
            String tracing = "com.servpp.service.trace.ExecutionTrace";
            String from = decimal(transfer.source()), to = decimal(transfer.destination());
            observation = "boolean $sppTraceTransfer = " + tracing + ".enabled();\n"
                    + "var $sppFromBefore = $sppTraceTransfer ? " + from + " : null;\n"
                    + "var $sppToBefore = $sppTraceTransfer ? " + to + " : null;\n";
            String runtime = "com.servpp.service.transaction.QuantumTransferExecution";
            record = "\nif ($sppTraceTransfer) " + tracing + ".transfer(\"" + position.id() + "\", "
                    + runtime + ".traceEndpoint(" + endpointArguments(transfer.source()) + "), "
                    + runtime + ".traceEndpoint(" + endpointArguments(transfer.destination()) + "), " + name
                    + ", $sppFromBefore, " + from + ", $sppToBefore, " + to + ");";
        }
        return "{\n" + openCreatedEndpoint(transfer.source()) + openCreatedEndpoint(transfer.destination())
                + "java.math.BigDecimal " + name + " = " + amount + ";\n"
                + "com.servpp.service.transaction.QuantumConstraintProvider.check("
                + name + " != null && " + name + ".signum() >= 0, \"QUANTUM_TRANSFER_INVALID_AMOUNT\");\n"
                + (service.usesBoundTransferEndpoints() || service.usesQuantumParticipantGraph()
                        ? "if (" + name + ".signum() != 0 && com.servpp.service.transaction.QuantumTransferExecution.distinct("
                                + endpoints + ")) {\n"
                        : "com.servpp.service.transaction.QuantumTransferExecution.requireDistinct(" + endpoints + ");\n")
                + observation + String.join("\n", transfer.movements(target).stream().map(this::statement).toList())
                + "\ncom.servpp.service.transaction.QuantumTransferExecution.applied();" + record
                + (service.usesBoundTransferEndpoints() || service.usesQuantumParticipantGraph() ? "\n}" : "") + "\n}";
    }

    /**
     * The body of a quantum update for the direct scenario path (APP {@code scenarioPath: direct}): the same amount,
     * amount check and movements as {@link #statement}, on positions the generated caller has already locked and
     * synchronised, so without the per-call transfer bookkeeping of the generic participant. Null when the body is
     * not a sequence of fixed-amount transfers between existing positions.
     */
    public String directQuantumBody(java.util.List<IJavaStatement> statements) {
        if (statements == null || statements.isEmpty() || checked() || service.usesQuantumParticipantGraph()
                || service.usesBoundTransferEndpoints()) return null;
        var body = new StringBuilder();
        for (var statement : statements) {
            if (!(statement instanceof QuantumTransferStatement transfer)) return null;
            if (transfer.source().getValue() == null || transfer.source().getValue().equals(transfer.destination().getValue())
                    || QuantumAmountWire.needsStore(transfer.amount(), amountHost())
                    || !openCreatedEndpoint(transfer.source()).isEmpty() || !openCreatedEndpoint(transfer.destination()).isEmpty())
                return null;
            String name = temporary("$sppTransferAmount");
            var target = new CalculationReference();
            target.setValue(name);
            target.field = new SppLocalVar(new SppClass("decimal"), name);
            target.field.setPhysicalJavaType("java.math.BigDecimal");
            String rendered = "{\njava.math.BigDecimal " + name + " = " + decimal(transfer.amount()) + ";\n"
                    + "com.servpp.service.transaction.QuantumConstraintProvider.check("
                    + name + " != null && " + name + ".signum() >= 0, \"QUANTUM_TRANSFER_INVALID_AMOUNT\");\n"
                    + String.join("\n", transfer.movements(target).stream().map(this::statement).toList()) + "\n}";
            body.append(SppSourcePosition.wrap(service.sourceOf(transfer), rendered)).append('\n');
        }
        return body.toString();
    }

    /** NGR S1: a pushdown transfer staged on the two positions its endpoints select, applied once after the body. */
    private String straightCheckedTransfer(QuantumTransferStatement transfer) {
        String source = referenceName(transfer.source()), destination = referenceName(transfer.destination());
        int[] from = NumericBinding.dimensions(resolve(transfer.source()).getDeclaredNumericSpecification());
        int[] to = NumericBinding.dimensions(resolve(transfer.destination()).getDeclaredNumericSpecification());
        return "{\n" + com.servpp.lang.emit.native_.QuantumEmit.openCreated(service, transfer.source(), source)
                + com.servpp.lang.emit.native_.QuantumEmit.openCreated(service, transfer.destination(), destination)
                + "$q.stage($sppBudget, " + decimal(transfer.amount()) + ", "
                + com.servpp.lang.emit.native_.QuantumEmit.position(service, source) + ", " + from[0] + ", " + from[1] + ", "
                + com.servpp.lang.emit.native_.QuantumEmit.position(service, destination) + ", " + to[0] + ", " + to[1] + ");\n}";
    }

    private String checkedTransfer(QuantumTransferStatement transfer) {
        return "{\n" + openCreatedEndpoint(transfer.source()) + openCreatedEndpoint(transfer.destination())
                + "$sppTransfers.stage($sppBudget, " + decimal(transfer.amount()) + ", "
                + checkedEndpoint(transfer.source()) + ", " + checkedEndpoint(transfer.destination()) + ");\n}";
    }

    private String checkedEndpoint(Reference endpoint) {
        int[] dimensions = NumericBinding.dimensions(resolve(endpoint).getDeclaredNumericSpecification());
        return endpointArguments(endpoint) + ", " + dimensions[0] + ", " + dimensions[1];
    }

    private String openCreatedEndpoint(Reference endpoint) {
        var local = service.createdTransferLocal(endpoint);
        if (local == null) return "";
        return "com.servpp.service.transaction.QuantumTransferExecution.openCreated(" + endpointArguments(endpoint)
                + ", \"" + local.getType().getName() + "\", \"" + service.transferGroupId() + "\");\n";
    }

    private QuantumAmountWire.Host amountHost() {
        return new QuantumAmountWire.Host() {
            @Override public boolean isQuantum(Reference reference) {
                return resolve(reference) instanceof SppField field && field.isQuantum();
            }
            @Override public boolean hasNumericAdapter(Reference reference) {
                return resolve(reference) != null && resolve(reference).getNumericAdapter() != null;
            }
            @Override public boolean numeric(IExpression expression) { return NumericJavaRenderer.this.numeric(expression); }
            @Override public String decimalJava(IExpression expression) { return decimal(expression); }
            @Override public String endpoint(Reference reference) { return endpointArguments(reference); }
            @Override public String literal(Literal literal) { return normalizeLiteral(literal.getValue()); }
            @Override public String prefabReference(String name) {
                var domain = service.getDeclaringDomain();
                var prefab = domain == null ? null : domain.findPrefab(name);
                var artifact = prefab == null ? null : prefab.artifact();
                return artifact == null ? null : artifact.reference();
            }
        };
    }

    /** Why the amount of a transfer that reads a balance cannot be lowered to the server-side expression, or null. */
    public String amountUnsupported(IExpression amount) {
        var host = amountHost();
        try {
            return QuantumAmountWire.needsStore(amount, host) ? QuantumAmountWire.unsupported(amount, host) : null;
        } catch (RuntimeException failure) {
            return "SPP_QUANTUM_AMOUNT_UNSUPPORTED: " + failure.getMessage();
        }
    }

    private String endpointArguments(Reference reference) {
        String path = reference.getValue();
        int property = path.lastIndexOf('.');
        return receiver(reference) + ", \"" + path.substring(property + 1) + "\"";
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
    /** Java class of a participant type, as the generated model names it. */
    public String elementJavaType(SppClass type) {
        return (type.getBasePackage() == null ? "" : type.getPackageName() + ".") + type.getName();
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
                && !NumericBinding.isNumeric(local.getType().getName()) && !type.contains(".")) {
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
        if (service.createsTransferPosition(control.local) && com.servpp.lang.emit.native_.QuantumEmit.straight(service))
            return result + " = $q.created(" + expression(control.condition) + ")";
        if (service.createsTransferPosition(control.local)) {
            return result + " = com.servpp.service.transaction.QuantumTransferExecution.created("
                    + expression(control.condition) + ")";
        }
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
        return switch (control.kind) {
            case BLOCK -> "{\n" + statements(control.body) + "}";
            case LOCAL -> declaration(control) + ";\n" + statements(control.body);
            case WHILE -> "while (" + decision(control, control.condition) + ") {\n" + statements(control.body) + "}";
            case FOR -> "{ for (" + header(control.init) + "; "
                    + (control.condition == null ? "true" : decision(control, control.condition)) + "; "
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
            var sourceField = control.condition instanceof Reference reference ? resolve(reference) : null;
            String sourceAdapter = sourceField == null ? null : sourceField.getNumericAdapter();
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
            } else {
                var take = SppRoleMapper.valueMapping(service.getDeclaringDomain(), from, to);
                if (take != null) value = take.javaMapper() + ".project(" + element + ")";
            }
        }
        String source = expression(control.condition);
        if (checked()) {
            String collection = temporary("$sppPool");
            return "var " + collection + " = " + source + ";\n"
                    + "$sppBudget.pool(" + collection + ", com.servpp.service.runtime.ParticipantCollections.length("
                    + collection + "), " + service.getPushdownReadLimit() + ");\n"
                    + "for (var " + element + " : new java.util.ArrayList<>(" + collection + ")) {\n"
                    + localType(control.local) + " " + local + " = " + value + ";\n" + body + "}";
        }
        if (service.isDeclaredQuantumService()) source = COLLECTIONS + ".iterable(" + source + ")";
        return "for (var " + element + " : " + source + ") {\n"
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
            var entry = (CalculationControl) item;
            result.append("case ").append(index++).append(":\n").append(traceCase(entry)).append(statements(entry.body));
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
            result.append(traceCase(entry)).append(statements(entry.body));
        }
        return result.append("}").toString();
    }

    private String traceCase(CalculationControl entry) {
        var position = service.sourceOf(entry);
        if (position == null) return "";
        return SppSourcePosition.wrap(position, "com.servpp.service.trace.ExecutionTrace.choice(\"" + position.id()
                + "\", \"" + SppSourcePosition.escapeJava(entry.sourceText) + "\");");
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

    private static final String COLLECTIONS = "com.servpp.service.runtime.ParticipantCollections";

    private String arraySelection(ArrayExpression array) {
        if (array.textMember != null) return TEXT + "." + array.textMember + "(" + expression(array.source) + ")";
        if (array.dateMember != null) return DATES + "." + array.dateMember + "(" + expression(array.source) + ")";
        var chain = CollectionChain.of(array);
        String rendered = chain.java(expression(chain.base), chain.index != null ? decimal(chain.index)
                : chain.filter == null ? null : condition(chain.filter.condition));
        return chain.filter == null ? rendered : CollectionChain.captureLocals(CollectionChain.RUNTIME, "$sppLocal_", rendered, chain.terminal == null);
    }

    private String arrayChange(IExpression array, IExpression element, String operator, SppField policy) {
        String source = expression(array);
        String member = expression(element);
        if (NumericBinding.isNumeric(array.getReturnType().getName())) {
            var target = new SppLocalVar(array.getReturnType(), "$sppElement");
            member = assignmentValue(decimal(element), null, target);
        }
        if (operator.equals("-"))
            return COLLECTIONS + ".remove(" + source + ", " + member + ", " + removable(array.getReturnType()) + ")";
        String key = policy == null || policy.getArrayOrderKey() == null ? "null"
                : "$sppKey -> " + NameUtil.getNameCall("$sppKey." + policy.getArrayOrderKey());
        return COLLECTIONS + ".insert(" + source + ", " + member + ", " + key + ", "
                + (policy != null && policy.isArrayUnique()) + ")";
    }

    public static String removable(com.servpp.lang.models.SppCompilationUnit type) {
        if (!(type instanceof SppClass participant)) return "$sppRemoved -> true";
        var condition = participant.getSppFieldList().stream().filter(SppField::isQuantum)
                .map(field -> COLLECTIONS + ".zero(" + NameUtil.getNameCall("$sppRemoved." + field.getName()) + ")")
                .collect(java.util.stream.Collectors.joining(" && "));
        return "$sppRemoved -> " + (condition.isEmpty() ? "true" : condition);
    }

    /** The Java string literal "cls;k=v" of an APP collection binding, or null when the field is unbound. */
    private String bindingDescriptor(SppField field) {
        var binding = service.getDeclaringDomain() == null ? null : service.getDeclaringDomain().boundCollection(field);
        if (binding == null) return null;
        var text = new StringBuilder(binding.implementation());
        binding.params().forEach((name, value) -> text.append(';').append(name).append('=').append(value));
        return '"' + text.toString().replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    private String orderKeyLambda(SppField field) {
        return field.getArrayOrderKey() == null ? "null"
                : "$sppKey -> " + NameUtil.getNameCall("$sppKey." + field.getArrayOrderKey());
    }

    private String assignCollection(Reference target, String value) {
        if (entranceCollection(target))
            return "com.servpp.service.runtime.ParticipantFacts.hydrateCollection(" + expression(target) + ", " + value + ")";
        if (target.getValue().contains(".")) {
            if (resolve(target) instanceof SppField field && service.getDeclaringDomain() != null
                    && service.getDeclaringDomain().usesRingArray(field)) {
                String binding = bindingDescriptor(field);
                value = binding == null ? COLLECTIONS + ".ring(" + value + ")"
                        : COLLECTIONS + ".bound(" + value + ", " + orderKeyLambda(field) + ", " + field.isArrayUnique()
                                + ", " + binding + ")";
            }
            return NameUtil.getNameCall(referenceName(target), true) + "(" + value + ")";
        }
        String arrayType = localType(resolve(target));
        String component = arrayType.substring(0, arrayType.length() - 2);
        return referenceName(target) + " = (" + arrayType + ") " + COLLECTIONS + ".array(" + value + ", " + component + ".class)";
    }

    public String expression(IExpression expression) {
        if (expression instanceof ArrayExpression array) return arraySelection(array);
        if (expression instanceof EnumConstruction construction) {
            return construction.render(this::expression);
        }
        if (expression instanceof CalculationReference reference && reference.field instanceof com.servpp.lang.models.SppConstant constant)
            return constant.getJavaValue();
        if (scalarEnumReference(expression)) {
            return withEnumFallback((SppEnum) expression.getReturnType(), expression.getExpr());
        }
        if (expression instanceof ParticipantConstruction construction) {
            String value = "new " + construction.getJavaType() + (construction.isCollection()
                    ? "[] {" + construction.getElements().stream().map(this::expression).collect(java.util.stream.Collectors.joining(", ")) + "}"
                    : "()");
            if (service.usesQuantumParticipantGraph() && !construction.isCollection()) {
                String created = com.servpp.lang.emit.native_.QuantumEmit.graphCreated(service, construction.getJavaType(), value);
                if (created != null) return created;
                return "com.servpp.service.transaction.QuantumTransferExecution.created(" + value + ")";
            }
            return value;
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
            if (function.useQualifiedReference) return expression(function.substitute());
            if (function.getName().equals("append")) {
                return "com.servpp.service.runtime.ParticipantCollections.append(" + expression(function.getArguments().get(0))
                        + ", " + roleValue(function.getArguments().get(1), function.getReturnType(), 0) + ")";
            }
            if (function.getName().equals("sameFacts")) { return factsComparison(function); }
            if (function.getName().equals("copy")) {
                return "com.servpp.service.runtime.ParticipantCopies.copy(" + expression(function.getArguments().get(0)) + ")";
            }
            if (TEXT_VALUES.contains(function.getName())) return textValue(function);
            if (DATE_VALUES.contains(function.getName())) return dateValue(function);
            String adapter = findAdapter(function);
            return adapter == null ? decimal(function) : adapted(function, adapter);
        }
        if (expression instanceof IOperationExpression operation) {
            String operator = operation.getOperation().getOperator();
            IExpression left = operation.getLeft(), right = operation.getRight();
            if (operation instanceof OperationExpression date && date.dateOp != null) return dateOperation(date);
            if (operation instanceof OperationExpression array && array.collectionDimension == 1) {
                if (left == null) return COLLECTIONS + ".reverse(" + expression(right) + ")";
                return arrayChange(left, right, operator, array.collectionPolicy);
            }
            if (operation.getOperation() instanceof IAssignOperation assignment && left instanceof Reference target
                    && resolve(target) != null && resolve(target).getArrayDimension() == 1) {
                String compound = assignment.getAssocOperation();
                if ("+".equals(compound) || "-".equals(compound)) {
                    var policy = resolve(target) instanceof SppField field ? field : null;
                    if (service.getDeclaringDomain() != null && service.getDeclaringDomain().usesRingArray(policy)) {
                        String key = policy.getArrayOrderKey() == null ? "null"
                                : "$sppKey -> " + NameUtil.getNameCall("$sppKey." + policy.getArrayOrderKey());
                        String binding = bindingDescriptor(policy);
                        String call = "+".equals(compound)
                                ? (binding == null ? ".ringInsert(" : ".boundInsert(") + expression(left) + ", " + expression(right) + ", " + key
                                        + ", " + policy.isArrayUnique() + (binding == null ? "" : ", " + binding) + ")"
                                : (binding == null ? ".ringRemove(" : ".boundRemove(") + expression(left) + ", " + expression(right) + ", "
                                        + removable(left.getReturnType())
                                        + (binding == null ? "" : ", " + key + ", " + policy.isArrayUnique() + ", " + binding) + ")";
                        return assignCollection(target, COLLECTIONS + call);
                    }
                    return assignCollection(target, arrayChange(left, right, compound, policy));
                }
                if (right instanceof ArrayExpression array && (array.member == null || array.projection)
                        || right instanceof OperationExpression arrayOp && arrayOp.collectionDimension == 1)
                    return assignCollection(target, expression(right));
            }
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
            if ("~=".equals(operator)) {
                return TEXT + ".equalsAsciiIgnoreCase(" + expression(left) + ", " + expression(right) + ")";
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
                String direct = adapter == null && !checked() ? directDivision(right, target, assignment) : null;
                if (direct != null) value = direct;
                if (containsTextNumber(right) && integralType(target)) {
                    // #text into an integer target: a fractional value is not a number of that type.
                    String exact = TEXT + ".integral(" + decimal(right) + ")";
                    value = adapter == null ? exact : adapterCall(adapter) + ".literal((" + exact + ").toPlainString())";
                }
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
                var take = takeMapping(right, left.getReturnType());
                if (take != null && !modelCollection(right)
                        && reference instanceof CalculationReference target && !target.local && !reference.getValue().contains(".")) {
                    return take.javaMapper() + ".projectInto(" + expression(right) + ", " + expression(left) + ")";
                }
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
                if (!service.isDeclaredQuantumService() && right instanceof Reference && reference.getValue().contains(".") && resolve(reference) != null && resolve(reference).getArrayDimension() == 0
                        && resolve(reference).getType() instanceof SppClass && resolve(reference).getType().getType() != null) {
                    value = take == null ? "com.servpp.service.runtime.ParticipantFacts.assign(" + expression(left) + ", " + value + ")"
                            : take.javaMapper() + ".projectInto(" + expression(right) + ", " + expression(left) + ")";
                }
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
                if (comparison.ordering == OperationExpression.Ordering.DATE)
                    return DATES + ".compare(" + expression(left) + ", " + expression(right) + ") " + operator + " 0";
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
            if ("+".equals(operator) && left != null && (!numeric(left) || !numeric(right))) {
                return TEXT + ".concat(" + textPart(left) + ", " + textPart(right) + ")";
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

    private static final String DATES = "com.servpp.service.runtime.SppDates";
    private static final java.util.Set<String> DATE_VALUES = java.util.Set.of(com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_DAYS,
            com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_MONTHS, com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_YEARS,
            com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_IN, com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_OF,
            com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_VALID);

    /** {@code n days}, {@code d in [a, b]}, {@code Date(...)} and {@code isDate(y, m, d)}. */
    private String dateValue(CalculationFunction function) {
        var args = function.getArguments();
        String name = function.getName();
        if (name.equals(com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_OF) && args.size() == 1) {
            if (args.get(0) instanceof Literal literal) {
                var day = java.time.LocalDate.parse(literal.getValue().substring(1, literal.getValue().length() - 1));
                return "java.time.LocalDate.of(" + day.getYear() + ", " + day.getMonthValue() + ", " + day.getDayOfMonth() + ")";
            }
            return DATES + ".parse(" + expression(args.get(0)) + ")";
        }
        if (name.equals(com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_OF))
            return DATES + ".of(" + decimal(args.get(0)) + ", " + decimal(args.get(1)) + ", " + decimal(args.get(2)) + ")";
        if (name.equals(com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_VALID))
            return DATES + ".isDate(" + decimal(args.get(0)) + ", " + decimal(args.get(1)) + ", " + decimal(args.get(2)) + ")";
        if (name.equals(com.servpp.lang.general.expr.BusinessCalculationCompiler.DATE_IN))
            return DATES + ".between(" + expression(args.get(0)) + ", " + expression(args.get(1)) + ", " + expression(args.get(2)) + ")";
        return DATES + ".quantity(" + decimal(args.get(0)) + ", " + DATES + ".Unit." + name.substring(1).toUpperCase(java.util.Locale.ROOT) + ")";
    }

    /** d + q, d - q, d - d, span / q and d == d, as chosen by the validator. */
    private String dateOperation(OperationExpression date) {
        String left = expression(date.getLeft()), right = expression(date.getRight());
        return switch (date.dateOp) {
            case PLUS -> DATES + ".plus(" + left + ", " + right + ")";
            case MINUS -> DATES + ".minus(" + left + ", " + right + ")";
            case DIFFERENCE -> DATES + ".difference(" + left + ", " + right + ")";
            case DIVIDE -> DATES + ".div(" + left + ", " + right + ")";
            case EQUALITY -> ("!=".equals(date.getOperation().getOperator()) ? "!" : "") + DATES + ".same(" + left + ", " + right + ")";
        };
    }

    private static final String TEXT = "com.servpp.service.runtime.SppText";
    private static final java.util.Set<String> TEXT_VALUES = java.util.Set.of(com.servpp.lang.general.expr.BusinessCalculationCompiler.TEXT_AT,
            com.servpp.lang.general.expr.BusinessCalculationCompiler.TEXT_SLICE, com.servpp.lang.general.expr.BusinessCalculationCompiler.TEXT_IN);

    /** s<i>, s<i:j> and a in b. */
    private String textValue(CalculationFunction function) {
        var args = function.getArguments();
        return switch (function.getName()) {
            case com.servpp.lang.general.expr.BusinessCalculationCompiler.TEXT_AT -> TEXT + ".at(" + expression(args.get(0)) + ", " + decimal(args.get(1)) + ")";
            case com.servpp.lang.general.expr.BusinessCalculationCompiler.TEXT_SLICE -> TEXT + ".slice(" + expression(args.get(0)) + ", " + bound(args.get(1)) + ", " + bound(args.get(2)) + ")";
            default -> {
                IExpression part = args.get(0), whole = args.get(1);
                boolean array = whole instanceof Reference reference && resolve(reference) != null && resolve(reference).getArrayDimension() == 1
                        || !(whole instanceof Reference) && whole.getReturnType() != null && !"String".equals(whole.getReturnType().getName());
                yield array ? TEXT + ".member(" + expression(whole) + ", " + (numeric(part) ? decimal(part) : expression(part)) + ")"
                        : TEXT + ".contains(" + expression(whole) + ", " + expression(part) + ")";
            }
        };
    }

    private String bound(IExpression bound) { return isNull(bound) ? "(java.math.BigDecimal) null" : decimal(bound); }

    /** An operand of String +: numbers by their exact decimal value (BigDecimal.toString), others as written. */
    private String textPart(IExpression operand) { return numeric(operand) ? decimal(operand) : expression(operand); }

    private static boolean integralType(SppLocalVar target) {
        return target.getType() != null && java.util.Set.of("short", "int", "long", "BigInteger").contains(target.getType().getName());
    }

    private static boolean containsTextNumber(IExpression expression) {
        if (expression instanceof CalculationFunction function)
            return function.getName().equals(com.servpp.lang.general.expr.BusinessCalculationCompiler.TEXT_NUMBER) || function.getArguments().stream().anyMatch(NumericJavaRenderer::containsTextNumber);
        if (expression instanceof ConditionalExpression conditional)
            return containsTextNumber(conditional.getWhenTrue()) || containsTextNumber(conditional.getWhenFalse());
        if (expression instanceof IOperationExpression operation)
            return operation.getLeft() != null && containsTextNumber(operation.getLeft()) || operation.getRight() != null && containsTextNumber(operation.getRight());
        return false;
    }

    private String decimal(IExpression expression) {
        if (!numeric(expression)) { throw new IllegalArgumentException("PHY numeric operand must be a number."); }
        if (expression instanceof ArrayExpression array) {
            return NUMBERS + ".decimal(" + arraySelection(array) + ")";
        }
        if (expression instanceof Reference reference) {
            if (startValues != null && startValues.containsKey(reference.getValue())) return "(" + startValues.get(reference.getValue()) + ")";
            String value = reference.getExpr();
            var field = resolve(reference);
            if (field.getNumericAdapter() != null) return adapterDecimal(value, field.getNumericAdapter());
            String decimal = "java.math.BigDecimal".equals(field.getJavaType())
                    ? "(" + value + ")" : NUMBERS + ".decimal(" + value + ")";
            return checked() ? checkedStorage(decimal, field) : decimal;
        }
        if (expression instanceof Literal literal) {
            String value = "\"" + normalizeLiteral(literal.getValue()) + "\"";
            return checked() ? CHECKED + ".literal(" + value + ")" : "new java.math.BigDecimal(" + value + ")";
        }
        if (expression instanceof ConditionalExpression conditional) {
            return "(" + condition(conditional.getCondition()) + " ? " + decimal(conditional.getWhenTrue())
                    + " : " + decimal(conditional.getWhenFalse()) + ")";
        }
        if (expression instanceof CalculationFunction function) { return function(function, null); }
        IOperationExpression operation = (IOperationExpression) expression;
        String operator = operation.getOperation().getOperator();
        if (operation instanceof OperationExpression date && date.dateOp == OperationExpression.DateOp.DIVIDE)
            return "java.math.BigDecimal.valueOf(" + dateOperation(date) + ")";
        if ("(".equals(operator)) { return "(" + decimal(operation.getRight()) + ")"; }
        if (operation.getLeft() == null && ("+".equals(operator) || "-".equals(operator))) {
            String value = decimal(operation.getRight());
            return "-".equals(operator) ? "(" + value + ").negate()" : value;
        }
        return arithmetic(operator, decimal(operation.getLeft()), decimal(operation.getRight()));
    }

    private String arithmetic(String operator, String left, String right) {
        if ("^".equals(operator)) return MATH + ".power(" + checked() + ", " + left + ", " + right + ")";
        if (checked()) return CHECKED + ".binary(\"" + operator + "\", " + left + ", " + right + ")";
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

    private String checkedStorage(String value, SppLocalVar field) {
        int[] declaration = NumericBinding.dimensions(field.getDeclaredNumericSpecification());
        if (declaration == null) return bounded(value);
        return CHECKED + ".checkedStorage(" + value + ", " + declaration[0] + ", " + declaration[1] + ")";
    }

    /** A quotient assigned straight to a declared-rounding target is divided once, at the target scale, never rounded twice. */
    private String directDivision(IExpression source, SppLocalVar target, IAssignOperation assignment) {
        String compound = assignment.getAssocOperation();
        if (compound != null && !compound.isBlank()) return null;
        IExpression input = source;
        while (input instanceof IOperationExpression brackets && "(".equals(brackets.getOperation().getOperator())) input = brackets.getRight();
        if (!(input instanceof IOperationExpression division) || !"/".equals(division.getOperation().getOperator())
                || division.getLeft() == null || !numeric(division.getLeft()) || !numeric(division.getRight())) return null;
        var declaredMode = target.getDeclaredRoundingMode();
        String spec = target.getPhysicalNumericSpecification();
        int[] physical = NumericBinding.dimensions(spec == null ? target.getDeclaredNumericSpecification() : spec);
        Integer scale = declaredMode != null ? target.getDeclaredNumericScale()
                : physical != null ? Integer.valueOf(physical[1])
                : integralRepresentation(target.getJavaType()) ? target.getDeclaredNumericScale() : null;
        if (scale == null) return null;
        String mode = "java.math.RoundingMode." + (declaredMode == null ? "DOWN" : declaredMode.name());
        return NUMBERS + ".divideRounded(" + decimal(division.getLeft()) + ", " + decimal(division.getRight()) + ", " + scale + ", " + mode + ")";
    }

    private String assignmentValue(String value, String adapter, SppLocalVar target) {
        if (checked()) {
            if ("long".equals(target.getJavaType())) return CHECKED + ".longExact(" + value + ")";
            return convert(checkedStorage(value, target), target.getJavaType());
        }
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
        if (expression instanceof ArrayExpression array)
            return array.field != null && NumericBinding.isNumeric(array.field.getType().getName());
        if (expression instanceof CalculationFunction function && function.useQualifiedReference) return numeric(function.substitute());
        if (expression instanceof CalculationFunction function) { return !java.util.Set.of("copy", "append", "sameFacts").contains(function.getName())
                && !TEXT_VALUES.contains(function.getName()) && !DATE_VALUES.contains(function.getName()); }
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
            if (operation instanceof OperationExpression date && date.dateOp != null) return date.dateOp == OperationExpression.DateOp.DIVIDE;
            return java.util.Set.of("+", "-", "*", "/", "%", "^").contains(operator)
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
        if ("^".equals(operator)) return call + ".literal((" + decimal(expression) + ").toPlainString())";
        return call + "." + arithmeticMethod(operator) + "(" + adapted(operation.getLeft(), adapter) + ", " + adapted(operation.getRight(), adapter) + ")";
    }

    private String function(CalculationFunction function, String adapter) {
        var args = function.getArguments();
        String name = function.getName();
        if (function.useQualifiedReference)
            return adapter == null ? decimal(function.substitute()) : adapted(function.substitute(), adapter);
        if (com.servpp.amount.DecimalMath.arity(name) >= 0) {
            String arguments = args.stream().map(argument -> ", " + decimal(argument)).collect(java.util.stream.Collectors.joining());
            String value = MATH + ".numericProperty(" + checked() + ", \"" + name + "\"" + arguments + ")";
            return adapter == null ? value : adapterCall(adapter) + ".literal((" + value + ").toPlainString())";
        }
        var domain = service.getDeclaringDomain();
        var prefab = domain == null ? null : domain.findPrefab(name);
        if (prefab != null && prefab.artifact() != null) {
            String parameters = args.stream().map(this::decimal).collect(java.util.stream.Collectors.joining(", "));
            String method = checked() ? "evaluateChecked" : "evaluate";
            String value = "com.servpp.service.transaction.QuantumPrefabs." + method + "(\"" + name + "\", \""
                    + prefab.artifact().hash() + "\"" + (parameters.isEmpty() ? "" : ", " + parameters) + ")";
            return adapter == null ? bounded(value) : adapterCall(adapter) + ".literal((" + value + ").toPlainString())";
        }
        if (name.equals(com.servpp.lang.general.expr.BusinessCalculationCompiler.TEXT_NUMBER)) {
            String value = TEXT + ".number(" + expression(args.get(0)) + ")";
            return adapter == null ? value : adapterCall(adapter) + ".literal((" + value + ").toPlainString())";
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
        if (checked()) {
            String digits = args.size() == 1 ? "java.math.BigDecimal.ZERO" : decimal(args.get(1));
            String rounding = ", " + digits + ", java.math.RoundingMode." + mode + ")";
            if (args.size() == 2 && input instanceof IOperationExpression division && division.getOperation().getOperator().equals("/")) {
                return CHECKED + ".divideRounded(" + render.apply(division.getLeft()) + ", "
                        + render.apply(division.getRight()) + rounding;
            }
            return CHECKED + ".round(" + value + rounding;
        }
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
        var take = takeMapping(value, target);
        if (take != null && (binding == null || binding.projection() != null || !take.unmappedValueFields().isEmpty())) {
            String source = expression(value);
            if (dimensions == 0) return take.javaMapper() + ".project(" + source + ")";
            return "com.servpp.service.runtime.LocalDomainServices.projectTakeCollection(" + source + ", " + take.javaMapper() + "::project)";
        }
        return binding == null ? expression(value) : binding.projectJava(expression(value), (SppClass) target, dimensions);
    }

    private SppRoleMapper takeMapping(IExpression source, com.servpp.lang.models.SppCompilationUnit target) {
        return SppRoleMapper.valueMapping(service.getDeclaringDomain(), source.getReturnType(), target);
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
