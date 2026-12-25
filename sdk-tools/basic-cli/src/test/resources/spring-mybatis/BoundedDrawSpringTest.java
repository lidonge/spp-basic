package com.servpp.generated.purse;

import com.servpp.generated.BusinessException;
import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bound-rejection replay on Spring: a step whose transfer is refused by its bound (QUANTUM_BOUND_REJECTED) is replayed like an optimistic-step
 * version conflict. A sweep computes its amount from the wallet it read; an injected committed move between that read
 * and the transfer makes the amount stale, the bound rejects it, and the replay reads again.
 */
@SpringBootTest
@org.springframework.context.annotation.Import(BoundedDrawSpringTest.Interference.class)
class BoundedDrawSpringTest {
    /** Moves of 10 from the wallet named {@link #TARGET} to its sink, one after each of the next reads of that wallet. */
    static final AtomicInteger INTERFERE = new AtomicInteger();
    static volatile String TARGET = "";
    static final Map<String, AtomicInteger> READS = new ConcurrentHashMap<>();

    @org.springframework.boot.test.context.TestConfiguration
    static class Interference {
        @org.springframework.context.annotation.Bean
        static org.springframework.beans.factory.config.BeanPostProcessor interfere(
                org.springframework.beans.factory.ObjectProvider<JdbcTemplate> jdbc) {
            return new org.springframework.beans.factory.config.BeanPostProcessor() {
                @Override public Object postProcessAfterInitialization(Object bean, String name) {
                    if (!(bean instanceof WalletMapper mapper)) return bean;
                    return java.lang.reflect.Proxy.newProxyInstance(WalletMapper.class.getClassLoader(), new Class<?>[]{WalletMapper.class},
                            (proxy, method, arguments) -> {
                                Object result;
                                try { result = method.invoke(mapper, arguments); }
                                catch (java.lang.reflect.InvocationTargetException failure) { throw failure.getCause(); }
                                if (method.getName().equals("selectReadWallet")) {
                                    String code = String.valueOf(arguments[0]);
                                    READS.computeIfAbsent(code, key -> new AtomicInteger()).incrementAndGet();
                                    if (code.equals(TARGET) && INTERFERE.getAndDecrement() > 0) {
                                        jdbc.getObject().update("UPDATE \"WALLET\" SET \"CASH\" = \"CASH\" - 10 WHERE \"CODE\" = ?", code);
                                        jdbc.getObject().update("UPDATE \"SINK\" SET \"CASH\" = \"CASH\" + 10 WHERE \"CODE\" = ?", code + "S");
                                    }
                                }
                                return result;
                            });
                }
            };
        }
    }

    @Autowired JdbcTemplate db;
    @Autowired OpenWalletService openWallet;
    @Autowired OpenSinkService openSink;
    @Autowired SweepService sweep;
    @Autowired SpendService spend;
    @Autowired SpendCappedService spendCapped;
    @Autowired FillService fill;

    private void open(String code, long cash) {
        var wallet = new Wallet(); wallet.setCode(code); wallet.setCash(cash);
        openWallet.openWallet(wallet, new Ask());
        for (String sink : new String[]{"S", "R"}) {
            var s = new Sink(); s.setCode(code + sink); s.setLabel(sink); s.setCash(sink.equals("R") ? 1000L : 0L);
            openSink.openSink(s, new Ask());
        }
    }

    private long cash(String table, String code) {
        return db.queryForObject("SELECT \"CASH\" FROM \"" + table + "\" WHERE \"CODE\" = ?", Long.class, code);
    }

    private static Wallet wallet(String code) { var w = new Wallet(); w.setCode(code); return w; }
    private static Sink sink(String code) { var s = new Sink(); s.setCode(code); return s; }
    private static Ask ask(long want, long amount) { var a = new Ask(); a.setWant(want); a.setAmount(amount); return a; }

    @Test void staleSweepIsReplayedOnce() {
        open("A", 50);
        TARGET = "A"; INTERFERE.set(1);
        sweep.sweep(wallet("A"), sink("AS"), ask(0, 0));
        assertEquals(2, READS.get("A").get());
        assertEquals(0, cash("WALLET", "A"));
        assertEquals(50, cash("SINK", "AS"));
    }

    @Test void staleThroughTheWholeBudgetReturnsTheBoundRejection() {
        open("B", 50);
        TARGET = "B"; INTERFERE.set(4);
        var rejected = assertThrows(BusinessException.class, () -> sweep.sweep(wallet("B"), sink("BS"), ask(0, 0)));
        assertEquals("QUANTUM_BOUND_REJECTED", rejected.getMessage());
        assertTrue(rejected.isBoundRejection());
        assertEquals(4, READS.get("B").get());
        // Only the injected moves landed; every attempt rolled back.
        assertEquals(10, cash("WALLET", "B"));
        assertEquals(40, cash("SINK", "BS"));
    }

    @Test void explicitRejectionWithTheSameCodeIsNotReplayed() {
        open("C", 50);
        var rejected = assertThrows(BusinessException.class, () -> spendCapped.spendCapped(wallet("C"), sink("CS"), ask(101, 1)));
        assertEquals("QUANTUM_BOUND_REJECTED", rejected.getMessage());
        assertFalse(rejected.isBoundRejection());
        assertEquals(1, READS.get("C").get());
        assertEquals(50, cash("WALLET", "C"));
        assertEquals(0, cash("SINK", "CS"));
    }

    private static final int THREADS = 8, ROUNDS = 10;

    private Map<String, Integer> race(BiFunction<Integer, Integer, String> attempt) throws Exception {
        var outcomes = new ConcurrentHashMap<String, Integer>();
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(THREADS);
        var futures = new ArrayList<java.util.concurrent.Future<?>>();
        for (int t = 0; t < THREADS; t++) {
            int thread = t;
            futures.add(pool.submit(() -> {
                start.await();
                for (int r = 0; r < ROUNDS; r++) outcomes.merge(attempt.apply(thread, r), 1, Integer::sum);
                return null;
            }));
        }
        start.countDown();
        for (var future : futures) future.get(120, TimeUnit.SECONDS);
        pool.shutdown();
        return new TreeMap<>(outcomes);
    }

    private static String outcome(Runnable call) {
        try { call.run(); return "accepted"; }
        catch (BusinessException rejected) { return "rejected " + rejected.getMessage(); }
        catch (RuntimeException failure) { return failure.toString(); }
    }

    /** The journaled movements of a position add up to its change. */
    private long journaled(String attribute, String code) {
        return db.queryForObject("SELECT COALESCE(SUM(CASE WHEN \"DESTINATION_ATTRIBUTE\" = ? AND \"DESTINATION_KEY\" = ? THEN CAST(\"AMOUNT\" AS BIGINT) ELSE 0 END)"
                + " - SUM(CASE WHEN \"SOURCE_ATTRIBUTE\" = ? AND \"SOURCE_KEY\" = ? THEN CAST(\"AMOUNT\" AS BIGINT) ELSE 0 END), 0) FROM \"SPP_TRANSFER_JOURNAL\"",
                Long.class, attribute, code, attribute, code);
    }

    @Test void concurrentSweepsConserveTheWallet() throws Exception {
        open("D", 0);
        var outcome = race((t, r) -> outcome(() -> fill.fill(wallet("D"), sink("DR"), ask(10, 10)))
                + " / " + outcome(() -> sweep.sweep(wallet("D"), sink("DS"), ask(0, 0))));
        int fills = 0, sweeps = 0;
        for (var entry : outcome.entrySet()) {
            String[] parts = entry.getKey().split(" / ");
            assertEquals("accepted", parts[0], outcome.toString());
            assertTrue(parts[1].equals("accepted") || parts[1].equals("rejected QUANTUM_BOUND_REJECTED"), outcome.toString());
            fills += entry.getValue();
            if (parts[1].equals("accepted")) sweeps += entry.getValue();
        }
        assertEquals(THREADS * ROUNDS, fills, outcome.toString());
        assertTrue(sweeps > 0, outcome.toString());
        long w = cash("WALLET", "D"), s = cash("SINK", "DS"), reserve = cash("SINK", "DR");
        assertEquals(1000, w + s + reserve, outcome.toString());
        assertEquals(1000 - THREADS * ROUNDS * 10, reserve, outcome.toString());
        assertTrue(w >= 0, outcome.toString());
        assertEquals(w, journaled("Wallet.cash", "D"), outcome.toString());
        assertEquals(s, journaled("Sink.cash", "DS"), outcome.toString());
    }

    /** 75 units for 80 one-unit draws: exactly 75 succeed, each other one is tried four times and then returned. */
    @Test void insufficientTotalAdmitsExactlyWhatFits() throws Exception {
        open("E", 75);
        var outcome = race((t, r) -> outcome(() -> spend.spend(wallet("E"), sink("ES"), ask(1, 1))));
        assertEquals(75, outcome.getOrDefault("accepted", 0), outcome.toString());
        assertEquals(5, outcome.getOrDefault("rejected QUANTUM_BOUND_REJECTED", 0), outcome.toString());
        assertEquals(75 + 5 * 4, READS.get("E").get(), outcome.toString());
        assertEquals(0, cash("WALLET", "E"));
        assertEquals(75, cash("SINK", "ES"));
    }
}
