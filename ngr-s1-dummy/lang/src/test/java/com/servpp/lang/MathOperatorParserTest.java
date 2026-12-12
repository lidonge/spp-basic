package com.servpp.lang;

import com.servpp.lang.antlr.AppLexer;
import com.servpp.lang.antlr.AppParser;
import com.servpp.lang.antlr.SppLexer;
import com.servpp.lang.antlr.SppParser;
import com.servpp.lang.general.expr.BusinessCalculationCompiler;
import com.servpp.lang.models.app.expr.CalculationFunction;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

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

    @Test public void acceptsNumericPostfixOnLiteralsAndGroupedExpressions() {
        assertEquals(".ln", mathProperty("3.ln").getName());
        assertEquals(".round", mathProperty("2.5.round(0)").getName());
        assertEquals(".ln", mathProperty("(a + 5).ln").getName());
        assertEquals(".abs", mathProperty("(x - y).abs").getName());
        var product = (SppParser.DevMultModeExprContext) parse("(1 + r).ln * n");
        assertTrue(product.expression(0) instanceof SppParser.MemberExprContext);
        assertTrue(parse("3.5") instanceof SppParser.PrimExprContext);
        assertTrue(parse("3.") instanceof SppParser.PrimExprContext);
        assertTrue(parse("3.field") instanceof SppParser.MemberExprContext);
        assertTrue(parse("3.字段") instanceof SppParser.MemberExprContext);
        assertTrue(parse("3e2") instanceof SppParser.PrimExprContext);
    }

    @Test public void absoluteBarsBindLikePrimaryExpressions() {
        assertEquals(".abs", mathProperty("|a - b|").getName());
        var sum = (SppParser.PlusMinusExprContext) parse("|a| + |b|");
        assertTrue(sum.expression(0) instanceof SppParser.AbsoluteExprContext);
        assertTrue(sum.expression(1) instanceof SppParser.AbsoluteExprContext);
        var product = (SppParser.DevMultModeExprContext) parse("|x| * 2 ^ 3");
        assertTrue(product.expression(0) instanceof SppParser.AbsoluteExprContext);
        assertTrue(product.expression(1) instanceof SppParser.PowerExprContext);
        var sign = (SppParser.LeftIncDecAndSignExprContext) parse("-|x|");
        assertTrue(sign.expression() instanceof SppParser.AbsoluteExprContext);
        var or = (SppParser.LogicOrExprContext) parse("|a| > 0 || flag");
        assertTrue(or.expression(0) instanceof SppParser.LogicGreatLessExprContext);
        assertTrue(((SppParser.AbsoluteExprContext) parse("|a || b|")).expression()
                instanceof SppParser.LogicOrExprContext);
        var nested = (SppParser.AbsoluteExprContext) parse("| |x| - |y| |");
        assertTrue(nested.expression() instanceof SppParser.PlusMinusExprContext);
        assertEquals(".ln", mathProperty("|x|.ln").getName());
    }

    @Test public void rejectsAdjacentBarsAndBusinessBitwiseOr() {
        for (String expression : List.of("||x||", "| |x||", "| |x|| + 2", "a || ||x||")) {
            var errors = programErrors(expression);
            assertTrue(expression + ": " + errors,
                    errors.stream().anyMatch(error -> error.contains("spaces or use .abs")));
        }
        assertFalse(programErrors("a | b").isEmpty());
        assertFalse(programErrors("a |= b").isEmpty());
    }

    private static CalculationFunction mathProperty(String input) {
        return (CalculationFunction) BusinessCalculationCompiler.expression(parse(input));
    }

    private static List<String> programErrors(String expression) {
        var source = "domain test; Role Value { int x; } atomic calculate run(Value v) { v.x = " + expression + "; }";
        var parser = new SppParser(new CommonTokenStream(new SppLexer(CharStreams.fromString(source))));
        var errors = new ArrayList<String>();
        parser.removeErrorListeners();
        parser.addErrorListener(new BaseErrorListener() {
            @Override public void syntaxError(Recognizer<?, ?> recognizer, Object token, int line, int column,
                                              String message, RecognitionException error) {
                errors.add(message);
            }
        });
        parser.program();
        return errors;
    }

    @Test public void appGrammarRetainsBitwiseXorAndOr() {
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
