package com.servpp.generator.hosted;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.calc.CanonicalJson;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.app.expr.HostedPushJava;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.servpp.calc.CalcTree.*;

/** Packages compiled push groups using the existing signed hosted-jar format. */
public final class HostedPushPublisher {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() { };
    private static final TypeReference<List<Map<String, Object>>> OBJECTS = new TypeReference<>() { };
    private static final String MANIFEST = "META-INF/spp-hosted/manifest.json";
    private static final String SIGNATURE = "META-INF/spp-hosted/manifest.sig";
    private static final LocalDateTime ZIP_EPOCH = LocalDateTime.of(1980, 1, 1, 0, 0);

    private HostedPushPublisher() { }

    public static void writeSources(SppDomain domain, Map<String, Object> projection, Path directory) throws IOException {
        var groups = new java.util.ArrayList<Map<String, Object>>();
        for (var group : map(projection, "groups").entrySet()) {
            var source = HostedPushJava.generate(domain, group.getKey(), map(group.getValue()));
            var file = directory.resolve("src").resolve(source.className().replace('.', '/') + ".java");
            Files.createDirectories(file.getParent());
            Files.writeString(file, source.java());
            groups.add(object("name", group.getKey(), "class", source.className(), "sequenceDomain", domain.getName()));
        }
        Files.write(directory.resolve("push-groups.json"), CanonicalJson.encode(projection));
        Files.write(directory.resolve("group-entrypoints.json"), CanonicalJson.encode(groups));
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 8) throw new IllegalArgumentException(
                "Expected <service> <generator-revision> <push-groups.json> <classes-dir> "
                        + "<group-entrypoints.json> <smoke.json> <private-key.der> <output.jar>");
        var projection = JSON.readValue(Path.of(args[2]).toFile(), OBJECT);
        var groups = JSON.readValue(Path.of(args[4]).toFile(), OBJECTS);
        var smoke = JSON.readValue(Path.of(args[5]).toFile(), OBJECTS);
        var signer = KeyFactory.getInstance("Ed25519").generatePrivate(
                new PKCS8EncodedKeySpec(Files.readAllBytes(Path.of(args[6]))));
        byte[] archive = build(args[0], args[1], projection, Path.of(args[3]), groups, smoke, signer);
        Files.write(Path.of(args[7]), archive);
        System.out.println(CanonicalJson.hash(archive));
    }

    public static byte[] build(String service, String generatorRevision, Map<String, Object> projection,
                               Path classes, List<Map<String, Object>> groupEntries, List<Map<String, Object>> smoke,
                               PrivateKey signer) throws IOException, GeneralSecurityException {
        var groups = new TreeMap<String, Map<String, Object>>();
        for (var group : groupEntries) {
            if (groups.putIfAbsent(text(group, "name"), group) != null)
                throw new IllegalArgumentException("Duplicate push group");
        }
        if (groups.isEmpty() || !groups.keySet().equals(map(projection, "groups").keySet()) || smoke.isEmpty())
            throw new IllegalArgumentException("Push release requires entry points and smoke vectors for its projection");

        var entries = new TreeMap<String, byte[]>();
        try (var files = Files.walk(classes)) {
            for (var file : files.filter(path -> Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)).toList()) {
                String name = classes.relativize(file).toString().replace(java.io.File.separatorChar, '/');
                if (!name.startsWith("spp/gen/") || !name.endsWith(".class"))
                    throw new IllegalArgumentException("Expected only compiled hosted classes in the class directory");
                entries.put(name, Files.readAllBytes(file));
            }
        }
        for (var group : groups.values()) {
            if (!entries.containsKey(text(group, "class").replace('.', '/') + ".class"))
                throw new IllegalArgumentException("Missing compiled push group " + text(group, "name"));
        }
        entries.put("push-groups.json", CanonicalJson.encode(projection));
        var hashes = new TreeMap<String, String>();
        entries.forEach((path, bytes) -> hashes.put(path, CanonicalJson.hash(bytes)));

        byte[] manifest = CanonicalJson.encode(object("format", "spp-hosted-jar/1", "spi", 1, "pushSpi", 1,
                "generator", generatorRevision, "jdk", Runtime.version().toString(), "service", service,
                "domain", text(projection, "domain"), "entries", hashes, "pools", List.of(), "prefabs", Map.of(),
                "units", List.of(), "pushGroups", List.copyOf(groups.values()), "pushSmoke", smoke));
        var signature = Signature.getInstance("Ed25519");
        signature.initSign(signer);
        signature.update(manifest);
        entries.put(MANIFEST, manifest);
        entries.put(SIGNATURE, signature.sign());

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
    }
}
