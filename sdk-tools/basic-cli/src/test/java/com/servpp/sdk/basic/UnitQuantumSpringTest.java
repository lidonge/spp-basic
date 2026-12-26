package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests of quantum updates whose body is more than one transfer, on spring-mybatis (suites of
 * resources/unit-quantum, native reference {@link UnitQuantumNativeTest}): the plan of the update lists the legs it
 * moves and the emitted test checks each expected transfer against their net movement per balance. With
 * -Dspp.spring.verifyGeneratedProjects=true the emitted projects run on H2.
 */
public class UnitQuantumSpringTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static Path build(TemporaryFolder temporary, String target, String suite) throws Exception {
        return UnitTechKeySpringTest.build(temporary, UnitQuantumNativeTest.fixture(), List.of("shop"), target, List.of(suite));
    }

    private static String file(Path out, String name) throws Exception {
        return Files.readString(out.resolve("src/test/java/com/servpp/generated/shop/" + name + ".java"))
                .replaceAll("\"\\s*\\+\\s*\"", "").replaceAll("\\(\\s+", "(").replaceAll("\\s+", " ");
    }

    private static long tests(Path out, String prefix) throws Exception {
        try (var files = Files.list(out.resolve("src/test/java/com/servpp/generated/shop"))) {
            return files.map(file -> file.getFileName().toString())
                    .filter(name -> name.startsWith(prefix) && name.endsWith("Test.java")).count();
        }
    }

    @Test public void everyLegOfTheUpdateIsChecked() throws Exception {
        Path out = build(temporary, "spring-mybatis", "quantum-dispatch.spptest");
        assertEquals(UnitQuantumNativeTest.DISPATCH, tests(out, "QuantumDispatch"));
        // One transfer keeps its single move.
        String pay = file(out, "PayUnitRules");
        assertTrue(pay, pay.contains("static Move pay(Buyer buyer, Merchant merchant, Payment payment) { return new Move("));
        String split = file(out, "PaySplitUnitRules");
        assertTrue(split, split.contains("static List<Move> paySplit("));
        assertTrue(split, split.contains("if (sppAmount.signum() < 0) throw new BusinessException(\"QUANTUM_TRANSFER_INVALID_AMOUNT\");"));
        String either = file(out, "PayEitherUnitRules");
        assertTrue(either, either.contains("} else {"));
        String both = file(out, "QuantumDispatchTwoTransfersMoveBothLegsInOneCommandTest");
        assertTrue(both, both.contains("assertTrue(PaySplitUnitRules.moved(moves, \"Buyer.points\", \"B-1\", \"Partner.cash\", \"P-1\", new BigDecimal(\"2\")),"));
        assertTrue(both, both.contains("assertEquals(1L, moves == null || moves.isEmpty() ? 0L : 1L);"));
        if (!Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) return;
        var results = UnitTechKeySpringTest.verify(out);
        assertEquals(results.toString(), UnitQuantumNativeTest.DISPATCH, results.size());
        results.forEach((name, outcome) -> assertEquals(name + ": " + outcome, 0, outcome.failures() + outcome.errors()));
    }

    @Test public void aLegTheUpdateDidNotMoveFails() throws Exception {
        Path out = build(temporary, "spring-mybatis", "quantum-dispatch-wrong.spptest");
        assertEquals(UnitQuantumNativeTest.WRONG, tests(out, "QuantumDispatchWrong"));
        if (!Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) return;
        var results = UnitTechKeySpringTest.verify(out);
        assertEquals(results.toString(), UnitQuantumNativeTest.WRONG, results.size());
        results.forEach((name, outcome) -> {
            assertEquals(name + ": " + outcome, 1, outcome.failures());
            assertEquals(name + ": " + outcome, 0, outcome.errors());
        });
    }

    @Test public void aMovedBalanceReadsAfterTheUpdate() throws Exception {
        Path out = build(temporary, "spring-mybatis", "quantum-after.spptest");
        String after = file(out, "QuantumAfterMovedBalancesReadAfterTheUpdateTest");
        assertTrue(after, after.contains("unitAfter(unitValue(argument1, \"/cash\"), PaySplitUnitRules.net(moves, \"Merchant.cash\"))"));
        assertTrue("a fact the update does not move reads as given", after.contains("compare(unitValue(argument1, \"/name\"),"));
        if (!Boolean.getBoolean("spp.spring.verifyGeneratedProjects")) return;
        var results = UnitTechKeySpringTest.verify(out);
        assertEquals(results.toString(), UnitQuantumNativeTest.AFTER, results.size());
        results.forEach((name, outcome) -> assertEquals(name + ": " + outcome, 0, outcome.failures() + outcome.errors()));
    }

    /** A quantum constraint stays outside unit dispatch: it reads balances after the transfers. */
    @Test public void aQuantumConstraintStaysALimitation() {
        var failure = assertThrows(Exception.class, () -> build(temporary, "spring-mybatis", "quantum-checked.spptest"));
        assertTrue(failure.toString(), failure.toString().contains("unit dispatch for payChecked"));
    }

    /**
     * A leg on a created entity and a block-local number are outside the settled statements: the scenarios that call
     * them do not build, and without those scenarios their unit tests still report no unit dispatch.
     */
    @Test public void theShapesOutsideTheSettledStatementsStayLimitations() throws Exception {
        assertUnsettled(temporary, "spring-mybatis", "spring-mybatis does not support the statement CalculationControl in quantum update %s",
                "unit dispatch for %s");
    }

    static void assertUnsettled(TemporaryFolder temporary, String target, String production, String unit) throws Exception {
        var scenario = assertThrows(Exception.class, () -> UnitTechKeySpringTest.build(temporary,
                UnitQuantumNativeTest.unsettled(), List.of("shop"), target, List.of("quantum-bound.spptest")));
        assertTrue(scenario.toString(), scenario.toString().contains(production.formatted("payBound"))
                || scenario.toString().contains(production.formatted("payHalf")));
        // Without the scenarios that call them, the unit test itself reports the shape.
        Path source = temporary.newFolder().toPath();
        Files.createDirectories(source.resolve("shop"));
        try (var files = Files.list(UnitQuantumNativeTest.unsettled().resolve("shop"))) {
            for (Path file : files.toList()) {
                String text = Files.readString(file);
                if (file.toString().endsWith(".spp")) text = text.replaceAll("(?m)^Scenario checkout.*\\R", "");
                if (file.toString().endsWith(".app")) text = text.replace(" checkoutBound; checkoutHalf;", "");
                Files.writeString(source.resolve("shop").resolve(file.getFileName()), text);
            }
        }
        for (var limited : List.of(List.of("quantum-bound.spptest", "payBound"), List.of("quantum-local.spptest", "payHalf"))) {
            Files.copy(UnitQuantumNativeTest.unsettled().resolve(limited.get(0)), source.resolve(limited.get(0)),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            var dispatch = assertThrows(Exception.class, () -> UnitTechKeySpringTest.build(temporary, source, List.of("shop"),
                    target, List.of(limited.get(0))));
            assertTrue(dispatch.toString(), dispatch.toString().contains(unit.formatted(limited.get(1))));
        }
    }
}
