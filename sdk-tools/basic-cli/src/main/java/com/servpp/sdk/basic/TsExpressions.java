package com.servpp.sdk.basic;

import com.servpp.lang.models.*;
import com.servpp.lang.models.app.BlankPolicy;
import com.servpp.lang.models.app.NumericBinding;
import com.servpp.lang.models.app.expr.*;
import com.servpp.sdk.CompilationException;

import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.servpp.sdk.basic.TsNestEmitter.quote;
import static com.servpp.sdk.basic.TsNestEmitter.unsupported;

final class TsExpressions {
    private static final Map<String, String> ARITHMETIC = Map.of(
            "+", "add", "-", "subtract", "*", "multiply", "/", "divide", "%", "remainder", "^", "power");
    private static final Map<String, String> ROUNDING = Map.of(
            "roundDown", "ROUND_DOWN", "roundUp", "ROUND_UP",
            "roundHalfUp", "ROUND_HALF_UP", "roundHalfEven", "ROUND_HALF_EVEN",
            "floor", "ROUND_FLOOR", "ceil", "ROUND_CEIL", ".round", "ROUND_HALF_EVEN");
    private static final Set<String> DATE_QUANTITIES = Set.of("@days", "@months", "@years");
    private static final Set<String> NUMERIC_FUNCTIONS = Set.of("abs", ".abs", ".ln", ".sqrt", ".root", ".clamp", ".sign",
            "min", "max", "#", "parseUnsignedInteger", "dateYear", "dateMonth", "dateDay", "dateEpochDay");
    private static final Set<String> DATE_MEMBERS = Set.of("year", "month", "day", "dayOfWeek", "dayOfYear",
            "isLeapYear", "daysInMonth", "monthStart", "monthEnd", "yearStart", "yearEnd");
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
        return field.getArrayDimension() == 0 && Set.of("int", "long", "BigDecimal", "decimal").contains(field.getType().getName());
    }

    private boolean numeric(IExpression expression) throws CompilationException {
        return switch (expression) {
            case Reference reference -> numeric(field(reference));
            case Literal literal -> number(literal.getValue());
            case ConditionalExpression choice -> numeric(choice.getWhenTrue()) && numeric(choice.getWhenFalse());
            case CalculationFunction function -> function.useQualifiedReference ? numeric(function.qualifiedReference)
                    : ROUNDING.containsKey(function.getName()) || NUMERIC_FUNCTIONS.contains(function.getName());
            case OperationExpression operation -> {
                String operator = operation.getOperation().getOperator();
                if (operator.equals("/") && quantity(operation.getRight())) yield true;
                yield (operator.equals("(") || ARITHMETIC.containsKey(operator))
                        && numeric(operation.getRight())
                        && (operation.getLeft() == null || numeric(operation.getLeft()));
            }
            default -> expression != null && expression.getReturnType() != null
                    && Set.of("int", "long", "BigDecimal", "decimal").contains(expression.getReturnType().getName());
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
                if (reference instanceof CalculationReference typed && typed.collectionMember != null) {
                    String collection = referencePath(typed, reference.getValue().substring(0, reference.getValue().lastIndexOf('.')));
                    yield switch (typed.collectionMember) {
                        case "length" -> "decimal(" + collection + "?.length ?? 0)";
                        case "first" -> "(" + collection + "?.[0] ?? null)";
                        case "last" -> "(" + collection + "?.at(-1) ?? null)";
                        default -> throw unsupported("collection member " + reference.getValue());
                    };
                }
                var resolved = field(reference);
                if (resolved instanceof SppConstant constant) yield literal(constant.getLiteral());
                if (reference instanceof CalculationReference typed) {
                    if (typed.filterReceiver != null || typed.collectionMember != null)
                        throw unsupported("collection reference " + reference.getValue());
                    if (typed.dateMember != null || typed.textMember != null) {
                        String member = typed.dateMember != null ? typed.dateMember : typed.textMember;
                        String receiver = reference.getValue().substring(0, reference.getValue().lastIndexOf('.'));
                        yield (typed.dateMember != null ? "dateFact." : "textFact.") + member + "("
                                + referencePath(typed, receiver) + ")";
                    }
                }
                String result = referencePath(reference, reference.getValue());
                if (resolved.getArrayDimension() == 0 && resolved.getType() instanceof SppEnum enumeration
                        && enumeration.getMissingItem() != null)
                    yield "(" + result + " ?? model." + enumeration.getName() + "." + enumeration.getMissingItem().getName() + ")";
                yield result;
            }
            case ArrayExpression member when member.member != null && DATE_MEMBERS.contains(member.member)
                    && member.condition == null && date(member.source) ->
                "dateFact." + member.member + "(" + value(member.source) + ")";
            case ArrayExpression member when member.member != null && member.condition == null
                    && Set.of("length", "isDigital").contains(member.member) ->
                "textFact." + member.member + "(" + value(member.source) + ")";
            case ConditionalExpression choice -> "(" + value(choice.getCondition()) + " ? "
                    + value(choice.getWhenTrue()) + " : " + value(choice.getWhenFalse()) + ")";
            case EnumConstruction construction -> "model.read" + construction.getReturnType().getName()
                    + "(" + value(construction.getCode()) + ", true)";
            case ParticipantConstruction constructor -> {
                if (!constructor.isCollection()) yield "model.read" + constructor.getReturnType().getName() + "({})";
                var elements = new ArrayList<String>();
                for (var element : constructor.getElements()) elements.add(value(element));
                yield "[" + String.join(", ", elements) + "]";
            }
            case EnumValue value -> {
                var enumeration = (SppEnum) value.getReturnType();
                yield "model." + enumeration.getName() + "." + enumeration.getWireItem(value.getValue()).getName();
            }
            case BlankLiteral blank -> TsBlank.write(blankPolicy(null), null);
            case Literal literal -> literal(literal.getValue());
            case OperationExpression operation -> operation(operation);
            case CalculationFunction function -> function(function);
            default -> throw unsupported("expression " + expression.getClass().getSimpleName()
                    + " in " + service.getFuncName());
        };
    }

    private String referencePath(Reference reference, String name) throws CompilationException {
        return (reference instanceof CalculationReference typed && typed.local ? "$local_" : "") + path(name);
    }

    private String path(String name) throws CompilationException {
        if (!name.matches("[A-Za-z_$][A-Za-z_$0-9]*(?:\\.[A-Za-z_][A-Za-z_0-9]*)*"))
            throw unsupported("reference " + name);
        int dot = name.indexOf('.');
        String root = dot < 0 ? name : name.substring(0, dot);
        return SpringDomainEmitter.variable(aliases.getOrDefault(root, root))
                + (dot < 0 ? "" : "." + name.substring(dot + 1).replace(".", "!."));
    }

    private String function(CalculationFunction function) throws CompilationException {
        if (function.useQualifiedReference) return value(function.qualifiedReference);
        var args = function.getArguments();
        String name = function.getName();
        if (DATE_QUANTITIES.contains(name))
            return "dateQuantity(" + nullableDecimal(args.getFirst()) + ", " + quote(name.substring(1)) + ")";
        if (ROUNDING.containsKey(name)) {
            String scale = args.size() == 1 ? "0" : "integer(" + decimal(args.get(1)) + ", 32).toNumber()";
            String mode = "DecimalValue." + ROUNDING.get(name);
            IExpression base = args.getFirst();
            while (base instanceof OperationExpression paren && "(".equals(paren.getOperation().getOperator()))
                base = paren.getRight();
            if (base instanceof OperationExpression divide && "/".equals(divide.getOperation().getOperator())
                    && !quantity(divide.getRight()))
                return "divideRounded(" + decimal(divide.getLeft()) + ", " + decimal(divide.getRight()) + ", "
                        + scale + ", " + mode + ")";
            return "round(" + decimal(args.getFirst()) + ", " + scale + ", " + mode + ")";
        }
        return switch (name) {
            case "append" -> "appendFact(" + value(args.getFirst()) + ", " + value(args.getLast()) + ")";
            case "@in" -> "dateBetween(" + value(args.get(0)) + ", " + value(args.get(1)) + ", " + value(args.get(2)) + ")";
            case "abs", ".abs" -> decimal(args.getFirst()) + ".abs()";
            case ".sign" -> "decimal(" + decimal(args.getFirst()) + ".cmp(0))";
            case ".ln" -> "logarithm(" + decimal(args.getFirst()) + ")";
            case ".sqrt" -> "root(" + decimal(args.getFirst()) + ", decimal(2))";
            case ".root" -> "root(" + decimal(args.getFirst()) + ", " + decimal(args.getLast()) + ")";
            case "min", "max" -> "DecimalValue." + name + "(" + decimal(args.getFirst()) + ", " + decimal(args.getLast()) + ")";
            case ".clamp" -> "clamp(" + decimal(args.get(0)) + ", " + decimal(args.get(1)) + ", " + decimal(args.get(2)) + ")";
            case "dateDay", "dateMonth", "dateYear", "dateEpochDay" ->
                    "gregorianFact." + name + "(" + nullableDecimal(args.getFirst()) + ")";
            case "isGregorianDate" -> "isGregorianDate(" + nullableDecimal(args.getFirst()) + ")";
            case "#", "isAsciiDigits", "parseUnsignedInteger" ->
                    "textFact." + (name.equals("#") ? "number" : name) + "(" + value(args.getFirst()) + ")";
            case "<i>" -> "textAt(" + value(args.getFirst()) + ", " + nullableDecimal(args.get(1)) + ")";
            case "<i:j>" -> "textSlice(" + value(args.getFirst()) + ", " + nullableDecimal(args.get(1))
                    + ", " + nullableDecimal(args.get(2)) + ")";
            case " in" -> "includesFact(" + value(args.getLast()) + ", " + value(args.getFirst()) + ")";
            default -> throw unsupported("calculation function " + name + " in " + service.getFuncName());
        };
    }

    private String nullableDecimal(IExpression expression) throws CompilationException {
        return expression instanceof Reference || expression instanceof Literal literal && "null".equals(literal.getValue())
                ? value(expression) : decimal(expression);
    }

    private boolean date(IExpression expression) throws CompilationException {
        if (expression instanceof OperationExpression operation && "(".equals(operation.getOperation().getOperator()))
            return date(operation.getRight());
        return expression != null && (expression instanceof Reference reference
                ? "Date".equals(field(reference).getType().getName())
                : expression.getReturnType() != null && "Date".equals(expression.getReturnType().getName()));
    }

    private static boolean quantity(IExpression expression) {
        return expression instanceof CalculationFunction function && DATE_QUANTITIES.contains(function.getName());
    }

    String scenarioCondition(IExpression condition, Set<String> identities) throws CompilationException {
        var expression = unparenthesized(condition);
        if (expression instanceof Reference reference) {
            var resolved = field(reference);
            if (Set.of("boolean", "Boolean").contains(resolved.getType().getName()))
                return "(" + value(reference) + " === true)";
            if (resolved.getType() instanceof SppClass model && model.getType() != null) {
                identities.add(reference.getValue());
                return TsScenarios.identityFlag(reference.getValue());
            }
            return "(" + value(reference) + " != null)";
        }
        if (expression instanceof OperationExpression operation) {
            String operator = operation.getOperation().getOperator();
            if ("!".equals(operator)) return "!(" + scenarioCondition(operation.getRight(), identities) + ")";
            if (Set.of("&&", "||").contains(operator))
                return "(" + scenarioCondition(operation.getLeft(), identities) + " " + operator + " "
                        + scenarioCondition(operation.getRight(), identities) + ")";
        }
        return value(expression);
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
        if (operator.equals("+") && left == null) return decimal(right);
        if (quantity(right)) {
            if (operator.equals("/")) return "divideDates(" + value(left) + ", " + value(right) + ")";
            return "shiftDate(" + value(left) + ", " + value(right) + ", " + (operator.equals("+") ? "1" : "-1") + ")";
        }
        if (operator.equals("-") && date(left) && date(right))
            return "dateDifference(" + value(left) + ", " + value(right) + ")";
        if (operator.equals("~=")) return "equalsAsciiIgnoreCase(" + value(left) + ", " + value(right) + ")";
        if (operator.equals("+") && (!numeric(left) || !numeric(right)))
            return "concat(" + value(left) + ", " + value(right) + ")";
        if (ARITHMETIC.containsKey(operator)) return arithmetic(operator, decimal(left), decimal(right));
        if (Set.of("&&", "||").contains(operator))
            return "(" + value(left) + " " + operator + " " + value(right) + ")";
        if (Set.of("==", "!=").contains(operator)) return equality(operator, left, right);
        if (Set.of("<", ">", "<=", ">=").contains(operator)
                && (unparenthesized(left) instanceof BlankLiteral || unparenthesized(right) instanceof BlankLiteral)) {
            boolean blankFirst = unparenthesized(left) instanceof BlankLiteral;
            var operand = unparenthesized(blankFirst ? right : left);
            var policy = blankPolicy(operand instanceof Reference reference ? field(reference) : null);
            String other = value(operand);
            if (policy.readsNull()) other = "(" + other + " ?? '')";
            return "(compareText(" + (blankFirst ? "'', " + other : other + ", ''") + textCollation() + ") " + operator + " 0)";
        }
        if (Set.of("<", ">", "<=", ">=").contains(operator) && numeric(left) && numeric(right))
            return "(" + decimal(left) + ".cmp(" + decimal(right) + ") " + operator + " 0)";
        if (Set.of("<", ">", "<=", ">=").contains(operator) && date(left) && date(right))
            return "(compareDates(" + value(left) + ", " + value(right) + ") " + operator + " 0)";
        if (Set.of("<", ">", "<=", ">=").contains(operator)
                && Set.of("String", "char").contains(typeName(left)) && Set.of("String", "char").contains(typeName(right)))
            return "(compareText(" + value(left) + ", " + value(right) + textCollation() + ") " + operator + " 0)";
        throw unsupported("operator " + operator + " in " + service.getFuncName());
    }

    private String textCollation() {
        return service.getStringCollation() == com.servpp.lang.models.app.StringCollation.EBCDIC ? ", true" : "";
    }

    private String typeName(IExpression expression) throws CompilationException {
        if (expression instanceof Reference reference) return field(reference).getType().getName();
        if (expression instanceof Literal literal && literal.getValue().startsWith("\"")) return "String";
        return expression.getReturnType() == null ? "" : expression.getReturnType().getName();
    }

    private String equality(String operator, IExpression left, IExpression right) throws CompilationException {
        String negate = operator.equals("!=") ? "!" : "";
        if (unparenthesized(left) instanceof BlankLiteral || unparenthesized(right) instanceof BlankLiteral) {
            var operand = unparenthesized(unparenthesized(left) instanceof BlankLiteral ? right : left);
            var policy = blankPolicy(operand instanceof Reference reference ? field(reference) : null);
            return negate + "matchesBlank(" + value(operand) + ", " + TsBlank.flags(policy) + ")";
        }
        if (numeric(left) && numeric(right))
            return negate + "decimalEquals(" + value(left) + ", " + value(right) + ")";
        SppEnum enumeration = left.getReturnType() instanceof SppEnum type ? type
                : right.getReturnType() instanceof SppEnum type ? type : null;
        if (enumeration != null && enumeration.preservesUnknownWireValues()
                && !(left instanceof Literal literal && "null".equals(literal.getValue()))
                && !(right instanceof Literal literal && "null".equals(literal.getValue()))) {
            String recognize = "model.member" + enumeration.getName();
            return "(" + recognize + "(" + value(left) + ") " + operator + "= "
                    + recognize + "(" + value(right) + "))";
        }
        return "(" + value(left) + " " + operator + "= " + value(right) + ")";
    }

    String decimal(IExpression expression) throws CompilationException {
        String value = value(expression);
        return expression instanceof Reference reference && !(field(reference) instanceof SppConstant)
                && !(reference instanceof CalculationReference typed && (typed.dateMember != null || typed.textMember != null))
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
        String targetPath = referencePath(target, target.getValue());
        if ("+".equals(operator) && field.isParticipantCollection()) {
            if (!target.getValue().contains(".")) return targetPath + ".push(" + value(right) + ");";
            return targetPath + " = appendFact(" + targetPath + ", " + value(right) + ");";
        }
        String result = unparenthesized(right) instanceof BlankLiteral
                ? TsBlank.write(blankPolicy(field), field) : value(right);
        if (!"null".equals(result) && numeric(field)) {
            result = compound ? arithmetic(operator, decimal(target), decimal(right)) : decimal(right);
            result = convert(field, result);
        }
        if (field.isParticipantCollection() && !(target instanceof CalculationReference ref
                && ref.local && !target.getValue().contains(".")))
            return "hydrateFacts(" + targetPath + ", " + result + ");";
        return targetPath + " = " + result + ";";
    }

    String initialValue(SppLocalVar field, IExpression initializer) throws CompilationException {
        if (initializer == null) {
            if (field.getArrayDimension() != 0) return "[]";
            return switch (field.getType().getName()) {
                case "int", "long" -> "decimal(0)";
                case "boolean" -> "false";
                default -> "null";
            };
        }
        if (unparenthesized(initializer) instanceof BlankLiteral)
            return TsBlank.write(blankPolicy(field), field);
        String value = value(initializer);
        return numeric(field) && !"null".equals(value) ? convert(field, decimal(initializer)) : value;
    }

    static String convert(SppLocalVar field, String result) {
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

    private BlankPolicy blankPolicy(SppLocalVar field) {
        return BlankPolicy.resolve(service.getDeclaringDomain(), field);
    }

    private static IExpression unparenthesized(IExpression expression) {
        while (expression instanceof IOperationExpression operation && "(".equals(operation.getOperation().getOperator()))
            expression = operation.getRight();
        return expression;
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
