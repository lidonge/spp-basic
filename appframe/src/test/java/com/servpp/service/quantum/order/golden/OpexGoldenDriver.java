package com.servpp.service.quantum.order.golden;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.transaction.BusinessTransactionRejection;
import com.servpp.service.transaction.DeclaredTransactionContext;
import com.servpp.service.transaction.TransactionMode;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * The OPEX golden scenarios driven from the S++ side: the generated trading domain of design OPEX2SPP V0.8 section 14.9
 * (domain {@code opex}, package {@code generated.opex}) calls its {@code quantum order} services; the engine behind
 * the order port is whatever the PHY selected. The driver talks to the generated classes by reflection only, seeds the
 * S++ rows and the engine positions, and records a transcript of what a caller can observe: the tickets, the
 * rejections, and the engine balances, platform fees and conservation totals. The transcript has no engine-specific
 * detail (order ids are numbered by first appearance), so every engine must produce the same text; the expected text
 * is the resource {@code /opex-golden/transcript.txt}.
 */
public final class OpexGoldenDriver {
    /** The engine side: positions the engine owns and what it holds after the orders. */
    public interface Engine {
        /** Opens an engine position with its starting balance, before any order is placed. */
        void open(String key, String owner, String asset, BigDecimal balance);
        BigDecimal balance(String key);
        /** Platform fees collected in the asset. */
        BigDecimal fees(String asset);
        /** Everything the engine holds of the asset (positions, escrow, fees); conserved by every order. */
        BigDecimal total(String asset);
        /** Waits until the engine has completed everything submitted so far. */
        default void settle() { }
    }

    private static final String SYMBOL = "GBP_USD";
    private static final BigDecimal MILLION = new BigDecimal("1000000000");
    private final LocalGeneratedServiceRuntime runtime;
    private final ObjectMapper mapper;
    private final Engine engine;
    private final String modelPackage;
    private final List<String> lines = new ArrayList<>();
    private final List<String> keys = new ArrayList<>();
    private final Map<String, String> orderNumbers = new HashMap<>();

    private OpexGoldenDriver(LocalGeneratedServiceRuntime runtime, ObjectMapper mapper, Engine engine, String modelPackage) {
        this.runtime = runtime; this.mapper = mapper; this.engine = engine; this.modelPackage = modelPackage;
    }

    /** Seeds the domain and the engine, runs every scenario and returns the transcript (models in {@code generated.opex.model}). */
    public static List<String> run(LocalGeneratedServiceRuntime runtime, ObjectMapper mapper, Engine engine) throws Exception {
        return run(runtime, mapper, engine, "generated.opex.model");
    }

    /** As {@link #run(LocalGeneratedServiceRuntime, ObjectMapper, Engine)} with the Java package of the generated models. */
    public static List<String> run(LocalGeneratedServiceRuntime runtime, ObjectMapper mapper, Engine engine, String modelPackage) throws Exception {
        var driver = new OpexGoldenDriver(runtime, mapper, engine, modelPackage);
        driver.seed();
        driver.scenarios();
        return List.copyOf(driver.lines);
    }

    // ---- scenarios ---------------------------------------------------------------------------------------------------
    private void scenarios() throws Exception {
        section("funding by ordinary quantum updates");
        funds("deposit", "alice", "alice-gbp", "GBP", "7000"); engine.open("alice-gbp", "alice", "GBP", new BigDecimal("7000"));
        funds("deposit", "bob", "bob-usd", "USD", "10000"); engine.open("bob-usd", "bob", "USD", new BigDecimal("10000"));
        // The other positions were opened empty in seed(); the two deposits above fund alice and bob in the engine.
        state();

        section("sweep two levels, rest the remainder, cancel it (design 14.8)");
        order("gina sells 2000 at 1.20", limit("gina", "gina-gbp", "gina-usd", "GTC", "2000", "1.20"));
        order("gina sells 1000 at 1.25", limit("gina", "gina-gbp", "gina-usd", "GTC", "1000", "1.25"));
        var sweep = order("hank buys 5000 at 1.25", limit("hank", "hank-usd", "hank-gbp", "GTC", "5000", "1.25"));
        order("hank cancels the resting remainder", cancel("hank", sweep));
        state();

        section("IOC remainder cancelled, IOC without liquidity");
        order("ivan sells 100 at 1.30", limit("ivan", "ivan-gbp", "ivan-usd", "GTC", "100", "1.30"));
        order("judy IOC buys 300 at 1.30", limit("judy", "judy-usd", "judy-gbp", "IOC", "300", "1.30"));
        order("judy IOC buys 50 at 1.10 into an empty book", limit("judy", "judy-usd", "judy-gbp", "IOC", "50", "1.10"));
        state();

        section("FIFO at one price, partial fill of the last maker");
        order("gina sells 100 at 1.50 (first)", limit("gina", "gina-gbp", "gina-usd", "GTC", "100", "1.50"));
        order("ivan sells 100 at 1.50 (second)", limit("ivan", "ivan-gbp", "ivan-usd", "GTC", "100", "1.50"));
        var third = order("gina sells 100 at 1.50 (third)", limit("gina", "gina-gbp", "gina-usd", "GTC", "100", "1.50"));
        order("judy buys 250 at 1.50", limit("judy", "judy-usd", "judy-gbp", "GTC", "250", "1.50"));
        order("gina cancels the part-filled third", cancel("gina", third));
        state();

        section("buyer first: the resting buy is the maker");
        var rest = order("judy buys 500 at 1.20", limit("judy", "judy-usd", "judy-gbp", "GTC", "500", "1.20"));
        order("gina IOC sells 200 at 1.20", limit("gina", "gina-gbp", "gina-usd", "IOC", "200", "1.20"));
        order("judy cancels the rest", cancel("judy", rest));
        state();

        section("fee example (design 5.4): rest 5000 at 1.25, take 5000 at 1.25");
        var sell = order("alice sells 5000 at 1.25", limit("alice", "alice-gbp", "alice-usd", "GTC", "5000", "1.25"));
        order("bob buys 5000 at 1.25", limit("bob", "bob-usd", "bob-gbp", "GTC", "5000", "1.25"));
        reject("alice cancels the filled sell", () -> cancel("alice", sell));
        state();

        section("cancel a resting order, repeated and foreign cancels");
        var resting = order("alice sells 1000 at 1.30", limit("alice", "alice-gbp", "alice-usd", "GTC", "1000", "1.30"));
        order("alice cancels it", cancel("alice", resting));
        reject("alice cancels it again", () -> cancel("alice", resting));
        reject("bob cancels alice's order", () -> cancel("bob", resting));
        reject("alice cancels an unknown order", () -> cancelId("alice", "1-999999"));
        state();

        section("withdrawal respects the lower bound");
        reject("alice withdraws 8000 GBP", () -> funds("withdraw", "alice", "alice-gbp", "GBP", "8000"));
        funds("withdraw", "alice", "alice-gbp", "GBP", "2000"); engine.settle(); line("alice withdraws 2000 GBP: accepted (the S++ quantum store only; the engine position is not involved)");

        section("runtime rejections leave no trace");
        reject("FOK is not supported", () -> limit("bob", "bob-usd", "bob-gbp", "FOK", "1", "1.25"));
        reject("price off the tick", () -> limit("bob", "bob-usd", "bob-gbp", "GTC", "1", "1.255"));
        reject("buy beyond the balance", () -> limit("bob", "bob-usd", "bob-gbp", "GTC", "4000", "1.30"));
        reject("both positions in one asset", () -> limit("bob", "bob-usd", "bob-usd", "GTC", "1", "1.25"));
        state();

        section("credit line bound");
        order("carol (line 500) buys 3000 at 1.30", limit("carol", "carol-usd", "carol-gbp", "GTC", "3000", "1.30"));
        reject("dave (no line) buys 3000 at 1.30", () -> limit("dave", "dave-usd", "dave-gbp", "GTC", "3000", "1.30"));
        state();

        section("market orders by budget and by quantity");
        order("erin sells 100 at 2.00", limit("erin", "erin-gbp", "erin-usd", "GTC", "100", "2.00"));
        order("frank buys with a budget of 150", market("frank", "frank-usd", "frank-gbp", "150", null));
        order("frank buys 10 by quantity", market("frank", "frank-usd", "frank-gbp", null, "10"));
        order("frank buys 100 by quantity, only 15 left", market("frank", "frank-usd", "frank-gbp", null, "100"));
        reject("market order without size", () -> market("frank", "frank-usd", "frank-gbp", null, null));
        reject("market order with both sizes", () -> market("frank", "frank-usd", "frank-gbp", "10", "10"));
        state();

        section("self-trade prevention cancels the newest order");
        order("erin sells 20 at 2.00", limit("erin", "erin-gbp", "erin-usd", "GTC", "20", "2.00"));
        order("erin buys 10 at 2.00 from herself", limit("erin", "erin-usd", "erin-gbp", "GTC", "10", "2.00"));
        state();

        section("the transaction is refused after the order was accepted");
        reject("alice sells 10 at 1.40 then a check refuses",
                () -> placeThenRefuse("alice", "alice-gbp", "alice-usd", "10", "1.40"));
        state();
    }

    // ---- recording ---------------------------------------------------------------------------------------------------
    private void section(String title) { lines.add(""); lines.add("# " + title); }
    private void line(String text) { lines.add(text); }

    private String number(String id) {
        return orderNumbers.computeIfAbsent(id, ignored -> "order" + (orderNumbers.size() + 1));
    }

    private static String plain(BigDecimal value) { return value == null ? "null" : value.stripTrailingZeros().toPlainString(); }
    private static String plain(JsonNode node) { return node == null || node.isMissingNode() || node.isNull() ? "null" : plain(new BigDecimal(node.asText())); }

    /** Records the ticket of an accepted order and returns its engine order id (for a later cancel). */
    private String order(String label, JsonNode envelope) {
        var ticket = envelope.path("ticket");
        var text = new StringBuilder(label).append(": ").append(ticket.path("status").asText())
                .append(" remaining=").append(plain(ticket.path("remaining"))).append(" id=").append(number(ticket.path("orderId").asText()));
        var fills = ticket.path("fills");
        for (int index = 0; index < fills.size(); index++) {
            var fill = fills.get(index);
            text.append(" | fill ").append(plain(fill.path("quantity"))).append(" at ").append(plain(fill.path("price")))
                    .append(" for ").append(plain(fill.path("amount"))).append(" fee ").append(plain(fill.path("fee")))
                    .append(' ').append(fill.path("feeAsset").asText());
        }
        line(text.toString());
        return ticket.path("orderId").asText();
    }

    private void reject(String label, Action action) { line(label + ": rejected " + rejected(action)); }

    private void state() {
        engine.settle();
        var out = new StringBuilder("state");
        for (String key : new TreeSet<>(keys)) out.append(' ').append(key).append('=').append(plain(engine.balance(key)));
        line(out.toString());
        line("fees USD=" + plain(engine.fees("USD")) + " GBP=" + plain(engine.fees("GBP"))
                + " total USD=" + plain(engine.total("USD")) + " GBP=" + plain(engine.total("GBP")));
    }

    // ---- calls into the generated domain ----------------------------------------------------------------------------
    interface Action { void run() throws Exception; }

    private String rejected(Action action) {
        BusinessChecks.restoreScenarioResult(null);
        try { action.run(); } catch (Throwable failure) {
            for (Throwable cause = failure; cause != null; cause = cause.getCause())
                if (cause instanceof BusinessTransactionRejection) return cause.getMessage();
            throw new AssertionError("not a rejection: " + failure, failure);
        }
        var result = BusinessChecks.scenarioResult();
        if (result != null && !result.passed()) return result.code();
        throw new AssertionError("expected a rejection");
    }

    private Object model(String name, Map<String, Object> values) throws Exception {
        return mapper.convertValue(values, Class.forName(modelPackage + "." + name));
    }

    private void insert(String type, String key, Map<String, Object> values) throws Exception {
        var repository = runtime.getRepository();
        var row = model(type, values);
        DeclaredTransactionContext.execute(TransactionMode.LOCAL, () -> repository.executeInTransaction(() -> repository.insert(type, key, row)));
    }

    private void seed() throws Exception {
        insert("Market", SYMBOL, Map.ofEntries(Map.entry("symbol", SYMBOL), Map.entry("paymentAsset", "USD"), Map.entry("commodityAsset", "GBP"),
                Map.entry("priceTick", "0.01"), Map.entry("quantityTick", "0.01"), Map.entry("minOrder", "1"), Map.entry("maxOrder", "1000000000"),
                Map.entry("available", true), Map.entry("limitEnabled", true), Map.entry("marketEnabled", true)));
        insert("Asset", "USD", Map.of("code", "USD", "scale", 2));
        insert("Asset", "GBP", Map.of("code", "GBP", "scale", 2));
        // name, credit line, starting GBP, starting USD (null: funded by a deposit during the scenarios)
        trader("alice", "0", null, null); trader("bob", "0", null, null);
        trader("carol", "500", "0", "3750"); trader("dave", "0", "0", "3750");
        trader("erin", "0", "1000", "1000"); trader("frank", "0", "0", "1000");
        trader("gina", "0", "10000", "0"); trader("hank", "0", "0", "10000");
        trader("ivan", "0", "1000", "0"); trader("judy", "0", "0", "5000");
        for (String asset : new String[]{"USD", "GBP"}) {
            insert("Gateway", asset, Map.of("asset", asset));
            runtime.getQuantumJournalStore().seedCurrentValue("tradingUnits", "Gateway.balance", asset, MILLION);
        }
    }

    private void trader(String name, String creditLine, String gbp, String usd) throws Exception {
        insert("TraderContract", name, Map.of("trader", name, "creditLine", creditLine, "makerRate", "0.0005", "takerRate", "0.001"));
        for (String asset : new String[]{"gbp", "usd"}) {
            String key = name + "-" + asset;
            insert("Position", key, Map.of("account", key, "trader", name, "asset", asset.toUpperCase()));
            runtime.getQuantumJournalStore().seedCurrentValue("tradingUnits", "Position.balance", key, BigDecimal.ZERO);
            String amount = asset.equals("gbp") ? gbp : usd;
            engine.open(key, name, asset.toUpperCase(), amount == null ? BigDecimal.ZERO : new BigDecimal(amount));
            keys.add(key);
        }
    }

    private void funds(String scenario, String trader, String account, String asset, String amount) throws Exception {
        var request = mapper.convertValue(Map.of("funds", Map.of("trader", trader, "account", account, "asset", asset, "amount", amount),
                "asset", Map.of(), "gateway", Map.of(), "position", Map.of()),
                Class.forName(modelPackage + "." + Character.toUpperCase(scenario.charAt(0)) + scenario.substring(1) + "Request"));
        runtime.executeGeneratedService("opex." + scenario, request);
    }

    private JsonNode limit(String trader, String pay, String receive, String tif, String quantity, String price) throws Exception {
        return place("placeLimitOrder", Map.of("trader", trader, "symbol", SYMBOL, "payAccount", pay, "receiveAccount", receive,
                "tif", tif, "quantity", quantity, "price", price));
    }

    private JsonNode market(String trader, String pay, String receive, String budget, String quantity) throws Exception {
        var request = new HashMap<String, Object>(Map.of("trader", trader, "symbol", SYMBOL, "payAccount", pay, "receiveAccount", receive));
        if (budget != null) request.put("budget", budget);
        if (quantity != null) request.put("quantity", quantity);
        return place("placeMarketOrder", request);
    }

    private void placeThenRefuse(String trader, String pay, String receive, String quantity, String price) throws Exception {
        place("placeLimitThenRefuse", Map.of("trader", trader, "symbol", SYMBOL, "payAccount", pay, "receiveAccount", receive,
                "tif", "GTC", "quantity", quantity, "price", price));
    }

    private JsonNode cancel(String trader, String orderId) throws Exception { return cancelId(trader, orderId); }

    private JsonNode cancelId(String trader, String orderId) throws Exception {
        var request = Map.<String, Object>of("trader", trader, "symbol", SYMBOL, "orderId", orderId);
        var envelope = mapper.convertValue(Map.of("request", request, "market", Map.of(), "ticket", Map.of()),
                Class.forName(modelPackage + ".CancelOrderRequest"));
        runtime.executeGeneratedService("opex.cancelOrder", envelope);
        return mapper.valueToTree(envelope);
    }

    private JsonNode place(String scenario, Map<String, Object> request) throws Exception {
        var envelope = mapper.convertValue(Map.of("request", request, "market", Map.of(), "contract", Map.of(),
                "pay", Map.of(), "receive", Map.of(), "ticket", Map.of()), Class.forName(modelPackage + "."
                + Character.toUpperCase(scenario.charAt(0)) + scenario.substring(1) + "Request"));
        runtime.executeGeneratedService("opex." + scenario, envelope);
        return mapper.valueToTree(envelope);
    }
}
