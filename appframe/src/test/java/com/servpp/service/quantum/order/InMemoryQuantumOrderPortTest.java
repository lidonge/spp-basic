package com.servpp.service.quantum.order;

import org.junit.Before;
import org.junit.Test;

import java.math.BigDecimal;

import static org.junit.Assert.*;

/** The reference order engine used by the examples: matching, fees, conservation and rollback. */
public class InMemoryQuantumOrderPortTest {
    private static final OrderCommand.Space SPACE = new OrderCommand.Space("GBP_USD", "USD", "GBP", d("0.01"), d("0.01"));
    private static final OrderCommand.Bounds NO_LIMIT = new OrderCommand.Bounds(null, null);
    private int sequence;
    private InMemoryQuantumOrderPort port;

    private static BigDecimal d(String value) { return new BigDecimal(value); }

    @Before public void accounts() {
        port = new InMemoryQuantumOrderPort();
        port.open("alice-gbp", "alice", "GBP", d("7000")); port.open("alice-usd", "alice", "USD", d("0"));
        port.open("bob-gbp", "bob", "GBP", d("0")); port.open("bob-usd", "bob", "USD", d("10000"));
    }

    private OrderResult limit(String who, boolean buy, String qty, String price, String tif) { return limit(who, buy, qty, price, tif, NO_LIMIT); }

    private OrderResult limit(String who, boolean buy, String qty, String price, String tif, OrderCommand.Bounds bound) {
        var pay = new OrderCommand.Position(who + (buy ? "-usd" : "-gbp"), who, buy ? "USD" : "GBP");
        var receive = new OrderCommand.Position(who + (buy ? "-gbp" : "-usd"), who, buy ? "GBP" : "USD");
        return port.submit(new OrderCommand.Limit("units", "k" + sequence++, SPACE, pay, receive, bound, d(qty), d(price), tif, d("0.0005"), d("0.001")));
    }

    private static String code(Runnable action) {
        try { action.run(); } catch (OrderRejectedException rejected) { return rejected.code(); }
        return null;
    }

    @Test public void aRestingSellIsTakenAtTheMakerPriceWithFeesOnTheReceivedAsset() {
        var rested = limit("alice", false, "5000", "1.25", "GTC");
        assertEquals(OrderResult.Status.NEW, rested.status());
        assertEquals(0, d("2000").compareTo(port.balance("alice-gbp")));
        var taken = limit("bob", true, "5000", "1.30", "GTC");
        assertEquals(OrderResult.Status.FILLED, taken.status());
        var fill = taken.fills().get(0);
        assertEquals(0, d("1.25").compareTo(fill.price()));
        assertEquals(0, d("6250").compareTo(fill.amount()));
        assertEquals(0, d("5").compareTo(fill.fee()));
        assertEquals("GBP", fill.feeAsset());
        assertEquals(0, d("3750").compareTo(port.balance("bob-usd")));
        assertEquals(0, d("4995").compareTo(port.balance("bob-gbp")));
        assertEquals(0, d("6246.875").compareTo(port.balance("alice-usd")));
        assertEquals(0, d("17000").compareTo(port.total("USD").add(d("7000"))));
        assertEquals(0, d("7000").compareTo(port.total("GBP")));
        assertFalse(port.isOpen(rested.orderId()));
    }

    @Test public void aPartialTakerRestsItsRemainderAndTheEscrowIsConserved() {
        limit("alice", false, "2000", "1.20", "GTC");
        limit("alice", false, "1000", "1.25", "GTC");
        var result = limit("bob", true, "5000", "1.25", "GTC");
        assertEquals(OrderResult.Status.PARTIALLY_FILLED, result.status());
        assertEquals(2, result.fills().size());
        assertEquals(0, d("2000").compareTo(result.remaining()));
        assertEquals(0, d("2500").compareTo(port.escrow("USD")));
        assertEquals(0, d("3650").compareTo(d("10000").subtract(port.balance("bob-usd")).subtract(port.escrow("USD"))));
        assertEquals(0, d("10000").compareTo(port.total("USD")));
        assertEquals(0, d("7000").compareTo(port.total("GBP")));
    }

    @Test public void iocLeavesNothingRestingAndSelfTradeCancelsTheNewestOrder() {
        assertEquals(OrderResult.Status.CANCELED, limit("bob", true, "10", "1.00", "IOC").status());
        assertEquals(0, port.escrow("USD").signum());
        limit("alice", false, "100", "1.00", "GTC");
        port.open("alice-usd2", "alice", "USD", d("1000"));
        var own = port.submit(new OrderCommand.Limit("units", "own", SPACE, new OrderCommand.Position("alice-usd2", "alice", "USD"),
                new OrderCommand.Position("alice-gbp", "alice", "GBP"), NO_LIMIT, d("10"), d("1.00"), "GTC", d("0"), d("0")));
        assertEquals(OrderResult.Status.CANCELED, own.status());
        assertTrue(own.fills().isEmpty());
    }

    @Test public void marketOrdersBuyByBudgetOrByQuantityAndNeverRest() {
        limit("alice", false, "100", "2.00", "GTC");
        var budget = port.submit(new OrderCommand.Market("units", "m1", SPACE, new OrderCommand.Position("bob-usd", "bob", "USD"),
                new OrderCommand.Position("bob-gbp", "bob", "GBP"), NO_LIMIT, d("150"), null, d("0.001")));
        assertEquals(OrderResult.Status.FILLED, budget.status());
        assertEquals(0, d("75").compareTo(budget.fills().get(0).quantity()));
        var quantity = port.submit(new OrderCommand.Market("units", "m2", SPACE, new OrderCommand.Position("bob-usd", "bob", "USD"),
                new OrderCommand.Position("bob-gbp", "bob", "GBP"), NO_LIMIT, null, d("100"), d("0.001")));
        assertEquals(OrderResult.Status.CANCELED, quantity.status());
        assertEquals(0, d("25").compareTo(quantity.fills().get(0).quantity()));
        assertEquals("ORDER_SIZE_EXCLUSIVE", code(() -> port.submit(new OrderCommand.Market("units", "m3", SPACE,
                new OrderCommand.Position("bob-usd", "bob", "USD"), new OrderCommand.Position("bob-gbp", "bob", "GBP"), NO_LIMIT, d("1"), d("1"), d("0")))));
        assertEquals("ORDER_BUDGET_REQUIRES_BUY", code(() -> port.submit(new OrderCommand.Market("units", "m4", SPACE,
                new OrderCommand.Position("alice-gbp", "alice", "GBP"), new OrderCommand.Position("alice-usd", "alice", "USD"), NO_LIMIT, d("1"), null, d("0")))));
    }

    @Test public void theCallSiteBoundLimitsTheWorstCaseDebit() {
        // 10000 - 8000 * 1.25 = 0 is inside [0, null]; one tick more is not.
        assertEquals(OrderResult.Status.NEW, limit("bob", true, "8000", "1.25", "GTC", new OrderCommand.Bounds(d("0"), null)).status());
        assertEquals("QUANTUM_BOUND_REJECTED", code(() -> limit("bob", true, "0.01", "1.25", "GTC", new OrderCommand.Bounds(d("0"), null))));
        // A credit line moves the minimum below zero.
        assertEquals(OrderResult.Status.NEW, limit("bob", true, "0.01", "1.25", "GTC", new OrderCommand.Bounds(d("-500"), null)).status());
    }

    @Test public void runtimeDiagnosticsAreFixedCodes() {
        assertEquals("ORDER_TICK_REJECTED", code(() -> limit("bob", true, "1", "1.255", "GTC")));
        assertEquals("ORDER_TICK_REJECTED", code(() -> limit("bob", true, "0", "1.25", "GTC")));
        assertEquals("ORDER_TIF_UNSUPPORTED", code(() -> limit("bob", true, "1", "1.25", "FOK")));
        assertEquals("ORDER_ASSET_MISMATCH", code(() -> port.submit(new OrderCommand.Limit("units", "x", SPACE,
                new OrderCommand.Position("bob-usd", "bob", "USD"), new OrderCommand.Position("bob-usd", "bob", "USD"), NO_LIMIT,
                d("1"), d("1"), "GTC", d("0"), d("0")))));
        assertEquals("ORDER_ENDPOINT_MISSING", code(() -> port.submit(new OrderCommand.Limit("units", "y", SPACE,
                new OrderCommand.Position("nobody", "bob", "USD"), new OrderCommand.Position("bob-gbp", "bob", "GBP"), NO_LIMIT,
                d("1"), d("1"), "GTC", d("0"), d("0")))));
        assertEquals("ORDER_RATE_INVALID", code(() -> port.submit(new OrderCommand.Limit("units", "z", SPACE,
                new OrderCommand.Position("bob-usd", "bob", "USD"), new OrderCommand.Position("bob-gbp", "bob", "GBP"), NO_LIMIT,
                d("1"), d("1"), "GTC", d("1"), d("0")))));
        assertEquals(0, d("10000").compareTo(port.balance("bob-usd")));
    }

    @Test public void cancelReturnsTheEscrowAndFailsHard() {
        var rested = limit("alice", false, "1000", "1.30", "GTC");
        assertEquals(0, d("6000").compareTo(port.balance("alice-gbp")));
        var cancel = port.submit(new OrderCommand.Cancel("units", "c1", SPACE, rested.orderId(), "alice"));
        assertEquals(OrderResult.Status.CANCELED, cancel.status());
        assertEquals(0, d("7000").compareTo(port.balance("alice-gbp")));
        assertEquals("ORDER_NOT_OPEN", code(() -> port.submit(new OrderCommand.Cancel("units", "c2", SPACE, rested.orderId(), "alice"))));
        assertEquals("ORDER_NOT_FOUND", code(() -> port.submit(new OrderCommand.Cancel("units", "c3", SPACE, rested.orderId(), "bob"))));
        assertEquals("ORDER_NOT_FOUND", code(() -> port.submit(new OrderCommand.Cancel("units", "c4", SPACE, "1-999", "alice"))));
    }

    @Test public void rollbackRestoresTheStateAndARetryWithTheSameKeyReturnsTheSameResult() {
        var first = port.submit(new OrderCommand.Limit("units", "tx1", SPACE, new OrderCommand.Position("alice-gbp", "alice", "GBP"),
                new OrderCommand.Position("alice-usd", "alice", "USD"), NO_LIMIT, d("100"), d("1"), "GTC", d("0"), d("0")));
        var again = port.submit(new OrderCommand.Limit("units", "tx1", SPACE, new OrderCommand.Position("alice-gbp", "alice", "GBP"),
                new OrderCommand.Position("alice-usd", "alice", "USD"), NO_LIMIT, d("100"), d("1"), "GTC", d("0"), d("0")));
        assertSame(first, again);
        assertEquals("ORDER_IDEMPOTENCY_CONFLICT", code(() -> port.submit(new OrderCommand.Limit("units", "tx1", SPACE,
                new OrderCommand.Position("alice-gbp", "alice", "GBP"), new OrderCommand.Position("alice-usd", "alice", "USD"), NO_LIMIT,
                d("200"), d("1"), "GTC", d("0"), d("0")))));
        port.rollback("tx1");
        assertEquals(0, d("7000").compareTo(port.balance("alice-gbp")));
        assertEquals(0, port.escrow("GBP").signum());
        assertFalse(port.isOpen(first.orderId()));
        assertEquals(1, port.rolledBackKeys().size());
    }

    @Test public void aTickWithTrailingZerosSetsTheSamePrecisionAsTheShortTick() {
        var padded = new OrderCommand.Space("GBP_USD", "USD", "GBP", d("0.0100"), d("0.0100"));
        port.submit(new OrderCommand.Limit("units", "p0", padded, new OrderCommand.Position("alice-gbp", "alice", "GBP"),
                new OrderCommand.Position("alice-usd", "alice", "USD"), NO_LIMIT, d("75"), d("2.00"), "GTC", d("0"), d("0")));
        var taken = port.submit(new OrderCommand.Limit("units", "p1", padded, new OrderCommand.Position("bob-usd", "bob", "USD"),
                new OrderCommand.Position("bob-gbp", "bob", "GBP"), NO_LIMIT, d("75"), d("2.00"), "IOC", d("0"), d("0.001")));
        // 75 * 0.001 = 0.075 rounds up to the commodity precision of two decimals
        assertEquals(0, d("0.08").compareTo(taken.fills().get(0).fee()));
    }

    @Test public void aFilledOrderAnswersACancelWithNotOpenAndAForeignOneWithNotFound() {
        limit("alice", false, "100", "1.25", "GTC");
        var taken = limit("bob", true, "100", "1.25", "IOC");
        assertEquals(OrderResult.Status.FILLED, taken.status());
        assertEquals("ORDER_NOT_OPEN", code(() -> port.submit(new OrderCommand.Cancel("units", "c0", SPACE, taken.orderId(), "bob"))));
        assertEquals("ORDER_NOT_FOUND", code(() -> port.submit(new OrderCommand.Cancel("units", "c1", SPACE, taken.orderId(), "alice"))));
    }

    @Test public void aBudgetThatCannotPayAnotherTickAfterTheLastLevelIsFilled() {
        limit("alice", false, "1000", "1.20", "GTC");
        var budget = port.submit(new OrderCommand.Market("units", "m0", SPACE,
                new OrderCommand.Position("bob-usd", "bob", "USD"), new OrderCommand.Position("bob-gbp", "bob", "GBP"),
                NO_LIMIT, d("19.55"), null, d("0")));
        assertEquals(OrderResult.Status.FILLED, budget.status());
        assertEquals(0, d("16.29").compareTo(budget.fills().get(0).quantity()));
        assertEquals(0, d("0.002").compareTo(budget.remaining()));
    }
}
