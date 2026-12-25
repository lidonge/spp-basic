package com.servpp.generated.tally;

import java.util.List;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.servpp.generated.SppReadCache;
import com.servpp.generated.SppTxRows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Shared cache hits on readCache: caffeine. A hit is the cached object itself (no copy per read); a committed write evicts the written
 * primary key only (other keys stay cached, the next read of the key reloads the full row); queries by other keys are
 * invalidated for the whole table; a reader that loaded before a write never stores its stale row after it.
 */
@SpringBootTest
@Import(ReadCacheKeyEvictionSpringTest.MybatisProbe.class)
class ReadCacheKeyEvictionSpringTest {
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

        int count(String select) {
            var count = counts.get(CounterMapper.class.getName() + "." + select);
            return count == null ? 0 : count.get();
        }
    }

    @Autowired CounterMapper counters;
    @Autowired OpenService open;
    @Autowired SettleKeyedService settle;
    @Autowired PlatformTransactionManager transactions;
    @Autowired Selects selects;

    private static Counter counter(String code) {
        var counter = new Counter();
        counter.setCode(code);
        counter.setOpen(true);
        counter.setHits(0L);
        return counter;
    }

    private static Tick tick(String code, long amount) {
        var tick = new Tick();
        tick.setCode(code);
        tick.setOpen(true);
        tick.setAmount(amount);
        return tick;
    }

    @BeforeEach void clean() { SppReadCache.reset(); }

    @Test void aHitIsTheCachedObjectWithoutACopy() {
        open.open(counter("same"), new Tick());
        assertNotNull(read("same"));       // a miss returns the loaded row, a copy is stored
        var first = read("same");
        assertSame(first, read("same"), "a read-only hit is the cached object");
    }

    @Test void aCommittedWriteEvictsOnlyItsKey() {
        open.open(counter("k1"), new Tick());
        open.open(counter("k2"), new Tick());
        read("k2");
        var k2 = read("k2");
        long hits = read("k1").getHits();
        int before = selects.count("findById");
        settle.settleKeyed(counter("k1"), tick("k1", 5));
        int afterWrite = selects.count("findById");
        assertSame(k2, read("k2"), "another key stays cached");
        assertEquals(afterWrite, selects.count("findById"), "no reload of an unwritten key");
        var k1 = read("k1");
        assertEquals(hits + 5, k1.getHits(), "the written key reloads the full committed row");
        assertEquals(afterWrite + 1, selects.count("findById"));
        assertTrue(afterWrite >= before);
    }

    @Test void aRollbackKeepsTheEntryAndAnInsertEvictsTheAbsentKey() {
        assertNull(read("later"));
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            counters.insert(counter("later"));
            counters.sppInserted("later"); CounterReadCacheInterception.written("later");
            status.setRollbackOnly();
        });
        int reads = selects.count("findById");
        assertNull(read("later"));
        assertEquals(reads, selects.count("findById"), "a rollback evicts nothing");
        open.open(counter("later"), new Tick());
        assertNotNull(read("later"), "the committed insert evicts the absent entry of its key");
    }

    @Test void queriesByOtherKeysAreInvalidatedForTheTable() {
        open.open(counter("q1"), new Tick());
        var listed = CounterReadCacheInterception.selectFindOpen(counters, true, "q1");
        assertEquals(1, listed.size());
        int reads = selects.count("selectFindOpen");
        CounterReadCacheInterception.selectFindOpen(counters, true, "q1");
        assertEquals(reads, selects.count("selectFindOpen"));
        open.open(counter("q2"), new Tick());     // a write of another key
        CounterReadCacheInterception.selectFindOpen(counters, true, "q1");
        assertEquals(reads + 1, selects.count("selectFindOpen"), "any primary-key write invalidates the table's queries");
    }

    @Test void aReaderThatLoadedBeforeAWriteDoesNotStoreItsStaleRow() {
        open.open(counter("race"), new Tick());
        // The writer commits while the reader's load is in flight (after the reader read the database).
        var stale = SppReadCache.read("\"COUNTER\"", SppTxRows.key("race"), () -> {
            var row = counters.findById("race");
            settle.settleKeyed(counter("race"), tick("race", 7));
            return row;
        }, counters::sppCopy);
        assertEquals(0L, stale.getHits());
        assertEquals(7L, read("race").getHits(), "the stale row was not stored");
        // A write outside a transaction (autocommit) evicts at once, also during a load.
        counters.sppWritten("race"); CounterReadCacheInterception.written("race");
        var again = SppReadCache.read("\"COUNTER\"", SppTxRows.key("race"), () -> {
            var row = counters.findById("race");
            counters.sppWritten("race"); CounterReadCacheInterception.written("race");
            return row;
        }, counters::sppCopy);
        assertNotNull(again);
        int reads = selects.count("findById");
        read("race");
        assertEquals(reads + 1, selects.count("findById"), "the row loaded before the write was not stored");
    }

    @Test void aTransactionReadsItsOwnWrittenKeyFromTheDatabase() {
        open.open(counter("own"), new Tick());
        var cached = read("own");
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            var row = counters.findById("own");
            row.setHits(41L);
            counters.update(row);
            counters.sppWritten("own"); CounterReadCacheInterception.written("own");
            assertEquals(41L, read("own").getHits(), "own write is read from the database");
            assertNotSame(cached, read("own"));
            status.setRollbackOnly();
        });
        assertEquals(0L, read("own").getHits());
    }

    /** The generated unlocked read of a row: the transaction registry around the read-cache interception. */
    private Counter read(String id) {
        return counters.sppRead(id, () -> CounterReadCacheInterception.findById(counters, id));
    }
}
