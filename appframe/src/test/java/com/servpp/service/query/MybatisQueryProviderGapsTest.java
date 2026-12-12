package com.servpp.service.query;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.servpp.service.repository.JdbcObjectSnapshotStore;
import com.servpp.service.runtime.WireMappedEnum;
import com.servpp.service.repository.ObjectRepository;
import com.servpp.service.transaction.JdbcSagaLogStore;
import com.servpp.service.transaction.JdbcTccBranchStore;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import static org.junit.Assert.*;

/** Gaps found on PostgreSQL: enum codes, per-statement result alias, all-NULL rows, dialect-aware DDL. H2 always; PostgreSQL with -Dspp.test.postgres.url. */
@RunWith(Parameterized.class)
public class MybatisQueryProviderGapsTest {
    public enum Status implements WireMappedEnum {
        OPEN("O"), CLOSED("C");
        private final String code;
        Status(String code) { this.code = code; }
        @Override public String getValue() { return code; }
        @JsonCreator public static Status fromValue(String code) {
            for (var s : values()) if (s.code.equals(code)) return s;
            throw new IllegalArgumentException(code);
        }
    }

    public enum Plain { RED, BLUE }

    public static class Order extends com.servpp.service.ngr.TestModel {
        private Integer id; private Status status; private String note;
        public Integer getId() { return id; } public void setId(Integer v) { id = v; }
        public Status getStatus() { return status; } public void setStatus(Status v) { status = v; }
        public String getNote() { return note; } public void setNote(String v) { note = v; }
    }

    public static class Name extends com.servpp.service.ngr.TestModel {
        private String name;
        public String getName() { return name; } public void setName(String v) { name = v; }
    }

    public static class Params extends com.servpp.service.ngr.TestModel {
        private Status status;
        public Status getStatus() { return status; } public void setStatus(Status v) { status = v; }
    }

    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> databases() {
        var list = new ArrayList<Object[]>();
        list.add(new Object[]{"h2", "jdbc:h2:mem:gaps;DB_CLOSE_DELAY=-1", "sa", ""});
        String pg = System.getProperty("spp.test.postgres.url");
        if (pg != null) list.add(new Object[]{"postgres", pg, System.getProperty("spp.test.postgres.user", "postgres"),
                System.getProperty("spp.test.postgres.password", "postgres")});
        return list;
    }

    private final String url, user, password;

    public MybatisQueryProviderGapsTest(String name, String url, String user, String password) {
        this.url = url; this.user = user; this.password = password;
    }

    @Before public void tables() throws Exception {
        try (Connection c = DriverManager.getConnection(url, user, password); var s = c.createStatement()) {
            s.execute("drop table if exists gap_orders");
            s.execute("drop table if exists gap_names");
            s.execute("create table gap_orders (id int, status varchar(10), note varchar(20))");
            s.execute("create table gap_names (name varchar(20))");
            s.execute("insert into gap_orders values (1, 'O', 'a'), (2, 'C', 'b'), (3, 'O', null)");
            s.execute("insert into gap_names values ('x'), ('y')");
        }
    }

    private ObjectRepository repository() {
        return (ObjectRepository) Proxy.newProxyInstance(ObjectRepository.class.getClassLoader(), new Class<?>[]{ObjectRepository.class},
                (proxy, method, args) -> {
                    try (Connection c = DriverManager.getConnection(url, user, password)) {
                        return ((ObjectRepository.ConnectionWork<?>) args[0]).apply(c);
                    }
                });
    }

    private List<?> run(String statement, Map<String, Object> parameters, Class<?> row) {
        var executor = new MybatisQueryProvider().bind(new QueryBinding("svc", "mybatis", "mappers/gaps.xml#" + statement, 1, ""));
        return executor.execute(new QueryCall(parameters, row, false, repository()));
    }

    @Test public void enumColumnsMapByStoredCode() {
        var rows = run("allOrders", Map.of(), Order.class);
        assertEquals(List.of(Status.OPEN, Status.CLOSED, Status.OPEN), rows.stream().map(r -> ((Order) r).getStatus()).toList());
        var closed = run("orders", Map.of("status", Status.CLOSED), Order.class);
        assertEquals(List.of(2), closed.stream().map(r -> ((Order) r).getId()).toList());
    }

    @Test public void resultAliasResolvesForEveryStatement() {
        assertEquals(3, run("allOrders", Map.of(), Order.class).size());
        assertEquals(List.of("x", "y"), run("names", Map.of(), Name.class).stream().map(r -> ((Name) r).getName()).toList());
    }

    @Test public void allNullRowMapsToAnInstance() {
        var rows = run("nulls", Map.of(), Order.class);
        assertEquals(1, rows.size());
        assertNotNull(rows.getFirst());
        assertNull(((Order) rows.getFirst()).getStatus());
    }

    @Test public void ddlWorksOnThisDialect() throws Exception {
        DataSource source = (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[]{DataSource.class},
                (proxy, method, args) -> {
                    if (!method.getName().equals("getConnection")) throw new UnsupportedOperationException(method.getName());
                    return DriverManager.getConnection(url, user, password);
                });
        try (Connection c = source.getConnection(); var s = c.createStatement()) {
            for (String t : List.of("gap_snap", "gap_snap_tx_history", "gap_snap_tx_archive", "gap_saga", "gap_tcc")) s.execute("drop table if exists " + t);
        }
        new JdbcObjectSnapshotStore(source, Object::toString, "gap_snap");
        new JdbcSagaLogStore(source, "gap_saga");
        new JdbcTccBranchStore(source, "gap_tcc");
    }
}
