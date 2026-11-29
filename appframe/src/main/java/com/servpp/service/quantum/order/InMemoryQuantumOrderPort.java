package com.servpp.service.quantum.order;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An in-memory order engine for tests and examples: price-time priority, maker-price settlement, GTC and IOC
 * limit orders, market orders by budget or quantity, cancel, self-trade prevention that cancels the newest order,
 * fees on the received asset rounded up at the settlement precision, and the fixed runtime diagnostics of the
 * order statement. It keeps its own account balances ({@link #open}); a real engine shares the quantum store.
 * Each submit snapshots the state, so {@link #rollback} restores it exactly.
 */
public final class InMemoryQuantumOrderPort implements QuantumOrderPort {
    private static final class Account {
        final String owner, asset; BigDecimal balance;
        Account(String owner, String asset, BigDecimal balance) { this.owner = owner; this.asset = asset; this.balance = balance; }
    }
    private static final class Resting {
        String orderId, owner, payKey, receiveKey, space, payment, commodity; boolean sell, open = true;
        BigDecimal price, remaining, makerRate; long sequence;
        Resting copy() {
            var copy = new Resting();
            copy.orderId = orderId; copy.owner = owner; copy.payKey = payKey; copy.receiveKey = receiveKey; copy.space = space;
            copy.payment = payment; copy.commodity = commodity; copy.sell = sell; copy.open = open; copy.price = price;
            copy.remaining = remaining; copy.makerRate = makerRate; copy.sequence = sequence;
            return copy;
        }
    }
    private static final class State {
        final Map<String, Account> accounts = new LinkedHashMap<>();
        final Map<String, BigDecimal> escrow = new HashMap<>(), fees = new HashMap<>();
        final Map<String, Resting> orders = new LinkedHashMap<>();
        long sequence;
        State copy() {
            var copy = new State();
            accounts.forEach((key, account) -> copy.accounts.put(key, new Account(account.owner, account.asset, account.balance)));
            copy.escrow.putAll(escrow); copy.fees.putAll(fees);
            orders.forEach((key, order) -> copy.orders.put(key, order.copy()));
            copy.sequence = sequence;
            return copy;
        }
    }

    private State state = new State();
    private final Map<String, State> snapshots = new HashMap<>();
    private final Map<String, Object[]> completed = new HashMap<>();
    private final List<OrderCommand> commands = new ArrayList<>();
    private final List<String> committed = new ArrayList<>(), rolledBack = new ArrayList<>();

    /** Opens an account position with its starting balance (the engine's stand-in for the shared quantum store). */
    public synchronized void open(String key, String owner, String asset, BigDecimal balance) {
        state.accounts.put(key, new Account(owner, asset, balance));
    }
    public synchronized BigDecimal balance(String key) { return state.accounts.get(key).balance; }
    public synchronized BigDecimal escrow(String asset) { return state.escrow.getOrDefault(asset, BigDecimal.ZERO); }
    public synchronized BigDecimal fees(String asset) { return state.fees.getOrDefault(asset, BigDecimal.ZERO); }
    /** Accounts, escrow and platform fees of one asset: conserved by every order. */
    public synchronized BigDecimal total(String asset) {
        BigDecimal sum = escrow(asset).add(fees(asset));
        for (var account : state.accounts.values()) if (account.asset.equals(asset)) sum = sum.add(account.balance);
        return sum;
    }
    public synchronized List<OrderCommand> commands() { return List.copyOf(commands); }
    /** Keys the source transaction committed, and keys it rolled back after a successful submit. */
    public synchronized List<String> committedKeys() { return List.copyOf(committed); }
    public synchronized List<String> rolledBackKeys() { return List.copyOf(rolledBack); }
    public synchronized boolean isOpen(String orderId) { var order = state.orders.get(orderId); return order != null && order.open; }
    public synchronized BigDecimal restingRemaining(String orderId) { return state.orders.get(orderId).remaining; }

    @Override public synchronized OrderResult submit(OrderCommand command) {
        commands.add(command);
        var previous = completed.get(command.key());
        if (previous != null) {
            if (previous[0].equals(command)) return (OrderResult) previous[1];
            throw new OrderRejectedException("ORDER_IDEMPOTENCY_CONFLICT");
        }
        var snapshot = state.copy();
        snapshots.put(command.key(), snapshot);
        try {
            OrderResult result = command instanceof OrderCommand.Cancel cancel ? cancel(cancel) : place(command);
            completed.put(command.key(), new Object[]{command, result});
            return result;
        } catch (OrderRejectedException rejected) {
            state = snapshots.remove(command.key());
            throw rejected;
        }
    }

    @Override public synchronized void commit(String key) { snapshots.remove(key); committed.add(key); }

    @Override public synchronized void rollback(String key) {
        var snapshot = snapshots.remove(key);
        if (snapshot != null) state = snapshot;
        completed.remove(key);
        rolledBack.add(key);
    }

    private static OrderRejectedException reject(String code) { return new OrderRejectedException(code); }
    private static boolean positive(BigDecimal value) { return value != null && value.signum() > 0; }
    private static int scale(BigDecimal tick) { return Math.max(0, tick.stripTrailingZeros().scale()); }
    private static boolean multiple(BigDecimal value, BigDecimal tick) { return value.remainder(tick).signum() == 0; }
    private static BigDecimal floorToTick(BigDecimal value, BigDecimal tick) {
        return value.divideToIntegralValue(tick).multiply(tick);
    }
    private static boolean validRate(BigDecimal rate) {
        return rate != null && rate.signum() >= 0 && rate.compareTo(BigDecimal.ONE) < 0;
    }
    private String id() { return "1-" + (++state.sequence); }

    private BigDecimal fee(BigDecimal received, BigDecimal rate, int scale) {
        return received.multiply(rate).setScale(scale, RoundingMode.UP);
    }

    private OrderResult place(OrderCommand command) {
        boolean limit = command instanceof OrderCommand.Limit;
        OrderCommand.Space space = command.space();
        OrderCommand.Position pay = limit ? ((OrderCommand.Limit) command).pay() : ((OrderCommand.Market) command).pay();
        OrderCommand.Position receive = limit ? ((OrderCommand.Limit) command).receive() : ((OrderCommand.Market) command).receive();
        OrderCommand.Bounds bound = limit ? ((OrderCommand.Limit) command).payBound() : ((OrderCommand.Market) command).payBound();
        var payAccount = state.accounts.get(pay.key());
        var receiveAccount = state.accounts.get(receive.key());
        if (payAccount == null || receiveAccount == null) throw reject("ORDER_ENDPOINT_MISSING");
        boolean buy = pay.asset().equals(space.paymentAsset()) && receive.asset().equals(space.commodityAsset());
        boolean sell = pay.asset().equals(space.commodityAsset()) && receive.asset().equals(space.paymentAsset());
        if (!buy && !sell || !payAccount.asset.equals(pay.asset()) || !receiveAccount.asset.equals(receive.asset()))
            throw reject("ORDER_ASSET_MISMATCH");
        BigDecimal qty, price = null, budget = null, makerRate = null, takerRate;
        boolean gtc = false;
        if (limit) {
            var order = (OrderCommand.Limit) command;
            qty = order.qty(); price = order.price(); takerRate = order.takerRate(); makerRate = order.makerRate();
            // The order of the checks is the engine's: rates, time in force, then ticks.
            if (!validRate(makerRate) || !validRate(takerRate)) throw reject("ORDER_RATE_INVALID");
            if ("GTC".equals(order.tif())) gtc = true;
            else if (!"IOC".equals(order.tif())) throw reject("ORDER_TIF_UNSUPPORTED");
            if (!positive(qty) || !positive(price) || !multiple(qty, space.quantityTick()) || !multiple(price, space.priceTick()))
                throw reject("ORDER_TICK_REJECTED");
        } else {
            var order = (OrderCommand.Market) command;
            qty = order.qty(); budget = order.budget(); takerRate = order.takerRate();
            if (!validRate(takerRate)) throw reject("ORDER_RATE_INVALID");
            if ((qty == null) == (budget == null)) throw reject("ORDER_SIZE_EXCLUSIVE");
            if (budget != null && !buy) throw reject("ORDER_BUDGET_REQUIRES_BUY");
            if (qty != null && (!positive(qty) || !multiple(qty, space.quantityTick()))) throw reject("ORDER_TICK_REJECTED");
            if (budget != null && !positive(budget)) throw reject("ORDER_TICK_REJECTED");
        }
        // Bounds: the worst debit must keep the balance inside the call-site interval.
        BigDecimal worst = limit ? (buy ? price.multiply(qty) : qty)
                : budget != null ? budget : sell ? qty : null;
        if (worst != null) {
            BigDecimal after = payAccount.balance.subtract(worst);
            if (bound.minimum() != null && after.compareTo(bound.minimum()) < 0
                    || bound.maximum() != null && after.compareTo(bound.maximum()) > 0) throw reject("QUANTUM_BOUND_REJECTED");
        }
        BigDecimal available = !limit && buy && budget == null && bound.minimum() != null
                ? payAccount.balance.subtract(bound.minimum()) : null;

        String owner = pay.owner();
        String orderId = id();
        // Every order is on record: one that does not rest (filled, IOC, market) answers a later cancel with ORDER_NOT_OPEN.
        var record = new Resting();
        record.orderId = orderId; record.owner = owner; record.open = false;
        state.orders.put(orderId, record);
        int paymentScale = scale(space.priceTick()) + scale(space.quantityTick()), commodityScale = scale(space.quantityTick());
        var book = new ArrayList<Resting>();
        for (var resting : state.orders.values())
            if (resting.open && resting.space.equals(space.key()) && resting.sell != sell) book.add(resting);
        book.sort(Comparator.<Resting, BigDecimal>comparing(resting -> resting.price, buy ? Comparator.naturalOrder() : Comparator.reverseOrder())
                .thenComparingLong(resting -> resting.sequence));

        BigDecimal remaining = qty, budgetLeft = budget;
        var fills = new ArrayList<OrderResult.Fill>();
        boolean selfTrade = false, budgetExhausted = false;
        for (var resting : book) {
            if (remaining != null && remaining.signum() == 0) break;
            if (limit && (buy ? resting.price.compareTo(price) > 0 : resting.price.compareTo(price) < 0)) break;
            if (resting.owner.equals(owner)) { selfTrade = true; break; }
            BigDecimal fill = qty != null ? remaining.min(resting.remaining) : resting.remaining;
            boolean cappedByBudget = false;
            if (buy && budgetLeft != null) {
                BigDecimal affordable = floorToTick(budgetLeft.divide(resting.price, 20, RoundingMode.DOWN), space.quantityTick());
                if (affordable.compareTo(fill) < 0) { fill = affordable; cappedByBudget = true; }
            }
            if (buy && available != null)
                fill = fill.min(floorToTick(available.divide(resting.price, 20, RoundingMode.DOWN), space.quantityTick()));
            if (fill.signum() <= 0) { budgetExhausted = true; break; }
            BigDecimal amount = resting.price.multiply(fill);
            var makerReceive = state.accounts.get(resting.receiveKey);
            if (buy) {
                payAccount.balance = payAccount.balance.subtract(amount);
                BigDecimal makerFee = fee(amount, resting.makerRate, paymentScale);
                makerReceive.balance = makerReceive.balance.add(amount.subtract(makerFee));
                add(state.fees, space.paymentAsset(), makerFee);
                add(state.escrow, space.commodityAsset(), fill.negate());
                BigDecimal takerFee = fee(fill, takerRate, commodityScale);
                receiveAccount.balance = receiveAccount.balance.add(fill.subtract(takerFee));
                add(state.fees, space.commodityAsset(), takerFee);
                fills.add(new OrderResult.Fill(resting.price, fill, amount, takerFee, space.commodityAsset()));
                if (budgetLeft != null) budgetLeft = budgetLeft.subtract(amount);
                if (available != null) available = available.subtract(amount);
            } else {
                payAccount.balance = payAccount.balance.subtract(fill);
                BigDecimal makerFee = fee(fill, resting.makerRate, commodityScale);
                makerReceive.balance = makerReceive.balance.add(fill.subtract(makerFee));
                add(state.fees, space.commodityAsset(), makerFee);
                add(state.escrow, space.paymentAsset(), amount.negate());
                BigDecimal takerFee = fee(amount, takerRate, paymentScale);
                receiveAccount.balance = receiveAccount.balance.add(amount.subtract(takerFee));
                add(state.fees, space.paymentAsset(), takerFee);
                fills.add(new OrderResult.Fill(resting.price, fill, amount, takerFee, space.paymentAsset()));
            }
            resting.remaining = resting.remaining.subtract(fill);
            if (resting.remaining.signum() == 0) resting.open = false;
            if (remaining != null) remaining = remaining.subtract(fill);
            // The budget bought less than the maker had: what is left cannot pay one more quantity tick.
            if (cappedByBudget) { budgetExhausted = true; break; }
        }

        if (budget != null) {
            boolean filled = budgetExhausted || budgetLeft.signum() == 0;
            return new OrderResult(orderId, filled ? OrderResult.Status.FILLED : OrderResult.Status.CANCELED, budgetLeft, fills);
        }
        if (remaining.signum() == 0) return new OrderResult(orderId, OrderResult.Status.FILLED, remaining, fills);
        if (!limit) return new OrderResult(orderId, OrderResult.Status.CANCELED, remaining, fills);
        if (!gtc || selfTrade) return new OrderResult(orderId, OrderResult.Status.CANCELED, remaining, fills);
        // GTC remainder rests: escrow the asset the remainder would pay.
        var rest = new Resting();
        rest.orderId = orderId; rest.owner = owner; rest.payKey = pay.key(); rest.receiveKey = receive.key();
        rest.space = space.key(); rest.payment = space.paymentAsset(); rest.commodity = space.commodityAsset();
        rest.sell = sell; rest.price = price; rest.remaining = remaining; rest.makerRate = makerRate; rest.sequence = state.sequence;
        BigDecimal escrowed = sell ? remaining : price.multiply(remaining);
        payAccount.balance = payAccount.balance.subtract(escrowed);
        add(state.escrow, pay.asset(), escrowed);
        state.orders.put(orderId, rest);
        return new OrderResult(orderId, fills.isEmpty() ? OrderResult.Status.NEW : OrderResult.Status.PARTIALLY_FILLED, remaining, fills);
    }

    private OrderResult cancel(OrderCommand.Cancel command) {
        var order = state.orders.get(command.orderId());
        if (order == null || !order.owner.equals(command.principal())) throw reject("ORDER_NOT_FOUND");
        if (!order.open) throw reject("ORDER_NOT_OPEN");
        BigDecimal escrowed = order.sell ? order.remaining : order.price.multiply(order.remaining);
        String asset = order.sell ? order.commodity : order.payment;
        var account = state.accounts.get(order.payKey);
        account.balance = account.balance.add(escrowed);
        add(state.escrow, asset, escrowed.negate());
        order.open = false;
        return new OrderResult(order.orderId, OrderResult.Status.CANCELED, order.remaining, List.of());
    }

    private static void add(Map<String, BigDecimal> map, String asset, BigDecimal amount) {
        map.merge(asset, amount, BigDecimal::add);
    }
}
