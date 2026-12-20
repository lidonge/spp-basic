package com.servpp.generated.tally;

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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** readCache: caffeine also keeps "no row with this key" (absent reference data), invalidated like a present row. */
@SpringBootTest
@Import(ReadCacheAbsentRowSpringTest.MybatisProbe.class)
class ReadCacheAbsentRowSpringTest {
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
    @Autowired PlatformTransactionManager transactions;
    @Autowired Selects selects;

    private static Counter counter(String code) {
        var counter = new Counter();
        counter.setCode(code);
        counter.setOpen(true);
        counter.setHits(0L);
        return counter;
    }

    @Test void anAbsentRowIsReadOnceAndAppearsWhenItsInsertCommits() {
        int before = selects.count("findById");
        assertNull(read("absent"));
        assertNull(read("absent"));
        assertEquals(before + 1, selects.count("findById"), "the second read of an absent key hits the cache");

        // A rolled-back insert invalidates nothing: the absent entry stays and is still served.
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            counters.insert(counter("absent"));
            counters.sppInserted("absent"); CounterReadCacheInterception.written("absent");
            assertNotNull(read("absent"), "the inserting transaction sees its own row");
            status.setRollbackOnly();
        });
        int afterRollback = selects.count("findById");
        assertNull(read("absent"));
        assertEquals(afterRollback, selects.count("findById"));

        // A committed insert by this process invalidates the table: the row is visible at once.
        open.open(counter("absent"), new Tick());
        assertNotNull(read("absent"));
    }

    /** The generated unlocked read of a row: the transaction registry around the read-cache interception (A-594). */
    private Counter read(String id) {
        return counters.sppRead(id, () -> CounterReadCacheInterception.findById(counters, id));
    }
}
