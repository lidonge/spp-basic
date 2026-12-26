package com.servpp.generator.openapi;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.test.GeneratedApp;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * The structured quantum updates of the v0.11 order book (a participant graph: positions inside the market's queues)
 * on the Basic local runtime: an order rests, a crossing order fills it, a cancel reverses a rest; every step conserves
 * the funds across the positions, the market and the queue items, and a rejected step leaves the book as it was.
 */
public class OpexV011LocalGraphTest {
    private static final String JDBC = "jdbc:h2:mem:opex_v011;DB_CLOSE_DELAY=-1";
    private static final String MODEL = "generated.opexv11.model.";
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void structuredOrderBookUpdatesConserveOnTheLocalJournal() throws Exception {
        assertEquals(runBook(false), runBook(true));
    }

    private List<String> runBook(boolean push) throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = Files.createDirectory(root.resolve("source"));
        for (String filename : List.of("opexv11.spp", "opexv11.app", "opexv11.phy"))
            try (var input = getClass().getResourceAsStream("/opex-trading-v011/" + filename)) {
                Files.copy(input, source.resolve(filename));
            }
        if (!push) {
            var app = source.resolve("opexv11.app");
            Files.write(app, Files.readAllLines(app).stream().filter(line -> !line.startsWith("push group ")).toList());
        }
        GeneratedDatabaseFixture.run(root, source, "opexv11", Fixture.class, "");
        // Graph transfers use the aggregate emitter. The endpoint guard must precede the zero-amount shortcut.
        String generated = Files.readString(root.resolve("java/generated/opexv11/service/SimpleSettleBooks.java"));
        assertTrue(generated.contains("QuantumCall.requireDistinct("));
        assertFalse(generated.contains("QuantumCall.same("));
        String log = Files.readString(root.resolve("runtime.log"));
        System.out.println(log);
        assertTrue(log, log.contains("DONE"));
        return log.lines().filter(line -> line.startsWith("STATE ") || line.startsWith("RUN ")
                || line.startsWith("MARKET ")).toList();
    }

    public static class Fixture {
        private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        private final GeneratedApp runtime;
        private final Map<String, Object> market = new HashMap<>();

        public static void main(String[] args) throws Exception {
            var fixture = new Fixture();
            fixture.seed("maker|BTC", "4");
            GeneratedDatabaseFixture.firstRow();
            fixture.seed("taker|USDT", "1000");
            BigDecimal total = fixture.total();
            fixture.order("submitSell", "maker", "a1", 1, "1", "100", "BTC", "USDT");
            fixture.check(total);
            fixture.order("submitBuy", "taker", "b1", 2, "2", "105", "USDT", "BTC");
            fixture.check(total);
            fixture.cancel("b1", "105", "BUY");
            fixture.check(total);
            fixture.order("submitSell", "maker", "a2", 3, "1", "120", "BTC", "USDT");
            fixture.check(total);
            fixture.cancel("unknown", "120", "SELL");
            fixture.check(total);
            System.out.println("MARKET " + fixture.mapper.writeValueAsString(fixture.market));
            System.out.println("DONE");
        }

        Fixture() throws Exception {
            var ds = new DriverManagerJdbcDataSource("org.h2.Driver", JDBC, null, null);
            try (var connection = ds.getConnection(); var statement = connection.createStatement()) {
                statement.execute("DROP ALL OBJECTS");
            }
            runtime = GeneratedApp.boot(ds, mapper);
            runtime.install("opexv11App");
            market.putAll(Map.of("symbol", "BTC_USDT", "cash", "0",
                    "baseFee", Map.of("account", "fee|BTC", "trader", "fee"),
                    "quoteFee", Map.of("account", "fee|USDT", "trader", "fee"),
                    "bids", List.of(), "asks", List.of(), "fresh", List.of()));
        }

        private final List<String> accounts = new ArrayList<>(List.of("maker|BTC", "maker|USDT", "taker|BTC", "taker|USDT",
                "fee|BTC", "fee|USDT"));

        void seed(String account, String balance) {
            runtime.journal().seedCurrentValue("localValues", "Position.balance", account, new BigDecimal(balance));
        }

        BigDecimal value(String attribute, String key) {
            return runtime.journal().findCurrentValue(attribute, key).orElse(BigDecimal.ZERO);
        }

        BigDecimal total() {
            BigDecimal sum = BigDecimal.ZERO;
            for (String account : accounts) sum = sum.add(value("Position.balance", account));
            sum = sum.add(value("MarketAccount.cash", "BTC_USDT"));
            for (String id : List.of("a1", "b1", "a2"))
                for (String attribute : List.of("QueueItem.qty", "QueueItem.claim", "QueueItem.improvement"))
                    sum = sum.add(value(attribute, id));
            return sum;
        }

        void check(BigDecimal total) {
            StringBuilder state = new StringBuilder();
            for (String account : accounts) state.append(account).append('=').append(value("Position.balance", account).toPlainString()).append(' ');
            state.append("cash=").append(value("MarketAccount.cash", "BTC_USDT").toPlainString());
            for (String id : List.of("a1", "b1", "a2"))
                for (String attribute : List.of("QueueItem.qty", "QueueItem.claim", "QueueItem.improvement"))
                    state.append(' ').append(id).append('.').append(attribute).append('=').append(value(attribute, id).toPlainString());
            System.out.println("STATE " + state);
            if (total().compareTo(total) != 0) throw new IllegalStateException("not conserved: " + total() + " vs " + total);
        }

        @SuppressWarnings("unchecked")
        void order(String scenario, String trader, String id, long accept, String qty, String price, String pay, String receive)
                throws Exception {
            var request = Map.of("orderId", id, "acceptNo", accept, "acceptTs", accept, "price", price, "quantity", qty,
                    "tif", "GTC", "orderType", "LIMIT", "defaultMarketPrice", false, "budget", "0");
            var envelope = new HashMap<String, Object>();
            envelope.put("request", request);
            envelope.put("rates", Map.of("makerRate", "0", "takerRate", "0"));
            envelope.put("pay", Map.of("account", trader + "|" + pay, "trader", trader,
                    "balance", value("Position.balance", trader + "|" + pay).toPlainString()));
            envelope.put("settlement", Map.of("receive", Map.of("account", trader + "|" + receive, "trader", trader)));
            envelope.put("market", market);
            envelope.put("config", Map.of("baseScale", 8, "quoteScale", 8, "available", true, "limitEnabled", true,
                    "marketEnabled", true, "priceTick", "0.01", "quantityTick", "0.001", "minOrder", "0", "maxOrder", "1000000"));
            Object input = mapper.convertValue(envelope, Class.forName(MODEL + Character.toUpperCase(scenario.charAt(0))
                    + scenario.substring(1) + "Request"));
            run("opexv11." + scenario, input);
            Map<String, Object> after = mapper.convertValue(mapper.valueToTree(input).path("market"), Map.class);
            market.clear();
            market.putAll(after);
        }

        @SuppressWarnings("unchecked")
        void cancel(String id, String price, String side) throws Exception {
            var envelope = new HashMap<String, Object>();
            envelope.put("cancellation", Map.of("trader", "taker", "orderId", id, "price", price, "side", side));
            envelope.put("market", market);
            envelope.put("ticket", Map.of());
            Object input = mapper.convertValue(envelope, Class.forName(MODEL + "SubmitCancelRequest"));
            run("opexv11.submitCancel", input);
            Map<String, Object> after = mapper.convertValue(mapper.valueToTree(input).path("market"), Map.class);
            market.clear();
            market.putAll(after);
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        void run(String service, Object input) {
            BusinessChecks.restoreScenarioResult(null);
            try (var scope = com.servpp.service.runtime.ScheduledServices.open()) {
                Class type = Class.forName(MODEL + "Market");
                scope.bind("opexv11", "OrderBook", type, "BTC_USDT", mapper.convertValue(Map.of("baseScale", 8, "quoteScale", 8,
                        "available", true, "limitEnabled", true, "marketEnabled", true, "priceTick", "0.01",
                        "quantityTick", "0.001", "minOrder", "0", "maxOrder", "1000000"), type));
                runtime.execute(service, input);
                var check = BusinessChecks.scenarioResult();
                System.out.println("RUN " + service + " " + (check == null || check.passed() ? "ok" : check.code()));
            } catch (RuntimeException | ClassNotFoundException failure) {
                System.out.println("RUN " + service + " failed " + failure);
                failure.printStackTrace(System.out);
            }
        }
    }
}
