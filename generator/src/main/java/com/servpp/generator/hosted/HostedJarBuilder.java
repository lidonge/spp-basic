package com.servpp.generator.hosted;

import com.servpp.calc.CanonicalJson;
import com.servpp.amount.PrefabArtifact;

import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.Signature;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.servpp.calc.CalcTree.*;

/** Publish-side compiler and reproducible archive writer for hosted units. */
public final class HostedJarBuilder {
    private static final int GENERIC_SPI_VERSION = 2;
    private static final int SINK_SPI_VERSION = 3;
    private static final String MANIFEST = "META-INF/spp-hosted/manifest.json";
    private static final LocalDateTime ZIP_EPOCH = LocalDateTime.of(1980, 1, 1, 0, 0);

    public record Calculation(Map<String, Object> tree, Map<String, Object> pool, Map<String, Object> sink) {
        public Calculation(Map<String, Object> tree, Map<String, Object> pool) {
            this(tree, pool, Map.of());
        }
    }

    private HostedJarBuilder() { }

    public static byte[] build(String service, String domain, List<Calculation> calculations,
                               Map<String, PrefabArtifact> artifacts, List<Map<String, Object>> smoke,
                               String generatorRevision,
                               String spiClasspath, Path work, PrivateKey signer) throws IOException, GeneralSecurityException {
        return build(service, domain, calculations, artifacts, smoke, generatorRevision, spiClasspath, work, signer, false);
    }

    public static byte[] build(String service, String domain, List<Calculation> calculations,
                               Map<String, PrefabArtifact> artifacts, List<Map<String, Object>> smoke,
                               String generatorRevision, String spiClasspath, Path work, PrivateKey signer,
                               boolean escrow) throws IOException, GeneralSecurityException {
        var input = Files.createTempDirectory(work, "hosted-javac-");
        try {
            var sources = input.resolve("src");
            var classes = Files.createDirectory(input.resolve("classes"));
            var entries = new TreeMap<String, byte[]>();
            var units = new TreeMap<String, Object>();
            var pools = new TreeMap<String, Object>();
            var sinks = new TreeMap<String, Map<String, Object>>();
            var prefabs = new TreeMap<String, Object>();
            var compilerArgs = new ArrayList<>(List.of("--release", "25", "-g:none", "-proc:none",
                    "-encoding", "UTF-8", "-classpath", spiClasspath, "-d", classes.toString()));
            for (var calculation : calculations) {
                var tree = calculation.tree();
                var pool = calculation.pool();
                var match = escrow ? EscrowV2WrapperGenerator.generate(domain, tree, pool, artifacts, calculation.sink()) : null;
                var unit = match == null ? HostedJavaGenerator.generate(domain, tree, pool, artifacts, calculation.sink())
                        : match.calculation();
                var calcBytes = CanonicalJson.encode(tree);
                var poolBytes = CanonicalJson.encode(pool);
                String calcHash = CanonicalJson.hash(calcBytes);
                String poolHash = CanonicalJson.hash(poolBytes);
                String calcName = text(tree, "name");
                String poolName = text(pool, "name");
                compilerArgs.add(unit.write(sources).toString());
                entries.put("calcs/" + calcHash + ".calc", calcBytes);
                entries.put("pools/" + poolHash + ".pool", poolBytes);
                var previousSink = sinks.putIfAbsent(poolHash, calculation.sink());
                if (previousSink != null && !previousSink.equals(calculation.sink()))
                    throw new IllegalArgumentException("Conflicting sink bindings for " + poolName);
                if (!calculation.sink().isEmpty())
                    entries.put("sinks/" + poolHash + ".json", CanonicalJson.encode(calculation.sink()));
                var descriptor = object("calc", calcName, "calcHash", calcHash, "class", unit.className());
                if (match != null) {
                    compilerArgs.add(match.wrapper().write(sources).toString());
                    descriptor.put("matchClass", match.wrapper().className());
                }
                if (units.putIfAbsent(calcName + "#" + calcHash, descriptor) != null)
                    throw new IllegalArgumentException("Duplicate calculation " + calcName);
                pools.putIfAbsent(poolName + "#" + poolHash, object("name", poolName, "schemaHash", poolHash,
                        "class", unit.className() + "$Schema"));
                map(tree, "prefabs").forEach((name, hash) -> {
                    Object previous = prefabs.putIfAbsent(name, hash);
                    if (previous != null && !previous.equals(hash))
                        throw new IllegalArgumentException("Conflicting prefab versions " + name);
                });
            }
            for (var entry : prefabs.entrySet()) {
                var prefab = artifacts.get(entry.getKey());
                if (prefab == null || !entry.getKey().equals(prefab.name()) || !entry.getValue().equals(prefab.hash()))
                    throw new IllegalArgumentException("Missing or mismatched prefab " + entry.getKey());
                entries.put("prefabs/" + prefab.hash() + ".prefab",
                        prefab.canonicalText().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            if (units.isEmpty()) throw new IllegalArgumentException("No hosted calculations");
            if (smoke.isEmpty()) throw new IllegalArgumentException("Hosted archive requires oracle smoke vectors");
            var compiler = ToolProvider.getSystemJavaCompiler();
            if (compiler == null) throw new IllegalStateException("Hosted publishing requires JDK 25");
            var diagnostics = new ByteArrayOutputStream();
            if (compiler.run(null, diagnostics, diagnostics, compilerArgs.toArray(String[]::new)) != 0)
                throw new IOException("Hosted javac failed\n" + diagnostics.toString(java.nio.charset.StandardCharsets.UTF_8));
            try (var files = Files.walk(classes)) {
                for (var file : files.filter(Files::isRegularFile).toList())
                    entries.put(classes.relativize(file).toString().replace(java.io.File.separatorChar, '/'),
                            Files.readAllBytes(file));
            }
            var hashes = new TreeMap<String, String>();
            entries.forEach((path, bytes) -> hashes.put(path, CanonicalJson.hash(bytes)));
            int spi = sinks.values().stream().anyMatch(sink -> !sink.isEmpty()) ? SINK_SPI_VERSION : GENERIC_SPI_VERSION;
            var descriptor = object("format", "spp-hosted-jar/1", "spi", spi,
                    "generator", generatorRevision, "jdk", Runtime.version().toString(),
                    "service", service, "domain", domain, "units", List.copyOf(units.values()),
                    "pools", List.copyOf(pools.values()), "prefabs", prefabs, "entries", hashes, "smoke", smoke);
            if (escrow) descriptor.put("matchSpi", 2);
            byte[] manifest = CanonicalJson.encode(descriptor);
            var signature = Signature.getInstance("Ed25519");
            signature.initSign(signer);
            signature.update(manifest);
            entries.put(MANIFEST, manifest);
            entries.put("META-INF/spp-hosted/manifest.sig", signature.sign());

            var bytes = new ByteArrayOutputStream();
            try (var zip = new ZipOutputStream(bytes)) {
                for (var entry : entries.entrySet()) {
                    var item = new ZipEntry(entry.getKey());
                    item.setTimeLocal(ZIP_EPOCH);
                    zip.putNextEntry(item);
                    zip.write(entry.getValue());
                    zip.closeEntry();
                }
            }
            return bytes.toByteArray();
        } finally {
            try (var paths = Files.walk(input)) {
                for (var path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }
}
