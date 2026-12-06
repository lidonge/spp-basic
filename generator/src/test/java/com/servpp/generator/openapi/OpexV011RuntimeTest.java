package com.servpp.generator.openapi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.calc.CalcTree;
import com.servpp.generator.GeneratorUtil;
import com.servpp.generator.hosted.HostedPushPublisher;
import com.servpp.lang.models.PushGroupProjection;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.app.expr.HostedPushJava;
import com.servpp.service.Service;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.BusinessChecks;
import com.servpp.service.runtime.GeneratedServiceEntry;
import com.servpp.service.runtime.ScheduledServices;
import com.servpp.service.server.DefaultServiceContainer;
import com.servpp.service.transaction.BusinessTransactionRejection;
import com.servpp.service.transaction.DefaultTransactionManager;
import com.servpp.service.transaction.JdbcQuantumJournalStore;
import com.servpp.service.transaction.HostedPushBinding;
import com.servpp.service.transaction.QServiceClientSecurity;
import java.lang.reflect.InvocationTargetException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.maven.plugin.MojoFailureException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static java.math.BigDecimal.ZERO;
import static org.junit.Assert.*;

public class OpexV011RuntimeTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void orderBookHostedJavaMatchesGolden() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = copyFixture(root);
        var inspected = new AtomicReference<SppDomain>();
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(),
                "generated", null, project -> inspected.set(project.getDomain("opexv11")));
        var domain = inspected.get();
        Path generated = Files.createDirectory(root.resolve("push"));
        HostedPushPublisher.writeSources(domain, PushGroupProjection.describe(domain), generated);
        String relative = "spp/gen/opexv11/Push_OrderBook.java";
        Path actual = generated.resolve("src").resolve(relative);
        Path golden = Path.of("src/test/resources/golden").resolve(relative);
        if (Boolean.getBoolean("spp.golden.update")) {
            Files.createDirectories(golden.getParent());
            Files.copy(actual, golden, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        assertTrue("Missing " + golden + ". To update it, use -Dspp.golden.update=true", Files.isRegularFile(golden));
        assertEquals("Generated OPEX Java changed. Review the diff before using -Dspp.golden.update=true",
                Files.readString(golden), Files.readString(actual));
    }

    @Test public void generatedOrderArithmeticUsesFixedPointOnly() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = copyFixture(root);
        var inspected = new AtomicReference<SppDomain>();
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(),
                "generated", null, project -> inspected.set(project.getDomain("opexv11")));
        var domain = inspected.get();
        var group = CalcTree.map(CalcTree.map(PushGroupProjection.describe(domain), "groups"), "OrderBook");
        String java = HostedPushJava.generate(domain, "OrderBook", group).java();
        for (String service : List.of("recordBuy", "recordSell", "reconcile")) {
            int start = java.indexOf("private static void run_" + service + "(");
            int end = java.indexOf("private static ", start + 1);
            assertTrue(service, start >= 0 && end > start);
            assertFalse(service, java.substring(start, end).contains("BigDecimal"));
        }
        assertTrue(java.contains("local_budgetLeft_hi"));
        assertTrue(java.contains("HostedPushNumbers.productHigh("));
        assertTrue(java.contains("HostedPushNumbers.compare128("));
        assertTrue(java.contains("HostedPushNumbers.negateHighChecked("));
        assertTrue(java.contains("HostedPushFixed.roundedProductW("));
        assertTrue(java.contains("HostedPushFixed.roundedDivisionW("));
        assertTrue(java.contains("RoundingMode.UNNECESSARY"));
        assertTrue(java.contains("HostedPushNumbers.checkWideHigh("));
    }

    @Test public void orderBookGroupIncludesCancelAndScheduledRound() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = copyFixture(root);
        Path app = source.resolve("opexv11.app");
        String group = "push group OrderBook services recordBuy, recordSell, reconcile";
        String strict = ";\ncheck pushdown strict;\n";
        String original = Files.readString(app).replace(group + ", cancelOrder" + strict, "");
        var yaml = root.resolve("yaml").toFile();
        var java = root.resolve("java").toFile();
        var inspected = new AtomicReference<SppDomain>();
        GeneratorUtil.execute(source.toFile(), yaml, java, "generated", null,
                project -> inspected.set(project.getDomain("opexv11")));
        var domain = inspected.get();
        assertEquals("binary", domain.getRuleBlock().getPushGroups().getFirst().encoding());
        var groupProjection = CalcTree.map(CalcTree.map(PushGroupProjection.describe(domain), "groups"), "OrderBook");
        var pushed = HostedPushJava.generate(domain, "OrderBook", groupProjection).java();
        assertTrue(pushed.contains("class Row_QueueItem extends HostedPushRow"));
        assertTrue(pushed.contains("private Array<Row_QueueItem> field_items"));
        assertTrue(pushed.contains("private long field_qty_hi = HostedPushNumbers.ABSENT_HIGH, field_qty_lo;"));
        assertTrue(pushed.contains("field_acceptNo") && !pushed.contains("field_priority"));
        assertTrue(pushed.contains("HostedPushNumbers.productHigh("));
        assertTrue(pushed.contains(".field_bids.range("));
        assertTrue(pushed.contains("call.retirementCandidate("));
        assertTrue(pushed.contains("call.beforeWord("));
        assertTrue(pushed.contains("call.beforeWide("));
        assertTrue(pushed.contains("call.output(0,"));
        assertFalse(pushed.contains("call.step()"));
        assertFalse(pushed.contains("call.read("));
        var schema = JSON.readTree(root.resolve("resources/META-INF/spp/domains/opexv11/push-groups.json").toFile());
        var services = schema.path("groups").path("OrderBook").path("services");
        var buy = services.path("recordBuy");
        var fields = new TreeMap<String, JsonNode>();
        buy.path("inputs").forEach(field -> fields.put(field.path("path").asText(), field));
        assertEquals("MarketAccount", fields.get("market.symbol").path("keyOf").asText());
        assertEquals("Position", fields.get("pay.account").path("keyOf").asText());
        assertEquals("Position", fields.get("settlement.receive.account").path("keyOf").asText());
        assertFalse(fields.containsKey("market.baseFee.account"));
        assertFalse(fields.containsKey("market.quoteFee.account"));
        assertEquals(32, fields.get("request.quantity").path("precision").asInt());
        assertEquals(14, fields.get("request.quantity").path("scale").asInt());
        assertEquals(10, fields.get("request.price").path("scale").asInt());
        assertFalse(fields.containsKey("config.baseScale"));
        assertFalse(fields.containsKey("config.quoteScale"));
        assertFalse(fields.containsKey("config.available"));
        assertFalse(fields.containsKey("request.orderType"));
        assertFalse(fields.containsKey("market.cash"));
        assertFalse(fields.containsKey("pay.balance"));
        assertTrue(buy.path("after").isEmpty());
        assertTrue(buy.path("scheduleResults").path("report").asText().endsWith(".model.MatchReport"));
        assertTrue(pushed.contains("if (\"recordBuy\".equals(service)) return 5;"));
        assertTrue(pushed.contains("parameter_$sppSchedule0_key = parameter_market.field(0)"));
        assertTrue(pushed.contains("call.resident(\"Market\", "));
        assertTrue(pushed.contains(", parameter_$sppSchedule0_key)"));
        assertTrue(pushed.contains("run_reconcile(call, parameter_$sppSchedule0, parameter_market, parameter_$sppSchedule1);"));

        Files.writeString(app, original + group + strict);
        var error = assertThrows(MojoFailureException.class,
                () -> GeneratorUtil.execute(source.toFile(), yaml, java, "generated"));
        assertTrue(error.getMessage(), error.getMessage().contains("PUSH_GROUP_STRUCTURE_HOME")
                && error.getMessage().contains("MarketAccount") && error.getMessage().contains("cancelOrder"));
    }

    @Test public void serialOrdersDriveTheScheduledRound() throws Exception {
        String runner = System.getProperty("opex.v011.runner");
        Path root = runner == null ? temporary.newFolder().toPath() : Files.createDirectory(Path.of(runner));
        Path source = copyFixture(root);
        String capture = System.getProperty("opex.v011.cases");
        Path cases = capture == null ? writeCases(root) : Path.of(capture);
        Path app = source.resolve("opexv11.app");
        String rules = Files.readString(app);
        if ("protobuf".equals(System.getProperty("opex.v011.encoding")))
            rules = rules.replace("reconcile, cancelOrder;", "reconcile, cancelOrder encoding protobuf;");
        if (!Boolean.parseBoolean(System.getProperty("opex.v011.ring", "true")))
            rules = rules.replaceAll("(?m)^bind (BookQueue|MarketAccount)\\.\\w+ : ring;\\R", "");
        Files.writeString(app, rules);
        GeneratedDatabaseFixture.run(root, source, "opexv11", Replay.class, cases.toString(), runner != null);
        if (capture == null) {
            var last = JSON.readTree(Files.readAllLines(root.resolve("v011-traces/bid-sweep.jsonl")).getLast());
            assertEquals(List.of("sell first 110 1", "sell second 110 1", "sell low 100 0.5"),
                    JSON.convertValue(last.path("fills"), List.class));
            assertEquals("BID 100 low:0.5", last.path("depth").get(0).asText());
            var constraints = Files.readAllLines(root.resolve("v011-traces/constraints.jsonl"));
            var before = JSON.readTree(constraints.get(1));
            var killed = JSON.readTree(constraints.get(2));
            assertEquals("REJECT FOK_SHORT", killed.path("result").asText());
            assertTrue(killed.path("fills").isEmpty());
            for (String field : List.of("balances", "depth", "orders"))
                assertEquals(field, before.path(field), killed.path(field));
            assertEquals(List.of("trade market low 100 1", "cancel market 1"),
                    JSON.convertValue(JSON.readTree(constraints.get(3)).path("events"), List.class));
            assertEquals(List.of("trade budget high 110 1.5", "cancel budget 1.5"),
                    JSON.convertValue(JSON.readTree(constraints.get(4)).path("events"), List.class));
            assertEquals("REJECT FOK_SHORT", JSON.readTree(constraints.get(5)).path("result").asText());
            assertEquals("funded high 110 0.5", JSON.readTree(constraints.get(6)).path("fills").get(0).asText());
            assertTrue(JSON.readTree(constraints.get(6)).path("depth").isEmpty());
            var exact = JSON.readTree(constraints.get(8));
            assertEquals("exact exact-ask 100 1", exact.path("fills").get(0).asText());
            assertEquals("FILLED 1", exact.path("orders").path("exact").asText());
            assertEquals("580 / 0", exact.path("balances").path("taker|USDT").asText());

            var capped = Files.readAllLines(root.resolve("v011-traces/market-sell-floor.jsonl"));
            var refused = JSON.readTree(capped.get(2));
            assertEquals("REJECT ORDER_NOT_FOUND", refused.path("result").asText());
            assertEquals(JSON.readTree(capped.get(1)).path("depth"), refused.path("depth"));
            var marketSell = JSON.readTree(capped.get(3));
            assertEquals(List.of("trade market high 110 1", "cancel market 1"),
                    JSON.convertValue(marketSell.path("events"), List.class));
            assertEquals("BID 90 low:1", marketSell.path("depth").get(0).asText());
            assertEquals("110 / 0", marketSell.path("balances").path("seller|USDT").asText());
            var defaultFloor = JSON.readTree(capped.get(4));
            assertEquals("ACCEPT", defaultFloor.path("result").asText());
            assertEquals("market-default low 90 1 makerFee 0 BTC takerFee 0.18 USDT",
                    defaultFloor.path("fills").get(0).asText());
            assertEquals("89.82 / 0", defaultFloor.path("balances").path("fee-seller|USDT").asText());
            assertEquals("0 / 0.18", defaultFloor.path("balances").path("platform|USDT").asText());
        }
    }

    @Test public void opensOnlyMarketsWithRepresentableFees() throws Exception {
        Path root = temporary.newFolder().toPath();
        String output = System.getProperty("opex.v011.r4.market");
        Path config = output == null ? root.resolve("r4-market.json") : Path.of(output);
        GeneratedDatabaseFixture.run(root, copyFixture(root), "opexv11", Replay.class, "open-market=" + config);
        assertTrue(Files.isRegularFile(config));
    }

    private Path copyFixture(Path root) throws Exception {
        Path source = Files.createDirectory(root.resolve("source"));
        for (String filename : List.of("opexv11.spp", "opexv11.app", "opexv11.phy")) {
            try (var input = getClass().getResourceAsStream("/opex-trading-v011/" + filename)) {
                assertNotNull(filename, input);
                Files.copy(input, source.resolve(filename));
            }
        }
        return source;
    }

    private static Path writeCases(Path root) throws Exception {
        Path cases = OpexLocalRuntimeTest.writeBidSweep(root);
        Files.writeString(cases.resolve("index.txt"), "bid-sweep\nconstraints\nmarket-sell-floor\n");
        Files.writeString(cases.resolve("constraints.json"), """
                {
                  "pairs": [{"pair": "BTC_USDT", "leftFraction": "0.5"}],
                  "users": {"maker": {"balances": {"BTC":"4"}}, "taker": {"balances": {"USDT":"1000"}}},
                  "commands": [
                    {"op":"new","ref":"low","user":"maker","side":"ASK","qty":"1","price":"100"},
                    {"op":"new","ref":"high","user":"maker","side":"ASK","qty":"2","price":"110"},
                    {"op":"new","ref":"short","user":"taker","side":"BID","qty":"2","price":"105","tif":"FOK"},
                    {"op":"new","ref":"market","user":"taker","side":"BID","qty":"2","price":"105","tif":"IOC","type":"MARKET"},
                    {"op":"new","ref":"budget","user":"taker","side":"BID","qty":"3","price":"110","tif":"IOC_BUDGET","budget":"165"},
                    {"op":"new","ref":"unfunded","user":"taker","side":"BID","qty":"0.5","price":"110","tif":"FOK_BUDGET","budget":"50"},
                    {"op":"new","ref":"funded","user":"taker","side":"BID","qty":"0.5","price":"110","tif":"FOK_BUDGET","budget":"55"},
                    {"op":"new","ref":"exact-ask","user":"maker","side":"ASK","qty":"1","price":"100"},
                    {"op":"new","ref":"exact","user":"taker","side":"BID","qty":"1","price":"105","tif":"FOK"}
                  ]
                }
                """);
        Files.writeString(cases.resolve("market-sell-floor.json"), """
                {
                  "pairs": [{"pair": "BTC_USDT", "minOrder": "0"}],
                  "users": {"buyer": {"balances": {"USDT":"1000"}}, "seller": {"balances": {"BTC":"2"}},
                            "fee-seller": {"balances": {"BTC":"1"}, "takerFee":"0.002"}},
                  "commands": [
                    {"op":"new","ref":"low","user":"buyer","side":"BID","qty":"1","price":"90"},
                    {"op":"new","ref":"high","user":"buyer","side":"BID","qty":"1","price":"110"},
                    {"op":"cancel","ref":"high","user":"seller"},
                    {"op":"new","ref":"market","user":"seller","side":"ASK","qty":"2","price":"100","tif":"IOC","type":"MARKET"},
                    {"op":"new","ref":"market-default","user":"fee-seller","side":"ASK","qty":"1","tif":"IOC","type":"MARKET"}
                  ]
                }
                """);
        return cases;
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    public static final class Replay {
        private record FeeTier(int displayOrder, boolean either, BigDecimal minAssets, BigDecimal maxAssets,
                               BigDecimal minVolume, BigDecimal maxVolume, BigDecimal maker, BigDecimal taker) {
            static FeeTier parse(JsonNode tier) {
                return new FeeTier(tier.required("displayOrder").asInt(), switch (tier.required("condition").asText()) {
                    case "AND" -> false;
                    case "OR" -> true;
                    default -> throw new IllegalArgumentException("Unknown fee tier condition: " + tier.get("condition"));
                }, number(tier, "minAssets", "0"), optionalNumber(tier, "maxAssets"),
                        number(tier, "minVolume", "0"), optionalNumber(tier, "maxVolume"),
                        number(tier, "makerFee", "0"), number(tier, "takerFee", "0"));
            }

            boolean matches(BigDecimal assets, BigDecimal volume) {
                boolean assetMatch = within(assets, minAssets, maxAssets);
                boolean volumeMatch = within(volume, minVolume, maxVolume);
                return either ? assetMatch || volumeMatch : assetMatch && volumeMatch;
            }

            private static boolean within(BigDecimal value, BigDecimal min, BigDecimal max) {
                return value.compareTo(min) >= 0 && (max == null || value.compareTo(max) <= 0);
            }

            private static BigDecimal optionalNumber(JsonNode node, String field) {
                return node.hasNonNull(field) ? number(node, field, "0") : null;
            }
        }

        private record Market(Object book, Object config, String base, String quote) { }
        private record OpenOrder(String id, BigDecimal price, BigDecimal quantity, long acceptNo) { }
        private static final class Order {
            final String owner;
            final String side;
            final BigDecimal price;
            BigDecimal remaining;
            BigDecimal filled = ZERO;
            boolean canceled;

            Order(String owner, String side, BigDecimal price, BigDecimal quantity) {
                this.owner = owner;
                this.side = side;
                this.price = price;
                this.remaining = quantity;
            }

            String status() {
                if (canceled) return "CANCELED";
                if (remaining.signum() == 0) return "FILLED";
                return filled.signum() == 0 ? "NEW" : "PARTIALLY_FILLED";
            }

            void fill(BigDecimal quantity) {
                filled = filled.add(quantity);
                remaining = remaining.subtract(quantity);
                assertTrue(remaining.signum() >= 0);
            }
        }

        private final Map<String, Market> markets = new LinkedHashMap<>();
        private final Map<String, Object> positions = new TreeMap<>();
        private final Map<String, BigDecimal> funded = new TreeMap<>();
        private final Map<String, Object> rates = new HashMap<>();
        private final Map<String, Order> orders = new TreeMap<>();
        private final JdbcQuantumJournalStore journal;
        private final boolean capture;
        private Map<String, Object> pushed;

        public static void main(String[] args) throws Exception {
            for (String name : List.of("checkOrderMarket", "checkBuyFunding", "checkSellFunding", "checkOrderTicks",
                    "marketBuyLimit", "marketSellLimit", "checkTimeInForce", "checkMarketBuyLimit", "checkCanceled",
                    "checkMarketPrecision", "openMarket",
                    "reconcile", "recordBuy", "recordSell", "cancelOrder", "submitBuy", "submitSell", "submitCancel")) {
                var service = (Service) model("service.Simple" + Character.toUpperCase(name.charAt(0)) + name.substring(1))
                        .getDeclaredConstructor().newInstance();
                DefaultServiceContainer.getInstance().registerService("opexv11." + name, service);
                DefaultServiceContainer.getInstance().registerService(name, service);
            }
            if (args.length == 1 && args[0].startsWith("open-market=")) {
                Map<String, Object> configs = Map.of("baseScale", 2, "quoteScale", 4, "quantityTick", new BigDecimal("0.01"),
                        "priceTick", new BigDecimal("0.01"));
                new Replay(JSON.createObjectNode(), false);
                var config = value("Market", configs);
                assertEquals("", execute("openMarket", "config", config));
                assertEquals("", execute("openMarket", "config", value("Market", Map.of(
                        "quantityTick", new BigDecimal("0.00000001"), "priceTick", new BigDecimal("1")))));
                assertEquals("PRECISION_UNSUPPORTED", execute("openMarket", "config", value("Market", Map.of(
                        "quantityTick", new BigDecimal("0.00000001"), "priceTick", new BigDecimal("0.0000001")))));
                var facts = new TreeMap<String, Object>();
                captureFields(facts, "", config, "baseScale", "quoteScale", "quantityTick", "priceTick");
                JSON.writeValue(Path.of(args[0].substring("open-market=".length())).toFile(), facts);
                return;
            }
            if (args.length == 3) {
                hostedReplay(Path.of(args[0]), Path.of(args[1]), Path.of(args[2]));
                return;
            }
            Path cases = Path.of(args[0]);
            Path traces = Files.createDirectories(cases.resolveSibling("v011-traces"));
            String capturePath = System.getenv("OPEX_V011_CAPTURE");
            Path captures = capturePath == null ? null : Files.createDirectories(Path.of(capturePath));
            for (String name : Files.readAllLines(cases.resolve("index.txt"))) {
                var data = JSON.readTree(cases.resolve(name + ".json").toFile());
                var replay = new Replay(data, captures != null);
                var lines = new ArrayList<String>();
                var initial = captures == null ? null : replay.hostedInitial();
                var steps = new ArrayList<Map<String, Object>>();
                int step = 0;
                for (var command : data.path("commands")) {
                    try {
                        lines.add(JSON.writeValueAsString(replay.step(command, ++step, false)));
                        if (captures != null) {
                            var capture = new LinkedHashMap<String, Object>();
                            capture.put("state", replay.hostedState());
                            capture.put("command", replay.pushed);
                            steps.add(capture);
                        }
                    } catch (Exception | AssertionError failure) {
                        throw new IllegalStateException(name + " step " + step, failure);
                    }
                }
                Files.write(traces.resolve(name + ".jsonl"), lines);
                if (captures != null)
                    JSON.writeValue(captures.resolve(name + ".json").toFile(), Map.of("initial", initial, "steps", steps));
            }
        }

        private static void hostedReplay(Path cases, Path bootstrap, Path output) throws Exception {
            var deployment = JSON.readTree(bootstrap.toFile());
            try (var http = java.net.http.HttpClient.newHttpClient()) {
                var all = new TreeMap<String, List<Map<String, Object>>>();
                for (String name : Files.readAllLines(cases.resolve("index.txt"))) {
                    var data = JSON.readTree(cases.resolve(name + ".json").toFile());
                    var replay = new Replay(data, true);
                    var host = deployment.required("cases").required(name);
                    try (var binding = HostedPushBinding.install(Replay.class.getClassLoader(), "opexv11", "OrderBook",
                            java.net.URI.create(host.required("endpoint").asText()), deployment.required("release").asText(),
                            java.time.Duration.ofSeconds(10), QServiceClientSecurity.insecure())) {
                        var results = new ArrayList<Map<String, Object>>();
                        int step = 0;
                        for (var command : data.path("commands")) {
                            try {
                                var result = replay.step(command, ++step, true);
                                results.add(result);
                                // Supply the next scenario's query inputs from the actual replica snapshot.
                                var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(
                                        host.required("checkpoints").asText() + "/" + step)).GET().build();
                                var reply = http.send(request, java.net.http.HttpResponse.BodyHandlers.ofByteArray());
                                assertEquals(new String(reply.body(), java.nio.charset.StandardCharsets.UTF_8), 200, reply.statusCode());
                                var balances = JSON.readTree(reply.body()).fields();
                                while (balances.hasNext()) {
                                    var balance = balances.next();
                                    var amount = new BigDecimal(balance.getValue().asText());
                                    set(replay.positions.get(balance.getKey()), "Balance", amount);
                                    replay.journal.seedCurrentValue("localValues", "Position.balance", balance.getKey(), amount);
                                }
                            } catch (Exception | AssertionError failure) {
                                throw new IllegalStateException(name + " hosted step " + step, failure);
                            }
                        }
                        all.put(name, results);
                    }
                }
                JSON.writeValue(output.toFile(), all);
            }
        }

        Replay(JsonNode data, boolean capture) throws Exception {
            this.capture = capture;
            journal = new JdbcQuantumJournalStore(new DriverManagerJdbcDataSource("org.h2.Driver",
                    "jdbc:h2:mem:opex_v011_" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", null, null));
            DefaultTransactionManager.getInstance().setQuantumJournalStore(journal);
            var assets = new TreeSet<String>();
            for (var pair : data.path("pairs")) {
                String symbol = pair.path("pair").asText();
                var parts = symbol.split("_");
                var types = List.of(pair.path("orderTypes").asText("LIMIT_ORDER,MARKET_ORDER").split(","));
                Object config = value("Market", Map.ofEntries(
                        Map.entry("available", pair.path("available").asBoolean(true)),
                        Map.entry("baseScale", 14), Map.entry("quoteScale", 14),
                        Map.entry("priceTick", number(pair, "rightFraction", "0.01")),
                        Map.entry("quantityTick", number(pair, "leftFraction", "0.001")),
                        Map.entry("minOrder", number(pair, "minOrder", "1")),
                        Map.entry("maxOrder", number(pair, "maxOrder", "999999999999.999999")),
                        Map.entry("limitEnabled", types.contains("LIMIT_ORDER")),
                        Map.entry("marketEnabled", types.contains("MARKET_ORDER"))));
                assertEquals("openMarket " + symbol, "", execute("openMarket", "config", config));
                journal.seedCurrentValue("localValues", "MarketAccount.cash", symbol, ZERO);
                markets.put(symbol, new Market(value("MarketAccount", Map.of("symbol", symbol, "cash", ZERO)),
                        config, parts[0], parts[1]));
                assets.addAll(List.of(parts));
            }
            for (String asset : assets) fund("platform", asset, ZERO);
            for (var market : markets.values()) {
                set(market.book(), "BaseFee", positions.get("platform|" + market.base()));
                set(market.book(), "QuoteFee", positions.get("platform|" + market.quote()));
            }
            var tiers = new ArrayList<FeeTier>();
            data.path("feeTiers").forEach(tier -> tiers.add(FeeTier.parse(tier)));
            var users = data.path("users").fields();
            while (users.hasNext()) {
                var user = users.next();
                for (String asset : assets) fund(user.getKey(), asset, number(user.getValue().path("balances"), asset, "0"));
                rates.put(user.getKey(), traderRates(user.getValue(), tiers));
            }
        }

        private static Object traderRates(JsonNode user, List<FeeTier> tiers) throws Exception {
            if (tiers.isEmpty()) {
                return value("TraderContract", Map.of("makerRate", number(user, "makerFee", "0"),
                        "takerRate", number(user, "takerFee", "0")));
            }
            BigDecimal assets = number(user, "totalAssets", "0");
            BigDecimal volume = number(user, "tradeVolume", "0");
            var tier = tiers.stream().filter(candidate -> candidate.matches(assets, volume))
                    .max(Comparator.comparingInt(FeeTier::displayOrder))
                    .orElseThrow(() -> new IllegalArgumentException("No fee tier matches assets " + assets + " and volume " + volume));
            return value("TraderContract", Map.of("makerRate", tier.maker(), "takerRate", tier.taker()));
        }

        private void fund(String owner, String asset, BigDecimal balance) throws Exception {
            String account = owner + "|" + asset;
            positions.put(account, value("Position", Map.of("account", account, "trader", owner, "balance", balance)));
            journal.seedCurrentValue("localValues", "Position.balance", account, balance);
            funded.merge(asset, balance, BigDecimal::add);
        }

        private Map<String, Object> step(JsonNode command, int step, boolean hosted) throws Exception {
            pushed = null;
            String symbol = command.path("pair").asText(markets.keySet().iterator().next());
            var market = markets.get(symbol);
            String ref = command.path("ref").asText();
            String user = command.path("user").asText();
            var events = new ArrayList<String>();
            var fills = new ArrayList<String>();
            String diagnostic = "";
            if (command.path("op").asText().equals("cancel")) {
                var order = orders.get(ref);
                if (order == null) {
                    diagnostic = "ORDER_UNKNOWN";
                } else {
                    var request = value("CancelRequest", Map.of("orderId", ref, "side", order.side, "price", order.price, "trader", user));
                    var ticket = value("CancelTicket", Map.of());
                    diagnostic = execute("submitCancel", "cancellation", request, "market", market.book(), "ticket", ticket);
                    if (capture) {
                        var result = new LinkedHashMap<String, Object>();
                        result.put("ticket.cancelled", get(ticket, "Cancelled"));
                        pushed = Map.of("service", "cancelOrder", "input", Map.of("market.symbol", symbol,
                                "cancellation.orderId", ref, "cancellation.trader", user,
                                "cancellation.side", order.side, "cancellation.price", order.price), "reply", result);
                    }
                    if (!ref.equals(get(ticket, "Cancelled"))) diagnostic = "ORDER_UNKNOWN";
                    if (diagnostic.isEmpty()) {
                        order.canceled = true;
                        events.add("cancel " + ref + " " + plain(order.remaining));
                    }
                }
            } else {
                var fields = new HashMap<String, Object>();
                boolean buy = command.path("side").asText().equals("BID");
                String kind = command.path("type").asText("LIMIT");
                String tif = command.path("tif").asText("GTC");
                String pay = buy ? market.quote() : market.base();
                String receive = buy ? market.base() : market.quote();
                fields.put("orderId", ref);
                fields.put("acceptNo", step);
                var acceptedAt = command.path("at");
                fields.put("acceptTs", acceptedAt.isTextual() ? java.time.Instant.parse(acceptedAt.asText()).toEpochMilli()
                        : acceptedAt.asLong(step));
                fields.put("quantity", number(command, "qty", "0"));
                fields.put("orderType", kind);
                fields.put("tif", List.of("GTC", "IOC", "FOK", "IOC_BUDGET", "FOK_BUDGET").contains(tif) ? tif : "OTHER");
                if (command.has("price")) fields.put("price", number(command, "price", "0"));
                if (command.has("budget")) fields.put("budget", number(command, "budget", "0"));
                var request = value("OrderRequest", fields);
                Object report;
                var settlement = value("Settlement", Map.of());
                set(settlement, "Receive", positions.get(user + "|" + receive));
                try (var schedules = ScheduledServices.open()) {
                    bindMarket(schedules, symbol, market.config());
                    diagnostic = execute(buy ? "submitBuy" : "submitSell", "request", request, "rates", rates.get(user),
                            "market", market.book(), "config", market.config(),
                            "pay", positions.get(user + "|" + pay), "settlement", settlement);
                    report = schedules.result("opexv11", "report", model("model.MatchReport"));
                }
                if (diagnostic.isEmpty()) assertNotNull("scheduled report", report);
                if (!members(report, "Killed").isEmpty()) diagnostic = "FOK_SHORT";
                if (capture && (diagnostic.isEmpty() || diagnostic.equals("FOK_SHORT"))) {
                    var input = new TreeMap<String, Object>();
                    input.put("market.symbol", symbol);
                    input.put("pay.account", user + "|" + pay);
                    input.put("settlement.receive.account", user + "|" + receive);
                    captureFields(input, "request.", request,
                            "orderId", "acceptNo", "acceptTs", "price", "quantity", "tif", "budget");
                    captureFields(input, "rates.", rates.get(user), "makerRate", "takerRate");
                    var result = Map.of("report.fills", reportRows(report, "Fills", "bidId", "askId", "price", "quantity",
                                    "buyerFee", "sellerFee"),
                            "report.canceled", reportRows(report, "Canceled", "orderId", "quantity"),
                            "report.killed", reportRows(report, "Killed", "orderId", "quantity"));
                    pushed = Map.of("service", buy ? "recordBuy" : "recordSell", "input", input, "reply", result);
                }
                if (diagnostic.isEmpty()) {
                    var order = new Order(user, buy ? "BUY" : "SELL", amount(get(request, "Price")),
                            number(command, "qty", "0"));
                    assertNull(orders.put(ref, order));
                    for (Object fill : members(report, "Fills")) {
                        String bid = get(fill, "BidId").toString();
                        String ask = get(fill, "AskId").toString();
                        var quantity = amount(get(fill, "Quantity"));
                        orders.get(bid).fill(quantity);
                        orders.get(ask).fill(quantity);
                        String maker = ref.equals(bid) ? ask : bid;
                        String event = String.join(" ", ref, maker, plain(amount(get(fill, "Price"))), plain(quantity));
                        var buyerFee = amount(get(fill, "BuyerFee"));
                        var sellerFee = amount(get(fill, "SellerFee"));
                        if (buyerFee.signum() != 0 || sellerFee.signum() != 0) {
                            event += " makerFee " + plain(buy ? sellerFee : buyerFee) + " " + pay
                                    + " takerFee " + plain(buy ? buyerFee : sellerFee) + " " + receive;
                        }
                        fills.add(event);
                        events.add("trade " + event);
                    }
                    for (Object canceled : members(report, "Canceled")) {
                        String id = get(canceled, "OrderId").toString();
                        orders.get(id).canceled = true;
                        events.add("cancel " + id + " " + plain(amount(get(canceled, "Quantity"))));
                    }
                }
            }
            if (hosted) {
                var reply = new LinkedHashMap<String, Object>();
                reply.put("raw", Map.of("diagnostic", canonical(diagnostic)));
                reply.put("events", events);
                reply.put("fills", fills);
                reply.put("command", pushed);
                return reply;
            }
            return checkpoint(step, diagnostic, events, fills);
        }

        private static <T> void bindMarket(ScheduledServices.Scope scope, String symbol, T config) {
            @SuppressWarnings("unchecked")
            Class<T> type = (Class<T>) config.getClass();
            scope.bind("opexv11", "OrderBook", type, symbol, config);
        }

        private Map<String, Object> hostedInitial() throws Exception {
            var accounts = new TreeMap<String, Map<String, Object>>();
            for (var position : positions.entrySet()) {
                var fields = new TreeMap<String, Object>();
                captureFields(fields, "", position.getValue(), "trader", "balance");
                accounts.put(position.getKey(), fields);
            }
            var configs = new TreeMap<String, Map<String, Object>>();
            for (var market : markets.entrySet()) {
                var fields = new TreeMap<String, Object>();
                captureFields(fields, "", market.getValue().config(), "baseScale", "quoteScale", "quantityTick", "priceTick");
                configs.put(market.getKey(), fields);
            }
            return Map.of("positions", accounts, "markets", List.copyOf(markets.keySet()), "marketConfigs", configs);
        }

        private Map<String, Object> hostedState() throws Exception {
            var accounts = new TreeMap<String, String>();
            for (var position : positions.entrySet())
                accounts.put(position.getKey(), plain(amount(get(position.getValue(), "Balance"))));
            var books = new TreeMap<String, Object>();
            for (var market : markets.entrySet()) {
                var book = market.getValue().book();
                books.put(market.getKey(), Map.of("cash", plain(amount(get(book, "Cash"))),
                        "bids", hostedLevels(book, "Bids"), "asks", hostedLevels(book, "Asks")));
            }
            return Map.of("positions", accounts, "markets", books);
        }

        private static List<Map<String, Object>> hostedLevels(Object book, String side) throws Exception {
            var result = new ArrayList<Map<String, Object>>();
            for (Object level : members(book, side)) {
                var rows = new ArrayList<Map<String, Object>>();
                for (Object item : members(level, "Items")) {
                    var fields = new TreeMap<String, Object>();
                    captureFields(fields, "", item, "orderId", "acceptNo", "acceptTs", "price", "budget",
                            "side", "tif", "makerRate", "takerRate", "qty", "claim");
                    fields.put("improvement", plain(amount(get(item, "Improvement"))));
                    fields.put("pay", get(get(item, "Pay"), "Account"));
                    fields.put("receive", get(get(item, "Receive"), "Account"));
                    rows.add(fields);
                }
                result.add(Map.of("price", plain(amount(get(level, "Price"))), "items", rows));
            }
            return result;
        }

        private static List<Map<String, Object>> reportRows(Object report, String property, String... names) throws Exception {
            var result = new ArrayList<Map<String, Object>>();
            for (Object line : members(report, property)) {
                var fields = new TreeMap<String, Object>();
                captureFields(fields, "", line, names);
                result.add(fields);
            }
            return result;
        }

        private static void captureFields(Map<String, Object> output, String prefix, Object value, String... fields) throws Exception {
            for (String field : fields) {
                var fact = get(value, Character.toUpperCase(field.charAt(0)) + field.substring(1));
                output.put(prefix + field, switch (fact) {
                    case BigDecimal decimal -> plain(decimal);
                    case Enum<?> enumeration -> enumeration.toString();
                    case null, default -> fact;
                });
            }
        }

        private Map<String, Object> checkpoint(int step, String diagnostic, List<String> events,
                                               List<String> fills) throws Exception {
            var held = new HashMap<String, BigDecimal>();
            var depth = new ArrayList<String>();
            for (var entry : markets.entrySet()) {
                Market market = entry.getValue();
                var bids = new ArrayList<OpenOrder>();
                var asks = new ArrayList<OpenOrder>();
                BigDecimal cash = amount(get(market.book(), "Cash"));
                BigDecimal netClaims = ZERO;
                for (String side : List.of("Bids", "Asks")) {
                    boolean buy = side.equals("Bids");
                    for (Object level : members(market.book(), side)) {
                        BigDecimal price = amount(get(level, "Price"));
                        for (Object member : members(level, "Items")) {
                            String id = get(member, "OrderId").toString();
                            var quantity = amount(get(member, "Qty")).abs();
                            var claim = amount(get(member, "Claim"));
                            var order = orders.get(id);
                            assertNotNull(id, order);
                            assertFalse(order.canceled);
                            assertEquals(id, 0, order.remaining.compareTo(quantity));
                            assertBooked("QueueItem.qty", id, buy ? quantity.negate() : quantity);
                            assertBooked("QueueItem.claim", id, claim);
                            var improvement = amount(get(member, "Improvement"));
                            assertBooked("QueueItem.improvement", id, improvement);
                            var notional = quantity.multiply(price);
                            var reserved = buy ? notional.add(improvement) : quantity;
                            assertEquals(0, claim.compareTo(buy ? quantity : notional));
                            held.merge(order.owner + "|" + (buy ? market.quote() : market.base()), reserved, BigDecimal::add);
                            netClaims = buy ? netClaims.add(notional) : netClaims.subtract(claim);
                            (buy ? bids : asks).add(new OpenOrder(id, price, quantity,
                                    ((Number) get(member, "AcceptNo")).longValue()));
                        }
                    }
                }
                assertEquals("Market cash reconciles with both books", 0, cash.compareTo(netClaims));
                assertBooked("MarketAccount.cash", entry.getKey(), cash);
                assertTrue(members(market.book(), "Fresh").isEmpty());
                String prefix = markets.size() > 1 ? entry.getKey() + " " : "";
                addDepth(depth, prefix + "BID", bids, Comparator.comparing(OpenOrder::price).reversed());
                addDepth(depth, prefix + "ASK", asks, Comparator.comparing(OpenOrder::price));
            }

            var totals = new TreeMap<String, BigDecimal>();
            var balances = new TreeMap<String, String>();
            for (var entry : positions.entrySet()) {
                String account = entry.getKey();
                BigDecimal available = amount(get(entry.getValue(), "Balance"));
                assertBooked("Position.balance", account, available);
                BigDecimal reserved = held.getOrDefault(account, ZERO);
                totals.merge(account.substring(account.indexOf('|') + 1), available.add(reserved), BigDecimal::add);
                balances.put(account, account.startsWith("platform|") ? "0 / " + plain(available)
                        : plain(available) + " / " + plain(reserved));
            }
            funded.forEach((asset, amount) -> assertEquals(asset + " conserved", 0, amount.compareTo(totals.get(asset))));
            var states = new TreeMap<String, String>();
            orders.forEach((ref, order) -> states.put(ref, order.status() + " " + plain(order.filled)));
            return Map.of("step", step, "result", result(diagnostic), "events", events, "fills", fills,
                    "orders", states, "balances", balances, "depth", depth, "raw", Map.of("diagnostic", canonical(diagnostic)));
        }

        private static void addDepth(List<String> output, String side, List<OpenOrder> orders, Comparator<OpenOrder> priceOrder) {
            orders.sort(priceOrder.thenComparingLong(OpenOrder::acceptNo));
            var levels = new LinkedHashMap<String, List<String>>();
            for (var order : orders) {
                levels.computeIfAbsent(plain(order.price()), ignored -> new ArrayList<>())
                        .add(order.id() + ":" + plain(order.quantity()));
            }
            levels.forEach((price, entries) -> output.add(side + " " + price + " " + String.join(" ", entries)));
        }

        private void assertBooked(String attribute, String key, BigDecimal expected) {
            var actual = journal.findCurrentValue(attribute, key).orElse(ZERO);
            assertEquals(attribute + " " + key, 0, expected.compareTo(actual));
        }

        private static String execute(String service, Object... values) throws Exception {
            Object request = model("model." + Character.toUpperCase(service.charAt(0)) + service.substring(1) + "Request")
                    .getDeclaredConstructor().newInstance();
            for (int index = 0; index < values.length; index += 2) {
                String property = values[index].toString();
                set(request, Character.toUpperCase(property.charAt(0)) + property.substring(1), values[index + 1]);
            }
            BusinessChecks.restoreScenarioResult(null);
            try {
                GeneratedServiceEntry.executeHttp(service, request);
            } catch (RuntimeException failure) {
                for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                    if (cause instanceof BusinessTransactionRejection) return cause.getMessage();
                }
                throw failure;
            }
            var check = BusinessChecks.scenarioResult();
            return check == null || check.passed() ? "" : check.code();
        }

        private static Class<?> model(String name) throws ClassNotFoundException {
            return Class.forName("generated.opexv11." + name);
        }

        private static Object value(String name, Map<String, Object> fields) throws Exception {
            return JSON.convertValue(fields, model("model." + name));
        }

        private static List<?> members(Object value, String property) throws Exception {
            return value != null && get(value, property) instanceof List<?> list ? list : List.of();
        }

        private static Object get(Object value, String property) throws Exception {
            return value.getClass().getMethod("get" + property).invoke(value);
        }

        private static void set(Object value, String property, Object field) throws Exception {
            for (var method : value.getClass().getMethods()) {
                if (method.getName().equals("set" + property) && method.getParameterCount() == 1) {
                    try {
                        method.invoke(value, field);
                    } catch (InvocationTargetException failure) {
                        throw new IllegalStateException(property, failure.getCause());
                    }
                    return;
                }
            }
            throw new NoSuchMethodException(value.getClass().getName() + ".set" + property);
        }

        private static BigDecimal number(JsonNode node, String field, String fallback) {
            return new BigDecimal(node.path(field).asText(fallback));
        }

        private static BigDecimal amount(Object value) { return value == null ? ZERO : new BigDecimal(value.toString()); }
        private static String plain(BigDecimal value) { return value.stripTrailingZeros().toPlainString(); }

        private static String canonical(String diagnostic) {
            return switch (diagnostic) {
                case "TICK_QUANTITY", "TICK_PRICE" -> "ORDER_TICK_REJECTED";
                case "TIF_UNSUPPORTED" -> "ORDER_TIF_UNSUPPORTED";
                case "INSUFFICIENT_FUNDS" -> "QUANTUM_BOUND_REJECTED";
                case "ORDER_UNKNOWN" -> "ORDER_NOT_FOUND";
                case "MARKET_UNAVAILABLE" -> "OX002";
                case "TYPE_NOT_ALLOWED" -> "OX005";
                case "SIZE_REQUIRED" -> "OX003";
                case "BELOW_MIN_ORDER" -> "OX006";
                case "ABOVE_MAX_ORDER" -> "OX007";
                case "MARKET_IOC_REQUIRED" -> "OX012";
                case "MARKET_BUY_UNAVAILABLE" -> "OX014";
                default -> diagnostic;
            };
        }

        private static String result(String diagnostic) {
            return diagnostic.isEmpty() ? "ACCEPT" : "REJECT " + switch (canonical(diagnostic)) {
                case "OX002" -> "MARKET";
                case "OX005" -> "TYPE";
                case "OX006", "OX007" -> "NOTIONAL";
                case "QUANTUM_BOUND_REJECTED" -> "BALANCE";
                case "ORDER_TICK_REJECTED" -> "TICK";
                case "ORDER_TIF_UNSUPPORTED" -> "OPERATION_NOT_MATCHED_MATCHC";
                case "OX012" -> "ORDER_TYPE_NOT_MATCHED_MATCHC";
                case "OX014" -> "MARKET_BUY_UNAVAILABLE";
                default -> canonical(diagnostic);
            };
        }
    }
}
