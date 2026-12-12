package com.servpp.lang.models.app.expr;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * Lowers the one {@code return} expression of a prefab declaration to the amount grammar of
 * docs/server-side-amount.md. A prefab is pure by construction: the expression may use its parameters (they become
 * {@code @name}), numeric literals, the operators and the amount built-ins, and nothing else. Any other reference,
 * any call to a prefab (itself included) or to another function is a {@link Problem} with a stable rule id.
 */
public final class PrefabLowering {
    public static final String IMPURE_REFERENCE = "SPP_PREFAB_IMPURE_REFERENCE";
    public static final String TYPE_MISMATCH = "SPP_PREFAB_TYPE_MISMATCH";
    public static final String EXPRESSION_UNSUPPORTED = "SPP_PREFAB_EXPRESSION_UNSUPPORTED";

    /** What is wrong with the body, with the rule id the compiler reports. */
    public static final class Problem extends RuntimeException {
        private final String rule;
        Problem(String rule, String message) { super(message); this.rule = rule; }
        public String rule() { return rule; }
    }

    private static final Set<String> BINARY = Set.of("+", "-", "*", "/", "%", "^", "<", "<=", ">", ">=", "==", "!=", "&&", "||");
    private static final Pattern NUMBER = Pattern.compile("[0-9]*\\.?[0-9]+|[0-9]+\\.");

    private final Set<String> parameters;
    private final Set<String> prefabs;

    private PrefabLowering(Set<String> parameters, Set<String> prefabs) {
        this.parameters = parameters;
        this.prefabs = prefabs;
    }

    public static boolean isBuiltin(String name) { return QuantumAmountWire.FUNCTIONS.contains(name); }

    /** The wire text of {@code expression}; {@code prefabs} are the names of every prefab of the domain. */
    public static String lower(IExpression expression, Set<String> parameters, Set<String> prefabs) {
        return new PrefabLowering(parameters, prefabs).node(expression);
    }

    private String node(IExpression expression) {
        if (expression instanceof Literal literal) return number(literal.getValue());
        if (expression instanceof Reference reference) {
            String name = reference.getValue();
            if (parameters.contains(name)) return "@" + name;
            throw new Problem(IMPURE_REFERENCE, name + " is not a parameter of the prefab; a prefab reads only its "
                    + "parameters (no fields, constants, locals or enum values)");
        }
        if (expression instanceof ConditionalExpression choice)
            return "(" + node(choice.getCondition()) + " ? " + node(choice.getWhenTrue()) + " : " + node(choice.getWhenFalse()) + ")";
        if (expression instanceof CalculationFunction function) {
            if (function.qualifiedReference != null && parameters.contains(function.qualifiedReference.getValue()))
                return node(function.qualifiedReference);
            if (com.servpp.amount.DecimalMath.arity(function.getName()) >= 0)
                return "math_" + function.getName().substring(1) + "("
                        + String.join(", ", function.getArguments().stream().map(this::node).toList()) + ")";
            String name = function.getName();
            if (prefabs.contains(name)) throw new Problem(IMPURE_REFERENCE, "a prefab cannot call the prefab " + name
                    + " (no prefab calls another, and none calls itself)");
            if (!QuantumAmountWire.FUNCTIONS.contains(name)) throw new Problem(IMPURE_REFERENCE, "function " + name
                    + " is not an amount built-in; a prefab calls only abs, min, max, floor, ceil, roundHalfUp, roundHalfEven, roundDown, roundUp");
            return name + "(" + String.join(", ", function.getArguments().stream().map(this::node).toList()) + ")";
        }
        if (expression instanceof IOperationExpression operation) {
            String operator = operation.getOperation().getOperator();
            if ("(".equals(operator)) return "(" + node(operation.getRight()) + ")";
            if (operation.getLeft() == null) {
                if ("-".equals(operator)) return "(-" + node(operation.getRight()) + ")";
                if ("+".equals(operator)) return node(operation.getRight());
                if ("!".equals(operator)) return "(!" + node(operation.getRight()) + ")";
            } else if (BINARY.contains(operator)) {
                return "(" + node(operation.getLeft()) + " " + operator + " " + node(operation.getRight()) + ")";
            }
            throw new Problem(EXPRESSION_UNSUPPORTED, "operator " + operator + " is not part of the amount expression");
        }
        throw new Problem(EXPRESSION_UNSUPPORTED, "this construct is not part of the amount expression");
    }

    private static String number(String text) {
        if (text == null) throw new Problem(TYPE_MISMATCH, "a prefab body is numeric; null is not");
        if (text.startsWith("\"") || text.startsWith("'") || text.equals("true") || text.equals("false") || text.equals("null"))
            throw new Problem(TYPE_MISMATCH, "literal " + text + " is not a number; a prefab body is numeric");
        String digits = text.replace("_", "").replaceAll("[lLfFdD]$", "");
        if (!NUMBER.matcher(digits).matches())
            throw new Problem(EXPRESSION_UNSUPPORTED, "numeric literal " + text + " is not a plain decimal number");
        if (digits.startsWith(".")) digits = "0" + digits;
        if (digits.endsWith(".")) digits = digits + "0";
        return digits;
    }
}
