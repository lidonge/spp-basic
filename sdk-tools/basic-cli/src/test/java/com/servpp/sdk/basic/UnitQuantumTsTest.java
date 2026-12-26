package com.servpp.sdk.basic;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests of quantum updates whose body is more than one transfer, on ts-nest (suites of resources/unit-quantum,
 * native reference {@link UnitQuantumNativeTest}). Without SPP_TS_TEST_DATABASE_URL only the emitted plans and suites
 * are checked; with it (PostgreSQL) the emitted suites run.
 */
public class UnitQuantumTsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static String suite(Path out, String name) throws Exception {
        try (var files = Files.list(out.resolve("test"))) {
            return Files.readString(files.filter(file -> file.getFileName().toString().endsWith("-" + name + "-spptest.test.ts"))
                    .findFirst().orElseThrow());
        }
    }

    private static java.util.TreeMap<String, UnitTechKeyTsTest.Outcome> run(Path out, String suite, String url) throws Exception {
        var results = UnitTechKeyTsTest.run(out, url);
        long passed = results.values().stream().filter(outcome -> outcome.status().equals("passed")).count();
        System.out.println("[unit-quantum ts-nest on PostgreSQL] " + suite + ": " + passed + " passed, "
                + (results.size() - passed) + " failed of " + results.size());
        return results;
    }

    @Test public void everyLegOfTheUpdateIsChecked() throws Exception {
        Path out = UnitQuantumSpringTest.build(temporary, "ts-nest", "quantum-dispatch.spptest");
        String rules = Files.readString(out.resolve("src/rules.ts"));
        // One transfer keeps its single push.
        assertTrue(rules, rules.contains("""
                export function pay(buyer: model.Buyer, merchant: model.Merchant, payment: model.Payment): Array<{ source: string; sourceKey: string; destination: string; destinationKey: string; amount: Decimal }> {
                  const $moves: Array<{ source: string; sourceKey: string; destination: string; destinationKey: string; amount: Decimal }> = [];
                  $moves.push({ source: "Buyer.wallet", sourceKey: String(buyer.membershipNumber), destination: "Merchant.cash", destinationKey: String(merchant.merchantCode), amount: decimal(payment.amount) });
                  if ($moves[0].amount.lt(0)) throw new Rejection("QUANTUM_TRANSFER_INVALID_AMOUNT");
                  if ($moves.length > 0) {
                    const $owners = new Set<string>();
                    checkOpening($owners, "Buyer.wallet", String(buyer.membershipNumber), buyer.wallet);
                    checkOpening($owners, "Merchant.cash", String(merchant.merchantCode), merchant.cash);
                  }
                  return $moves;
                }
                """));
        assertTrue(rules, rules.contains("""
                  } else {
                    {
                      const $amount = decimal(payment.amount);
                      if ($amount.lt(0)) throw new Rejection("QUANTUM_TRANSFER_INVALID_AMOUNT");
                      $moves.push({ source: "Buyer.wallet", sourceKey: String(buyer.membershipNumber), destination: "Merchant.cash", destinationKey: String(merchant.merchantCode), amount: $amount });
                    }
                  }
                """));
        assertTrue(rules, rules.contains("""
                  if ($moves.length > 0) {
                    $moves.push({ source: "Buyer.wallet", sourceKey: String(buyer.membershipNumber), destination: "Partner.cash", destinationKey: String(partner.partnerCode), amount: decimal(0) });
                """));
        assertTrue(rules, rules.contains("for (const $local_each of merchantArray ?? []) {"));
        String dispatch = suite(out, "quantum-dispatch");
        assertTrue(dispatch, dispatch.contains("import { expect, test } from 'vitest';"));
        assertTrue(dispatch, dispatch.contains("expect(plannedTransfer($moves, \"Buyer.points\", \"B-1\", \"Partner.cash\", \"P-1\", decimal(\"2\"))"));
        assertTrue(dispatch, dispatch.contains("expect($moves !== undefined && $moves.length > 0 ? 1 : 0, \"journal count\").toBe(1);"));
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url == null) return;
        var results = run(out, "quantum-dispatch", url);
        assertEquals(results.toString(), UnitQuantumNativeTest.DISPATCH, results.size());
        results.forEach((name, outcome) -> assertEquals(name + ": " + outcome, "passed", outcome.status()));
    }

    @Test public void aLegTheUpdateDidNotMoveFails() throws Exception {
        Path out = UnitQuantumSpringTest.build(temporary, "ts-nest", "quantum-dispatch-wrong.spptest");
        String wrong = suite(out, "quantum-dispatch-wrong");
        assertTrue(wrong, wrong.contains("expect(plannedTransfer($moves, \"Buyer.wallet\", \"B-1\", \"Merchant.cash\", \"M-9\", decimal(\"10\"))"));
        checkGenerated(out, "quantum-dispatch-wrong.spptest");
    }

    @Test public void balancesAndFixtureAssertionsMatchTheJournal() throws Exception {
        String suite = "quantum-balances.spptest";
        checkGenerated(UnitQuantumSpringTest.build(temporary, "ts-nest", suite), suite);
    }

    @Test public void fixtureAssertionsUseTheSamePlan() throws Exception {
        String suite = "quantum-fixtures.spptest";
        checkGenerated(UnitQuantumSpringTest.build(temporary, "ts-nest", suite), suite);
    }

    @Test public void openingBalancesRespectConservation() throws Exception {
        String suite = "quantum-opening.spptest";
        checkGenerated(UnitQuantumSpringTest.build(temporary, "ts-nest", suite), suite);
    }

    @Test public void memberBalancesUseTheMembersOwnKey() throws Exception {
        String suite = "quantum-members.spptest";
        checkGenerated(UnitQuantumSpringTest.build(temporary, "ts-nest", suite), suite);
    }

    @Test public void balancesWithoutCallers() throws Exception {
        String suite = UnitQuantumNativeTest.BALANCES;
        checkGenerated(UnitTechKeySpringTest.build(temporary, UnitQuantumNativeTest.withoutCallers(temporary),
                java.util.List.of("shop"), "ts-nest", java.util.List.of(suite)), suite);
    }

    private static void checkGenerated(Path out, String suite) throws Exception {
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url == null) return;
        var results = run(out, suite, url);
        UnitQuantumNativeTest.checkCases(suite, results.keySet(), false);
        results.forEach((name, outcome) -> {
            assertEquals(name, outcome.message().isEmpty() ? "passed" : "failed", outcome.status());
            UnitQuantumNativeTest.checkFailure(suite, name, outcome.message().isEmpty() ? null : outcome.message(), "ts");
        });
    }

    /** A balance the update moves reads as after the update, as on native: the given value plus its movement. */
    @Test public void aMovedBalanceReadsAfterTheUpdate() throws Exception {
        Path out = UnitQuantumSpringTest.build(temporary, "ts-nest", "quantum-after.spptest");
        String after = suite(out, "quantum-after");
        assertTrue(after, after.contains("$moves, \"Buyer.wallet\", t.participant($p0, \"membershipNumber\"))"));
        String url = System.getenv("SPP_TS_TEST_DATABASE_URL");
        if (url == null) return;
        var results = run(out, "quantum-after", url);
        assertEquals(results.toString(), UnitQuantumNativeTest.AFTER, results.size());
        results.forEach((name, outcome) -> assertEquals(name + ": " + outcome, "passed", outcome.status()));
    }

    /** A quantum constraint stays a limitation. */
    @Test public void aQuantumConstraintStaysALimitation() {
        var failure = assertThrows(Exception.class, () -> UnitQuantumSpringTest.build(temporary, "ts-nest", "quantum-checked.spptest"));
        assertTrue(failure.toString(), failure.toString().contains("quantum statement RequireStatement in payChecked"));
    }

    /** A leg on a created entity and a block-local number are outside the settled statements, as on Spring. */
    @Test public void theShapesOutsideTheSettledStatementsStayLimitations() throws Exception {
        UnitQuantumSpringTest.assertUnsettled(temporary, "ts-nest", "ts-nest does not support the statement CalculationControl in quantum update %s",
                "quantum statement CalculationControl in %s");
    }
}
