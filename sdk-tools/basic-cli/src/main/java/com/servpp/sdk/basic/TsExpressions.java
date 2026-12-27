package com.servpp.sdk.basic;

import com.servpp.lang.models.*;
import com.servpp.lang.models.app.BlankPolicy;
import com.servpp.lang.models.app.NumericBinding;
import com.servpp.lang.models.app.expr.*;
import com.servpp.sdk.CompilationException;

import java.util.ArrayList;
import java.util.List;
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
    private static final Set<String> TEXT_MEMBERS = Set.of("length", "isDigital", "isAsciiDigits", "lower", "upper");
    private static final Set<String> NUMERIC_FUNCTIONS = Set.of("abs", ".abs", ".ln", ".sqrt", ".root", ".clamp", ".sign",
            "min", "max", "#");
    private static final Set<String> DATE_MEMBERS = Set.of("year", "month", "day", "dayOfWeek", "dayOfYear",
            "isLeapYear", "daysInMonth", "monthStart", "monthEnd", "yearStart", "yearEnd");
    private final SppService service;
    private final Map<String, String> aliases;
    private final Set<String> prefabParameters;
    private final String boundMember;

    TsExpressions(SppService service) {
        this(service, Map.of());
    }

    TsExpressions(SppService service, Map<String, String> aliases) {
        this(service, aliases, Set.of());
    }

    private TsExpressions(SppService service, Map<String, String> aliases, Set<String> prefabParameters) {
        this(service, aliases, prefabParameters, null);
    }

    TsExpressions(SppService service, String boundMember) {
        this(service, Map.of(), Set.of(), boundMember);
    }

    private TsExpressions(SppService service, Map<String, String> aliases, Set<String> prefabParameters, String boundMember) {
        this.service = service;
        this.aliases = aliases;
        this.prefabParameters = prefabParameters;
        this.boundMember = boundMember;
    }

    static boolean numeric(SppLocalVar field) {
        return field.getArrayDimension() == 0 && numericType(field.getType().getName());
    }

    static boolean numericType(String type) {
        return Set.of("int", "long", "BigDecimal", "decimal").contains(type);
    }

    private boolean numeric(IExpression expression) throws CompilationException {
        return switch (expression) {
            case Reference reference -> prefabParameters.contains(reference.getValue()) || numeric(field(reference));
            case Literal literal -> number(literal.getValue());
            case ConditionalExpression choice -> numeric(choice.getWhenTrue()) && numeric(choice.getWhenFalse());
            case CalculationFunction function -> function.useQualifiedReference ? numeric(function.substitute())
                    : ROUNDING.containsKey(function.getName()) || NUMERIC_FUNCTIONS.contains(function.getName())
                    || service.getDeclaringDomain().findPrefab(function.getName()) != null;
            case OperationExpression operation -> {
                String operator = operation.getOperation().getOperator();
                if (operator.equals("/") && quantity(operation.getRight()) || operation.isDateDivision()) yield true;
                yield (operator.equals("(") || ARITHMETIC.containsKey(operator))
                        && numeric(operation.getRight())
                        && (operation.getLeft() == null || numeric(operation.getLeft()));
            }
            default -> expression != null && expression.getReturnType() != null
                    && Set.of("int", "long", "BigDecimal", "decimal").contains(expression.getReturnType().getName());
        };
    }

    private SppLocalVar field(Reference reference) throws CompilationException {
        if (reference instanceof CalculationReference typed && typed.boundMemberField != null)
            return typed.boundMemberField;
        if (reference instanceof CalculationReference typed && typed.field != null) return typed.field;
        var field = service.getServiceBody().getQualifieField(reference.getValue());
        if (field == null) throw unsupported("unresolved reference " + reference.getValue());
        return field;
    }

    private static String textMember(String name, String receiver) {
        if (name.equals("isAsciiDigits")) return "/^[0-9]+$/.test(String(" + receiver + "))";
        return "textFact." + name + "(" + receiver + ")";
    }

    String value(IExpression expression) throws CompilationException {
        return switch (expression) {
            case Reference reference -> {
                if (prefabParameters.contains(reference.getValue())) yield path(reference.getValue());
                if (reference instanceof CalculationReference typed && typed.boundMemberField != null) {
                    if (boundMember == null) throw unsupported("unbound collection interval endpoint");
                    yield boundMember + "." + typed.boundMemberField.getName();
                }
                if (reference instanceof CalculationReference typed && typed.filterReceiver != null && typed.field != null)
                    // the element path reads like the same path in a loop, starting at the element
                    yield plain() ? membersPlain(typed.filterReceiver, reference.getValue()) : members(typed.filterReceiver, reference.getValue());
                if (reference instanceof CalculationReference typed && (typed.projectionField != null
                        || typed.collectionMember != null && !Set.of("length", "first", "last").contains(typed.collectionMember))) {
                    var chain = CollectionChain.of(typed);
                    yield chain(chain, referencePath(typed, chain.basePath));
                }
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
                if (resolved instanceof SppConstant constant && "DateTime".equals(constant.getType().getName()))
                    yield String.valueOf(com.servpp.lang.general.expr.InstantText.epochMillis(
                            constant.getLiteral().substring(1, constant.getLiteral().length() - 1)));
                if (resolved instanceof SppConstant constant) yield literal(constant.getLiteral());
                if (reference instanceof CalculationReference typed && typed.instantPath != null) {
                    String day = "instantDate(" + referencePath(typed, typed.instantPath) + ")";
                    yield typed.dateMember == null ? day : "dateFact." + typed.dateMember + "(" + day + ")";
                }
                if (reference instanceof CalculationReference typed) {
                    if (typed.filterReceiver != null || typed.collectionMember != null)
                        throw unsupported("collection reference " + reference.getValue());
                    if (typed.dateMember != null || typed.textMember != null) {
                        String member = typed.dateMember != null ? typed.dateMember : typed.textMember;
                        String receiver = reference.getValue().substring(0, reference.getValue().lastIndexOf('.'));
                        String value = referencePath(typed, receiver);
                        yield typed.dateMember != null ? "dateFact." + member + "(" + value + ")" : textMember(member, value);
                    }
                }
                String result = referencePath(reference, reference.getValue());
                if (resolved.getArrayDimension() == 0 && resolved.getType() instanceof SppEnum enumeration
                        && enumeration.getMissingItem() != null)
                    yield "(" + result + " ?? model." + enumeration.getName() + "." + enumeration.getMissingItem().getName() + ")";
                yield result;
            }
            case ArrayExpression array when CollectionChain.of(array) != null && !(array.member != null && DATE_MEMBERS.contains(array.member) && array.condition == null && date(array.source))
                    && !(array.member != null && TEXT_MEMBERS.contains(array.member) && array.condition == null && !(array.source instanceof ArrayExpression)
                        && array.source.getReturnType() != null && "String".equals(array.source.getReturnType().getName())) -> {
                var chain = CollectionChain.of(array);
                yield chain(chain, value(chain.base));
            }
            case ArrayExpression member when member.instantDate -> "instantDate(" + value(member.source) + ")";
            case ArrayExpression member when member.member != null && DATE_MEMBERS.contains(member.member)
                    && member.condition == null && date(member.source) ->
                "dateFact." + member.member + "(" + value(member.source) + ")";
            case ArrayExpression member when member.member != null && member.condition == null
                    && TEXT_MEMBERS.contains(member.member) ->
                textMember(member.member, value(member.source));
            case ConditionalExpression choice -> "(" + ruleCondition(choice.getCondition()) + " ? "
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

    /** The chain a[cond].field.terminal as one call into the collections runtime (plain loops, no intermediate array). */
    private String chain(CollectionChain chain, String base) throws CompilationException {
        String element = chain.filter != null ? chain.filter.elementName : "$sppE";
        String predicate = chain.filter == null ? "null" : "(" + element + ") => " + ruleCondition(chain.filter.condition);
        String field = "(" + element + ") => " + element + (chain.projection == null ? "" : "." + chain.projection);
        String terminal = chain.terminal;
        if (chain.index != null) return chain.projection == null ? "collect.at(" + base + ", " + nullableDecimal(chain.index) + ")"
                : "collect.atOf(" + base + ", " + nullableDecimal(chain.index) + ", " + field + ")";
        if (terminal == null) return chain.projection == null ? "collect.filter(" + base + ", " + predicate + ")"
                : "collect.project(" + base + ", " + predicate + ", " + field + ")";
        return switch (terminal) {
            case "length" -> "decimal(collect.count(" + base + ", " + predicate + "))";
            case "exists" -> "collect.exists(" + base + ", " + predicate + ")";
            case "empty" -> "!collect.exists(" + base + ", " + predicate + ")";
            case "first", "last" -> chain.projection == null ? "collect." + terminal + "(" + base + ", " + predicate + ")"
                    : "collect." + terminal + "Of(" + base + ", " + predicate + ", " + field + ")";
            case "sum", "min", "max" -> "collect." + terminal + "(" + base + ", " + predicate + ", " + field + ")";
            default -> throw unsupported("array member " + terminal);
        };
    }

    /** base.a.b.c as read in a loop: every link before the last behind requireParticipant (an empty one rejects). */
    private static String members(String base, String path) {
        return chain(base, path.split("\\."), false);
    }

    private static String chain(String root, String[] members, boolean nonNullRoot) {
        String result = root;
        for (int index = 0; index < members.length; index++) {
            result += (index == 0 && nonNullRoot ? "!." : ".") + members[index];
            if (index < members.length - 1) result = "requireParticipant(" + result + ")";
        }
        return result;
    }

    /**
     * A quantum update reads its participant paths as it always did, with no required-link check: it is the hot path of
     * the quantum core, and a path through an unset participant fails there as before (the same rule as the native target).
     */
    private boolean plain() { return service != null && service.isDeclaredQuantumService(); }

    /** base.a.b as read in a loop: the first member plain, the rest behind !. (the one read of a participant path). */
    private static String membersPlain(String base, String path) {
        return base + "." + path.replace(".", "!.");
    }

    private String referencePath(Reference reference, String name) throws CompilationException {
        boolean local = reference instanceof CalculationReference typed && typed.local;
        if (plain()) {
            String scoped = pathPlain(name, local);
            return local ? "$local_" + scoped.replaceFirst("\\.", "!.") : scoped;
        }
        return path(name, local, local && ((CalculationReference) reference).checkedRoot());
    }

    private String path(String name) throws CompilationException {
        return plain() ? pathPlain(name, false) : path(name, false, false);
    }

    private String pathPlain(String name, boolean local) throws CompilationException {
        if (!name.matches("[A-Za-z_$][A-Za-z_$0-9]*(?:\\.[A-Za-z_][A-Za-z_0-9]*)*"))
            throw unsupported("reference " + name);
        int dot = name.indexOf('.');
        String root = dot < 0 ? name : name.substring(0, dot);
        String rooted = aliases.getOrDefault(root, root);
        int member = rooted.indexOf('.');
        String head = member < 0 ? rooted : rooted.substring(0, member);
        String tail = member < 0 ? "" : rooted.substring(member + 1);
        String base = local ? SpringDomainEmitter.localName(head) : SpringDomainEmitter.variable(head);
        if (!tail.isEmpty()) base += "." + tail.replace(".", "!.");
        if (dot >= 0) base = tail.isEmpty() ? membersPlain(base, name.substring(dot + 1))
                : base + "!." + name.substring(dot + 1).replace(".", "!.");
        return base;
    }

    /** A local root reads {@code $local_x!.m}; an endpoint local (bound from a .first or .last) is checked instead. */
    private String path(String name, boolean local, boolean rootChecked) throws CompilationException {
        if (!name.matches("[A-Za-z_$][A-Za-z_$0-9]*(?:\\.[A-Za-z_][A-Za-z_0-9]*)*"))
            throw unsupported("reference " + name);
        int dot = name.indexOf('.');
        String root = dot < 0 ? name : name.substring(0, dot);
        // The root is a participant or, behind \, a local; a local may be named like a Java keyword.
        String rooted = aliases.getOrDefault(root, root);
        // An argument may be a member of a participant (a call such as post(batch.posting)): the alias is then a path.
        int member = rooted.indexOf('.');
        String head = member < 0 ? rooted : rooted.substring(0, member);
        String tail = member < 0 ? "" : rooted.substring(member + 1);
        String base = local ? "$local_" + SpringDomainEmitter.localName(head) : SpringDomainEmitter.variable(head);
        var links = new ArrayList<String>();
        if (!tail.isEmpty()) links.addAll(List.of(tail.split("\\.")));
        if (dot >= 0) links.addAll(List.of(name.substring(dot + 1).split("\\.")));
        if (links.isEmpty()) return base;
        if (rootChecked) base = "requireParticipant(" + base + ")";
        return chain(base, links.toArray(String[]::new), local && !rootChecked);
    }

    private String function(CalculationFunction function) throws CompilationException {
        if (function.useQualifiedReference) return value(function.substitute());
        var args = function.getArguments();
        String name = function.getName();
        var prefab = service.getDeclaringDomain().findPrefab(name);
        if (prefab != null) {
            if (!prefabParameters.isEmpty() || prefab.artifact() == null || args.size() != prefab.getParameters().size())
                throw unsupported("invalid prefab call " + name);
            var arguments = new ArrayList<String>();
            var parameters = new ArrayList<String>();
            var mapping = new java.util.LinkedHashMap<String, String>();
            for (int index = 0; index < args.size(); index++) {
                String parameter = prefab.getParameters().get(index).name();
                String variable = "$prefab" + index;
                mapping.put(parameter, variable);
                parameters.add(variable + ": Decimal");
                arguments.add(decimal(args.get(index)));
            }
            var expressions = new TsExpressions(service, mapping, mapping.keySet());
            return "((" + String.join(", ", parameters) + ") => "
                    + expressions.decimal(prefab.getReturnExpression()) + ")(" + String.join(", ", arguments) + ")";
        }
        if (INSTANT_UNITS.contains(name) && !DATE_QUANTITIES.contains(name)) return instantQuantity(function);
        if (name.equals("@datetime")) {
            var argument = args.getFirst();
            if (unparenthesized(argument) instanceof Literal text && text.getValue().startsWith("\""))
                return String.valueOf(com.servpp.lang.general.expr.InstantText.epochMillis(
                        text.getValue().substring(1, text.getValue().length() - 1)));
            return (date(argument) ? "instantOf(" : "parseInstant(") + value(argument) + ")";
        }
        if (name.equals("@in") && function.instant)
            return "instantBetween(" + value(args.get(0)) + ", " + value(args.get(1)) + ", " + value(args.get(2)) + ")";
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
            case "copy" -> "copyFacts(" + value(args.getFirst()) + ")";
            case "append" -> "appendFact(" + value(args.getFirst()) + ", " + value(args.getLast()) + ")";
            case "@in" -> "dateBetween(" + value(args.get(0)) + ", " + value(args.get(1)) + ", " + value(args.get(2)) + ")";
            case "abs", ".abs" -> decimal(args.getFirst()) + ".abs()";
            case ".sign" -> "decimal(" + decimal(args.getFirst()) + ".cmp(0))";
            case ".ln" -> "logarithm(" + decimal(args.getFirst()) + ")";
            case ".sqrt" -> "root(" + decimal(args.getFirst()) + ", decimal(2))";
            case ".root" -> "root(" + decimal(args.getFirst()) + ", " + decimal(args.getLast()) + ")";
            case "min", "max" -> "DecimalValue." + name + "(" + decimal(args.getFirst()) + ", " + decimal(args.getLast()) + ")";
            case ".clamp" -> "clamp(" + decimal(args.get(0)) + ", " + decimal(args.get(1)) + ", " + decimal(args.get(2)) + ")";
            case "@date" -> args.size() == 1 ? "dateOf(" + value(args.getFirst()) + ")"
                    : "dateFrom(" + nullableDecimal(args.get(0)) + ", " + nullableDecimal(args.get(1)) + ", " + nullableDecimal(args.get(2)) + ")";
            case "@isDate" -> "isDate(" + nullableDecimal(args.get(0)) + ", " + nullableDecimal(args.get(1)) + ", " + nullableDecimal(args.get(2)) + ")";
            case "#" -> "textFact.number(" + value(args.getFirst()) + ")";
            case "<i>" -> "textAt(" + value(args.getFirst()) + ", " + nullableDecimal(args.get(1)) + ")";
            case "<i:j>" -> "textSlice(" + value(args.getFirst()) + ", " + nullableDecimal(args.get(1))
                    + ", " + nullableDecimal(args.get(2)) + ")";
            case " in" -> "includesFact(" + value(args.getLast()) + ", " + value(args.getFirst()) + ")";
            default -> throw unsupported("calculation function " + name + " in " + service.getFuncName());
        };
    }

    private static final Set<String> INSTANT_UNITS = Set.of("@days", "@hours", "@minutes", "@seconds");

    /** n days|hours|minutes|seconds as a DateTime quantity. */
    private String instantQuantity(CalculationFunction unit) throws CompilationException {
        if (!INSTANT_UNITS.contains(unit.getName())) throw unsupported("DateTime quantity " + unit.getName());
        return "instantQuantity(" + nullableDecimal(unit.getArguments().getFirst()) + ", " + quote(unit.getName().substring(1)) + ")";
    }

    private String nullableDecimal(IExpression expression) throws CompilationException {
        if (expression instanceof CalculationFunction function && function.useQualifiedReference)
            return nullableDecimal(function.substitute());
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
                return "sameScalar(" + value(reference) + ", true)";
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

    String ruleCondition(IExpression condition) throws CompilationException {
        var expression = unparenthesized(condition);
        if (expression instanceof Reference reference) {
            var resolved = field(reference);
            if (resolved.getArrayDimension() == 0 && resolved.getType() instanceof SppClass model && model.getType() != null)
                return "isIdentified(" + value(reference) + ")";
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
        return "!(" + ruleCondition(condition) + ")";
    }

    private String operation(OperationExpression operation) throws CompilationException {
        String operator = operation.getOperation().getOperator();
        var left = operation.getLeft();
        var right = operation.getRight();
        if (operator.equals("(")) return "(" + value(right) + ")";
        if (operator.equals("!")) return "!(" + ruleCondition(right) + ")";
        if (operator.equals("-") && left == null) return decimal(right) + ".negated()";
        if (operator.equals("+") && left == null) return decimal(right);
        if (operation.instant && Set.of("+", "-", "/").contains(operator) && unparenthesized(right) instanceof CalculationFunction unit
                && INSTANT_UNITS.contains(unit.getName())) {
            if (operator.equals("/")) return "divideInstants(" + value(left) + ", " + instantQuantity(unit) + ")";
            return "shiftInstant(" + value(left) + ", " + instantQuantity(unit) + ", " + (operator.equals("+") ? "1" : "-1") + ")";
        }
        if (operation.instant && operator.equals("-")) return "instantDifference(" + value(left) + ", " + value(right) + ")";
        if (operation.isInstantOrdering())
            return "(compareInstants(" + value(left) + ", " + value(right) + ") " + operator + " 0)";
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
            return "(" + ruleCondition(left) + " " + operator + " " + ruleCondition(right) + ")";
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
        if (numeric(left) && numeric(right)) {
            // An unset numeric fact compares as zero unless it is tested against null, as in the Java target.
            if (!(unparenthesized(left) instanceof Literal a && "null".equals(a.getValue()))
                    && !(unparenthesized(right) instanceof Literal b && "null".equals(b.getValue())))
                return negate + "(" + decimal(left) + ".cmp(" + decimal(right) + ") === 0)";
            return negate + "decimalEquals(" + value(left) + ", " + value(right) + ")";
        }
        if (left.getReturnType() instanceof SppClass first && first.getType() != null
                && right.getReturnType() instanceof SppClass second && second.getType() != null) {
            if (first != second) return operator.equals("!=") ? "true" : "false";
            String args = value(left) + ", " + value(right);
            var identity = first.getIdentityPaths();
            if (identity.isEmpty() && (foreignKey(left) || foreignKey(right)))
                identity = ParticipantRoleBindings.primaryKeys(service.getDeclaringDomain(), first);
            if (identity.isEmpty()) return negate + "sameFacts(" + args + ")";
            var keys = identity.stream().map(TsNestEmitter::quote).toList();
            return negate + "sameIdentity(" + args + ", [" + String.join(", ", keys) + "])";
        }
        SppEnum enumeration = left.getReturnType() instanceof SppEnum type ? type
                : right.getReturnType() instanceof SppEnum type ? type : null;
        if (enumeration != null && enumeration.preservesUnknownWireValues()
                && !(left instanceof Literal literal && "null".equals(literal.getValue()))
                && !(right instanceof Literal literal && "null".equals(literal.getValue()))) {
            String recognize = "model.member" + enumeration.getName();
            return "(" + recognize + "(" + value(left) + ") " + operator + "= "
                    + recognize + "(" + value(right) + "))";
        }
        if (enumeration != null || Set.of("String", "char").contains(typeName(left))
                && Set.of("String", "char").contains(typeName(right)))
            return negate + "sameScalar(" + value(left) + ", " + value(right) + ")";
        return "(" + value(left) + " " + operator + "= " + value(right) + ")";
    }

    private boolean foreignKey(IExpression operand) {
        if (!(unparenthesized(operand) instanceof Reference reference)) return false;
        String path = reference.getValue();
        int dot = path.lastIndexOf('.');
        if (dot < 0) return false;
        var owner = service.getServiceBody().getQualifieField(path.substring(0, dot));
        if (owner == null) return false;
        String member = path.substring(dot + 1);
        return service.getDeclaringDomain().getRuleBlock().getAllTables().values().stream()
                .filter(table -> table.getEntity() == owner.getType())
                .flatMap(table -> table.getForeignKeys().stream())
                .flatMap(key -> key.getKeys().stream())
                .anyMatch(key -> key.getObjectPath().equals(member));
    }

    String decimal(IExpression expression) throws CompilationException {
        if (expression instanceof CalculationFunction function && function.useQualifiedReference)
            return decimal(function.substitute());
        String value = value(expression);
        boolean nullable = expression instanceof Reference reference && !prefabParameters.contains(reference.getValue())
                && !(field(reference) instanceof SppConstant)
                && !(reference instanceof CalculationReference typed && (typed.dateMember != null || typed.textMember != null))
                || expression instanceof ArrayExpression array && (array.index || array.indexedField
                || array.member != null && Set.of("min", "max", "first", "last").contains(array.member))
                || expression instanceof ConditionalExpression || expression instanceof OperationExpression op
                && "(".equals(op.getOperation().getOperator());
        return nullable ? "decimal(" + value + ")" : value;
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
        if (field instanceof SppField member && member.memberStorage() != null)
            throw unsupported("shared member assignment outside a generated LOCAL member change on " + service.getFuncName());
        String operator = operation.getAssocOperation();
        boolean compound = operator != null && !operator.isEmpty();
        var right = assignment.getRight();
        String targetPath = referencePath(target, target.getValue());
        if ("+".equals(operator) && field.isParticipantCollection()) {
            if (!target.getValue().contains(".")) return targetPath + ".push(" + value(right) + ");";
            return targetPath + " = appendFact(" + targetPath + ", " + value(right) + ");";
        }
        if (compound && field.getArrayDimension() == 1) {
            boolean numericElement = numericType(field.getType().getName());
            boolean plainElement = field.getType() instanceof SppEnum
                    || Set.of("String", "char", "boolean", "Boolean", "Date").contains(field.getType().getName());
            if (!"+".equals(operator) || !numericElement && !plainElement
                    || field instanceof SppField member && (member.isArrayUnique() || member.getArrayOrderKey() != null))
                throw unsupported("scalar collection update in " + service.getFuncName());
            String item = numericElement ? convert(field, assignedDecimal(field, right)) : value(right);
            return targetPath + ".push(" + item + ");";
        }
        String result = unparenthesized(right) instanceof BlankLiteral
                ? TsBlank.write(blankPolicy(field), field) : value(right);
        if (!"null".equals(result) && numeric(field)) {
            result = compound ? arithmetic(operator, decimal(target), decimal(right)) : assignedDecimal(field, right);
            // an int?/long? target takes no value as it is: integer() and round() accept no null, so a copy that may be null is guarded
            result = !compound && keepsNull(field) && !decimalType(field) && mayBeNull(right)
                    ? "((v) => v === null ? null : " + convert(field, "v") + ")(" + result + ")" : convert(field, result);
        }
        String projected = projectedValue(field, right, result);
        if (!projected.equals(result) && !target.getValue().contains(".")
                && !(target instanceof CalculationReference ref && ref.local) && field.getArrayDimension() == 0)
            return "Object.assign(" + targetPath + ", " + projectedValue(field, right, result, true) + ");";
        result = projected;
        if (field.isParticipantCollection() && !(target instanceof CalculationReference ref
                && ref.local && !target.getValue().contains(".")))
            return "hydrateFacts(" + targetPath + ", " + result + ");";
        return targetPath + " = " + result + ";";
    }

    String initialValue(SppLocalVar field, IExpression initializer) throws CompilationException {
        if (initializer == null) {
            if (field.getArrayDimension() != 0) return "[]";
            return switch (field.getType().getName()) {
                case "int", "long", "decimal", "BigDecimal" -> "decimal(0)";
                case "boolean" -> "false";
                default -> "null";
            };
        }
        if (unparenthesized(initializer) instanceof BlankLiteral)
            return TsBlank.write(blankPolicy(field), field);
        String value = value(initializer);
        return numeric(field) && !"null".equals(value)
                ? convert(field, assignedDecimal(field, initializer)) : projectedValue(field, initializer, value);
    }

    private String projectedValue(SppLocalVar field, IExpression value, String expression) throws CompilationException {
        return projectedValue(field, value, expression, false);
    }

    /** With partial set, only the mapped facts are produced so assigning into an existing target leaves its other facts alone. */
    private String projectedValue(SppLocalVar field, IExpression value, String expression, boolean partial)
            throws CompilationException {
        if (!(field.getType() instanceof SppClass target) || target.getType() == null
                || !(value.getReturnType() instanceof SppClass source) || source == target) return expression;
        boolean constructedCollection = unparenthesized(value) instanceof ParticipantConstruction constructor
                && constructor.isCollection();
        if (constructedCollection && ((ParticipantConstruction) unparenthesized(value)).getElements().isEmpty())
            return expression;
        var take = SppRoleMapper.valueMapping(service.getDeclaringDomain(), source, target);
        var fields = new java.util.LinkedHashMap<String, String>();
        if (take != null) {
            take.valueFields().forEach((to, from) -> fields.put(to.getName(), from.getName()));
        } else {
            var binding = SharedPlayerBinding.resolve(service.getDeclaringDomain(), source, target);
            if (binding == null || binding.projection() != null)
                throw unsupported("unresolved take projection " + source.getName() + " to " + target.getName());
            fields.putAll(binding.fields());
        }
        var properties = new ArrayList<String>();
        for (var entry : fields.entrySet()) {
            var to = target.getField(entry.getKey());
            var from = source.getField(entry.getValue());
            if (to == null || from == null || to.isQuantum()
                    || to.getArrayDimension() != from.getArrayDimension()
                    || !to.getType().getName().equals(from.getType().getName()))
                throw unsupported("converted take projection fact " + entry.getKey());
            String fact = "$source." + from.getName();
            // A take copies an array, list or model fact by value, as native ParticipantCopies.copyFacts does.
            // A shared player binding (take == null) is left as it is.
            if (take != null && (to.getArrayDimension() != 0 || to.getType() instanceof SppClass model && model.getType() != null))
                fact = "copyFacts(" + fact + ")";
            properties.add(quote(entry.getKey()) + ": " + fact);
        }
        String initializer = partial ? "{ " + String.join(", ", properties) + " } as Partial<model." + target.getName() + ">"
                : "Object.assign(model.read" + target.getName() + "({}), { " + String.join(", ", properties) + " })";
        var project = new StringBuilder("const $target = ").append(initializer).append("; ");
        if (take != null && !take.valueExpressions().isEmpty()) {
            var calculation = new TsExpressions(take.valueExpressionContext(),
                    Map.of("$sppTakeSource", "$source", "$sppTakeTarget", "$target"));
            for (var entry : take.valueExpressions().entrySet()) {
                var fact = target.getField(entry.getKey());
                if (fact == null) throw unsupported("unresolved calculated take fact " + entry.getKey());
                project.append("$target.").append(fact.getName()).append(" = ")
                        .append(calculation.initialValue(fact, entry.getValue())).append("; ");
            }
        }
        project.append("return $target;");
        if (field.getArrayDimension() == 1) {
            String items = constructedCollection ? expression : "(" + expression + " ?? [])";
            return items + ".map(($source) => { " + project + " })";
        }
        return "(($source) => { if ($source == null) return null; " + project + " })(" + expression + ")";
    }

    /** A quotient assigned straight to a declared-rounding field is divided once, at the field scale. */
    private String assignedDecimal(SppLocalVar field, IExpression right) throws CompilationException {
        IExpression base = right;
        while (base instanceof OperationExpression paren && "(".equals(paren.getOperation().getOperator()))
            base = paren.getRight();
        var dimensions = NumericBinding.dimensions(Objects.toString(
                field.getPhysicalNumericSpecification(), field.getDeclaredNumericSpecification()));
        var rounding = field.getDeclaredRoundingMode();
        Integer scale = dimensions == null ? null : rounding == null ? Integer.valueOf(dimensions[1]) : field.getDeclaredNumericScale();
        if (scale != null && rounding != java.math.RoundingMode.UNNECESSARY && base instanceof OperationExpression divide
                && "/".equals(divide.getOperation().getOperator()) && divide.getLeft() != null && !quantity(divide.getRight())) {
            String mode = switch (rounding) {
                case null -> "DecimalValue.ROUND_DOWN";
                case CEILING -> "DecimalValue.ROUND_CEIL";
                default -> "DecimalValue.ROUND_" + rounding.name();
            };
            return "divideRounded(" + decimal(divide.getLeft()) + ", " + decimal(divide.getRight()) + ", " + scale + ", " + mode + ")";
        }
        return decimalType(field) || keepsNull(field) ? decimalAssignmentValue(base, field) : decimal(right);
    }

    /** An optional number field (int?, long?, decimal?): a copy of "no value" stays no value. */
    private static boolean keepsNull(SppLocalVar field) {
        return field instanceof SppField fact && fact.isNullableNumeric() && fact.getArrayDimension() == 0;
    }

    /** Whether the copied expression can be "no value": a null, an optional number field, a chain read of one. */
    private boolean mayBeNull(IExpression expression) throws CompilationException {
        var base = unparenthesized(expression);
        if (base instanceof CalculationFunction function && function.useQualifiedReference) return mayBeNull(function.substitute());
        if (base instanceof ConditionalExpression choice) return mayBeNull(choice.getWhenTrue()) || mayBeNull(choice.getWhenFalse());
        if (base instanceof Literal literal) return "null".equals(literal.getValue());
        if (CollectionChain.nullableNumericRead(base) != null) return true;
        return base instanceof Reference reference && !prefabParameters.contains(reference.getValue())
                && field(reference) instanceof SppField fact && fact.isNullableNumeric();
    }

    private String decimalAssignmentValue(IExpression expression, SppLocalVar target) throws CompilationException {
        var base = unparenthesized(expression);
        if (base instanceof CalculationFunction function && function.useQualifiedReference)
            return decimalAssignmentValue(function.substitute(), target);
        if (base instanceof ConditionalExpression choice)
            return "(" + ruleCondition(choice.getCondition()) + " ? " + decimalAssignmentValue(choice.getWhenTrue(), target)
                    + " : " + decimalAssignmentValue(choice.getWhenFalse(), target) + ")";
        // A required decimal field or local can still be null in the model. Normalize it before integer rounding,
        // including on the ordinary branch of a conditional whose other branch can keep null.
        if (mayBeNull(base)) return keepsNull(target) ? value(base) : decimal(base);
        // An unfiltered selection looks like a decimal reference, but an empty ordinary number reads as zero.
        if (base instanceof CalculationReference ref && ref.projectionField != null && ref.collectionMember != null
                && Set.of("min", "max", "first", "last").contains(ref.collectionMember))
            return decimal(base);
        if (decimalType(target)) {
            if (base instanceof Literal literal && "null".equals(literal.getValue())) return value(base);
            if (base instanceof Reference reference && !prefabParameters.contains(reference.getValue())
                    && decimalType(field(reference))) return value(base);
        }
        return decimal(base);
    }

    private static boolean decimalType(SppLocalVar field) {
        return "BigDecimal".equals(field.getType().getName()) || "decimal".equals(field.getType().getName());
    }

    static String convert(SppLocalVar field, String result) {
        var dimensions = NumericBinding.dimensions(Objects.toString(
                field.getPhysicalNumericSpecification(), field.getDeclaredNumericSpecification()));
        var rounding = field.getDeclaredRoundingMode();
        String mode = switch (rounding) {
            case null -> "DecimalValue.ROUND_DOWN";
            case CEILING -> "DecimalValue.ROUND_CEIL";
            case UNNECESSARY -> "7";
            default -> "DecimalValue.ROUND_" + rounding.name();
        };
        String type = field.getType().getName();
        if (dimensions != null) {
            int scale = rounding == null ? dimensions[1] : field.getDeclaredNumericScale();
            result = "assignDecimal(" + result + ", " + dimensions[0] + ", " + scale + ", " + mode + ")";
        } else if ("int".equals(type) || "long".equals(type)) {
            result = "round(" + result + ", " + field.getDeclaredNumericScale() + ", " + mode + ")";
        }
        return switch (type) {
            case "int" -> "integer(" + result + ", 32)";
            case "long" -> "integer(" + result + ", 64)";
            default -> result;
        };
    }

    static String convertReadKey(SppLocalVar field, String result) {
        return switch (field.getType().getName()) {
            case "int" -> "integer(" + result + ", 32)";
            case "long" -> "integer(" + result + ", 64)";
            default -> convert(field, result);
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

    static String literal(String text) throws CompilationException {
        if (number(text)) return "decimal(" + quote(text) + ")";
        if (text != null && (Set.of("null", "true", "false").contains(text) || text.startsWith("\""))) return text;
        if ("BLANK".equals(text)) return "\"\"";
        throw unsupported("literal " + text);
    }
}
