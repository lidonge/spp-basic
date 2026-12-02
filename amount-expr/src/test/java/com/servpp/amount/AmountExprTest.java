package com.servpp.amount;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class AmountExprTest {
    private static AmountExpr.Env env(Map<String, String> operands, Map<String, String> params) {
        return new AmountExpr.Env() {
            @Override public BigDecimal operand(String name) { return operands.containsKey(name) ? new BigDecimal(operands.get(name)) : null; }
            @Override public BigDecimal param(String name) { return params.containsKey(name) ? new BigDecimal(params.get(name)) : null; }
        };
    }

    private static String eval(String text, Map<String, String> operands) {
        return AmountExpr.parse(text).evaluate(env(operands, Map.of("rate", "0.25", "cap", "30"))).stripTrailingZeros().toPlainString();
    }

    private static String code(Runnable action) {
        return assertThrows(AmountException.class, action::run).code();
    }

    @Test public void arithmeticIsExactAndPrecedenceHolds() {
        assertEquals("7", eval("1 + 2 * 3", Map.of()));
        assertEquals("0.3", eval("0.1 + 0.2", Map.of()));
        assertEquals("50", eval("$a * 0.5", Map.of("a", "100")));
        assertEquals("-3", eval("-(1 + 2)", Map.of()));
    }

    @Test public void divisionIsExactWhenItTerminatesAndDecimal128Otherwise() {
        assertEquals("0.25", eval("1 / 4", Map.of()));
        assertEquals("0.3333333333333333333333333333333333", eval("1 / 3", Map.of()));
    }

    @Test public void roundingNamesTheModeAndADivisionIsDividedStraightToThePlaces() {
        assertEquals("0.33", eval("roundDown(1 / 3, 2)", Map.of()));
        assertEquals("0.34", eval("roundUp(1 / 3, 2)", Map.of()));
        assertEquals("0.13", eval("roundHalfUp(0.125, 2)", Map.of()));
        assertEquals("0.12", eval("roundHalfEven(0.125, 2)", Map.of()));
        assertEquals("33", eval("floor(100 / 3)", Map.of()));
        assertEquals("34", eval("ceil(100 / 3)", Map.of()));
    }

    @Test public void minMaxAbsConditionalAndComparison() {
        assertEquals("30", eval("min($a * @rate, @cap)", Map.of("a", "200")));
        assertEquals("12.5", eval("min($a * @rate, @cap)", Map.of("a", "50")));
        assertEquals("5", eval("$a >= 10 && $a < 100 ? 5 : 1", Map.of("a", "10")));
        assertEquals("1", eval("$a >= 10 && $a < 100 ? 5 : 1", Map.of("a", "9")));
        assertEquals("2", eval("abs(0 - 2)", Map.of()));
        assertEquals("9", eval("max(3, 9)", Map.of()));
    }

    @Test public void canonicalFormParsesBackToItself() {
        AmountExpr first = AmountExpr.parse("min( $a*0.5 , @cap ) + ($b>3 ? 1 : 2)");
        assertEquals(first.canonical(), AmountExpr.parse(first.canonical()).canonical());
        assertEquals(java.util.Set.of("a", "b"), first.operands());
        assertEquals(java.util.Set.of("cap"), first.params());
    }

    @Test public void rejectionsCarryStableCodes() {
        assertEquals(AmountException.ARITHMETIC, code(() -> eval("1 / 0", Map.of())));
        assertEquals(AmountException.ARITHMETIC, code(() -> eval("roundDown(1 / 0, 2)", Map.of())));
        assertEquals(AmountException.OPERAND_MISSING, code(() -> eval("$zz + 1", Map.of())));
        assertEquals(AmountException.EXPRESSION, code(() -> AmountExpr.parse("1 +")));
        assertEquals(AmountException.EXPRESSION, code(() -> AmountExpr.parse("sin(1)")));
        assertEquals(AmountException.EXPRESSION, code(() -> AmountExpr.parse("1 < 2")));
        assertEquals(AmountException.EXPRESSION, code(() -> AmountExpr.parse("$a ? 1 : 2")));
        assertEquals(AmountException.EXPRESSION, code(() -> AmountExpr.parse("x".repeat(AmountExpr.MAX_LENGTH + 1))));
        assertEquals(AmountException.ARITHMETIC, code(() -> eval("9999999999999999999999999999999999999999 * 9999999999999999999999999999999999999999 * 99999999999999999999999", Map.of())));
    }

    @Test public void resolverAppliesSignScaleAndSelfTransferRules() {
        var op = Map.of("a", "A");
        java.util.function.Function<String, BigDecimal> balances = key -> new BigDecimal("100");
        var half = new AmountResolver.Transfer("A", "B", AmountExpr.parse("$a * 0.5"), op, Map.of());
        var result = AmountResolver.resolve(List.of(half), balances, null, 2);
        assertEquals("50", result.amounts().get(0).toPlainString());
        assertEquals("-50", result.deltas().get("A").toPlainString());
        assertEquals("50", result.deltas().get("B").toPlainString());
        assertEquals(AmountException.INVALID_AMOUNT, code(() -> AmountResolver.resolve(List.of(
                new AmountResolver.Transfer("A", "B", AmountExpr.parse("$a - 150"), op, Map.of())), balances, null, 2)));
        assertEquals(AmountException.SCALE, code(() -> AmountResolver.resolve(List.of(
                new AmountResolver.Transfer("A", "B", AmountExpr.parse("$a / 3"), op, Map.of())), balances, null, 2)));
        assertEquals(AmountException.SELF_TRANSFER, code(() -> AmountResolver.resolve(List.of(
                new AmountResolver.Transfer("A", "A", AmountExpr.parse("1"), op, Map.of())), balances, null, 2)));
        // both read the start balance, not each other's effect
        var twice = AmountResolver.resolve(List.of(half,
                new AmountResolver.Transfer("A", "C", AmountExpr.parse("$a * 0.5"), op, Map.of())), balances, null, 2);
        assertEquals("-100", twice.deltas().get("A").toPlainString());
    }

    @Test public void prefabFunctionsAreContentAddressedAndRefusedWhenUnknown() {
        PrefabArtifact fee = PrefabArtifact.of("fee", 1, List.of("amount", "rate", "floor"),
                "max(roundHalfUp(@amount * @rate, 2), @floor)");
        PrefabArtifact feeV2 = PrefabArtifact.of("fee", 2, List.of("amount", "rate", "floor"),
                "max(roundDown(@amount * @rate, 2), @floor)");
        assertEquals(64, fee.hash().length());
        org.junit.Assert.assertNotEquals(fee.hash(), feeV2.hash());
        assertEquals(fee.hash(), PrefabArtifact.of("fee", 1, List.of("amount", "rate", "floor"),
                "max( roundHalfUp(@amount*@rate, 2), @floor )").hash());
        PrefabRegistry registry = new PrefabRegistry();
        registry.register(fee);
        var op = Map.of("a", "A");
        java.util.function.Function<String, BigDecimal> balances = key -> new BigDecimal("100.5");
        var transfer = new AmountResolver.Transfer("A", "B",
                AmountExpr.parse(fee.reference() + "($a, 0.0175, 1)"), op, Map.of());
        assertEquals("1.76", AmountResolver.resolve(List.of(transfer), balances, registry, 2).amounts().get(0).toPlainString());
        assertEquals(AmountException.FUNCTION_HASH_MISMATCH, code(() -> AmountResolver.resolve(List.of(
                new AmountResolver.Transfer("A", "B", AmountExpr.parse(feeV2.reference() + "($a, 0.0175, 1)"), op, Map.of())),
                balances, registry, 2)));
        assertEquals(AmountException.FUNCTION_UNKNOWN, code(() -> AmountResolver.resolve(List.of(transfer), balances, new PrefabRegistry(), 2)));
        assertEquals(AmountException.EXPRESSION, code(() -> PrefabArtifact.of("bad", 1, List.of("x"), "$balance + @x")));
        assertEquals(AmountException.EXPRESSION, code(() -> PrefabArtifact.of("bad", 1, List.of("x"), "@y")));
    }
}
