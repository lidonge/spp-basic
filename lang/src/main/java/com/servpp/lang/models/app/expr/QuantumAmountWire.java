package com.servpp.lang.models.app.expr;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Lowers the amount of a quantum transfer that reads a quantum field to the wire expression of docs/server-side-amount.md:
 * a quantum field becomes an operand {@code $qN}, a maximal sub-expression without a quantum field becomes a decimal
 * parameter {@code @pN} that the scenario evaluates, and the operators, comparisons, conditional and the small set of
 * business functions stay in the expression. Anything else is {@code SPP_QUANTUM_AMOUNT_UNSUPPORTED}: there is no
 * client-side fallback for an amount that depends on a balance.
 */
final class QuantumAmountWire {
    /** What the renderer knows about the AST that the wire form needs. */
    public interface Host {
        boolean isQuantum(Reference reference);
        boolean hasNumericAdapter(Reference reference);
        boolean numeric(IExpression expression);
        /** A Java {@code BigDecimal} expression for a sub-expression without a quantum field. */
        String decimalJava(IExpression expression);
        /** {@code participant, "field"} as the generated code passes an endpoint. */
        String endpoint(Reference reference);
        String literal(Literal literal);
        /** {@code name#hash} of the declared, verified prefab with that name, or null when there is none. */
        default String prefabReference(String name) { return null; }
    }

    /** {@code operands} is {@code name, participant, "field"} triples and {@code params} {@code name, value} pairs, as Java source. */
    record Lowered(String expression, List<String> operands, List<String> params) { }

    static final class Unsupported extends IllegalArgumentException {
        Unsupported(String detail) { super("SPP_QUANTUM_AMOUNT_UNSUPPORTED: " + detail); }
    }

    static final Set<String> FUNCTIONS = Set.of("abs", "min", "max", "floor", "ceil",
            "roundHalfUp", "roundHalfEven", "roundDown", "roundUp");
    private static final Set<String> BINARY = Set.of("+", "-", "*", "/", "%", "^", "<", "<=", ">", ">=", "==", "!=", "&&", "||");

    private final Host host;
    private final Map<String, String> operandNames = new LinkedHashMap<>();
    private final List<String> operands = new ArrayList<>();
    private final List<String> params = new ArrayList<>();

    private QuantumAmountWire(Host host) { this.host = host; }

    /** True when the amount calls a prefab: such an amount is always evaluated by the store, never in the body. */
    public static boolean callsPrefab(IExpression expression, Host host) {
        if (expression == null) return false;
        if (expression instanceof CalculationFunction function)
            return host.prefabReference(function.getName()) != null
                    || function.getArguments().stream().anyMatch(argument -> callsPrefab(argument, host));
        if (expression instanceof ConditionalExpression choice)
            return callsPrefab(choice.getCondition(), host) || callsPrefab(choice.getWhenTrue(), host)
                    || callsPrefab(choice.getWhenFalse(), host);
        if (expression instanceof IOperationExpression operation)
            return callsPrefab(operation.getLeft(), host) || callsPrefab(operation.getRight(), host);
        return false;
    }

    /** True when the amount must be lowered to the wire expression: it reads a quantum field or calls a prefab. */
    static boolean needsStore(IExpression expression, Host host) {
        return readsQuantum(expression, host) || callsPrefab(expression, host);
    }

    static boolean readsQuantum(IExpression expression, Host host) {
        if (expression == null) return false;
        if (expression instanceof Reference reference) return host.isQuantum(reference);
        if (expression instanceof CalculationFunction function)
            return function.getArguments().stream().anyMatch(argument -> readsQuantum(argument, host));
        if (expression instanceof ConditionalExpression choice)
            return readsQuantum(choice.getCondition(), host) || readsQuantum(choice.getWhenTrue(), host)
                    || readsQuantum(choice.getWhenFalse(), host);
        if (expression instanceof IOperationExpression operation)
            return readsQuantum(operation.getLeft(), host) || readsQuantum(operation.getRight(), host);
        return false;
    }

    /** The reason this amount cannot be lowered, or null when it can. */
    static String unsupported(IExpression expression, Host host) {
        try {
            lower(expression, host);
            return null;
        } catch (Unsupported failure) {
            return failure.getMessage();
        }
    }

    static Lowered lower(IExpression expression, Host host) {
        QuantumAmountWire wire = new QuantumAmountWire(host);
        String text = wire.node(expression);
        try {
            // the compiler and the stores share the grammar: a text the evaluator cannot parse never reaches a store
            com.servpp.amount.AmountExpr.parse(text);
        } catch (com.servpp.amount.AmountException invalid) {
            throw new Unsupported(invalid.detail());
        }
        return new Lowered(text, List.copyOf(wire.operands), List.copyOf(wire.params));
    }

    private String node(IExpression expression) {
        if (!needsStore(expression, host)) {
            if (expression instanceof Literal literal && host.numeric(literal)) return host.literal(literal);
            if (host.numeric(expression)) {
                String name = "p" + params.size() / 2;
                params.add("\"" + name + "\"");
                params.add(host.decimalJava(expression));
                return "@" + name;
            }
            if (!(expression instanceof IOperationExpression operation) || operation.getLeft() == null && operation.getRight() == null
                    || !BINARY.contains(operation.getOperation().getOperator()) && !"(".equals(operation.getOperation().getOperator())
                    && !"!".equals(operation.getOperation().getOperator()))
                throw new Unsupported("an operand of the amount is not a number");
        }
        if (expression instanceof Reference reference) return operand(reference);
        if (expression instanceof ConditionalExpression choice)
            return "(" + node(choice.getCondition()) + " ? " + node(choice.getWhenTrue()) + " : " + node(choice.getWhenFalse()) + ")";
        if (expression instanceof CalculationFunction function) {
            if (function.useQualifiedReference) return node(function.substitute());
            if (com.servpp.amount.DecimalMath.arity(function.getName()) >= 0)
                return "math_" + function.getName().substring(1) + "("
                        + String.join(", ", function.getArguments().stream().map(this::node).toList()) + ")";
            String prefab = host.prefabReference(function.getName());
            if (prefab != null)
                return prefab + "(" + String.join(", ", function.getArguments().stream().map(this::node).toList()) + ")";
            if (!FUNCTIONS.contains(function.getName()))
                throw new Unsupported("function " + function.getName() + " is not part of the amount expression");
            return function.getName() + "(" + String.join(", ", function.getArguments().stream().map(this::node).toList()) + ")";
        }
        if (expression instanceof IOperationExpression operation) {
            String operator = operation.getOperation().getOperator();
            if ("(".equals(operator)) return "(" + node(operation.getRight()) + ")";
            if (operation.getLeft() == null) {
                if ("-".equals(operator)) return "(-" + node(operation.getRight()) + ")";
                if ("+".equals(operator)) return node(operation.getRight());
                if ("!".equals(operator)) return "(!" + node(operation.getRight()) + ")";
            } else if (BINARY.contains(operator)) {
                if (operation instanceof OperationExpression comparison && comparison.ordering != null)
                    throw new Unsupported("text or enum comparison in the amount");
                return "(" + node(operation.getLeft()) + " " + operator + " " + node(operation.getRight()) + ")";
            }
            throw new Unsupported("operator " + operator + " is not part of the amount expression");
        }
        throw new Unsupported("this construct is not part of the amount expression");
    }

    private String operand(Reference reference) {
        if (host.hasNumericAdapter(reference))
            throw new Unsupported("quantum field " + reference.getValue() + " has a numeric adapter");
        String name = operandNames.get(reference.getValue());
        if (name == null) {
            name = "q" + operandNames.size();
            operandNames.put(reference.getValue(), name);
            operands.add("\"" + name + "\", " + host.endpoint(reference));
        }
        return "$" + name;
    }
}
