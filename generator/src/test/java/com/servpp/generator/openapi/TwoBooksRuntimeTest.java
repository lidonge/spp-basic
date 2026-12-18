package com.servpp.generator.openapi;

import com.servpp.service.AtomicService;
import com.servpp.service.runtime.GeneratedServiceEntry;
import com.servpp.service.server.DefaultServiceContainer;
import com.servpp.service.transaction.SourceTransactionBoundary;
import com.servpp.service.transaction.TransactionMode;
import com.servpp.service.transaction.TransactionPropagation;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class TwoBooksRuntimeTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void compilesAndRunsTwoBooksOnTheGenericRuntime() throws Exception { run("memory"); }

    @Test public void verifiesQuantumBalancesInTheH2Journal() throws Exception { run("jdbc"); }

    private void run(String backend) throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = Files.createDirectory(root.resolve("source"));
        for (String file : List.of("books.spp", "books.app", "books.phy")) {
            try (var input = getClass().getResourceAsStream("/v011-two-books/" + file)) {
                if (input == null) throw new IOException("Missing fixture " + file);
                Files.copy(input, source.resolve(file));
            }
        }
        GeneratedDatabaseFixture.run(root, source, "books", Fixture.class, backend);
    }

    public static final class Fixture {
        private final Object market = create("MarketAccount", "Symbol", "BASEQUOTE", "Cash", BigDecimal.ZERO);
        private final Object config = create("Market", "BaseScale", 2, "QuoteScale", 2);
        private final Object rates = create("TraderContract", "MakerRate", amount("0.01"), "TakerRate", amount("0.02"));
        private final Object feeBase = create("FeeBaseAccount", "Account", "base-fees", "Balance", BigDecimal.ZERO);
        private final Object feeQuote = create("FeeQuoteAccount", "Account", "quote-fees", "Balance", BigDecimal.ZERO);
        private final Object report = create("MatchReport");
        private final java.util.List<Order> orders = new java.util.ArrayList<>();
        private record Order(Object request, Object pay, Object receive, boolean buy) { }

        private final com.servpp.service.transaction.JdbcQuantumJournalStore jdbc;

        private Fixture(String backend) {
            if (!backend.equals("jdbc")) {
                jdbc = null;
                return;
            }
            var source = new com.servpp.service.jdbc.DriverManagerJdbcDataSource("org.h2.Driver",
                    "jdbc:h2:mem:books_" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", null, null);
            jdbc = new com.servpp.service.transaction.JdbcQuantumJournalStore(source);
            com.servpp.service.ngr.QuantumStores.process().setQuantumJournalStore(jdbc);
            jdbc.seedCurrentValue("books", "MarketAccount.cash", "BASEQUOTE", BigDecimal.ZERO);
        }

        public static void main(String[] args) throws Exception {
            new Fixture(args[0]).priceTimeAndCancellation();
            new Fixture(args[0]).oppositeMakerAndFok();
            new Fixture(args[0]).arrivalExample(false, "346.55", "early");
            new Fixture(args[0]).arrivalExample(true, "350", "late");
            new Fixture(args[0]).stalePlanCannotFillAFokPartly();
            new Fixture(args[0]).cancelledAskFailsTheFokRound();
        }

        private Order order(boolean buy, String name, long no, long ts, String limit, String quantity, String tif) {
            Order order = new Order(create("OrderRequest", "OrderId", name, "AcceptNo", no, "AcceptTs", ts,
                    "Price", amount(limit), "Quantity", amount(quantity), "Tif", code("TimeInForce", tif)),
                    create("PayPosition", "Account", name, "Balance", buy ? amount("10000") : amount("100")),
                    create("ReceivePosition", "Account", name, "Balance", BigDecimal.ZERO), buy);
            orders.add(order);
            if (jdbc != null) jdbc.seedCurrentValue("books", "PayPosition.balance", name, number(get(order.pay(), "Balance")));
            return order;
        }

        private void record(Order order) {
            String side = order.buy() ? "Buy" : "Sell";
            execute("record" + side, () -> calculate("finishRecord" + side, order.request(), market),
                    order.request(), rates, order.pay(), order.receive(), market);
            conserve();
        }

        private void reconcile() {
            // A-536: the round computes first (matchBooks), then its transaction only moves positions (settleBooks).
            calculate("matchBooks", config, market, report);
            execute("settleBooks", market, feeBase, feeQuote, report);
            conserve();
        }

        private void cancel(Order order) {
            Object cancellation = create("CancelRequest", "OrderId", get(order.request(), "OrderId"),
                    "Price", get(order.request(), "Price"), "Side", code("OrderSide", order.buy() ? "BUY" : "SELL"));
            Object ticket = create("CancelTicket");
            calculate("planCancel", cancellation, market, ticket);
            execute("cancelOrder", () -> calculate("finishCancel", cancellation, market, ticket),
                    cancellation, market, ticket);
            assertEquals(get(order.request(), "OrderId"), get(ticket, "Cancelled"));
            conserve();
        }

        private void priceTimeAndCancellation() {
            Order older = order(false, "S1", 1, 10, "346.55", "2", "GTC");
            Order younger = order(false, "S2", 2, 10, "346.55", "1", "GTC");
            Order worse = order(false, "S3", 3, 11, "349", "3", "GTC");
            record(younger);
            record(worse);
            record(older);
            Order buy = order(true, "B1", 4, 12, "350", "5", "GTC");
            record(buy);
            reconcile();
            var fills = members(report, "Fills");
            assertEquals(List.of("S1", "S2", "S3"), fills.stream().map(fill -> get(fill, "AskId")).toList());
            equalsAmount("346.55", get(fills.getFirst(), "Price"));
            equalsAmount("349", get(fills.getLast(), "Price"));
            assertEquals(0, members(market, "Bids").size());
            assertEquals(1, members(market, "Asks").size());
            assertEquals(1, members(members(market, "Asks").getFirst(), "Items").size());
            cancel(worse);
            assertEquals(0, members(market, "Asks").size());
            record(order(false, "S4", 5, 13, "340", "1", "GTC"));
            Order ioc = order(true, "B2", 6, 14, "350", "2", "IOC");
            record(ioc);
            reconcile();
            equalsAmount("1", get(report, "Remaining"));
            cancel(ioc);
            equalsAmount("9660", get(ioc.pay(), "Balance"));
            equalsAmount("0.98", get(ioc.receive(), "Balance"));
            assertEquals(0, members(market, "Bids").size());
        }

        private void arrivalExample(boolean sameRound, String price, String seller) {
            record(order(false, "early", 1, 1, "346.55", "1", "GTC"));
            record(order(true, "buyer", 2, 2, "350", "1", "GTC"));
            if (!sameRound) reconcile();
            record(order(false, "late", 3, 3, "346", "1", "GTC"));
            reconcile();
            var fill = members(report, "Fills").getFirst();
            assertEquals(seller, get(fill, "AskId"));
            equalsAmount(price, get(fill, "Price"));
        }

        private void oppositeMakerAndFok() throws Exception {
            var first = order(true, "B1", 1, 10, "350", "1", "GTC");
            var second = order(false, "S1", 2, 10, "346", "1", "GTC");
            record(second);
            record(first);
            reconcile();
            equalsAmount("350", get(members(report, "Fills").getFirst(), "Price"));
            assertEquals(0, members(market, "Bids").size());
            assertEquals(0, members(market, "Asks").size());

            var ask = order(false, "S2", 3, 11, "346", "1", "GTC");
            record(ask);
            var fok = order(true, "B2", 4, 12, "350", "2", "FOK");
            Object request = create("FillOrKillRequest", "Request", fok.request(), "Rates", rates,
                    "Pay", fok.pay(), "Receive", fok.receive(), "Market", market, "Config", config,
                    "FeeBase", feeBase, "FeeQuote", feeQuote, "Report", report);
            for (String name : List.of("planFill", "verifyFull", "recordBuy", "finishRecordBuy", "matchBooks", "killShort", "settleBooks", "closeFok"))
                DefaultServiceContainer.getInstance().registerService(name, service(name));
            var scenario = com.servpp.service.server.DefaultServiceContainer.construct(Class.forName("generated.books.service.SimpleFillOrKill"), com.servpp.service.server.DefaultServiceContainer.getInstance());
            DefaultServiceContainer.getInstance().registerService("fillOrKill", scenario);
            GeneratedServiceEntry.executeHttp("fillOrKill", request);
            assertEquals(1, members(market, "Asks").size());
            assertEquals(0, members(market, "Bids").size());
            assertEquals(1, members(report, "Fills").size());
            equalsAmount("10000", get(fok.pay(), "Balance"));
            equalsAmount("0", get(fok.receive(), "Balance"));
            if (jdbc != null) assertTrue(jdbc.findCurrentValue("QueueItem.qty", "B2").isEmpty());
            conserve();

            invoke(fok.request(), "setQuantity", BigDecimal.ONE);
            GeneratedServiceEntry.executeHttp("fillOrKill", request);
            assertEquals(0, members(market, "Asks").size());
            assertEquals(0, members(market, "Bids").size());
            assertEquals(2, members(report, "Fills").size());
            equalsAmount("9654", get(fok.pay(), "Balance"));
            equalsAmount("0.98", get(fok.receive(), "Balance"));
            conserve();
        }

        // A-536: the FOK round is planned on a snapshot; a rival takes part of the ask before it commits. The stale round
        // must fail whole (nothing moves); matched again, the FOK is killed and fully released.
        private void stalePlanCannotFillAFokPartly() {
            record(order(false, "S1", 1, 10, "346", "2", "GTC"));
            Order fok = order(true, "F1", 2, 11, "350", "2", "FOK");
            Object plan = create("MatchReport");
            calculate("planFill", fok.request(), market, plan);
            equalsAmount("0", get(plan, "Remaining"));
            record(fok);
            calculate("matchBooks", config, market, plan);
            calculate("killShort", fok.request(), plan);
            equalsAmount("2", get(members(plan, "Fills").getFirst(), "Quantity"));
            record(order(true, "R1", 3, 12, "360", "1", "GTC"));
            reconcile();
            assertEquals(List.of("R1"), members(report, "Fills").stream().map(fill -> get(fill, "BidId")).toList());
            assertThrows(com.servpp.service.transaction.QuantumConstraintRejection.class, () -> settleFok(fok, plan));
            equalsAmount("0", get(fok.receive(), "Balance"));
            equalsAmount("-2", get(members(members(market, "Bids").getLast(), "Items").getFirst(), "Qty"));
            conserve();
            Object again = create("MatchReport");   // the retried round plans afresh
            calculate("matchBooks", config, market, again);
            calculate("killShort", fok.request(), again);
            equalsAmount("2", get(again, "Remaining"));
            settleFok(fok, again);
            equalsAmount("10000", get(fok.pay(), "Balance"));
            equalsAmount("0", get(fok.receive(), "Balance"));
            assertEquals(0, members(market, "Bids").size());
            conserve();
        }

        // The same with the ask cancelled after matchBooks: settleBooks cannot find it, closeFok's check fails the round.
        private void cancelledAskFailsTheFokRound() {
            Order ask = order(false, "S1", 1, 10, "346", "1", "GTC");
            record(ask);
            Order fok = order(true, "F1", 2, 11, "350", "1", "FOK");
            Object plan = create("MatchReport");
            calculate("planFill", fok.request(), market, plan);
            record(fok);
            calculate("matchBooks", config, market, plan);
            calculate("killShort", fok.request(), plan);
            assertEquals(1, members(plan, "Fills").size());
            cancel(ask);
            assertThrows(com.servpp.service.transaction.QuantumConstraintRejection.class, () -> settleFok(fok, plan));
            conserve();
            Object again = create("MatchReport");
            calculate("matchBooks", config, market, again);
            calculate("killShort", fok.request(), again);
            settleFok(fok, again);
            equalsAmount("10000", get(fok.pay(), "Balance"));
            assertEquals(0, members(market, "Bids").size());
            conserve();
        }

        private void settleFok(Order fok, Object plan) {
            var settle = service("settleBooks");
            var close = service("closeFok");
            GeneratedServiceEntry.inTestScenario(() -> {
                SourceTransactionBoundary.execute(TransactionPropagation.REQUIRED, TransactionMode.QUANTUM, () -> {
                    Object[] settled = {market, feeBase, feeQuote, plan};
                    Object[] closed = {fok.request(), market, plan};
                    com.servpp.service.ngr.LocalBlocks.single(settle, settled, null, true, () -> invoke(settle, "settleBooks", settled));
                    com.servpp.service.ngr.LocalBlocks.single(close, closed, null, true, () -> invoke(close, "closeFok", closed));
                });
                return null;
            });
        }

        private void conserve() {
            BigDecimal base = number(get(feeBase, "Balance"));
            BigDecimal quote = number(get(feeQuote, "Balance")).add(number(get(market, "Cash")));
            for (Order order : orders) {
                base = base.add(number(get(order.buy() ? order.receive() : order.pay(), "Balance")));
                quote = quote.add(number(get(order.buy() ? order.pay() : order.receive(), "Balance")));
            }
            for (String side : List.of("Bids", "Asks")) for (Object level : members(market, side)) {
                for (Object item : members(level, "Items")) {
                    base = base.add(number(get(item, "Qty")));
                    if (side.equals("Bids")) base = base.add(number(get(item, "Claim")));
                    else quote = quote.add(number(get(item, "Claim")));
                }
            }
            equalsAmount(Long.toString(100 * orders.stream().filter(order -> !order.buy()).count()), base);
            equalsAmount(Long.toString(10000 * orders.stream().filter(Order::buy).count()), quote);
            if (jdbc != null) {
                matchesDatabase("MarketAccount.cash", "BASEQUOTE", get(market, "Cash"));
                for (Order order : orders) {
                    String key = get(order.request(), "OrderId").toString();
                    matchesDatabase("PayPosition.balance", key, get(order.pay(), "Balance"));
                    matchesDatabase("ReceivePosition.balance", key, get(order.receive(), "Balance"));
                }
                matchesDatabase("FeeBaseAccount.balance", "base-fees", get(feeBase, "Balance"));
                matchesDatabase("FeeQuoteAccount.balance", "quote-fees", get(feeQuote, "Balance"));
            }
        }

        private void matchesDatabase(String attribute, String key, Object expected) {
            equalsAmount(number(expected).toPlainString(), jdbc.findCurrentValue(attribute, key).orElse(BigDecimal.ZERO));
        }

        private static void execute(String name, Object... arguments) {
            execute(name, () -> {}, arguments);
        }

        private static void execute(String name, Runnable finish, Object... arguments) {
            var service = service(name);
            GeneratedServiceEntry.inTestScenario(() -> {
                // One quantum update in a declared QUANTUM transaction, as a generated single call runs it (NGR).
                SourceTransactionBoundary.execute(TransactionPropagation.REQUIRED, TransactionMode.QUANTUM,
                        () -> {
                            com.servpp.service.ngr.LocalBlocks.single(service, arguments, null, true, () -> invoke(service, name, arguments));
                            finish.run();
                        });
                return null;
            });
        }

        private static void calculate(String name, Object... arguments) {
            var service = service(name);
            GeneratedServiceEntry.inTestScenario(() -> invoke(service, name, arguments));
        }

        private static AtomicService service(String name) {
            return (AtomicService) construct("generated.books.service.Simple" + Character.toUpperCase(name.charAt(0)) + name.substring(1));
        }

        private static Object create(String name, Object... facts) {
            Object value = construct("generated.books.model." + name);
            for (int i = 0; i < facts.length; i += 2) invoke(value, "set" + facts[i], facts[i + 1]);
            return value;
        }

        private static Object construct(String type) {
            try { Class<?> c = Class.forName(type); return c.getName().contains(".service.Simple") ? com.servpp.service.server.DefaultServiceContainer.construct(c, com.servpp.service.server.DefaultServiceContainer.getInstance()) : c.getDeclaredConstructor().newInstance(); }
            catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
        }

        private static Object code(String type, String name) {
            try {
                return Class.forName("generated.books.model." + type).getField(name).get(null);
            } catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
        }

        private static Object get(Object value, String property) { return invoke(value, "get" + property); }
        private static List<?> members(Object value, String property) {
            return get(value, property) instanceof List<?> list ? list : List.of();
        }

        private static Object invoke(Object value, String name, Object... arguments) {
            for (var method : value.getClass().getMethods()) {
                if (!method.getName().equals(name) || method.getParameterCount() != arguments.length) continue;
                try { return method.invoke(value, arguments); }
                catch (InvocationTargetException failure) {
                    if (failure.getCause() instanceof RuntimeException runtime) throw runtime;
                    if (failure.getCause() instanceof Error error) throw error;
                    throw new AssertionError(failure.getCause());
                } catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
            }
            throw new AssertionError(value.getClass().getName() + "." + name);
        }

        private static BigDecimal amount(String value) { return new BigDecimal(value); }
        private static BigDecimal number(Object value) { return value == null ? BigDecimal.ZERO : amount(value.toString()); }
        private static void equalsAmount(String expected, Object actual) {
            assertEquals("Expected " + expected + ", got " + actual, 0, amount(expected).compareTo(number(actual)));
        }
    }
}
