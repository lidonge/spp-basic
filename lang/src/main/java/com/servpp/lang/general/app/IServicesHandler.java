package com.servpp.lang.general.app;

import com.servpp.lang.general.NameUtil;
import com.servpp.lang.general.expr.IJavaExprHandler;
import com.servpp.lang.models.ScenarioLoopRules;
import com.servpp.lang.models.SppCompilationUnit;
import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.app.AppService;
import com.servpp.lang.models.app.AppServices;
import com.servpp.lang.models.app.RuleBlock;
import com.servpp.lang.models.app.expr.RequireStatement;
import com.servpp.lang.antlr.AppParser;

import java.util.List;
import java.util.Map;

/**
 * @author lidong@date 2023-11-23@version 1.0
 */
public interface IServicesHandler extends IApplicationHandler, IJavaExprHandler {

    @Override
    default void enterServices(AppParser.ServicesContext ctx) {
        RuleBlock currentRuleBlock = getCurrentRuleBlock();
        currentRuleBlock.setCurrentAnnotatable(currentRuleBlock.getAppServices());
    }

    @Override
    public default void exitServices(AppParser.ServicesContext ctx) {

    }

    @Override
    default void enterService(AppParser.ServiceContext ctx) {
        String name = ctx.getChild(0).getText();
        AppService appService = new AppService();
        appService.setName(name);
        SppCompilationUnit sppClass = getSppDomian().getSppClass(NameUtil.firstToLowerCase(name, false));
        if (sppClass != null && sppClass instanceof SppService) {
            SppService sppService = (SppService) sppClass;
            String err = getCurrentRuleBlock().getAppServices().addService(appService);
            setCurrentContainer(appService);
            if (err != null) {
                logSppError(ctx, err);
                return;
            }
            appService.setSppService(sppService);
            if (sppService.hasBusinessImplementation() && !sppService.isDeclaredQuantumService()) {
                logSppError(ctx, name + " has both SPP and APP implementations.");
                getSppDomian().addAppParseError(name + " has both SPP and APP implementations.");
            } else {
                sppService.setExpressions(appService.getAppExpressions());
                sppService.setJavaStatements(appService.getJavaStatements());
            }
        } else {
            String err = getCurrentRuleBlock().getAppServices().addService(appService);
            setCurrentContainer(appService);
            if (err != null) {
                logSppError(ctx, err);
            }
            logSppError(ctx, name + " is null or not a service.");
        }
    }

    @Override
    default void enterExpressionStatement(AppParser.ExpressionStatementContext ctx) {
    }

    @Override
    default void exitExpressionStatement(AppParser.ExpressionStatementContext ctx) {
        setCurrentContainer(getTheAppService());
    }

    @Override
    default void enterRequireStatement(AppParser.RequireStatementContext ctx) {
        RequireStatement requireStatement = new RequireStatement((String) null);
        var token = ctx.qualifiedName() == null ? ctx.StringLiteral().getSymbol() : ctx.qualifiedName().getStart();
        String path = ctx.qualifiedName() == null ? "" : ctx.qualifiedName().getText();
        var field = getQualifieField(path, getLocalVarMap());
        if (field != null && field.getArrayDimension() == 0 && field.getType() instanceof com.servpp.lang.models.SppEnum) {
            var reference = new com.servpp.lang.models.app.expr.Reference();
            reference.setValue(path);
            reference.setReturnType(field.getType());
            requireStatement = new RequireStatement(null, reference);
        } else {
            String[] parts = path.split("\\.");
            var member = parts.length == 2 && getSppDomian().getSppClass(parts[0]) instanceof com.servpp.lang.models.SppEnum enumeration
                    ? enumeration.getItems().stream().filter(item -> item.getName().equals(parts[1]))
                            .map(item -> new com.servpp.lang.models.app.expr.EnumValue(enumeration, item)).findFirst().orElse(null)
                    : null;
            if (member == null) {
                String diagnostic = getAntlrFile() + ":" + token.getLine() + ":" + (token.getCharPositionInLine() + 1)
                        + " [require-enum] Declare an enum member for the rejection code.";
                if (ctx.StringLiteral() != null) {
                    String literal = ctx.StringLiteral().getText();
                    requireStatement.setMessage(literal);
                    if (ScenarioLoopRules.reservedRejectionLiteral(literal))
                        getSppDomian().addAppParseError(getAntlrFile() + ":" + token.getLine() + ":"
                                + (token.getCharPositionInLine() + 1) + " uses reserved error code " + ScenarioLoopRules.BOUND_EXCEEDED + ".");
                    else getSppDomian().addMigrationDiagnostic("require-enum", diagnostic);
                } else getSppDomian().addAppParseError(diagnostic);
            }
            else requireStatement = new RequireStatement(null, member);
        }
        requireStatement.setParent(getTheAppService());
        setCurrentContainer(requireStatement);
    }

    @Override
    default void exitRequireStatement(AppParser.RequireStatementContext ctx) {
        RequireStatement requireStatement = (RequireStatement) getCurrentContainer();
        setCurrentContainer(getTheAppService());
        getTheAppService().addJavaStatement(requireStatement);
        setCurrentContainer(getTheAppService());
    }

    @Override
    default void enterAssignExpr(AppParser.AssignExprContext ctx) {
        validateWrite(ctx, ctx.expression(0));
        _enterAssignExpr(ctx);
    }
    @Override
    default void exitAssignExpr(AppParser.AssignExprContext ctx){
        _exitAssignExpr(ctx);
    }

    @Override
    default void enterPrimaryExprQualified(AppParser.PrimaryExprQualifiedContext ctx) {
        _enterPrimaryExprQualified(ctx);
    }

    @Override
    default void exitPrimaryExprQualified(AppParser.PrimaryExprQualifiedContext ctx) {
        _exitPrimaryExprQualified(ctx);
    }

    @Override
    default void enterPrimaryExprLiteral(AppParser.PrimaryExprLiteralContext ctx) {
        _enterPrimaryExprLiteral(ctx);
    }

    @Override
    default void exitPrimaryExprLiteral(AppParser.PrimaryExprLiteralContext ctx) {
        _exitPrimaryExprLiteral(ctx);
    }

    @Override
    default void enterRightIncDecExpr(AppParser.RightIncDecExprContext ctx){
        validateWrite(ctx, ctx.expression());
        _enterRightIncDecExpr(ctx);
    }

    @Override
    default void exitRightIncDecExpr(AppParser.RightIncDecExprContext ctx){
        _exitRightIncDecExpr(ctx);
    }

    @Override
    default void enterSubstringExpr(AppParser.SubstringExprContext ctx) {
        throw new IllegalArgumentException("APP expressions do not support s<i:j>; take substrings in an SPP calculation.");
    }

    @Override
    default void exitSubstringExpr(AppParser.SubstringExprContext ctx) { }

    @Override
    default void enterQuantityExpr(AppParser.QuantityExprContext ctx) {
        throw new IllegalArgumentException("APP expressions do not support date quantities (n days); compute dates in an SPP calculation.");
    }

    @Override
    default void exitQuantityExpr(AppParser.QuantityExprContext ctx) { }

    @Override
    default void enterRangeExpr(AppParser.RangeExprContext ctx) {
        throw new IllegalArgumentException("APP expressions do not support [a, b] ranges; test dates in an SPP calculation.");
    }

    @Override
    default void exitRangeExpr(AppParser.RangeExprContext ctx) { }

    @Override
    default void enterInExpr(AppParser.InExprContext ctx) {
        throw new IllegalArgumentException("APP expressions do not support in; test containment in an SPP calculation.");
    }

    @Override
    default void exitInExpr(AppParser.InExprContext ctx) { }

    @Override
    default void enterInSetExpr(AppParser.InSetExprContext ctx) {
        throw new IllegalArgumentException("APP expressions do not support in; test containment in an SPP calculation.");
    }

    @Override
    default void exitInSetExpr(AppParser.InSetExprContext ctx) { }

    @Override
    default void enterNotInSetExpr(AppParser.NotInSetExprContext ctx) {
        throw new IllegalArgumentException("APP expressions do not support in; test containment in an SPP calculation.");
    }

    @Override
    default void exitNotInSetExpr(AppParser.NotInSetExprContext ctx) { }

    @Override
    default void enterNotInExpr(AppParser.NotInExprContext ctx) {
        throw new IllegalArgumentException("APP expressions do not support in; test containment in an SPP calculation.");
    }

    @Override
    default void exitNotInExpr(AppParser.NotInExprContext ctx) { }

    @Override
    default void enterSetLiteral(AppParser.SetLiteralContext ctx) { }

    @Override
    default void exitSetLiteral(AppParser.SetLiteralContext ctx) { }

    @Override
    default void enterTextReceiver(AppParser.TextReceiverContext ctx) { }

    @Override
    default void exitTextReceiver(AppParser.TextReceiverContext ctx) { }

    @Override
    default void enterTextIndex(AppParser.TextIndexContext ctx) { }

    @Override
    default void exitTextIndex(AppParser.TextIndexContext ctx) { }

    @Override
    default void enterTextNumberExpr(AppParser.TextNumberExprContext ctx) {
        throw new IllegalArgumentException("APP expressions do not support #text; convert text to a number in an SPP calculation.");
    }

    @Override
    default void exitTextNumberExpr(AppParser.TextNumberExprContext ctx) { }

    @Override
    default void enterLeftIncDecAndSignExpr(AppParser.LeftIncDecAndSignExprContext ctx){
        if (java.util.Set.of("++", "--").contains(ctx.getChild(0).getText())) validateWrite(ctx, ctx.expression());
        _enterLeftIncDecAndSignExpr(ctx);
    }

    @Override
    default void exitLeftIncDecAndSignExpr(AppParser.LeftIncDecAndSignExprContext ctx){
        _exitLeftIncDecAndSignExpr(ctx);
    }

    @Override
    default void enterBitAndLogicNotExpr(AppParser.BitAndLogicNotExprContext ctx){
        _enterBitAndLogicNotExpr(ctx);
    }

    @Override
    default void exitBitAndLogicNotExpr(AppParser.BitAndLogicNotExprContext ctx) {
        _exitBitAndLogicNotExpr(ctx);
    }

    @Override
    default void enterDevMultModeExpr(AppParser.DevMultModeExprContext ctx) {
        _enterDevMultModeExpr(ctx);
    }

    @Override
    default void exitDevMultModeExpr(AppParser.DevMultModeExprContext ctx) {
        _exitDevMultModeExpr(ctx);
    }

    @Override
    default void enterPlusMinusExpr(AppParser.PlusMinusExprContext ctx) {
        _enterPlusMinusExpr(ctx);
    }

    @Override
    default void exitPlusMinusExpr(AppParser.PlusMinusExprContext ctx) {
        _exitPlusMinusExpr(ctx);
    }

    @Override
    default void enterShiftExpr(AppParser.ShiftExprContext ctx) {
        _enterShiftExpr(ctx);
    }

    @Override
    default void exitShiftExpr(AppParser.ShiftExprContext ctx) {
        _exitShiftExpr(ctx);
    }

    @Override
    default void enterLogicGreatLessExpr(AppParser.LogicGreatLessExprContext ctx) {
        _enterLogicGreatLessExpr(ctx);
    }

    @Override
    default void exitLogicGreatLessExpr(AppParser.LogicGreatLessExprContext ctx) {
        _exitLogicGreatLessExpr(ctx);
    }

    @Override
    default void enterLogicEqualsExpr(AppParser.LogicEqualsExprContext ctx) {
        if ("~=".equals(ctx.getChild(1).getText()))
            throw new IllegalArgumentException("APP expressions do not support ~=; compare text case-insensitively in an SPP calculation.");
        _enterLogicEqualsExpr(ctx);
    }

    @Override
    default void exitLogicEqualsExpr(AppParser.LogicEqualsExprContext ctx) {
        _exitLogicEqualsExpr(ctx);
    }

    @Override
    default void enterBitAndExpr(AppParser.BitAndExprContext ctx) {
        _enterBitAndExpr(ctx);
    }

    @Override
    default void exitBitAndExpr(AppParser.BitAndExprContext ctx) {
        _exitBitAndExpr(ctx);
    }

    @Override
    default void enterBitXorExpr(AppParser.BitXorExprContext ctx) {
        _enterBitXorExpr(ctx);
    }

    @Override
    default void exitBitXorExpr(AppParser.BitXorExprContext ctx) {
        _exitBitXorExpr(ctx);
    }

    @Override
    default void enterBitOrExpr(AppParser.BitOrExprContext ctx) {
        _enterBitOrExpr(ctx);
    }

    @Override
    default void exitBitOrExpr(AppParser.BitOrExprContext ctx) {
        _exitBitOrExpr(ctx);
    }

    @Override
    default void enterLogicAndExpr(AppParser.LogicAndExprContext ctx) {
        _enterLogicAndExpr(ctx);
    }

    @Override
    default void exitLogicAndExpr(AppParser.LogicAndExprContext ctx) {
        _exitLogicAndExpr(ctx);
    }

    @Override
    default void enterLogicOrExpr(AppParser.LogicOrExprContext ctx) {
        _enterLogicOrExpr(ctx);
    }

    @Override
    default void exitLogicOrExpr(AppParser.LogicOrExprContext ctx) {
        _exitLogicOrExpr(ctx);
    }

    @Override
    default void enterQuestionExpr(AppParser.QuestionExprContext ctx) {
        _enterQuestionExpr(ctx);
    }

    @Override
    default void exitQuestionExpr(AppParser.QuestionExprContext ctx) {
        _exitQuestionExpr(ctx);
    }

    @Override
    default void enterParenthesesExpr(AppParser.ParenthesesExprContext ctx) {
        _enterParenthesesExpr(ctx);
    }

    @Override
    default void exitParenthesesExpr(AppParser.ParenthesesExprContext ctx) {
        _exitParenthesesExpr(ctx);
    }

    @Override
    default void enterArrayExpr(AppParser.ArrayExprContext ctx) {
        _enterArrayExpr(ctx);
    }

    @Override
    default void exitArrayExpr(AppParser.ArrayExprContext ctx) {
        _exitArrayExpr(ctx);
    }

    private void validateWrite(org.antlr.v4.runtime.ParserRuleContext ctx, AppParser.ExpressionContext target) {
        while (target instanceof AppParser.ParenthesesExprContext parentheses) target = parentheses.expression();
        String path = target.getText();
        if (getQualifieField(path, getLocalVarMap()) instanceof com.servpp.lang.models.SppField field && field.isQuantum()) {
            var token = ctx.getStart();
            getSppDomian().addMigrationDiagnostic("P0-a", getAntlrFile() + ":" + token.getLine() + ":" + (token.getCharPositionInLine() + 1)
                    + " [P0-a] Move the quantum update into SPP and use a -> b : x.");
        }
    }

    private AppService getTheAppService() {
        AppServices appServices = getCurrentRuleBlock().getAppServices();
        List<AppService> appServiceList = appServices.getAppServiceList();
        AppService appService = getLastElement(appServiceList);
        return appService;
    }

    @Override
    default Map<String, ? extends SppLocalVar> getLocalVarMap(){
        AppService appService = getTheAppService();
        if (appService.getSppService() == null) {
            return Map.of();
        }
        return appService.getSppService().getServiceBody().getSppLocalVarHashMap();
    }
}
