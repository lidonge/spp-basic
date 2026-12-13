package com.servpp.service.transaction;

import static org.junit.Assert.assertEquals;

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

import com.servpp.service.ngr.EmittedBlock;
import com.servpp.service.ngr.LocalTx;
import com.servpp.service.ngr.QuantumCall;
import com.servpp.service.ngr.QuantumStores;

/**
 * Concurrent first use of a quantum position that does not exist yet. SELECT ... FOR UPDATE on a missing row locks
 * nothing, so without insert-then-lock two transactions both read "absent": one then fails with a duplicate key or
 * with "current value ... does not match before value". Every transaction must commit and the credits must add up.
 * Each transfer runs as an emitted quantum-only LocalTx block whose update books through {@link QuantumCall} as a
 * generated quantum {@code $body} does. Runs on H2; on PostgreSQL when
 * {@code -Dspp.test.postgres.url=jdbc:postgresql://host:port/db} is given.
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

    /** A request object with one quantum property. */
    static final class Balance { BigDecimal amount = BigDecimal.ZERO; }

    private void race(JdbcQuantumJournalStore store, int threads) throws Exception {
        QuantumStores stores = new QuantumStores();
        stores.setQuantumJournalStore(store);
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
                        Balance source = new Balance(), credit = new Balance();
                        barrier.await(30, TimeUnit.SECONDS);
                        QuantumStores.with(stores, () -> EmittedBlock.quantumOnly(new Object[] { source, credit }, "transfer",
                                tx -> transfer(tx, source, sourceId, credit, target)));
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

    /** The generated quantum update {@code source.amount -> credit.amount : AMOUNT}, booked as its $body does. */
    private static void transfer(LocalTx tx, Balance source, String sourceId, Balance credit, String targetId) {
        QuantumCall q = QuantumCall.open(tx);
        if (q.syncs()) {
            BigDecimal value = q.current(sourceId, null, source.amount);
            if (value != null) source.amount = value;
            value = q.current(targetId, null, credit.amount);
            if (value != null) credit.amount = value;
        }
        BigDecimal sourceBefore = source.amount, creditBefore = credit.amount;
        q.restoreOnRollback(() -> { source.amount = sourceBefore; credit.amount = creditBefore; });
        source.amount = source.amount.subtract(BigDecimal.valueOf(AMOUNT));
        credit.amount = credit.amount.add(BigDecimal.valueOf(AMOUNT));
        q.applied();
        q.requireApplied();
        q.book("transfer", sourceId, null, source, "amount", sourceBefore, source.amount, false, v -> source.amount = v);
        q.book("transfer", targetId, null, credit, "amount", creditBefore, credit.amount, false, v -> credit.amount = v);
        q.conserve();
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
}
