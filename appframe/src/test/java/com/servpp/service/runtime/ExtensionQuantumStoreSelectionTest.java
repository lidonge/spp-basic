package com.servpp.service.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.service.extension.MissingQuantumStoreAdapter;
import com.servpp.service.extension.QuantumStoreAdapterFactory;
import com.servpp.service.transaction.DefaultTransactionManager;
import com.servpp.service.transaction.QuantumAccessAdapter;
import com.servpp.service.transaction.QuantumEntanglementBoundary;
import com.servpp.service.transaction.TransactionContext;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Several PHY quantum stores of one extension kind (one per domain) and no backend naming one: the store comes from
 * the extension factory, or fails loudly without it; it never falls back to the same-process journal silently.
 */
public class ExtensionQuantumStoreSelectionTest {
    private QuantumAccessAdapter previous;

    @Before public void remember() { previous = DefaultTransactionManager.getInstance().getQuantumAccessAdapter(); }

    @After public void restore() { DefaultTransactionManager.getInstance().setQuantumAccessAdapter(previous); }

    @Test
    public void severalStoresOfOneExtensionFactoryInstallThroughTheFactory() throws Exception {
        load("quantumStores=orders,stock\n"
                + "quantumStore.orders.adapter=testSettlement\n"
                + "quantumStore.orders.attributes=Order.qty\n"
                + "quantumStore.stock.adapter=testSettlement\n"
                + "quantumStore.stock.attributes=Stock.qty\n");
        QuantumAccessAdapter installed = DefaultTransactionManager.getInstance().getQuantumAccessAdapter();
        assertTrue(String.valueOf(installed), installed instanceof RecordingAdapter);
        assertEquals("orders", ((RecordingAdapter) installed).store);
    }

    @Test
    public void severalStoresOfAnExtensionKindWithoutItsModuleFailLoudly() throws Exception {
        load("quantumStores=orders,stock\n"
                + "quantumStore.orders.adapter=closedSettlement\n"
                + "quantumStore.orders.attributes=Order.qty\n"
                + "quantumStore.stock.adapter=closedSettlement\n"
                + "quantumStore.stock.attributes=Stock.qty\n");
        QuantumAccessAdapter installed = DefaultTransactionManager.getInstance().getQuantumAccessAdapter();
        assertTrue(String.valueOf(installed), installed instanceof MissingQuantumStoreAdapter);
        UnsupportedOperationException failure = assertThrows(UnsupportedOperationException.class,
                () -> installed.commit(new TransactionContext(java.util.Map.of()), new QuantumEntanglementBoundary("orders", java.util.List.of("orders"))));
        assertTrue(failure.getMessage(), failure.getMessage().contains("requires spp-distributed"));
        assertTrue(failure.getMessage(), failure.getMessage().contains("closedSettlement"));
    }

    @Test
    public void mixedStoreKindsKeepTheirPreviousSelection() throws Exception {
        QuantumAccessAdapter before = DefaultTransactionManager.getInstance().getQuantumAccessAdapter();
        load("quantumStores=orders,stock\n"
                + "quantumStore.orders.adapter=testSettlement\n"
                + "quantumStore.orders.attributes=Order.qty\n"
                + "quantumStore.stock.adapter=closedSettlement\n"
                + "quantumStore.stock.attributes=Stock.qty\n");
        assertNotNull(DefaultTransactionManager.getInstance().getQuantumAccessAdapter());
        assertSame(before, DefaultTransactionManager.getInstance().getQuantumAccessAdapter());
    }

    @Test
    public void extensionCoordinatedStoresStayPerDomainUnderTheirOwnNames() {
        java.util.Properties applications = new java.util.Properties();
        applications.setProperty("app.quantumSystem", "TEST_SYSTEM");
        applications.setProperty("app.quantumResource", "ledger");
        var domains = new java.util.LinkedHashMap<String, java.util.Properties>();
        domains.put("orders", properties("quantumStores=ledger\nquantumStore.ledger.adapter=testSettlement\n"
                + "quantumStore.ledger.attributes=Order.qty\nquantumStore.ledger.config.coordinator=hub\n"
                + "backends=records\nbackend.records.quantumStore=ledger\n"));
        domains.put("stock", properties("quantumStores=ledger\nquantumStore.ledger.adapter=testSettlement\n"
                + "quantumStore.ledger.attributes=Stock.qty\nquantumStore.ledger.config.coordinator=hub\n"));
        domains.put("web", properties("backends=pages\n"));
        assertTrue(GeneratedApplicationDeployment.extensionCoordinated(applications, "app.", domains));

        var renamed = GeneratedApplicationDeployment.perDomainStore(domains.get("orders"), "ledger", "orders");
        assertEquals("ledger_orders", renamed.getProperty("quantumStores"));
        assertEquals("testSettlement", renamed.getProperty("quantumStore.ledger_orders.adapter"));
        assertEquals("Order.qty", renamed.getProperty("quantumStore.ledger_orders.attributes"));
        assertEquals("hub", renamed.getProperty("quantumStore.ledger_orders.config.coordinator"));
        assertEquals("ledger_orders", renamed.getProperty("backend.records.quantumStore"));
        assertTrue(renamed.stringPropertyNames().stream().noneMatch(key -> key.startsWith("quantumStore.ledger.")));

        // A journal store in any quantum-owning domain, or another quantum system, keeps the unified LOCAL store.
        domains.put("stock", properties("quantumStores=ledger\nquantumStore.ledger.adapter=jdbcQuantum\n"));
        assertFalse(GeneratedApplicationDeployment.extensionCoordinated(applications, "app.", domains));
        domains.remove("stock");
        applications.setProperty("app.quantumSystem", "OTHER");
        assertFalse(GeneratedApplicationDeployment.extensionCoordinated(applications, "app.", domains));
    }

    @Test
    public void storesOfOneExtensionAdapterReadFactsThroughItsFactory() throws Exception {
        var runtime = load("quantumStores=orders,stock\n"
                + "quantumStore.orders.adapter=testSettlement\n"
                + "quantumStore.orders.attributes=Order.qty\n"
                + "quantumStore.stock.adapter=testSettlement\n"
                + "quantumStore.stock.attributes=Stock.qty\n");
        var method = LocalGeneratedServiceRuntime.class.getDeclaredMethod("quantumFactLedger");
        method.setAccessible(true);
        Object ledger = method.invoke(runtime);
        assertTrue(String.valueOf(ledger), ledger instanceof RecordingLedger);
        assertSame(DefaultTransactionManager.getInstance().getQuantumAccessAdapter(), ((RecordingLedger) ledger).installed);
    }

    private static java.util.Properties properties(String text) {
        java.util.Properties result = new java.util.Properties();
        try { result.load(new java.io.StringReader(text)); } catch (java.io.IOException e) { throw new AssertionError(e); }
        return result;
    }

    private static LocalGeneratedServiceRuntime load(String catalog) throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:extension-store-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        var runtime = LocalGeneratedServiceRuntime.jsonSnapshots(dataSource, new ObjectMapper(), type -> null);
        runtime.loadPhysicalRuntimeCatalog(new ByteArrayInputStream(catalog.getBytes(StandardCharsets.UTF_8)));
        return runtime;
    }

    /** Test-only factory registered in META-INF/services; supports only {@code testSettlement}. */
    public static final class TestSettlementFactory implements QuantumStoreAdapterFactory {
        @Override public boolean supports(String adapterName) { return "testSettlement".equals(adapterName); }

        @Override public String quantumSystem() { return "TEST_SYSTEM"; }

        @Override public String coordinatorIdentity(java.util.Map<String, String> configuration) {
            return configuration.get("coordinator");
        }

        @Override public Optional<QuantumAccessAdapter> install(Context context) {
            return Optional.of(new RecordingAdapter(context.store().name()));
        }

        @Override public Optional<com.servpp.service.transaction.QuantumFactLedger> factLedger(QuantumAccessAdapter installed) {
            return installed instanceof RecordingAdapter ? Optional.of(new RecordingLedger(installed)) : Optional.empty();
        }
    }

    static final class RecordingLedger implements com.servpp.service.transaction.QuantumFactLedger {
        final QuantumAccessAdapter installed;

        RecordingLedger(QuantumAccessAdapter installed) { this.installed = installed; }

        @Override public Optional<java.math.BigDecimal> findCurrentValue(String attributeId, String objectId) { return Optional.empty(); }

        @Override public void initializeZeroValueIfAbsent(String attributeId, String objectId) { }

        @Override public void initializeValueIfAbsent(String attributeId, String objectId, java.math.BigDecimal initialValue) { }

        @Override public void insertInitialValue(String attributeId, String objectId, java.math.BigDecimal initialValue) { }

        @Override public javax.sql.DataSource getDataSource() { return null; }
    }

    static final class RecordingAdapter implements QuantumAccessAdapter {
        final String store;

        RecordingAdapter(String store) { this.store = store; }

        @Override public void commit(TransactionContext context, QuantumEntanglementBoundary boundary) { }

        @Override public void reverse(TransactionContext context, QuantumEntanglementBoundary boundary) { }
    }
}
