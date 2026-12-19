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
        assertEquals(0L, sinks.sppRead("shared").getCash());
        assertEquals(0L, sinks.selectReadSinkCached("shared").getFirst().getCash());

        // An outside writer provides evidence that the ordinary image was reused.
        db.update("UPDATE \"SINK\" SET \"LABEL\" = 'outside' WHERE \"CODE\" = 'shared'");
        var amount = new Ask(); amount.setAmount(7L);
        spend.spend(wallet("shared"), sink("shared"), amount);
        var hit = sinks.sppRead("shared");
        assertEquals(7L, hit.getCash());
        assertEquals("original", hit.getLabel());
        var queryHit = sinks.selectReadSinkCached("shared").getFirst();
        assertEquals(7L, queryHit.getCash());
        assertEquals("original", queryHit.getLabel());

        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> {
            var locked = sinks.findForUpdate("shared");
            assertEquals("outside", locked.getLabel());
            assertEquals(7L, locked.getCash());
            locked.setLabel("rolled back");
            sinks.update(locked);
            sinks.sppWritten("shared");
            assertEquals("rolled back", sinks.sppRead("shared").getLabel());
            status.setRollbackOnly();
        });
        assertEquals("original", sinks.sppRead("shared").getLabel());
        tx.executeWithoutResult(status -> {
            var row = sinks.findForUpdate("shared");
            row.setLabel("committed");
            sinks.update(row);
            sinks.sppWritten("shared");
        });
        assertEquals("committed", sinks.sppRead("shared").getLabel());
        assertEquals("committed", sinks.selectReadSinkCached("shared").getFirst().getLabel());
        assertEquals(7L, sinks.sppRead("shared").getCash());
    }

    @Test void invocationRowsRefreshQuantumValuesAndDropRolledBackImages() {
        open("invocation");
        try (var scope = SppInvocationReadCache.open()) {
            assertEquals(50L, wallets.sppRead("invocation").getCash());
            int reads = selects.count(WalletMapper.class, "findById");
            var amount = new Ask(); amount.setAmount(7L);
            spend.spend(wallet("invocation"), sink("invocation"), amount);
            assertEquals(43L, wallets.sppRead("invocation").getCash());
            assertEquals(reads, selects.count(WalletMapper.class, "findById"));
            assertEquals(43L, wallets.selectReadWalletCached("invocation").getFirst().getCash());

            assertThrows(IllegalStateException.class, () -> sourceTransactions.required(() -> {
                throw new IllegalStateException("rollback without a mapper call");
            }));
            assertEquals(reads, selects.count(WalletMapper.class, "findById"));
            assertEquals(43L, wallets.sppRead("invocation").getCash());
            assertEquals(reads + 1, selects.count(WalletMapper.class, "findById"));

            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                assertEquals(43L, wallets.findForUpdate("invocation").getCash());
                wallets.delete("invocation");
                wallets.sppDeleted("invocation");
                assertNull(wallets.sppRead("invocation"));
                status.setRollbackOnly();
            });
            assertEquals(43L, wallets.sppRead("invocation").getCash());
        }
    }
}
