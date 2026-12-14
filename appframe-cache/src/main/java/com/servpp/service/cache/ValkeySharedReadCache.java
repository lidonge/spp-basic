package com.servpp.service.cache;

import com.servpp.service.repository.SharedReadCache;
import com.servpp.service.repository.TableOps;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.SetArgs;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.codec.RedisCodec;
import io.lettuce.core.codec.StringCodec;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * APP key {@code readCache: valkey}: rows shared by every process that uses the same Valkey (BSD-3-Clause; any
 * Redis-compatible server speaks the same protocol), through the Lettuce client (Apache-2.0).
 *
 * <p>Each table has an epoch counter in the server; a row is stored under {@code prefix + table + ":" + epoch + ":" +
 * key} with the time-to-live of the configuration. A lookup is one round trip (a script returns the epoch and the row
 * together), a store is one command, an invalidation advances the epoch. If the server forgets the counter (eviction,
 * flush) the next one starts from the clock in microseconds, which is above every epoch it ever had.
 */
public final class ValkeySharedReadCache implements SharedReadCache {
    private static final RedisCodec<String, byte[]> CODEC = RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE);
    /** KEYS[1] epoch key; ARGV[1] entry key prefix ("...:table:"), ARGV[2] encoded row key, ARGV[3] initial epoch. */
    private static final String LOOKUP = """
            local e = redis.call('GET', KEYS[1])
            if not e then redis.call('SET', KEYS[1], ARGV[3], 'NX'); e = redis.call('GET', KEYS[1]) end
            return {e, redis.call('GET', ARGV[1] .. e .. ':' .. ARGV[2])}
            """;
    /** KEYS[1] epoch key; ARGV[1] initial epoch. */
    private static final String ADVANCE = """
            if redis.call('EXISTS', KEYS[1]) == 1 then return redis.call('INCR', KEYS[1]) end
            redis.call('SET', KEYS[1], ARGV[1]); return redis.call('INCR', KEYS[1])
            """;

    private final ValkeyConfig config;
    private final RedisClient client;
    private final StatefulRedisConnection<String, byte[]> connection;

    public ValkeySharedReadCache() { this(ValkeyConfig.load()); }

    ValkeySharedReadCache(ValkeyConfig config) {
        this.config = config;
        client = RedisClient.create(RedisURI.create(config.uri()));
        connection = client.connect(CODEC);
    }

    @Override public String name() { return "valkey"; }

    private String epochKey(String table) { return config.prefix() + table + ":epoch"; }

    private static String initial() { return Long.toString(System.currentTimeMillis() * 1000); }

    private static String keyText(List<?> key) {
        var text = new StringBuilder();
        for (Object part : key) text.append(part).append('\u0001');
        return text.toString();
    }

    private static byte[] bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }

    @Override public Lookup lookup(String table, List<?> key) {
        List<Object> reply = connection.sync().eval(LOOKUP, ScriptOutputType.MULTI, new String[]{epochKey(table)},
                bytes(config.prefix() + table + ":"), bytes(keyText(key)), bytes(initial()));
        long epoch = Long.parseLong(new String((byte[]) reply.get(0), StandardCharsets.UTF_8));
        byte[] stored = reply.size() > 1 ? (byte[]) reply.get(1) : null;
        return new Lookup(epoch, stored == null ? null : RowCodec.decode(stored));
    }

    @Override public void put(String table, long epoch, List<?> key, TableOps.Row row) {
        connection.sync().set(config.prefix() + table + ":" + epoch + ":" + keyText(key), RowCodec.encode(row),
                SetArgs.Builder.px(config.ttl().toMillis()));
    }

    @Override public void invalidate(String table) {
        connection.sync().eval(ADVANCE, ScriptOutputType.INTEGER, new String[]{epochKey(table)}, bytes(initial()));
    }

    /** Closes the connection (tests, shutdown hooks). */
    public void close() { connection.close(); client.shutdown(); }
}
