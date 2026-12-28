package com.servpp.sdk.basic;

import com.servpp.lang.models.SppField;
import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppEnum;
import com.servpp.lang.models.SppParameter;
import com.servpp.lang.models.SppPrefab;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.SppRoleMapper;
import com.servpp.lang.models.app.BlankPolicy;
import com.servpp.lang.models.app.NumericBinding;
import com.servpp.lang.models.app.StringCollation;
import com.servpp.lang.models.app.expr.*;
import com.servpp.sdk.CompilationException;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.servpp.sdk.basic.SpringDomainEmitter.identifier;
import static com.servpp.sdk.basic.SpringDomainEmitter.plainName;
import static com.servpp.sdk.basic.SpringDomainEmitter.upper;
import static com.servpp.sdk.basic.SpringDomainEmitter.variable;
import static com.servpp.sdk.basic.SpringProjectEmitter.unsupported;

final class SpringExpressions {
    private static final Set<String> DATE_MEMBERS = Set.of("year", "month", "day", "dayOfWeek", "dayOfYear", "isLeapYear",
            "daysInMonth", "monthStart", "monthEnd", "yearStart", "yearEnd");
    private static final Set<String> TEXT_MEMBERS = Set.of("length", "isDigital", "isAsciiDigits", "lower", "upper");
    private final SppService service;
    private final Map<String, String> aliases;
    private final Set<String> prefabParameters;
    private final boolean collectionSettlement;
    private final String boundMember;

    SpringExpressions(SppService service, Map<String, String> aliases) {
        this(service, aliases, null, false);
    }

    private SpringExpressions(SppService service, Map<String, String> aliases, Set<String> prefabParameters, boolean collectionSettlement) {
        this(service, aliases, prefabParameters, collectionSettlement, null);
    }

    private SpringExpressions(SppService service, Map<String, String> aliases, Set<String> prefabParameters,
                              boolean collectionSettlement, String boundMember) {
        this.service = service;
        this.aliases = aliases;
        this.prefabParameters = prefabParameters;
        this.collectionSettlement = collectionSettlement;
        this.boundMember = boundMember;
    }

    static SpringExpressions collectionSettlement(SppService service) {
        return collectionSettlement(service, Map.of());
    }

    static SpringExpressions collectionSettlement(SppService service, Map<String, String> aliases) {
        return new SpringExpressions(service, aliases, null, true);
    }

    static String prefabBody(SppService context, SppPrefab prefab) throws CompilationException {
        return new SpringExpressions(context, Map.of(), Set.copyOf(prefab.artifact().parameters()), false)
                .decimal(prefab.getReturnExpression());
    }

    /**
     * The owner-scoped array {@code body} appends {@code local} to (its path expression), or null: a member a settlement
     * registers before the body places it is identified by that array until it is in one.
     */
    String placement(java.util.List<? extends IJavaStatement> body, String local) throws CompilationException {
        for (var statement : body) {
            String found = null;
            if (statement instanceof AssignExpression assignment && assignment.getLeft() instanceof Reference target
                    && assignment.getOperation() instanceof IAssignOperation operation && "+".equals(operation.getAssocOperation())
                    && assignment.getRight() instanceof Reference item && local.equals(item.getValue())
                    && target.getValue().contains(".") && field(target) instanceof SppField array && array.memberStorage() != null && array.memberStorage().ownerScoped())
                found = path(target, false);
            else if (statement instanceof com.servpp.lang.models.app.expr.CalculationRule rule) {
                found = placement(rule.getWhenTrue(), local);
                if (found == null && rule.getWhenFalse() != null) found = placement(rule.getWhenFalse(), local);
            } else if (statement instanceof CalculationControl block && block.kind == CalculationControl.Kind.BLOCK)
                found = placement(block.body, local);
            if (found != null) return found;
        }
        return null;
    }

    String assignment(AssignExpression assignment) throws CompilationException {
        if (!(assignment.getLeft() instanceof Reference target)
                || !(assignment.getOperation() instanceof IAssignOperation operation))
            throw unsupported("indirect assignment in " + service.getFuncName());
        var field = field(target);
        if (field.isQuantum())
            throw unsupported("ordinary assignment to quantum fact " + target.getValue());
        String operator = operation.getAssocOperation();
        if (field instanceof SppField array && array.memberStorage() != null && ("+".equals(operator) || "-".equals(operator))) {
            var layout = array.memberStorage();
            String item = value(assignment.getRight());
            String prefix = service.memberNumbers.get(layout.element().getName() + "." + layout.key());
            String number = prefix == null || "-".equals(operator) ? "" : item + ".set" + upper(layout.key())
                    + "(SppMembers.number(" + path(target, false) + ", " + item + ".get" + upper(layout.key()) + "(), " + "\"" + prefix + "\"" + ")); ";
            String empty = layout.element().getSppFieldList().stream().filter(SppField::isQuantum)
                    .map(f -> "($m.get" + upper(f.getName()) + "() == null || new BigDecimal($m.get" + upper(f.getName())
                            + "().toString()).signum() == 0)").collect(Collectors.joining(" && "));
            return number + "SppMembers.change(" + path(target, false) + ", " + item + ", " + "+".equals(operator)
                    + ", $m -> " + (empty.isEmpty() ? "true" : empty) + ");";
        }
        if ("+".equals(operator) && field.isParticipantCollection()) {
            String existing = path(target, false);
            String item = value(assignment.getRight());
            if (!target.getValue().contains(".")) return existing + ".add(" + item + ");";
            return path(target, true) + "(SppCollections.append(" + existing + ", " + item + "));";
        }
        if ("+".equals(operator) && field.getArrayDimension() == 1 && !field.isParticipantCollection()) {
            String existing = path(target, false);
            var right = assignment.getRight();
            String item = numeric(right) && numeric(field.getType().getName())
                    ? convertNumber(field, decimal(right)) : value(right);
            String type = SpringDomainEmitter.javaType(field);
            type = type.substring(0, type.length() - 2) + ".class";
            if (target instanceof CalculationReference ref && ref.local && !target.getValue().contains("."))
                return existing + " = SppCollections.insert(" + existing + ", " + item + ", " + type + ");";
            return path(target, true) + "(SppCollections.insert(" + existing + ", " + item + ", " + type + "));";
        }
        if ((operator == null || operator.isEmpty()) && target instanceof CalculationReference reference
                && !reference.local && !reference.getValue().contains(".") && field.getArrayDimension() == 0) {
            var projection = SppRoleMapper.valueMapping(service.getDeclaringDomain(),
                    assignment.getRight().getReturnType(), field.getType());
            if (projection != null)
                return projection(projection, value(assignment.getRight()), path(target, false)) + ";";
        }
        String result;
        if (operator == null || operator.isEmpty()) {
            result = assignedValue(field, assignment.getRight());
        } else {
            if (!numeric(target) || !numeric(assignment.getRight()))
                throw unsupported("non-numeric compound assignment in " + service.getFuncName());
            result = convertNumber(field, decimalOperation(operator, decimal(target), decimal(assignment.getRight())));
        }
        if (target instanceof CalculationReference ref && ref.local && !target.getValue().contains("."))
            return path(target, false) + " = " + result + ";";
        if (field.isParticipantCollection()) {
            String existing = path(target, false);
            if (!target.getValue().contains(".")) return "SppCollections.hydrate(" + existing + ", SppCollections.iterable(" + result + "));";
            return path(target, true) + "(SppCollections.assign(" + existing + ", " + result + "));";
        }
        // A whole participant assigned to a participant fact (p.f = v) is a reference: the fact points at the result and
        // the object it referred to before is left as it was. A bare parameter keeps its own object and takes the facts.
        if (!target.getValue().contains(".") && field.getArrayDimension() == 0 && field.getType() instanceof SppClass model && model.getType() != null)
            return path(target, true) + "(SppParticipants.assign(" + path(target, false) + ", " + result + ", $work.identities()));";
        return path(target, true) + "(" + result + ");";
    }

    private String projection(SppRoleMapper take, String source, String target) throws CompilationException {
        var body = new StringBuilder();
        // valueFields already excludes unmapped facts, computed facts and quantum targets.
        // Preserve Spring conversion for any fields whose physical Java layouts differ.
        var conversions = new LinkedHashMap<String, String>();
        for (var entry : take.valueFields().entrySet()) {
            var to = entry.getKey();
            var from = entry.getValue();
            if (SpringDomainEmitter.javaType(to).equals(SpringDomainEmitter.javaType(from))) {
                String value = "$sppTakeSource.get" + upper(from.getName()) + "()";
                // As native SppRoleMapper.getValueMappings (ParticipantCopies.copyFacts): an array, a list or a
                // model fact is copied by value, so the taken copy and its source never share it.
                if (to.getArrayDimension() != 0 || to.getType() instanceof SppClass model && model.getType() != null)
                    value = "SppParticipants.hydrateCopy(null, " + value + ")";
                body.append("$sppTakeTarget.set").append(upper(to.getName())).append("(").append(value).append("); ");
            } else conversions.put(to.getName(), from.getName());
        }
        String call = "SppParticipants.projectValue(" + source + ", " + target;
        if (!conversions.isEmpty())
            body.append("SppParticipants.projectInto($sppTakeSource, $sppTakeTarget, ")
                    .append(SpringDomainEmitter.fieldMap(conversions)).append("); ");
        if (!take.valueExpressions().isEmpty()) {
            var expressions = new SpringExpressions(take.valueExpressionContext(), Map.of());
            for (var entry : take.valueExpressions().entrySet()) {
                var fact = take.getRole().getField(entry.getKey());
                body.append("$sppTakeTarget.set").append(upper(entry.getKey())).append("(")
                        .append(expressions.assignedValue(fact, entry.getValue())).append("); ");
            }
        }
        return call + ", ($sppTakeSource, $sppTakeTarget) -> { " + body + "})";
    }

    String assignedValue(SppParameter field, IExpression right) throws CompilationException {
        if (right == null) {
            if (field.getArrayDimension() == 0 && numeric(field.getType().getName()) && !(field instanceof SppField))
                return convertNumber(field, "BigDecimal.ZERO");
            return "null";
        }
        if (unparenthesized(right) instanceof BlankLiteral) {
            return standaloneBlank(BlankPolicy.writeJava(service.getDeclaringDomain(),
                    field instanceof SppLocalVar target ? target : null, null));
        }
        if (field.getArrayDimension() == 0 && field.getType() instanceof SppClass target && target.getType() != null
                && right.getReturnType() instanceof SppClass source && source != target && source.getType() != null
                && !(unparenthesized(right) instanceof ParticipantConstruction)) {
            var projection = SppRoleMapper.valueMapping(service.getDeclaringDomain(), source, target);
            if (projection == null) throw unsupported("take projection " + source.getName() + " to " + target.getName());
            return projection(projection, value(right), "new " + identifier(target.getName()) + "()");
        }
        boolean number = field.getArrayDimension() == 0 && numeric(field.getType().getName()) && !isNull(right);
        boolean preservesNull = field instanceof SppField fact && fact.isNullableNumeric();
        var expression = unparenthesized(right);
        if (number && preservesNull && expression instanceof ConditionalExpression choice && passesNull(choice)) {
            return "(" + condition(choice.getCondition()) + " ? " + assignedBranch(field, choice.getWhenTrue())
                    + " : " + assignedBranch(field, choice.getWhenFalse()) + ")";
        }
        // a chain read of a nullable number copied to a nullable field: no match stays no value. The chain is
        // evaluated once (the instanceof pattern binds it); arithmetic and comparisons still read 0 through decimal().
        if (number && field instanceof SppField kept && kept.isNullableNumeric() && CollectionChain.nullableNumericRead(expression) != null)
            return "(" + value(expression) + " instanceof Number $sppChainValue ? "
                    + convertNumber(field, "SppMath.decimal($sppChainValue)") + " : null)";
        String result = number ? decimal(right) : value(right);
        if (number && field instanceof SppLocalVar && unparenthesized(right) instanceof OperationExpression divide
                && "/".equals(divide.getOperation().getOperator()) && divide.getLeft() != null && !divide.isDateDivision()) {
            String mode = field.getDeclaredRoundingMode() == null ? "DOWN" : field.getDeclaredRoundingMode().name();
            String physical = field.getPhysicalNumericSpecification();
            var dimensions = NumericBinding.dimensions(physical == null ? field.getDeclaredNumericSpecification() : physical);
            Integer scale = field.getDeclaredRoundingMode() != null || dimensions == null
                    ? field.getDeclaredNumericScale() : Integer.valueOf(dimensions[1]);
            if (scale != null && !"UNNECESSARY".equals(mode))
                result = "SppMath.divideRounded(" + decimal(divide.getLeft()) + ", " + decimal(divide.getRight()) + ", " + scale + ", RoundingMode." + mode + ")";
        }
        if (number && Set.of("short", "int", "long", "BigInteger").contains(field.getType().getName())
                && usesTextNumber(right))
            result = "SppText.integral(" + result + ")";
        if (!number) return result;
        String converted = convertNumber(field, result);
        if (preservesNull && expression instanceof Reference source && passesNull(source)
                && CollectionChain.nullableNumericRead(source) == null)
            return value(source) + " == null ? null : " + converted;
        return converted;
    }

    // A primitive arm makes Java unbox the other arm, even when a nested conditional returned null.
    private String assignedBranch(SppParameter field, IExpression arm) throws CompilationException {
        String result = assignedValue(field, arm);
        if (passesNull(arm)) return result;
        return switch (field.getType().getName()) {
            case "int" -> "Integer.valueOf(" + result + ")";
            case "long" -> "Long.valueOf(" + result + ")";
            default -> result;
        };
    }

    private boolean passesNull(IExpression expression) throws CompilationException {
        return switch (unparenthesized(expression)) {
            case ConditionalExpression choice -> passesNull(choice.getWhenTrue()) || passesNull(choice.getWhenFalse());
            case CalculationReference member when member.dateMember != null || member.textMember != null -> false;
            case ArrayExpression chain -> CollectionChain.nullableNumericRead(chain) != null;
            case Reference reference -> CollectionChain.nullableNumericRead(reference) != null
                    || (field(reference) instanceof SppField fact ? fact.isNullableNumeric()
                    : reference instanceof CalculationReference local && local.local);
            default -> isNull(expression);
        };
    }

    private String dateDivision(OperationExpression operation) throws CompilationException {
        var span = unparenthesized(operation.getLeft());
        var divisor = unparenthesized(operation.getRight());
        if (operation.instant) {
            if (!(span instanceof OperationExpression difference) || !(divisor instanceof CalculationFunction quantity)
                    || !INSTANT_UNITS.contains(quantity.getName()))
                throw unsupported("DateTime span or divisor in " + service.getFuncName());
            return "SppDateTimes.divide(" + value(difference.getLeft()) + ", " + value(difference.getRight()) + ", "
                    + decimal(quantity.getArguments().getFirst()) + ", " + instantUnit(quantity) + ")";
        }
        if (!(span instanceof OperationExpression difference) || !(divisor instanceof CalculationFunction quantity)
                || !Set.of("@days", "@months", "@years").contains(quantity.getName()))
            throw unsupported("date span or divisor in " + service.getFuncName());
        return "SppDates.divide(" + value(difference.getLeft()) + ", " + value(difference.getRight()) + ", "
                + decimal(quantity.getArguments().getFirst()) + ", java.time.temporal.ChronoUnit."
                + quantity.getName().substring(1).toUpperCase(java.util.Locale.ROOT) + ")";
    }

    private static final Set<String> INSTANT_UNITS = Set.of("@days", "@hours", "@minutes", "@seconds");

    /** The millisecond length of one unit of a DateTime quantity (n days|hours|minutes|seconds). */
    private static String instantUnit(CalculationFunction quantity) {
        return "SppDateTimes." + quantity.getName().substring(1).toUpperCase(java.util.Locale.ROOT);
    }

    private static boolean usesTextNumber(IExpression expression) {
        return switch (expression) {
            case CalculationFunction call -> call.getName().equals("#") || call.getArguments().stream().anyMatch(SpringExpressions::usesTextNumber);
            case ConditionalExpression choice -> usesTextNumber(choice.getWhenTrue()) || usesTextNumber(choice.getWhenFalse());
            case OperationExpression operation -> usesTextNumber(operation.getLeft()) || usesTextNumber(operation.getRight());
            case null, default -> false;
        };
    }

    private String convertNumber(SppParameter field, String result) {
        String mode = field.getDeclaredRoundingMode() == null ? "DOWN" : field.getDeclaredRoundingMode().name();
        String physical = field.getPhysicalNumericSpecification();
        var dimensions = NumericBinding.dimensions(physical == null ? field.getDeclaredNumericSpecification() : physical);
        Integer scale = field.getDeclaredRoundingMode() != null || dimensions == null
                ? field.getDeclaredNumericScale() : Integer.valueOf(dimensions[1]);
        if (scale != null) result += ".setScale(" + scale + ", RoundingMode." + mode + ")";
        if (dimensions != null) result = "SppMath.capacity(" + result + ", " + dimensions[0] + ")";
        return switch (field.getType().getName()) {
            case "int" -> "SppMath.intExact(" + result + ")";
            case "long" -> "SppMath.longExact(" + result + ")";
            default -> result;
        };
    }

    private static String decimalOperation(String operator, String left, String right) throws CompilationException {
        return switch (operator) {
            case "+" -> left + ".add(" + right + ")";
            case "-" -> left + ".subtract(" + right + ")";
            case "*" -> left + ".multiply(" + right + ")";
            case "%" -> "SppMath.remainder(" + left + ", " + right + ")";
            case "/" -> "SppMath.divide(" + left + ", " + right + ")";
            default -> throw unsupported("decimal operator " + operator);
        };
    }

    String condition(IExpression expression) throws CompilationException {
        if (expression instanceof Reference ref) {
            if (Set.of("boolean", "Boolean").contains(field(ref).getType().getName()))
                return "Boolean.TRUE.equals(" + value(ref) + ")";
            if (field(ref).getType() instanceof SppClass model && model.getType() != null)
                return "$work.isIdentified(" + value(ref) + ")";
            return "(" + value(ref) + " != null)";
        }
        return value(expression);
    }

    String bound(IExpression expression) throws CompilationException {
        return expression == null || isNull(expression) ? "null" : decimal(expression);
    }

    String memberBound(IExpression expression, String member) throws CompilationException {
        return new SpringExpressions(service, aliases, prefabParameters, collectionSettlement, member).bound(expression);
    }

    String value(IExpression expression) throws CompilationException {
        return switch (expression) {
            case BlankLiteral blank -> "\"\"";
            case Literal literal -> literal(literal);
            case EnumValue member -> {
                var type = (com.servpp.lang.models.SppEnum) member.getReturnType();
                var item = type.getWireItem(member.getValue());
                if (item == null) throw unsupported("unresolved enum member " + member.getValue());
                yield identifier(type.getName()) + "." + identifier(item.getName());
            }
            case CalculationReference reference when reference.dateMember != null || reference.textMember != null
                    || reference.instantPath != null -> path(reference, false);
            case ArrayExpression member when member.instantDate -> "SppDateTimes.date(" + value(member.source) + ")";
            case ArrayExpression member when member.member != null && DATE_MEMBERS.contains(member.member)
                    && member.condition == null && date(member.source) ->
                    "SppDates." + member.member + "(" + value(member.source) + ")";
            case ArrayExpression member when member.member != null && TEXT_MEMBERS.contains(member.member)
                    // The validator distinguishes a scalar selection such as items[i].name
                    // from a projection such as items[active].name (a collection of strings).
                    && CollectionChain.of(member) == null
                    && member.source.getReturnType() != null && "String".equals(member.source.getReturnType().getName()) ->
                    textMember(member.member, value(member.source));
            case Reference reference -> {
                String referenceValue = path(reference, false);
                var resolved = field(reference);
                if (resolved.getArrayDimension() == 0 && resolved.getType() instanceof SppEnum enumeration
                        && enumeration.getMissingItem() != null)
                    referenceValue = "Objects.requireNonNullElse(" + referenceValue + ", " + identifier(enumeration.getName())
                            + "." + identifier(enumeration.getMissingItem().getName()) + ")";
                yield referenceValue;
            }
            case EnumConstruction construction -> identifier(construction.getReturnType().getName())
                    + ".fromCode(" + value(construction.getCode()) + ")";
            case ParticipantConstruction constructor -> construct(constructor);
            case ArrayExpression array when CollectionChain.of(array) != null -> {
                var chain = CollectionChain.of(array);
                if (chain.uniqueLookup() != null) {
                    var field = (SppField) ((CalculationReference) chain.base).field;
                    yield "SppMembers.findByKey(" + value(chain.base) + ", " + value(chain.uniqueLookup())
                            + ", $m -> $m.get" + upper(field.getArrayOrderKey()) + "())";
                }
                String rendered = chain.java("SppCollections", value(chain.base), chain.index != null ? decimal(chain.index)
                        : chain.filter == null ? null : condition(chain.filter.condition));
                yield chain.filter == null ? rendered : CollectionChain.captureLocals("SppCollections", "$local_", rendered, chain.terminal == null);
            }
            case CalculationFunction function when function.useQualifiedReference -> value(function.substitute());
            case CalculationFunction function when function.getName().equals("sameFacts") -> {
                var arguments = function.getArguments();
                var model = (SppClass) arguments.getFirst().getReturnType();
                var types = new LinkedHashMap<String, String>();
                factSchema(model, types);
                yield "SppParticipants.sameFacts(" + value(arguments.getFirst()) + ", "
                        + value(arguments.getLast()) + ", java.util.Map.ofEntries(" + String.join(", ", types.values()) + "))";
            }
            case CalculationFunction function when Set.of("<i>", "<i:j>", " in").contains(function.getName()) ->
                    textFunction(function);
            case CalculationFunction function when numeric(function) -> decimal(function);
            case CalculationFunction function when function.getName().equals("@datetime")
                    && unparenthesized(function.getArguments().getFirst()) instanceof Literal text && text.getValue().startsWith("\"") ->
                    "SppDateTimes.ofEpochMilli(" + com.servpp.lang.general.expr.InstantText.epochMillis(
                            text.getValue().substring(1, text.getValue().length() - 1)) + "L)";
            case CalculationFunction function when function.getName().equals("@datetime") -> {
                var argument = function.getArguments().getFirst();
                yield (date(argument) ? "SppDateTimes.of(" : "SppDateTimes.parse(") + value(argument) + ")";
            }
            case CalculationFunction function when function.getName().equals("@in") && function.instant ->
                    "SppDateTimes.between(" + value(function.getArguments().get(0)) + ", " + value(function.getArguments().get(1))
                            + ", " + value(function.getArguments().get(2)) + ")";
            case CalculationFunction function when function.getName().equals("@date") && function.getArguments().size() == 1
                    && function.getArguments().getFirst() instanceof Literal day -> {
                var iso = java.time.LocalDate.parse(day.getValue().substring(1, day.getValue().length() - 1));
                yield "LocalDate.of(" + iso.getYear() + ", " + iso.getMonthValue() + ", " + iso.getDayOfMonth() + ")";
            }
            case CalculationFunction function when function.getName().equals("@date") && function.getArguments().size() == 1 ->
                    "SppDates.parse(" + value(function.getArguments().getFirst()) + ")";
            case CalculationFunction function when function.getName().equals("@date") ->
                    "SppDates.of(" + decimal(function.getArguments().get(0)) + ", " + decimal(function.getArguments().get(1))
                            + ", " + decimal(function.getArguments().get(2)) + ")";
            case CalculationFunction function when function.getName().equals("@in") && function.getArguments().size() == 3 ->
                    "SppDates.between(" + value(function.getArguments().get(0)) + ", " + value(function.getArguments().get(1))
                            + ", " + value(function.getArguments().get(2)) + ")";
            case CalculationFunction function when function.getName().equals("@isDate") ->
                    "SppDates.isDate(" + decimal(function.getArguments().get(0)) + ", " + decimal(function.getArguments().get(1))
                            + ", " + decimal(function.getArguments().get(2)) + ")";
            case CalculationFunction function when function.getName().equals("copy") && function.getArguments().size() == 1
                    && function.getReturnType() instanceof SppClass model && model.getType() != null ->
                    "SppParticipants.hydrateCopy(null, " + value(function.getArguments().getFirst()) + ")";
            case CalculationFunction function when function.getName().equals("append") && function.getArguments().size() == 2 ->
                    "SppCollections.append(" + value(function.getArguments().getFirst()) + ", "
                            + value(function.getArguments().getLast()) + ")";
            case ConditionalExpression choice -> "(" + condition(choice.getCondition()) + " ? "
                    + value(choice.getWhenTrue()) + " : " + value(choice.getWhenFalse()) + ")";
            case OperationExpression operation -> numeric(operation) ? decimal(operation) : operation(operation);
            case CalculationFunction function -> throw unsupported("calculation function " + function.getName()
                    + " in " + service.getFuncName());
            default -> throw unsupported("expression " + expression.getClass().getSimpleName() + " in " + service.getFuncName());
        };
    }

    private String textFunction(CalculationFunction function) throws CompilationException {
        var arguments = function.getArguments();
        return switch (function.getName()) {
            case "<i>" -> "SppText.at(" + value(arguments.getFirst()) + ", " + bound(arguments.get(1)) + ")";
            case "<i:j>" -> "SppText.slice(" + value(arguments.getFirst()) + ", "
                    + bound(arguments.get(1)) + ", " + bound(arguments.get(2)) + ")";
            case " in" -> {
                var whole = arguments.get(1);
                var part = arguments.getFirst();
                boolean collection = function.membership || (whole instanceof Reference reference ? field(reference).getArrayDimension() != 0
                        : whole.getReturnType() != null && !"String".equals(whole.getReturnType().getName()));
                yield "SppText." + (collection ? "member" : "contains") + "(" + value(whole) + ", "
                        + (collection && numeric(part) ? decimal(part) : value(part)) + ")";
            }
            default -> throw unsupported("text function " + function.getName());
        };
    }

    private String construct(ParticipantConstruction constructor) throws CompilationException {
        String type = identifier(constructor.getReturnType().getName());
        if (!constructor.isCollection()) return "new " + type + "()";
        var elements = new ArrayList<String>();
        for (var element : constructor.getElements()) elements.add(value(element));
        return elements.isEmpty() ? "new java.util.ArrayList<" + type + ">()"
                : "new java.util.ArrayList<" + type + ">(java.util.Arrays.asList(" + String.join(", ", elements) + "))";
    }

    private String operation(OperationExpression operation) throws CompilationException {
        String operator = operation.getOperation().getOperator();
        var left = operation.getLeft();
        var right = operation.getRight();
        if (operator.equals("(")) return "(" + value(right) + ")";
        if (operation.instant && Set.of("+", "-").contains(operator) && unparenthesized(right) instanceof CalculationFunction quantity
                && INSTANT_UNITS.contains(quantity.getName()))
            return "SppDateTimes.shift(" + value(left) + ", " + decimal(quantity.getArguments().getFirst()) + ", "
                    + instantUnit(quantity) + ", " + (operator.equals("+") ? "1" : "-1") + ")";
        if (operation.isInstantOrdering())
            return "(SppDateTimes.compare(" + value(left) + ", " + value(right) + ") " + operator + " 0)";
        if (Set.of("+", "-").contains(operator) && right instanceof CalculationFunction quantity
                && Set.of("@days", "@months", "@years").contains(quantity.getName())) {
            String unit = upper(quantity.getName().substring(1));
            String method = (operator.equals("+") ? "plus" : "minus") + unit;
            return "SppDates.shift(" + value(left) + ", " + decimal(quantity.getArguments().getFirst())
                    + ", LocalDate::" + method + ")";
        }
        if (operation.isDateOrdering())
            return "(SppDates.required(" + value(left) + ").compareTo(SppDates.required(" + value(right) + ")) " + operator + " 0)";
        if (operator.equals("~=")) return "SppText.equalsAsciiIgnoreCase(" + value(left) + ", " + value(right) + ")";
        if (operator.equals("!")) return "!(" + condition(right) + ")";
        if (Set.of("&&", "||").contains(operator))
            return "(" + condition(left) + " " + operator + " " + condition(right) + ")";
        if (operator.equals("+") && left != null) {
            String first = numeric(left) ? decimal(left) : value(left);
            String second = numeric(right) ? decimal(right) : value(right);
            return "(Objects.toString(" + first + ", \"\") + Objects.toString(" + second + ", \"\"))";
        }
        if (Set.of("==", "!=", "<", ">", "<=", ">=").contains(operator)) {
            boolean equality = operator.equals("==") || operator.equals("!=");
            var first = unparenthesized(left);
            var second = unparenthesized(right);
            if (first instanceof BlankLiteral || second instanceof BlankLiteral) {
                var operand = first instanceof BlankLiteral ? second : first;
                var target = operand instanceof Reference reference ? field(reference) : null;
                String receiver = operand instanceof Reference reference ? blankReceiver(reference) : null;
                String other = value(operand);
                if (equality) return (operator.equals("!=") ? "!" : "") + standaloneBlank(
                        BlankPolicy.readJava(service.getDeclaringDomain(), target, receiver, other));
                other = standaloneBlank(BlankPolicy.orderingJava(service.getDeclaringDomain(), target, receiver, other));
                return textOrdering(first instanceof BlankLiteral ? "\"\"" : other,
                        second instanceof BlankLiteral ? "\"\"" : other, operator);
            }
            if (!equality && textOperand(first) && textOperand(second))
                return textOrdering(value(first), value(second), operator);
            if (numeric(left) && numeric(right))
                return "(" + decimal(left) + ".compareTo(" + decimal(right) + ") " + operator + " 0)";
            if (equality && left.getReturnType() instanceof SppClass model && model.getType() != null
                    && right.getReturnType() instanceof SppClass other && other.getType() != null) {
                String negate = operator.equals("!=") ? "!" : "";
                if (model.getIdentityPaths().isEmpty()) {
                    var types = new LinkedHashMap<String, String>();
                    factSchema(model, types);
                    return negate + "SppParticipants.sameFacts(" + value(left) + ", " + value(right)
                            + ", java.util.Map.ofEntries(" + String.join(", ", types.values()) + "))";
                }
                String keys = model.getIdentityPaths().stream().map(EnumValue::javaLiteral)
                        .collect(Collectors.joining(", "));
                return negate + "SppParticipants.sameIdentity(" + value(left) + ", "
                        + value(right) + ", " + keys + ")";
            }
            if (equality) {
                SppEnum enumeration = left.getReturnType() instanceof SppEnum type ? type
                        : right.getReturnType() instanceof SppEnum type ? type : null;
                if (enumeration != null && enumeration.preservesUnknownWireValues() && !isNull(left) && !isNull(right))
                    return (operator.equals("!=") ? "!" : "") + identifier(enumeration.getName())
                            + ".sameMember(" + value(left) + ", " + value(right) + ")";
                return (operator.equals("!=") ? "!" : "") + "Objects.equals(" + value(left) + ", " + value(right) + ")";
            }
        }
        throw unsupported("operator " + operator + " in " + service.getFuncName());
    }

    private String textOrdering(String left, String right, String operator) {
        String collation = java.util.Objects.requireNonNullElse(service.getStringCollation(), StringCollation.BINARY).name();
        return "(SppText.compareText(" + left + ", " + right + ", SppText.Collation." + collation + ") " + operator + " 0)";
    }

    private boolean textOperand(IExpression operand) throws CompilationException {
        if (operand instanceof Reference reference) {
            var resolved = field(reference);
            return resolved.getArrayDimension() == 0 && Set.of("String", "char").contains(resolved.getType().getName());
        }
        if (operand instanceof Literal literal) return literal.getValue().startsWith("\"") || literal.getValue().startsWith("'");
        if (operand instanceof ConditionalExpression choice)
            return textOperand(unparenthesized(choice.getWhenTrue())) && textOperand(unparenthesized(choice.getWhenFalse()));
        return operand.getReturnType() != null && "String".equals(operand.getReturnType().getName());
    }

    private String blankReceiver(Reference reference) throws CompilationException {
        int dot = reference.getValue().lastIndexOf('.');
        return dot < 0 ? null : pathAccess(reference, reference.getValue().substring(0, dot), false);
    }

    private String standaloneBlank(String expression) throws CompilationException {
        if (expression.contains("com.servpp.service.runtime.LocalDomainServices."))
            throw unsupported("BLANK policy selected by a dynamic APP play in " + service.getFuncName());
        return expression.replace("com.servpp.service.runtime.BlankStrings.", "SppText.");
    }

    private static IExpression unparenthesized(IExpression expression) {
        while (expression instanceof IOperationExpression operation && "(".equals(operation.getOperation().getOperator()))
            expression = operation.getRight();
        return expression;
    }

    private void factSchema(SppClass model, Map<String, String> types) throws CompilationException {
        String type = identifier(model.getName());
        if (types.containsKey(type)) return;
        var fields = model.getSppFieldList().stream().filter(field -> !field.isSyntheticRolePerformer()).toList();
        String names = fields.stream().map(field -> EnumValue.javaLiteral(field.getName())).collect(Collectors.joining(", "));
        types.put(type, "java.util.Map.entry(" + type + ".class, java.util.List.of(" + names + "))");
        for (var field : fields) {
            if (field.getNumericAdapter() != null)
                throw unsupported("adapted fact equality for " + model.getName() + "." + field.getName());
            if (field.getType() instanceof SppClass nested && nested.getType() != null) factSchema(nested, types);
        }
    }

    String decimal(IExpression expression) throws CompilationException {
        switch (expression) {
            case Literal literal:
                return decimalLiteral(literal.getValue());
            case Reference reference:
                if (prefabParameters != null && prefabParameters.contains(reference.getValue()))
                    return "SppMath.prefabArgument(" + identifier(reference.getValue()) + ")";
                var fact = field(reference);
                if (fact instanceof com.servpp.lang.models.SppConstant constant)
                    return decimalLiteral(constant.getLiteral());
                String value = path(reference, false);
                String type = fact.getType().getName();
                return switch (type) {
                    case "decimal", "BigDecimal", "int", "long", "short" -> "SppMath.decimal(" + value + ")";
                    case "BigInteger" -> "new BigDecimal(" + value + ")";
                    default -> throw unsupported("decimal operand " + reference.getValue());
                };
            case ArrayExpression array: {
                String chained = value(array);
                // A missing first/last projection, empty min/max or a null element at a valid position reads as zero.
                // The collection helper still rejects an out-of-range position.
                var chain = CollectionChain.of(array);
                boolean selected = chain != null && chain.projection != null && chain.terminal != null
                        && Set.of("at", "first", "last", "min", "max").contains(chain.terminal);
                String chainType = array.getReturnType().getName();
                // the cast fixes the type argument of a generic helper (at, atOf, firstOf) that the call cannot infer
                if ((selected || chain != null && chain.index != null) && numeric(chainType))
                    return "SppMath.decimal((Number) " + chained + ")";
                return switch (chainType) {
                    case "int", "long", "short" -> "BigDecimal.valueOf(((Number) " + chained + ").longValue())";
                    case "BigInteger" -> "new BigDecimal(" + chained + ")";
                    default -> chained;
                };
            }
            case ConditionalExpression choice:
                return "(" + condition(choice.getCondition()) + " ? " + decimal(choice.getWhenTrue())
                        + " : " + decimal(choice.getWhenFalse()) + ")";
            case CalculationFunction function:
                if (function.useQualifiedReference) return decimal(function.substitute());
                if (prefabParameters != null && function.qualifiedReference != null
                        && prefabParameters.contains(function.qualifiedReference.getValue()))
                    return decimal(function.qualifiedReference);
                var args = function.getArguments();
                return switch (function.getName()) {
                    case ".abs", "abs" -> decimal(args.getFirst()) + ".abs()";
                    case ".sign" -> "BigDecimal.valueOf(" + decimal(args.getFirst()) + ".signum())";
                    case ".ln" -> checkedPrefab("SppMath.log(" + decimal(args.getFirst()) + ")");
                    case ".round" -> decimal(args.getFirst()) + ".setScale(" + decimal(args.get(1))
                            + ".intValueExact(), RoundingMode.HALF_EVEN)";
                    default -> decimalFunction(function);
                };
            case OperationExpression operation: {
                if (operation.isDateDivision()) return dateDivision(operation);
                String operator = operation.getOperation().getOperator();
                String right = decimal(operation.getRight());
                if ("(".equals(operator)) return "(" + right + ")";
                if (operation.getLeft() == null && Set.of("+", "-").contains(operator))
                    return "-".equals(operator) ? right + ".negate()" : right;
                String left = decimal(operation.getLeft());
                if (!"^".equals(operator)) return checkedPrefab(decimalOperation(operator, left, right));
                var exponent = operation.getRight();
                String exponentType = exponent.getReturnType() == null ? "" : exponent.getReturnType().getName();
                if (!(exponent instanceof Literal literal && literal.getValue().matches("-?[0-9]+"))
                        && !Set.of("int", "long", "short", "BigInteger").contains(exponentType))
                    throw unsupported("power with a potentially fractional exponent in " + service.getFuncName());
                return checkedPrefab("SppMath.power(" + left + ", " + right + ")");
            }
            default:
                throw unsupported("decimal expression " + expression.getClass().getSimpleName());
        }
    }

    private String decimalFunction(CalculationFunction function) throws CompilationException {
        String name = function.getName();
        var args = function.getArguments();
        var domain = service.getDeclaringDomain();
        if (prefabParameters == null && domain != null && domain.findPrefab(name) != null) {
            var arguments = new ArrayList<String>();
            for (var argument : args) arguments.add(decimal(argument));
            return "Formulas." + identifier(name) + "(" + String.join(", ", arguments) + ")";
        }
        return switch (name) {
            case "#" -> "SppText.number(" + value(args.getFirst()) + ")";
            case ".clamp" -> "SppMath.clamp(" + decimal(args.getFirst()) + ", " + decimal(args.get(1))
                    + ", " + decimal(args.getLast()) + ")";
            case "min", "max" -> decimal(args.getFirst()) + "." + name + "(" + decimal(args.get(1)) + ")";
            case "floor", "ceil" -> round(name, args.getFirst(), null);
            case "roundHalfUp", "roundHalfEven", "roundDown", "roundUp" -> round(name, args.getFirst(), args.get(1));
            default -> throw unsupported((prefabParameters == null ? "decimal" : "prefab") + " function " + name);
        };
    }

    private String round(String name, IExpression number, IExpression places) throws CompilationException {
        String mode = switch (name) {
            case "roundHalfUp" -> "HALF_UP";
            case "roundHalfEven" -> "HALF_EVEN";
            case "roundDown" -> "DOWN";
            case "floor" -> "FLOOR";
            case "ceil" -> "CEILING";
            default -> "UP";
        };
        String scale;
        if (places == null) scale = "0";
        else if (prefabParameters == null) scale = "(" + decimal(places) + ").intValueExact()";
        else scale = "SppMath.prefabPlaces(" + decimal(places) + ")";
        if (number instanceof OperationExpression operation) {
            String operator = operation.getOperation().getOperator();
            if (operator.equals("(")) return round(name, operation.getRight(), places);
            if (operator.equals("/"))
                return checkedPrefab("SppMath.divideRounded(" + decimal(operation.getLeft()) + ", " + decimal(operation.getRight())
                        + ", " + scale + ", RoundingMode." + mode + ")");
        }
        return checkedPrefab(decimal(number) + ".setScale(" + scale + ", RoundingMode." + mode + ")");
    }

    private String checkedPrefab(String expression) {
        return prefabParameters == null ? expression : "SppMath.prefabIntermediate(" + expression + ")";
    }

    private static boolean prefabBoolean(IExpression expression) {
        if (expression instanceof ConditionalExpression choice) return prefabBoolean(choice.getWhenTrue());
        if (!(expression instanceof OperationExpression operation)) return false;
        String operator = operation.getOperation().getOperator();
        return operator.equals("(") ? prefabBoolean(operation.getRight())
                : Set.of("!", "&&", "||", "<", "<=", ">", ">=", "==", "!=").contains(operator);
    }

    private String path(Reference reference, boolean setter) throws CompilationException {
        var resolved = field(reference);
        if (reference instanceof CalculationReference ref && ref.boundMemberField != null && boundMember != null)
            return boundMember + ".get" + upper(identifier(ref.boundMemberField.getName())) + "()";
        if (collectionSettlement && resolved instanceof com.servpp.lang.models.SppField fact && fact.isQuantum())
            throw unsupported("balance-dependent collection quantum transfer at " + reference.getValue()
                    + " in " + service.getFuncName());
        if (reference instanceof CalculationReference ref && ref.instantPath != null) {
            if (setter) throw unsupported("assignment to " + reference.getValue());
            String day = "SppDateTimes.date(" + pathAccess(reference, ref.instantPath, false) + ")";
            return ref.dateMember == null ? day : "SppDates." + ref.dateMember + "(" + day + ")";
        }
        if (reference instanceof CalculationReference ref && (ref.dateMember != null || ref.textMember != null)) {
            if (setter) throw unsupported("assignment to " + reference.getValue());
            return member(ref);
        }
        if (reference instanceof CalculationReference ref && ref.field instanceof com.servpp.lang.models.SppConstant constant) {
            if (setter) throw unsupported("constant assignment " + reference.getValue());
            String number = constant.getLiteral();
            return switch (resolved.getType().getName()) {
                case "long" -> new BigInteger(number).toString() + "L";
                case "BigInteger" -> "new java.math.BigInteger(" + EnumValue.javaLiteral(number) + ")";
                case "decimal", "BigDecimal" -> decimalLiteral(number);
                case "DateTime" -> "SppDateTimes.ofEpochMilli("
                        + com.servpp.lang.general.expr.InstantText.epochMillis(number.substring(1, number.length() - 1)) + "L)";
                case "Date" -> {
                    var iso = java.time.LocalDate.parse(number.substring(1, number.length() - 1));
                    yield "LocalDate.of(" + iso.getYear() + ", " + iso.getMonthValue() + ", " + iso.getDayOfMonth() + ")";
                }
                default -> literal(number);
            };
        }
        String path = reference.getValue();
        if (reference instanceof CalculationReference ref && ref.filterReceiver != null) {
            if (setter) throw unsupported("assignment to a filter element " + path);
            // the element path reads like the same path in a loop, starting at the element
            return accessChain(ref.filterReceiver, path.split("\\."), 0, false);
        }
        if (reference instanceof CalculationReference ref && (ref.collectionMember != null || ref.projectionField != null)) {
            if (setter) throw unsupported("collection member " + path);
            var chain = CollectionChain.of(ref);
            return chain.java("SppCollections", pathAccess(reference, chain.basePath, false), null);
        }
        return pathAccess(reference, path, setter);
    }

    /** {@code x.year}, {@code s.length}: the property of a scalar Date or String path. */
    private String member(CalculationReference reference) throws CompilationException {
        String name = reference.dateMember != null ? reference.dateMember : reference.textMember;
        String prefix = reference.getValue().substring(0, reference.getValue().length() - name.length() - 1);
        String receiver = reference.filterReceiver != null
                ? accessChain(reference.filterReceiver, prefix.split("\\."), 0, false)
                : pathAccess(reference, prefix, false);
        return reference.dateMember != null ? "SppDates." + name + "(" + receiver + ")" : textMember(name, receiver);
    }

    private static String textMember(String name, String receiver) {
        if (name.equals("isAsciiDigits"))
            return "java.util.Objects.toString(" + receiver + ", \"\").matches(\"[0-9]+\")";
        return "SppText." + name + "(" + receiver + ")";
    }

    private boolean date(IExpression expression) throws CompilationException {
        if (expression instanceof OperationExpression operation && "(".equals(operation.getOperation().getOperator()))
            return date(operation.getRight());
        return expression != null && (expression instanceof Reference reference
                ? "Date".equals(field(reference).getType().getName())
                : expression.getReturnType() != null && "Date".equals(expression.getReturnType().getName()));
    }

    private String pathAccess(Reference reference, String path, boolean setter) throws CompilationException {
        String[] parts = path.split("\\.");
        if (parts.length == 0 || (setter && parts.length < 2))
            throw unsupported("participant reassignment " + reference.getValue());
        String result = reference instanceof CalculationReference ref && ref.local
                ? "$local_" + plainName(parts[0]) : variable(aliases.getOrDefault(parts[0], parts[0]));
        if (parts.length > 1 && reference instanceof CalculationReference ref && ref.checkedRoot()) result = "SppPaths.required(" + result + ")";
        return accessChain(result, parts, 1, setter);
    }

    /**
     * The getter chain of parts[from..] on root: the one read of a participant path, in a loop or in a filter. Every
     * link before the last is read through SppPaths.required: an empty middle participant rejects instead of throwing.
     */
    private static String accessChain(String root, String[] parts, int from, boolean setter) throws CompilationException {
        String result = root;
        for (int index = from; index < parts.length; index++) {
            String name = upper(plainName(parts[index]));
            boolean last = index == parts.length - 1;
            result += setter && last ? ".set" + name : ".get" + name + "()";
            if (!last) result = "SppPaths.required(" + result + ")";
        }
        return result;
    }

    private SppLocalVar field(Reference reference) throws CompilationException {
        if (reference instanceof CalculationReference ref) {
            if (ref.boundMemberField != null && boundMember != null) return ref.boundMemberField;
            if (ref.filterReceiver != null && ref.field != null && ref.textMember == null && ref.dateMember == null) return ref.field;
            if ((ref.textMember != null || ref.dateMember != null) && ref.field != null) return ref.field;
            if (ref.filterReceiver != null || ref.textMember != null || ref.dateMember != null)
                throw unsupported("local or derived reference " + reference.getValue());
            if (ref.field != null) return ref.field;
        }
        var field = service.getServiceBody().getQualifieField(reference.getValue());
        if (field == null) throw unsupported("unresolved reference " + reference.getValue() + " in " + service.getFuncName());
        return field;
    }

    private boolean numeric(IExpression expression) throws CompilationException {
        if (prefabParameters != null) return !prefabBoolean(expression);
        if (expression instanceof Reference reference) {
            var field = field(reference);
            return field.getArrayDimension() == 0 && numeric(field.getType().getName());
        }
        if (expression instanceof Literal literal) {
            if (literal.getValue() == null) return false;
            return literal.getValue().matches("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?");
        }
        if (expression instanceof OperationExpression operation) {
            if (operation.isDateDivision()) return true;
            String operator = operation.getOperation().getOperator();
            return (operator.equals("(") || Set.of("+", "-", "*", "/", "%", "^").contains(operator))
                    && (operation.getLeft() == null || numeric(operation.getLeft())) && numeric(operation.getRight());
        }
        if (expression instanceof ConditionalExpression choice)
            return numeric(choice.getWhenTrue()) && numeric(choice.getWhenFalse());
        if (expression instanceof CalculationFunction function && function.useQualifiedReference)
            return numeric(function.substitute());
        if (expression instanceof CalculationFunction function) {
            String name = function.getName();
            return Set.of("abs", ".abs", ".clamp", ".ln", ".sign", ".round", "min", "max", "floor", "ceil", "roundDown", "roundUp",
                    "roundHalfUp", "roundHalfEven", "#").contains(name)
                    || service.getDeclaringDomain() != null && service.getDeclaringDomain().findPrefab(name) != null;
        }
        return expression != null && expression.getReturnType() != null && numeric(expression.getReturnType().getName());
    }

    private static boolean numeric(String type) {
        return Set.of("decimal", "BigDecimal", "int", "long", "BigInteger", "short", "double", "float").contains(type);
    }

    private static boolean isNull(IExpression expression) {
        return expression instanceof Literal literal && literal.getValue().equals("null");
    }

    private static String literal(Literal literal) throws CompilationException {
        return literal(literal.getValue());
    }

    private static String decimalLiteral(String value) throws CompilationException {
        try {
            String digits = value.replace("_", "").replaceAll("[lLfFdD]$", "");
            return "new BigDecimal(" + EnumValue.javaLiteral(new BigDecimal(digits).toString()) + ")";
        } catch (NumberFormatException invalid) {
            throw unsupported("decimal literal " + value);
        }
    }

    private static String literal(String value) throws CompilationException {
        if (Set.of("null", "true", "false").contains(value)) return value;
        if (value.matches("[+-]?[0-9]+")) {
            var integer = new BigInteger(value);
            if (integer.bitLength() < Integer.SIZE) return integer.toString();
            if (integer.bitLength() < Long.SIZE) return integer + "L";
            return "new java.math.BigInteger(" + EnumValue.javaLiteral(integer.toString()) + ")";
        }
        if (value.length() >= 3 && value.startsWith("'") && value.endsWith("'")) {
            return "String.valueOf(" + value + ")";
        }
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
