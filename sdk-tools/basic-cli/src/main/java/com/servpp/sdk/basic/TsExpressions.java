package com.servpp.sdk.basic;

import com.servpp.lang.models.*;
import com.servpp.lang.models.app.NumericBinding;
import com.servpp.lang.models.app.expr.*;
import com.servpp.sdk.CompilationException;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.servpp.sdk.basic.TsNestEmitter.quote;
import static com.servpp.sdk.basic.TsNestEmitter.unsupported;

final class TsExpressions {
    private static final Map<String, String> ARITHMETIC = Map.of(
            "+", "add", "-", "subtract", "*", "multiply", "/", "divide");
    private static final Map<String, String> ROUNDING = Map.of(
            "roundDown", "ROUND_DOWN", "roundUp", "ROUND_UP",
            "roundHalfUp", "ROUND_HALF_UP", "roundHalfEven", "ROUND_HALF_EVEN");
    private final SppService service;
    private final Map<String, String> aliases;

    TsExpressions(SppService service) {
        this(service, Map.of());
    }

    TsExpressions(SppService service, Map<String, String> aliases) {
        this.service = service;
        this.aliases = aliases;
    }

    static boolean numeric(SppLocalVar field) {
        return Set.of("int", "long", "BigDecimal").contains(field.getType().getName());
    }

    private boolean numeric(IExpression expression) throws CompilationException {
        return switch (expression) {
            case Reference reference -> numeric(field(reference));
            case Literal literal -> number(literal.getValue());
            case CalculationFunction function -> ROUNDING.containsKey(function.getName());
            case OperationExpression operation -> {
                String operator = operation.getOperation().getOperator();
                yield (operator.equals("(") || ARITHMETIC.containsKey(operator))
                        && numeric(operation.getRight())
                        && (operation.getLeft() == null || numeric(operation.getLeft()));
            }
            default -> false;
        };
    }

    private SppLocalVar field(Reference reference) throws CompilationException {
        if (reference instanceof CalculationReference typed && typed.field != null) return typed.field;
        var field = service.getServiceBody().getQualifieField(reference.getValue());
        if (field == null) throw unsupported("unresolved reference " + reference.getValue());
        return field;
    }

    String value(IExpression expression) throws CompilationException {
        return switch (expression) {
            case Reference reference -> {
                var field = field(reference);
                if (field instanceof SppConstant constant) yield literal(constant.getLiteral());
                if (!reference.getValue().matches("[A-Za-z_][A-Za-z_0-9]*(?:\\.[A-Za-z_][A-Za-z_0-9]*)?")
                        || reference instanceof CalculationReference typed
                        && (typed.local || typed.dateMember != null || typed.textMember != null
                                || typed.filterReceiver != null || typed.collectionMember != null))
                    throw unsupported("reference " + reference.getValue());
                String name = reference.getValue();
                int dot = name.indexOf('.');
                if (dot < 0) throw unsupported("whole-participant expression " + name);
                String root = name.substring(0, dot);
                yield SpringDomainEmitter.variable(aliases.getOrDefault(root, root)) + name.substring(dot);
            }
            case EnumValue value -> {
                var enumeration = (SppEnum) value.getReturnType();
                yield "model." + enumeration.getName() + "." + enumeration.getWireItem(value.getValue()).getName();
            }
            case Literal literal -> literal(literal.getValue());
            case OperationExpression operation -> operation(operation);
            case CalculationFunction function when ROUNDING.containsKey(function.getName()) -> {
                var args = function.getArguments();
                yield decimal(args.getFirst()) + ".toDecimalPlaces("
                        + decimal(args.getLast()) + ".toNumber(), DecimalValue." + ROUNDING.get(function.getName()) + ")";
            }
            default -> throw unsupported("expression " + expression.getClass().getSimpleName()
                    + " in " + service.getFuncName());
        };
    }

    String rejectedWhen(IExpression condition) throws CompilationException {
        if (condition instanceof OperationExpression operation) {
            String complement = switch (operation.getOperation().getOperator()) {
                case "==" -> "!=";
                case "!=" -> "==";
                default -> null;
            };
            if (complement != null) return equality(complement, operation.getLeft(), operation.getRight());
        }
        return "!(" + value(condition) + ")";
    }

    private String operation(OperationExpression operation) throws CompilationException {
        String operator = operation.getOperation().getOperator();
        var left = operation.getLeft();
        var right = operation.getRight();
        if (operator.equals("(")) return "(" + value(right) + ")";
        if (operator.equals("!")) return "!(" + value(right) + ")";
        if (operator.equals("-") && left == null) return decimal(right) + ".negated()";
        if (ARITHMETIC.containsKey(operator)) return arithmetic(operator, decimal(left), decimal(right));
        if (Set.of("&&", "||").contains(operator))
            return "(" + value(left) + " " + operator + " " + value(right) + ")";
        if (Set.of("==", "!=").contains(operator)) return equality(operator, left, right);
        if (Set.of("<", ">", "<=", ">=").contains(operator) && numeric(left) && numeric(right))
            return "(" + decimal(left) + ".cmp(" + decimal(right) + ") " + operator + " 0)";
        throw unsupported("operator " + operator + " in " + service.getFuncName());
    }

    private String equality(String operator, IExpression left, IExpression right) throws CompilationException {
        String negate = operator.equals("!=") ? "!" : "";
        if (left instanceof BlankLiteral || right instanceof BlankLiteral)
            return "((" + value(left instanceof BlankLiteral ? right : left) + " ?? \"\") " + operator + "= \"\")";
        if (numeric(left) && numeric(right))
            return negate + "decimalEquals(" + value(left) + ", " + value(right) + ")";
        return "(" + value(left) + " " + operator + "= " + value(right) + ")";
    }

    String decimal(IExpression expression) throws CompilationException {
        String value = value(expression);
        return expression instanceof Reference reference && !(field(reference) instanceof SppConstant)
                ? "decimal(" + value + ")" : value;
    }

    private static String arithmetic(String operator, String left, String right) throws CompilationException {
        String method = ARITHMETIC.get(operator);
        if (method == null) throw unsupported("arithmetic operator " + operator);
        return method + "(" + left + ", " + right + ")";
    }

    String assignment(AssignExpression assignment) throws CompilationException {
        if (!(assignment.getLeft() instanceof Reference target)
                || !(assignment.getOperation() instanceof IAssignOperation operation) || field(target).isQuantum())
            throw unsupported("assignment in " + service.getFuncName());
        var field = field(target);
        String operator = operation.getAssocOperation();
        boolean compound = operator != null && !operator.isEmpty();
        var right = assignment.getRight();
        String result = value(right);
        if (!"null".equals(result) && numeric(field)) {
            result = compound ? arithmetic(operator, decimal(target), decimal(right)) : decimal(right);
            result = convert(field, result);
        }
        return value(target) + " = " + result + ";";
    }

    private static String convert(SppLocalVar field, String result) {
        return switch (field.getType().getName()) {
            case "int" -> "integer(" + result + ", 32)";
            case "long" -> "integer(" + result + ", 64)";
            default -> {
                var dimensions = NumericBinding.dimensions(Objects.toString(
                        field.getPhysicalNumericSpecification(), field.getDeclaredNumericSpecification()));
                if (dimensions == null) yield result;
                var rounding = field.getDeclaredRoundingMode();
                int scale = rounding == null ? dimensions[1] : field.getDeclaredNumericScale();
                String mode = switch (rounding) {
                    case null -> "DecimalValue.ROUND_DOWN";
                    case CEILING -> "DecimalValue.ROUND_CEIL";
                    case UNNECESSARY -> "7";
                    default -> "DecimalValue.ROUND_" + rounding.name();
                };
                yield "assignDecimal(" + result + ", " + dimensions[0] + ", " + scale + ", " + mode + ")";
            }
        };
    }

    private static boolean number(String text) {
        return text != null && text.matches("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?");
    }

    private static String literal(String text) throws CompilationException {
        if (number(text)) return "decimal(" + quote(text) + ")";
        if (text != null && (Set.of("null", "true", "false").contains(text) || text.startsWith("\""))) return text;
        if ("BLANK".equals(text)) return "\"\"";
        throw unsupported("literal " + text);
    }
}
