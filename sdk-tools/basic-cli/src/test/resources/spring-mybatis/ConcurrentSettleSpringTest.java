package com.servpp.generated.tally;

import com.servpp.generated.BusinessException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The optimistic-step rule on Spring: threads settle the same versioned rows; each attempt commits or ends with the exhaustion code. */
@SpringBootTest
@org.springframework.context.annotation.Import(ConcurrentSettleSpringTest.Interference.class)
class ConcurrentSettleSpringTest {
    /** One committed change lands between the read and the write of row "R" (the first read only). */
    static final java.util.concurrent.atomic.AtomicInteger INTERFERE = new java.util.concurrent.atomic.AtomicInteger(1);

    private static final java.util.concurrent.atomic.AtomicInteger LOOP_READS = new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicInteger ENTRY_READS = new java.util.concurrent.atomic.AtomicInteger();

    @org.springframework.boot.test.context.TestConfiguration
    static class Interference {
        @org.springframework.context.annotation.Bean
        static org.springframework.beans.factory.config.BeanPostProcessor interfere(
                org.springframework.beans.factory.ObjectProvider<JdbcTemplate> jdbc) {
            return new org.springframework.beans.factory.config.BeanPostProcessor() {
                @Override public Object postProcessAfterInitialization(Object bean, String name) {
                    Class<?> type = bean instanceof CounterMapper ? CounterMapper.class : bean instanceof EventMapper ? EventMapper.class : null;
                    if (type == null) return bean;
                    return java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                            (proxy, method, arguments) -> {
                                Object result;
                                try { result = method.invoke(bean, arguments); }
                                catch (java.lang.reflect.InvocationTargetException failure) { throw failure.getCause(); }
                                if (method.getName().equals("selectReadEntries") && ENTRY_READS.incrementAndGet() == 3)
                                    assertEquals(1, jdbc.getObject().update("UPDATE \"EVENT\" SET \"VERSION\" = 2,"
                                            + " \"SPP_REVISION\" = 'other' WHERE \"ID\" = 'entry2'"));
                                if (method.getName().equals("selectReadCounter") && "R".equals(arguments[0]) && INTERFERE.getAndDecrement() > 0)
                                    jdbc.getObject().update("UPDATE \"COUNTER\" SET \"HITS\" = \"HITS\" + 100, \"VERSION\" = \"VERSION\" + 1,"
                                            + " \"SPP_REVISION\" = 'other' WHERE \"CODE\" = 'R'");
                                if (method.getName().equals("selectReadCounter") && "loopReplay".equals(arguments[0])
                                        && LOOP_READS.incrementAndGet() == 1) advance(jdbc.getObject(), "loopReplay");
                                return result;
                            });
                }
            };
        }
    }

    @Test void legacyIndexStopsStartupBeforeSchemaInitialization() throws Exception {
        var dataSource = new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:h2:mem:legacyIndex", "sa", "");
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE COUNTER (CODE VARCHAR PRIMARY KEY, FLAG BOOLEAN)");
            statement.execute("CREATE INDEX IDX_COUNTER_BYOPEN ON COUNTER (FLAG, CODE)");
            var application = new org.springframework.boot.builder.SpringApplicationBuilder(com.servpp.generated.Application.class)
                    .web(org.springframework.boot.WebApplicationType.NONE);
            var failure = org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () -> {
                try (var ignored = application.run("--spring.datasource.url=jdbc:h2:mem:legacyIndex",
                        "--spring.sql.init.mode=always")) {
                    org.junit.jupiter.api.Assertions.fail("Legacy index was accepted");
                }
            });
            Throwable cause = org.springframework.core.NestedExceptionUtils.getMostSpecificCause(failure);
            assertTrue(cause.getMessage().contains("IDX_COUNTER_BYOPEN") && cause.getMessage().contains("user-guide.md"),
                    cause.toString());
        }
    }

    @Test void conflictingCommitIsReplayedOnce() {
        counters("R");
        keyed.settleKeyed(counter("R"), tick("R"));
        var row = db.queryForMap("SELECT \"HITS\", \"VERSION\" FROM \"COUNTER\" WHERE \"CODE\" = 'R'");
        assertEquals(101, ((Number) row.get("HITS")).intValue(), row.toString());
        assertEquals(3, ((Number) row.get("VERSION")).intValue(), row.toString());
    }

    private static void advance(JdbcTemplate jdbc, String code) {
        assertEquals(1, jdbc.update("UPDATE \"COUNTER\" SET \"HITS\" = 100, \"VERSION\" = 2, \"SPP_REVISION\" = 'other' WHERE \"CODE\" = ?", code));
    }

    private static List<Long> loop(JdbcTemplate jdbc, SettleLoopService service, String code) {
        jdbc.update("INSERT INTO \"COUNTER\" (\"CODE\", \"OPEN\", \"HITS\", \"VERSION\") VALUES (?, TRUE, 0, 1)", code);
        if (code.equals("loopControl")) advance(jdbc, code);
        var events = new ArrayList<Event>();
        for (int i = 1; i <= 3; i++) {
            var event = new Event(); event.setId(code + i); event.setState(EventState.NEW); event.setVersion(i * 10L);
            events.add(event);
        }
        var tick = new Tick(); tick.setAmount(0L);
        var reply = service.settleLoop(counter(code), tick, events);
        assertEquals(List.of(11L, 21L, 31L), reply.events().stream().map(Event::getVersion).toList());
        assertEquals(List.of(code + "1:11", code + "2:21", code + "3:31"),
                jdbc.query("SELECT \"ID\", \"VERSION\" FROM \"EVENT\" WHERE \"ID\" LIKE ? ORDER BY \"ID\"",
                        (row, index) -> row.getString(1) + ":" + row.getLong(2), code + "%"));
        return jdbc.queryForObject("SELECT \"HITS\", \"VERSION\" FROM \"COUNTER\" WHERE \"CODE\" = ?",
                (row, index) -> List.of(row.getLong(1), row.getLong(2), reply.counter().getHits(), reply.tick().getAmount()), code);
    }

    private static void verifyLoop(JdbcTemplate jdbc, SettleLoopService service) throws Exception {
        LOOP_READS.set(0);
        var control = loop(jdbc, service, "loopControl");
        assertEquals(List.of(163L, 3L, 163L, 3L), control);
        assertEquals(control, loop(jdbc, service, "loopReplay"));
        assertEquals(2, LOOP_READS.get());
        try (var connection = jdbc.getDataSource().getConnection()) {
            System.out.println("scenario-loop replay on " + connection.getMetaData().getDatabaseProductName());
        }
    }

    private static void verifyEntries(JdbcTemplate jdbc, SettleEntriesService service) {
        ENTRY_READS.set(0);
        var events = new ArrayList<Event>();
        for (int i = 1; i <= 3; i++) {
            var event = new Event(); event.setId("entry" + i); events.add(event);
            jdbc.update("INSERT INTO \"EVENT\" (\"ID\", \"STATE\", \"VERSION\") VALUES (?, 'NEW', 1)", event.getId());
        }
        var tick = new Tick(); tick.setAmount(0L);
        var reply = service.settleEntries(tick, events);
        assertEquals(6, ENTRY_READS.get());
        assertEquals(3L, reply.tick().getAmount());
        assertEquals(List.of(2L, 3L, 2L), reply.events().stream().map(Event::getVersion).toList());
        assertEquals(List.of("HELD:2", "HELD:3", "HELD:2"),
                jdbc.query("SELECT \"STATE\", \"VERSION\" FROM \"EVENT\" WHERE \"ID\" LIKE 'entry%' ORDER BY \"ID\"",
                        (row, index) -> row.getString(1) + ":" + row.getLong(2)));
    }

    @Test void scenarioLoopReplaysOnH2(@Autowired SettleLoopService service, @Autowired SettleEntriesService entries) throws Exception {
        verifyEntries(db, entries);
        verifyLoop(db, service);
    }

    @Test void scenarioLoopReplaysOnPostgres() throws Exception {
        var database = System.getenv("SPP_TS_TEST_DATABASE_URL");
        org.junit.jupiter.api.Assumptions.assumeTrue(database != null);
        var uri = java.net.URI.create(database);
        var user = uri.getUserInfo().split(":", 2);
        String url = "jdbc:postgresql://" + uri.getHost() + ":" + uri.getPort() + uri.getPath();
        String schema = "loop_" + java.util.UUID.randomUUID().toString().replace("-", "");
        var admin = new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(
                url, user[0], user.length == 2 ? user[1] : ""));
        admin.execute("CREATE SCHEMA " + schema);
        try (var context = new org.springframework.boot.builder.SpringApplicationBuilder(
                com.servpp.generated.Application.class, Interference.class)
                .web(org.springframework.boot.WebApplicationType.NONE)
                .run("--spring.datasource.url=" + url + "?currentSchema=" + schema,
                        "--spring.datasource.username=" + user[0],
                        "--spring.datasource.password=" + (user.length == 2 ? user[1] : ""),
                        "--spring.sql.init.mode=always")) {
            verifyEntries(context.getBean(JdbcTemplate.class), context.getBean(SettleEntriesService.class));
            verifyLoop(context.getBean(JdbcTemplate.class), context.getBean(SettleLoopService.class));
        } finally {
            admin.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }

    private static final int THREADS = 8, ROUNDS = 10;
    @Autowired JdbcTemplate db;
    @Autowired OpenService open;
    @Autowired OpenSlotService openSlot;
    @Autowired RaiseService raise;
    @Autowired SettleKeyedService keyed;
    @Autowired SettleInsideService inside;
    @Autowired SettleOpenService openFind;
    @Autowired SettleFlaggedService flagged;
    @Autowired SettleOpenLockedService locked;
    @Autowired SettleSlotService slot;
    @Autowired SettleSlotKeyedService slotKeyed;
    @Autowired SettleBatchInsideService batch;
    @Autowired SettleEventService event;

    @Test void keyedReadThenVersionedUpdate() throws Exception {
        verify(counters("K"), settle((t, r) -> keyed.settleKeyed(counter("K"), tick("K"))), "COUNTER", "K");
    }

    @Test void keyedReadInsideTheTransaction() throws Exception {
        verify(counters("I"), settle((t, r) -> inside.settleInside(counter("I"), tick("I"))), "COUNTER", "I");
    }

    @Test void booleanFilteredFinds() throws Exception {
        verify(counters("O"), settle((t, r) -> openFind.settleOpen(new Counter(), tick("O"))), "COUNTER", "O");
        verify(counters("F"), settle((t, r) -> flagged.settleFlagged(new Counter(), tick("F"))), "COUNTER", "F");
        verify(counters("L"), settle((t, r) -> locked.settleOpenLocked(new Counter(), tick("L"))), "COUNTER", "L");
    }

    @Test void compositeBooleanKey() throws Exception {
        verify(slots("S"), settle((t, r) -> slot.settleSlot(new Slot(), pick("S"))), "SLOT", "S");
        verify(slots("T"), settle((t, r) -> {
            var key = new Slot(); key.setCode("T"); key.setOpen(true);
            slotKeyed.settleSlotKeyed(key, pick("T"));
        }), "SLOT", "T");
    }

    @Test void keyedCollectionInsideTheTransaction() throws Exception {
        var codes = List.of("B0", "B1", "B2");
        for (String code : codes) counters(code);
        var outcome = settle((t, r) -> {
            var rows = new ArrayList<Counter>();
            for (String code : codes) rows.add(counter(code));
            Collections.rotate(rows, t);
            batch.settleBatchInside(rows, tick("B"));
        });
        for (String code : codes) verify(0, outcome, "COUNTER", code);
    }

    @Test void rolledBackAttemptLeavesNoHeldEvent() throws Exception {
        counters("E");
        for (int t = 0; t < THREADS; t++) for (int r = 0; r < ROUNDS; r++) {
            var e = new Event(); e.setId("E" + t + "-" + r); e.setState(EventState.NEW); e.setVersion(1L);
            raise.raise(e, new Tick());
        }
        var outcome = settle((t, r) -> {
            var e = new Event(); e.setId("E" + t + "-" + r);
            event.settleEvent(counter("E"), tick("E"), e);
        });
        verify(0, outcome, "COUNTER", "E");
        assertEquals(outcome.get("accepted"), db.queryForObject(
                "SELECT COUNT(*) FROM \"EVENT\" WHERE \"STATE\" = 'HELD' AND \"ID\" LIKE 'E%'", Long.class).intValue(), outcome.toString());
    }

    private int counters(String code) {
        var c = new Counter(); c.setCode(code); c.setOpen(true); c.setHits(0L); c.setVersion(1L);
        open.open(c, new Tick());
        return 0;
    }

    private int slots(String code) {
        var s = new Slot(); s.setCode(code); s.setOpen(true); s.setHits(0L); s.setVersion(1L);
        openSlot.openSlot(s, new Pick());
        return 0;
    }

    private static Counter counter(String code) { var c = new Counter(); c.setCode(code); return c; }
    private static Tick tick(String code) { var t = new Tick(); t.setCode(code); t.setOpen(true); t.setAmount(1L); return t; }
    private static Pick pick(String code) { var p = new Pick(); p.setCode(code); p.setAmount(1L); return p; }

    private Map<String, Integer> settle(BiConsumer<Integer, Integer> attempt) throws Exception {
        var outcomes = new ConcurrentHashMap<String, Integer>();
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(THREADS);
        var futures = new ArrayList<java.util.concurrent.Future<?>>();
        for (int t = 0; t < THREADS; t++) {
            int thread = t;
            futures.add(pool.submit(() -> {
                start.await();
                for (int r = 0; r < ROUNDS; r++) {
                    String outcome;
                    try { attempt.accept(thread, r); outcome = "accepted"; }
                    catch (BusinessException rejected) { outcome = "rejected " + rejected.getMessage(); }
                    catch (RuntimeException failure) { outcome = failure.toString(); }
                    outcomes.merge(outcome, 1, Integer::sum);
                }
                return null;
            }));
        }
        start.countDown();
        for (var future : futures) future.get(120, TimeUnit.SECONDS);
        pool.shutdown();
        return new TreeMap<>(outcomes);
    }

    private void verify(int ignored, Map<String, Integer> outcome, String table, String code) {
        int accepted = outcome.getOrDefault("accepted", 0);
        int exhausted = outcome.getOrDefault("rejected PERSISTENCE_VERSION_CONFLICT", 0);
        assertEquals(THREADS * ROUNDS, accepted + exhausted, outcome.toString());
        assertTrue(accepted > 0, outcome.toString());
        var row = db.queryForMap("SELECT \"HITS\", \"VERSION\" FROM \"" + table + "\" WHERE \"CODE\" = ?", code);
        assertEquals(accepted, ((Number) row.get("HITS")).intValue(), outcome + " " + row);
        assertEquals(accepted + 1, ((Number) row.get("VERSION")).intValue(), outcome + " " + row);
    }
}
