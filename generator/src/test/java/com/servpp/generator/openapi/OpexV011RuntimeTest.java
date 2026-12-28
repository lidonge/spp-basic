package com.servpp.generator.openapi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.calc.CalcTree;
import com.servpp.generator.GeneratorUtil;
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
import com.servpp.service.transaction.JdbcQuantumJournalStore;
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
import java.util.regex.Pattern;
import org.apache.maven.plugin.MojoFailureException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static java.math.BigDecimal.ZERO;
import static org.junit.Assert.*;

public class OpexV011RuntimeTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void hostedPlanUsesThePhysicalDecimalOfItsInputsAndAssignmentTargets() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = copyFixture(root);
        Path phy = source.resolve("opexv11.phy");
        Files.writeString(phy, Files.readString(phy) + """

                phy { numeric {
                    override OrderRequest.quantity with decimal(8,5);
                    override Remainder.quantity with decimal(8,5);
                } }
                """);
        var inspected = new AtomicReference<SppDomain>();
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(),
                "generated", null, project -> inspected.set(project.getDomain("opexv11")));
        var domain = inspected.get();
        var group = CalcTree.map(CalcTree.map(PushGroupProjection.describe(domain), "groups"), "OrderBook");
        var schema = JSON.readTree(root.resolve("resources/META-INF/spp/domains/opexv11/push-groups.json").toFile());
        var inputs = schema.path("groups").path("OrderBook").path("services").path("recordBuy").path("inputs");
        var fields = new TreeMap<String, JsonNode>();
        inputs.forEach(field -> fields.put(field.path("path").asText(), field));
        var quantity = fields.get("request.quantity");
        assertNotNull(quantity);
        assertEquals(8, quantity.path("precision").asInt());
        assertEquals(5, quantity.path("scale").asInt());
        String java = HostedPushJava.generate(domain, "OrderBook", group).java();
        int remainder = java.indexOf("class Row_Remainder ");
        assertTrue(remainder >= 0);
        assertTrue(java.substring(remainder).contains("private long field_quantity = HostedPushNumbers.ABSENT"));
        assertTrue(java.contains("call.inputWord(") && java.contains(", 5, 100000000L, RoundingMode.DOWN)"));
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
        for (String service : List.of("recordBuy", "recordSell", "matchBooks", "settleBooks")) {
            int start = java.indexOf("private static void run_" + service + "(");
            int end = java.indexOf("private static ", start + 1);
            assertTrue(service, start >= 0 && end > start);
            assertFalse(service, java.substring(start, end).contains("BigDecimal"));
        }
        // plain numeric fields not declared nullable read 0 when unset, as on every other target
        for (String plain : List.of("left", "gain", "release", "doneAt"))
            assertFalse(plain, java.matches("(?s).*requiredWideHigh\\(\\w+\\.field_" + plain + "_hi\\).*"));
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
        String group = "push group OrderBook services recordBuy, recordSell, matchBooks, settleBooks, closeOrders";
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
        // SPI 2: the row keeps the ordinal of a quantum field, its value is in the space
        assertTrue(pushed.contains("private int qord_qty = HostedPushRow.NO_ORDINAL;"));
        assertFalse(pushed.contains("field_qty_hi") || pushed.contains("field_qty_lo"));
        assertTrue(pushed.contains("field_acceptNo") && !pushed.contains("field_priority"));
        assertTrue(pushed.contains("HostedPushNumbers.productHigh("));
        assertTrue(pushed.contains(".field_bids.range("));
        assertTrue(pushed.contains("call.retirementCandidate("));
        assertTrue(pushed.contains("call.beforeWord("));
        assertTrue(pushed.contains("call.beforeWide("));
        assertTrue(pushed.contains("call.output(0,"));
        assertTrue(pushed.contains("boolean publishesLadder(String service)"));
        assertTrue(pushed.contains("if (!call.ladderPublished()) book_recordBuy("));
        assertTrue(pushed.contains("if (!call.ladderPublished()) book_recordSell("));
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
        assertTrue(pushed.contains("run_matchBooks(call, parameter_$sppSchedule0, parameter_market, parameter_$sppSchedule1);"));

        Files.writeString(app, original + group + strict);
        var error = assertThrows(MojoFailureException.class,
                () -> GeneratorUtil.execute(source.toFile(), yaml, java, "generated"));
        assertTrue(error.getMessage(), error.getMessage().contains("PUSH_GROUP_STRUCTURE_HOME")
                && error.getMessage().contains("MarketAccount") && error.getMessage().contains("cancelOrder"));
    }

    /** A calculate in a push group runs only as a scheduled step, and a scenario cannot call a step. */
    @Test public void aGroupCalculateRunsOnlyAsAScheduledStep() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = copyFixture(root);
        Path app = source.resolve("opexv11.app");
        String text = Files.readString(app);
        String close = "schedule closeOrders(market) after settleBooks;\n";
        assertTrue(text.contains(close));
        Files.writeString(app, text.replace(close, ""));
        var unscheduled = assertThrows(MojoFailureException.class, () -> GeneratorUtil.execute(source.toFile(),
                root.resolve("yaml").toFile(), root.resolve("java").toFile(), "generated"));
        assertTrue(unscheduled.getMessage(), unscheduled.getMessage().contains("[PUSH_GROUP_SERVICE] Calculate closeOrders"));
        Files.writeString(app, text);
        Path spp = source.resolve("opexv11.spp");
        Files.writeString(spp, Files.readString(spp)
                + "\nScenario settleNow(MarketAccount, MatchReport) {\n    transaction {\n        settleBooks(market, report);\n    }\n}\n");
        var called = assertThrows(MojoFailureException.class, () -> GeneratorUtil.execute(source.toFile(),
                root.resolve("yaml").toFile(), root.resolve("java").toFile(), "generated"));
        assertTrue(called.getMessage(), called.getMessage().contains("[PUSH_GROUP_SERVICE] settleBooks is a scheduled step"));
    }

    /** A push group member runs once per command: a scenario loop cannot call it per item. */
    @Test public void aGroupMemberIsNeverCalledInAScenarioLoop() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = copyFixture(root);
        Path spp = source.resolve("opexv11.spp");
        Files.writeString(spp, Files.readString(spp) + "\nScenario closeEach(CancelTicket[], MarketAccount) {\n"
                + "    for (ticket : tickets, max 3) {\n        checkCanceled(ticket);\n        closeOrders(market);\n    }\n}\n");
        var looped = assertThrows(MojoFailureException.class, () -> GeneratorUtil.execute(source.toFile(),
                root.resolve("yaml").toFile(), root.resolve("java").toFile(), "generated"));
        assertTrue(looped.getMessage(), looped.getMessage().contains("[PUSH_GROUP_SERVICE] closeOrders of OrderBook is called inside a scenario loop"));
    }

    @Test public void hashIndexOnlyWhenTheKeyFieldIsNeverWrittenAfterAppend() throws Exception {
        String immutable = generateOrderBook(null);
        assertTrue(immutable, immutable.contains(".eqLookup("));
        assertTrue(immutable.contains("hasEqLookup()"));
        // A write to the key field of a published element in any service: back to the scan, no hash lookup at all.
        String written = generateOrderBook(spp -> spp.replace(
                "        QueueItem item = level.items[orderId == cancellation.orderId].first;\n",
                "        QueueItem item = level.items[orderId == cancellation.orderId].first;\n"
                        + "        if (item != null) item.orderId = cancellation.orderId;\n"));
        assertFalse(written, written.contains(".eqLookup(") || written.contains("hasEqLookup()"));
        assertTrue(written.contains("lookup_"));
    }

    /**
     * x.abs reaches the compiler as the internal operation .abs. In a hosted push source it must produce what the retired
     * function form abs(x) produced (the wide-word absolute block below, captured from that form): the hosted class policy
     * rejects CalcNumbers and BigDecimal.unscaledValue, which the generic decimal-math path emits.
     */
    @Test public void postfixAbsGeneratesTheHostedCodeOfTheFunctionForm() throws Exception {
        String java = generateOrderBook(null);
        assertFalse(java, java.contains("CalcNumbers") || java.contains("unscaledValue"));
        var start = Pattern.compile("long \\$q(\\d+) = quantumHigh\\$\\(call, local_incoming\\.qord_qty\\);").matcher(java);
        assertTrue(start.find());
        int first = Integer.parseInt(start.group(1));
        String absolute = String.join("\n",
                "long local_need_hi, local_need_lo;",
                "{",
                "long $q%1$d = quantumHigh$(call, local_incoming.qord_qty);",
                "long $h%2$d = $q%1$d == HostedPushNumbers.ABSENT_HIGH ? 0 : $q%1$d; "
                        + "long $l%3$d = $q%1$d == HostedPushNumbers.ABSENT_HIGH ? 0 : quantumLow$(call);",
                "boolean $n%4$d = $h%2$d < 0;",
                "long $h%5$d = $n%4$d ? HostedPushNumbers.negateHighChecked($h%2$d, $l%3$d) : $h%2$d; "
                        + "long $l%6$d = $n%4$d ? -$l%3$d : $l%3$d;",
                "HostedPushNumbers.checkWideHigh($h%5$d, $l%6$d, 32);",
                "local_need_hi = $h%5$d; local_need_lo = $l%6$d;",
                "}").formatted(first, first + 1, first + 2, first + 3, first + 4, first + 5);
        assertTrue(java, java.contains(absolute));
        // one quantumWide per 128-bit value; the low word is the low word of that read
        assertFalse(java, java.contains("quantumLow$(call, "));
        String high = "quantumHigh$(call, ", low = "quantumLow$(call)";
        assertEquals((java.length() - java.replace(high, "").length()) / high.length(),
                (java.length() - java.replace(low, "").length()) / low.length());
        assertTrue(java, java.contains("long[] words = call.wideScratch();\n    call.quantumWide(ordinal, words);\n    return words[0];"));
    }

    /** Sink rule: the order-book push group is a QService sink; a central quantum store must be a compile error. */
    @Test public void pushGroupSinkIsRejectedUnderACentralQuantumStore() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = copyFixture(root);
        Path app = source.resolve("opexv11.app");
        String original = Files.readString(app);
        String local = "application opexv11App { deploy opexv11; }";
        assertTrue(original.contains(local));
        Files.writeString(app, original.replace(local, "application opexv11App { environment develop { deploy opexv11;"
                + " quantum { system: UNIFIED_STORE; resource: localValues; } } }"));
        var error = assertThrows(MojoFailureException.class, () -> GeneratorUtil.execute(source.toFile(),
                root.resolve("yaml").toFile(), root.resolve("java").toFile(), "generated"));
        assertTrue(error.getMessage(), error.getMessage().contains("[SPP_SINK_PHY_UNSUPPORTED]")
                && error.getMessage().contains("APP `push group OrderBook`")
                && error.getMessage().contains("quantum system UNIFIED_STORE (central quantum store) of environment develop")
                && error.getMessage().contains("opexv11.app"));
    }

    private String generateOrderBook(java.util.function.UnaryOperator<String> edit) throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = copyFixture(root);
        if (edit != null) {
            Path spp = source.resolve("opexv11.spp");
            String text = Files.readString(spp);
            String edited = edit.apply(text);
            assertNotEquals("fixture edit must apply", text, edited);
            Files.writeString(spp, edited);
        }
        var inspected = new AtomicReference<SppDomain>();
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), root.resolve("java").toFile(),
                "generated", null, project -> inspected.set(project.getDomain("opexv11")));
        var domain = inspected.get();
        var group = CalcTree.map(CalcTree.map(PushGroupProjection.describe(domain), "groups"), "OrderBook");
        return HostedPushJava.generate(domain, "OrderBook", group).java();
    }

    /**
     * NGR LocalTx: the order scenarios call the hosted-push updates on a LocalTx block (their $body hands a bound call
     * to QService and registers no argument restore), and the check-only openMarket block runs on a LocalTx too.
     */
    @Test public void hostedPushAndCheckOnlyBlocksRunOnLocalTx() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = copyFixture(root);
        Path out = root.resolve("java");
        GeneratorUtil.execute(source.toFile(), root.resolve("yaml").toFile(), out.toFile(), "generated", null, project -> { });
        for (String scenario : List.of("SubmitBuy", "SubmitSell", "SubmitCancel", "OpenMarket")) {
            String java = Files.readString(generated(out, "Simple" + scenario + ".java"));
            assertFalse(scenario, java.contains("ScenarioTx"));
            assertTrue(scenario, java.contains("com.servpp.service.ngr.LocalBlocks.localBlock("));
        }
        String submitBuy = Files.readString(generated(out, "SimpleSubmitBuy.java"));
        assertTrue(submitBuy, submitBuy.contains("ScheduledServices.managedCall(recordBuy, () -> { "));
        assertTrue(submitBuy, submitBuy.contains("recordBuy.$body($sppTx"));
        assertTrue(submitBuy, submitBuy.contains("LocalBlocks.schedules(recordBuy, new Object[]{"));
        for (String update : List.of("SimpleRecordBuy.java", "SimpleRecordSell.java", "SimpleCancelOrder.java", "SimpleSettleBooks.java")) {
            String java = Files.readString(generated(out, update));
            assertTrue(update, java.contains("public void $body(com.servpp.service.ngr.LocalTx $sppTx"));
            assertTrue(update, java.contains("com.servpp.service.transaction.HostedPushBinding.invoke("));
            assertFalse(update, java.contains("ArgumentRestore"));
        }
    }

    private static Path generated(Path root, String file) throws Exception {
        try (var files = Files.walk(root)) {
            return files.filter(path -> path.getFileName().toString().equals(file)).findFirst()
                    .orElseThrow(() -> new AssertionError("not generated: " + file));
        }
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

    static Path writeBidSweep(Path root) throws Exception {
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

    private static Path writeCases(Path root) throws Exception {
        Path cases = writeBidSweep(root);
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
}
