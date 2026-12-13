package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.Service;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.repository.ObjectRepository;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.server.DefaultServiceContainer;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import javax.tools.ToolProvider;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/**
 * Single-thread timing of the repository read path on generated code (keyed read scenario, repository find and
 * update), for relative A/B runs only. Runs with -Ds3.bench=true; prints medians of batch timings in ns per call.
 */
public class RepositoryReadBench {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void keyedReadsAndUpdates() throws Exception {
        Assume.assumeTrue(Boolean.getBoolean("s3.bench"));
        var input = temporary.newFolder().toPath();
        Files.writeString(input.resolve("shop.spp"), """
                domain shop;
                Entity Item short item, items { String code; String label; int qty; }
                Role Req short req { String code; }
                take Req as Item { code = code; }
                readonly Scenario showItem(Item, Req) { findItem by req; identify(item); }
                """);
        String url = "jdbc:h2:mem:bench_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        Files.writeString(input.resolve("shop.app"), "domain shop;\ntables entities { table ITEMS(Item) { primarykey(Item.code); } }\nscope { local { repository item where (code == item.code) using shop findItem; } }\n");
        Files.writeString(input.resolve("shop.phy"), """
                domain shop;
                phy { environment develop {
                    repository shop {
                        adapter jdbcObjectRepository;
                        config default = true;
                        config appDdlTables = true;
                        config datasourceUrl = "%s";
                        config driverClassName = "org.h2.Driver";
                    }
                } }
                """.formatted(url));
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
            try (var catalog = Files.newInputStream(resources.resolve("app-ddl.properties"))) { runtime.loadAppDdlCatalog(catalog); }
            try (var physical = Files.newInputStream(resources.resolve("physical.properties"))) { runtime.loadPhysicalRuntimeCatalog(physical); }
            int rows = 1000;
            try (var connection = dataSource.getConnection(); var insert = connection.prepareStatement("insert into ITEMS (code, label, qty) values (?, ?, ?)")) {
                for (int i = 0; i < rows; i++) {
                    insert.setString(1, "I" + i); insert.setString(2, "label " + i); insert.setInt(3, i);
                    insert.executeUpdate();
                }
            }
            var generated = runtime.getGeneratedServiceRuntime();
            var services = DefaultServiceContainer.getInstance();
            for (String name : List.of("FindItem", "ShowItem")) wiredRegister(generated, services, service(loader, name));
            var itemClass = loader.loadClass("com.servpp.generated.shop.model.Item");
            var reqClass = loader.loadClass("com.servpp.generated.shop.model.Req");
            var requestClass = loader.loadClass("com.servpp.generated.shop.model.ShowItemRequest");
            var setItem = requestClass.getMethod("setItem", itemClass);
            var setReq = requestClass.getMethod("setReq", reqClass);
            var getItem = requestClass.getMethod("getItem");
            var setCode = reqClass.getMethod("setCode", String.class);
            var getQty = itemClass.getMethod("getQty");
            var requests = new Object[rows];
            ObjectRepository repository = runtime.getRepository();

            Runnable scenario = new Runnable() {
                int next;
                @Override public void run() {
                    try {
                        int i = next++ % rows;
                        var request = requestClass.getConstructor().newInstance();
                        var req = reqClass.getConstructor().newInstance();
                        setCode.invoke(req, "I" + i);
                        setItem.invoke(request, itemClass.getConstructor().newInstance());
                        setReq.invoke(request, req);
                        runtime.executeGeneratedService("showItem", request);
                        if (((Number) getQty.invoke(getItem.invoke(request))).intValue() != i) throw new IllegalStateException("wrong row");
                    } catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
                }
            };
            Runnable find = new Runnable() {
                int next;
                @Override public void run() {
                    int i = next++ % rows;
                    if (repository.find("Item", "I" + i, itemClass).isEmpty()) throw new IllegalStateException("missing row");
                }
            };
            report("scenario showItem (emitted read)", scenario);
            report("repository find by key", find);
        } finally {
            Thread.currentThread().setContextClassLoader(previousLoader);
        }
    }

    private static void report(String name, Runnable call) {
        int batch = Integer.getInteger("s3.bench.batch", 2000), batches = Integer.getInteger("s3.bench.batches", 15);
        for (int i = 0; i < batch * 5; i++) call.run();
        long[] ns = new long[batches];
        for (int b = 0; b < batches; b++) {
            long t0 = System.nanoTime();
            for (int i = 0; i < batch; i++) call.run();
            ns[b] = (System.nanoTime() - t0) / batch;
        }
        Arrays.sort(ns);
        System.out.println("S3BENCH " + name + " median_ns=" + ns[batches / 2] + " min_ns=" + ns[0]);
    }

    private static Service service(ClassLoader loader, String name) throws ReflectiveOperationException {
        return DefaultServiceContainer.construct(loader.loadClass("com.servpp.generated.shop.service.Simple" + name), DefaultServiceContainer.getInstance());
    }

    /** What the generated application does before installing a service: wire it (sppWire) when its APP rules take runtime resources. */
    private static void wiredRegister(com.servpp.service.repository.GeneratedServiceRuntime generated,
                                      com.servpp.service.server.DefaultServiceContainer services, Object service) {
        if (service instanceof com.servpp.service.repository.GeneratedWiring wired) wired.sppWire(generated.wiring());
        generated.register(services, (com.servpp.service.Service) service);
    }
}
