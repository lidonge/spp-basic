package com.servpp.generator.openapi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.trace.ExecutionTrace;
import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.repository.CompositeObjectId;
import com.servpp.service.runtime.GeneratedApplicationDeployment;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.runtime.TechnicalHydration;
import com.servpp.service.transaction.BusinessTransactionRejection;
import com.servpp.service.transaction.DeclaredTransactionContext;
import com.servpp.service.transaction.TransactionMode;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static java.math.BigDecimal.ZERO;
import static org.junit.Assert.*;

public class OpexLocalRuntimeTest {
    private static final String JDBC = "jdbc:h2:mem:opex_local;DB_CLOSE_DELAY=-1";
    private static final String MODEL = "generated.opex.model.";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void replaySliceCasesThroughGeneratedJdbcScenarios() throws Exception {
        String caseDirectory = System.getProperty("opex.replay.cases");
        Path root = temporary.newFolder().toPath();
        Path source = source(root);
        Path cases = caseDirectory == null ? writeBidSweep(root) : Path.of(caseDirectory);
        GeneratedDatabaseFixture.run(root, source, "opex", Fixture.class, cases.toString());
        if (caseDirectory == null) {
            var lines = Files.readAllLines(root.resolve("traces/bid-sweep.oqe.trace"));
            var last = new ObjectMapper().readTree(lines.getLast());
            assertEquals("ACCEPT", last.path("result").asText());
            assertEquals(3, last.path("fills").size());
            assertEquals("sell first 110 1", last.path("fills").get(0).asText());
            assertEquals("sell second 110 1", last.path("fills").get(1).asText());
            assertEquals("sell low 100 0.5", last.path("fills").get(2).asText());
            assertEquals("BID 100 low:0.5", last.path("depth").get(0).asText());
        }
    }

    @Test public void checkedTransferRejectsAnInexactAmountBeforeInsertingTheOrder() throws Exception {
        Path root = temporary.newFolder().toPath();
        GeneratedDatabaseFixture.run(root, source(root), "opex", ScaleRejection.class, "");
    }

    @Test public void refundRequirePreservesTheStoredOrderAndBalancesOnRejection() throws Exception {
        Path root = temporary.newFolder().toPath();
        GeneratedDatabaseFixture.run(root, source(root), "opex", RefundRejection.class, "");
    }

    private Path source(Path root) throws Exception {
        Path source = Files.createDirectory(root.resolve("source"));
        for (String name : List.of("opex.spp", "opex.app", "opex.phy")) {
            try (var stream = getClass().getResourceAsStream("/opex-trading/" + name)) {
                Files.writeString(source.resolve(name), new String(stream.readAllBytes(), StandardCharsets.UTF_8)
                        .replace("${JDBC}", JDBC));
            }
        }
        return source;
    }

    public static final class ScaleRejection {
        public static void main(String[] arguments) throws Exception {
            var mapper = new ObjectMapper();
            var fixture = new Fixture(mapper.readTree("""
                    {"pairs":[{"pair":"BTC_USDT", "leftFraction":"0.000001", "rightFraction":"0.000001"}],
                     "users":{"alice":{"balances":{"BTC":"3","USDT":"400"}}}}
                    """));
            var order = mapper.readTree("""
                    {"op":"new","ref":"inexact","user":"alice","side":"BID",
                     "qty":"1.000001","price":"100.000001"}
                    """);
            var failure = assertThrows(RuntimeException.class, () -> fixture.run(order, 1));
            Throwable cause = failure;
            while (cause != null && !"QUANTUM_AMOUNT_SCALE".equals(cause.getMessage())) cause = cause.getCause();
            assertNotNull(failure.toString(), cause);
            assertEquals(0, fixture.value("Position.balance", "alice|USDT").compareTo(new BigDecimal("400")));
            var orderType = Fixture.model("BookOrder");
            assertTrue(TechnicalHydration.run(() -> fixture.runtime.getRepository().findAll("BookOrder", orderType)).isEmpty());
        }
    }

    public static final class RefundRejection {
        public static void main(String[] arguments) throws Exception {
            var mapper = new ObjectMapper();
            var fixture = new Fixture(mapper.readTree("""
                    {"pairs":[{"pair":"BTC_USDT"}],
                     "users":{"alice":{"balances":{"USDT":"400"}},"bob":{"balances":{}}}}
                    """));
            var opened = fixture.run(mapper.readTree("""
                    {"op":"new","ref":"bid","user":"alice","side":"BID","qty":"1","price":"100"}
                    """), 1);
            var rejected = fixture.run(mapper.readTree("""
                    {"op":"cancel","ref":"bid","user":"bob"}
                    """), 2);
            assertEquals(Map.of("diagnostic", "ORDER_NOT_FOUND"), rejected.get("raw"));
            for (String field : List.of("orders", "balances", "depth"))
                assertEquals(field, opened.get(field), rejected.get(field));
            var refunded = fixture.run(mapper.readTree("""
                    {"op":"cancel","ref":"bid","user":"alice"}
                    """), 3);
            assertEquals("ACCEPT", refunded.get("result"));
            assertEquals("400 / 0", ((Map<?, ?>) refunded.get("balances")).get("alice|USDT"));
        }
    }

    private static Path writeBidSweep(Path root) throws Exception {
        Path cases = Files.createDirectory(root.resolve("cases"));
        Files.writeString(cases.resolve("index.txt"), "bid-sweep\n");
        Files.writeString(cases.resolve("bid-sweep.json"), """
                {
                  "pairs": [{"pair": "BTC_USDT"}],
                  "users": {"alice": {"balances": {"BTC": "3", "USDT": "400"}}},
                  "commands": [
                    {"op":"new","ref":"low","user":"alice","side":"BID","qty":"1","price":"100"},
                    {"op":"new","ref":"first","user":"alice","side":"BID","qty":"1","price":"110"},
                    {"op":"new","ref":"second","user":"alice","side":"BID","qty":"1","price":"110"},
                    {"op":"new","ref":"sell","user":"alice","side":"ASK","qty":"2.5","price":"100","tif":"IOC"}
                  ]
                }
                """);
        return cases;
    }

    public static class Fixture {
        private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        private final Map<String, String> references = new HashMap<>();
        private final Map<String, BigDecimal> funded = new HashMap<>();
        private final TreeSet<String> accounts = new TreeSet<>();
        private final LocalGeneratedServiceRuntime runtime;
        private final String defaultSymbol;
        private String lastDiagnostic;

        public static void main(String[] args) throws Exception {
            Path cases = Path.of(args[0]);
            Path traces = cases.resolveSibling("traces");
            Files.createDirectories(traces);
            boolean captureCalculates = Boolean.getBoolean("opex.replay.capture");
            for (String name : Files.readAllLines(cases.resolve("index.txt"))) {
                var data = new ObjectMapper().readTree(cases.resolve(name + ".json").toFile());
                var fixture = new Fixture(data);
                var lines = new ArrayList<String>();
                var calls = new ArrayList<String>();
                var orderIds = new ArrayList<String>();
                var diagnostics = new ArrayList<String>();
                int step = 0;
                for (JsonNode command : data.path("commands")) {
                    try {
                        if (captureCalculates) {
                            try (var trace = ExecutionTrace.capture()) {
                                lines.add(fixture.mapper.writeValueAsString(fixture.run(command, ++step)));
                                var captured = trace.trace().steps().stream()
                                        .filter(item -> item.type().equals("enter")
                                                && Set.of("opex.matchOrder", "opex.refundResting").contains(item.service()))
                                        .map(item -> Map.of("service", item.service(), "inputs", item.facts())).toList();
                                calls.add(fixture.mapper.writeValueAsString(captured));
                                orderIds.add(fixture.mapper.writeValueAsString(new TreeMap<>(fixture.references)));
                                diagnostics.add(fixture.mapper.writeValueAsString(fixture.lastDiagnostic));
                            }
                        } else {
                            lines.add(fixture.mapper.writeValueAsString(fixture.run(command, ++step)));
                        }
                    } catch (Exception | AssertionError failure) {
                        throw new IllegalStateException(name + " step " + step, failure);
                    }
                }
                Files.write(traces.resolve(name + ".oqe.trace"), lines, StandardCharsets.UTF_8);
                if (captureCalculates) {
                    Files.write(traces.resolve(name + ".facts"), calls, StandardCharsets.UTF_8);
                    Files.write(traces.resolve(name + ".ids"), orderIds, StandardCharsets.UTF_8);
                    Files.write(traces.resolve(name + ".diagnostics"), diagnostics, StandardCharsets.UTF_8);
                }
            }
        }

        Fixture(JsonNode data) throws Exception {
            var ds = new DriverManagerJdbcDataSource("org.h2.Driver", JDBC, null, null);
            try (var connection = ds.getConnection(); var statement = connection.createStatement()) {
                statement.execute("DROP ALL OBJECTS");
                statement.execute("CREATE SEQUENCE OPEX_BOOK_SEQ START WITH 1");
            }
            runtime = LocalGeneratedServiceRuntime.jsonSnapshots(ds, mapper, ignored -> null);
            GeneratedApplicationDeployment.install(runtime, "opexApp");

            defaultSymbol = data.path("pairs").get(0).path("pair").asText();
            var assets = new TreeSet<String>();
            for (var pair : data.path("pairs")) {
                String symbol = pair.path("pair").asText();
                assets.addAll(List.of(symbol.split("_")));
                openMarket(pair, symbol);
            }
            for (String asset : assets) open("platform", asset, ZERO);
            var fields = data.path("users").fields();
            while (fields.hasNext()) {
                var user = fields.next();
                for (String asset : assets) {
                    open(user.getKey(), asset, decimal(user.getValue().path("balances"), asset, "0"));
                }
                insert("TraderContract", user.getKey(), Map.of("trader", user.getKey(), "creditLine", ZERO,
                        "makerRate", decimal(user.getValue(), "makerFee", "0"),
                        "takerRate", decimal(user.getValue(), "takerFee", "0")));
            }
        }

        private void openMarket(JsonNode pair, String symbol) throws Exception {
            String[] assets = symbol.split("_");
            String base = assets[0];
            String quote = assets[1];
            var types = List.of(pair.path("orderTypes").asText("LIMIT_ORDER,MARKET_ORDER").split(","));
            insert("Market", symbol, Map.ofEntries(
                    Map.entry("symbol", symbol), Map.entry("paymentAsset", quote), Map.entry("commodityAsset", base),
                    Map.entry("priceTick", decimal(pair, "rightFraction", "0.01")),
                    Map.entry("quantityTick", decimal(pair, "leftFraction", "0.001")),
                    Map.entry("minOrder", decimal(pair, "minOrder", "1")),
                    Map.entry("maxOrder", decimal(pair, "maxOrder", "1000000000000")),
                    Map.entry("available", pair.path("available").asBoolean(true)),
                    Map.entry("limitEnabled", types.contains("LIMIT_ORDER")),
                    Map.entry("marketEnabled", types.contains("MARKET_ORDER")),
                    Map.entry("maxFills", 256), Map.entry("quoteScale", 8), Map.entry("baseScale", 8),
                    Map.entry("feeQuote", Map.of("account", "platform|" + quote)),
                    Map.entry("feeBase", Map.of("account", "platform|" + base))));
        }

        private void open(String owner, String asset, BigDecimal balance) throws Exception {
            String account = owner + "|" + asset;
            accounts.add(account);
            funded.merge(asset, balance, BigDecimal::add);
            insert("Position", account, Map.of("account", account, "trader", owner, "asset", asset));
            runtime.getQuantumJournalStore().seedCurrentValue("tradingUnits", "Position.balance", account, balance);
        }

        private void insert(String type, String key, Map<String, ?> fields) throws Exception {
            var row = mapper.convertValue(fields, model(type));
            var repository = runtime.getRepository();
            DeclaredTransactionContext.execute(TransactionMode.LOCAL,
                    () -> repository.executeInTransaction(() -> repository.insert(type, key, row)));
        }

        private Map<String, Object> run(JsonNode command, int step) throws Exception {
            String reference = command.path("ref").asText();
            String trader = command.path("user").asText();
            boolean cancel = command.path("op").asText().equals("cancel");
            boolean buy = command.path("side").asText().equals("BID");
            String scenario = cancel ? "cancelOrder" : command.path("type").asText().equals("MARKET")
                    ? "placeMarketOrder" : "placeLimitOrder";
            String symbol = command.path("pair").asText(defaultSymbol);
            String[] assets = symbol.split("_");
            String base = assets[0];
            String quote = assets[1];
            var request = new HashMap<String, Object>(Map.of("symbol", symbol, "trader", trader));
            var envelope = new HashMap<String, Object>(Map.of("request", request, "market", Map.of(), "ticket", Map.of()));
            if (cancel) {
                request.put("orderId", references.entrySet().stream()
                        .filter(entry -> entry.getValue().equals(reference)).map(Map.Entry::getKey).findFirst()
                        .orElse(reference));
                envelope.put("rest", Map.of());
            } else {
                request.put("quantity", command.path("qty").asText());
                request.put("tif", command.path("tif").asText("GTC"));
                request.put("payAccount", trader + "|" + (buy ? quote : base));
                request.put("receiveAccount", trader + "|" + (buy ? base : quote));
                if (command.has("price")) request.put("price", command.path("price").asText());
                if (scenario.equals("placeLimitOrder")) {
                    for (String role : List.of("pay", "receive", "contract", "plan", "feeQuote", "feeBase")) {
                        envelope.put(role, Map.of());
                    }
                    envelope.put("makers", List.of());
                    envelope.put("placed", List.of());
                }
            }
            Object input = mapper.convertValue(envelope,
                    model(Character.toUpperCase(scenario.charAt(0)) + scenario.substring(1) + "Request"));
            BusinessChecks.restoreScenarioResult(null);
            String diagnostic = "";
            try {
                runtime.executeGeneratedService("opex." + scenario, input);
            } catch (Exception failure) {
                Throwable cause = failure;
                while (cause != null && !(cause instanceof BusinessTransactionRejection)) cause = cause.getCause();
                if (cause == null) throw failure;
                diagnostic = cause.getMessage();
            }
            var check = BusinessChecks.scenarioResult();
            if (diagnostic.isEmpty() && check != null && !check.passed()) diagnostic = check.code();
            lastDiagnostic = diagnostic;

            var events = new ArrayList<String>();
            var fills = new ArrayList<String>();
            if (diagnostic.isEmpty()) {
                JsonNode ticket = mapper.valueToTree(input).path("ticket");
                String id = ticket.path("orderId").asText();
                if (!cancel) {
                    assertFalse("accepted order has an identifier: " + ticket, id.isBlank());
                    assertNull("new order identifier", references.put(id, reference));
                    for (JsonNode fill : ticket.path("fills")) {
                        String maker = references.get(fill.path("makerOrderId").asText());
                        assertNotNull("known maker: " + fill, maker);
                        String trade = String.join(" ", reference, maker, plain(number(fill, "price")),
                                plain(number(fill, "quantity")));
                        fills.add(trade);
                        events.add("trade " + trade);
                    }
                }
                if (ticket.path("status").asText().equals("CANCELED")) {
                    events.add("cancel " + reference + " " + plain(number(ticket, "remaining")));
                }
            }
            var rows = new ArrayList<JsonNode>();
            var orderType = model("BookOrder");
            for (Object row : TechnicalHydration.run(() -> runtime.getRepository().findAll("BookOrder", orderType))) {
                rows.add(mapper.valueToTree(row));
            }
            assertEquals("one pool row per accepted order", references.size(), rows.size());
            var orders = new TreeMap<String, String>();
            var held = new HashMap<String, BigDecimal>();
            for (JsonNode row : rows) {
                var ref = references.get(row.path("orderId").asText());
                assertNotNull("every persisted order was acknowledged", ref);
                orders.put(ref, row.path("status").asText() + " " + plain(number(row, "filled")));
                BigDecimal reserved = value("BookOrder.held", CompositeObjectId.encode(List.of(row.path("market").asText(), row.path("seq").asLong())));
                BigDecimal expected = ZERO;
                if (row.path("live").asBoolean()) {
                    expected = number(row, "remaining");
                    if (row.path("side").asText().equals("BUY")) {
                        expected = expected.multiply(number(row, "price")).add(number(row, "improvement"));
                    }
                }
                assertEquals("hold reconciles for " + ref, 0, reserved.compareTo(expected));
                held.merge(row.path("pay").path("account").asText(), reserved, BigDecimal::add);
            }
            var balances = new TreeMap<String, String>();
            var totals = new HashMap<String, BigDecimal>();
            for (String account : accounts) {
                BigDecimal available = value("Position.balance", account);
                BigDecimal reserved = held.getOrDefault(account, ZERO);
                totals.merge(account.substring(account.indexOf('|') + 1), available.add(reserved), BigDecimal::add);
                balances.put(account, account.startsWith("platform|") ? "0 / " + plain(available)
                        : plain(available) + " / " + plain(reserved));
            }
            funded.forEach((asset, amount) -> assertEquals(asset + " conserved", 0, amount.compareTo(totals.get(asset))));
            return Map.of("step", step, "result", result(diagnostic), "events", events, "fills", fills, "orders", orders,
                    "balances", balances, "depth", depth(rows), "raw", Map.of("diagnostic", canonicalDiagnostic(diagnostic)));
        }

        private List<String> depth(List<JsonNode> rows) {
            var depth = new ArrayList<String>();
            for (String side : List.of("BUY", "SELL")) {
                var order = Comparator.comparing((JsonNode row) -> number(row, "price"));
                if (side.equals("BUY")) order = order.reversed();
                var live = rows.stream().filter(row -> row.path("live").asBoolean() && row.path("side").asText().equals(side))
                        .sorted(order.thenComparingLong(row -> row.path("seq").asLong())).toList();
                var levels = new LinkedHashMap<String, List<String>>();
                for (JsonNode row : live) {
                    levels.computeIfAbsent(plain(number(row, "price")), ignored -> new ArrayList<>())
                            .add(references.get(row.path("orderId").asText()) + ":" + plain(number(row, "remaining")));
                }
                levels.forEach((price, members) -> depth.add((side.equals("BUY") ? "BID " : "ASK ")
                        + price + " " + String.join(" ", members)));
            }
            return depth;
        }

        private BigDecimal value(String attribute, String key) {
            return runtime.getQuantumJournalStore().findCurrentValue(attribute, key).orElse(ZERO);
        }

        private static Class<?> model(String type) throws ClassNotFoundException { return Class.forName(MODEL + type); }
        private static BigDecimal decimal(JsonNode row, String field, String fallback) {
            return new BigDecimal(row.path(field).asText(fallback));
        }
        private static BigDecimal number(JsonNode row, String field) { return new BigDecimal(row.path(field).asText()); }
        private static String plain(BigDecimal value) { return value.stripTrailingZeros().toPlainString(); }

        private static String canonicalDiagnostic(String diagnostic) {
            return switch (diagnostic) {
                case "OX008" -> "ORDER_NOT_FOUND";
                case "OX016" -> "QUANTUM_BOUND_REJECTED";
                case "OX017", "OX018" -> "ORDER_TICK_REJECTED";
                case "OX019" -> "ORDER_TIF_UNSUPPORTED";
                default -> diagnostic;
            };
        }

        private static String result(String diagnostic) {
            return diagnostic.isEmpty() ? "ACCEPT" : "REJECT " + switch (canonicalDiagnostic(diagnostic)) {
                case "OX002" -> "MARKET";
                case "OX005" -> "TYPE";
                case "OX006", "OX007" -> "NOTIONAL";
                case "QUANTUM_BOUND_REJECTED" -> "BALANCE";
                case "ORDER_TICK_REJECTED" -> "TICK";
                case "ORDER_TIF_UNSUPPORTED" -> "OPERATION_NOT_MATCHED_MATCHC";
                default -> canonicalDiagnostic(diagnostic);
            };
        }
    }
}
