package com.servpp.lang.general;

import com.servpp.lang.antlr.SppParser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.TerminalNode;

/**
 * @author lidong@date 2023-11-01@version 1.0
 */
public abstract class BaseHandler implements
        IEntityHandler, IRoleHandler, IAtomicServiceHandler, IScenarioHandler, IActasHandler,IEnumHandler, ICalculationListener {
    @Override public void enterArrayModifiers(SppParser.ArrayModifiersContext ctx) { }
    @Override public void exitArrayModifiers(SppParser.ArrayModifiersContext ctx) { }
    @Override public void enterSppOrdered(SppParser.SppOrderedContext ctx) { }
    @Override public void exitSppOrdered(SppParser.SppOrderedContext ctx) { }
    @Override public void enterRetirement(SppParser.RetirementContext ctx) {
        var domain = getSppDomain();
        if (!(domain.getCurrentClass() instanceof com.servpp.lang.models.SppClass role)
                || role.getType() != CompilationUnitType.role) {
            logSppError(ctx, "retire when is allowed only in a Role.");
            domain.addAppParseError("retire when is allowed only in a Role.");
            return;
        }
        try {
            role.setRetireCondition(com.servpp.lang.general.expr.BusinessCalculationCompiler.pureExpression(
                    ctx.expression(), domain, reference -> domain.getConstants().containsKey(reference)
                            ? reference : "$sppRetire." + reference));
        } catch (IllegalArgumentException failure) {
            logSppError(ctx, failure.getMessage());
            domain.addAppParseError(failure.getMessage());
        }
    }
    @Override public void exitRetirement(SppParser.RetirementContext ctx) { }
    @Override public void enterMemberExpr(SppParser.MemberExprContext ctx) { }
    @Override public void exitMemberExpr(SppParser.MemberExprContext ctx) { }

    @Override public void enterConstantDeclaration(SppParser.ConstantDeclarationContext ctx) {
        String name = ctx.Identifier().getText();
        var type = getSppDomain().getSppClass(null, ctx.primitiveType().getText());
        String literalText = ctx.literal().getText();
        // Digit separators (1_000_000) are source layout only: every later stage reads the plain digits.
        if (ctx.literal().IntegerLiteral() != null || ctx.literal().FloatingPointLiteral() != null) literalText = literalText.replace("_", "");
        if (ctx.constantSign != null) {
            if (ctx.literal().IntegerLiteral() == null && ctx.literal().FloatingPointLiteral() == null)
                logSppError(ctx, "A sign is only allowed before a numeric constant literal.");
            else if (ctx.constantSign.getText().equals("-")) literalText = "-" + literalText;
        }
        var constant = new com.servpp.lang.models.SppConstant(type, name, getSppDomain(), literalText);
        if (getSppDomain().getConstants().putIfAbsent(name, constant) != null)
            logSppError(ctx, "Duplicate business constant " + name);
    }
    @Override public void exitConstantDeclaration(SppParser.ConstantDeclarationContext ctx) { }
    @Override public void enterConstantDate(SppParser.ConstantDateContext ctx) {
        String name = ctx.name.getText();
        String day = ctx.StringLiteral().getText();
        if (ctx.typeWord.getText().equals("DateTime") && ctx.callWord.getText().equals("DateTime")) {
            String problem = com.servpp.lang.general.expr.InstantText.problem(day.substring(1, day.length() - 1));
            if (problem != null) {
                logSppError(ctx, problem.startsWith("SPP_DATE_RANGE")
                        ? problem.replaceFirst("^SPP_DATE_RANGE: ", "SPP_DATE_RANGE: const DateTime " + name + ": ")
                        : "SPP_DATETIME_INVALID: const DateTime " + name + " needs a UTC instant, DateTime(\"2026-12-10T10:00:00Z\"): " + problem);
                return;
            }
            var constant = new com.servpp.lang.models.SppConstant(getSppDomain().getSppClass(null, "DateTime"), name, getSppDomain().getName(), day);
            if (getSppDomain().getConstants().putIfAbsent(name, constant) != null)
                logSppError(ctx, "Duplicate business constant " + name);
            return;
        }
        if (!ctx.typeWord.getText().equals("Date") || !ctx.callWord.getText().equals("Date")) {
            if (ctx.typeWord.getText().startsWith("Date") && ctx.callWord.getText().startsWith("Date")) {
                logSppError(ctx, "const " + ctx.typeWord.getText() + " " + name + " cannot be built with " + ctx.callWord.getText()
                        + "(...): Date and DateTime do not mix. Write const Date X = Date(\"2026-12-31\"); or const DateTime X = DateTime(\"2026-12-10T10:00:00Z\");");
                return;
            }
            logSppError(ctx, "A constant of this type is not supported: write const Date " + name + " = Date(\"2026-12-31\");, or a number, String or boolean literal.");
            return;
        }
        try {
            if (!day.substring(1, day.length() - 1).matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw new java.time.DateTimeException(day);
            java.time.LocalDate.parse(day.substring(1, day.length() - 1));
        } catch (java.time.DateTimeException invalid) {
            logSppError(ctx, "const Date " + name + " needs a real ISO date, Date(\"2026-12-31\"), found " + day + ".");
            return;
        }
        var constant = new com.servpp.lang.models.SppConstant(getSppDomain().getSppClass(null, "Date"), name, getSppDomain().getName(), day);
        if (getSppDomain().getConstants().putIfAbsent(name, constant) != null)
            logSppError(ctx, "Duplicate business constant " + name);
    }
    @Override public void exitConstantDate(SppParser.ConstantDateContext ctx) { }

    /** Records a prefab declaration; the compiler checks it with the rest of the domain (SppDomain.validatePrefabs). */
    @Override public void enterPrefabDeclaration(SppParser.PrefabDeclarationContext ctx) {
        var domain = getSppDomain();
        var parameters = new java.util.ArrayList<com.servpp.lang.models.SppPrefab.Parameter>();
        for (var parameter : ctx.prefabParameter())
            parameters.add(new com.servpp.lang.models.SppPrefab.Parameter(parameter.primitiveType().getText(),
                    parameter.numericPrecision() == null ? null : parameter.numericPrecision().getText(),
                    parameter.Identifier().getText(),
                    com.servpp.lang.general.expr.BusinessCalculationCompiler.sourceLocation(parameter.getStart())));
        var statements = new java.util.ArrayList<com.servpp.lang.models.SppPrefab.Statement>();
        for (var statement : ctx.prefabBody().prefabStatement()) {
            String where = com.servpp.lang.general.expr.BusinessCalculationCompiler.sourceLocation(statement.getStart());
            if (statement.prefabReturn() == null) {
                statements.add(new com.servpp.lang.models.SppPrefab.Statement(false, statement.getStart().getText(), null, where, null));
                continue;
            }
            try {
                statements.add(new com.servpp.lang.models.SppPrefab.Statement(true, "return",
                        com.servpp.lang.general.expr.BusinessCalculationCompiler.expression(statement.expression(), domain), where, null));
            } catch (IllegalArgumentException unsupported) {
                statements.add(new com.servpp.lang.models.SppPrefab.Statement(true, "return", null, where, unsupported.getMessage()));
            }
        }
        var result = ctx.prefabResultType();
        domain.addPrefab(new com.servpp.lang.models.SppPrefab(ctx.Identifier().getText(), result.primitiveType().getText(),
                result.numericPrecision() == null ? null : result.numericPrecision().getText(),
                com.servpp.lang.general.expr.BusinessCalculationCompiler.sourceLocation(ctx.getStart()), parameters, statements));
    }
    @Override public void exitPrefabDeclaration(SppParser.PrefabDeclarationContext ctx) { }

    @Override
    public void exitRole(SppParser.RoleContext ctx) {

    }

    @Override
    public void enterQualifiedName(SppParser.QualifiedNameContext ctx) {

    }

    @Override
    public void exitQualifiedName(SppParser.QualifiedNameContext ctx) {

    }

    @Override
    public void enterProgram(SppParser.ProgramContext ctx) {

    }

    @Override
    public void exitProgram(SppParser.ProgramContext ctx) {

    }

    @Override
    public void enterType(SppParser.TypeContext ctx) {

    }

    @Override
    public void exitType(SppParser.TypeContext ctx) {

    }

    @Override
    public void enterScenarioDeclaration(SppParser.ScenarioDeclarationContext ctx) {

    }

    @Override
    public void enterRoletype(SppParser.RoletypeContext ctx) {

    }

    @Override
    public void exitRoletype(SppParser.RoletypeContext ctx) {

    }

    @Override
    public void enterPrimitiveType(SppParser.PrimitiveTypeContext ctx) {

    }

    @Override
    public void exitPrimitiveType(SppParser.PrimitiveTypeContext ctx) {

    }

    @Override
    public void enterNumberType(SppParser.NumberTypeContext ctx) {

    }

    @Override
    public void exitNumberType(SppParser.NumberTypeContext ctx) {

    }

    @Override
    public void enterQuantumService(SppParser.QuantumServiceContext ctx) {

    }

    @Override
    public void exitQuantumService(SppParser.QuantumServiceContext ctx) {

    }

    // A keyword used as a name is lifted into its parent when parsed (flattenKeyword), so these never fire.
    @Override
    public void enterNameKeyword(SppParser.NameKeywordContext ctx) { }

    @Override
    public void exitNameKeyword(SppParser.NameKeywordContext ctx) { }

    @Override
    public void enterDomainname(SppParser.DomainnameContext ctx) {

    }

    @Override
    public void exitDomainname(SppParser.DomainnameContext ctx) {

    }

    @Override
    public void exitFieldDeclaration(SppParser.FieldDeclarationContext ctx) {

    }

    @Override
    public void enterServicedomain(SppParser.ServicedomainContext ctx) {

    }

    @Override
    public void exitServicedomain(SppParser.ServicedomainContext ctx) {

    }

    @Override
    public void enterRoleBody(SppParser.RoleBodyContext ctx) {

    }

    @Override
    public void exitRoleBody(SppParser.RoleBodyContext ctx) {

    }

    @Override
    public void enterCompilationUnits(SppParser.CompilationUnitsContext ctx) {

    }

    @Override
    public void exitCompilationUnits(SppParser.CompilationUnitsContext ctx) {

    }

    @Override
    public void enterEntityBodyDeclaration(SppParser.EntityBodyDeclarationContext ctx) {

    }

    @Override
    public void exitEntityBodyDeclaration(SppParser.EntityBodyDeclarationContext ctx) {

    }

    @Override
    public void enterCompilationUnit(SppParser.CompilationUnitContext ctx) {

    }

    @Override
    public void exitCompilationUnit(SppParser.CompilationUnitContext ctx) {

    }

    @Override
    public void enterEntitytype(SppParser.EntitytypeContext ctx) {

    }

    @Override
    public void exitEntitytype(SppParser.EntitytypeContext ctx) {

    }

    @Override
    public void exitParameterDeclaration(SppParser.ParameterDeclarationContext ctx) {

    }

    @Override
    public void exitEntity(SppParser.EntityContext ctx) {

    }

    @Override
    public void enterVariableDeclaratorId(SppParser.VariableDeclaratorIdContext ctx) {

    }

    @Override
    public void exitVariableDeclaratorId(SppParser.VariableDeclaratorIdContext ctx) {

    }

    @Override
    public void visitTerminal(TerminalNode terminalNode) {

    }

    @Override
    public void visitErrorNode(ErrorNode errorNode) {

    }

    @Override
    public void enterEveryRule(ParserRuleContext parserRuleContext) {

    }

    @Override
    public void exitEveryRule(ParserRuleContext parserRuleContext) {

    }
}
