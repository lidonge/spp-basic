package com.servpp.generated.purse;

import com.servpp.generated.SppInvocationReadCache;
import com.servpp.generated.SourceTransactions;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest
@Import(QuantumReadCacheSpringTest.MybatisProbe.class)
class QuantumReadCacheSpringTest {
    @TestConfiguration
    static class MybatisProbe {
        @Bean Selects selects() { return new Selects(); }
    }

    @Intercepts(@Signature(type = Executor.class, method = "query",
            args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}))
    static class Selects implements Interceptor {
        private final Map<String, AtomicInteger> counts = new ConcurrentHashMap<>();

        @Override public Object intercept(Invocation invocation) throws Throwable {
            var id = ((MappedStatement) invocation.getArgs()[0]).getId();
            counts.computeIfAbsent(id, ignored -> new AtomicInteger()).incrementAndGet();
            return invocation.proceed();
        }

        int count(Class<?> mapper, String select) {
            var count = counts.get(mapper.getName() + "." + select);
            return count == null ? 0 : count.get();
        }
    }

    @Autowired WalletMapper wallets;
    @Autowired SinkMapper sinks;
    @Autowired OpenWalletService openWallet;
    @Autowired OpenSinkService openSink;
    @Autowired SpendService spend;
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager transactions;
    @Autowired SourceTransactions sourceTransactions;
    @Autowired Selects selects;

    private static Wallet wallet(String code) { var w = new Wallet(); w.setCode(code); return w; }
    private static Sink sink(String code) { var s = new Sink(); s.setCode(code); return s; }

    private void open(String code) {
        var wallet = wallet(code); wallet.setCash(50L);
        var sink = sink(code); sink.setCash(0L); sink.setLabel("original");
        openWallet.openWallet(wallet, new Ask());
        openSink.openSink(sink, new Ask());
    }

    @Test void sharedRowsAndQueryResultsKeepTheirOrdinaryImagesAcrossTransfers() {
        open("shared");
        assertEquals(0L, readSink("shared").getCash());
        assertEquals(0L, SinkReadCacheInterception.selectReadSink(sinks, "shared").getFirst().getCash());

        // An outside writer provides evidence that the ordinary image was reused.
        db.update("UPDATE \"SINK\" SET \"LABEL\" = 'outside' WHERE \"CODE\" = 'shared'");
        var amount = new Ask(); amount.setAmount(7L);
        spend.spend(wallet("shared"), sink("shared"), amount);
        var hit = readSink("shared");
        assertEquals(7L, hit.getCash());
        assertEquals("original", hit.getLabel());
        var queryHit = SinkReadCacheInterception.selectReadSink(sinks, "shared").getFirst();
        assertEquals(7L, queryHit.getCash());
        assertEquals("original", queryHit.getLabel());

        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> {
            var locked = sinks.findForUpdate("shared");
            assertEquals("outside", locked.getLabel());
            assertEquals(7L, locked.getCash());
            locked.setLabel("rolled back");
            sinks.update(locked);
            sinks.sppWritten("shared"); SinkReadCacheInterception.written("shared");
            assertEquals("rolled back", readSink("shared").getLabel());
            status.setRollbackOnly();
        });
        assertEquals("original", readSink("shared").getLabel());
        tx.executeWithoutResult(status -> {
            var row = sinks.findForUpdate("shared");
            row.setLabel("committed");
            sinks.update(row);
            sinks.sppWritten("shared"); SinkReadCacheInterception.written("shared");
        });
        assertEquals("committed", readSink("shared").getLabel());
        assertEquals("committed", SinkReadCacheInterception.selectReadSink(sinks, "shared").getFirst().getLabel());
        assertEquals(7L, readSink("shared").getCash());
    }

    @Test void invocationRowsRefreshQuantumValuesAndDropRolledBackImages() {
        open("invocation");
        try (var scope = SppInvocationReadCache.open()) {
            assertEquals(50L, readWallet("invocation").getCash());
            int reads = selects.count(WalletMapper.class, "findById");
            var amount = new Ask(); amount.setAmount(7L);
            spend.spend(wallet("invocation"), sink("invocation"), amount);
            assertEquals(43L, readWallet("invocation").getCash());
            assertEquals(reads, selects.count(WalletMapper.class, "findById"));
            assertEquals(43L, WalletReadCacheInterception.selectReadWallet(wallets, "invocation").getFirst().getCash());

            assertThrows(IllegalStateException.class, () -> sourceTransactions.required(() -> {
                throw new IllegalStateException("rollback without a mapper call");
            }));
            assertEquals(reads, selects.count(WalletMapper.class, "findById"));
            assertEquals(43L, readWallet("invocation").getCash());
            assertEquals(reads + 1, selects.count(WalletMapper.class, "findById"));

            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                assertEquals(43L, wallets.findForUpdate("invocation").getCash());
                wallets.delete("invocation");
                wallets.sppDeleted("invocation"); WalletReadCacheInterception.written("invocation");
                assertNull(readWallet("invocation"));
                status.setRollbackOnly();
            });
            assertEquals(43L, readWallet("invocation").getCash());
        }
    }

    /** Audit gate P18 (A-213, P-7): a cached read never serves or stores a quantum column; the other columns are cached. */
    @Test void aCachedReadNeverServesAQuantumColumnButStillServesTheOthers() {
        open("never");
        assertEquals("original", readSink("never").getLabel());          // fills the cache
        db.update("UPDATE \"SINK\" SET \"CASH\" = 99, \"LABEL\" = 'outside' WHERE \"CODE\" = 'never'");
        var hit = readSink("never");
        assertEquals(99L, hit.getCash());                                // quantum column: current value, not the cached image
        assertEquals("original", hit.getLabel());                        // ordinary column: served from the cache
        hit.setCash(-1L); hit.setLabel("mutated");                       // a hit is a private copy: mutating it must not reach the cache
        var again = readSink("never");
        assertEquals(99L, again.getCash());
        assertEquals("original", again.getLabel());
        db.update("UPDATE \"SINK\" SET \"CASH\" = 5 WHERE \"CODE\" = 'never'");
        assertEquals(5L, SinkReadCacheInterception.selectReadSink(sinks, "never").getFirst().getCash());   // query results too
    }

    /** The generated unlocked reads: the transaction registry around the read-cache interception (A-594). */
    private Sink readSink(String id) {
        return sinks.sppRead(id, () -> SinkReadCacheInterception.findById(sinks, id));
    }

    private Wallet readWallet(String id) {
        return wallets.sppRead(id, () -> WalletReadCacheInterception.findById(wallets, id));
    }
}
