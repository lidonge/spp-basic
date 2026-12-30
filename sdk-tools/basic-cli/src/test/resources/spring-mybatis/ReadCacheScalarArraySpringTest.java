package com.servpp.generated.shelf;

import com.servpp.generated.SppCacheAudit;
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
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * readCache: caffeine on tables with stored arrays of plain values: the row is served from the cache, and the arrays of
 * an object a caller received are never the arrays of the cached copy (after a miss, after a hit),
 * on an ordinary table and on a table with a quantum column.
 */
@SpringBootTest
@ExtendWith(SppCacheAudit.class)
@Import(ReadCacheScalarArraySpringTest.MybatisProbe.class)
class ReadCacheScalarArraySpringTest {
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

    @Autowired PlanMapper plans;
    @Autowired BinMapper bins;
    @Autowired OpenPlanService openPlan;
    @Autowired OpenBinService openBin;
    @Autowired ShowPlanService showPlan;
    @Autowired ShowBinService showBin;
    @Autowired PlatformTransactionManager transactions;
    @Autowired Selects selects;

    private void openPlan(String code, String[] labels, Integer[] sizes) {
        var plan = new Plan();
        plan.setCode(code);
        plan.setLabels(labels);
        plan.setSizes(sizes);
        openPlan.openPlan(plan, new Request());
    }

    private void openBin(String code, String[] marks) {
        var bin = new Bin();
        bin.setCode(code);
        bin.setMarks(marks);
        bin.setQty(5L);
        openBin.openBin(bin, new Request());
    }

    /** The unlocked primary-key read of the row: a miss loads it, a hit is the cached object. */
    private Plan readPlan(String id) {
        return plans.sppRead(id, () -> PlanReadCacheInterception.findById(plans, id));
    }

    private Bin readBin(String id) {
        return bins.sppRead(id, () -> BinReadCacheInterception.findById(bins, id));
    }

    /** The scenario read: the participant is filled from the cached row. */
    private Plan showPlan(String code) {
        var plan = new Plan();
        plan.setCode(code);
        return showPlan.showPlan(plan, new Request()).plan();
    }

    private Bin showBin(String code) {
        var bin = new Bin();
        bin.setCode(code);
        return showBin.showBin(bin, new Request()).bin();
    }

    private int planSelects() { return selects.count(PlanMapper.class, "findById") + selects.count(PlanMapper.class, "selectReadPlan"); }

    private int binSelects() { return selects.count(BinMapper.class, "findById") + selects.count(BinMapper.class, "selectReadBin"); }

    @Test void aMissAndAHitNeverShareArraysWithTheCaller() {
        openPlan("p1", new String[]{"a", "b"}, new Integer[]{1, 2});
        var loaded = readPlan("p1");                   // a miss: the row is loaded and a copy is kept
        assertArrayEquals(new String[]{"a", "b"}, loaded.getLabels());
        loaded.getLabels()[0] = "mutated";             // after a miss
        loaded.getSizes()[0] = 99;
        assertArrayEquals(new String[]{"a", "b"}, showPlan("p1").getLabels());   // the first scenario read loads the query result
        int reads = planSelects();
        var hit = showPlan("p1");                      // a hit: the participant is a copy of the cached row
        assertEquals(reads, planSelects(), "the second read is served from the cache, with no SQL");
        assertArrayEquals(new String[]{"a", "b"}, hit.getLabels());
        assertArrayEquals(new Integer[]{1, 2}, hit.getSizes());
        hit.getLabels()[1] = "mutated";                // after a hit
        hit.getSizes()[1] = 99;
        var next = showPlan("p1");
        assertEquals(reads, planSelects());
        assertArrayEquals(new String[]{"a", "b"}, next.getLabels());
        assertArrayEquals(new Integer[]{1, 2}, next.getSizes());
        assertNotSame(hit.getLabels(), next.getLabels());
        assertArrayEquals(new String[]{"a", "b"}, readPlan("p1").getLabels());
    }

    @Test void aScenarioMissNeverSharesItsArraysWithTheCachedCopy() {
        openPlan("p2", new String[]{"a"}, new Integer[]{1});
        var miss = showPlan("p2");                     // the first read of the key goes to the database
        miss.getLabels()[0] = "mutated";
        miss.getSizes()[0] = 99;
        int reads = planSelects();
        var hit = showPlan("p2");
        assertEquals(reads, planSelects(), "the next read is served from the cache, with no SQL");
        assertArrayEquals(new String[]{"a"}, hit.getLabels());
        assertArrayEquals(new Integer[]{1}, hit.getSizes());
    }

    @Test void aNullArrayRoundTripsThroughTheCache() {
        openPlan("p3", null, null);
        assertNull(showPlan("p3").getLabels());
        int reads = planSelects();
        var hit = showPlan("p3");
        assertEquals(reads, planSelects());
        assertNull(hit.getLabels());
        assertNull(hit.getSizes());
        assertNull(readPlan("p3").getLabels());
    }

    @Test void anArrayUpdateIsSeenAfterCommit() {
        openPlan("p4", new String[]{"a"}, new Integer[]{1});
        assertArrayEquals(new String[]{"a"}, showPlan("p4").getLabels());
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            var row = plans.findForUpdate("p4");
            row.setLabels(new String[]{"x", "y"});
            plans.update(row);
            plans.sppWritten("p4"); PlanReadCacheInterception.written("p4");
        });
        assertArrayEquals(new String[]{"x", "y"}, showPlan("p4").getLabels());
        assertArrayEquals(new String[]{"x", "y"}, readPlan("p4").getLabels());
        int reads = planSelects();
        assertArrayEquals(new String[]{"x", "y"}, showPlan("p4").getLabels());
        assertEquals(reads, planSelects(), "the committed image is cached again");
    }

    @Test void aQuantumTableKeepsItsArraysApartFromTheCachedImage() {
        openBin("b1", new String[]{"m", "n"});
        var loaded = readBin("b1");                    // a miss
        assertArrayEquals(new String[]{"m", "n"}, loaded.getMarks());
        assertEquals(5L, loaded.getQty());
        loaded.getMarks()[0] = "mutated";              // after a miss
        assertArrayEquals(new String[]{"m", "n"}, showBin("b1").getMarks());      // the first scenario read loads the query result
        int reads = binSelects();
        var hit = showBin("b1");                       // a hit
        assertEquals(reads, binSelects(), "the second read is served from the cache, with no SQL");
        assertArrayEquals(new String[]{"m", "n"}, hit.getMarks());
        assertEquals(5L, hit.getQty());
        hit.getMarks()[1] = "mutated";                 // after a hit
        assertArrayEquals(new String[]{"m", "n"}, showBin("b1").getMarks());
        assertArrayEquals(new String[]{"m", "n"}, readBin("b1").getMarks());
        assertEquals(reads, binSelects());
    }

    @Test void aQuantumTableSeesAnArrayUpdateAfterCommit() {
        openBin("b2", new String[]{"m"});
        assertArrayEquals(new String[]{"m"}, showBin("b2").getMarks());
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            var row = bins.findForUpdate("b2");
            row.setMarks(new String[]{"x", "y"});
            bins.update(row);
            bins.sppWritten("b2"); BinReadCacheInterception.written("b2");
        });
        assertArrayEquals(new String[]{"x", "y"}, showBin("b2").getMarks());
        assertEquals(5L, showBin("b2").getQty());
    }

    @Test void aQuantumRowWithoutArrayRoundTrips() {
        openBin("b3", null);
        assertNull(showBin("b3").getMarks());
        assertNull(showBin("b3").getMarks());
        assertNull(readBin("b3").getMarks());
    }
}
