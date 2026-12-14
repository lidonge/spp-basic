package com.servpp.service.cache;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;

/**
 * The native configuration of the Valkey adapter, found when the component loads (A-400): the file named by the
 * system property {@code valkey.config}, else {@code valkey.properties} on the classpath; the system properties
 * {@code valkey.uri}, {@code valkey.ttl} and {@code valkey.prefix} override single keys. {@code uri} is a Lettuce
 * {@code RedisURI} ({@code redis://host:6379/0}, {@code rediss://} for TLS, credentials in the URI), {@code ttl} an
 * ISO-8601 duration (default {@code PT10M}), {@code prefix} the key prefix (default {@code spp:rc:}). Memory limit and
 * eviction policy are the server's own settings, not the adapter's.
 */
record ValkeyConfig(String uri, Duration ttl, String prefix) {
    static ValkeyConfig load() {
        var properties = new Properties();
        try {
            String file = System.getProperty("valkey.config");
            if (file != null && !file.isBlank()) try (InputStream in = Files.newInputStream(Path.of(file))) { properties.load(in); }
            else try (InputStream in = ValkeyConfig.class.getClassLoader().getResourceAsStream("valkey.properties")) {
                if (in != null) properties.load(in);
            }
        } catch (IOException failure) { throw new IllegalStateException("Cannot read the Valkey configuration", failure); }
        String uri = System.getProperty("valkey.uri", properties.getProperty("uri", "redis://localhost:6379")).trim();
        String ttl = System.getProperty("valkey.ttl", properties.getProperty("ttl", "PT10M")).trim();
        String prefix = System.getProperty("valkey.prefix", properties.getProperty("prefix", "spp:rc:")).trim();
        return new ValkeyConfig(uri, Duration.parse(ttl), prefix);
    }
}
