package com.servpp.lang.lint;

import com.servpp.lang.antlr.SppParser;
import com.servpp.lang.antlr.SppParser.*;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Domain enum vocabulary and literal counts for executable SPP. */
final class ReviewValues {
    private record Member(String type, String name) {
        String qualified() { return type + "." + name; }
    }

    private final Map<String, Map<String, String>> fields;
    private final Map<String, Map<String, Member>> members = new HashMap<>();
    private final Map<String, String> constants = new HashMap<>();
    private final Map<String, Integer> occurrences = new HashMap<>();
    private final RedundancyLint.Reporter reporter;
    /** Texts T with a numeric text guard in require(...) anywhere in the domain sources: #T is guarded. */
    private final java.util.Set<String> requiredDigital = new java.util.HashSet<>();

    ReviewValues(List<RedundancyLint.Source> sources, RedundancyLint.Reporter reporter) {
        fields = LocalRedundancy.typeMaps(sources);
        this.reporter = reporter;
        Map<String, List<Member>> owners = new HashMap<>();
        for (var source : sources) collectRequiredDigital(source.tree());
        for (var source : sources) {
            if (!(source.tree() instanceof ProgramContext program)) continue;
            for (var unit : program.compilationUnits().compilationUnit()) {
                var constant = unit.constantDeclaration();
                if (constant != null) constants.put(constant.Identifier().getText(), constant.primitiveType().getText());
                var enumeration = unit.enumeration();
                if (enumeration == null) continue;
                String type = enumeration.Identifier().getText();
                var byCode = members.computeIfAbsent(type, unused -> new HashMap<>());
                for (var item : enumeration.enumBody().enumBodyIdentifier()) {
                    var member = new Member(type, item.Identifier().getText());
                    if (item.StringLiteral().isEmpty()) {
                        registerCode(source, member, "\"" + member.name + "\"", item.Identifier().getSymbol(), byCode, owners);
                    } else for (var alias : item.StringLiteral())
                        registerCode(source, member, alias.getText(), alias.getSymbol(), byCode, owners);
                }
            }
        }
    }

    private void registerCode(RedundancyLint.Source source, Member member, String code, Token token,
                              Map<String, Member> byCode, Map<String, List<Member>> owners) {
        byCode.put(code, member);
        var earlier = owners.computeIfAbsent(code, unused -> new ArrayList<>());
        for (var previous : earlier) {
            if (!previous.type.equals(member.type) && !previous.name.equals(member.name)) {
                reporter.warn(source, token, "SPP_DUPLICATE_ENUM_CODE",
                        member.qualified() + " and " + previous.qualified() + " both represent " + code
                                + ". Check whether they describe the same business concept before sharing an enum.");
                break;
            }
        }
        earlier.add(member);
    }

    void checkBody(RedundancyLint.Source source, ServiceDefinitionContext definition, ParserRuleContext body) {
        Map<String, String> variables = new HashMap<>();
        if (definition.parameterDeclarations() != null) {
            for (var parameter : definition.parameterDeclarations().parameterDeclaration()) {
                String type = parameter.roletype() == null
                        ? parameter.type() == null ? null : parameter.type().getText()
                        : parameter.roletype().getText();
                if (type == null) continue;
                String name = com.servpp.lang.ParticipantNames.bindingName(parameter);
                variables.put(name, type);
            }
        }
        checkNode(source, body, variables, body instanceof CalculationBodyContext);
        if (body instanceof CalculationBodyContext) checkUnassigned(source, body, new HashMap<>(), new java.util.HashSet<>());
    }

    private static final java.util.Set<String> NUMERIC_TYPES = java.util.Set.of("short", "int", "long", "float", "double",
            "decimal", "BigDecimal", "BigInteger");

    private static boolean numericType(String type) {
        if (type == null || type.startsWith("quantum") || type.endsWith("[]")) return false;
        int paren = type.indexOf('(');
        return NUMERIC_TYPES.contains(paren < 0 ? type : type.substring(0, paren));
    }

    /**
     * Lint only: a numeric local declared without a value, or a numeric field of a local created with new T(), that is
     * read before any assignment in the text. It then holds 0 (or null for a field of a stored model), which is rarely meant.
     * Any earlier assignment, even one in a branch, counts as an assignment, so the warning never fires on a guarded path.
     */
    private void checkUnassigned(RedundancyLint.Source source, org.antlr.v4.runtime.tree.ParseTree node,
                                 Map<String, String> fresh, java.util.Set<String> pending) {
        if (node instanceof CalculationLocalContext local) {
            String type = local.getChild(0).getText();
            boolean array = local.children.stream().anyMatch(c -> c.getText().equals("["));
            for (int i = 0; i < local.getChildCount(); i++) {
                if (!(local.getChild(i) instanceof org.antlr.v4.runtime.tree.TerminalNode id)
                        || id.getSymbol().getType() != SppParser.Identifier || id == local.getChild(0)) continue;
                // for (T x : xs): the loop assigns x before every pass
                boolean forEach = local.getParent() instanceof CalculationStatementContext loop && loop.getChildCount() > 3
                        && loop.getChild(2) == local && loop.getChild(3).getText().equals(":");
                boolean initialised = i + 1 < local.getChildCount() && local.getChild(i + 1).getText().equals("=");
                String name = id.getText();
                pending.remove(name);
                if (forEach) continue;
                if (initialised) {
                    var value = (ExpressionContext) local.getChild(i + 2);
                    checkUnassigned(source, value, fresh, pending);
                    if (!array && local.primitiveType() == null && value instanceof PrimExprContext primary
                            && primary.primaryExpr().participantConstruction() != null
                            && primary.primaryExpr().participantConstruction().getChildCount() == 4) {
                        fresh.put(name, type);
                        for (var field : fields.getOrDefault(type, Map.of()).entrySet())
                            if (numericType(field.getValue())) pending.add(name + "." + field.getKey());
                    }
                } else if (!array && numericType(type)) pending.add(name);
            }
            return;
        }
        if (node instanceof CalculationAssignmentContext assignment) {
            String target = assignment.qualifiedName().getText();
            boolean plain = assignment.getChild(1).getText().equals("=");
            var rhs = assignment.expression();
            if (rhs != null) checkUnassigned(source, rhs, fresh, pending);
            if (assignment.objectLiteral() != null) checkUnassigned(source, assignment.objectLiteral(), fresh, pending);
            if (!plain && pending.remove(target))
                warnUnassigned(source, assignment.qualifiedName().getStart(), target);
            if (plain) pending.remove(target);
            return;
        }
        if (node instanceof PrimaryExprQualifiedContext qualified && pending.remove(qualified.getText()))
            warnUnassigned(source, qualified.getStart(), qualified.getText());
        for (int i = 0; i < node.getChildCount(); i++) checkUnassigned(source, node.getChild(i), fresh, pending);
    }

    private void warnUnassigned(RedundancyLint.Source source, Token token, String name) {
        reporter.warn(source, token, "SPP_NUMERIC_UNASSIGNED", name + " is read before it is assigned, so it still holds its default "
                + "(0 for a variable, 0 or null for a field). Assign it first, or give the variable a value where it is declared.");
    }

    private void checkNode(RedundancyLint.Source source, ParserRuleContext node, Map<String, String> variables, boolean calculation) {
        if (node instanceof TextNumberExprContext number && !guarded(number))
            reporter.warn(source, number.getStart(), "SPP_TEXT_NUMBER_UNGUARDED", "#" + number.expression().getText()
                    + " fails with SPP_TEXT_NOT_NUMBER when the text is not a number. Guard it with "
                    + "require(" + number.expression().getText() + ".isDigital, <your rejection code>) or an if.");
        if (node instanceof PlusMinusExprContext sum && sum.getChild(1).getText().equals("+")
                && "String".equals(expressionType(sum, variables))) {
            for (var operand : sum.expression()) {
                String type = expressionType(operand, variables);
                if (type.startsWith("BigDecimal") || type.startsWith("decimal"))
                    reporter.warn(source, operand.getStart(), "SPP_TEXT_DECIMAL_CONCAT", operand.getText()
                            + " is a BigDecimal: + uses BigDecimal.toString, which can print exponent notation (1E+3). "
                            + "Format amounts for display in an APP format template.");
            }
        }
        if (node instanceof RejectionCodeContext && !calculation) return;
        if (node instanceof CalculationBodyContext || node instanceof CalculationCaseContext
                || node instanceof CalculationStatementContext && node.getStart().getText().equals("for"))
            variables = new HashMap<>(variables);
        if (node instanceof CalculationLocalContext local) {
            String type = local.getChild(0).getText();
            if (local.children.stream().anyMatch(c -> c.getText().equals("["))) type += "[]";
            for (var id : local.Identifier())
                if (id != local.getChild(0)) variables.put(id.getText(), type);
        } else if (node instanceof PlusMinusExprContext sum && sum.getChild(1).getText().equals("+")
                && "String".equals(expressionType(sum, variables))) {
            reporter.warn(source, ((org.antlr.v4.runtime.tree.TerminalNode) sum.getChild(1)).getSymbol(),
                    "SPP_DISPLAY_CONCAT", "Move String concatenation to an APP format template with named arguments.");
        } else if (node instanceof CalculationAssignmentContext assignment && assignment.getChild(1).getText().equals("+=")
                && ("String".equals(pathType(assignment.qualifiedName().getText(), variables))
                    || "String".equals(expressionType(assignment.expression(), variables)))) {
            reporter.warn(source, ((org.antlr.v4.runtime.tree.TerminalNode) assignment.getChild(1)).getSymbol(),
                    "SPP_DISPLAY_CONCAT", "Move String concatenation to an APP format template with named arguments.");
        } else if (node instanceof LogicEqualsExprContext equals) {
            compare(source, equals.expression(0), equals.expression(1), variables);
            compare(source, equals.expression(1), equals.expression(0), variables);
        } else if (node instanceof CalculationCaseContext arm && arm.expression() != null
                && arm.getParent() instanceof CalculationStatementContext choice) {
            compare(source, choice.expression(), arm.expression(), variables);
        } else if (node instanceof PrimExprContext primary && primary.primaryExpr().primaryExprLiteral() != null) {
            Token token = primary.getStart();
            if (calculation && token.getType() == SppParser.StringLiteral && !blank(token.getText()))
                reporter.warn(source, token, "SPP_INLINE_STRING_LITERAL",
                        "Use an Enum member or a named const for codes and flags. Declare display text in APP.");
            // A unary sign is outside the literal rule in calculations.
            ParserRuleContext operand = primary;
            while (operand.getParent() instanceof ParenthesesExprContext) operand = operand.getParent();
            boolean negative = operand.getParent() instanceof LeftIncDecAndSignExprContext sign && sign.getStart().getText().equals("-");
            count(source, token, (negative ? "-" : "") + token.getText());
        } else if (node instanceof ReadConstantContext value && value.Identifier() == null) {
            Token literal = value.getStop(); // readConstant includes an optional leading minus.
            count(source, literal, value.getText());
        }
        for (int i = 0; i < node.getChildCount(); i++)
            if (node.getChild(i) instanceof ParserRuleContext child) checkNode(source, child, variables, calculation);
    }

    private void collectRequiredDigital(org.antlr.v4.runtime.tree.ParseTree tree) {
        if (tree instanceof CalculationStatementContext statement && statement.getStart().getText().equals("require")
                && statement.expression() != null)
            digitalTexts(statement.expression(), requiredDigital);
        for (int i = 0; tree != null && i < tree.getChildCount(); i++) collectRequiredDigital(tree.getChild(i));
    }

    private static void digitalTexts(org.antlr.v4.runtime.tree.ParseTree tree, java.util.Set<String> into) {
        String text = tree.getText();
        if (tree instanceof ExpressionContext && (text.endsWith(".isDigital") || text.endsWith(".isAsciiDigits")))
            into.add(text.substring(0, text.lastIndexOf('.')));
        for (int i = 0; i < tree.getChildCount(); i++) digitalTexts(tree.getChild(i), into);
    }

    private static boolean mentionsDigital(org.antlr.v4.runtime.tree.ParseTree tree, String text) {
        var found = new java.util.HashSet<String>();
        digitalTexts(tree, found);
        return found.contains(text);
    }

    /** #T is dominated by T.isDigital or T.isAsciiDigits: a require anywhere in the domain, an enclosing if/&&/?: condition, or an earlier require. */
    private boolean guarded(TextNumberExprContext number) {
        String text = number.expression().getText();
        if (requiredDigital.contains(text)) return true;
        ParserRuleContext child = number;
        for (var parent = number.getParent(); parent != null; child = parent, parent = parent.getParent()) {
            if (parent instanceof LogicAndExprContext and && and.expression(1) == child && mentionsDigital(and.expression(0), text)) return true;
            if (parent instanceof QuestionExprContext choice && choice.expression(1) == child && mentionsDigital(choice.expression(0), text)) return true;
            if (parent instanceof CalculationStatementContext statement && statement.getStart().getText().equals("if")
                    && !statement.calculationStatement().isEmpty() && statement.calculationStatement(0) == child
                    && mentionsDigital(statement.expression(), text)) return true;
            if (parent instanceof CalculationBodyContext body) {
                for (var earlier : body.calculationStatement()) {
                    if (earlier == child) break;
                    if (earlier.getStart().getText().equals("require") && earlier.expression() != null && mentionsDigital(earlier.expression(), text))
                        return true;
                }
            }
        }
        return false;
    }

    private String expressionType(ExpressionContext expression, Map<String, String> variables) {
        return switch (expression) {
            case SubstringExprContext substring -> "String";
            case PrimExprContext primary -> {
                var value = primary.primaryExpr();
                if (value.primaryExprQualified() != null)
                    yield pathType(value.primaryExprQualified().qualifiedName().getText(), variables);
                if (value.primaryExprLiteral() != null && value.primaryExprLiteral().literal().StringLiteral() != null)
                    yield "String";
                yield "";
            }
            case ParenthesesExprContext parens -> expressionType(parens.expression(), variables);
            case PlusMinusExprContext sum -> sum.getChild(1).getText().equals("+")
                    && sum.expression().stream().anyMatch(operand -> expressionType(operand, variables).equals("String"))
                    ? "String" : "";
            case QuestionExprContext choice -> choice.expression().subList(1, 3).stream()
                    .anyMatch(operand -> expressionType(operand, variables).equals("String")) ? "String" : "";
            case ArrayExprContext array -> expressionType(array.expression(0), variables).replaceFirst("\\[\\]$", "");
            case null, default -> "";
        };
    }

    private String pathType(String reference, Map<String, String> variables) {
        String[] path = reference.split("\\.");
        String type = variables.get(path[0]);
        if (type == null && path.length == 1) {
            if (constants.containsKey(reference)) return constants.get(reference);
            var candidates = variables.values().stream().map(owner -> fields.getOrDefault(owner, Map.of()).get(reference))
                    .filter(java.util.Objects::nonNull).toList();
            if (candidates.size() == 1) return normalizedType(candidates.getFirst());
        }
        for (int i = 1; i < path.length && type != null; i++)
            type = fields.getOrDefault(type, Map.of()).get(path[i]);
        return type == null ? "" : normalizedType(type);
    }

    private static String normalizedType(String type) {
        return LocalRedundancy.isStringType(type) ? "String" : type;
    }

    private static boolean blank(String literal) {
        String value = literal.substring(1, literal.length() - 1);
        return org.apache.commons.lang3.StringEscapeUtils.unescapeJava(value).isBlank();
    }

    private void compare(RedundancyLint.Source source, ExpressionContext field, ExpressionContext raw,
                         Map<String, String> variables) {
        var left = primary(field);
        var right = primary(raw);
        if (left == null || left.primaryExprQualified() == null || right == null || right.primaryExprLiteral() == null) return;
        var literal = right.primaryExprLiteral().literal().StringLiteral();
        if (literal == null) return;
        var path = left.primaryExprQualified().qualifiedName();
        var names = path.Identifier();
        if (names.size() < 2 || path.getChildCount() != 2 * names.size() - 1) return;
        String type = variables.get(names.get(0).getText());
        for (int i = 1; i < names.size() && type != null; i++)
            type = fields.getOrDefault(type, Map.of()).get(names.get(i).getText());
        if (type == null) return;
        var member = members.getOrDefault(type, Map.of()).get(literal.getText());
        if (member != null) {
            String replacement = raw.getParent() instanceof CalculationCaseContext ? member.name : member.qualified();
            reporter.warn(source, literal.getSymbol(), "SPP_RAW_ENUM_CODE", path.getText() + " has enum type " + type
                    + " and " + literal.getText() + " names " + member.qualified() + ". Compare using " + replacement + ".");
        }
    }

    private static PrimaryExprContext primary(ExpressionContext expression) {
        while (expression instanceof ParenthesesExprContext parens) expression = parens.expression();
        return expression instanceof PrimExprContext primary ? primary.primaryExpr() : null;
    }

    private static final Pattern TRIVIAL_NUMBER = Pattern.compile("-?(?:0+|0*1)(?:\\.0*)?[lLfFdD]?");

    private void count(RedundancyLint.Source source, Token token, String spelling) {
        switch (token.getType()) {
            case SppParser.StringLiteral -> {
                if (spelling.substring(1, spelling.length() - 1).isBlank()) return;
            }
            case SppParser.IntegerLiteral, SppParser.FloatingPointLiteral -> {
                if (TRIVIAL_NUMBER.matcher(spelling).matches()) return;
            }
            case SppParser.CharacterLiteral -> { }
            default -> { return; }
        }
        if (occurrences.merge(spelling, 1, Integer::sum) == 3)
            reporter.warn(source, token, "SPP_REPEATED_LITERAL", spelling + " appears at least three times in business logic. "
                    + "Use a domain constant for occurrences with the same meaning, or a member for enum values.");
    }
}
