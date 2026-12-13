package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.Assume;
import org.junit.Test;

/**
 * Fault paths of the batched conditional writes of {@link JdbcQuantumJournalStore#upsertValues} on PostgreSQL
 * ({@code -Dspp.test.postgres.url=jdbc:postgresql://host:port/db}; skipped without it, never H2). Every case runs twice on
 * fresh tables with the same seed: once batched, once with the batching switched off (one statement per leg), and the
 * outcome (success, or the rejection and its details), every final balance and the journal size must be equal.
 * A rejected settle must leave every balance as seeded.
 */
public class QuantumBatchedSettleFaultPostgresTest {
    /** One leg: position, before-value, delta, minimum (null = none). */
    private record Leg(String object, String before, String delta, String min) {
        Leg(String object, String before, String delta) { this(object, before, delta, null); }
    }

    private static org.postgresql.ds.PGSimpleDataSource source() {
        String url = System.getProperty("spp.test.postgres.url");
        Assume.assumeNotNull(url);
        var source = new org.postgresql.ds.PGSimpleDataSource();
        source.setUrl(url);
        source.setUser(System.getProperty("spp.test.postgres.user", "postgres"));
        source.setPassword(System.getProperty("spp.test.postgres.password", "postgres"));
        return source;
    }

    private record Outcome(String result, Map<String, String> balances, int journal) { }

    private Outcome run(boolean batched, String storage, Map<String, String> seed, List<Leg> legs, int[] statements) {
        String suffix = Long.toString(System.nanoTime(), 36) + (batched ? "b" : "p");
        var store = new JdbcQuantumJournalStore(source(), "qj_bs_" + suffix, "qv_bs_" + suffix, storage);
        store.batchedSettle = batched;
        seed.forEach((object, value) -> store.seedCurrentValue("g", "Account.amount", object, new BigDecimal(value)));
        var boundary = new QuantumEntanglementBoundary("movement", List.of("records"));
        for (Leg leg : legs) {
            BigDecimal before = new BigDecimal(leg.before), delta = new BigDecimal(leg.delta);
            boundary.addRecord(new QuantumConservationRecord("g", "Account.amount", leg.object, before, delta, before.add(delta),
                    leg.min == null ? null : new BigDecimal(leg.min), null));
        }
        boundary.validateConservation();
        boundary.markCommitted();
        String result;
        try {
            store.append(new TransactionContext(Map.of("records", TransactionMode.QUANTUM)), boundary);
            result = "OK";
        } catch (QuantumBoundRejection rejected) {
            result = "REJECTED " + rejected.getFailureCode() + " " + rejected.getFailureReason();
        } catch (RuntimeException failure) {
            result = failure.getClass().getSimpleName() + " " + failure.getMessage();
        }
        var balances = new TreeMap<String, String>();
        for (Leg leg : legs)
            balances.put(leg.object, store.findCurrentValue("Account.amount", leg.object).map(v -> v.stripTrailingZeros().toPlainString()).orElse("absent"));
        statements[0] = store.batchedStatements.get();
        return new Outcome(result, balances, store.findAll().size());
    }

    /** Both paths give the same outcome; returns it. */
    private Outcome same(String name, Map<String, String> seed, List<Leg> legs, boolean expectBatchStatement) {
        for (String storage : new String[] { "decimal", "text" }) {
            int[] batchedStatements = new int[1], perLegStatements = new int[1];
            Outcome batched = run(true, storage, seed, legs, batchedStatements), perLeg = run(false, storage, seed, legs, perLegStatements);
            assertEquals(name + " (" + storage + ") outcome", perLeg, batched);
            assertEquals(name + " (" + storage + ") per-leg path sends no run statement", 0, perLegStatements[0]);
            if (expectBatchStatement) assertTrue(name + " (" + storage + ") batched path used", batchedStatements[0] > 0);
            if (!batched.result.equals("OK")) seed.forEach((object, value) -> {
                if (legs.stream().anyMatch(l -> l.object.equals(object)))
                    assertEquals(name + " (" + storage + ") no partial movement of " + object, new BigDecimal(value).stripTrailingZeros().toPlainString(), batched.balances.get(object));
            });
            // Conservation: the settled balances of the legs' positions change by exactly the legs' deltas, or not at all.
            BigDecimal moved = BigDecimal.ZERO;
            for (var entry : batched.balances.entrySet()) {
                if ("absent".equals(entry.getValue())) continue;
                moved = moved.add(new BigDecimal(entry.getValue())).subtract(new BigDecimal(seed.getOrDefault(entry.getKey(), "0")));
            }
            assertEquals(name + " (" + storage + ") conservation", 0, moved.signum());
            if (storage.equals("text")) continue;
        }
        int[] ignored = new int[1];
        return run(true, "decimal", seed, legs, ignored);
    }

    private static final Map<String, String> SEED = Map.of("D0", "100", "D1", "100", "D2", "100", "D3", "100", "C", "0");

    @Test public void boundRejectionOnFirstLegOfARun() {
        var seed = new java.util.HashMap<>(SEED); seed.put("D0", "5");
        var outcome = same("first", seed, List.of(new Leg("D0", "5", "-10", "0"), new Leg("D1", "100", "-10", "0"),
                new Leg("D2", "100", "-10", "0"), new Leg("C", "0", "30")), true);
        assertTrue(outcome.result.startsWith("REJECTED QUANTUM_BOUND_REJECTED"));
    }

    @Test public void boundRejectionOnAMiddleLegOfARun() {
        var seed = new java.util.HashMap<>(SEED); seed.put("D2", "5");
        var outcome = same("middle", seed, List.of(new Leg("D0", "100", "-10", "0"), new Leg("D1", "100", "-10", "0"),
                new Leg("D2", "5", "-10", "0"), new Leg("D3", "100", "-10", "0"), new Leg("C", "0", "40")), true);
        assertTrue(outcome.result.startsWith("REJECTED QUANTUM_BOUND_REJECTED"));
    }

    @Test public void boundRejectionOnTheLastLegOfARun() {
        var seed = new java.util.HashMap<>(SEED); seed.put("D3", "5");
        var outcome = same("last", seed, List.of(new Leg("C", "0", "30"), new Leg("D0", "100", "-10", "0"),
                new Leg("D1", "100", "-10", "0"), new Leg("D3", "5", "-10", "0")), true);
        assertTrue(outcome.result.startsWith("REJECTED QUANTUM_BOUND_REJECTED"));
    }

    @Test public void everyLegWithinBoundsSettlesAndMovesAllBalances() {
        var outcome = same("ok", new java.util.HashMap<>(SEED), List.of(new Leg("D0", "100", "-10", "0"), new Leg("D1", "100", "-20", "0"),
                new Leg("D2", "100", "-30", "0"), new Leg("C", "0", "60")), true);
        assertEquals("OK", outcome.result);
        assertEquals("60", outcome.balances.get("C"));
        assertEquals("90", outcome.balances.get("D0"));
    }

    @Test public void wrongBeforeValueMidRunFailsLikeThePerLegPath() {
        var outcome = same("mismatch", new java.util.HashMap<>(SEED), List.of(new Leg("D0", "100", "-10", "0"), new Leg("D1", "77", "-10", "0"),
                new Leg("D2", "100", "-10", "0"), new Leg("C", "0", "30")), true);
        assertTrue(outcome.result, outcome.result.contains("does not match before value"));
    }

    @Test public void absentPositionInsideARunIsDecidedByTheCheckedPathInRecordOrder() {
        var seed = new java.util.HashMap<>(SEED); seed.remove("C");
        var outcome = same("absent", seed, List.of(new Leg("D0", "100", "-10", "0"), new Leg("C", "0", "30"),
                new Leg("D1", "100", "-10", "0"), new Leg("D2", "100", "-10", "0")), true);
        assertEquals("OK", outcome.result);
        assertEquals("30", outcome.balances.get("C"));
    }

    @Test public void absentPositionRejectedByItsBoundIsRejectedLikeThePerLegPath() {
        var seed = new java.util.HashMap<>(SEED); seed.remove("C");
        var outcome = same("absentBound", seed, List.of(new Leg("D0", "100", "10", "0"), new Leg("C", "0", "-10", "0"),
                new Leg("D1", "100", "0", "0")), true);
        assertTrue(outcome.result.startsWith("REJECTED QUANTUM_BOUND_REJECTED"));
        assertEquals("100", outcome.balances.get("D0"));
        assertEquals("absent", outcome.balances.get("C"));
    }

    @Test public void repeatedPositionInOneSettleSplitsTheRunAndKeepsOrder() {
        var outcome = same("repeat", new java.util.HashMap<>(SEED), List.of(new Leg("D0", "100", "-10", "0"), new Leg("D1", "100", "-10", "0"),
                new Leg("D0", "90", "-20", "0"), new Leg("C", "0", "40")), true);
        assertEquals("OK", outcome.result);
        assertEquals("70", outcome.balances.get("D0"));
        assertEquals("40", outcome.balances.get("C"));
    }

    @Test public void repeatedPositionWhoseSecondLegBreaksItsBoundRejectsWithoutPartialMovement() {
        var outcome = same("repeatReject", new java.util.HashMap<>(SEED), List.of(new Leg("D0", "100", "-60", "0"), new Leg("D1", "100", "-10", "0"),
                new Leg("D0", "40", "-50", "0"), new Leg("C", "0", "120")), true);
        assertTrue(outcome.result.startsWith("REJECTED QUANTUM_BOUND_REJECTED"));
        assertEquals("100", outcome.balances.get("D0"));
    }

    @Test public void twoLegSettleIsBatched() {
        same("single", new java.util.HashMap<>(Map.of("D0", "100", "C", "0")), List.of(new Leg("D0", "100", "-10", "0"), new Leg("C", "0", "10")), true);
    }
}
