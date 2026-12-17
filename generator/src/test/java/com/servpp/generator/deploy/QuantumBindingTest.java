package com.servpp.generator.deploy;

import com.servpp.service.runtime.PhysicalRuntimeCatalog;
import com.servpp.lang.emit.native_.AppWiringEmit;
import com.servpp.service.extension.QuantumStoreAdapterFactory;
import com.servpp.service.transaction.QuantumAccessAdapter;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import org.junit.Test;
import static org.junit.Assert.*;

public class QuantumBindingTest {
    public static final class CoordinatedStore implements QuantumStoreAdapterFactory {
        @Override public boolean supports(String adapter) { return "coordinatedTest".equals(adapter); }
        @Override public String coordinatorIdentity(Map<String, String> configuration) { return configuration.get("server"); }
        @Override public Optional<QuantumAccessAdapter> install(Context context) { throw new AssertionError(); }
    }

    @Test public void coordinatedDomainsKeepSeparateStoresAndRejectAmbiguousResources() throws Exception {
        var root = java.nio.file.Files.createTempDirectory("coordinated-store");
        var providers = java.nio.file.Files.createDirectories(root.resolve("META-INF/services"));
        java.nio.file.Files.writeString(providers.resolve(QuantumStoreAdapterFactory.class.getName()), CoordinatedStore.class.getName());
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        try (var loader = new java.net.URLClassLoader(new java.net.URL[]{root.toUri().toURL()}, previous)) {
            thread.setContextClassLoader(loader);
            var phy = new Properties();
            phy.setProperty("quantumStores", "left,right");
            phy.setProperty("repositories", "left,right");
            for (String name : List.of("left", "right")) {
                phy.setProperty("quantumStore." + name + ".adapter", "coordinatedTest");
                phy.setProperty("quantumStore." + name + ".config.server", "shared");
                phy.setProperty("quantumStore." + name + ".config.datasourceUrl", "jdbc:h2:mem:" + name);
                phy.setProperty("repository." + name + ".adapter", "jdbcObjectRepository");
                phy.setProperty("repository." + name + ".config.default", "true");
                phy.setProperty("repository." + name + ".config.datasourceUrl", "jdbc:h2:mem:rows");
            }
            java.util.function.Supplier<String> compile = () -> new LocalWiringCompiler(phy, new Properties(), new Properties(), true)
                    .members(new AppWiringEmit.JdbcSources(), List.of(), "example");
            var code = compile.get();
            assertTrue(code, code.contains("QuantumStoreAdapterFactory.JdbcContext"));
            assertTrue(code, code.contains("sources.store_left") && code.contains("sources.store_right"));
            assertFalse(code.contains("loadPhysicalRuntimeCatalog"));
            phy.setProperty("repository.right.config.datasourceUrl", "jdbc:h2:mem:other");
            String unbound = assertThrows(IllegalStateException.class, compile::get).getMessage();
            assertTrue(unbound, unbound.startsWith("APP_REPOSITORY_BINDING_REQUIRED: the default repositories left, right differ"));
            phy.setProperty("quantumStore.right.config.server", "different");
            assertTrue(assertThrows(IllegalStateException.class, compile::get).getMessage().contains("Incompatible coordinated store"));
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    private String select(String first, String second) {
        var physical = new Properties();
        physical.setProperty("quantumStores", "orders,stock");
        physical.setProperty("quantumStore.orders.adapter", first);
        physical.setProperty("quantumStore.stock.adapter", second);
        return LocalWiringCompiler.selectStore(PhysicalRuntimeCatalog.fromProperties(physical)).name();
    }

    @Test public void communityDoesNotImplicitlyInstallAnExtension() {
        var failure = assertThrows(IllegalStateException.class, () -> select("testSettlement", "testSettlement"));
        assertTrue(failure.getMessage().contains("requires Enterprise"));
    }

    @Test public void mixedStoreKindsCannotSilentlyKeepThePreviousStore() {
        var failure = assertThrows(IllegalStateException.class, () -> select("jdbcQuantum", "closedSettlement"));
        assertTrue(failure.getMessage().contains("closedSettlement"));
    }

    @Test public void severalJournalsNeedAnExplicitBinding() {
        var failure = assertThrows(IllegalStateException.class, () -> select("jdbcQuantum", "jdbcQuantum"));
        assertTrue(failure.getMessage().contains("APP_QUANTUM_STORE_BINDING_REQUIRED"));
    }

    @Test public void remoteProfileWithoutClientGeneratesAnExplicitLocalFailure() {
        var phy = new Properties();
        phy.setProperty("quantumStores", "remote");
        phy.setProperty("quantumStore.remote.adapter", "quantumService");
        var code = new LocalWiringCompiler(phy, new Properties(), new Properties())
                .members(new AppWiringEmit.JdbcSources(), List.of(), "example");
        assertTrue(code, code.contains("QUANTUM_SERVICE_ADAPTER"));
        assertTrue(code, code.contains("Add qservice-client to the spp-maven-plugin dependencies and regenerate"));
        assertTrue(code, code.contains("throw new UnsupportedOperationException"));
        assertFalse(code.contains("JdbcQuantumJournalStore"));
    }

    @Test public void journalMissingItsJdbcUrlFailsDuringGeneration() {
        var phy = new Properties();
        phy.setProperty("quantumStores", "orders");
        phy.setProperty("quantumStore.orders.adapter", "jdbcQuantum");
        var compiler = new LocalWiringCompiler(phy, new Properties(), new Properties());
        var error = assertThrows(IllegalStateException.class,
                () -> compiler.members(new AppWiringEmit.JdbcSources(), List.of(), "example"));
        assertTrue(error.getMessage(), error.getMessage().contains("journal_orders requires datasourceUrl"));
    }

    public static final class Client implements QuantumStoreAdapterFactory {
        @Override public boolean supports(String adapter) { return "quantumService".equals(adapter); }
        @Override public Optional<QuantumAccessAdapter> install(Context context) {
            assertEquals("remote", context.store().name());
            assertEquals("5", context.definitions().get("Product.qty").maxValue());
            assertEquals(5000L, context.timeoutMillis());
            return Optional.of(new com.servpp.service.extension.MissingQuantumStoreAdapter("test"));
        }
    }

    @Test public void generatedRemoteFactoryReceivesCompiledDefinitions() throws Exception {
        var store = new PhysicalRuntimeCatalog.QuantumStore("remote", List.of("Product.qty"), "quantumService",
                Map.of("serviceProtocol", "LOGICAL_QSERVICE"),
                List.of(new PhysicalRuntimeCatalog.QuantumDefinition("Product.qty", "INT", "0", "5", 0)));
        var code = new StringBuilder();
        LocalWiringCompiler.remoteStore(store, new Client(), code);
        assertFalse(code.toString().contains(".find("));
        var root = java.nio.file.Files.createTempDirectory("remote-binding");
        var source = root.resolve("Remote.java");
        java.nio.file.Files.writeString(source, "public class Remote { public static void run("
                + "com.servpp.service.runtime.LocalPhysicalRuntime physical) { " + code + " } }");
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, source.toString()));
        var dataSource = new org.h2.jdbcx.JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:remote_" + java.util.UUID.randomUUID());
        var physical = com.servpp.service.runtime.LocalPhysicalRuntime.jdbc(dataSource);
        var process = com.servpp.service.ngr.QuantumStores.process();
        var previous = process.getQuantumAccessAdapter();
        try (var loader = new java.net.URLClassLoader(new java.net.URL[]{root.toUri().toURL()}, getClass().getClassLoader())) {
            loader.loadClass("Remote").getMethod("run", physical.getClass()).invoke(null, physical);
            assertTrue(physical.getQuantumAccessAdapter() instanceof com.servpp.service.extension.MissingQuantumStoreAdapter);
        } finally {
            process.setQuantumAccessAdapter(previous);
        }
    }
}
