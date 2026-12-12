package com.servpp.service.query;

import com.servpp.service.repository.ObjectRepository;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Aggregates through the MyBatis provider on PostgreSQL 16. Opt in with
 * {@code -Dspp.test.postgres.url=jdbc:postgresql://host:port/db -Dspp.test.postgres.user=... -Dspp.test.postgres.password=...},
 * for example against {@code docker run postgres:16-alpine}.
 */
public class MybatisQueryProviderPostgresTest {
    public static class DailyStat extends com.servpp.service.ngr.TestModel {
        private String market; private Long volume; private Long deals; private LocalDate firstDay; private LocalDate lastDay;
        public String getMarket() { return market; } public void setMarket(String v) { market = v; }
        public Long getVolume() { return volume; } public void setVolume(Long v) { volume = v; }
        public Long getDeals() { return deals; } public void setDeals(Long v) { deals = v; }
        public LocalDate getFirstDay() { return firstDay; } public void setFirstDay(LocalDate v) { firstDay = v; }
        public LocalDate getLastDay() { return lastDay; } public void setLastDay(LocalDate v) { lastDay = v; }
    }

    public static class Filter extends com.servpp.service.ngr.TestModel {
        private String market; private LocalDate from; private LocalDate to; private int pageSize = 10; private int offset;
        public String getMarket() { return market; } public void setMarket(String v) { market = v; }
        public LocalDate getFrom() { return from; } public void setFrom(LocalDate v) { from = v; }
        public LocalDate getTo() { return to; } public void setTo(LocalDate v) { to = v; }
        public int getPageSize() { return pageSize; } public void setPageSize(int v) { pageSize = v; }
        public int getOffset() { return offset; } public void setOffset(int v) { offset = v; }
    }

    private static String url, user, password;

    @BeforeClass public static void database() throws Exception {
        url = System.getProperty("spp.test.postgres.url");
        Assume.assumeNotNull(url);
        user = System.getProperty("spp.test.postgres.user", "postgres");
        password = System.getProperty("spp.test.postgres.password", "postgres");
        try (Connection c = DriverManager.getConnection(url, user, password); var s = c.createStatement()) {
            s.execute("drop table if exists trades");
            s.execute("create table trades (market text, qty int, trade_day date)");
            s.execute("insert into trades values ('A', 5, '2026-12-01'), ('A', 7, '2026-12-02'), ('B', 20, '2026-12-02'), "
                    + "('C', 1, '2026-12-03'), ('D', 3, '2026-12-04')");
        }
    }

    private static ObjectRepository repository() {
        return (ObjectRepository) Proxy.newProxyInstance(ObjectRepository.class.getClassLoader(), new Class<?>[]{ObjectRepository.class},
                (proxy, method, args) -> {
                    if (!method.getName().equals("withQueryConnection")) throw new UnsupportedOperationException(method.getName());
                    try (Connection c = DriverManager.getConnection(url, user, password)) {
                        return ((ObjectRepository.ConnectionWork<?>) args[0]).apply(c);
                    }
                });
    }

    private static QueryExecutor bind(String statement) {
        return new MybatisQueryProvider().bind(new QueryBinding("svc", "mybatis", "mappers/pg-stats.xml#" + statement, 1, ""));
    }

    private static List<?> run(QueryExecutor executor, Filter filter, boolean scalar, Class<?> row) {
        return executor.execute(new QueryCall(Map.of("filter", filter), row, scalar, repository()));
    }

    private static String show(Object row) {
        var s = (DailyStat) row;
        return s.getMarket() + ":" + s.getVolume() + ":" + s.getDeals() + ":" + s.getFirstDay() + ":" + s.getLastDay();
    }

    @Test public void groupByWithOptionalFilterDateRangeAndPaging() {
        var stats = bind("stats");
        var filter = new Filter();
        assertEquals(List.of("B:20:1:2026-12-02:2026-12-02", "A:12:2:2026-12-01:2026-12-02", "D:3:1:2026-12-04:2026-12-04",
                "C:1:1:2026-12-03:2026-12-03"), run(stats, filter, false, DailyStat.class).stream().map(MybatisQueryProviderPostgresTest::show).toList());

        filter.setMarket("A");
        assertEquals(List.of("A:12:2:2026-12-01:2026-12-02"),
                run(stats, filter, false, DailyStat.class).stream().map(MybatisQueryProviderPostgresTest::show).toList());

        filter.setMarket(null);
        filter.setFrom(LocalDate.parse("2026-12-02"));
        filter.setTo(LocalDate.parse("2026-12-04"));
        assertEquals(List.of("B:20:1:2026-12-02:2026-12-02", "A:7:1:2026-12-02:2026-12-02", "C:1:1:2026-12-03:2026-12-03"),
                run(stats, filter, false, DailyStat.class).stream().map(MybatisQueryProviderPostgresTest::show).toList());

        filter.setPageSize(1);
        filter.setOffset(1);
        assertEquals(List.of("A:7:1:2026-12-02:2026-12-02"),
                run(stats, filter, false, DailyStat.class).stream().map(MybatisQueryProviderPostgresTest::show).toList());
    }

    @Test public void singleRowWithSubquery() {
        var rows = run(bind("summary"), new Filter(), true, DailyStat.class);
        assertEquals(1, rows.size());
        assertEquals("ALL:31:4:2026-12-02:2026-12-04", show(rows.getFirst()));
    }

    @Test public void unknownStatementFailsAtFirstUse() {
        var executor = bind("nope");
        assertThrows(IllegalArgumentException.class, () -> run(executor, new Filter(), false, DailyStat.class));
    }

    @Test public void unknownProviderIsReportedByName() {
        var failure = assertThrows(IllegalStateException.class, () -> QueryProviders.require("jooq"));
        assertTrue(failure.getMessage().contains("jooq"));
        assertEquals("mybatis", QueryProviders.require("mybatis").name());
    }
}
