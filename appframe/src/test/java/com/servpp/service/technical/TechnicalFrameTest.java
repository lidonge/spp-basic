package com.servpp.service.technical;

import com.servpp.service.*;
import com.servpp.service.runtime.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class TechnicalFrameTest {
    private static final List<TechnicalInvocation> EVENTS = new CopyOnWriteArrayList<>();
    public static class Recorder implements TechnicalService {
        public void handle(TechnicalInvocation event) { EVENTS.add(event); }
    }
    public static class Broken implements TechnicalService {
        public void handle(TechnicalInvocation event) { throw new IllegalStateException("BROKEN_" + event.phase()); }
    }
    public static class ConfiguredRecorder extends Recorder {
        static Map<String,String> configuration;
        public void configure(Map<String,String> values) { configuration = values; }
    }
    private static TechnicalService[] hooks(Class<? extends TechnicalService> type) throws Exception {
        return new TechnicalService[]{ TechnicalFrame.configured(type.getConstructor().newInstance(), Map.of()) };
    }
    private static final TechnicalService[] NONE = new TechnicalService[0];
    private static TestHooks frame(TechnicalService[] before, TechnicalService[] after, TechnicalService[] failure) {
        return new TestHooks(before, after, failure);
    }
    private static Object call(TestHooks frame, String name, GeneratedServiceKind kind, java.util.function.Supplier<Object> action) {
        return frame.invoke(name, kind, new Object[0], action);
    }
    private TestHooks recording() {
        try { var r = hooks(Recorder.class); return frame(r, r, r); } catch (Exception e) { throw new IllegalStateException(e); }
    }
    @Test public void customHooksSeeNormalizedDecimalFacts() {
        var money = Map.of("amount", new BigDecimal("120.00"));
        var arguments = new ArrayList<BigDecimal>();
        var results = new ArrayList<BigDecimal>();
        TechnicalService before = event -> arguments.add(event.call().argumentFacts().get(0).get("amount").decimalValue());
        TechnicalService after = event -> results.add(event.call().resultFacts().get("amount").decimalValue());
        var plan = frame(new TechnicalService[]{before}, new TechnicalService[]{after}, NONE);
        plan.invoke("place", GeneratedServiceKind.SCENARIO, new Object[]{money}, () -> money);
        var expected = List.of(money.get("amount").stripTrailingZeros());
        assertEquals(expected, arguments);
        assertEquals(expected, results);
    }

    @Test public void orderedHooksSeeTrustedHeadersAndNormalBusinessRejections() {
        EVENTS.clear(); var plan = recording();
        Object result = InvocationContext.remote(InvocationContext.Origin.SERVICE, "caller", "serial", () -> call(plan, "demo.preview", GeneratedServiceKind.SCENARIO, () -> {
            BusinessChecks.recordRejection("NOT_ALLOWED"); return "normal response";
        }));
        assertEquals("normal response", result); assertEquals(2, EVENTS.size());
        assertEquals(TechnicalInvocation.Phase.BEFORE, EVENTS.get(0).phase());
        assertEquals(TechnicalInvocation.Phase.AFTER, EVENTS.get(1).phase());
        assertEquals("caller", EVENTS.get(1).header().callerId()); assertEquals("serial", EVENTS.get(1).header().requestSerialNumber());
        assertFalse(EVENTS.get(1).businessResult().passed()); assertEquals("NOT_ALLOWED", EVENTS.get(1).businessResult().code());
        assertTrue(EVENTS.get(1).elapsedNanos() >= 0);
        BusinessChecks.restoreScenarioResult(null);
    }
    @Test public void beforeCanRejectAndFailureErrorsPreserveOriginal() {
        EVENTS.clear(); var plan = frame(new TechnicalService[]{new Broken()}, NONE, new TechnicalService[]{new Broken(), new Recorder()});
        boolean[] executed = {false};
        var failure = assertThrows(IllegalStateException.class, () -> call(plan, "demo.save", GeneratedServiceKind.ATOMIC_UPDATE, () -> { executed[0]=true; return null; }));
        assertFalse(executed[0]); assertEquals("BROKEN_BEFORE", failure.getMessage());
        assertEquals(1, failure.getSuppressed().length); assertEquals("BROKEN_FAILURE", failure.getSuppressed()[0].getMessage());
        assertSame(failure, EVENTS.get(0).failure());
    }
    @Test public void afterFailureDoesNotChangeSuccessfulResultOrSkipObservers() {
        EVENTS.clear(); var plan = frame(NONE, new TechnicalService[]{new Broken(), new Recorder()}, NONE);
        assertEquals("committed", call(plan, "demo.save", GeneratedServiceKind.ATOMIC_UPDATE, () -> "committed"));
        assertEquals(1, EVENTS.size()); assertEquals(TechnicalInvocation.Phase.AFTER, EVENTS.get(0).phase());
    }
    @Test public void concurrentCallsKeepTheirOwnHeadersAndFrames() throws Exception {
        EVENTS.clear(); var plan = recording(); var pool = Executors.newFixedThreadPool(4);
        try {
            var work = new ArrayList<Callable<Object>>();
            for (int index=0; index<16; index++) { String serial="r"+index;
                work.add(() -> InvocationContext.remote(InvocationContext.Origin.SERVICE, "caller", serial, () -> call(plan, "demo.scene", GeneratedServiceKind.SCENARIO, () -> serial))); }
            for (var result : pool.invokeAll(work)) assertNotNull(result.get());
            assertEquals(32, EVENTS.size());
            for (int index=0; index<16; index++) { String serial="r"+index;
                assertEquals(2, EVENTS.stream().filter(event -> serial.equals(event.header().requestSerialNumber())).count()); }
        } finally { pool.shutdownNow(); }
    }
    @Test public void checkObserverReadsTheActiveCheckFrame() {
        EVENTS.clear(); var plan = recording();
        assertFalse(BusinessChecks.evaluate(() -> plan.invoke("demo.check", GeneratedServiceKind.ATOMIC_CHECK, new Object[0],
                () -> { BusinessChecks.fail("DENIED"); return null; })).passed());
        assertEquals("DENIED",EVENTS.get(1).businessResult().code());
        assertFalse(EVENTS.get(1).businessResult().passed());
    }
    @Test public void configurationResolvesPhysicalPlaceholders() {
        String key="spp.test.technical.logger"; String old=System.getProperty(key);
        try {
            System.setProperty(key,"configured");
            TechnicalFrame.configured(new ConfiguredRecorder(), Map.of("logger",com.servpp.service.runtime.PhyValue.prop(key, "fallback")));
            assertEquals("configured",ConfiguredRecorder.configuration.get("logger"));
            assertThrows(UnsupportedOperationException.class,()->ConfiguredRecorder.configuration.put("bad","value"));
        } finally { if (old==null)System.clearProperty(key); else System.setProperty(key,old); }
    }
}
