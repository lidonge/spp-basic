package com.servpp.sdk.basic;

import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.app.NumericBinding;
import com.servpp.lang.models.app.expr.*;
import com.servpp.sdk.CompilationException;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;

import static com.servpp.sdk.basic.SpringDomainEmitter.identifier;
import static com.servpp.sdk.basic.SpringDomainEmitter.upper;
import static com.servpp.sdk.basic.SpringDomainEmitter.variable;
import static com.servpp.sdk.basic.SpringProjectEmitter.unsupported;

final class SpringExpressions {
    private final SppService service;
    private final Map<String, String> aliases;

    SpringExpressions(SppService service, Map<String, String> aliases) {
        this.service = service;
        this.aliases = aliases;
    }

    String assignment(AssignExpression assignment) throws CompilationException {
        if (!(assignment.getLeft() instanceof Reference target)
                || !(assignment.getOperation() instanceof IAssignOperation operation)
                || (operation.getAssocOperation() != null && !operation.getAssocOperation().isEmpty()))
            throw unsupported("compound or indirect assignment in " + service.getFuncName());
        var field = field(target);
        if (field.isQuantum()) throw unsupported("ordinary assignment to quantum fact " + target.getValue());
        String path = path(target, true);
        var right = assignment.getRight();
        String result = numeric(field.getType().getName()) && !isNull(right) ? decimal(right)
                : right instanceof BlankLiteral ? "\"\"" : value(right);
        if (numeric(field.getType().getName()) && !isNull(right)) {
            String mode = field.getDeclaredRoundingMode() == null ? "DOWN" : field.getDeclaredRoundingMode().name();
            String physical = field.getPhysicalNumericSpecification();
            var dimensions = NumericBinding.dimensions(physical == null ? field.getDeclaredNumericSpecification() : physical);
            Integer scale = field.getDeclaredRoundingMode() == null
                    ? (dimensions == null ? null : Integer.valueOf(dimensions[1])) : field.getDeclaredNumericScale();
            if (scale != null) result += ".setScale(" + scale + ", RoundingMode." + mode + ")";
            if (dimensions != null) result = "SppMath.capacity(" + result + ", " + dimensions[0] + ")";
            result += switch (field.getType().getName()) {
                case "int" -> ".intValueExact()";
                case "long" -> ".longValueExact()";
                default -> "";
            };
        }
        return path + "(" + result + ");";
    }

    String bound(IExpression expression) throws CompilationException {
        return expression == null || isNull(expression) ? "null" : decimal(expression);
    }

    String value(IExpression expression) throws CompilationException {
        return switch (expression) {
            case Literal literal -> literal(literal);
            case EnumValue member -> identifier(member.getReturnType().getName()) + "." + identifier(member.getValue());
            case CalculationReference reference when "monthEnd".equals(reference.dateMember) -> {
                var base = new Reference();
                base.setValue(reference.getValue().substring(0, reference.getValue().lastIndexOf('.')));
                yield "SppDates.required(" + path(base, false) + ").with(java.time.temporal.TemporalAdjusters.lastDayOfMonth())";
            }
            case Reference reference -> path(reference, false);
            case ConditionalExpression choice -> "(" + value(choice.getCondition()) + " ? "
                    + value(choice.getWhenTrue()) + " : " + value(choice.getWhenFalse()) + ")";
            case OperationExpression operation -> operation(operation);
            default -> throw unsupported("expression " + expression.getClass().getSimpleName() + " in " + service.getFuncName());
        };
    }

    private String operation(OperationExpression operation) throws CompilationException {
        String operator = operation.getOperation().getOperator();
        var left = operation.getLeft();
        var right = operation.getRight();
        if (operator.equals("(")) return "(" + value(right) + ")";
        if (Set.of("+", "-").contains(operator) && right instanceof CalculationFunction quantity
                && Set.of("@days", "@months", "@years").contains(quantity.getName())) {
            String unit = upper(quantity.getName().substring(1));
            String method = (operator.equals("+") ? "plus" : "minus") + unit;
            return "SppDates.shift(" + value(left) + ", " + decimal(quantity.getArguments().getFirst())
                    + ", LocalDate::" + method + ")";
        }
        if (operator.equals("!")) return "!(" + value(right) + ")";
        if (Set.of("&&", "||").contains(operator))
            return "(" + value(left) + " " + operator + " " + value(right) + ")";
        if (Set.of("==", "!=", "<", ">", "<=", ">=").contains(operator)) {
            boolean equality = operator.equals("==") || operator.equals("!=");
            if (left instanceof BlankLiteral || right instanceof BlankLiteral)
                return (operator.equals("!=") ? "!" : "") + "Objects.toString("
                        + value(left instanceof BlankLiteral ? right : left) + ", \"\").isEmpty()";
            if (numeric(left) && numeric(right))
                return "(" + decimal(left) + ".compareTo(" + decimal(right) + ") " + operator + " 0)";
            if (equality)
                return (operator.equals("!=") ? "!" : "") + "Objects.equals(" + value(left) + ", " + value(right) + ")";
        }
        throw unsupported("operator " + operator + " in " + service.getFuncName());
    }

    String decimal(IExpression expression) throws CompilationException {
        switch (expression) {
            case Literal literal:
                try {
                    return "new BigDecimal(" + EnumValue.javaLiteral(new BigDecimal(literal.getValue()).toString()) + ")";
                } catch (NumberFormatException invalid) {
                    throw unsupported("decimal literal " + literal.getValue());
                }
            case Reference reference:
                String value = path(reference, false);
                String type = field(reference).getType().getName();
                return switch (type) {
                    case "decimal", "BigDecimal" -> value;
                    case "int", "long" -> "BigDecimal.valueOf(" + value + ")";
                    default -> throw unsupported("decimal operand " + reference.getValue());
                };
            case ConditionalExpression choice:
                return "(" + value(choice.getCondition()) + " ? " + decimal(choice.getWhenTrue())
                        + " : " + decimal(choice.getWhenFalse()) + ")";
            case CalculationFunction function:
                if (function.useQualifiedReference) return decimal(function.qualifiedReference);
                var args = function.getArguments();
                return switch (function.getName()) {
                    case ".abs", "abs" -> decimal(args.getFirst()) + ".abs()";
                    case ".ln" -> "SppMath.log(" + decimal(args.getFirst()) + ")";
                    case ".round" -> decimal(args.getFirst()) + ".setScale(" + decimal(args.get(1))
                            + ".intValueExact(), RoundingMode.HALF_EVEN)";
                    default -> throw unsupported("decimal function " + function.getName());
                };
            case OperationExpression operation:
                String operator = operation.getOperation().getOperator();
                String right = decimal(operation.getRight());
                if ("(".equals(operator)) return "(" + right + ")";
                if (operation.getLeft() == null && Set.of("+", "-").contains(operator))
                    return "-".equals(operator) ? right + ".negate()" : right;
                String left = decimal(operation.getLeft());
                return switch (operator) {
                    case "+" -> left + ".add(" + right + ")";
                    case "-" -> left + ".subtract(" + right + ")";
                    case "*" -> left + ".multiply(" + right + ")";
                    case "%" -> left + ".remainder(" + right + ")";
                    case "/" -> "SppMath.divide(" + left + ", " + right + ")";
                    case "^" -> {
                        var exponent = operation.getRight();
                        String exponentType = exponent.getReturnType() == null ? "" : exponent.getReturnType().getName();
                        if (!(exponent instanceof Literal literal && literal.getValue().matches("-?[0-9]+"))
                                && !Set.of("int", "long", "short", "BigInteger").contains(exponentType))
                            throw unsupported("power with a potentially fractional exponent in " + service.getFuncName());
                        yield "SppMath.power(" + left + ", " + right + ")";
                    }
                    default -> throw unsupported("decimal operator " + operator);
                };
            default:
                throw unsupported("decimal expression " + expression.getClass().getSimpleName());
        }
    }

    private String path(Reference reference, boolean setter) throws CompilationException {
        var resolved = field(reference);
        if (reference instanceof CalculationReference ref && ref.field instanceof com.servpp.lang.models.SppConstant constant) {
            if (setter) throw unsupported("constant assignment " + reference.getValue());
            var literal = new Literal();
            literal.setValue(constant.getLiteral());
            return numeric(resolved.getType().getName()) && Set.of("decimal", "BigDecimal").contains(resolved.getType().getName())
                    ? decimal(literal) : literal(literal);
        }
        String[] parts = reference.getValue().split("\\.");
        if (parts.length == 0 || (setter && parts.length < 2))
            throw unsupported("participant reassignment " + reference.getValue());
        String result = variable(aliases.getOrDefault(parts[0], parts[0]));
        for (int index = 1; index < parts.length; index++) {
            String name = upper(identifier(parts[index]));
            result += setter && index == parts.length - 1 ? ".set" + name : ".get" + name + "()";
        }
        return result;
    }

    private SppLocalVar field(Reference reference) throws CompilationException {
        if (reference instanceof CalculationReference ref) {
            if (ref.local || ref.textMember != null || ref.dateMember != null || ref.collectionMember != null)
                throw unsupported("local or derived reference " + reference.getValue());
            if (ref.field != null) return ref.field;
        }
        var field = service.getServiceBody().getQualifieField(reference.getValue());
        if (field == null) throw unsupported("unresolved reference " + reference.getValue() + " in " + service.getFuncName());
        return field;
    }

    private boolean numeric(IExpression expression) throws CompilationException {
        if (expression instanceof Reference reference) return numeric(field(reference).getType().getName());
        return expression != null && expression.getReturnType() != null && numeric(expression.getReturnType().getName());
    }

    private static boolean numeric(String type) {
        return Set.of("decimal", "BigDecimal", "int", "long", "BigInteger", "short", "double", "float").contains(type);
    }

    private static boolean isNull(IExpression expression) {
        return expression instanceof Literal literal && literal.getValue().equals("null");
    }

    private static String literal(Literal literal) throws CompilationException {
        String value = literal.getValue();
        if (Set.of("null", "true", "false").contains(value) || value.matches("-?[0-9]+")) return value;
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            try {
                return EnumValue.javaLiteral(new com.fasterxml.jackson.databind.ObjectMapper().readValue(value, String.class));
            } catch (java.io.IOException invalid) {
                throw unsupported("non-JSON string literal");
            }
        }
        throw unsupported("literal " + value);
    }
}
