package com.servpp.generator.openapi;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.quantum.order.InMemoryQuantumOrderPort;
import com.servpp.service.quantum.order.OrderCommand;
import com.servpp.service.quantum.order.QuantumOrderPorts;
import com.servpp.service.runtime.GeneratedApplicationDeployment;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.transaction.DeclaredTransactionContext;
import com.servpp.service.transaction.TransactionMode;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * The OPEX trading domain of design OPEX2SPP V0.8 section 14.9, end to end: the quantum order services,
 * the market binding and the order resource compile, and the scenarios run against the in-memory order port.
 */
public class OpexTradingRuntimeTest {
    private static final String JDBC = "jdbc:h2:mem:opex_trading_runtime;DB_CLOSE_DELAY=-1";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static String resource(String name) throws Exception {
        try (InputStream stream = OpexTradingRuntimeTest.class.getResourceAsStream("/opex-trading/" + name)) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8).replace("${JDBC}", JDBC);
        }
    }

    @Test public void theFullExampleCompilesAndRunsAgainstTheFakePort() throws Exception {
        var root = temporary.newFolder().toPath();
        var source = Files.createDirectory(root.resolve("source"));
        for (String file : new String[]{"opex.spp", "opex.app", "opex.phy"}) Files.writeString(source.resolve(file), resource(file));
        GeneratedDatabaseFixture.run(root, source, "opex", Fixture.class, "full");
    }

    public static class Fixture {
        static LocalGeneratedServiceRuntime runtime;
        static ObjectMapper mapper;
        static InMemoryQuantumOrderPort port;
        static final BigDecimal MILLION = new BigDecimal("1000000000");

        public static void main(String[] args) throws Exception {
            var dataSource = new DriverManagerJdbcDataSource("org.h2.Driver", JDBC, null, null);
            mapper = new ObjectMapper().findAndRegisterModules();
            runtime = LocalGeneratedServiceRuntime.jsonSnapshots(dataSource, mapper, ignored -> null);
            GeneratedApplicationDeployment.install(runtime, "opexApp");
            port = new InMemoryQuantumOrderPort();
            QuantumOrderPorts.install("tradingUnits", port);
            seed();
            flow();
        }

        // ---- 14.10: one full flow, then the rejections -------------------------------------------------------------
        static void flow() throws Exception {
            // 1. deposits through the ordinary quantum update; the fake keeps its own mirror of the balances.
            deposit("alice", "alice-gbp", "GBP", "7000");
            deposit("bob", "bob-usd", "USD", "10000");
            port.open("alice-gbp", "alice", "GBP", new BigDecimal("7000"));
            port.open("alice-usd", "alice", "USD", BigDecimal.ZERO);
            port.open("bob-gbp", "bob", "GBP", BigDecimal.ZERO);
            port.open("bob-usd", "bob", "USD", new BigDecimal("10000"));

            // 2. alice rests a sell of 5000 GBP at 1.25.
            var sell = limit("alice", "alice-gbp", "alice-usd", "GTC", "5000", "1.25");
            check("NEW", sell.path("ticket").path("status").asText());
            check("5000", dec(sell.path("ticket").path("remaining")));
            check(0, sell.path("ticket").path("fills").size());
            check("2000", port.balance("alice-gbp").toPlainString());
            String sellId = sell.path("ticket").path("orderId").asText();
            check(true, sellId.startsWith("1-"));

            // 3. bob buys 5000 at 1.25: filled at the maker price; fees come off the received asset.
            var buy = limit("bob", "bob-usd", "bob-gbp", "GTC", "5000", "1.25");
            check("FILLED", buy.path("ticket").path("status").asText());
            check("0", dec(buy.path("ticket").path("remaining")));
            check(1, buy.path("ticket").path("fills").size());
            var fill = buy.path("ticket").path("fills").path(0);
            check("1.25", dec(fill.path("price"))); check("5000", dec(fill.path("quantity")));
            check("6250", dec(fill.path("amount"))); check("5", dec(fill.path("fee"))); check("GBP", fill.path("feeAsset").asText());
            check("3750", port.balance("bob-usd").toPlainString());
            check("4995", port.balance("bob-gbp").stripTrailingZeros().toPlainString());
            check("6246.875", port.balance("alice-usd").stripTrailingZeros().toPlainString());
            check("3.125", port.fees("USD").stripTrailingZeros().toPlainString());
            check("5", port.fees("GBP").stripTrailingZeros().toPlainString());
            // Conservation: alice and bob hold 10000 USD and 7000 GBP; carol, dave, erin and frank hold 9500 USD and 1000 GBP.
            check("19500", port.total("USD").stripTrailingZeros().toPlainString());
            check("8000", port.total("GBP").stripTrailingZeros().toPlainString());
            check(false, port.isOpen(sellId));

            // The command carries keys, assets, ticks, the bound from -contract.creditLine and the idempotency key.
            var command = (OrderCommand.Limit) port.commands().get(1);
            check("bob-usd", command.pay().key()); check("bob", command.pay().owner()); check("USD", command.pay().asset());
            check("bob-gbp", command.receive().key()); check("GBP_USD", command.space().key());
            check("USD", command.space().paymentAsset()); check("GBP", command.space().commodityAsset());
            check(0, command.space().priceTick().compareTo(new BigDecimal("0.01")));
            check(0, command.payBound().minimum().compareTo(BigDecimal.ZERO)); check(null, command.payBound().maximum());
            check("GTC", command.tif()); check(0, command.takerRate().compareTo(new BigDecimal("0.001")));
            check(true, command.key().endsWith(":tradingUnits"));

            // 5. rest a sell and cancel it: the escrow returns to the position.
            var rest = limit("alice", "alice-gbp", "alice-usd", "GTC", "1000", "1.30");
            check("1000", port.escrow("GBP").stripTrailingZeros().toPlainString());
            String restId = rest.path("ticket").path("orderId").asText();
            var canceled = cancel("alice", restId);
            check("CANCELED", canceled.path("ticket").path("status").asText());
            check("2000", port.balance("alice-gbp").stripTrailingZeros().toPlainString());
            check("ORDER_NOT_OPEN", rejected(() -> cancel("alice", restId)));
            check("ORDER_NOT_FOUND", rejected(() -> cancel("bob", restId)));
            check("ORDER_NOT_FOUND", rejected(() -> cancel("alice", "1-999")));

            // 6. withdrawal: the lower bound is 0, so the position cannot go negative.
            check("QUANTUM_BOUND_REJECTED", rejected(() -> withdraw("alice", "alice-gbp", "GBP", "8000")));
            withdraw("alice", "alice-gbp", "GBP", "2000");

            // Rejections: no result, the whole transaction rolls back, the engine state is untouched.
            BigDecimal usd = port.total("USD");
            int committed = port.committedKeys().size();
            check("ORDER_TIF_UNSUPPORTED", rejected(() -> limit("bob", "bob-usd", "bob-gbp", "FOK", "1", "1.25")));
            check("ORDER_TICK_REJECTED", rejected(() -> limit("bob", "bob-usd", "bob-gbp", "GTC", "1", "1.255")));
            check("QUANTUM_BOUND_REJECTED", rejected(() -> limit("bob", "bob-usd", "bob-gbp", "GTC", "4000", "1.30")));
            check("ORDER_ASSET_MISMATCH", rejected(() -> limit("bob", "bob-usd", "bob-usd", "GTC", "1", "1.25")));
            check(0, port.total("USD").compareTo(usd));
            check(committed, port.committedKeys().size());

            // Credit line: bob's bound is -creditLine. carol has a 500 line, dave none; both hold 3750 USD.
            var credit = limit("carol", "carol-usd", "carol-gbp", "GTC", "3000", "1.30");
            check("NEW", credit.path("ticket").path("status").asText());
            check("-150", port.balance("carol-usd").stripTrailingZeros().toPlainString());
            check("QUANTUM_BOUND_REJECTED", rejected(() -> limit("dave", "dave-usd", "dave-gbp", "GTC", "3000", "1.30")));

            // Market orders: by budget (FILLED when the budget buys what it can) and by quantity.
            limit("erin", "erin-gbp", "erin-usd", "GTC", "100", "2.00");
            var budget = market("frank", "frank-usd", "frank-gbp", "150", null);
            check("FILLED", budget.path("ticket").path("status").asText());
            check("75", dec(budget.path("ticket").path("fills").path(0).path("quantity")));
            check("150", dec(budget.path("ticket").path("fills").path(0).path("amount")));
            var byQuantity = market("frank", "frank-usd", "frank-gbp", null, "10");
            check("FILLED", byQuantity.path("ticket").path("status").asText());
            check("CANCELED", market("frank", "frank-usd", "frank-gbp", null, "100").path("ticket").path("status").asText());
            // The scenario checks the business rules before the order statement runs.
            check("OX003", rejected(() -> market("frank", "frank-usd", "frank-gbp", null, null)));
            check("OX004", rejected(() -> market("frank", "frank-usd", "frank-gbp", "10", "10")));
            // Self-trade prevention cancels the newest order.
            limit("erin", "erin-gbp", "erin-usd", "GTC", "20", "2.00");
            check("CANCELED", limit("erin", "erin-usd", "erin-gbp", "GTC", "10", "2.00").path("ticket").path("status").asText());
            // A later check refuses the transaction after the order was accepted: the port rolls the order back.
            BigDecimal escrowGbp = port.escrow("GBP"), aliceGbp = port.balance("alice-gbp");
            int rolledBack = port.rolledBackKeys().size();
            check("OX003", rejected(() -> order("placeLimitThenRefuse", Map.of("trader", "alice", "symbol", "GBP_USD", "payAccount", "alice-gbp",
                    "receiveAccount", "alice-usd", "tif", "GTC", "quantity", "10", "price", "1.40"))));
            check(rolledBack + 1, port.rolledBackKeys().size());
            check(0, port.escrow("GBP").compareTo(escrowGbp));
            check(0, port.balance("alice-gbp").compareTo(aliceGbp));
            // Every successful order committed on the port and none was left pending.
            check(true, port.committedKeys().size() > committed);
            check(true, port.rolledBackKeys().size() == rolledBack + 1);
        }

        // ---- helpers -----------------------------------------------------------------------------------------------
        static void check(Object expected, Object actual) {
            if (expected instanceof String e && actual instanceof String a && e.matches("-?[0-9.]+") && a.matches("-?[0-9.]+")
                    && new BigDecimal(e).compareTo(new BigDecimal(a)) == 0) return;
            if (!java.util.Objects.equals(expected, actual)) throw new AssertionError("expected " + expected + " but was " + actual);
        }
        static String dec(com.fasterxml.jackson.databind.JsonNode node) { return new BigDecimal(node.asText()).stripTrailingZeros().toPlainString(); }

        interface Action { void run() throws Exception; }
        static String rejected(Action action) {
            com.servpp.service.runtime.BusinessChecks.restoreScenarioResult(null);
            try { action.run(); } catch (Throwable failure) {
                for (Throwable cause = failure; cause != null; cause = cause.getCause())
                    if (cause instanceof com.servpp.service.transaction.BusinessTransactionRejection) return cause.getMessage();
                throw new AssertionError("not a rejection: " + failure, failure);
            }
            var result = com.servpp.service.runtime.BusinessChecks.scenarioResult();
            if (result != null && !result.passed()) return result.code();
            throw new AssertionError("expected a rejection");
        }

        static void seed() throws Exception {
            insert("Market", "GBP_USD", Map.ofEntries(Map.entry("symbol", "GBP_USD"), Map.entry("paymentAsset", "USD"), Map.entry("commodityAsset", "GBP"),
                    Map.entry("priceTick", "0.01"), Map.entry("quantityTick", "0.01"), Map.entry("minOrder", "1"), Map.entry("maxOrder", "1000000000"),
                    Map.entry("available", true), Map.entry("limitEnabled", true), Map.entry("marketEnabled", true)));
            insert("Asset", "USD", Map.of("code", "USD", "scale", 2));
            insert("Asset", "GBP", Map.of("code", "GBP", "scale", 2));
            // alice and bob start empty and are funded by deposits; the others are funded in the engine only.
            trader("alice", "0", null, null); trader("bob", "0", null, null);
            trader("carol", "500", "0", "3750"); trader("dave", "0", "0", "3750");
            trader("erin", "0", "1000", "1000"); trader("frank", "0", "0", "1000");
            for (String asset : new String[]{"USD", "GBP"}) {
                insert("Gateway", asset, Map.of("asset", asset));
                runtime.getQuantumJournalStore().seedCurrentValue("tradingUnits", "Gateway.balance", asset, MILLION);
            }
        }

        static void trader(String name, String creditLine, String gbp, String usd) throws Exception {
            insert("TraderContract", name, Map.of("trader", name, "creditLine", creditLine, "makerRate", "0.0005", "takerRate", "0.001"));
            for (String asset : new String[]{"gbp", "usd"}) {
                String key = name + "-" + asset;
                insert("Position", key, Map.of("account", key, "trader", name, "asset", asset.toUpperCase()));
                runtime.getQuantumJournalStore().seedCurrentValue("tradingUnits", "Position.balance", key, BigDecimal.ZERO);
                String amount = asset.equals("gbp") ? gbp : usd;
                if (amount != null) port.open(key, name, asset.toUpperCase(), new BigDecimal(amount));
            }
        }

        static Object model(String name, Map<String, Object> values) throws Exception {
            return mapper.convertValue(values, Class.forName("generated.opex.model." + name));
        }

        static void insert(String type, String key, Map<String, Object> values) throws Exception {
            var repository = runtime.getRepository();
            var row = model(type, values);
            DeclaredTransactionContext.execute(TransactionMode.LOCAL, () -> repository.executeInTransaction(() -> repository.insert(type, key, row)));
        }

        static void deposit(String trader, String account, String asset, String amount) throws Exception { funds("deposit", trader, account, asset, amount); }
        static void withdraw(String trader, String account, String asset, String amount) throws Exception { funds("withdraw", trader, account, asset, amount); }
        static void funds(String scenario, String trader, String account, String asset, String amount) throws Exception {
            var request = mapper.convertValue(Map.of("funds", Map.of("trader", trader, "account", account, "asset", asset, "amount", amount),
                    "asset", Map.of(), "gateway", Map.of(), "position", Map.of()),
                    Class.forName("generated.opex.model." + Character.toUpperCase(scenario.charAt(0)) + scenario.substring(1) + "Request"));
            runtime.executeGeneratedService("opex." + scenario, request);
        }

        static com.fasterxml.jackson.databind.JsonNode limit(String trader, String pay, String receive, String tif, String quantity, String price) throws Exception {
            return order("placeLimitOrder", Map.of("trader", trader, "symbol", "GBP_USD", "payAccount", pay, "receiveAccount", receive,
                    "tif", tif, "quantity", quantity, "price", price));
        }
        static com.fasterxml.jackson.databind.JsonNode market(String trader, String pay, String receive, String budget, String quantity) throws Exception {
            var request = new java.util.HashMap<String, Object>(Map.of("trader", trader, "symbol", "GBP_USD", "payAccount", pay, "receiveAccount", receive));
            if (budget != null) request.put("budget", budget);
            if (quantity != null) request.put("quantity", quantity);
            return order("placeMarketOrder", request);
        }
        static com.fasterxml.jackson.databind.JsonNode cancel(String trader, String orderId) throws Exception {
            var request = Map.<String, Object>of("trader", trader, "symbol", "GBP_USD", "orderId", orderId);
            var envelope = mapper.convertValue(Map.of("request", request, "market", Map.of(), "ticket", Map.of()),
                    Class.forName("generated.opex.model.CancelOrderRequest"));
            runtime.executeGeneratedService("opex.cancelOrder", envelope);
            return mapper.valueToTree(envelope);
        }
        static com.fasterxml.jackson.databind.JsonNode order(String scenario, Map<String, Object> request) throws Exception {
            var envelope = mapper.convertValue(Map.of("request", request, "market", Map.of(), "contract", Map.of(),
                    "pay", Map.of(), "receive", Map.of(), "ticket", Map.of()), Class.forName("generated.opex.model."
                    + Character.toUpperCase(scenario.charAt(0)) + scenario.substring(1) + "Request"));
            runtime.executeGeneratedService("opex." + scenario, envelope);
            return mapper.valueToTree(envelope);
        }
    }
}
