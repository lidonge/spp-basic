package com.servpp.service.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.CaffeineSpec;
import com.servpp.service.repository.SharedReadCache;
import com.servpp.service.repository.TableOps;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * APP key {@code readCache: caffeine}: rows kept in this process by Caffeine (Apache-2.0).
 *
 * <p>Caffeine's own configuration is a {@link CaffeineSpec} string ({@code maximumSize=10000,expireAfterWrite=10m}),
 * read from {@link CaffeineConfig}. The cache lives in this process: another process that writes the same table
 * cannot invalidate it, so a deployment with more than one process either accepts the time-to-live of the spec as
 * the staleness bound or uses {@code valkey}.
 */
public final class CaffeineSharedReadCache implements SharedReadCache.QueryResults {
    private record Entry(String table, long epoch, List<?> key, boolean query) { }

    private final ConcurrentHashMap<String, AtomicLong> epochs = new ConcurrentHashMap<>();
    private final Cache<Entry, List<TableOps.Row>> rows;

    public CaffeineSharedReadCache() { this(CaffeineConfig.spec()); }

    CaffeineSharedReadCache(String spec) { rows = Caffeine.from(CaffeineSpec.parse(spec)).build(); }

    @Override public String name() { return "caffeine"; }

    private AtomicLong epoch(String table) { return epochs.computeIfAbsent(table, t -> new AtomicLong()); }

    @Override public Lookup lookup(String table, List<?> key) {
        long epoch = epoch(table).get();
        var result = rows.getIfPresent(new Entry(table, epoch, key, false));
        return new Lookup(epoch, result == null ? null : result.getFirst());
    }

    @Override public void put(String table, long epoch, List<?> key, TableOps.Row row) {
        rows.put(new Entry(table, epoch, List.copyOf(key), false), List.of(row));
    }

    @Override public QueryLookup lookupQuery(String table, List<?> key) {
        long epoch = epoch(table).get();
        return new QueryLookup(epoch, rows.getIfPresent(new Entry(table, epoch, key, true)));
    }

    @Override public void putQuery(String table, long epoch, List<?> key, List<TableOps.Row> result) {
        rows.put(new Entry(table, epoch, List.copyOf(key), true), List.copyOf(result));
    }

    @Override public void invalidate(String table) { epoch(table).incrementAndGet(); }
}
