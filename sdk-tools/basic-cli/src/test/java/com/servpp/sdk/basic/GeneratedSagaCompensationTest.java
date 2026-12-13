package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.Service;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.server.DefaultServiceContainer;
import com.servpp.service.ngr.LocalBlocks;
import com.servpp.service.ngr.LocalTx;
import com.servpp.service.transaction.TransactionMode;
import com.servpp.service.transaction.TransactionOutcomes;
import com.servpp.service.transaction.TransactionPropagation;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/**
 * SAGA stages with generated updates (A-453): S++ + APP generated and compiled, run on H2 with the generated APP
 * tables. The first SAGA stage commits the generated insert and upsert; the second stage's insert fails; the generated
 * writes recorded their rows (SagaStageImages.beforeWrite at each write site), so the first stage is compensated
 * automatically: the inserted row is gone and the upserted row holds its old facts again.
 */
public class GeneratedSagaCompensationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void aCommittedSagaStageIsCompensatedFromTheRowsItsGeneratedWritesFound() throws Exception {
        var input = temporary.newFolder().toPath();
        Files.writeString(input.resolve("shop.spp"), """
                domain shop;
                Role Item short item, items { String code; int qty; }
                Role Shelf short shelf, shelves { String code; int qty; }
                Contract Ticket short ticket, tickets { String code; int qty; }
                atomic update addItem(Item);
                atomic update storeShelf(Shelf);
                atomic update addTicket(Ticket);
                Scenario place(Item, Shelf, Ticket) { transaction { addItem(item); storeShelf(shelf); addTicket(ticket); } }
                """);
        // The SDK accepts saga on scenarios only (atomics keep their own mode and resource, with snapshot rules as
        // recovery evidence); Community then runs the scenario's block as one local AT block. The SAGA stages of
        // LocalBlocks.staged are driven below with the generated updates, in the emitted shape (lang
        // DeclaredTransactionModeTest.sagaBlockCommitsOneStagePerResource).
        Files.writeString(input.resolve("shop.app"), """
                domain shop;
                tables roles {
                    table ITEMS(Item) { primarykey(Item.code); }
                    table SHELVES(Shelf) { primarykey(Shelf.code); }
                }
                tables contracts {
                    table TICKETS(Ticket) { primarykey(Ticket.code); }
                }
                scope { local {
                    at resource(stock) persist item insert keys (code) snapshot(item.code) addItem;
                    at resource(stock) persist shelf upsert keys (code) snapshot(shelf.code) storeShelf;
                    at resource(tickets) persist ticket insert keys (code) snapshot(ticket.code) addTicket;
                    saga place;
                } }
                """);
        String url = "jdbc:h2:mem:generated_saga_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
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
        Path place = output.resolve("src/main/java/com/servpp/generated/shop/service/SimplePlace.java");
        String scenario = Files.readString(place);
        assertTrue(scenario, scenario.contains("LocalBlocks.localBlock(com.servpp.service.transaction.TransactionMode.AT"));
        String addItemJava = Files.readString(output.resolve("src/main/java/com/servpp/generated/shop/service/SimpleAddItem.java"));
        assertTrue(addItemJava, addItemJava.contains("com.servpp.service.ngr.SagaStageImages.beforeWrite($sppTx, this, $sppRepo, \"Item\""));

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
            runtime.useTables((com.servpp.service.repository.TableRegistry) loader.loadClass("com.servpp.generated.shop.repo.ShopTables").getConstructor().newInstance());
            try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
                statement.executeUpdate("insert into SHELVES (code, qty) values ('S1', 5)");
                statement.executeUpdate("insert into TICKETS (code, qty) values ('T1', 1)");
            }
            var services = DefaultServiceContainer.getInstance();
            var generated = runtime.getGeneratedServiceRuntime();
            for (String name : List.of("AddItem", "StoreShelf", "AddTicket", "Place")) wiredRegister(generated, services, service(loader, name));

            Object item = model(loader, "Item", "I1", 3), shelf = model(loader, "Shelf", "S1", 9), ticket = model(loader, "Ticket", "T1", 7);
            var request = loader.loadClass("com.servpp.generated.shop.model.PlaceRequest").getConstructor().newInstance();
            request.getClass().getMethod("setItem", item.getClass()).invoke(request, item);
            request.getClass().getMethod("setShelf", shelf.getClass()).invoke(request, shelf);
            request.getClass().getMethod("setTicket", ticket.getClass()).invoke(request, ticket);
            assertThrows(RuntimeException.class, () -> runtime.executeGeneratedService("place", request));
            assertEquals("the AT block rolls back as one", 0, count(dataSource, "select count(*) from ITEMS"));
            assertEquals(5, count(dataSource, "select qty from SHELVES where code = 'S1'"));

            // The emitted SAGA stages: stage one (resource stock) inserts the item and upserts the shelf on its own
            // LocalTx and commits; stage two (resource tickets) inserts the existing ticket and fails.
            Service addItem = services.getService("addItem"), storeShelf = services.getService("storeShelf"), addTicket = services.getService("addTicket");
            Object item2 = model(loader, "Item", "I2", 3), shelf2 = model(loader, "Shelf", "S1", 9), ticket2 = model(loader, "Ticket", "T1", 7);
            Throwable[] failure = {null};
            try {
                LocalBlocks.staged(TransactionPropagation.REQUIRED, new Object[]{item2, shelf2, ticket2},
                        new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{addItem, storeShelf}, () -> stage(addItem, (tx) -> {
                            body(addItem, tx, item2);
                            body(storeShelf, tx, shelf2);
                        })),
                        new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{addTicket}, () -> stage(addTicket, tx -> body(addTicket, tx, ticket2))));
            } catch (RuntimeException expected) { failure[0] = expected; }
            assertNotNull("the second stage's insert of an existing ticket fails", failure[0]);
            StringBuilder chain = new StringBuilder();
            for (Throwable cause = failure[0]; cause != null; cause = cause.getCause()) chain.append(cause).append(" | ");
            assertTrue("the failure is the second stage's: " + chain, chain.toString().contains("PERSISTENCE_ALREADY_EXISTS"));
            assertEquals(java.util.Arrays.toString(failure[0].getSuppressed()), 0, failure[0].getSuppressed().length);
            assertEquals(TransactionOutcomes.Outcome.ROLLED_BACK, TransactionOutcomes.outcome(failure[0]));
            assertEquals("the inserted item is compensated", 0, count(dataSource, "select count(*) from ITEMS"));
            assertEquals("the upserted shelf holds its old facts", 5, count(dataSource, "select qty from SHELVES where code = 'S1'"));
            assertEquals("the existing ticket is untouched", 1, count(dataSource, "select qty from TICKETS where code = 'T1'"));

            // Without a later failure the stage stays committed.
            LocalBlocks.staged(TransactionPropagation.REQUIRED, new Object[]{item2, shelf2},
                    new LocalBlocks.Stage(TransactionMode.SAGA, new Service[]{addItem, storeShelf}, () -> stage(addItem, tx -> {
                        body(addItem, tx, item2);
                        body(storeShelf, tx, shelf2);
                    })));
            assertEquals(1, count(dataSource, "select count(*) from ITEMS"));
            assertEquals(9, count(dataSource, "select qty from SHELVES where code = 'S1'"));
        } finally {
            Thread.currentThread().setContextClassLoader(previousLoader);
        }
    }

    interface StageBody { void run(LocalTx tx) throws Exception; }

    /** The emitted stage body: a LocalTx on the first update's repository, the updates' $body calls, commit. */
    private static void stage(Service first, StageBody body) {
        try (LocalTx tx = LocalTx.forService(first)) {
            try {
                body.run(tx);
                tx.commit();
            } catch (RuntimeException failure) { tx.fail(failure); throw failure; }
            catch (Exception failure) { tx.fail(failure); throw new IllegalStateException(failure); }
        } catch (java.sql.SQLException sql) { throw new IllegalStateException(sql); }
    }

    /** {@code update.$body(tx, argument)}, as the emitted stage calls it. */
    private static void body(Service update, LocalTx tx, Object argument) throws Exception {
        try {
            var method = update.getClass().getMethod("$body", LocalTx.class, argument.getClass());
            // The emitted stage runs inside its scenario (P0-b: atomics are called from their scenario).
            com.servpp.service.runtime.GeneratedServiceEntry.inTestScenario(() -> {
                try { return method.invoke(update, tx, argument); }
                catch (ReflectiveOperationException failure) { throw new java.lang.reflect.UndeclaredThrowableException(failure); }
            });
        } catch (java.lang.reflect.UndeclaredThrowableException wrapped) {
            if (wrapped.getCause() instanceof java.lang.reflect.InvocationTargetException failure
                    && failure.getCause() instanceof RuntimeException runtime) throw runtime;
            throw wrapped;
        }
    }

    private static Object model(ClassLoader loader, String type, String code, int qty) throws ReflectiveOperationException {
        var cls = loader.loadClass("com.servpp.generated.shop.model." + type);
        var value = cls.getConstructor().newInstance();
        cls.getMethod("setCode", String.class).invoke(value, code);
        cls.getMethod("setQty", Integer.class).invoke(value, qty);
        return value;
    }

    private static int count(javax.sql.DataSource dataSource, String sql) throws Exception {
        try (var connection = dataSource.getConnection(); var rows = connection.createStatement().executeQuery(sql)) {
            assertTrue(sql, rows.next());
            return rows.getInt(1);
        }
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
