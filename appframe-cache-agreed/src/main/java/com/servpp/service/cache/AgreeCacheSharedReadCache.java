package com.servpp.service.cache;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.servpp.agreecache.api.ICacheData;
import com.servpp.agreecache.api.ICompositeKey;
import com.servpp.agreecache.api.IVirtualCenterInClient;
import com.servpp.agreecache.center.DefaultCenter;
import com.servpp.agreecache.client.ClientCache;
import com.servpp.agreecache.client.ClientCaches;
import com.servpp.agreecache.client.IClient;
import com.servpp.agreecache.client.ServiceCallException;
import com.servpp.agreecache.store.SimplePhysicalCenter;
import com.servpp.agreecache.valkey.ICacheDataCodec;
import com.servpp.agreecache.valkey.ValkeyClientConnection;
import com.servpp.agreecache.valkey.ValkeyPhysicalCenter;
import com.servpp.agreecache.valkey.ValkeyTransport;
import com.servpp.service.repository.SharedReadCache;
import com.servpp.service.repository.TableOps;
import io.lettuce.core.RedisClient;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/** APP key {@code consistency: agreed} over a Caffeine near cache and one AgreeCache key per table. */
public final class AgreeCacheSharedReadCache implements SharedReadCache.Agreed {
    private static final System.Logger LOG = System.getLogger(AgreeCacheSharedReadCache.class.getName());

    private record Snapshot(Map<String, TableOps.Row> rows) implements ICacheData {
        @Override public Object getValue() { return rows; }

        static Snapshot of(List<TableOps.Row> rows) {
            var index = new LinkedHashMap<String, TableOps.Row>();
            for (var row : rows) index.put(row.id(), row);
            return new Snapshot(Map.copyOf(index));
        }
    }

    private static final ICacheDataCodec CODEC = new ICacheDataCodec() {
        @Override public String encode(ICacheData data) {
            return Base64.getEncoder().encodeToString(RowCodec.encodeSnapshot(((Snapshot) data).rows().values()));
        }

        @Override public ICacheData decode(String encoded) {
            return new Snapshot(RowCodec.decodeSnapshot(Base64.getDecoder().decode(encoded)));
        }
    };

    private record Node(DefaultCenter center, ClientCache cache) {
        void leave() { cache.getClient().onStopping(); }
    }

    private volatile Node node;

    public AgreeCacheSharedReadCache() { }

    AgreeCacheSharedReadCache(DefaultCenter center, IVirtualCenterInClient connection, String clientName) {
        node = new Node(center, client(connection, clientName));
    }

    @Override public String name() { return "agreed"; }

    @Override public Map<String, TableOps.Row> snapshot(String table, Supplier<List<TableOps.Row>> load) {
        try {
            return ((Snapshot) node().cache().getAndPutIfDirty(ICompositeKey.of(table),
                    () -> Snapshot.of(load.get()))).rows();
        } catch (ServiceCallException failure) {
            throw new IllegalStateException("Agreed cache could not read table " + table, failure);
        }
    }

    @Override public void invalidate(String table) {
        node().center().onCacheChanged(table).whenComplete((ignored, failure) -> {
            if (failure != null) LOG.log(System.Logger.Level.ERROR,
                    "Agreed cache switch did not complete for " + table, failure);
        });
    }

    private Node node() {
        var current = node;
        if (current != null) return current;
        synchronized (this) {
            if (node == null) node = open();
            return node;
        }
    }

    private static ClientCache client(IVirtualCenterInClient connection, String clientName) {
        var physical = ClientCaches.caffeine(Caffeine.from(CaffeineConfig.spec()).build());
        return new ClientCache(physical).setClient(new IClient() {
            @Override public String getName() { return clientName; }
            @Override public IVirtualCenterInClient getClientRegister() { return connection; }
        });
    }

    private static Node open() {
        String uri = System.getProperty("agreecache.uri", "").strip();
        String prefix = System.getProperty("agreecache.clientName", "spp");
        if (prefix.isBlank() || prefix.indexOf('\u001f') >= 0)
            throw new IllegalArgumentException("agreecache.clientName must be a nonempty Valkey member name prefix");
        String clientName = prefix + "-" + UUID.randomUUID();
        if (uri.isEmpty()) {
            var center = new DefaultCenter(new SimplePhysicalCenter());
            var local = new Node(center, client(center, clientName));
            registerShutdown(() -> { local.leave(); center.close(); });
            return local;
        }

        String namespace = System.getProperty("agreecache.namespace", "").strip();
        if (namespace.isEmpty())
            throw new IllegalArgumentException("agreecache.namespace is required when agreecache.uri is set");
        var redis = RedisClient.create(uri);
        try {
            var store = new ValkeyPhysicalCenter(redis.connect(), namespace, CODEC);
            var transport = new ValkeyTransport.CenterSide(redis, namespace);
            var connection = new ValkeyClientConnection(redis, namespace, store);
            var cache = client(connection, clientName);
            var center = new DefaultCenter(store).setProxyFactory(transport::proxy);
            var remote = new Node(center, cache);
            registerShutdown(() -> {
                try { remote.leave(); }
                finally {
                    center.close();
                    redis.shutdown();
                }
            });
            LOG.log(System.Logger.Level.INFO, "AgreeCache member {0} uses namespace {1}", clientName, namespace);
            return remote;
        } catch (RuntimeException failure) {
            redis.shutdown();
            throw failure;
        }
    }

    private static void registerShutdown(Runnable shutdown) {
        Runtime.getRuntime().addShutdownHook(new Thread(shutdown, "spp-agreecache-shutdown"));
    }
}
