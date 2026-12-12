package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.Assume;
import org.junit.Test;

import com.servpp.service.AtomicService;
import com.servpp.service.scenario.IExecutor;

/**
 * Concurrent first use of a quantum position that does not exist yet. SELECT ... FOR UPDATE on a missing row locks
 * nothing, so without insert-then-lock two transactions both read "absent": one then fails with a duplicate key or
 * with "current value ... does not match before value". Every transaction must commit and the credits must add up.
 * Runs on H2; on PostgreSQL when {@code -Dspp.test.postgres.url=jdbc:postgresql://host:port/db} is given.
 */
public class QuantumFirstCreationRaceTest {
    private static final int ROUNDS = 40;
    private static final int AMOUNT = 3;

    @Test
    public void h2TwoThreads() throws Exception { race(h2Store(), 2); }

    @Test
    public void h2EightThreads() throws Exception { race(h2Store(), 8); }

    @Test
    public void postgresTwoThreads() throws Exception { race(postgresStore(), 2); }

    @Test
    public void postgresEightThreads() throws Exception { race(postgresStore(), 8); }

    private void race(JdbcQuantumJournalStore store, int threads) throws Exception {
        DefaultTransactionManager manager = new DefaultTransactionManager();
        manager.setQuantumJournalStore(store);
        // One source per thread: only the absent target is contended (a shared source would serialize the threads).
        for (int t = 0; t < threads; t++)
            store.seedCurrentValue("transfer", "source" + t + ".amount", BigDecimal.valueOf(1_000_000));
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int round = 0; round < ROUNDS; round++) {
                String target = "target" + round + ".amount";
                CyclicBarrier barrier = new CyclicBarrier(threads);
                List<Future<Void>> futures = new ArrayList<>();
                for (int t = 0; t < threads; t++) {
                    String sourceId = "source" + t + ".amount";
                    futures.add(pool.submit((Callable<Void>) () -> {
                        DefaultTransactionManagerTest.MutableBalance source = new DefaultTransactionManagerTest.MutableBalance(0);
                        DefaultTransactionManagerTest.MutableBalance credit = new DefaultTransactionManagerTest.MutableBalance(0);
                        barrier.await(30, TimeUnit.SECONDS);
                        manager.execute(List.of(
                                executor(new Mutating("debit", "source", source, -AMOUNT,
                                        new QuantumConservationParticipant("source")
                                                .conserveArgument(0, "transfer", sourceId, "amount")), source),
                                executor(new Mutating("credit", "target", credit, AMOUNT,
                                        new QuantumConservationParticipant("target")
                                                .conserveArgument(0, "transfer", target, "amount")), credit)));
                        return null;
                    }));
                }
                for (Future<Void> future : futures) future.get(60, TimeUnit.SECONDS);
                assertEquals("round " + round, 0, BigDecimal.valueOf((long) AMOUNT * threads)
                        .compareTo(store.findCurrentValue(target).orElseThrow()));
            }
            for (int t = 0; t < threads; t++)
                assertEquals(0, BigDecimal.valueOf(1_000_000L - (long) AMOUNT * ROUNDS)
                        .compareTo(store.findCurrentValue("source" + t + ".amount").orElseThrow()));
        } finally {
            pool.shutdownNow();
        }
    }

    private static JdbcQuantumJournalStore h2Store() {
        JdbcDataSource source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:first-creation-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        return new JdbcQuantumJournalStore(source);
    }

    private static JdbcQuantumJournalStore postgresStore() {
        String url = System.getProperty("spp.test.postgres.url");
        Assume.assumeNotNull(url);
        org.postgresql.ds.PGSimpleDataSource source = new org.postgresql.ds.PGSimpleDataSource();
        source.setUrl(url);
        source.setUser(System.getProperty("spp.test.postgres.user", "postgres"));
        source.setPassword(System.getProperty("spp.test.postgres.password", "postgres"));
        // Run-unique tables, so the target positions are really absent.
        String suffix = Long.toString(System.nanoTime(), 36);
        return new JdbcQuantumJournalStore(source, "qj_race_" + suffix, "qv_race_" + suffix);
    }

    private static IExecutor executor(AtomicService service, Object... arguments) {
        return new IExecutor() {
            @Override public AtomicService getService() { return service; }
            @Override public Object[] getArguments() { return arguments; }
            @Override public void execute() { service.execute(arguments); }
        };
    }

    private record Mutating(String name, String resourceId, DefaultTransactionManagerTest.MutableBalance balance, int amount,
                            TransactionParticipant participant) implements AtomicService {
        @Override public Object execute(Object... role) { balance.amount += amount; return null; }
        @Override public String getName() { return name; }
        @Override public String getTransactionResourceId() { return resourceId; }
        @Override public TransactionMode getTransactionMode() { return TransactionMode.QUANTUM; }
        @Override public TransactionParticipant getTransactionParticipant() { return participant; }
    }
}
