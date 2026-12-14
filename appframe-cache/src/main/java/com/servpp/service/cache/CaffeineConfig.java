package com.servpp.service.cache;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * The native configuration of the Caffeine adapter, found when the component loads (A-400): the system property
 * {@code caffeine.spec}, else the file named by {@code caffeine.config}, else {@code caffeine.properties} on the
 * classpath. All carry the one key {@code spec}, Caffeine's own {@code CaffeineSpec} syntax. Without any of them the
 * adapter keeps 10,000 rows for ten minutes.
 */
final class CaffeineConfig {
    static final String DEFAULT_SPEC = "maximumSize=10000,expireAfterWrite=10m";

    private CaffeineConfig() { }

    static String spec() {
        String direct = System.getProperty("caffeine.spec");
        if (direct != null && !direct.isBlank()) return direct.trim();
        var properties = new Properties();
        try {
            String file = System.getProperty("caffeine.config");
            if (file != null && !file.isBlank()) try (InputStream in = Files.newInputStream(Path.of(file))) { properties.load(in); }
            else try (InputStream in = CaffeineConfig.class.getClassLoader().getResourceAsStream("caffeine.properties")) {
                if (in != null) properties.load(in);
            }
        } catch (IOException failure) { throw new IllegalStateException("Cannot read the Caffeine configuration", failure); }
        return properties.getProperty("spec", DEFAULT_SPEC).trim();
    }
}
