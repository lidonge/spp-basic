package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.Service;
import com.servpp.service.technical.ReadSource;
import com.servpp.service.technical.TechnicalInvocation;
import com.servpp.service.technical.TechnicalService;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.server.DefaultServiceContainer;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/** APP {@code query ... using mybatis "mapper.xml#statement"} on generated services, against H2. */
public class GeneratedAppQueryBindingTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    public static final class Replica implements TechnicalService {
        static final DriverManagerJdbcDataSource source = new DriverManagerJdbcDataSource("org.h2.Driver",
                "jdbc:h2:mem:standby_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", null, null);
        @Override public java.util.Set<Capability> capabilities() { return java.util.Set.of(Capability.SELECT_READ_SOURCE); }
        @Override public void handle(TechnicalInvocation event) { event.call().useReadSource(ReadSource.of(source)); }
    }

    @Test public void mybatisStatementsFillAListAndASingleRow() throws Exception { mybatis(false); }

    @Test public void interceptedListUsesReplicaAndScalarUsesPrimary() throws Exception { mybatis(true); }

    private void mybatis(boolean split) throws Exception {
        var input = temporary.newFolder().toPath();
        var mapper = input.resolve("stats.xml");
        Files.writeString(mapper, """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="stats">
                  <select id="stats" resultType="result">
                    select market, sum(qty) as volume, count(*) as deals from TRADES
                    <where>
                      <if test="filter.market != null and filter.market != ''">market = #{filter.market}</if>
                      <if test="filter.fromDay != null and filter.fromDay != ''">and bizDate &gt;= #{filter.fromDay}</if>
                      <if test="filter.toDay != null and filter.toDay != ''">and bizDate &lt; #{filter.toDay}</if>
                    </where>
                    group by market order by volume desc, market
                    limit #{filter.pageSize} offset #{filter.offset}
                  </select>
                  <select id="total" resultType="Stat">
                    select max(market) as market, sum(qty) as volume, count(*) as deals from TRADES
                    where market = #{filter.market}
                  </select>
                </mapper>
                """);
        Files.writeString(input.resolve("stats.spp"), """
                domain stats;
                Role Trade short trade, trades { String market; int seq; int qty; String bizDate; }
                Role Filter short filter { String market; String fromDay; String toDay; int pageSize; int offset; }
                Role Stat short stat, stats { String market; int volume; int deals; }
                atomic query marketStats(Filter, Stat[]);
                atomic query marketTotal(Filter, Stat);
                readonly Scenario readStats(Filter, Stat[]) { marketStats; }
                readonly Scenario readTotal(Filter, Stat) { marketTotal; }
                """);
        Files.writeString(input.resolve("stats.app"), """
                domain stats;
                tables roles {
                    table TRADES(Trade) { primarykey(Trade.market, Trade.seq); }
                }
                scope { local {
                    query stats using mybatis "%1$s#stats" marketStats;
                    query stat using mybatis "%1$s#total" marketTotal;
                } }
                """.formatted(mapper));
        String url = "jdbc:h2:mem:query_binding_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        Files.writeString(input.resolve("stats.phy"), """
                domain stats;
                phy { environment develop {
                    repository stats {
                        adapter jdbcObjectRepository;
                        config default = true;
                        config appDdlTables = true;
                        config datasourceUrl = "%s";
                        config driverClassName = "org.h2.Driver";
                    }
                } }
                """.formatted(url));
        if (split) {
            Files.writeString(input.resolve("reads.app"), """
                    domain stats;
                    technical services { replica; primaryRead; }
                    intercept marketStats { before: replica; }
                    intercept marketTotal { before: primaryRead; }
                    """);
            Files.writeString(input.resolve("reads.phy"), """
                    domain stats;
                    phy {
                        technical service replica { implementation: "com.servpp.sdk.basic.GeneratedAppQueryBindingTest.Replica"; }
                        technical service primaryRead { implementation: "com.servpp.service.technical.PrimaryRead"; }
                    }
                    """);
            try (var connection = Replica.source.getConnection(); var statement = connection.createStatement()) {
                statement.executeUpdate("create table TRADES (market varchar, qty int, bizDate varchar)");
                statement.executeUpdate("insert into TRADES values ('B',30,'2026-12-02'), ('A',4,'2026-12-02')");
            }
        }
        var output = temporary.getRoot().toPath().resolve("out");
        Main.run(new String[]{"generate", "--source", input.toString(), "--output", output.toString()});
        var classes = temporary.newFolder().toPath();
        var arguments = new ArrayList<>(List.of("-d", classes.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(String[]::new)));

        var dataSource = new DriverManagerJdbcDataSource("org.h2.Driver", url, null, null);
        var previousLoader = Thread.currentThread().getContextClassLoader();
        try (var loader = new URLClassLoader(new URL[]{classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()},
                getClass().getClassLoader())) {
            Thread.currentThread().setContextClassLoader(loader);
            var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(dataSource, new ObjectMapper(), ignored -> null);
            var resources = output.resolve("src/main/resources/META-INF/spp");
            try (var catalog = Files.newInputStream(resources.resolve("app-ddl.properties"))) {
                runtime.loadAppDdlCatalog(catalog);
            }
            try (var physical = Files.newInputStream(resources.resolve("physical.properties"))) {
                runtime.loadPhysicalRuntimeCatalog(physical);
            }
            runtime.useTables((com.servpp.service.repository.TableRegistry) loader.loadClass("com.servpp.generated.stats.repo.StatsTables").getConstructor().newInstance());
            try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
                statement.executeUpdate("insert into TRADES (market, seq, qty, bizDate) values "
                        + "('A', 1, 5, '2026-12-01'), ('A', 2, 7, '2026-12-02'), ('B', 1, 20, '2026-12-02'), ('C', 1, 1, '2026-12-03')");
            }
            var generated = runtime.getGeneratedServiceRuntime();
            var services = DefaultServiceContainer.getInstance();
            for (String name : List.of("MarketStats", "MarketTotal", "ReadStats", "ReadTotal")) wiredRegister(generated, services, service(loader, name));

            var filterClass = loader.loadClass("com.servpp.generated.stats.model.Filter");
            var filter = filterClass.getConstructor().newInstance();
            set(filter, "setPageSize", Integer.class, 10);
            set(filter, "setOffset", Integer.class, 0);
            var listType = loader.loadClass("com.servpp.generated.stats.model.ReadStatsRequest");
            var request = listType.getConstructor().newInstance();
            listType.getMethod("setFilter", filterClass).invoke(request, filter);
            listType.getMethod("setStats", List.class).invoke(request, new ArrayList<>());
            runtime.executeGeneratedService("readStats", request);
            assertEquals(split ? List.of("B:30:1", "A:4:1") : List.of("B:20:1", "A:12:2", "C:1:1"), stats((List<?>) listType.getMethod("getStats").invoke(request)));

            // optional filter, date range and pagination are mapper SQL
            set(filter, "setFromDay", String.class, "2026-12-02");
            set(filter, "setToDay", String.class, "2026-12-03");
            set(filter, "setPageSize", Integer.class, 1);
            set(filter, "setOffset", Integer.class, 1);
            listType.getMethod("setStats", List.class).invoke(request, new ArrayList<>());
            runtime.executeGeneratedService("readStats", request);
            assertEquals(List.of(split ? "A:4:1" : "A:7:1"), stats((List<?>) listType.getMethod("getStats").invoke(request)));

            // a single row
            set(filter, "setMarket", String.class, "A");
            var totalType = loader.loadClass("com.servpp.generated.stats.model.ReadTotalRequest");
            var statClass = loader.loadClass("com.servpp.generated.stats.model.Stat");
            var total = totalType.getConstructor().newInstance();
            totalType.getMethod("setFilter", filterClass).invoke(total, filter);
            var stat = statClass.getConstructor().newInstance();
            totalType.getMethod("setStat", statClass).invoke(total, stat);
            runtime.executeGeneratedService("readTotal", total);
            assertEquals("A:12:2", stats(List.of(stat)).getFirst());
        } finally {
            Thread.currentThread().setContextClassLoader(previousLoader);
        }
    }

    /** Another provider replaces MyBatis by changing only the APP line; SPP and generated callers stay the same. */
    @Test public void anotherProviderServesTheSameContract() throws Exception {
        com.servpp.service.query.QueryProviders.register(new com.servpp.service.query.QueryProvider() {
            @Override public String name() { return "fixed"; }
            @Override public com.servpp.service.query.QueryExecutor bind(com.servpp.service.query.QueryBinding binding) {
                return call -> {
                    try {
                        var row = call.rowType().getConstructor().newInstance();
                        call.rowType().getMethod("setMarket", String.class).invoke(row, binding.reference());
                        call.rowType().getMethod("setVolume", Integer.class).invoke(row, 42);
                        return List.of(row);
                    } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
                };
            }
        });
        var input = temporary.newFolder().toPath();
        Files.writeString(input.resolve("stats.spp"), """
                domain stats;
                Role Filter short filter { String market; }
                Role Stat short stat, stats { String market; int volume; int deals; }
                atomic query marketStats(Filter, Stat[]);
                readonly Scenario readStats(Filter, Stat[]) { marketStats; }
                """);
        Files.writeString(input.resolve("stats.app"), """
                domain stats;
                scope { local { query stats using fixed "ZZ" marketStats; } }
                """);
        var output = temporary.getRoot().toPath().resolve("out2");
        Main.run(new String[]{"generate", "--source", input.toString(), "--output", output.toString()});
        var classes = temporary.newFolder().toPath();
        var arguments = new ArrayList<>(List.of("-d", classes.toString()));
        try (var files = Files.walk(output.resolve("src/main/java"))) {
            files.filter(file -> file.toString().endsWith(".java")).map(Object::toString).sorted().forEach(arguments::add);
        }
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(String[]::new)));
        var dataSource = new DriverManagerJdbcDataSource("org.h2.Driver", "jdbc:h2:mem:fixed_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", null, null);
        var previousLoader = Thread.currentThread().getContextClassLoader();
        try (var loader = new URLClassLoader(new URL[]{classes.toUri().toURL(), output.resolve("src/main/resources").toUri().toURL()},
                getClass().getClassLoader())) {
            Thread.currentThread().setContextClassLoader(loader);
            var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(dataSource, new ObjectMapper(), ignored -> null);
            var generated = runtime.getGeneratedServiceRuntime();
            var services = DefaultServiceContainer.getInstance();
            for (String name : List.of("MarketStats", "ReadStats")) wiredRegister(generated, services, service(loader, name));
            var type = loader.loadClass("com.servpp.generated.stats.model.ReadStatsRequest");
            var request = type.getConstructor().newInstance();
            var filterClass = loader.loadClass("com.servpp.generated.stats.model.Filter");
            type.getMethod("setFilter", filterClass).invoke(request, filterClass.getConstructor().newInstance());
            type.getMethod("setStats", List.class).invoke(request, new ArrayList<>());
            runtime.executeGeneratedService("readStats", request);
            assertEquals(List.of("ZZ:42:null"), stats((List<?>) type.getMethod("getStats").invoke(request)));
        }
    }

    private static List<String> stats(List<?> rows) throws ReflectiveOperationException {
        var result = new ArrayList<String>();
        for (var row : rows) {
            var type = row.getClass();
            result.add(type.getMethod("getMarket").invoke(row) + ":" + type.getMethod("getVolume").invoke(row)
                    + ":" + type.getMethod("getDeals").invoke(row));
        }
        return result;
    }

    private static void set(Object target, String method, Class<?> type, Object value) throws ReflectiveOperationException {
        target.getClass().getMethod(method, type).invoke(target, value);
    }

    private static Service service(ClassLoader loader, String name) throws ReflectiveOperationException {
        return com.servpp.service.server.DefaultServiceContainer.construct(loader.loadClass("com.servpp.generated.stats.service.Simple" + name), com.servpp.service.server.DefaultServiceContainer.getInstance());
    }

    /** What the generated application does before installing a service: wire it (sppWire) when its APP rules take runtime resources. */
    private static void wiredRegister(com.servpp.service.repository.GeneratedServiceRuntime generated,
                                      com.servpp.service.server.DefaultServiceContainer services, Object service) {
        if (service instanceof com.servpp.service.repository.GeneratedWiring wired) wired.sppWire(generated.wiring());
        generated.register(services, (com.servpp.service.Service) service);
    }
}
