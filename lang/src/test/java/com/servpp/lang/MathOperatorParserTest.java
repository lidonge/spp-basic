package com.servpp.lang;

import com.servpp.lang.antlr.AppLexer;
import com.servpp.lang.antlr.AppParser;
import com.servpp.lang.antlr.SppLexer;
import com.servpp.lang.antlr.SppParser;
import com.servpp.lang.general.expr.BusinessCalculationCompiler;
import com.servpp.lang.models.app.expr.CalculationFunction;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.junit.Test;

import static org.junit.Assert.*;

public class MathOperatorParserTest {
    @Test public void bindsPowerBeforeProductsAndUnarySignsAndAssociatesRight() {
        var product = (SppParser.DevMultModeExprContext) parse("-2 ^ 3 ^ 2 * 5");
        var sign = (SppParser.LeftIncDecAndSignExprContext) product.expression(0);
        var power = (SppParser.PowerExprContext) sign.expression();
        assertEquals("2", power.expression(0).getText());
        assertTrue(power.expression(1) instanceof SppParser.PowerExprContext);
        var reciprocal = (SppParser.PowerExprContext) parse("10^-3");
        assertTrue(reciprocal.expression(1) instanceof SppParser.LeftIncDecAndSignExprContext);
        assertEquals("2^3", ((SppParser.DevMultModeExprContext) parse("10 / 2^3")).expression(1).getText());
        assertEquals("2^3", ((SppParser.DevMultModeExprContext) parse("10 % 2^3")).expression(1).getText());
    }

    @Test public void retainsLiteralRootDegreeBeforeDivision() {
        var root = (CalculationFunction) BusinessCalculationCompiler.expression(parse("2 ^ (1 / 12)"));
        assertEquals(".root", root.getName());
        assertEquals("12", root.getArguments().get(1).getExpr());
        assertFalse(BusinessCalculationCompiler.expression(parse("2 ^ (1 / n)")) instanceof CalculationFunction);
        assertFalse(BusinessCalculationCompiler.expression(parse("2 ^ (1 / 12.0)")) instanceof CalculationFunction);
    }

    @Test public void numericPropertiesFollowBareLiteralsAndChain() {
        var result = (CalculationFunction) BusinessCalculationCompiler.expression(parse("2.ln.round(5)"));
        assertEquals(".round", result.getName());
        assertEquals(".ln", ((CalculationFunction) result.getArguments().getFirst()).getName());
        assertEquals("2.", parse("2.").getText());
    }

    @Test public void appGrammarRetainsBitwiseXor() {
        var app = new AppParser(new CommonTokenStream(new AppLexer(CharStreams.fromString("a ^ b | c"))));
        var or = (AppParser.BitOrExprContext) app.expression();
        assertTrue(or.expression(0) instanceof AppParser.BitXorExprContext);
        assertEquals(0, app.getNumberOfSyntaxErrors());
    }

    private static SppParser.ExpressionContext parse(String input) {
        var parser = new SppParser(new CommonTokenStream(new SppLexer(CharStreams.fromString(input))));
        var result = parser.expression();
        assertEquals(0, parser.getNumberOfSyntaxErrors());
        assertEquals(SppParser.EOF, parser.getCurrentToken().getType());
        return result;
    }
}
