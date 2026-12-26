package com.servpp.lang.general.expr;

import com.servpp.lang.antlr.SppParser;
import com.servpp.lang.general.app.BracketOperation;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppEnum;
import com.servpp.lang.models.app.expr.*;
import com.servpp.lang.models.app.NumericBinding;
import org.antlr.v4.runtime.Token;
import java.util.List;
import java.util.ArrayList;

/** Builds the same mathematical AST used by APP, directly from the SPP parse tree. */
public final class BusinessCalculationCompiler {
    private BusinessCalculationCompiler() { }

    public static List<IJavaStatement> body(SppParser.CalculationBodyContext ctx, com.servpp.lang.models.SppDomain domain) {
        List<IJavaStatement> statements = new ArrayList<>();
        for (var child : ctx.calculationStatement()) { statements.add(statement(child, domain)); }
        return statements;
    }
    private static IJavaStatement statement(SppParser.CalculationStatementContext ctx, SppDomain domain) {
        IJavaStatement result = parseStatement(ctx, domain);
        domain.recordSource(result, ctx.getStart());
        return result;
    }

    private static IJavaStatement parseStatement(SppParser.CalculationStatementContext ctx, SppDomain domain) {
        String keyword = ctx.getChild(0).getText();
        if (ctx.quantumTransfer() != null) {
            var transfer = ctx.quantumTransfer();
            return new QuantumTransferStatement(reference(transfer.qualifiedName(0).getText()),
                    reference(transfer.qualifiedName(1).getText()), expression(transfer.expression(), domain),
                    sourceLocation(transfer.getStart()));
        }
        if (ctx.atomiccall() != null) {
            var call = ctx.atomiccall();
            if (call.readBinding() != null || call.uniqueModifier() != null)
                throw new IllegalArgumentException(sourceLocation(call.getStart()) + " [data-access] A by read binding is allowed only in scenarios. Read the set with an array query in the scenario and loop in a calculate.");
            if (call.Identifier() == null || call.scenarioBranch() != null || call.quantumBounds() != null || call.transactionBreak() != null)
                throw new IllegalArgumentException(sourceLocation(call.getStart()) + " [service-call] Calculate calls cannot identify, guard, or use breakTransaction or bounds. Call it from the scenario instead.");
            return new CalculationServiceCall(sourceLocation(call.getStart()), call.Identifier().getText(), domain, call.parameters() == null,
                call.parameters() == null ? List.of() : call.parameters().parameter().stream().map(p -> p.getText()).toList());
        }
        if (ctx.calculationBody() != null) {
            CalculationControl block = new CalculationControl(CalculationControl.Kind.BLOCK);
            block.body.addAll(body(ctx.calculationBody(), domain)); return block;
        }
        if (keyword.equals("if") || keyword.equals("for") || keyword.equals("while")) {
            for (var child : ctx.calculationStatement()) {
                if (child.calculationLocal() != null) { throw new IllegalArgumentException("Local declaration requires a block in a control body."); }
            }
        }
        if (keyword.equals("if")) {
            var rule = new CalculationRule(expression(ctx.expression(), domain), List.of(statement(ctx.calculationStatement(0), domain)),
                    ctx.calculationStatement().size() == 2 ? List.of(statement(ctx.calculationStatement(1), domain)) : List.of());
            rule.sourceLocation = sourceLocation(ctx.getStart());
            return rule;
        }
        if (keyword.equals("require")) {
            var condition = expression(ctx.expression(), domain);
            var location = sourceLocation(ctx.rejectionCode().getStart());
            IExpression code;
            try {
                code = expression(ctx.rejectionCode().expression(), domain);
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException(location + " [require-enum] " + invalid.getMessage()
                        + ". Declare an enum member for the rejection code.", invalid);
            }
            var require = new RequireStatement(condition, code);
            require.sourceLocation = location;
            require.sourceText = conditionText(ctx, "require");
            return require;
        }
        if (keyword.equals("check")) {
            var check = new RequireStatement(expression(ctx.expression(), domain), "\"QUANTUM_CONSTRAINT_REJECTED\"")
                    .quantumConstraint(true);
            check.sourceText = conditionText(ctx, "check");
            check.sourceLocation = sourceLocation(ctx.getStart());
            return check;
        }
        if (keyword.equals("while") || keyword.equals("for") || keyword.equals("switch")) {
            boolean each = keyword.equals("for") && ctx.calculationLocal() != null
                    && ctx.children.stream().anyMatch(c -> c.getText().equals(":"));
            CalculationControl control = new CalculationControl(switch (keyword) {
                case "while" -> CalculationControl.Kind.WHILE;
                case "switch" -> CalculationControl.Kind.SWITCH;
                default -> each ? CalculationControl.Kind.EACH : CalculationControl.Kind.FOR;
            });
            control.condition = ctx.expression() == null ? null : expression(ctx.expression(), domain);
            control.sourceLocation = sourceLocation(ctx.getStart());
            if (each) {
                var declaration = local(ctx.calculationLocal(), domain);
                if (declaration.condition != null || !declaration.body.isEmpty()) { throw new IllegalArgumentException("Enhanced for declares exactly one uninitialized variable."); }
                control.local = declaration.local;
            }
            else if (ctx.calculationLocal() != null) { control.init.add(local(ctx.calculationLocal(), domain)); }
            for (var updates : ctx.calculationUpdates()) {
                boolean beforeSemicolon = updates.getStart().getTokenIndex() < ctx.children.stream()
                        .filter(c -> c.getText().equals(";")).map(c -> ((org.antlr.v4.runtime.tree.TerminalNode)c).getSymbol().getTokenIndex())
                        .findFirst().orElse(-1);
                for (var assignment : updates.calculationAssignment()) {
                    (beforeSemicolon ? control.init : control.update).add(assignment(assignment, domain));
                }
            }
            for (var child : ctx.calculationStatement()) { control.body.add(statement(child, domain)); }
            for (var group : ctx.calculationCase()) {
                CalculationControl entry = new CalculationControl(CalculationControl.Kind.CASE);
                entry.condition = group.expression() == null ? null : expression(group.expression(), domain);
                entry.sourceText = group.expression() == null ? "default" : sourceText(group.expression());
                for (var child : group.calculationStatement()) { entry.body.add(statement(child, domain)); }
                domain.recordSource(entry, group.getStart());
                control.body.add(entry);
            }
            return control;
        }
        if (ctx.calculationAssignment() != null && ctx.calculationAssignment().objectLiteral() != null)
            return appendLiteral(ctx.calculationAssignment(), domain);
        if (ctx.calculationAssignment() != null) { return assignmentStatement(ctx.calculationAssignment(), domain); }
        if (ctx.calculationLocal() != null) { return local(ctx.calculationLocal(), domain); }
        return new CalculationControl(keyword.equals("break") ? CalculationControl.Kind.BREAK
                : keyword.equals("continue") ? CalculationControl.Kind.CONTINUE : CalculationControl.Kind.EMPTY);
    }
    /** The filter of {@code coll[f == e && g == e2].one}, or null when the initializer is not a .one terminator. */
    private static SppParser.ArrayExprContext oneTerminator(SppParser.ExpressionContext initializer) {
        return initializer instanceof SppParser.MemberExprContext member && member.Identifier() != null
                && "one".equals(member.Identifier().getText()) && member.expression() instanceof SppParser.ArrayExprContext array
                ? array : null;
    }

    private static void keyTerms(SppParser.ExpressionContext condition, java.util.List<SppParser.ExpressionContext> terms) {
        if (condition instanceof SppParser.LogicAndExprContext both) {
            keyTerms(both.expression(0), terms); keyTerms(both.expression(1), terms);
        } else terms.add(condition);
    }

    private static String simpleName(SppParser.ExpressionContext value) {
        if (value instanceof SppParser.PrimExprContext primary && primary.primaryExpr().primaryExprQualified() != null) {
            String name = primary.primaryExpr().primaryExprQualified().getText();
            if (!name.contains(".") && !name.contains("[")) return name;
        }
        return null;
    }

    /**
     * {@code T x = coll[f == e && g == e2].one;} lowers to the pick control: exactly one element, quantum-endpoint capable,
     * with the key coverage check (PICK_KEY_INCOMPLETE) of the position it chooses.
     */
    private static CalculationControl pick(String typeName, org.antlr.v4.runtime.tree.TerminalNode variable,
                                           SppParser.ArrayExprContext filter, com.servpp.lang.models.SppDomain domain) {
        var type = domain.getSppClass(typeName);
        String location = sourceLocation(variable.getSymbol());
        if (!(type instanceof com.servpp.lang.models.SppClass) || type instanceof com.servpp.lang.models.SppService
                || type.getType() == null || !java.util.Set.of(com.servpp.lang.general.IConstance.CompilationUnitType.role,
                    com.servpp.lang.general.IConstance.CompilationUnitType.entity,
                    com.servpp.lang.general.IConstance.CompilationUnitType.contract,
                    com.servpp.lang.general.IConstance.CompilationUnitType.reference).contains(type.getType())) {
            throw new IllegalArgumentException(location + " [PICK_COLLECTION] .one takes a declared participant type, not " + typeName
                    + ". Run spp-basic explain PICK_COLLECTION.");
        }
        var pick = new CalculationControl(CalculationControl.Kind.PICK);
        pick.sourceLocation = location;
        pick.local = new com.servpp.lang.models.SppLocalVar(type, variable.getText());
        String source = filter.expression(0) instanceof SppParser.PrimExprContext primary
                && primary.primaryExpr().primaryExprQualified() != null ? primary.primaryExpr().primaryExprQualified().getText() : null;
        if (source == null || source.contains("["))
            throw new IllegalArgumentException(location + " [PICK_COLLECTION] .one selects from a participant collection such as slots[kind == k].one, not "
                    + filter.expression(0).getText() + ". Run spp-basic explain PICK_COLLECTION.");
        pick.collectionName = source;
        pick.condition = reference(source);
        var terms = new java.util.ArrayList<SppParser.ExpressionContext>();
        keyTerms(filter.expression(1), terms);
        for (var term : terms) {
            String field = term instanceof SppParser.LogicEqualsExprContext equality && equality.getChild(1).getText().equals("==")
                    ? simpleName(equality.expression(0)) : null;
            if (field == null)
                throw new IllegalArgumentException(location + " [PICK_KEY] .one needs a filter of field == value terms joined by &&, found "
                        + term.getText() + ". Run spp-basic explain PICK_KEY.");
            var equality = (SppParser.LogicEqualsExprContext) term;
            if (field.equals(simpleName(equality.expression(1))))
                throw new IllegalArgumentException(location + " [PICK_KEY] " + field + " == " + field
                        + " compares the element field with itself. Qualify the value, for example slip." + field + ". Run spp-basic explain PICK_KEY.");
            OperationExpression match = new OperationExpression();
            LogicOperation operation = new LogicOperation();
            operation.setOperator("==");
            operation.setType(IOperation.Opers_Type.Double);
            match.setOperation(operation);
            var value = expression(equality.expression(1), domain);
            match.setLeft(reference(CalculationControl.PICK_ELEMENT + "." + field));
            match.setRight(value);
            pick.pickKeys.add(new CalculationControl.PickKey(field, value, match));
        }
        return pick;
    }
    private static CalculationControl local(SppParser.CalculationLocalContext ctx, com.servpp.lang.models.SppDomain domain) {
        String typeName = ctx.getChild(0).getText();
        // T x = coll[...].one: reported as a pick even when T is not a declared type (PICK_COLLECTION)
        for (int c = 0; c + 1 < ctx.getChildCount(); c++) {
            if (ctx.getChild(c).getText().equals("=") && ctx.getChild(c + 1) instanceof SppParser.ExpressionContext init
                    && oneTerminator(init) != null && c >= 1 && ctx.getChild(c - 1) instanceof org.antlr.v4.runtime.tree.TerminalNode variable
                    && ctx.getChildCount() == c + 2 && c == (ctx.numericPrecision() == null ? 2 : 3)) {
                return pick(typeName, variable, oneTerminator(init), domain);
            }
        }
        var type = domain.getSppClass(typeName);
        if (type == null && !NumericBinding.isNumeric(typeName)
                && !java.util.Set.of("boolean", "char", "String").contains(typeName)) {
            throw new IllegalArgumentException("Unknown local variable type " + typeName);
        }
        if (type == null) { type = new com.servpp.lang.models.SppClass(typeName); }
        CalculationControl result = null;
        int firstVariable = ctx.numericPrecision() == null ? 1 : 2;
        int dimensions = ctx.getChild(firstVariable).getText().equals("[") ? 1 : 0;
        for (int i = firstVariable + 2 * dimensions; i < ctx.getChildCount();) {
            var variable = (org.antlr.v4.runtime.tree.TerminalNode) ctx.getChild(i++);
            String name = variable.getText();
            CalculationControl declaration = new CalculationControl(CalculationControl.Kind.LOCAL);
            declaration.sourceLocation = sourceLocation(variable.getSymbol());
            declaration.local = new com.servpp.lang.models.SppLocalVar(type, name);
            declaration.local.setArrayDimension(dimensions);
            if (ctx.numericPrecision() != null)
                declaration.local.setDeclaredNumericSpecification(typeName + ctx.numericPrecision().getText());
            domain.applyCalculationNumericBinding(declaration.local);
            if (i < ctx.getChildCount() && ctx.getChild(i).getText().equals("=")) {
                i++;
                var initializer = (SppParser.ExpressionContext) ctx.getChild(i++);
                var filter = oneTerminator(initializer);
                if (filter != null) {
                    if (result != null || i < ctx.getChildCount() || dimensions != 0 || ctx.numericPrecision() != null)
                        throw new IllegalArgumentException(declaration.sourceLocation + " [PICK_KEY] .one declares one element variable: T x = coll[f == e].one;");
                    return pick(typeName, variable, filter, domain);
                }
                declaration.condition = expression(initializer, domain);
            }
            if (result == null) { result = declaration; } else { result.body.add(declaration); }
            if (i < ctx.getChildCount()) { i++; }
        }
        return result;
    }
    /**
     * xs += {a: x, b: y} is a block that builds the element (new T(), so unlisted fields keep their defaults and
     * quantum fields start at 0), sets the listed fields with ordinary assignments and appends it with xs += element.
     * The validator resolves T from xs, so field names and types are checked by the ordinary assignment rules.
     */
    private static CalculationControl appendLiteral(SppParser.CalculationAssignmentContext ctx, com.servpp.lang.models.SppDomain domain) {
        String name = "$sppNew" + ctx.getStart().getStartIndex();
        String location = sourceLocation(ctx.getStart());
        var block = new CalculationControl(CalculationControl.Kind.BLOCK);
        block.appendTarget = ctx.qualifiedName().getText();
        block.sourceLocation = location;
        var placeholder = new com.servpp.lang.models.SppClass("?");
        var declaration = new CalculationControl(CalculationControl.Kind.LOCAL);
        declaration.sourceLocation = location;
        declaration.local = new com.servpp.lang.models.SppLocalVar(placeholder, name);
        declaration.condition = new ParticipantConstruction(placeholder);
        block.body.add(declaration);
        var seen = new java.util.HashSet<String>();
        for (var field : ctx.objectLiteral().objectField()) {
            String fieldName = field.Identifier().getText();
            if (!seen.add(fieldName))
                throw new IllegalArgumentException(sourceLocation(field.getStart()) + " Field " + fieldName + " appears twice in the object literal.");
            block.literalFields.add(fieldName);
            String fieldLocation = sourceLocation(field.getStart());
            block.body.add(assignBranches(field.expression(), domain,
                    branch -> mappedAssignment(name + "." + fieldName, expression(branch, domain), fieldLocation)));
        }
        AssignOperation append = new AssignOperation();
        append.setAssoc("+");
        append.setType(IOperation.Opers_Type.Double);
        AssignExpression add = new AssignExpression();
        add.setOperation(append);
        add.sourceLocation = location;
        add.setLeft(reference(block.appendTarget));
        add.setRight(reference(name));
        block.body.add(add);
        return block;
    }
    private static boolean isBlank(SppParser.ExpressionContext e) { return unparenthesized(e).getText().equals("BLANK"); }

    /** A ternary with BLANK as a branch (at any depth of nesting): BLANK takes its meaning from the field it is written to. */
    private static boolean blankTernary(SppParser.ExpressionContext e) {
        return unparenthesized(e) instanceof SppParser.QuestionExprContext q
                && (isBlank(q.expression(1)) || isBlank(q.expression(2)) || blankTernary(q.expression(1)) || blankTernary(q.expression(2)));
    }

    /**
     * {@code target = c ? a : BLANK} is {@code if (c) target = a; else target = BLANK;}: the assignment is written once
     * per branch, so each branch is checked and rendered like an ordinary assignment to the target field.
     */
    private static IJavaStatement assignBranches(SppParser.ExpressionContext rhs, SppDomain domain,
                                                 java.util.function.Function<SppParser.ExpressionContext, IJavaStatement> assign) {
        var value = unparenthesized(rhs);
        if (!(value instanceof SppParser.QuestionExprContext q) || !blankTernary(value)) return assign.apply(value);
        var rule = new CalculationRule(expression(q.expression(0), domain),
                List.of(assignBranches(q.expression(1), domain, assign)), List.of(assignBranches(q.expression(2), domain, assign)));
        domain.recordSource(rule, q.getStart());
        rule.sourceLocation = sourceLocation(q.getStart());
        return rule;
    }

    private static AssignExpression assignment(SppParser.CalculationAssignmentContext ctx, SppDomain domain) {
        return assignment(ctx, ctx.expression(), domain);
    }

    private static IJavaStatement assignmentStatement(SppParser.CalculationAssignmentContext ctx, SppDomain domain) {
        if (ctx.expression() != null && ctx.getChild(1).getText().equals("=") && blankTernary(ctx.expression()))
            return assignBranches(ctx.expression(), domain, branch -> {
                var result = assignment(ctx, branch, domain);
                domain.recordSource(result, branch.getStart());
                return result;
            });
        return assignment(ctx, ctx.expression(), domain);
    }

    private static AssignExpression assignment(SppParser.CalculationAssignmentContext ctx, SppParser.ExpressionContext rhs,
                                               com.servpp.lang.models.SppDomain domain) {
        if (ctx.objectLiteral() != null)
            throw new IllegalArgumentException(sourceLocation(ctx.getStart()) + " xs += {...} is a statement of its own, not a loop update.");
        AssignOperation operator = new AssignOperation();
        String text = ctx.getChild(1).getText();
        if (ctx.expression() == null) { text = ctx.getText().contains("++") ? "+=" : "-="; }
        if (!text.equals("=")) { operator.setAssoc(text.substring(0, text.length() - 1)); }
        operator.setType(IOperation.Opers_Type.Double);
        AssignExpression result = new AssignExpression(); result.setOperation(operator);
        result.sourceLocation = sourceLocation(ctx.getStart());
        result.setLeft(reference(ctx.qualifiedName().getText()));
        if (rhs != null) { result.setRight(expression(rhs, domain)); }
        else { Literal one = new Literal(); one.setValue("1"); result.setRight(one); }
        return result;
    }
    private static String conditionText(com.servpp.lang.antlr.SppParser.CalculationStatementContext context, String keyword) {
        return keyword + "(" + sourceText(context.expression()) + ")";
    }

    private static String sourceText(org.antlr.v4.runtime.ParserRuleContext expression) {
        var first = expression.getStart();
        return first.getInputStream().getText(org.antlr.v4.runtime.misc.Interval.of(
                first.getStartIndex(), expression.getStop().getStopIndex())).strip();
    }

    public static String sourceLocation(Token token) {
        return token.getInputStream().getSourceName() + ":" + token.getLine() + ":" + (token.getCharPositionInLine() + 1);
    }
    private static CalculationReference reference(String name) {
        var result = new CalculationReference(); result.setValue(name); return result;
    }

    public static AssignExpression mappedAssignment(String target, IExpression value, String location) {
        var result = new AssignExpression();
        var operator = new AssignOperation();
        operator.setType(IOperation.Opers_Type.Double);
        result.setOperation(operator);
        result.sourceLocation = location;
        result.setLeft(reference(target));
        result.setRight(value);
        return result;
    }

    public static IExpression factReference(String name) { return reference(name); }

    public static IExpression expression(SppParser.ExpressionContext ctx) { return expression(ctx, null); }

    private static EnumValue enumMember(SppEnum enumeration, String memberName) {
        var item = enumeration.getItems().stream().filter(member -> member.getName().equals(memberName))
                .findFirst().orElseThrow(() -> new IllegalArgumentException(
                        "Unknown enum member " + enumeration.getName() + "." + memberName));
        return new EnumValue(enumeration, item);
    }

    private static IExpression enumOrReference(String name, SppDomain domain) {
        String[] parts = name.split("\\.");
        if (domain != null && parts.length == 2 && domain.getSppClass(parts[0]) instanceof SppEnum enumeration) {
            return enumMember(enumeration, parts[1]);
        }
        return reference(name);
    }

    /** Internal names of the string operators; they cannot be written as SPP function names. */
    public static final String TEXT_NUMBER = "#", TEXT_AT = "<i>", TEXT_SLICE = "<i:j>", TEXT_IN = " in";

    /** Internal names of the date operators: {@code n days} (also @months, @years) and {@code d in [a, b]}. */
    public static final String DATE_DAYS = "@days", DATE_MONTHS = "@months", DATE_YEARS = "@years", DATE_IN = "@in";

    /** Date(text) / Date(y, m, d) builds a date; isDate(y, m, d) tests whether y-m-d is a real calendar day. */
    public static final String DATE_OF = "@date", DATE_VALID = "@isDate";

    /** {@code n hours}, {@code n minutes}, {@code n seconds} (DateTime only) and DateTime(text) / DateTime(d). */
    public static final String DATE_HOURS = "@hours", DATE_MINUTES = "@minutes", DATE_SECONDS = "@seconds", DATETIME_OF = "@datetime";

    /** Internal name prefix of {@code period.months}: the value an enum member carries (Enum Period(int months)). */
    public static final String ENUM_VALUE = ".enum.";

    /** {@code s.isBlank} is {@code s == BLANK}: what BLANK matches is decided by the APP read settings of s. */
    private static final String BLANK_MEMBER = "isBlank";

    private static IExpression blankCheck(IExpression subject, SppDomain domain) {
        var equal = new OperationExpression();
        LogicOperation equality = new LogicOperation();
        equality.setOperator("==");
        equality.setType(IOperation.Opers_Type.Double);
        equal.setOperation(equality);
        equal.setLeft(subject);
        equal.setRight(new BlankLiteral(domain));
        var group = new OperationExpression();
        BracketOperation brackets = new BracketOperation();
        brackets.setRightBracket(")");
        brackets.setOperator("(");
        brackets.setType(IOperation.Opers_Type.Left);
        group.setOperation(brackets);
        group.setRight(equal);
        return group;
    }

    private static final java.util.Set<String> NUMERIC_PROPERTIES = java.util.Set.of("abs", "sign", "ln");

    /** Receiver-style members written x.floor, x.ceil, x.copy and x.roundDown(n): the function of the same name. */
    private static final java.util.Set<String> MEMBER_FUNCTIONS = java.util.Set.of("floor", "ceil", "copy");
    private static final java.util.Set<String> MEMBER_ROUNDING = java.util.Set.of("roundDown", "roundUp", "roundHalfUp", "roundHalfEven");

    private static IExpression mathReference(String path, SppDomain domain,
                                             java.util.function.UnaryOperator<String> referenceName) {
        var value = enumOrReference(path, domain);
        if (value instanceof EnumValue) return value;
        String mapped = referenceName.apply(path);
        int dot = path.lastIndexOf('.');
        String member = path.substring(dot + 1);
        CalculationFunction math;
        if (dot < 0 && path.equals("e")) {
            math = new CalculationFunction(".e", List.of());
        } else if (dot >= 0 && NUMERIC_PROPERTIES.contains(member)) {
            math = new CalculationFunction("." + member, List.of(mathReference(path.substring(0, dot), domain, referenceName)));
        } else if (dot >= 0 && MEMBER_FUNCTIONS.contains(member)) {
            math = new CalculationFunction(member, List.of(mathReference(path.substring(0, dot), domain, referenceName)));
        } else if (dot >= 0 && domain != null && domain.isEnumValueField(member)) {
            math = new CalculationFunction(ENUM_VALUE + member, List.of(mathReference(path.substring(0, dot), domain, referenceName)));
        } else if (dot >= 0 && member.equals(BLANK_MEMBER)) {
            return blankCheck(mathReference(path.substring(0, dot), domain, referenceName), domain);
        } else return reference(mapped);
        math.qualifiedReference = reference(mapped);
        return math;
    }

    private static Literal rootDegree(SppParser.ExpressionContext rhs) {
        while (rhs instanceof SppParser.ParenthesesExprContext parentheses) rhs = parentheses.expression();
        if (!(rhs instanceof SppParser.DevMultModeExprContext fraction) || !fraction.getChild(1).getText().equals("/"))
            return null;
        var numerator = integerLiteral(fraction.expression(0));
        var denominator = integerLiteral(fraction.expression(1));
        if (numerator == null || denominator == null || numerator.compareTo(java.math.BigDecimal.ONE) != 0
                || denominator.signum() <= 0) return null;
        var result = new Literal();
        result.setValue(denominator.toPlainString());
        return result;
    }

    private static java.math.BigDecimal integerLiteral(SppParser.ExpressionContext expression) {
        while (expression instanceof SppParser.ParenthesesExprContext parentheses) expression = parentheses.expression();
        if (expression instanceof SppParser.PrimExprContext primary && primary.primaryExpr().primaryExprLiteral() != null
                && primary.primaryExpr().primaryExprLiteral().literal().IntegerLiteral() != null)
            return new java.math.BigDecimal(NumericJavaRenderer.normalizeLiteral(expression.getText()));
        return null;
    }

    private static SppParser.ExpressionContext unparenthesized(SppParser.ExpressionContext e) {
        while (e instanceof SppParser.ParenthesesExprContext p) e = p.expression();
        return e;
    }

    private static Literal nullLiteral() { Literal result = new Literal(); result.setValue("null"); return result; }

    private static IExpression textIndex(SppParser.TextIndexContext ctx, SppDomain domain,
                                         java.util.function.UnaryOperator<String> referenceName, boolean filter) {
        if (ctx.expression() != null) {
            OperationExpression result = new OperationExpression();
            BracketOperation brackets = new BracketOperation(); brackets.setRightBracket(")");
            brackets.setOperator("("); brackets.setType(IOperation.Opers_Type.Left);
            result.setOperation(brackets);
            result.setRight(expression(ctx.expression(), domain, referenceName, false, filter));
            return result;
        }
        if (ctx.primaryExpr() != null) return primary(ctx.primaryExpr(), domain, referenceName, false);
        var operands = ctx.textIndex();
        String operator = ctx.getChild(operands.size() == 1 ? 0 : 1).getText();
        if (operator.equals("#")) {
            return new CalculationFunction(TEXT_NUMBER, List.of(textIndex(operands.get(0), domain, referenceName, filter)));
        }
        if (operator.equals("^") && operands.get(1).expression() != null) {
            var degree = rootDegree(operands.get(1).expression());
            if (degree != null) return new CalculationFunction(".root",
                    List.of(textIndex(operands.get(0), domain, referenceName, filter), degree));
        }
        OperationExpression result = new OperationExpression();
        IOperation operation = new ArithmeticOperation();
        operation.setOperator(operator);
        operation.setType(operands.size() == 1 ? IOperation.Opers_Type.Left : IOperation.Opers_Type.Double);
        result.setOperation(operation);
        if (operands.size() == 2) result.setLeft(textIndex(operands.get(0), domain, referenceName, filter));
        result.setRight(textIndex(operands.get(operands.size() - 1), domain, referenceName, filter));
        return result;
    }

    private static IExpression primary(SppParser.PrimaryExprContext p, SppDomain domain,
                                       java.util.function.UnaryOperator<String> referenceName, boolean pure) {
            if (p.primaryExprQualified() != null) {
                if (p.getText().equals("BLANK")) return new BlankLiteral(domain);
                return mathReference(p.getText(), domain, referenceName);
            }
            if (p.primaryExprLiteral() != null) {
                Literal result = new Literal(); result.setValue(p.getText()); return result;
            }
            if (pure) throw new IllegalArgumentException("Take expressions cannot use calls or participant construction.");
            if (p.participantConstruction() != null) {
                if (domain == null) { throw new IllegalArgumentException("Participant construction is only allowed in calculation bodies."); }
                String name = p.participantConstruction().Identifier().getText();
                var type = domain.getSppClass(name);
                if (!(type instanceof com.servpp.lang.models.SppClass) || type instanceof com.servpp.lang.models.SppService
                        || type.getType() == null || !java.util.Set.of(com.servpp.lang.general.IConstance.CompilationUnitType.role,
                            com.servpp.lang.general.IConstance.CompilationUnitType.entity,
                            com.servpp.lang.general.IConstance.CompilationUnitType.contract,
                            com.servpp.lang.general.IConstance.CompilationUnitType.reference).contains(type.getType())) {
                    throw new IllegalArgumentException("Construct a declared participant type: " + name);
                }
                var construction=p.participantConstruction();
                boolean collection=construction.getChild(2).getText().equals("[");
                return new ParticipantConstruction(type, collection, construction.expression().stream()
                        .map(element -> expression(element,domain)).toList());
            }
            var function = p.calculationFunction();
            String name = function.getChild(0).getText();
            var arguments = function.expression().stream().map(argument -> expression(argument, domain)).toList();
            if (domain != null && domain.getSppClass(name) instanceof SppEnum enumeration) {
                if (arguments.size() != 1) {
                    throw new IllegalArgumentException("Enum " + name + " requires one String argument.");
                }
                return new EnumConstruction(enumeration, arguments.get(0));
            }
            if (name.equals("DateTime")) {
                var instant = new CalculationFunction(DATETIME_OF, arguments);
                instant.sourceLocation = sourceLocation(function.getStart());
                return instant;
            }
            if (name.equals("Date") || name.equals("isDate") && arguments.size() == 3) {
                var date = new CalculationFunction(name.equals("Date") ? DATE_OF : DATE_VALID, arguments);
                date.sourceLocation = sourceLocation(function.getStart());
                checkDateConstruction(date, name);
                return date;
            }
            var call = new CalculationFunction(name, arguments);
            call.sourceLocation = sourceLocation(function.getStart());
            return call;
            }

    private static void checkDateConstruction(CalculationFunction date, String spelling) {
        var args = date.getArguments();
        if (spelling.equals("Date") && args.size() != 1 && args.size() != 3)
            throw new IllegalArgumentException(date.sourceLocation + " [date-literal] Date(...) takes an ISO date text, Date(\"2026-12-10\"), or year, month and day, Date(2026, 12, 10).");
        if (args.size() == 1 && args.get(0) instanceof Literal literal && literal.getValue().startsWith("\"")) {
            String text = literal.getValue().substring(1, literal.getValue().length() - 1);
            if (!text.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))
                throw new IllegalArgumentException(date.sourceLocation + " [date-literal] Date(" + literal.getValue() + ") needs an ISO date yyyy-MM-dd.");
            try { java.time.LocalDate.parse(text); }
            catch (java.time.DateTimeException invalid) {
                throw new IllegalArgumentException(date.sourceLocation + " [date-literal] Date(" + literal.getValue() + ") is not a real calendar day.");
            }
        }
        if (args.size() == 3 && args.stream().allMatch(a -> a instanceof Literal l && l.getValue().matches("[0-9]+"))) {
            try {
                var parts = args.stream().map(a -> Integer.parseInt(((Literal) a).getValue())).toList();
                java.time.LocalDate.of(parts.get(0), parts.get(1), parts.get(2));
            } catch (java.time.DateTimeException | NumberFormatException invalid) {
                if (spelling.equals("Date"))
                    throw new IllegalArgumentException(date.sourceLocation + " [date-literal] Date(" + args.stream().map(a -> ((Literal) a).getValue())
                            .collect(java.util.stream.Collectors.joining(", ")) + ") is not a real calendar day. Test unknown values with isDate(y, m, d).");
            }
        }
    }

    public static IExpression expression(SppParser.ExpressionContext ctx, SppDomain domain) {
        return expression(ctx, domain, java.util.function.UnaryOperator.identity(), false, false);
    }

    public static IExpression pureExpression(SppParser.ExpressionContext ctx, SppDomain domain,
                                             java.util.function.UnaryOperator<String> referenceName) {
        return expression(ctx, domain, referenceName, true, false);
    }

    private static IExpression expression(SppParser.ExpressionContext ctx, SppDomain domain,
                                          java.util.function.UnaryOperator<String> referenceName, boolean pure, boolean filter) {
        if (ctx instanceof SppParser.SubstringExprContext substring) {
            if (pure) throw new IllegalArgumentException("Take expressions cannot use string operators.");
            var receiver = substring.textReceiver();
            IExpression text = receiver.primaryExpr() != null ? primary(receiver.primaryExpr(), domain, referenceName, false)
                    : expression(receiver.expression(), domain, referenceName, false, filter);
            boolean range = substring.children.stream().anyMatch(c -> c.getText().equals(":"));
            IExpression from = null, to = null;
            boolean afterColon = false;
            for (var child : substring.children) {
                if (child.getText().equals(":")) afterColon = true;
                if (child instanceof SppParser.TextIndexContext index) {
                    if (afterColon) to = textIndex(index, domain, referenceName, filter); else from = textIndex(index, domain, referenceName, filter);
                }
            }
            var call = new CalculationFunction(range ? TEXT_SLICE : TEXT_AT, range
                    ? List.of(text, from == null ? nullLiteral() : from, to == null ? nullLiteral() : to) : List.of(text, from));
            call.sourceLocation = sourceLocation(substring.getStart());
            return call;
        }
        if (ctx instanceof SppParser.TextNumberExprContext number) {
            if (pure) throw new IllegalArgumentException("Take expressions cannot use string operators.");
            var call = new CalculationFunction(TEXT_NUMBER, List.of(expression(number.expression(), domain, referenceName, false, filter)));
            call.sourceLocation = sourceLocation(number.getStart());
            return call;
        }
        if (ctx instanceof SppParser.QuantityExprContext quantity) {
            if (pure) throw new IllegalArgumentException("Take expressions cannot use date operators.");
            String unit = quantity.Identifier().getText();
            var call = new CalculationFunction("@" + (unit.endsWith("s") ? unit : unit + "s"),
                    List.of(expression(quantity.expression(), domain, referenceName, false, filter)));
            call.sourceLocation = sourceLocation(quantity.Identifier().getSymbol());
            return call;
        }
        if (ctx instanceof SppParser.RangeExprContext range) {
            throw new IllegalArgumentException(sourceLocation(range.getStart()) + " A range [a, b] is only valid after in: d in [a, b].");
        }
        if (ctx instanceof SppParser.InSetExprContext || ctx instanceof SppParser.NotInSetExprContext) {
            boolean negate = ctx instanceof SppParser.NotInSetExprContext;
            var set = negate ? ((SppParser.NotInSetExprContext) ctx).setLiteral() : ((SppParser.InSetExprContext) ctx).setLiteral();
            var subjectContext = ctx.getRuleContext(SppParser.ExpressionContext.class, 0);
            var wordToken = ((org.antlr.v4.runtime.tree.TerminalNode) ctx.getChild(negate ? 2 : 1)).getSymbol();
            OperationExpression chain = null;
            IExpression firstSubject = null;
            var elements = new java.util.ArrayList<IExpression>();
            for (var element : set.expression()) {
                var equal = new OperationExpression();
                LogicOperation equality = new LogicOperation();
                equality.setOperator("==");
                equality.setType(IOperation.Opers_Type.Double);
                equal.setOperation(equality);
                var subject = expression(subjectContext, domain, referenceName, pure, filter);
                if (firstSubject == null) firstSubject = subject;
                var value = expression(element, domain, referenceName, pure, filter);
                elements.add(value);
                equal.setLeft(subject);
                equal.setRight(value);
                if (chain == null) { chain = equal; continue; }
                var or = new OperationExpression();
                LogicOperation disjunction = new LogicOperation();
                disjunction.setOperator("||");
                disjunction.setType(IOperation.Opers_Type.Double);
                or.setOperation(disjunction);
                or.setLeft(chain);
                or.setRight(equal);
                chain = or;
            }
            chain.setSubject = firstSubject;
            chain.setElements = elements;
            chain.setLocation = sourceLocation(wordToken);
            IExpression result = chain;
            if (elements.size() > 1 || negate) {
                var group = new OperationExpression();
                BracketOperation brackets = new BracketOperation();
                brackets.setRightBracket(")");
                brackets.setOperator("(");
                brackets.setType(IOperation.Opers_Type.Left);
                group.setOperation(brackets);
                group.setRight(chain);
                result = group;
            }
            if (negate) {
                var not = new OperationExpression();
                LogicOperation negation = new LogicOperation();
                negation.setOperator("!");
                negation.setType(IOperation.Opers_Type.Left);
                not.setOperation(negation);
                not.setRight(result);
                result = not;
            }
            return result;
        }
        if (ctx instanceof SppParser.NotInExprContext notIn) {
            IExpression call;
            if (notIn.expression(1) instanceof SppParser.RangeExprContext range) {
                if (pure) throw new IllegalArgumentException("Take expressions cannot use date operators.");
                call = new CalculationFunction(DATE_IN, List.of(expression(notIn.expression(0), domain, referenceName, false, filter),
                        expression(range.expression(0), domain, referenceName, false, filter),
                        expression(range.expression(1), domain, referenceName, false, filter)));
            } else {
                if (pure) throw new IllegalArgumentException("Take expressions cannot use string operators.");
                call = new CalculationFunction(TEXT_IN, List.of(expression(notIn.expression(0), domain, referenceName, false, filter),
                        expression(notIn.expression(1), domain, referenceName, false, filter)));
            }
            ((CalculationFunction) call).sourceLocation = sourceLocation(notIn.Identifier(1).getSymbol());
            var not = new OperationExpression();
            LogicOperation negation = new LogicOperation();
            negation.setOperator("!");
            negation.setType(IOperation.Opers_Type.Left);
            not.setOperation(negation);
            not.setRight(call);
            return not;
        }
        if (ctx instanceof SppParser.InExprContext in && in.expression(1) instanceof SppParser.RangeExprContext range) {
            if (pure) throw new IllegalArgumentException("Take expressions cannot use date operators.");
            var call = new CalculationFunction(DATE_IN, List.of(expression(in.expression(0), domain, referenceName, false, filter),
                    expression(range.expression(0), domain, referenceName, false, filter),
                    expression(range.expression(1), domain, referenceName, false, filter)));
            call.sourceLocation = sourceLocation(in.Identifier().getSymbol());
            return call;
        }
        if (ctx instanceof SppParser.InExprContext in) {
            if (pure) throw new IllegalArgumentException("Take expressions cannot use string operators.");
            var call = new CalculationFunction(TEXT_IN, List.of(expression(in.expression(0), domain, referenceName, false, filter),
                    expression(in.expression(1), domain, referenceName, false, filter)));
            call.sourceLocation = sourceLocation(in.Identifier().getSymbol());
            return call;
        }
        if (ctx instanceof SppParser.PrimExprContext primary) {
            return primary(primary.primaryExpr(), domain, referenceName, pure);
        }
        if (ctx instanceof SppParser.QuestionExprContext conditional) {
            return new ConditionalExpression(expression(conditional.expression(0), domain, referenceName, pure, filter),
                    expression(conditional.expression(1), domain, referenceName, pure, filter),
                    expression(conditional.expression(2), domain, referenceName, pure, filter));
        }
        if (ctx instanceof SppParser.ArrayExprContext array && !pure) {
            return new ArrayExpression(expression(array.expression(0), domain, referenceName, false, filter),
                    expression(array.expression(1), domain, referenceName, false, true), null,
                    "$sppFilter_" + array.getStart().getStartIndex());
        }
        if (ctx instanceof SppParser.AbsoluteExprContext absolute) {
            var call = new CalculationFunction(".abs",
                    List.of(expression(absolute.expression(), domain, referenceName, pure, filter)));
            call.sourceLocation = sourceLocation(absolute.getStart());
            return call;
        }
        if (ctx instanceof SppParser.PowerExprContext power) {
            var degree = rootDegree(power.expression(1));
            if (degree != null) return new CalculationFunction(".root",
                    List.of(expression(power.expression(0), domain, referenceName, pure, filter), degree));
        }
        if (ctx instanceof SppParser.NumericPropertyCallExprContext property) {
            String name = property.Identifier().getText();
            if (MEMBER_ROUNDING.contains(name))
                return new CalculationFunction(name, property.expression().stream().map(BusinessCalculationCompiler::unparenthesized)
                        .map(argument -> expression(argument, domain, referenceName, pure, filter)).toList());
            if (!java.util.Set.of("round", "clamp").contains(name))
                throw new IllegalArgumentException("Unknown numeric property ." + name);
            return new CalculationFunction("." + name, property.expression().stream()
                    .map(argument -> expression(argument, domain, referenceName, pure, filter)).toList());
        }
        if (ctx instanceof SppParser.MemberExprContext member) {
            var name = member.Identifier().getText();
            if (NUMERIC_PROPERTIES.contains(name)) {
                return new CalculationFunction("." + name,
                        List.of(expression(member.expression(), domain, referenceName, pure, filter)));
            }
            if (MEMBER_FUNCTIONS.contains(name))
                return new CalculationFunction(name, List.of(expression(unparenthesized(member.expression()), domain, referenceName, pure, filter)));
            if (name.equals(BLANK_MEMBER))
                return blankCheck(expression(member.expression(), domain, referenceName, pure, filter), domain);
            if (!pure) {
                var source = expression(member.expression(), domain, referenceName, false, filter);
                // days[i].iso where days is an array of an enum with values: the value lookup of the element (the
                // validator falls back to the element field when the elements are participants with a field of that name)
                if (domain != null && domain.isEnumValueField(name) && source instanceof ArrayExpression bracket
                        && bracket.member == null && bracket.condition != null)
                    return new CalculationFunction(ENUM_VALUE + name, List.of(source));
                return new ArrayExpression(source, null, name, null);
            }
        }
        if (filter && ctx instanceof SppParser.AssignExprContext && "=".equals(ctx.getChild(1).getText()))
            throw new IllegalArgumentException(sourceLocation(ctx.getStart()) + " Inside a filter a[...] compare with ==, as everywhere else: " + ctx.getText() + ".");
        boolean filterEquality = false;
        if ((!filterEquality && ctx instanceof SppParser.AssignExprContext) || ctx instanceof SppParser.ArrayExprContext
                || ctx instanceof SppParser.MemberExprContext
                || ctx instanceof SppParser.RightIncDecExprContext || ctx instanceof SppParser.ShiftExprContext
                || ctx instanceof SppParser.BitAndExprContext || ctx instanceof SppParser.BitOrExprContext
                || ctx instanceof SppParser.BitXorExprContext) {
            throw new IllegalArgumentException("Business calculations do not support side effects, indexing or bit operations in expressions: " + ctx.getText());
        }
        OperationExpression result = new OperationExpression();
        var operands = ctx.getRuleContexts(SppParser.ExpressionContext.class);
        String operator;
        IOperation operation;
        if (ctx instanceof SppParser.ParenthesesExprContext) {
            operator = "(";
            BracketOperation brackets = new BracketOperation(); brackets.setRightBracket(")"); operation = brackets;
        } else {
            operator = filterEquality ? "==" : ctx.getChild(operands.size() == 1 ? 0 : 1).getText();
            if (operator.equals("++") || operator.equals("--") || operator.equals("~")) {
                throw new IllegalArgumentException("Unsupported business operator " + operator);
            }
            operation = List.of("+", "-", "*", "/", "%", "^").contains(operator)
                    ? new ArithmeticOperation() : new LogicOperation();
        }
        operation.setOperator(operator);
        operation.setType(operands.size() == 1 ? IOperation.Opers_Type.Left : IOperation.Opers_Type.Double);
        result.setOperation(operation);
        if (OperationExpression.isOrderingOperator(operator)) {
            Token token = ((org.antlr.v4.runtime.tree.TerminalNode) ctx.getChild(1)).getSymbol();
            result.setOperatorLocation(token.getInputStream().getSourceName(), token.getLine(), token.getCharPositionInLine() + 1);
        }
        if (operands.size() == 2) { result.setLeft(expression(operands.get(0), domain, referenceName, pure, filter)); }
        result.setRight(expression(operands.get(operands.size() - 1), domain, referenceName, pure, filter));
        return result;
    }
}
