package com.servpp.service.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;

import com.servpp.service.AtomicService;
import com.servpp.service.DelegatingService;
import com.servpp.service.QuantumService;
import com.servpp.service.Scenario;
import com.servpp.service.Service;
import com.servpp.service.idempotency.BusinessIdempotencyManager;
import com.servpp.service.idempotency.JdbcBusinessIdempotencyStore;
import com.servpp.service.jdbc.DriverManagerJdbcDataSource;
import com.servpp.service.jdbc.JdbcTransactionScope;
import com.servpp.service.repository.RepositoryHydratingServiceProxy.HydrationRule;
import com.servpp.service.runtime.AppDdlCatalog;
import com.servpp.service.runtime.AppSemanticMigrationPlan;
import com.servpp.service.runtime.GeneratedServiceKind;
import com.servpp.service.runtime.GeneratedServiceKindProvider;
import com.servpp.service.runtime.LocalJdbcPhysicalBackendAdapter;
import com.servpp.service.runtime.LocalGeneratedServiceRuntime;
import com.servpp.service.runtime.LocalPhysicalRuntime;
import com.servpp.service.runtime.ObjectSnapshotPlan;
import com.servpp.service.runtime.PhysicalBackendAdapter;
import com.servpp.service.runtime.PhysicalBackendAssignment;
import com.servpp.service.runtime.PhysicalBackendPlan;
import com.servpp.service.runtime.PhysicalQuantumPlan;
import com.servpp.service.runtime.PhysicalRuntimeCatalog;
import com.servpp.service.runtime.QuantumServiceMetadataProvider;
import com.servpp.service.runtime.RoleIdentityContext;
import com.servpp.service.runtime.RoleParticipantPlan;
import com.servpp.service.runtime.SagaTransactionCallProvider;
import com.servpp.service.runtime.ScopeMetadataProvider;
import com.servpp.service.server.DefaultServiceContainer;
import com.servpp.service.scenario.IExecutor;
import com.servpp.service.transaction.ArgumentAwareTransactionParticipant;
import com.servpp.service.transaction.BusinessTraceContext;
import com.servpp.service.transaction.DefaultTransactionManager;
import com.servpp.service.transaction.InMemorySagaLogStore;
import com.servpp.service.transaction.JdbcSagaLogStore;
import com.servpp.service.transaction.SagaLogManager;
import com.servpp.service.transaction.TransactionContext;
import com.servpp.service.transaction.TransactionMode;
import com.servpp.service.transaction.TransactionParticipant;
import com.servpp.service.transaction.TransactionalService;

public class JdbcObjectSnapshotStoreTest {
    @Test
    public void savesAndListsObjectSnapshots() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> "json:" + value);

        store.save("SalesOrder", "SO-1", "paid");
        store.save("CreditAccount", "C-1", "available");

        assertEquals(2, store.findAll().size());
        assertEquals("CreditAccount", store.findAll().get(0).objectType());
        assertEquals("C-1", store.findAll().get(0).objectId());
        assertEquals("json:available", store.findAll().get(0).payloadJson());
        assertEquals("SalesOrder", store.findAll().get(1).objectType());
    }

    @Test
    public void findsObjectSnapshotByTypeAndId() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> "json:" + value);

        store.save("SalesOrder", "SO-1", "paid");

        ObjectSnapshot snapshot = store.find("SalesOrder", "SO-1").orElseThrow();
        assertEquals("SalesOrder", snapshot.objectType());
        assertEquals("SO-1", snapshot.objectId());
        assertEquals("json:paid", snapshot.payloadJson());
        assertEquals(0, store.find("SalesOrder", "SO-2").stream().count());
    }

    @Test
    public void findsObjectSnapshotsByType() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> "json:" + value);

        store.save("AuditSnapshot", "REQ-2", "second");
        store.save("SalesOrder", "SO-1", "paid");
        store.save("AuditSnapshot", "REQ-1", "first");

        List<ObjectSnapshot> snapshots = store.findByType("AuditSnapshot");
        assertEquals(2, snapshots.size());
        assertEquals("REQ-1", snapshots.get(0).objectId());
        assertEquals("json:first", snapshots.get(0).payloadJson());
        assertEquals("REQ-2", snapshots.get(1).objectId());
        assertEquals(0, store.findByType("MissingSnapshot").size());
    }

    @Test
    public void transactionSnapshotHistoryKeepsMultipleEntriesForSameTrace() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> "json:" + value);

        store.save("TransactionSnapshot", "REQ-1", "reserveCredit");
        store.save("TransactionSnapshot", "REQ-1", "markOrderPaid");

        assertEquals("json:markOrderPaid", store.find("TransactionSnapshot", "REQ-1").orElseThrow().payloadJson());
        List<ObjectSnapshot> history = store.findByType("TransactionSnapshot");
        assertEquals(2, history.size());
        assertEquals("REQ-1", history.get(0).objectId());
        assertEquals("json:reserveCredit", history.get(0).payloadJson());
        assertEquals("REQ-1", history.get(1).objectId());
        assertEquals("json:markOrderPaid", history.get(1).payloadJson());
    }

    @Test
    public void localRuntimeFiltersTransactionSnapshotsByResourceAndPhase() {
        LocalGeneratedServiceRuntime runtime = LocalGeneratedServiceRuntime.jsonSnapshots(
                h2DataSource(), new ObjectMapper(), type -> null);

        runtime.saveObjectSnapshot("TransactionSnapshot", "REQ-1", Map.of(
                "traceId", "REQ-1",
                "resourceId", "salesOrder",
                "phase", "COMMIT"));
        runtime.saveObjectSnapshot("TransactionSnapshot", "REQ-2", Map.of(
                "traceId", "REQ-2",
                "resourceId", "creditAccounting",
                "phase", "AFTER"));
        runtime.saveObjectSnapshot("SalesOrder", "SO-1", Map.of("orderNo", "SO-1"));

        assertEquals(2, runtime.findTransactionSnapshots().size());
        assertEquals("REQ-1", runtime.findTransactionSnapshotsByResource("salesOrder").get(0).objectId());
        assertEquals("REQ-2", runtime.findTransactionSnapshotsByPhase("AFTER").get(0).objectId());
        assertEquals("REQ-1", runtime.findTransactionSnapshots("salesOrder", "COMMIT").get(0).objectId());
        assertEquals(0, runtime.findTransactionSnapshots("salesOrder", "AFTER").size());
    }

    @Test
    public void transactionSnapshotHistoryCanBeQueriedByStructuredIndexes() {
        ObjectMapper objectMapper = new ObjectMapper();
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> {
            try {
                return objectMapper.writeValueAsString(value);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        store.save("TransactionSnapshot", "REQ-1", Map.of(
                "traceId", "REQ-1",
                "transactionId", "TX-1",
                "resourceId", "salesOrder",
                "phase", "COMMIT"));
        store.save("TransactionSnapshot", "REQ-1", Map.of(
                "traceId", "REQ-1",
                "transactionId", "TX-2",
                "resourceId", "reserveCredit",
                "phase", "AFTER"));
        store.save("TransactionSnapshot", "REQ-2", Map.of(
                "traceId", "REQ-2",
                "transactionId", "TX-3",
                "resourceId", "salesOrder",
                "phase", "AFTER"));

        assertEquals(2, store.findTransactionHistory("REQ-1", null, null).size());
        assertEquals("REQ-2", store.findTransactionHistory(null, "salesOrder", "AFTER").get(0).objectId());
        assertEquals("REQ-1", store.findTransactionHistory("REQ-1", "salesOrder", "COMMIT").get(0).objectId());
        assertEquals(0, store.findTransactionHistory("REQ-2", "reserveCredit", null).size());
    }

    @Test
    public void transactionSnapshotHistoryCanBePrunedWithoutRemovingCurrentSnapshot() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> "json:" + value);

        store.save("TransactionSnapshot", "REQ-1", "reserveCredit");
        store.save("TransactionSnapshot", "REQ-1", "markOrderPaid");
        store.save("SalesOrder", "SO-1", "paid");

        assertEquals(2, store.findTransactionHistory().size());
        assertEquals(2, store.pruneTransactionHistoryBefore(Instant.now().plusSeconds(1)));

        assertEquals(0, store.findTransactionHistory().size());
        assertEquals("json:markOrderPaid", store.find("TransactionSnapshot", "REQ-1").orElseThrow().payloadJson());
        assertTrue(store.find("SalesOrder", "SO-1").isPresent());
    }

    @Test
    public void transactionSnapshotHistoryCanBeArchivedBeforePruning() {
        ObjectMapper objectMapper = new ObjectMapper();
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> {
            try {
                return objectMapper.writeValueAsString(value);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        store.save("TransactionSnapshot", "REQ-1", Map.of(
                "traceId", "REQ-1",
                "transactionId", "TX-1",
                "resourceId", "salesOrder",
                "phase", "COMMIT"));
        store.save("TransactionSnapshot", "REQ-1", Map.of(
                "traceId", "REQ-1",
                "transactionId", "TX-2",
                "resourceId", "reserveCredit",
                "phase", "AFTER"));
        store.save("TransactionSnapshot", "REQ-2", Map.of(
                "traceId", "REQ-2",
                "transactionId", "TX-3",
                "resourceId", "salesOrder",
                "phase", "AFTER"));

        assertEquals(3, store.archiveTransactionHistoryBefore(Instant.now().plusSeconds(1)));

        assertEquals(0, store.findTransactionHistory().size());
        assertEquals(3, store.findArchivedTransactionHistory().size());
        assertEquals(1, store.findArchivedTransactionHistory("REQ-1", "salesOrder", "COMMIT").size());
        assertEquals("REQ-2", store.findArchivedTransactionHistory(null, "salesOrder", "AFTER")
                .get(0).objectId());
        assertEquals("TransactionSnapshot", store.find("TransactionSnapshot", "REQ-1")
                .orElseThrow().objectType());
    }

    @Test
    public void transactionSnapshotHistoryCanBeArchivedByResourceBeforePruning() {
        ObjectMapper objectMapper = new ObjectMapper();
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> {
            try {
                return objectMapper.writeValueAsString(value);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        store.save("TransactionSnapshot", "REQ-1", Map.of(
                "traceId", "REQ-1",
                "transactionId", "TX-1",
                "resourceId", "salesOrder",
                "phase", "COMMIT"));
        store.save("TransactionSnapshot", "REQ-2", Map.of(
                "traceId", "REQ-2",
                "transactionId", "TX-2",
                "resourceId", "reserveCredit",
                "phase", "AFTER"));
        store.save("TransactionSnapshot", "REQ-3", Map.of(
                "traceId", "REQ-3",
                "transactionId", "TX-3",
                "resourceId", "salesOrder",
                "phase", "AFTER"));

        assertEquals(2, store.archiveTransactionHistoryBefore("salesOrder", Instant.now().plusSeconds(1)));

        assertEquals(1, store.findTransactionHistory().size());
        assertEquals("REQ-2", store.findTransactionHistory(null, "reserveCredit", null).get(0).objectId());
        assertEquals(2, store.findArchivedTransactionHistory(null, "salesOrder", null).size());
        assertEquals(0, store.findArchivedTransactionHistory(null, "reserveCredit", null).size());
        assertTrue(store.find("TransactionSnapshot", "REQ-1").isPresent());
    }

    @Test
    public void transactionSnapshotHistoryCanRetainLatestEntriesForTrace() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> "json:" + value);

        store.save("TransactionSnapshot", "REQ-1", "reserveCredit");
        store.save("TransactionSnapshot", "REQ-1", "markOrderPaid");
        store.save("TransactionSnapshot", "REQ-1", "emitEvent");
        store.save("TransactionSnapshot", "REQ-2", "otherTrace");

        assertEquals(1, store.retainLatestTransactionHistory("REQ-1", 2));

        List<ObjectSnapshot> req1History = store.findTransactionHistory("REQ-1", null, null);
        assertEquals(2, req1History.size());
        assertEquals("json:markOrderPaid", req1History.get(0).payloadJson());
        assertEquals("json:emitEvent", req1History.get(1).payloadJson());
        assertEquals(1, store.findTransactionHistory("REQ-2", null, null).size());
        assertEquals("json:emitEvent", store.find("TransactionSnapshot", "REQ-1").orElseThrow().payloadJson());
    }

    @Test
    public void localRuntimeCanApplyTransactionSnapshotRetention() {
        LocalGeneratedServiceRuntime runtime = LocalGeneratedServiceRuntime.jsonSnapshots(
                h2DataSource(), new ObjectMapper(), type -> null);

        runtime.saveObjectSnapshot("TransactionSnapshot", "REQ-1", Map.of("traceId", "REQ-1", "phase", "AFTER"));
        runtime.saveObjectSnapshot("TransactionSnapshot", "REQ-1", Map.of("traceId", "REQ-1", "phase", "COMMIT"));
        runtime.saveObjectSnapshot("TransactionSnapshot", "REQ-2", Map.of("traceId", "REQ-2", "phase", "AFTER"));

        assertEquals(1, runtime.retainLatestTransactionSnapshots("REQ-1", 1));
        assertEquals(1, runtime.findTransactionSnapshots(null, "COMMIT").size());
        assertEquals(0, runtime.pruneTransactionSnapshotsBefore(Instant.EPOCH));
        assertEquals(2, runtime.findTransactionSnapshots().size());
        assertTrue(runtime.findTransactionSnapshots().stream()
                .anyMatch(snapshot -> "REQ-1".equals(snapshot.objectId())));
    }

    @Test
    public void localRuntimeCanArchiveTransactionSnapshots() {
        LocalGeneratedServiceRuntime runtime = LocalGeneratedServiceRuntime.jsonSnapshots(
                h2DataSource(), new ObjectMapper(), type -> null);

        runtime.saveObjectSnapshot("TransactionSnapshot", "REQ-1", Map.of(
                "traceId", "REQ-1",
                "resourceId", "salesOrder",
                "phase", "COMMIT"));
        runtime.saveObjectSnapshot("TransactionSnapshot", "REQ-2", Map.of(
                "traceId", "REQ-2",
                "resourceId", "reserveCredit",
                "phase", "AFTER"));

        assertEquals(1, runtime.archiveTransactionSnapshotsBefore("salesOrder", Instant.now().plusSeconds(1)));

        assertEquals(1, runtime.findTransactionSnapshots().size());
        assertEquals(1, runtime.findArchivedTransactionSnapshots().size());
        assertEquals(1, runtime.findArchivedTransactionSnapshotsByTrace("REQ-1").size());
        assertEquals("REQ-1", runtime.findArchivedTransactionSnapshots("salesOrder", "COMMIT")
                .get(0).objectId());
        assertEquals(0, runtime.pruneArchivedTransactionSnapshotsBefore(Instant.EPOCH));
        assertEquals(1, runtime.pruneArchivedTransactionSnapshotsBefore("salesOrder", Instant.now().plusSeconds(1)));
        assertEquals(0, runtime.findArchivedTransactionSnapshots().size());
        assertEquals("REQ-2", runtime.findTransactionSnapshotsByPhase("AFTER")
                .get(0).objectId());
        assertTrue(runtime.findTransactionSnapshot("REQ-1").isPresent());
    }

    @Test
    public void compositeObjectIdEncodesMultipleStableKeyValues() {
        String objectId = CompositeObjectId.encode(List.of("Main Store", "SKU.100", "P/100"));

        assertTrue(objectId.startsWith("spp-composite:"));
        assertEquals(List.of("Main Store", "SKU.100", "P/100"),
                CompositeObjectId.decode(objectId, 3));
        assertTrue(CompositeObjectId.decode(objectId, 2).isEmpty());
        assertTrue(CompositeObjectId.decode("plain-id", 3).isEmpty());
    }

    @Test
    public void jsonRepositoryReadsAndHydratesSnapshots() {
        ObjectMapper objectMapper = new ObjectMapper();
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> {
            try {
                return objectMapper.writeValueAsString(value);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        JsonObjectSnapshotRepository repository = new JsonObjectSnapshotRepository(store, objectMapper);

        repository.save("SnapshotObject", "C-1", new SnapshotObject("C-1", "Alice"));

        SnapshotObject loaded = repository.require("SnapshotObject", "C-1", SnapshotObject.class);
        assertEquals("Alice", loaded.name());

        MutableSnapshotObject target = new MutableSnapshotObject();
        target.id = "C-1";
        repository.hydrate("SnapshotObject", "C-1", target);
        assertEquals("C-1", target.id);
        assertEquals("Alice", target.name);
    }

    @Test
    public void repositoryHydratingProxyReadsSnapshotBeforeInvokingQueryMethod() {
        ObjectMapper objectMapper = new ObjectMapper();
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> {
            try {
                return objectMapper.writeValueAsString(value);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        JsonObjectSnapshotRepository repository = new JsonObjectSnapshotRepository(store, objectMapper);
        repository.save("SnapshotObject", "C-1", new SnapshotObject("C-1", "Alice"));
        TestQueryService delegate = new TestQueryService();
        Service service = TestHydratingProxy.decorate(delegate, repository,
                List.of(new HydrationRule("querySnapshot", 0,
                        "SnapshotObject", "id", "snapshotObject")));
        assertSame(delegate, ((DelegatingService) service).getDelegateService());

        MutableSnapshotObject query = new MutableSnapshotObject();
        query.id = "C-1";
        TestQueryResponse response = ((TestQuery) service).querySnapshot(query);

        assertEquals("Alice", delegate.seenName);
        assertEquals("Alice", query.name);
        assertEquals("Alice", response.snapshotObject.name);
    }

    @Test
    public void repositoryHydratingProxyReadsNestedObjectIdPath() {
        ObjectMapper objectMapper = new ObjectMapper();
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> {
            try {
                return objectMapper.writeValueAsString(value);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        JsonObjectSnapshotRepository repository = new JsonObjectSnapshotRepository(store, objectMapper);
        repository.save("SnapshotObject", "C-NESTED", new SnapshotObject("C-NESTED", "Nested Alice"));
        TestQueryService delegate = new TestQueryService();
        Service service = TestHydratingProxy.decorate(delegate, repository,
                List.of(new HydrationRule("querySnapshot", 0,
                        "SnapshotObject", "customer.id", "snapshotObject")));

        NestedMutableSnapshotObject query = new NestedMutableSnapshotObject();
        query.customer = new SnapshotObject("C-NESTED", "lookup");
        TestQueryResponse response = ((TestQuery) service).querySnapshot(query);

        assertEquals("C-NESTED", query.id);
        assertEquals("Nested Alice", delegate.seenName);
        assertEquals("Nested Alice", response.snapshotObject.name);
        assertEquals("C-NESTED", query.customer.id());
    }

    @Test
    public void repositoryHydratingProxyReadsCompositeObjectIdForMultiKeyHydrate() {
        ObjectMapper objectMapper = new ObjectMapper();
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> {
            try {
                return objectMapper.writeValueAsString(value);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        JsonObjectSnapshotRepository repository = new JsonObjectSnapshotRepository(store, objectMapper);
        String objectId = CompositeObjectId.encode(List.of("MAIN", "SKU-100"));
        MutableSnapshotObject stored = new MutableSnapshotObject();
        stored.id = "MAIN";
        stored.name = "SKU-100";
        repository.save("SnapshotObject", objectId, stored);
        TestQueryService delegate = new TestQueryService();
        Service service = TestHydratingProxy.decorate(delegate, repository,
                List.of(new HydrationRule("querySnapshot", List.of(
                        new HydrationRule.KeyTarget(0, "SnapshotObject", "id"),
                        new HydrationRule.KeyTarget(0, "SnapshotObject", "name")),
                        "snapshotObject", null)));

        MutableSnapshotObject query = new MutableSnapshotObject();
        query.id = "MAIN";
        query.name = "SKU-100";
        TestQueryResponse response = ((TestQuery) service).querySnapshot(query);

        assertEquals("SKU-100", delegate.seenName);
        assertEquals("SKU-100", response.snapshotObject.name);
    }

    @Test
    public void repositoryHydratingProxyWritesCollectionResponseFromFilteredRepositoryQuery() {
        AppDdlProduct product = new AppDdlProduct();
        product.productId = "P-100";
        AppDdlGoods probe = new AppDdlGoods();
        probe.product = product;
        AppDdlGoods firstGoods = new AppDdlGoods();
        firstGoods.skuId = "SKU-100";
        AppDdlGoods secondGoods = new AppDdlGoods();
        secondGoods.skuId = "SKU-200";
        CollectionQueryObjectRepository repository =
                new CollectionQueryObjectRepository(List.of(firstGoods, secondGoods));
        GoodsCollectionQueryService delegate = new GoodsCollectionQueryService();
        Service service = TestHydratingProxy.decorate(delegate, repository,
                List.of(new HydrationRule("queryGoods", 0,
                        "AppDdlGoods", "product.productId", "goods")));

        GoodsCollectionResponse response = ((GoodsCollectionQuery) service).queryGoods(probe);

        assertSame(probe, delegate.seenProbe);
        assertEquals("AppDdlGoods", repository.seenObjectType);
        assertEquals("product.productId", repository.seenKeyPath);
        assertEquals("P-100", repository.seenKeyValue);
        assertEquals(2, response.goods.length);
        assertEquals("SKU-100", response.goods[0].skuId);
        assertEquals("SKU-200", response.goods[1].skuId);
    }

    @Test
    public void repositoryHydratingProxyCanQueryCollectionFromForeignArgumentKey() {
        AppDdlProduct product = new AppDdlProduct();
        product.productId = "P-100";
        AppDdlGoods firstGoods = new AppDdlGoods();
        firstGoods.skuId = "SKU-100";
        AppDdlGoods secondGoods = new AppDdlGoods();
        secondGoods.skuId = "SKU-200";
        CollectionQueryObjectRepository repository =
                new CollectionQueryObjectRepository(List.of(firstGoods, secondGoods));
        ProductGoodsCollectionQueryService delegate = new ProductGoodsCollectionQueryService();
        Service service = TestHydratingProxy.decorate(delegate, repository,
                List.of(new HydrationRule("queryGoods", "AppDdlGoods", List.of(
                        new HydrationRule.KeyTarget(0, "AppDdlProduct", "productId", "product.productId")),
                        "goods", null)));

        GoodsCollectionResponse response = ((ProductGoodsCollectionQuery) service).queryGoods(product);

        assertSame(product, delegate.seenProduct);
        assertEquals("AppDdlGoods", repository.seenObjectType);
        assertEquals("product.productId", repository.seenKeyPath);
        assertEquals("P-100", repository.seenKeyValue);
        assertEquals(2, response.goods.length);
        assertEquals("SKU-100", response.goods[0].skuId);
        assertEquals("SKU-200", response.goods[1].skuId);
    }

    @Test
    public void repositoryHydratingProxyFiltersCollectionResponseWithCompositeKeys() {
        AppDdlStore main = new AppDdlStore();
        main.name = "MAIN";
        AppDdlGoods firstGoods = new AppDdlGoods();
        firstGoods.skuId = "SKU-100";
        AppDdlGoods secondGoods = new AppDdlGoods();
        secondGoods.skuId = "SKU-200";
        AppDdlInventory matching = new AppDdlInventory();
        matching.store = main;
        matching.goods = firstGoods;
        matching.safeQty = 3;
        AppDdlInventory otherSku = new AppDdlInventory();
        otherSku.store = main;
        otherSku.goods = secondGoods;
        otherSku.safeQty = 7;
        AppDdlInventory probe = new AppDdlInventory();
        probe.store = main;
        probe.goods = firstGoods;

        InventoryCollectionQueryObjectRepository repository =
                new InventoryCollectionQueryObjectRepository(List.of(matching, otherSku));
        InventoryCollectionQueryService delegate = new InventoryCollectionQueryService();
        Service service = TestHydratingProxy.decorate(delegate, repository,
                List.of(new HydrationRule("queryInventory", List.of(
                        new HydrationRule.KeyTarget(0, "AppDdlInventory", "store.name"),
                        new HydrationRule.KeyTarget(0, "AppDdlInventory", "goods.skuId")),
                        "inventory", null)));

        InventoryCollectionResponse response = ((InventoryCollectionQuery) service).queryInventory(probe);

        assertSame(probe, delegate.seenProbe);
        assertEquals("AppDdlInventory", repository.seenObjectType);
        assertEquals(List.of("store.name", "goods.skuId"), repository.seenKeyPaths);
        assertEquals(List.of("MAIN", "SKU-100"), repository.seenKeyValues);
        assertEquals(1, response.inventory.size());
        assertEquals("SKU-100", response.inventory.get(0).goods.skuId);
        assertEquals(Integer.valueOf(3), response.inventory.get(0).safeQty);
    }

    @Test
    public void repositoryHydratingProxyResolvesRoleIdentityFromRuntimePerformers() {
        AppDdlStore main = new AppDdlStore();
        main.name = "MAIN";
        AppDdlGoods firstGoods = new AppDdlGoods();
        firstGoods.skuId = "SKU-100";
        AppDdlGoods secondGoods = new AppDdlGoods();
        secondGoods.skuId = "SKU-200";
        AppDdlInventory matching = new AppDdlInventory();
        matching.store = main;
        matching.goods = firstGoods;
        matching.safeQty = 3;
        AppDdlInventory otherSku = new AppDdlInventory();
        otherSku.store = main;
        otherSku.goods = secondGoods;
        otherSku.safeQty = 7;

        InventoryCollectionQueryObjectRepository repository =
                new InventoryCollectionQueryObjectRepository(List.of(matching, otherSku));
        StoreGoodsInventoryCollectionQueryService delegate = new StoreGoodsInventoryCollectionQueryService();
        Service service = TestHydratingProxy.decorate(delegate, () -> repository,
                List.of(new HydrationRule("queryInventory", "AppDdlInventory", List.of(
                        new HydrationRule.KeyTarget(0, "AppDdlStore", "store.name"),
                        new HydrationRule.KeyTarget(1, "AppDdlGoods", "goods.skuId")),
                        "inventory", null, true, "APP_DDL_ROLE_TAKE")),
                (roleType, arguments) -> "AppDdlInventory".equals(roleType)
                        ? Optional.of(new RepositoryHydratingServiceProxy.RoleIdentity(
                                roleType,
                                List.of("store.name", "goods.skuId"),
                                List.of(((AppDdlStore) arguments[0]).name, ((AppDdlGoods) arguments[1]).skuId),
                                List.of("store_name", "goods_skuid"),
                                "PERFORMER",
                                true))
                        : Optional.empty());

        InventoryCollectionResponse response =
                ((StoreGoodsInventoryCollectionQuery) service).queryInventory(main, firstGoods);

        assertSame(main, delegate.seenStore);
        assertSame(firstGoods, delegate.seenGoods);
        assertEquals("AppDdlInventory", repository.seenObjectType);
        assertEquals(List.of("store.name", "goods.skuId"), repository.seenKeyPaths);
        assertEquals(List.of("MAIN", "SKU-100"), repository.seenKeyValues);
        assertEquals(1, response.inventory.size());
        assertEquals("SKU-100", response.inventory.get(0).goods.skuId);
        assertEquals(Integer.valueOf(3), response.inventory.get(0).safeQty);
    }

    @Test
    public void repositoryHydratingProxyIgnoresRoleIdentityForAppDdlPrimaryKeyQueries() {
        InMemoryObjectRepository repository = new InMemoryObjectRepository();
        repository.save("SnapshotObject", "C-1", new SnapshotObject("C-1", "Alice"));
        repository.save("SnapshotObject", "WRONG", new SnapshotObject("WRONG", "Wrong"));
        TestQueryService delegate = new TestQueryService();
        Service service = TestHydratingProxy.decorate(delegate, () -> repository,
                List.of(new HydrationRule("querySnapshot", 0, "SnapshotObject", "id",
                        "snapshotObject", null, true, "APP_DDL_PRIMARY_KEY")),
                (roleType, arguments) -> "SnapshotObject".equals(roleType)
                        ? Optional.of(new RepositoryHydratingServiceProxy.RoleIdentity(
                                roleType,
                                List.of("performer.id"),
                                List.of("WRONG"),
                                List.of("performer_id"),
                                "ROLE_CONTEXT",
                                true))
                        : Optional.empty());

        MutableSnapshotObject query = new MutableSnapshotObject();
        query.id = "C-1";
        TestQueryResponse response = ((TestQuery) service).querySnapshot(query);

        assertEquals("Alice", query.name);
        assertEquals("Alice", response.snapshotObject.name);
    }

    @Test
    public void repositoryHydratingProxyUsesRoleIdentityForAppDdlRoleTakePrimaryKeyQueries() {
        InMemoryObjectRepository repository = new InMemoryObjectRepository();
        AppDdlInventory stored = new AppDdlInventory();
        stored.availableQty = 20;
        stored.safeQty = 3;
        repository.save("AppDdlInventory", CompositeObjectId.encode(List.of("MAIN", "SKU-100")), stored);
        InventoryCollectionQueryService delegate = new InventoryCollectionQueryService();
        Service service = TestHydratingProxy.decorate(delegate, () -> repository,
                List.of(new HydrationRule("queryInventory", "AppDdlInventory", List.of(
                        new HydrationRule.KeyTarget(0, "AppDdlInventory", "store.name"),
                        new HydrationRule.KeyTarget(0, "AppDdlInventory", "goods.skuId")),
                        null, null, true, "APP_DDL_ROLE_TAKE_PRIMARY_KEY")),
                (roleType, arguments) -> "AppDdlInventory".equals(roleType)
                        ? Optional.of(new RepositoryHydratingServiceProxy.RoleIdentity(
                                roleType,
                                List.of("store.name", "goods.skuId"),
                                List.of("MAIN", "SKU-100"),
                                List.of("store_name", "goods_skuid"),
                                "ROLE_CONTEXT",
                                true))
                        : Optional.empty());

        AppDdlInventory query = new AppDdlInventory();
        ((InventoryCollectionQuery) service).queryInventory(query);

        assertSame(query, delegate.seenProbe);
        assertEquals(Integer.valueOf(20), query.availableQty);
        assertEquals(Integer.valueOf(3), query.safeQty);
    }

    @Test
    public void repositoryHydratingProxyRejectsNullResponseWhenWritingTarget() {
        ObjectMapper objectMapper = new ObjectMapper();
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> {
            try {
                return objectMapper.writeValueAsString(value);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        JsonObjectSnapshotRepository repository = new JsonObjectSnapshotRepository(store, objectMapper);
        repository.save("SnapshotObject", "C-1", new SnapshotObject("C-1", "Alice"));
        TestQueryService delegate = new NullResponseQueryService();
        Service service = TestHydratingProxy.decorate(delegate, repository,
                List.of(new HydrationRule("querySnapshot", 0,
                        "SnapshotObject", "id", "snapshotObject")));

        MutableSnapshotObject query = new MutableSnapshotObject();
        query.id = "C-1";
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> ((TestQuery) service).querySnapshot(query));
        assertTrue(error.getMessage().contains(
                "Repository query querySnapshot returned null response for target snapshotObject"));
        assertEquals("Alice", query.name);
    }

    @Test
    public void repositoryHydratingProxyWrapsMissingSnapshotLookup() {
        ObjectMapper objectMapper = new ObjectMapper();
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> {
            try {
                return objectMapper.writeValueAsString(value);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        JsonObjectSnapshotRepository repository = new JsonObjectSnapshotRepository(store, objectMapper);
        Service service = TestHydratingProxy.decorate(new TestQueryService(),
                repository, List.of(new HydrationRule("querySnapshot", 0,
                        "SnapshotObject", "id", "snapshotObject")));

        MutableSnapshotObject query = new MutableSnapshotObject();
        query.id = "C-404";
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> ((TestQuery) service).querySnapshot(query));
        assertTrue(error.getMessage().contains(
                "Repository query querySnapshot cannot hydrate SnapshotObject:C-404"));
        assertTrue(error.getCause().getMessage().contains("SnapshotObject not found: C-404"));
    }

    @Test
    public void repositoryHydratingProxyWrapsIncompatibleResponseWriter() {
        ObjectMapper objectMapper = new ObjectMapper();
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> {
            try {
                return objectMapper.writeValueAsString(value);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        JsonObjectSnapshotRepository repository = new JsonObjectSnapshotRepository(store, objectMapper);
        repository.save("SnapshotObject", "C-1", new SnapshotObject("C-1", "Alice"));
        Service service = TestHydratingProxy.decorate(new IncompatibleResponseQueryService(),
                repository, List.of(new HydrationRule("querySnapshot", 0,
                        "SnapshotObject", "id", "snapshotObject")));

        MutableSnapshotObject query = new MutableSnapshotObject();
        query.id = "C-1";
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> ((IncompatibleResponseQuery) service).querySnapshot(query));
        assertTrue(error.getMessage().contains(
                "Cannot write repository query response with snapshotObject"));
        assertTrue(error.getCause() instanceof IllegalArgumentException);
        assertEquals("Alice", query.name);
    }

    @Test
    public void generatedRuntimeDecoratesRepositoryHydrationAndObjectSnapshots() {
        ObjectMapper objectMapper = new ObjectMapper();
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> {
            try {
                return objectMapper.writeValueAsString(value);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        JsonObjectSnapshotRepository repository = new JsonObjectSnapshotRepository(store, objectMapper);
        repository.save("SnapshotObject", "C-1", new SnapshotObject("C-1", "Alice"));
        GeneratedServiceRuntime runtime = new GeneratedServiceRuntime(store, repository, type -> null);

        Service service = runtime.decorate(new ReadingSnapshotQueryService());
        MutableSnapshotObject query = new MutableSnapshotObject();
        query.id = "C-1";

        TestQueryResponse response = ((TestQuery) service).querySnapshot(query);
        assertEquals("Alice", query.name);
        assertEquals("Alice", response.snapshotObject.name);

        ArgumentAwareTransactionParticipant participant =
                (ArgumentAwareTransactionParticipant) ((TransactionalService) service).getTransactionParticipant();
        participant.setArguments(new Object[] { query });
        participant.afterExecute(null);

        ObjectSnapshot snapshot = store.find("SnapshotObject", "C-1").orElseThrow();
        assertEquals("{\"id\":\"C-1\",\"name\":\"Alice\"}", snapshot.payloadJson());
    }

    @Test
    public void generatedRuntimeCanHydrateQueriesThroughGenericObjectRepository() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), Object::toString);
        InMemoryObjectRepository repository = new InMemoryObjectRepository();
        repository.save("SnapshotObject", "C-1", stored("C-1", "Alice"));
        GeneratedServiceRuntime runtime = new GeneratedServiceRuntime(store, repository, type -> null);

        Service service = runtime.decorate(new ReadingSnapshotQueryService());
        MutableSnapshotObject query = new MutableSnapshotObject();
        query.id = "C-1";

        TestQueryResponse response = ((TestQuery) service).querySnapshot(query);

        assertSame(repository, runtime.getRepository());
        assertEquals("Alice", query.name);
        assertEquals("Alice", response.snapshotObject.name);
    }

    @Test
    public void decoratedRepositoryHydrationUsesLatestInstalledRepository() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), Object::toString);
        InMemoryObjectRepository repository = new InMemoryObjectRepository();
        GeneratedServiceRuntime runtime = new GeneratedServiceRuntime(store, repository, type -> null);
        Service service = runtime.decorate(new ReadingSnapshotQueryService());

        JdbcObjectSnapshotStore installedStore = new JdbcObjectSnapshotStore(h2DataSource(),
                value -> writeJson(value), "spp_object_snapshot_runtime");
        runtime.installJsonSnapshotRepository(installedStore, new ObjectMapper());
        runtime.getRepository().save("SnapshotObject", "C-1", new SnapshotObject("C-1", "Alice"));
        MutableSnapshotObject query = new MutableSnapshotObject();
        query.id = "C-1";

        TestQueryResponse response = ((TestQuery) service).querySnapshot(query);

        assertEquals("Alice", query.name);
        assertEquals("Alice", response.snapshotObject.name);
        assertTrue(repository.find("SnapshotObject", "C-1").isEmpty());
    }

    @Test
    public void generatedRuntimePersistsSnapshotsThroughGenericObjectRepository() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), Object::toString);
        InMemoryObjectRepository repository = new InMemoryObjectRepository();
        GeneratedServiceRuntime runtime = new GeneratedServiceRuntime(store, repository, type -> null);

        Service service = runtime.decorate(new SnapshotQueryService());
        MutableSnapshotObject query = new MutableSnapshotObject();
        query.id = "C-2";
        query.name = "Bob";
        ArgumentAwareTransactionParticipant participant =
                (ArgumentAwareTransactionParticipant) ((TransactionalService) service).getTransactionParticipant();

        participant.setArguments(new Object[] { query });
        participant.afterExecute(null);

        assertSame(repository, runtime.getRepository());
        assertTrue(store.findAll().isEmpty());
        assertSame(query, repository.find("SnapshotObject", "C-2").orElseThrow());
        assertSame(query, runtime.getRepository().require("SnapshotObject", "C-2", MutableSnapshotObject.class));
    }

    @Test
    public void decoratedObjectSnapshotsUseLatestInstalledRepository() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), Object::toString);
        InMemoryObjectRepository repository = new InMemoryObjectRepository();
        GeneratedServiceRuntime runtime = new GeneratedServiceRuntime(store, repository, type -> null);
        Service service = runtime.decorate(new SnapshotQueryService());
        JdbcObjectSnapshotStore installedStore = new JdbcObjectSnapshotStore(h2DataSource(),
                value -> writeJson(value), "spp_object_snapshot_runtime");
        runtime.installJsonSnapshotRepository(installedStore, new ObjectMapper());
        MutableSnapshotObject query = new MutableSnapshotObject();
        query.id = "C-2";
        query.name = "Bob";
        ArgumentAwareTransactionParticipant participant =
                (ArgumentAwareTransactionParticipant) ((TransactionalService) service).getTransactionParticipant();

        participant.setArguments(new Object[] { query });
        participant.afterExecute(null);

        assertTrue(repository.find("SnapshotObject", "C-2").isEmpty());
        assertEquals("Bob", runtime.getRepository()
                .require("SnapshotObject", "C-2", MutableSnapshotObject.class).name);
    }

    @Test
    public void decoratedObjectSnapshotsPersistRestoredArgumentsAfterRollback() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> writeJson(value));
        JsonObjectSnapshotRepository repository = new JsonObjectSnapshotRepository(store, new ObjectMapper());
        GeneratedServiceRuntime runtime = new GeneratedServiceRuntime(store, repository, type -> null);
        Service mutating = runtime.decorate(new MutatingSnapshotService());
        MutableSnapshotObject object = new MutableSnapshotObject();
        object.id = "C-ROLLBACK";
        object.name = "original";

        assertThrows(IllegalStateException.class, () -> DefaultTransactionManager.getInstance().execute(List.of(
                executor((AtomicService) mutating, object),
                executor(new FailingSnapshotService(), object)
        )));

        assertEquals("original", object.name);
        ObjectSnapshot snapshot = store.find("SnapshotObject", "C-ROLLBACK").orElseThrow();
        assertTrue(snapshot.payloadJson(), snapshot.payloadJson().contains("\"name\":\"original\""));
    }


    @Test
    public void generatedAppSemanticMigrationBooleanPropertiesFailFastOnInvalidValues() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> runtime.loadAppSemanticMigrationWarnings(new ByteArrayInputStream(
                        ("plan.count=1\n"
                                + "plan.0.migrationType=REMOTE_REFERENCE_ADAPTER\n"
                                + "plan.0.serviceName=queryCustomer\n"
                                + "plan.0.referenceImplementation=maybe\n")
                                .getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Generated APP semantic migration catalog plan.0.referenceImplementation"
                        + " must be true or false, but was maybe"));
    }

    @Test
    public void generatedAppSemanticMigrationActionMustMatchRuntimeActionWhenPresent() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);
        runtime.loadAppSemanticMigrationWarnings(new ByteArrayInputStream(
                ("plan.count=1\n"
                        + "plan.0.migrationType=LEGACY_ASYNC_MODIFIER\n"
                        + "plan.0.targetKind=SCOPE_SERVICE\n"
                        + "plan.0.targetName=releaseInventory\n"
                        + "plan.0.serviceName=releaseInventory\n"
                        + "plan.0.paths=asycn\n"
                        + "plan.0.migrationAction=replaceLegacyAsycnWithAsync\n"
                        + "plan.0.recommendation=Replace legacy asycn modifier with async.\n")
                        .getBytes(StandardCharsets.UTF_8)));

        assertEquals("replaceLegacyAsycnWithAsync",
                runtime.getGeneratedAppSemanticMigrationPlans().get(0).migrationAction());
    }

    @Test
    public void generatedAppSemanticMigrationActionMismatchFailsFast() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> runtime.loadAppSemanticMigrationWarnings(new ByteArrayInputStream(
                        ("plan.count=1\n"
                                + "plan.0.migrationType=LEGACY_ASYNC_MODIFIER\n"
                                + "plan.0.targetKind=SCOPE_SERVICE\n"
                                + "plan.0.targetName=releaseInventory\n"
                                + "plan.0.serviceName=releaseInventory\n"
                                + "plan.0.paths=asycn\n"
                                + "plan.0.migrationAction=wrongAction\n"
                                + "plan.0.recommendation=Replace legacy asycn modifier with async.\n")
                                .getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Generated APP semantic migration catalog plan.0.migrationAction"
                        + " must match runtime action replaceLegacyAsycnWithAsync, but was wrongAction"));
    }

    @Test
    public void generatedAppSemanticMigrationCountsFailFastOnNegativeValues() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> runtime.loadAppSemanticMigrationWarnings(new ByteArrayInputStream(
                        "warning.count=-1\n".getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Generated APP semantic migration catalog warning.count must be non-negative, but was -1"));
    }

    @Test
    public void generatedRepositoryReplacementSummaryCountsMustBeConsistent() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> runtime.loadAppSemanticMigrationWarnings(new ByteArrayInputStream(
                        ("summary.repositoryQueryPlanCount=2\n"
                                + "summary.repositoryReplacementReadyCount=2\n"
                                + "summary.missingRepositoryReplacementReadyCount=1\n")
                                .getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Generated APP semantic migration catalog repository replacement summary counts"
                        + " must satisfy ready + missing = total, but ready=2, missing=1, total=2"));
    }

    @Test
    public void generatedRoleParticipantBooleanPropertiesFailFastOnInvalidValues() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> runtime.loadRoleParticipantPlans(new ByteArrayInputStream(
                        ("roleParticipant.count=1\n"
                                + "roleParticipant.0.roleType=Inventory\n"
                                + "roleParticipant.0.performerTypes=Store,Goods\n"
                                + "roleParticipant.0.complete=maybe\n")
                                .getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Generated APP semantic migration catalog roleParticipant.0.complete"
                        + " must be true or false, but was maybe"));
    }

    @Test
    public void generatedRoleParticipantCountsFailFastOnNegativeValues() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> runtime.loadRoleParticipantPlans(new ByteArrayInputStream(
                        "roleParticipant.count=-1\n".getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Generated APP semantic migration catalog roleParticipant.count"
                        + " must be non-negative, but was -1"));
    }

    @Test
    public void generatedRoleParticipantPerformerCountMustMatchTypes() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> runtime.loadRoleParticipantPlans(new ByteArrayInputStream(
                        ("roleParticipant.count=1\n"
                                + "roleParticipant.0.roleType=Inventory\n"
                                + "roleParticipant.0.performerTypes=Store,Goods\n"
                                + "roleParticipant.0.performerCount=1\n")
                                .getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Generated APP semantic migration catalog roleParticipant.0.performerCount"
                        + " must match performerTypes size 2, but was 1"));
    }

    @Test
    public void generatedRoleParticipantJointFlagMustMatchPerformerCount() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> runtime.loadRoleParticipantPlans(new ByteArrayInputStream(
                        ("roleParticipant.count=1\n"
                                + "roleParticipant.0.roleType=Inventory\n"
                                + "roleParticipant.0.performerTypes=Store,Goods\n"
                                + "roleParticipant.0.performerCount=2\n"
                                + "roleParticipant.0.jointPerformer=false\n")
                                .getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Generated APP semantic migration catalog roleParticipant.0.jointPerformer"
                        + " must be true when performerCount is 2, but was false"));
    }


    @Test
    public void transactionSnapshotEvidenceUsesTransactionResourceId() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);
        Service service = runtime.getGeneratedServiceRuntime().decorate(new TransactionSnapshotOnlyService());

        BusinessTraceContext.execute("REQ-TX-RESOURCE", () -> {
            new DefaultTransactionManager().execute(List.of(new IExecutor() {
                @Override
                public Service getService() {
                    return service;
                }

                @Override
                public void execute() {
                    MutableSnapshotObject value = new MutableSnapshotObject();
                    value.id = "SNAP-1";
                    value.name = "resource";
                    service.execute(value);
                }
            }));
            return null;
        });

        List<ObjectSnapshot> resourceHistory =
                runtime.findTransactionSnapshots("snapshotRelease", ObjectSnapshotRule.Timing.COMMIT.name());
        assertEquals(1, resourceHistory.size());
        assertEquals("REQ-TX-RESOURCE", resourceHistory.get(0).objectId());
        assertTrue(resourceHistory.get(0).payloadJson().contains("\"resourceId\":\"snapshotRelease\""));
        assertEquals(0, runtime.findTransactionSnapshots("transactionSnapshot",
                ObjectSnapshotRule.Timing.COMMIT.name()).size());
    }


    @Test
    public void repositoryAdapterValidationRejectsDuplicateRepositoryNames() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> runtime.loadPhysicalRuntimeCatalog(new ByteArrayInputStream(
                        ("repositories=objectStore,objectStore\n"
                                + "repository.objectStore.adapter=objectSnapshot\n")
                                .getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Generated physical runtime catalog repository declares duplicate value objectStore"));
    }

    @Test
    public void generatedRuntimeFactoryCreatesJsonSnapshotRuntime() {
        GeneratedServiceRuntime runtime =
                GeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);
        runtime.getObjectRepository().save("SnapshotObject", "C-1", new SnapshotObject("C-1", "Alice"));

        Service service = runtime.decorate(new ReadingSnapshotQueryService());
        MutableSnapshotObject query = new MutableSnapshotObject();
        query.id = "C-1";
        TestQueryResponse response = ((TestQuery) service).querySnapshot(query);

        assertEquals("Alice", response.snapshotObject.name);
        assertEquals("{\"id\":\"C-1\",\"name\":\"Alice\"}",
                runtime.getSnapshotStore().find("SnapshotObject", "C-1").orElseThrow().payloadJson());
    }


    @Test
    public void basicRuntimeExposesTraceDiagnosticsWithoutAnInstalledRequestImplementation() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);
        HeaderRequest request = new HeaderRequest(new TestHeader("REQ-LOCAL-IDEMPOTENCY", ""));

        assertEquals("snapshotScenario:globalSerialNumber:REQ-LOCAL-IDEMPOTENCY",
                runtime.idempotencyKey("snapshotScenario", request).orElseThrow());
        assertEquals(false, runtime.hasIdempotentResponse("snapshotScenario", request));

        assertThrows(IllegalStateException.class, () -> runtime.getIdempotencyStore().execute(
                "snapshotScenario:globalSerialNumber:REQ-LOCAL-IDEMPOTENCY", () -> new TestQueryResponse()));
        assertEquals(false, runtime.hasIdempotentResponse("snapshotScenario", request));
    }

    @Test
    public void localGeneratedRuntimeRegistersGeneratedServices() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);
        runtime.getObjectRepository().save("SnapshotObject", "C-1", new SnapshotObject("C-1", "Alice"));
        String properties = "querySnapshot=" + ReadingSnapshotQueryService.class.getName() + "\n";

        List<Service> services = runtime.registerGeneratedServices(DefaultServiceContainer.getInstance(),
                new ByteArrayInputStream(properties.getBytes(StandardCharsets.UTF_8)));

        assertEquals(1, services.size());
        assertSame(runtime.getIdempotencyStore(), BusinessIdempotencyManager.getStore());
        Service service = DefaultServiceContainer.getInstance().getService("querySnapshot");
        assertTrue(service instanceof DelegatingService);
        assertTrue(originalService(service) instanceof SnapshotQueryService);
        MutableSnapshotObject query = new MutableSnapshotObject();
        query.id = "C-1";
        TestQueryResponse response = ((TestQuery) service).querySnapshot(query);
        assertEquals("Alice", response.snapshotObject.name);
    }


    @Test
    public void physicalBackendOutputModelsNormalizeBoundaryValues() {
        List<String> supportedTransactions = new ArrayList<>();
        supportedTransactions.add(" at ");
        supportedTransactions.add(null);
        supportedTransactions.add(" quantum ");
        PhysicalBackendPlan plan = new PhysicalBackendPlan(" seata ", " seata ", true,
                " seata-at-tcc-saga-quantum ", supportedTransactions,
                " credit-commerce ", " credit-commerce-tx-group ", " bridge ",
                " com.servpp.SeataBridge ", " 5000 ", true,
                " jdbc:h2:mem:physical-plan ", " org.h2.Driver ", " globalQuantum ",
                " jdbc:h2:mem:quantum ", true, true, " QUANTUM_DATASOURCE_COORDINATED ",
                " NO_MISSING_REASON ", " NO_ACTION_REQUIRED ",
                " seata:seata:datasource=jdbc:h2:mem:physical-plan:quantumStore=globalQuantum ",
                " quantumJournal ", " spp_quantum_journal ",
                " spp_quantum_value ", " transactionCoordinator ", " idempotencyStore ",
                " spp_idempotency ", " sagaLogStore ", " spp_saga_log ", " tccBranchStore ",
                " spp_tcc_branch ", " tccReservationStore ", " spp_tcc_reservation ", " 1500 ");

        assertEquals("seata", plan.backendName());
        assertEquals("seata", plan.adapterName());
        assertEquals("seata-at-tcc-saga-quantum", plan.adapterImplementationType());
        assertEquals(List.of("at", "", "quantum"), plan.supportedTransactions());
        assertEquals("credit-commerce", plan.applicationId());
        assertEquals("credit-commerce-tx-group", plan.transactionServiceGroup());
        assertEquals("globalQuantum", plan.quantumStoreName());
        assertTrue(plan.quantumDatasourceSeparate());
        assertTrue(plan.quantumDatasourceCoordinated());
        assertEquals("QUANTUM_DATASOURCE_COORDINATED", plan.quantumDatasourceCoordinationReadiness());
        assertEquals("NO_MISSING_REASON", plan.quantumDatasourceCoordinationMissingReason());
        assertEquals("NO_ACTION_REQUIRED", plan.quantumDatasourceCoordinationAction());
        assertEquals("spp_tcc_reservation", plan.tccReservationTableName());
        assertEquals("1500", plan.tccReservationTtlMillis());
        assertEquals("PHYSICAL_BACKEND_READY", plan.readiness());
        assertEquals(List.of("NO_MISSING_REASON"), plan.missingReasons());
        assertEquals(List.of("NO_ACTION_REQUIRED"), plan.actions());
        assertEquals("seata:seata:seata-at-tcc-saga-quantum:at+UNASSIGNED+quantum:PHYSICAL_BACKEND_READY",
                plan.backendContract());
        assertEquals("seata->seata-at-tcc-saga-quantum"
                        + "+datasource=jdbc:h2:mem:physical-plan"
                        + "+quantumStore=globalQuantum"
                        + "+quantumDatasource=jdbc:h2:mem:quantum"
                        + ":PHYSICAL_BACKEND_READY",
                plan.runtimeContract());

        PhysicalBackendAssignment assignment = new PhysicalBackendAssignment(" reserveSnapshot ", " quantum ",
                " snapshotLedger ", " seata ", " seata ", true, " EXACT ", " quantum:snapshotLedger ",
                true, true, true, " seata-at-tcc-saga-quantum ",
                Map.of("applicationId", " credit-commerce "));

        assertEquals("reserveSnapshot", assignment.serviceName());
        assertEquals("quantum", assignment.transactionKind());
        assertEquals("snapshotLedger", assignment.targetName());
        assertEquals("seata", assignment.backendName());
        assertEquals("seata", assignment.adapterName());
        assertEquals("EXACT", assignment.bindingScope());
        assertEquals("quantum:snapshotLedger", assignment.bindingKey());
        assertEquals("seata-at-tcc-saga-quantum", assignment.adapterImplementationType());
        assertEquals(" credit-commerce ", assignment.adapterConfiguration().get("applicationId"));
    }


    @Test
    public void physicalRuntimeCatalogResolvesDeploymentConfigPlaceholders() {
        String previousEndpoint = System.getProperty("spp.test.customer.endpoint");
        String previousJdbcUrl = System.getProperty("spp.test.local.jdbc.url");
        try {
            System.setProperty("spp.test.customer.endpoint", "https://customer.override.test/query");
            System.setProperty("spp.test.local.jdbc.url", "jdbc:h2:mem:spp-placeholder-local");
            PhysicalRuntimeCatalog catalog = PhysicalRuntimeCatalog.fromProperties(new ByteArrayInputStream(
                    ("backends=localJdbc\n"
                            + "backend.localJdbc.bindings=\n"
                            + "backend.localJdbc.config.datasourceUrl=${spp.test.local.jdbc.url}\n"
                            + "backend.localJdbc.config.driverClassName=${spp.test.missing.driver:org.h2.Driver}\n"
                            + "remoteServices=queryCustomer\n"
                            + "remote.queryCustomer.adapter=httpJson\n"
                            + "remote.queryCustomer.config.endpoint=${spp.test.customer.endpoint}\n"
                            + "remote.queryCustomer.config.timeoutMillis=${spp.test.missing.timeout:2500}\n"
                            + "repositories=objectStore\n"
                            + "repository.objectStore.adapter=jdbcObjectRepository\n"
                            + "repository.objectStore.config.datasourceUrl=${spp.test.object.url:jdbc:h2:mem:spp-object}\n"
                            + "quantumStores=globalQuantum\n"
                            + "quantumStore.globalQuantum.attributes=CreditAccount.availableCredit\n"
                            + "quantumStore.globalQuantum.adapter=jdbcQuantum\n"
                            + "quantumStore.globalQuantum.config.datasourceUrl=${spp.test.quantum.url:jdbc:h2:mem:spp-quantum}\n")
                            .getBytes(StandardCharsets.UTF_8)));

            assertEquals("jdbc:h2:mem:spp-placeholder-local",
                    catalog.backends().get(0).configuration().get("datasourceUrl"));
            assertEquals("org.h2.Driver",
                    catalog.backends().get(0).configuration().get("driverClassName"));
            assertEquals("https://customer.override.test/query",
                    catalog.remoteAdapters().get(0).configuration().get("endpoint"));
            assertEquals("2500", catalog.remoteAdapters().get(0).configuration().get("timeoutMillis"));
            assertEquals("jdbc:h2:mem:spp-object",
                    catalog.repositoryAdapters().get(0).configuration().get("datasourceUrl"));
            assertEquals("jdbc:h2:mem:spp-quantum",
                    catalog.quantumStores().get(0).configuration().get("datasourceUrl"));
        } finally {
            restoreSystemProperty("spp.test.customer.endpoint", previousEndpoint);
            restoreSystemProperty("spp.test.local.jdbc.url", previousJdbcUrl);
        }
    }


    @Test
    public void singleUnboundPhysicalBackendIsDefaultForAppSemantics() {
        PhysicalRuntimeCatalog catalog = PhysicalRuntimeCatalog.fromProperties(
                new ByteArrayInputStream("backends=localJdbc\nbackend.localJdbc.bindings=\n"
                        .getBytes(StandardCharsets.UTF_8)));

        assertEquals("localJdbc", catalog.findBackend("localJdbc").orElseThrow().name());
        assertTrue(catalog.findBackend("missingBackend").isEmpty());
        assertEquals("localJdbc", catalog.backendFor("at", "salesOrder").orElseThrow().name());
        assertEquals("localJdbc", catalog.backendFor("tcc", "inventoryTcc").orElseThrow().name());
        assertEquals("localJdbc", catalog.backendFor("saga", "submitOrder").orElseThrow().name());
    }


    @Test
    public void physicalBackendValidationRejectsDuplicateBindingsInSameBackend() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> runtime.loadPhysicalRuntimeCatalog(new ByteArrayInputStream(
                        ("backends=seata\n"
                                + "backend.seata.bindings=at:currentOrder,at:currentOrder\n"
                                + "backend.seata.config.applicationId=credit-commerce\n"
                                + "backend.seata.config.transactionServiceGroup=credit-commerce-tx-group\n")
                                .getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Generated physical runtime catalog backend binding declares duplicate value at:currentOrder"));
    }

    @Test
    public void physicalBackendValidationRejectsDuplicateBackendNames() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> runtime.loadPhysicalRuntimeCatalog(new ByteArrayInputStream(
                        ("backends=localJdbc,localJdbc\n"
                                + "backend.localJdbc.bindings=\n")
                                .getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Generated physical runtime catalog backend declares duplicate value localJdbc"));
    }


    @Test
    public void invalidPhysicalBackendAssignmentFailsGeneratedServiceExecution() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);
        runtime.loadPhysicalRuntimeCatalog(new ByteArrayInputStream(
                ("backends=externalTx\n"
                        + "backend.externalTx.bindings=at:currentOrder\n")
                        .getBytes(StandardCharsets.UTF_8)));
        String properties = "saveCurrentOrder=" + PhysicalAtService.class.getName() + "\n";

        runtime.registerGeneratedServices(DefaultServiceContainer.getInstance(),
                new ByteArrayInputStream(properties.getBytes(StandardCharsets.UTF_8)));
        Service saveCurrentOrder = DefaultServiceContainer.getInstance().getService("saveCurrentOrder");
        MutableSnapshotObject order = new MutableSnapshotObject();
        order.id = "SO-1";

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> DefaultTransactionManager.getInstance().execute(List.of(new IExecutor() {
                    @Override
                    public Service getService() {
                        return saveCurrentOrder;
                    }

                    @Override
                    public Object[] getArguments() {
                        return new Object[] { order };
                    }

                    @Override
                    public void execute() {
                        saveCurrentOrder.execute(order);
                    }
                })));

        assertTrue(error.getMessage().contains(
                "Physical backend externalTx has no registered adapter for at currentOrder"));
    }


    @Test
    public void physicalObjectSnapshotRepositoryInstallsConfiguredRuntimeStore() {
        String repositoryUrl = "jdbc:h2:mem:runtime-object-store-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);

        runtime.loadPhysicalRuntimeCatalog(new ByteArrayInputStream(
                ("repositories=objectStore\n"
                        + "repository.objectStore.adapter=objectSnapshot\n"
                        + "repository.objectStore.config.datasourceUrl=" + repositoryUrl + "\n"
                        + "repository.objectStore.config.driverClassName=org.h2.Driver\n"
                        + "repository.objectStore.config.table=spp_object_snapshot_runtime\n")
                        .getBytes(StandardCharsets.UTF_8)));

        assertEquals("spp_object_snapshot_runtime", runtime.getSnapshotStore().getTableName());
        DriverManagerJdbcDataSource dataSource =
                (DriverManagerJdbcDataSource) runtime.getSnapshotStore().getDataSource();
        assertEquals(repositoryUrl, dataSource.getUrl());

        MutableSnapshotObject snapshot = new MutableSnapshotObject();
        snapshot.id = "C-9";
        snapshot.name = "configured";
        runtime.getRepository().save("SnapshotObject", "C-9", snapshot);

        MutableSnapshotObject hydrated =
                runtime.getObjectRepository().require("SnapshotObject", "C-9", MutableSnapshotObject.class);
        assertEquals("configured", hydrated.name);
    }


    @Test
    public void physicalJdbcObjectRepositoryKeepsRolePerformersInAppDdlPlatformColumns() throws Exception {
        String repositoryUrl = "jdbc:h2:mem:runtime-role-performer-app-ddl-"
                + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
        AppDdlCatalog catalog = AppDdlCatalog.fromProperties(new ByteArrayInputStream(
                rolePerformerAppDdlCatalogProperties().getBytes(StandardCharsets.UTF_8)));
        JdbcDataSource dataSource = h2DataSource();
        dataSource.setURL(repositoryUrl);
        new JdbcAppDdlSchemaManager(dataSource).ensureTables(catalog);
        ObjectMapper objectMapper = new ObjectMapper();
        JdbcObjectSnapshotStore snapshotStore = new JdbcObjectSnapshotStore(dataSource,
                value -> writeJson(value));
        JdbcObjectRepository repository = new TestRepository(snapshotStore, objectMapper)
                .useAppDdlCatalog(catalog);

        AppDdlRoleOnlyGoods goods = new AppDdlRoleOnlyGoods();
        goods.skuId = "SKU-ROLE-100";
        goods.title = "Role Only Goods";
        goods.salePrice = 19.5D;
        repository.save("Goods", goods.skuId, goods);
        repository.writeAppDdlPlatformColumn("Goods", goods, "product_productid", "P-ROLE-100");

        AppDdlRoleOnlyInventory inventory = new AppDdlRoleOnlyInventory();
        inventory.availableQty = 20;
        inventory.safeQty = 3;
        String inventoryObjectId = CompositeObjectId.encode(List.of("MAIN", goods.skuId));
        repository.save("Inventory", inventoryObjectId, inventory);
        repository.adjustAppDdlPlatformColumn("Inventory", inventoryObjectId, inventory,
                "lockedQty", BigDecimal.valueOf(2));
        repository.writeAppDdlPlatformColumn("Inventory", inventoryObjectId, inventory,
                "lockedQty", 5);
        repository.writeAppDdlPlatformColumn("Inventory", inventoryObjectId, null,
                "lockedQty", 7);
        repository.adjustAppDdlPlatformColumn("Inventory", inventoryObjectId, null,
                "lockedQty", BigDecimal.valueOf(2));

        assertEquals("P-ROLE-100",
                queryString(repositoryUrl,
                        "select product_productid from GOODS where skuId = 'SKU-ROLE-100'"));
        assertEquals("MAIN",
                queryString(repositoryUrl,
                        "select store_name from INVENTORY where goods_skuid = 'SKU-ROLE-100'"));
        assertEquals(9,
                queryInt(repositoryUrl,
                        "select lockedQty from INVENTORY where goods_skuid = 'SKU-ROLE-100'"));
        assertEquals(9, ((Number) repository.readAppDdlPlatformColumnByObjectId("Inventory",
                inventoryObjectId, "lockedQty").orElseThrow()).intValue());

        repository.save("Goods", goods.skuId, goods);
        repository.save("Inventory", inventoryObjectId, inventory);
        assertEquals("P-ROLE-100",
                queryString(repositoryUrl,
                        "select product_productid from GOODS where skuId = 'SKU-ROLE-100'"));
        assertEquals(9,
                queryInt(repositoryUrl,
                        "select lockedQty from INVENTORY where goods_skuid = 'SKU-ROLE-100'"));

        List<AppDdlRoleOnlyGoods> goodsByProduct = repository.findBy("Goods",
                "product_productid", "P-ROLE-100", AppDdlRoleOnlyGoods.class);
        assertEquals(1, goodsByProduct.size());
        assertEquals("SKU-ROLE-100", goodsByProduct.get(0).skuId);
        assertEquals("Role Only Goods", goodsByProduct.get(0).title);

        List<AppDdlRoleOnlyInventory> inventoryByStoreGoods = repository.findBy("Inventory",
                List.of("store_name", "goods_skuid"), List.of("MAIN", "SKU-ROLE-100"),
                AppDdlRoleOnlyInventory.class);
        assertEquals(1, inventoryByStoreGoods.size());
        assertEquals(Integer.valueOf(20), inventoryByStoreGoods.get(0).availableQty);
        assertEquals(Integer.valueOf(3), inventoryByStoreGoods.get(0).safeQty);

        snapshotStore.clear();
        AppDdlRoleOnlyInventory hydratedInventory = repository
                .find("Inventory", inventoryObjectId, AppDdlRoleOnlyInventory.class)
                .orElseThrow();
        assertEquals(Integer.valueOf(20), hydratedInventory.availableQty);
        assertEquals(Integer.valueOf(3), hydratedInventory.safeQty);
    }


    @Test
    public void jdbcTransactionScopeAllowsNestedDifferentDataSources() throws Exception {
        JdbcDataSource localDataSource = h2DataSource();
        JdbcDataSource quantumDataSource = h2DataSource();
        AtomicReference<Boolean> nestedLocalConnectionVisible = new AtomicReference<>(false);
        AtomicReference<Boolean> nestedQuantumConnectionVisible = new AtomicReference<>(false);

        JdbcTransactionScope.execute(localDataSource, localConnection -> {
            assertTrue(JdbcTransactionScope.currentConnection(localDataSource).isPresent());
            JdbcTransactionScope.execute(quantumDataSource, quantumConnection -> {
                nestedLocalConnectionVisible.set(JdbcTransactionScope.currentConnection(localDataSource).isPresent());
                nestedQuantumConnectionVisible.set(
                        JdbcTransactionScope.currentConnection(quantumDataSource).isPresent());
                return null;
            });
            assertTrue(JdbcTransactionScope.currentConnection(localDataSource).isPresent());
            return null;
        });

        assertTrue(nestedLocalConnectionVisible.get());
        assertTrue(nestedQuantumConnectionVisible.get());
    }


    @Test
    public void quantumStoreValidationRejectsDuplicateStoreNames() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> runtime.loadPhysicalRuntimeCatalog(new ByteArrayInputStream(
                        ("quantumStores=globalQuantum,globalQuantum\n"
                                + "quantumStore.globalQuantum.attributes=CreditAccount.availableCredit\n"
                                + "quantumStore.globalQuantum.adapter=jdbcQuantum\n"
                                + "quantumStore.globalQuantum.config.datasourceUrl=jdbc:h2:mem:spp-quantum;DB_CLOSE_DELAY=-1\n"
                                + "quantumStore.globalQuantum.config.driverClassName=org.h2.Driver\n"
                                + "quantumStore.globalQuantum.config.journalStore=com.servpp.service.transaction.JdbcQuantumJournalStore\n"
                                + "quantumStore.globalQuantum.config.journalTable=spp_quantum_journal\n"
                                + "quantumStore.globalQuantum.config.valueTable=spp_quantum_attribute_value\n")
                                .getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Generated physical runtime catalog quantum store declares duplicate value globalQuantum"));
    }

    @Test
    public void quantumStoreValidationRejectsDuplicateStoreAttributes() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> runtime.loadPhysicalRuntimeCatalog(new ByteArrayInputStream(
                        ("quantumStores=globalQuantum\n"
                                + "quantumStore.globalQuantum.attributes="
                                + "CreditAccount.availableCredit,CreditAccount.availableCredit\n"
                                + "quantumStore.globalQuantum.adapter=jdbcQuantum\n"
                                + "quantumStore.globalQuantum.config.datasourceUrl=jdbc:h2:mem:spp-quantum;DB_CLOSE_DELAY=-1\n"
                                + "quantumStore.globalQuantum.config.driverClassName=org.h2.Driver\n"
                                + "quantumStore.globalQuantum.config.journalStore=com.servpp.service.transaction.JdbcQuantumJournalStore\n"
                                + "quantumStore.globalQuantum.config.journalTable=spp_quantum_journal\n"
                                + "quantumStore.globalQuantum.config.valueTable=spp_quantum_attribute_value\n")
                                .getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage().contains(
                "Generated physical runtime catalog quantum store attribute declares duplicate value "
                        + "CreditAccount.availableCredit"));
    }


    @Test
    public void remoteServiceValidationRejectsDuplicatePhysicalAdapters() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> runtime.loadPhysicalRuntimeCatalog(new ByteArrayInputStream(
                        ("remoteServices=remoteSnapshotQuery,remoteSnapshotQuery\n"
                                + "remote.remoteSnapshotQuery.adapter=httpJson\n"
                                + "remote.remoteSnapshotQuery.config.endpoint=https://snapshot.example.test/spp\n")
                                .getBytes(StandardCharsets.UTF_8))));

        assertTrue(error.getMessage(), error.getMessage().contains(
                "Generated physical runtime catalog remote service declares duplicate value remoteSnapshotQuery"));
    }


    @Test
    public void currentObjectContextRestoresOuterObjectsAfterNestedExecution() {
        SnapshotObject outer = new SnapshotObject("SO-OUTER", "outer-order");
        SnapshotObject inner = new SnapshotObject("SO-INNER", "inner-order");

        CurrentObjectContext.withObjects(new Object[] { outer }, () -> {
            assertSame(outer, CurrentObjectContext.find("SnapshotObject", "id").orElseThrow());
            CurrentObjectContext.withObjects(new Object[] { inner }, () -> {
                assertSame(inner, CurrentObjectContext.find("SnapshotObject", "id").orElseThrow());
                return null;
            });
            assertSame(outer, CurrentObjectContext.find("SnapshotObject", "id").orElseThrow());
            return null;
        });

        assertTrue(CurrentObjectContext.find("SnapshotObject", "id").isEmpty());
    }

    @Test
    public void localGeneratedRuntimeExecutesRegisteredGeneratedService() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);
        runtime.getObjectRepository().save("SnapshotObject", "C-1", new SnapshotObject("C-1", "Alice"));
        String properties = "querySnapshot=" + ReadingSnapshotQueryService.class.getName() + "\n"
                + "snapshotScenario=" + ScenarioDependingOnQuery.class.getName() + "\n";
        runtime.registerGeneratedServices(DefaultServiceContainer.getInstance(),
                new ByteArrayInputStream(properties.getBytes(StandardCharsets.UTF_8)));

        MutableSnapshotObject query = new MutableSnapshotObject();
        query.id = "C-1";
        TestQueryResponse response = (TestQueryResponse) runtime.executeGeneratedService("snapshotScenario", query);

        assertSame(runtime.getIdempotencyStore(), BusinessIdempotencyManager.getStore());
        assertEquals("Alice", query.name);
        assertEquals("Alice", response.snapshotObject.name);
    }


    @Test
    public void localGeneratedRuntimeResolvesCurrentSnapshotFromNestedObjectIdPath() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);
        DefaultServiceContainer services = DefaultServiceContainer.getInstance();
        services.registerService("saveNestedCurrentOrder",
                runtime.getGeneratedServiceRuntime().decorate(new NestedCurrentSnapshotService()));
        services.registerService("nestedCurrentSnapshotScenario", new NestedCurrentSnapshotScenario());

        runtime.executeGeneratedService("nestedCurrentSnapshotScenario",
                new NestedSnapshotScenarioRequest(
                        new NestedSnapshotObject("SO-CURRENT", new SnapshotObject("C-CURRENT", "customer")),
                        new SnapshotObject(null, "account")));

        ObjectSnapshot snapshot = runtime.getSnapshotStore()
                .find("NestedSnapshotObject", "C-CURRENT")
                .orElseThrow();
        assertTrue(snapshot.payloadJson(), snapshot.payloadJson().contains("\"id\":\"SO-CURRENT\""));
        assertTrue(snapshot.payloadJson(), snapshot.payloadJson().contains("\"id\":\"C-CURRENT\""));
        assertEquals(1, runtime.getSnapshotStore().findAll().size());
    }

    @Test
    public void localGeneratedRuntimeRejectsAmbiguousCurrentSnapshotContext() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);
        DefaultServiceContainer services = DefaultServiceContainer.getInstance();
        services.registerService("saveCurrentOrder",
                runtime.getGeneratedServiceRuntime().decorate(new CurrentSnapshotService()));
        services.registerService("currentSnapshotScenario", new CurrentSnapshotScenario());

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> runtime.executeGeneratedService("currentSnapshotScenario",
                        new SnapshotScenarioRequest(new SnapshotObject("SO-DRAFT", "draft-order"),
                                new SnapshotObject("SO-CURRENT", "order"),
                                new SnapshotObject(null, "account"))));

        assertTrue(error.getMessage().contains(
                "Current object context for SnapshotObject.id is ambiguous"));
        assertTrue(runtime.getSnapshotStore().findAll().isEmpty());
    }

    @Test
    public void localGeneratedRuntimeClearsCurrentSnapshotContextAfterFailure() {
        LocalGeneratedServiceRuntime runtime =
                LocalGeneratedServiceRuntime.jsonSnapshots(h2DataSource(), new ObjectMapper(), type -> null);
        DefaultServiceContainer services = DefaultServiceContainer.getInstance();
        services.registerService("saveCurrentOrder",
                runtime.getGeneratedServiceRuntime().decorate(new CurrentSnapshotService()));
        services.registerService("failingCurrentSnapshotScenario", new FailingCurrentSnapshotScenario());

        SnapshotScenarioRequest request = new SnapshotScenarioRequest(new SnapshotObject(null, "wrong-order"),
                new SnapshotObject("SO-LEAK", "order"),
                new SnapshotObject(null, "account"));
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> runtime.executeGeneratedService("failingCurrentSnapshotScenario", request));
        assertEquals("scenario failed", error.getMessage());

        Service saveCurrentOrder = services.getService("saveCurrentOrder");
        IllegalStateException missingCurrent = assertThrows(IllegalStateException.class,
                () -> DefaultTransactionManager.getInstance().execute(List.of(new IExecutor() {
                    @Override
                    public Service getService() {
                        return saveCurrentOrder;
                    }

                    @Override
                    public Object[] getArguments() {
                        return new Object[] { request.account() };
                    }

                    @Override
                    public void execute() {
                        saveCurrentOrder.execute(request.account());
                    }
                })));
        assertTrue(missingCurrent.getMessage().contains(
                "Object snapshot SnapshotObject requires a non-null object"));
        assertTrue(runtime.getSnapshotStore().find("SnapshotObject", "SO-LEAK").isEmpty());
    }

    @Test
    public void generatedRuntimeRegistersServicesFromProperties() {
        ObjectMapper objectMapper = new ObjectMapper();
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> {
            try {
                return objectMapper.writeValueAsString(value);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        JsonObjectSnapshotRepository repository = new JsonObjectSnapshotRepository(store, objectMapper);
        repository.save("SnapshotObject", "C-1", new SnapshotObject("C-1", "Alice"));
        GeneratedServiceRuntime runtime = new GeneratedServiceRuntime(store, repository, type -> null);
        String properties = "querySnapshot=" + ReadingSnapshotQueryService.class.getName() + "\n";

        List<Service> registered = runtime.registerFromProperties(DefaultServiceContainer.getInstance(),
                new ByteArrayInputStream(properties.getBytes(StandardCharsets.UTF_8)));

        assertEquals(1, registered.size());
        assertEquals("querySnapshot", registered.get(0).getName());
        Service service = DefaultServiceContainer.getInstance().getService("querySnapshot");
        MutableSnapshotObject query = new MutableSnapshotObject();
        query.id = "C-1";
        TestQueryResponse response = ((TestQuery) service).querySnapshot(query);

        assertEquals("Alice", response.snapshotObject.name);
    }

    @Test
    public void generatedRuntimeInstantiatesScenarioServicesAfterTheirDependencies() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), Object::toString);
        GeneratedServiceRuntime runtime = new GeneratedServiceRuntime(store,
                new JsonObjectSnapshotRepository(store, new ObjectMapper()), type -> null);
        String properties = "snapshotScenario=" + ScenarioDependingOnQuery.class.getName() + "\n"
                + "querySnapshot=" + TestQueryService.class.getName() + "\n";

        runtime.registerFromProperties(DefaultServiceContainer.getInstance(),
                new ByteArrayInputStream(properties.getBytes(StandardCharsets.UTF_8)));

        Service service = DefaultServiceContainer.getInstance().getService("snapshotScenario");
        MutableSnapshotObject query = new MutableSnapshotObject();
        query.id = "C-1";
        query.name = "Alice";

        TestQueryResponse response = (TestQueryResponse) service.execute(query);
        assertEquals("Alice", response.snapshotObject.name);
    }


    @Test
    public void joinsCurrentJdbcTransactionScopeAndRollsBackWithIt() {
        JdbcDataSource dataSource = h2DataSource();
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(dataSource, Object::toString);

        assertThrows(IllegalStateException.class, () -> JdbcTransactionScope.execute(dataSource, connection -> {
            store.save("Inventory", "SKU-1", "changed");
            throw new IllegalStateException("rollback");
        }));

        assertEquals(0, store.findAll().size());
    }

    @Test
    public void participantPersistsArgumentAndResolvedObjectAfterExecute() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), Object::toString);
        SnapshotObject account = new SnapshotObject("C-1", "account");
        SnapshotObject order = new SnapshotObject("SO-1", "order");
        ObjectSnapshotParticipant participant = new ObjectSnapshotParticipant("commerce", store)
                .argument(0, "CreditAccount", SnapshotObject::id)
                .object("SalesOrder", arguments -> order, SnapshotObject::id);

        participant.setArguments(new Object[] { account });
        participant.afterExecute(null);

        assertEquals(2, store.findAll().size());
        assertEquals("CreditAccount", store.findAll().get(0).objectType());
        assertEquals("C-1", store.findAll().get(0).objectId());
        assertEquals("SalesOrder", store.findAll().get(1).objectType());
        assertEquals("SO-1", store.findAll().get(1).objectId());
    }

    @Test
    public void participantPersistsDeclaredSnapshotRules() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), Object::toString);
        SnapshotObject account = new SnapshotObject("C-1", "account");
        SnapshotObject order = new SnapshotObject("SO-1", "order");
        ObjectSnapshotParticipant participant = new ObjectSnapshotParticipant("commerce", store)
                .rules(List.of(
                        ObjectSnapshotRule.argument(0, "CreditAccount", "id"),
                        ObjectSnapshotRule.current("SalesOrder", "id")),
                        Map.of("SalesOrder", order)::get);

        participant.setArguments(new Object[] { account });
        participant.afterExecute(null);

        assertEquals(2, store.findAll().size());
        assertEquals("CreditAccount", store.findAll().get(0).objectType());
        assertEquals("C-1", store.findAll().get(0).objectId());
        assertEquals("SalesOrder", store.findAll().get(1).objectType());
        assertEquals("SO-1", store.findAll().get(1).objectId());
    }

    @Test
    public void participantPersistsArgumentSnapshotRulesWithNestedObjectIdPath() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> writeJson(value));
        NestedSnapshotObject account =
                new NestedSnapshotObject("CA-1", new SnapshotObject("C-NESTED", "customer"));
        ObjectSnapshotParticipant participant = new ObjectSnapshotParticipant("commerce", store)
                .rules(List.of(ObjectSnapshotRule.argument(0, "CreditAccount", "customer.id")),
                        type -> null);

        participant.setArguments(new Object[] { account });
        participant.afterExecute(null);

        ObjectSnapshot snapshot = store.find("CreditAccount", "C-NESTED").orElseThrow();
        assertTrue(snapshot.payloadJson(), snapshot.payloadJson().contains("\"id\":\"CA-1\""));
        assertTrue(snapshot.payloadJson(), snapshot.payloadJson().contains("\"id\":\"C-NESTED\""));
        assertEquals(1, store.findAll().size());
    }

    @Test
    public void participantPersistsArgumentSnapshotRulesWithCompositeObjectIdPaths() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> writeJson(value));
        AppDdlStore storeRef = new AppDdlStore();
        storeRef.name = "MAIN";
        AppDdlGoods goods = new AppDdlGoods();
        goods.skuId = "SKU-100";
        AppDdlInventory inventory = new AppDdlInventory();
        inventory.store = storeRef;
        inventory.goods = goods;
        inventory.safeQty = 10;
        ObjectSnapshotParticipant participant = new ObjectSnapshotParticipant("commerce", store)
                .rules(List.of(ObjectSnapshotRule.argument(0, "AppDdlInventory",
                        List.of("store.name", "goods.skuId"))), type -> null);

        participant.setArguments(new Object[] { inventory });
        participant.afterExecute(null);

        String objectId = CompositeObjectId.encode(List.of("MAIN", "SKU-100"));
        ObjectSnapshot snapshot = store.find("AppDdlInventory", objectId).orElseThrow();
        assertTrue(snapshot.payloadJson(), snapshot.payloadJson().contains("\"safeQty\":10"));
        assertEquals(1, store.findAll().size());
    }

    @Test
    public void participantResolvesSnapshotObjectIdFromRuntimeRolePerformers() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), value -> writeJson(value));
        AppDdlStore storeRef = new AppDdlStore();
        storeRef.name = "MAIN";
        AppDdlGoods goods = new AppDdlGoods();
        goods.skuId = "SKU-100";
        AppDdlInventory inventory = new AppDdlInventory();
        inventory.safeQty = 10;
        ObjectSnapshotParticipant participant = new ObjectSnapshotParticipant("commerce", store)
                .resolveRoleIdentities((roleType, arguments) -> "AppDdlInventory".equals(roleType)
                        ? Optional.of(new RepositoryHydratingServiceProxy.RoleIdentity(
                                roleType,
                                List.of("store.name", "goods.skuId"),
                                List.of(((AppDdlStore) arguments[0]).name, ((AppDdlGoods) arguments[1]).skuId),
                                List.of("store_name", "goods_skuid"),
                                "PERFORMER",
                                true))
                        : Optional.empty())
                .rules(List.of(ObjectSnapshotRule.argument(2, "AppDdlInventory",
                        List.of("store.name", "goods.skuId"))), type -> null);

        participant.setArguments(new Object[] { storeRef, goods, inventory });
        participant.afterExecute(null);

        String objectId = CompositeObjectId.encode(List.of("MAIN", "SKU-100"));
        ObjectSnapshot snapshot = store.find("AppDdlInventory", objectId).orElseThrow();
        assertTrue(snapshot.payloadJson(), snapshot.payloadJson().contains("\"safeQty\":10"));
        assertEquals(1, store.findAll().size());
    }

    @Test
    public void participantPersistsSnapshotRulesAtDeclaredTiming() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), Object::toString);
        SnapshotObject account = new SnapshotObject("C-1", "account");
        SnapshotObject order = new SnapshotObject("SO-1", "order");
        ObjectSnapshotParticipant participant = new ObjectSnapshotParticipant("commerce", store)
                .rules(List.of(
                        ObjectSnapshotRule.argument(0, "CreditAccount", "id",
                                ObjectSnapshotRule.Timing.BEFORE),
                        ObjectSnapshotRule.current("SalesOrder", "id",
                                ObjectSnapshotRule.Timing.COMMIT)),
                        Map.of("SalesOrder", order)::get);

        participant.setArguments(new Object[] { account });
        participant.beforeExecute(null);

        assertEquals(1, store.findAll().size());
        assertTrue(store.find("CreditAccount", "C-1").isPresent());
        assertTrue(store.find("SalesOrder", "SO-1").isEmpty());

        participant.afterExecute(null);

        assertEquals(1, store.findAll().size());
        assertTrue(store.find("SalesOrder", "SO-1").isEmpty());

        participant.commit(null);

        assertEquals(2, store.findAll().size());
        assertTrue(store.find("SalesOrder", "SO-1").isPresent());
    }

    @Test
    public void participantPersistsTransactionSnapshotRuleWithBusinessTraceId() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), Object::toString);
        ObjectSnapshotParticipant participant = new ObjectSnapshotParticipant("commerce", store)
                .rules(List.of(ObjectSnapshotRule.transaction()), type -> null);

        BusinessTraceContext.execute("REQ-TX-100", () -> {
            TransactionContext context = new TransactionContext(Map.of("commerce", TransactionMode.AT));
            participant.afterExecute(context);
            return null;
        });

        ObjectSnapshot snapshot = store.find("TransactionSnapshot", "REQ-TX-100").orElseThrow();
        assertTrue(snapshot.payloadJson(), snapshot.payloadJson().contains("REQ-TX-100"));
        assertTrue(snapshot.payloadJson(), snapshot.payloadJson().contains("globalSerialNumber=REQ-TX-100"));
        assertTrue(snapshot.payloadJson(), snapshot.payloadJson().contains("transactionId="));
        assertTrue(snapshot.payloadJson(), snapshot.payloadJson().contains("resourceId=commerce"));
        assertTrue(snapshot.payloadJson(), snapshot.payloadJson().contains("phase=AFTER"));
        assertEquals(1, store.findAll().size());
        assertEquals("REQ-TX-100", store.findTransactionHistory(null, "commerce", "AFTER").get(0).objectId());
    }

    @Test
    public void participantRejectsTransactionSnapshotRuleWithoutCurrentBusinessTraceId() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), Object::toString);
        ObjectSnapshotParticipant participant = new ObjectSnapshotParticipant("commerce", store)
                .rules(List.of(ObjectSnapshotRule.transaction()), type -> null);

        IllegalStateException withoutContext = assertThrows(IllegalStateException.class,
                () -> participant.afterExecute(null));
        assertTrue(withoutContext.getMessage().contains(
                "Object snapshot TransactionSnapshot requires a current business trace id"));

        TransactionContext context = new TransactionContext(Map.of("commerce", TransactionMode.AT));
        IllegalStateException withoutContextTrace = assertThrows(IllegalStateException.class,
                () -> participant.afterExecute(context));
        assertTrue(withoutContextTrace.getMessage().contains(
                "Object snapshot TransactionSnapshot requires a current business trace id"));
        assertTrue(store.findAll().isEmpty());
    }

    @Test
    public void participantRejectsTransactionSnapshotRuleWithoutBusinessTraceId() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), Object::toString);
        ObjectSnapshotParticipant participant = new ObjectSnapshotParticipant("commerce", store)
                .rules(List.of(ObjectSnapshotRule.transaction()), type -> null);

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> BusinessTraceContext.execute("", () -> {
                    participant.afterExecute(null);
                    return null;
                }));
        assertTrue(error.getMessage().contains(
                "Object snapshot TransactionSnapshot requires a current business trace id"));
        assertTrue(store.findAll().isEmpty());
    }

    @Test
    public void participantRejectsSnapshotRulesWithoutObjectId() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), Object::toString);
        ObjectSnapshotParticipant missingId = new ObjectSnapshotParticipant("commerce", store)
                .rules(List.of(ObjectSnapshotRule.argument(0, "CreditAccount", "id")),
                        type -> null);
        MutableSnapshotObject account = new MutableSnapshotObject();

        missingId.setArguments(new Object[] { account });
        IllegalStateException missingIdError = assertThrows(IllegalStateException.class,
                () -> missingId.afterExecute(null));
        assertTrue(missingIdError.getMessage().contains(
                "Object snapshot CreditAccount requires a non-empty object id"));

        ObjectSnapshotParticipant blankId = new ObjectSnapshotParticipant("commerce", store)
                .rules(List.of(ObjectSnapshotRule.argument(0, "CreditAccount", "id")),
                        type -> null);
        account.id = " ";
        blankId.setArguments(new Object[] { account });
        IllegalStateException blankIdError = assertThrows(IllegalStateException.class,
                () -> blankId.afterExecute(null));
        assertTrue(blankIdError.getMessage().contains(
                "Object snapshot CreditAccount requires a non-empty object id"));
        assertEquals(0, store.findAll().size());
    }

    @Test
    public void participantRejectsSnapshotRulesWithoutObject() {
        JdbcObjectSnapshotStore store = new JdbcObjectSnapshotStore(h2DataSource(), Object::toString);
        ObjectSnapshotParticipant missingArgument = new ObjectSnapshotParticipant("commerce", store)
                .rules(List.of(ObjectSnapshotRule.argument(0, "CreditAccount", "id")),
                        type -> null);

        missingArgument.setArguments(new Object[] { null });
        IllegalStateException missingArgumentError = assertThrows(IllegalStateException.class,
                () -> missingArgument.afterExecute(null));
        assertTrue(missingArgumentError.getMessage().contains(
                "Object snapshot CreditAccount requires a non-null object"));

        ObjectSnapshotParticipant missingCurrent = new ObjectSnapshotParticipant("commerce", store)
                .rules(List.of(ObjectSnapshotRule.current("SalesOrder", "id")),
                        type -> null);
        IllegalStateException missingCurrentError = assertThrows(IllegalStateException.class,
                () -> missingCurrent.afterExecute(null));
        assertTrue(missingCurrentError.getMessage().contains(
                "Object snapshot SalesOrder requires a non-null object"));
        assertEquals(0, store.findAll().size());
    }

    private Service originalService(Service service) {
        Service current = service;
        while (current instanceof DelegatingService delegatingService) {
            Service delegate = delegatingService.getDelegateService();
            if (delegate == null || delegate == current) {
                return current;
            }
            current = delegate;
        }
        return current;
    }

    private static String writeJson(Object value) {
        try {
            return new ObjectMapper().writeValueAsString(value);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static JdbcDataSource h2DataSource() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:object-snapshot-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        return dataSource;
    }

    private static void restoreSystemProperty(String key, String previousValue) {
        if (previousValue == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, previousValue);
        }
    }

    private static boolean tableExists(String jdbcUrl, String tableName) throws Exception {
        try (Connection connection = DriverManager.getConnection(jdbcUrl);
             ResultSet tables = connection.getMetaData()
                     .getTables(null, "PUBLIC", tableName.toUpperCase(), null)) {
            return tables.next();
        }
    }

    private static boolean columnExists(String jdbcUrl, String tableName, String columnName) throws Exception {
        try (Connection connection = DriverManager.getConnection(jdbcUrl);
             ResultSet columns = connection.getMetaData()
                     .getColumns(null, "PUBLIC", tableName.toUpperCase(), columnName.toUpperCase())) {
            return columns.next();
        }
    }

    private static boolean indexExists(String jdbcUrl, String tableName, String indexName) throws Exception {
        try (Connection connection = DriverManager.getConnection(jdbcUrl);
             ResultSet indexes = connection.getMetaData()
                     .getIndexInfo(null, "PUBLIC", tableName.toUpperCase(), false, false)) {
            while (indexes.next()) {
                if (indexName.equalsIgnoreCase(indexes.getString("INDEX_NAME"))) {
                    return true;
                }
            }
            return false;
        }
    }

    private static String queryString(String jdbcUrl, String sql) throws Exception {
        try (Connection connection = DriverManager.getConnection(jdbcUrl);
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            return resultSet.next() ? resultSet.getString(1) : null;
        }
    }

    private static int queryInt(String jdbcUrl, String sql) throws Exception {
        try (Connection connection = DriverManager.getConnection(jdbcUrl);
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            return resultSet.next() ? resultSet.getInt(1) : 0;
        }
    }

    private static void executeUpdate(String jdbcUrl, String sql) throws Exception {
        try (Connection connection = DriverManager.getConnection(jdbcUrl);
             Statement statement = connection.createStatement()) {
            statement.executeUpdate(sql);
        }
    }

    private static String rolePerformerAppDdlCatalogProperties() {
        return "tables=GOODS,INVENTORY\n"
                + "table.GOODS.category=roles\n"
                + "table.GOODS.businessType=Goods\n"
                + "table.GOODS.columns=skuId,product_productid,title,salePrice\n"
                + "table.GOODS.primaryKeys=skuId\n"
                + "table.GOODS.indexNames=goodsByProduct\n"
                + "table.GOODS.index.goodsByProduct.paths=product_productid\n"
                + "table.GOODS.column.skuId.type=VARCHAR\n"
                + "table.GOODS.column.skuId.precision=64\n"
                + "table.GOODS.column.skuId.scale=0\n"
                + "table.GOODS.column.skuId.nullable=false\n"
                + "table.GOODS.column.product_productid.type=VARCHAR\n"
                + "table.GOODS.column.product_productid.precision=64\n"
                + "table.GOODS.column.product_productid.scale=0\n"
                + "table.GOODS.column.product_productid.nullable=true\n"
                + "table.GOODS.column.product_productid.objectBacked=false\n"
                + "table.GOODS.column.title.type=VARCHAR\n"
                + "table.GOODS.column.title.precision=255\n"
                + "table.GOODS.column.title.scale=0\n"
                + "table.GOODS.column.title.nullable=true\n"
                + "table.GOODS.column.salePrice.type=DOUBLE\n"
                + "table.GOODS.column.salePrice.precision=0\n"
                + "table.GOODS.column.salePrice.scale=0\n"
                + "table.GOODS.column.salePrice.nullable=true\n"
                + "table.INVENTORY.category=roles\n"
                + "table.INVENTORY.businessType=Inventory\n"
                + "table.INVENTORY.columns=store_name,goods_skuid,availableQty,safeQty,lockedQty\n"
                + "table.INVENTORY.primaryKeys=store_name,goods_skuid\n"
                + "table.INVENTORY.indexNames=inventoryByGoods,inventoryByStoreGoods\n"
                + "table.INVENTORY.index.inventoryByGoods.paths=goods_skuid\n"
                + "table.INVENTORY.index.inventoryByStoreGoods.paths=store_name,goods_skuid\n"
                + "table.INVENTORY.column.store_name.type=VARCHAR\n"
                + "table.INVENTORY.column.store_name.precision=64\n"
                + "table.INVENTORY.column.store_name.scale=0\n"
                + "table.INVENTORY.column.store_name.nullable=false\n"
                + "table.INVENTORY.column.store_name.objectBacked=false\n"
                + "table.INVENTORY.column.goods_skuid.type=VARCHAR\n"
                + "table.INVENTORY.column.goods_skuid.precision=64\n"
                + "table.INVENTORY.column.goods_skuid.scale=0\n"
                + "table.INVENTORY.column.goods_skuid.nullable=false\n"
                + "table.INVENTORY.column.goods_skuid.objectBacked=false\n"
                + "table.INVENTORY.column.availableQty.type=INTEGER\n"
                + "table.INVENTORY.column.availableQty.precision=0\n"
                + "table.INVENTORY.column.availableQty.scale=0\n"
                + "table.INVENTORY.column.availableQty.nullable=true\n"
                + "table.INVENTORY.column.safeQty.type=INTEGER\n"
                + "table.INVENTORY.column.safeQty.precision=0\n"
                + "table.INVENTORY.column.safeQty.scale=0\n"
                + "table.INVENTORY.column.safeQty.nullable=true\n"
                + "table.INVENTORY.column.lockedQty.type=INTEGER\n"
                + "table.INVENTORY.column.lockedQty.precision=0\n"
                + "table.INVENTORY.column.lockedQty.scale=0\n"
                + "table.INVENTORY.column.lockedQty.nullable=true\n"
                + "table.INVENTORY.column.lockedQty.objectBacked=false\n";
    }

    private static String inventoryAppDdlCatalogProperties() {
        return "tables=INVENTORY\n"
                + "table.INVENTORY.category=roles\n"
                + "table.INVENTORY.businessType=Inventory\n"
                + "table.INVENTORY.columns=store_name,goods_skuid,availableQty,safeQty,lockedQty\n"
                + "table.INVENTORY.primaryKeys=store_name,goods_skuid\n"
                + "table.INVENTORY.indexNames=inventoryByGoods,inventoryByStoreGoods\n"
                + "table.INVENTORY.index.inventoryByGoods.paths=Inventory.goods.skuId\n"
                + "table.INVENTORY.index.inventoryByStoreGoods.paths=Inventory.store.name,Inventory.goods.skuId\n"
                + "table.INVENTORY.column.store_name.type=VARCHAR\n"
                + "table.INVENTORY.column.store_name.precision=64\n"
                + "table.INVENTORY.column.store_name.scale=0\n"
                + "table.INVENTORY.column.store_name.nullable=false\n"
                + "table.INVENTORY.column.goods_skuid.type=VARCHAR\n"
                + "table.INVENTORY.column.goods_skuid.precision=64\n"
                + "table.INVENTORY.column.goods_skuid.scale=0\n"
                + "table.INVENTORY.column.goods_skuid.nullable=false\n"
                + "table.INVENTORY.column.availableQty.type=INTEGER\n"
                + "table.INVENTORY.column.availableQty.precision=0\n"
                + "table.INVENTORY.column.availableQty.scale=0\n"
                + "table.INVENTORY.column.availableQty.nullable=true\n"
                + "table.INVENTORY.column.safeQty.type=INTEGER\n"
                + "table.INVENTORY.column.safeQty.precision=0\n"
                + "table.INVENTORY.column.safeQty.scale=0\n"
                + "table.INVENTORY.column.safeQty.nullable=true\n"
                + "table.INVENTORY.column.lockedQty.type=INTEGER\n"
                + "table.INVENTORY.column.lockedQty.precision=0\n"
                + "table.INVENTORY.column.lockedQty.scale=0\n"
                + "table.INVENTORY.column.lockedQty.nullable=true\n"
                + "table.INVENTORY.column.lockedQty.objectBacked=false\n";
    }

    private static IExecutor executor(AtomicService service, Object... arguments) {
        return new IExecutor() {
            @Override
            public Service getService() {
                return service;
            }

            @Override
            public Object[] getArguments() {
                return arguments;
            }

            @Override
            public void execute() {
                service.execute(arguments);
            }
        };
    }

    public static class SnapshotObject extends com.servpp.service.ngr.TestModel {
    public String id;
    public String name;
    public SnapshotObject() { }
    public SnapshotObject(String id, String name) { this.id = id; this.name = name; }
    public String id() { return id; }
    public String name() { return name; }

    }

    private static class SnapshotScenarioRequest extends com.servpp.service.ngr.TestModel {
    public SnapshotObject draftOrder;
    public SnapshotObject order;
    public SnapshotObject account;
    public SnapshotScenarioRequest() { }
    public SnapshotScenarioRequest(SnapshotObject draftOrder, SnapshotObject order, SnapshotObject account) { this.draftOrder = draftOrder; this.order = order; this.account = account; }
    public SnapshotObject draftOrder() { return draftOrder; }
    public SnapshotObject order() { return order; }
    public SnapshotObject account() { return account; }

    }

    private static class NestedSnapshotObject extends com.servpp.service.ngr.TestModel {
    public String id;
    public SnapshotObject customer;
    public NestedSnapshotObject() { }
    public NestedSnapshotObject(String id, SnapshotObject customer) { this.id = id; this.customer = customer; }
    public String id() { return id; }
    public SnapshotObject customer() { return customer; }

    }

    private static class NestedSnapshotScenarioRequest extends com.servpp.service.ngr.TestModel {
    public NestedSnapshotObject order;
    public SnapshotObject account;
    public NestedSnapshotScenarioRequest() { }
    public NestedSnapshotScenarioRequest(NestedSnapshotObject order, SnapshotObject account) { this.order = order; this.account = account; }
    public NestedSnapshotObject order() { return order; }
    public SnapshotObject account() { return account; }

    }

    public static class MutableSnapshotObject extends com.servpp.service.ngr.TestModel {
        public String id;
        public String name;
    }

    public static class NestedMutableSnapshotObject extends MutableSnapshotObject {
        public SnapshotObject customer;
    }

    public static class AppDdlProduct extends com.servpp.service.ngr.TestModel {
        public String productId;
        public String name;
    }

    public static class AppDdlGoods extends com.servpp.service.ngr.TestModel {
        public String skuId;
        public AppDdlProduct product;
        public Double salePrice;
    }

    public static class AppDdlRoleOnlyGoods extends com.servpp.service.ngr.TestModel {
        public String skuId;
        public String title;
        public Double salePrice;
    }

    public static class AppDdlStore extends com.servpp.service.ngr.TestModel {
        public String name;
    }

    public static class AppDdlInventory extends com.servpp.service.ngr.TestModel {
        public AppDdlStore store;
        public AppDdlGoods goods;
        public Integer availableQty;
        public Integer safeQty;
    }

    public static class AppDdlRoleOnlyInventory extends com.servpp.service.ngr.TestModel {
        public Integer availableQty;
        public Integer safeQty;
    }

    public static class AppDdlOrderHeader extends com.servpp.service.ngr.TestModel {
        public String orderNo;
        public String status;
    }

    public static class RemoteCreditAccount {
    }

    public static class RemoteCustomer extends com.servpp.service.ngr.TestModel {
        public String customerId;
        public String name;

        public RemoteCustomer(String customerId, String name) {
            this.customerId = customerId;
            this.name = name;
        }
    }

    public static class RemoteCustomerQuery {
        public RemoteCustomer queryCustomer(RemoteCreditAccount account) {
            return null;
        }
    }

    public static class InMemoryObjectRepository implements ObjectRepository {
        private final Map<String, Object> values = new HashMap<>();

        @Override
        public void save(String objectType, String objectId, Object value) {
            values.put(key(objectType, objectId), value);
        }

        @Override
        public Optional<?> find(String objectType, String objectId) {
            return Optional.ofNullable(values.get(key(objectType, objectId)));
        }

        @Override
        public <T> T hydrate(String objectType, String objectId, T target) {
            Object value = values.get(key(objectType, objectId));
            if (value == null) {
                throw new IllegalStateException(objectType + " not found: " + objectId);
            }
            if (value instanceof SnapshotObject snapshot && target instanceof MutableSnapshotObject mutable) {
                mutable.id = snapshot.id();
                mutable.name = snapshot.name();
                return target;
            }
            if (value instanceof AppDdlInventory stored && target instanceof AppDdlInventory inventory) {
                inventory.store = stored.store;
                inventory.goods = stored.goods;
                inventory.availableQty = stored.availableQty;
                inventory.safeQty = stored.safeQty;
                return target;
            }
            throw new IllegalStateException("Cannot hydrate " + objectType + " into "
                    + target.getClass().getName());
        }

        private String key(String objectType, String objectId) {
            return objectType + ":" + objectId;
        }
    }

    public static class CollectionQueryObjectRepository extends InMemoryObjectRepository {
        private final List<AppDdlGoods> goods;
        private String seenObjectType;
        private String seenKeyPath;
        private Object seenKeyValue;

        public CollectionQueryObjectRepository(List<AppDdlGoods> goods) {
            this.goods = goods;
        }

        @Override
        public <T> List<T> findBy(String objectType, String keyPath, Object keyValue, Class<T> type) {
            seenObjectType = objectType;
            seenKeyPath = keyPath;
            seenKeyValue = keyValue;
            return goods.stream()
                    .map(type::cast)
                    .toList();
        }
    }

    public static class InventoryCollectionQueryObjectRepository extends InMemoryObjectRepository {
        private final List<AppDdlInventory> inventory;
        private String seenObjectType;
        private List<String> seenKeyPaths;
        private List<?> seenKeyValues;

        public InventoryCollectionQueryObjectRepository(List<AppDdlInventory> inventory) {
            this.inventory = inventory;
        }

        @Override
        public <T> List<T> findBy(String objectType, List<String> keyPaths, List<?> keyValues, Class<T> type) {
            seenObjectType = objectType;
            seenKeyPaths = keyPaths;
            seenKeyValues = keyValues;
            return inventory.stream()
                    .filter(value -> keyValues.get(0).equals(value.store.name))
                    .filter(value -> keyValues.get(1).equals(value.goods.skuId))
                    .map(type::cast)
                    .toList();
        }
    }

    public interface TestQuery extends AtomicService {
        TestQueryResponse querySnapshot(MutableSnapshotObject value);
    }

    public interface GoodsCollectionQuery extends AtomicService {
        GoodsCollectionResponse queryGoods(AppDdlGoods value);
    }

    public interface ProductGoodsCollectionQuery extends AtomicService {
        GoodsCollectionResponse queryGoods(AppDdlProduct value);
    }

    public interface InventoryCollectionQuery extends AtomicService {
        InventoryCollectionResponse queryInventory(AppDdlInventory value);
    }

    public interface StoreGoodsInventoryCollectionQuery extends AtomicService {
        InventoryCollectionResponse queryInventory(AppDdlStore store, AppDdlGoods goods);
    }

    public interface IncompatibleResponseQuery extends AtomicService {
        IncompatibleQueryResponse querySnapshot(MutableSnapshotObject value);
    }

    public static class TestQueryService implements TestQuery {
        private String seenName;

        @Override
        public TestQueryResponse querySnapshot(MutableSnapshotObject value) {
            seenName = value.name;
            return new TestQueryResponse().snapshotObject(value);
        }

        @Override
        public Object execute(Object... role) {
            return querySnapshot((MutableSnapshotObject) role[0]);
        }

        @Override
        public String getName() {
            return "querySnapshot";
        }
    }

    public static class GoodsCollectionQueryService implements GoodsCollectionQuery {
        private AppDdlGoods seenProbe;

        @Override
        public GoodsCollectionResponse queryGoods(AppDdlGoods value) {
            seenProbe = value;
            return new GoodsCollectionResponse();
        }

        @Override
        public Object execute(Object... role) {
            return queryGoods((AppDdlGoods) role[0]);
        }

        @Override
        public String getName() {
            return "queryGoods";
        }
    }

    public static class ProductGoodsCollectionQueryService implements ProductGoodsCollectionQuery {
        private AppDdlProduct seenProduct;

        @Override
        public GoodsCollectionResponse queryGoods(AppDdlProduct value) {
            seenProduct = value;
            return new GoodsCollectionResponse();
        }

        @Override
        public Object execute(Object... role) {
            return queryGoods((AppDdlProduct) role[0]);
        }

        @Override
        public String getName() {
            return "queryGoods";
        }
    }

    public static class InventoryCollectionQueryService implements InventoryCollectionQuery {
        private AppDdlInventory seenProbe;

        @Override
        public InventoryCollectionResponse queryInventory(AppDdlInventory value) {
            seenProbe = value;
            return new InventoryCollectionResponse();
        }

        @Override
        public Object execute(Object... role) {
            return queryInventory((AppDdlInventory) role[0]);
        }

        @Override
        public String getName() {
            return "queryInventory";
        }
    }

    public static class StoreGoodsInventoryCollectionQueryService implements StoreGoodsInventoryCollectionQuery {
        private AppDdlStore seenStore;
        private AppDdlGoods seenGoods;

        @Override
        public InventoryCollectionResponse queryInventory(AppDdlStore store, AppDdlGoods goods) {
            seenStore = store;
            seenGoods = goods;
            return new InventoryCollectionResponse();
        }

        @Override
        public Object execute(Object... role) {
            return queryInventory((AppDdlStore) role[0], (AppDdlGoods) role[1]);
        }

        @Override
        public String getName() {
            return "queryInventory";
        }
    }

    public static class SnapshotQueryService extends TestQueryService
            implements RepositoryHydrationRuleProvider, ObjectSnapshotRuleProvider, ScopeMetadataProvider {
        @Override
        public List<HydrationRule> getRepositoryHydrationRules() {
            return List.of(new HydrationRule("querySnapshot", 0,
                    "SnapshotObject", "id", "snapshotObject"));
        }

        @Override
        public List<ObjectSnapshotRule> getObjectSnapshotRules() {
            return List.of(ObjectSnapshotRule.argument(0, "SnapshotObject", "id"));
        }

        @Override
        public boolean isLocalScope() {
            return true;
        }

        @Override
        public boolean isAsyncScope() {
            return true;
        }

        @Override
        public String getInputHeaderName() {
            return "baseIn";
        }

        @Override
        public String getOutputHeaderName() {
            return "baseOut";
        }

        @Override
        public boolean requiresPhysicalBackendBinding() {
            return true;
        }
    }

    private static MutableSnapshotObject stored(String id, String name) {
        var value = new MutableSnapshotObject();
        value.id = id;
        value.name = name;
        return value;
    }

    /** Reads its participant in its own body, as a generated service does (emitted plan, typed key reader). */
    public static class ReadingSnapshotQueryService extends SnapshotQueryService implements RepositoryReadsAware {
        private static final HydrationRule READ = new HydrationRule("querySnapshot", 0, "SnapshotObject", "id", "@participant:0:", null, true, "APP_DDL_PRIMARY_KEY");
        private static final List<RepositoryReads.Plan> READS = List.of(new RepositoryReads.Plan(READ,
                List.of(a -> a == null ? null : ((MutableSnapshotObject) a).id), null, null));
        private RepositoryReads reads;

        @Override public void configureRepositoryReads(RepositoryReads reads) { this.reads = reads; }
        @Override public RepositoryReads repositoryReads() { return reads; }
        @Override public List<HydrationRule> getRepositoryHydrationRules() { return List.of(READ); }

        @Override
        public TestQueryResponse querySnapshot(MutableSnapshotObject value) {
            reads.hydrate(READS, new Object[] { value });
            return super.querySnapshot(value);
        }
    }

    public static class BoundRepositorySnapshotQueryService extends SnapshotQueryService {
        @Override
        public List<HydrationRule> getRepositoryHydrationRules() {
            return List.of(new HydrationRule("querySnapshot", 0,
                    "SnapshotObject", "id", "snapshotObject", "objectStore"));
        }
    }

    public static class MissingRepositoryBindingQueryService extends SnapshotQueryService {
        @Override
        public List<HydrationRule> getRepositoryHydrationRules() {
            return List.of(new HydrationRule("querySnapshot", 0,
                    "SnapshotObject", "id", "snapshotObject", "missingStore"));
        }
    }

    public static class RepositoryHydrationUpdateKindService extends SnapshotQueryService
            implements GeneratedServiceKindProvider {
        @Override
        public GeneratedServiceKind getGeneratedServiceKind() {
            return GeneratedServiceKind.ATOMIC_UPDATE;
        }
    }

    public static class MissingResponseWriterRepositoryService extends SnapshotQueryService {
        @Override
        public List<HydrationRule> getRepositoryHydrationRules() {
            return List.of(new HydrationRule("querySnapshot", 0,
                    "SnapshotObject", "id", "missingSnapshot"));
        }
    }

    public static class InvalidRepositoryArgumentService extends SnapshotQueryService {
        @Override
        public List<HydrationRule> getRepositoryHydrationRules() {
            return List.of(
                    new HydrationRule("querySnapshot", 1,
                            "SnapshotObject", "id", "snapshotObject"),
                    new HydrationRule("querySnapshot", 0,
                            "SnapshotObject", "missingId", "missingObject"));
        }
    }

    public static class DuplicateRepositoryTargetService extends SnapshotQueryService {
        @Override
        public List<HydrationRule> getRepositoryHydrationRules() {
            return List.of(
                    new HydrationRule("querySnapshot", 0,
                            "SnapshotObject", "id", "snapshotObject"),
                    new HydrationRule("querySnapshot", 0,
                            "SnapshotObject", "name", "snapshotObject"));
        }
    }

    public static class MutatingSnapshotService extends TestQueryService implements ObjectSnapshotRuleProvider {
        @Override
        public TestQueryResponse querySnapshot(MutableSnapshotObject value) {
            value.name = "changed";
            return new TestQueryResponse().snapshotObject(value);
        }

        @Override
        public List<ObjectSnapshotRule> getObjectSnapshotRules() {
            return List.of(ObjectSnapshotRule.argument(0, "SnapshotObject", "id"));
        }
    }

    public static class FailingSnapshotService implements AtomicService {
        @Override
        public Object execute(Object... role) {
            throw new IllegalStateException("fail after snapshot");
        }

        @Override
        public String getName() {
            return "failingSnapshot";
        }
    }

    public static class FailingNoopAtomicService implements AtomicService {
        @Override
        public Object execute(Object... role) {
            throw new IllegalStateException("failingNoop failed");
        }

        @Override
        public String getName() {
            return "failingNoop";
        }

        @Override
        public TransactionParticipant getTransactionParticipant() {
            return TransactionParticipant.noop(getTransactionResourceId());
        }
    }

    public static class NullResponseQueryService extends TestQueryService {
        @Override
        public TestQueryResponse querySnapshot(MutableSnapshotObject value) {
            super.querySnapshot(value);
            return null;
        }
    }

    public static class IncompatibleResponseQueryService implements IncompatibleResponseQuery {
        @Override
        public IncompatibleQueryResponse querySnapshot(MutableSnapshotObject value) {
            return new IncompatibleQueryResponse();
        }

        @Override
        public Object execute(Object... role) {
            return querySnapshot((MutableSnapshotObject) role[0]);
        }

        @Override
        public String getName() {
            return "querySnapshot";
        }
    }

    public static class ScenarioDependingOnQuery implements Scenario {
        private final TestQuery query;

        public ScenarioDependingOnQuery() {
            query = (TestQuery) DefaultServiceContainer.getInstance().getService("querySnapshot");
        }

        @Override
        public Object execute(Object... role) {
            return query.querySnapshot((MutableSnapshotObject) role[0]);
        }

        @Override
        public String getName() {
            return "snapshotScenario";
        }

        @Override
        public String startTransaction() {
            return null;
        }

        @Override
        public void endTransaction(String id) {
        }
    }

    public static class ScenarioWithTransactionCall
            implements Scenario, SagaTransactionCallProvider, GeneratedServiceKindProvider {
        @Override
        public Object execute(Object... role) {
            return null;
        }

        @Override
        public String getName() {
            return "snapshotScenario";
        }

        @Override
        public String startTransaction() {
            return null;
        }

        @Override
        public void endTransaction(String id) {
        }

        @Override
        public List<String> getSagaTransactionCallServiceNames() {
            return List.of("reserveSnapshot");
        }

        @Override
        public GeneratedServiceKind getGeneratedServiceKind() {
            return GeneratedServiceKind.SCENARIO;
        }
    }

    public static class CurrentSnapshotScenario implements Scenario {
        private final Service saveCurrentOrder;

        public CurrentSnapshotScenario() {
            saveCurrentOrder = DefaultServiceContainer.getInstance().getService("saveCurrentOrder");
        }

        @Override
        public Object execute(Object... role) {
            SnapshotScenarioRequest request = (SnapshotScenarioRequest) role[0];
            DefaultTransactionManager.getInstance().execute(List.of(new IExecutor() {
                @Override
                public Service getService() {
                    return saveCurrentOrder;
                }

                @Override
                public Object[] getArguments() {
                    return new Object[] { request.account() };
                }

                @Override
                public void execute() {
                    saveCurrentOrder.execute(request.account());
                }
            }));
            return null;
        }

        @Override
        public String getName() {
            return "currentSnapshotScenario";
        }

        @Override
        public String startTransaction() {
            return null;
        }

        @Override
        public void endTransaction(String id) {
        }
    }

    public static class FailingCurrentSnapshotScenario implements Scenario {
        @Override
        public Object execute(Object... role) {
            throw new IllegalStateException("scenario failed");
        }

        @Override
        public String getName() {
            return "failingCurrentSnapshotScenario";
        }

        @Override
        public String startTransaction() {
            return null;
        }

        @Override
        public void endTransaction(String id) {
        }
    }

    public static class NestedCurrentSnapshotScenario implements Scenario {
        private final Service saveNestedCurrentOrder;

        public NestedCurrentSnapshotScenario() {
            saveNestedCurrentOrder = DefaultServiceContainer.getInstance().getService("saveNestedCurrentOrder");
        }

        @Override
        public Object execute(Object... role) {
            NestedSnapshotScenarioRequest request = (NestedSnapshotScenarioRequest) role[0];
            DefaultTransactionManager.getInstance().execute(List.of(new IExecutor() {
                @Override
                public Service getService() {
                    return saveNestedCurrentOrder;
                }

                @Override
                public Object[] getArguments() {
                    return new Object[] { request.account() };
                }

                @Override
                public void execute() {
                    saveNestedCurrentOrder.execute(request.account());
                }
            }));
            return null;
        }

        @Override
        public String getName() {
            return "nestedCurrentSnapshotScenario";
        }

        @Override
        public String startTransaction() {
            return null;
        }

        @Override
        public void endTransaction(String id) {
        }
    }


    public interface RemoteSnapshotQuery extends AtomicService {
        SnapshotObject queryRemote(SnapshotObject request);
    }

    public interface RemoteMutableSnapshotQuery extends AtomicService {
        MutableSnapshotObject queryRemote(MutableSnapshotObject request);
    }

    public interface RemoteSnapshotListQuery extends AtomicService {
        List<SnapshotObject> queryRemoteList(SnapshotObject request);
    }

    public interface RemoteSnapshotPairQuery extends AtomicService {
        SnapshotObject queryRemotePair(SnapshotObject left, SnapshotObject right);
    }


    public static class ScenarioDependingOnRemoteQuery implements Scenario {
        private final RemoteSnapshotQuery remoteQuery;

        public ScenarioDependingOnRemoteQuery() {
            remoteQuery = (RemoteSnapshotQuery) DefaultServiceContainer.getInstance()
                    .getService("remoteSnapshotQuery");
        }

        @Override
        public Object execute(Object... role) {
            return remoteQuery.queryRemote((SnapshotObject) role[0]);
        }

        @Override
        public String getName() {
            return "scenarioDependingOnRemoteQuery";
        }

        @Override
        public String startTransaction() {
            return null;
        }

        @Override
        public void endTransaction(String id) {
        }
    }

    public static class CurrentSnapshotService implements AtomicService, ObjectSnapshotRuleProvider {
        @Override
        public Object execute(Object... role) {
            return null;
        }

        @Override
        public String getName() {
            return "saveCurrentOrder";
        }

        @Override
        public TransactionMode getTransactionMode() {
            return TransactionMode.AT;
        }

        @Override
        public String getTransactionResourceId() {
            return "currentOrder";
        }

        @Override
        public TransactionParticipant getTransactionParticipant() {
            return TransactionParticipant.noop(getTransactionResourceId());
        }

        @Override
        public List<ObjectSnapshotRule> getObjectSnapshotRules() {
            return List.of(ObjectSnapshotRule.current("SnapshotObject", "id"));
        }
    }

    public static class QuantumAccountingService implements QuantumService, QuantumServiceMetadataProvider {
        @Override
        public Object execute(Object... role) {
            return null;
        }

        @Override
        public String getName() {
            return "reserveCredit";
        }

        @Override
        public String getTransactionResourceId() {
            return "creditAccounting";
        }

        @Override
        public List<String> getQuantumAttributeIds() {
            return List.of("CreditAccount.availableCredit", "OrderAmount.occupiedAmount");
        }
    }

    public static class NestedCurrentSnapshotService implements AtomicService, ObjectSnapshotRuleProvider {
        @Override
        public Object execute(Object... role) {
            return null;
        }

        @Override
        public String getName() {
            return "saveNestedCurrentOrder";
        }

        @Override
        public TransactionMode getTransactionMode() {
            return TransactionMode.AT;
        }

        @Override
        public String getTransactionResourceId() {
            return "nestedCurrentOrder";
        }

        @Override
        public TransactionParticipant getTransactionParticipant() {
            return TransactionParticipant.noop(getTransactionResourceId());
        }

        @Override
        public List<ObjectSnapshotRule> getObjectSnapshotRules() {
            return List.of(ObjectSnapshotRule.current("NestedSnapshotObject", "customer.id"));
        }
    }

    public static class PhysicalAtService implements AtomicService {
        @Override
        public Object execute(Object... role) {
            return null;
        }

        @Override
        public String getName() {
            return "saveCurrentOrder";
        }

        @Override
        public TransactionMode getTransactionMode() {
            return TransactionMode.AT;
        }

        @Override
        public String getTransactionResourceId() {
            return "currentOrder";
        }
    }

    public static class FailingPhysicalAtService extends PhysicalAtService {
        @Override
        public Object execute(Object... role) {
            throw new IllegalStateException("simulated physical AT failure");
        }

        @Override
        public String getName() {
            return "failCurrentOrder";
        }
    }

    public static class AppScopedPhysicalAtWithoutIdempotencyMetadata extends PhysicalAtService
            implements ScopeMetadataProvider, GeneratedServiceKindProvider {
        @Override
        public GeneratedServiceKind getGeneratedServiceKind() {
            return GeneratedServiceKind.ATOMIC_UPDATE;
        }

        @Override
        public boolean isLocalScope() {
            return true;
        }

        @Override
        public String getInputHeaderName() {
            return "baseIn";
        }

        @Override
        public String getOutputHeaderName() {
            return "baseOut";
        }

        @Override
        public boolean requiresPhysicalBackendBinding() {
            return true;
        }
    }

    public static class AppScopedPhysicalAtWithInvalidIdempotencyField
            extends AppScopedPhysicalAtWithoutIdempotencyMetadata {
        @Override
        public boolean requiresIdempotencyKey() {
            return true;
        }

        @Override
        public String getIdempotencyKeyFieldName() {
            return "traceId";
        }
    }

    public static class AppScopedPhysicalAtWithMissingHeaderRequest
            extends AppScopedPhysicalAtWithoutIdempotencyMetadata {
        public Object saveCurrentOrder(MissingHeaderRequest request) {
            return null;
        }

        @Override
        public boolean requiresIdempotencyKey() {
            return true;
        }

        @Override
        public String getIdempotencyKeyFieldName() {
            return "globalSerialNumber";
        }
    }

    public static class AppScopedPhysicalAtWithNumericIdempotencyHeader
            extends AppScopedPhysicalAtWithoutIdempotencyMetadata {
        public Object saveCurrentOrder(NumericHeaderRequest request) {
            return null;
        }

        @Override
        public boolean requiresIdempotencyKey() {
            return true;
        }

        @Override
        public String getIdempotencyKeyFieldName() {
            return "globalSerialNumber";
        }
    }

    public static class MissingHeaderRequest extends com.servpp.service.ngr.TestModel {
    public String value;
    public MissingHeaderRequest() { }
    public MissingHeaderRequest(String value) { this.value = value; }
    public String value() { return value; }

    }

    public static class NumericHeaderRequest extends com.servpp.service.ngr.TestModel {
    public NumericHeader appHeader;
    public NumericHeaderRequest() { }
    public NumericHeaderRequest(NumericHeader appHeader) { this.appHeader = appHeader; }
    public NumericHeader appHeader() { return appHeader; }

        public NumericHeader getAppHeader() {
            return appHeader;
        }
    }

    public static class NumericHeader extends com.servpp.service.ngr.TestModel {
    public Integer globalSerialNumber;
    public NumericHeader() { }
    public NumericHeader(Integer globalSerialNumber) { this.globalSerialNumber = globalSerialNumber; }
    public Integer globalSerialNumber() { return globalSerialNumber; }

        public Integer getGlobalSerialNumber() {
            return globalSerialNumber;
        }
    }

    public static class NonPhysicalAtService extends PhysicalAtService implements ScopeMetadataProvider {
        @Override
        public String getName() {
            return "localCheck";
        }

        @Override
        public String getTransactionResourceId() {
            return "localCheck";
        }

        @Override
        public boolean isLocalScope() {
            return true;
        }

        @Override
        public String getInputHeaderName() {
            return "baseIn";
        }

        @Override
        public String getOutputHeaderName() {
            return "baseOut";
        }

        @Override
        public boolean requiresPhysicalBackendBinding() {
            return false;
        }
    }

    public static class PhysicalSagaService extends PhysicalAtService {
        @Override
        public String getName() {
            return "submitSnapshotSaga";
        }

        @Override
        public TransactionMode getTransactionMode() {
            return TransactionMode.SAGA;
        }

        @Override
        public String getTransactionResourceId() {
            return getName();
        }
    }

    public static class PhysicalSagaWithSnapshotService extends PhysicalSagaService
            implements ObjectSnapshotRuleProvider {
        @Override
        public List<ObjectSnapshotRule> getObjectSnapshotRules() {
            return List.of(ObjectSnapshotRule.argument(0, "SnapshotObject", "id"));
        }
    }

    public static class TestQueryResponse extends com.servpp.service.ngr.TestModel {
        public MutableSnapshotObject snapshotObject;

        public TestQueryResponse snapshotObject(MutableSnapshotObject snapshotObject) {
            this.snapshotObject = snapshotObject;
            return this;
        }

        public TestQueryResponse missingObject(MutableSnapshotObject snapshotObject) {
            this.snapshotObject = snapshotObject;
            return this;
        }
    }

    public static class GoodsCollectionResponse extends com.servpp.service.ngr.TestModel {
        public AppDdlGoods[] goods;

        public GoodsCollectionResponse goods(AppDdlGoods[] goods) {
            this.goods = goods;
            return this;
        }
    }

    public static class InventoryCollectionResponse extends com.servpp.service.ngr.TestModel {
        public List<AppDdlInventory> inventory;

        public InventoryCollectionResponse inventory(List<AppDdlInventory> inventory) {
            this.inventory = inventory;
            return this;
        }
    }

    public static class IncompatibleQueryResponse {
        public IncompatibleQueryResponse snapshotObject(String value) {
            return this;
        }
    }


    public static class SagaTransactionTargetService extends ReleaseSnapshotService {
        @Override
        public String getName() {
            return "reserveSnapshot";
        }
    }

    public static class SagaTransactionTargetWithoutEvidenceService extends SagaTransactionTargetService {
        @Override
        public List<ObjectSnapshotRule> getObjectSnapshotRules() {
            return List.of(ObjectSnapshotRule.current("SnapshotObject", "id"));
        }
    }


    public static class ReleaseSnapshotService extends TestQueryService implements ObjectSnapshotRuleProvider {
        @Override
        public String getName() {
            return "releaseSnapshot";
        }

        @Override
        public TransactionMode getTransactionMode() {
            return TransactionMode.AT;
        }

        @Override
        public String getTransactionResourceId() {
            return "snapshotRelease";
        }

        @Override
        public List<ObjectSnapshotRule> getObjectSnapshotRules() {
            return List.of(ObjectSnapshotRule.argument(0, "SnapshotObject", "id"));
        }
    }

    public static class BoundRepositorySnapshotService extends ReleaseSnapshotService {
        @Override
        public List<ObjectSnapshotRule> getObjectSnapshotRules() {
            return List.of(ObjectSnapshotRule.argument(0, "SnapshotObject", "id",
                    ObjectSnapshotRule.Timing.AFTER_COMMIT, "objectStore"));
        }
    }

    public static class MissingRepositoryBindingSnapshotService extends ReleaseSnapshotService {
        @Override
        public List<ObjectSnapshotRule> getObjectSnapshotRules() {
            return List.of(ObjectSnapshotRule.argument(0, "SnapshotObject", "id",
                    ObjectSnapshotRule.Timing.AFTER_COMMIT, "missingStore"));
        }
    }

    public static class TransactionSnapshotOnlyService extends ReleaseSnapshotService {
        @Override
        public String getName() {
            return "transactionSnapshot";
        }

        @Override
        public List<ObjectSnapshotRule> getObjectSnapshotRules() {
            return List.of(ObjectSnapshotRule.transaction());
        }
    }

    public static class AggregateMemberSnapshotService extends ReleaseSnapshotService {
        @Override
        public String getName() {
            return "reserveCredit";
        }

        @Override
        public List<ObjectSnapshotRule> getObjectSnapshotRules() {
            return List.of(ObjectSnapshotRule.appDdlArgument(0, "CreditAccount",
                    "account.customer.id"));
        }
    }

    public static class InvalidObjectSnapshotArgumentService extends TestQueryService
            implements ObjectSnapshotRuleProvider {
        public TestQueryResponse reserveSnapshot(MutableSnapshotObject value) {
            return querySnapshot(value);
        }

        @Override
        public String getName() {
            return "reserveSnapshot";
        }

        @Override
        public TransactionMode getTransactionMode() {
            return TransactionMode.AT;
        }

        @Override
        public String getTransactionResourceId() {
            return "snapshotLedger";
        }

        @Override
        public List<ObjectSnapshotRule> getObjectSnapshotRules() {
            return List.of(
                    ObjectSnapshotRule.argument(1, "SnapshotObject", "id"),
                    ObjectSnapshotRule.argument(0, "SnapshotObject", "missingId"));
        }
    }

    public static class ReleaseSnapshotWithoutEvidenceService extends ReleaseSnapshotService {
        @Override
        public List<ObjectSnapshotRule> getObjectSnapshotRules() {
            return List.of(ObjectSnapshotRule.current("SnapshotObject", "id"));
        }
    }

    public static class ReleaseSnapshotBeforeOnlyEvidenceService extends ReleaseSnapshotService {
        @Override
        public List<ObjectSnapshotRule> getObjectSnapshotRules() {
            return List.of(ObjectSnapshotRule.argument(0, "SnapshotObject", "id",
                    ObjectSnapshotRule.Timing.BEFORE));
        }
    }

    public static class ReleaseSnapshotCommitOnlyEvidenceService extends ReleaseSnapshotService {
        @Override
        public List<ObjectSnapshotRule> getObjectSnapshotRules() {
            return List.of(ObjectSnapshotRule.argument(0, "SnapshotObject", "id",
                    ObjectSnapshotRule.Timing.COMMIT));
        }
    }

    public static class ReleaseSnapshotMismatchedEvidenceService extends ReleaseSnapshotService {
        @Override
        public List<ObjectSnapshotRule> getObjectSnapshotRules() {
            return List.of(ObjectSnapshotRule.argument(0, "OtherSnapshotObject", "id"));
        }
    }

    public static class ReleaseSnapshotWithWrongParameterService extends ReleaseSnapshotService {
        public TestQueryResponse releaseSnapshot(String value) {
            MutableSnapshotObject snapshot = new MutableSnapshotObject();
            snapshot.id = value;
            return querySnapshot(snapshot);
        }
    }

    public static class ReleaseSnapshotQueryKindService extends ReleaseSnapshotService
            implements GeneratedServiceKindProvider {
        @Override
        public GeneratedServiceKind getGeneratedServiceKind() {
            return GeneratedServiceKind.ATOMIC_QUERY;
        }
    }

    public static class NonLocalReleaseSnapshotService extends ReleaseSnapshotService
            implements ScopeMetadataProvider {
        @Override
        public boolean isLocalScope() {
            return false;
        }

        @Override
        public String getInputHeaderName() {
            return "remoteIn";
        }

        @Override
        public String getOutputHeaderName() {
            return "remoteOut";
        }
    }


    public static class AuditSnapshotService extends ReleaseSnapshotService {
        @Override
        public String getName() {
            return "auditSnapshot";
        }

        @Override
        public String getTransactionResourceId() {
            return "snapshotAudit";
        }
    }

    public static class NonTransactionalReleaseSnapshotService extends ReleaseSnapshotService {
        @Override
        public TransactionMode getTransactionMode() {
            return null;
        }

        @Override
        public String getTransactionResourceId() {
            return null;
        }
    }

    public static class TrySnapshotService extends TestQueryService {
        @Override
        public String getName() {
            return "trySnapshot";
        }

        @Override
        public TransactionMode getTransactionMode() {
            return TransactionMode.TCC;
        }

        @Override
        public String getTransactionResourceId() {
            return "snapshotTcc";
        }
    }


    public static class TccConfirmLifecycleService extends TestQueryService implements ObjectSnapshotRuleProvider {
        protected static final AtomicReference<String> lastLifecycle = new AtomicReference<>();

        @Override
        public String getName() {
            return "confirmLifecycle";
        }

        public TestQueryResponse confirmLifecycle(MutableSnapshotObject value) {
            lastLifecycle.set("confirm:" + value.id + ":" + value.name);
            return querySnapshot(value);
        }

        @Override
        public TransactionMode getTransactionMode() {
            return TransactionMode.TCC;
        }

        @Override
        public String getTransactionResourceId() {
            return "inventoryTcc";
        }

        @Override
        public List<ObjectSnapshotRule> getObjectSnapshotRules() {
            return List.of(ObjectSnapshotRule.argument(0, "SnapshotObject", "id"));
        }
    }

    public static class TccCancelLifecycleService extends TccConfirmLifecycleService {
        @Override
        public String getName() {
            return "cancelLifecycle";
        }

        public TestQueryResponse cancelLifecycle(MutableSnapshotObject value) {
            lastLifecycle.set("cancel:" + value.id + ":" + value.name);
            return querySnapshot(value);
        }
    }

    public static class TccConfirmWithBusinessMethodService extends TccConfirmLifecycleService {
        public TestQueryResponse confirmLifecycle(MutableSnapshotObject value) {
            return querySnapshot(value);
        }
    }


    public static class TccInventoryConfirmRecoveryService extends TccConfirmLifecycleService {
        @Override
        public String getName() {
            return "confirmInventoryRecovery";
        }

        public TestQueryResponse confirmInventoryRecovery(AppDdlInventory value) {
            return new TestQueryResponse();
        }

        @Override
        public List<ObjectSnapshotRule> getObjectSnapshotRules() {
            return List.of(ObjectSnapshotRule.argument(0, "Inventory", "goods.skuId"));
        }
    }

    public static class TccInventoryCancelRecoveryService extends TccInventoryConfirmRecoveryService {
        @Override
        public String getName() {
            return "cancelInventoryRecovery";
        }

        public TestQueryResponse cancelInventoryRecovery(AppDdlInventory value) {
            return new TestQueryResponse();
        }
    }

    public static class TccConfirmQueryKindLifecycleService extends TccConfirmLifecycleService
            implements GeneratedServiceKindProvider {
        @Override
        public GeneratedServiceKind getGeneratedServiceKind() {
            return GeneratedServiceKind.ATOMIC_QUERY;
        }
    }

    public static class TccCancelQueryKindLifecycleService extends TccCancelLifecycleService
            implements GeneratedServiceKindProvider {
        @Override
        public GeneratedServiceKind getGeneratedServiceKind() {
            return GeneratedServiceKind.ATOMIC_QUERY;
        }
    }

    public static class TccCancelWithWrongParameterService extends TccCancelLifecycleService {
        public TestQueryResponse cancelLifecycle(String value) {
            MutableSnapshotObject snapshot = new MutableSnapshotObject();
            snapshot.id = value;
            return querySnapshot(snapshot);
        }
    }

    public static class TccCancelWithoutSnapshotService extends TccCancelLifecycleService {
        @Override
        public List<ObjectSnapshotRule> getObjectSnapshotRules() {
            return List.of();
        }
    }


    public static class RecordingPhysicalBackendAdapter implements PhysicalBackendAdapter {
        private final List<String> events = new ArrayList<>();

        @Override
        public Set<String> backendNames() {
            return Set.of("seata");
        }

        @Override
        public String implementationType() {
            return "recording-seata";
        }

        @Override
        public void begin(PhysicalBackendAssignment assignment, TransactionContext context, Object[] arguments) {
            record("begin", assignment, arguments);
        }

        @Override
        public void beforeExecute(PhysicalBackendAssignment assignment, TransactionContext context,
                                  Object[] arguments) {
            record("beforeExecute", assignment, arguments);
        }

        @Override
        public void afterExecute(PhysicalBackendAssignment assignment, TransactionContext context,
                                 Object[] arguments) {
            record("afterExecute", assignment, arguments);
        }

        @Override
        public void commit(PhysicalBackendAssignment assignment, TransactionContext context, Object[] arguments) {
            record("commit", assignment, arguments);
        }

        private void record(String event, PhysicalBackendAssignment assignment, Object[] arguments) {
            events.add(event + ":" + assignment.serviceName()
                    + ":" + assignment.transactionKind()
                    + ":" + assignment.targetName()
                    + ":" + arguments.length);
        }
    }

    public static class HeaderRequest extends com.servpp.service.ngr.TestModel {
    public TestHeader appHeader;
    public HeaderRequest() { }
    public HeaderRequest(TestHeader appHeader) { this.appHeader = appHeader; }
    public TestHeader appHeader() { return appHeader; }

        public TestHeader getAppHeader() {
            return appHeader;
        }
    }

    public static class TestHeader extends com.servpp.service.ngr.TestModel {
    public String globalSerialNumber;
    public String messageId;
    public TestHeader() { }
    public TestHeader(String globalSerialNumber, String messageId) { this.globalSerialNumber = globalSerialNumber; this.messageId = messageId; }
    public String globalSerialNumber() { return globalSerialNumber; }
    public String messageId() { return messageId; }

        public String getGlobalSerialNumber() {
            return globalSerialNumber;
        }

        public String getMessageId() {
            return messageId;
        }
    }


}
