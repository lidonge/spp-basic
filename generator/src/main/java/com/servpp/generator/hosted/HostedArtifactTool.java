package com.servpp.generator.hosted;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.amount.PrefabArtifact;
import com.servpp.calc.CanonicalJson;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static com.servpp.calc.CalcTree.*;

/** Build-machine entry point for generating fixture sources and signing production archives. */
public final class HostedArtifactTool {
    private static final ObjectMapper JSON = new ObjectMapper();

    private HostedArtifactTool() { }

    public static void main(String[] args) throws Exception {
        if (args.length < 4) throw usage();
        String domain = args[1];
        Path artifacts = Path.of(args[2]);
        Path output = Path.of(args[3]);
        var calculations = calculations(artifacts);
        var prefabs = prefabs(artifacts);
        switch (args[0]) {
            case "source" -> {
                if (args.length != 4) throw usage();
                for (var calculation : calculations) {
                    var generated = HostedJavaGenerator.generate(domain, calculation.tree(), calculation.pool(), prefabs, calculation.sink());
                    generated.write(output);
                    Files.writeString(output.resolve(text(calculation.tree(), "name") + ".unit"), generated.className());
                }
            }
            case "escrow-source" -> {
                if (args.length != 4) throw usage();
                for (var calculation : calculations) {
                    var generated = EscrowV2WrapperGenerator.generate(domain, calculation.tree(),
                            calculation.pool(), prefabs, calculation.sink());
                    generated.calculation().write(output);
                    generated.wrapper().write(output);
                    String name = text(calculation.tree(), "name");
                    Files.writeString(output.resolve(name + ".unit"), generated.calculation().className());
                    Files.writeString(output.resolve(name + ".match-unit"), generated.wrapper().className());
                }
            }
            case "jar", "escrow-jar" -> {
                if (args.length != 9) throw usage();
                var signer = KeyFactory.getInstance("Ed25519").generatePrivate(
                        new PKCS8EncodedKeySpec(Files.readAllBytes(Path.of(args[7]))));
                List<Map<String, Object>> smoke = JSON.readValue(Path.of(args[8]).toFile(), new TypeReference<>() { });
                Path archive = output.toAbsolutePath();
                byte[] bytes = HostedJarBuilder.build(args[4], domain, calculations, prefabs, smoke, args[5], args[6],
                        Files.createDirectories(archive.getParent()), signer, args[0].equals("escrow-jar"));
                Files.write(archive, bytes);
                System.out.println(CanonicalJson.hash(bytes));
            }
            default -> throw usage();
        }
    }

    private static List<HostedJarBuilder.Calculation> calculations(Path artifacts) throws Exception {
        var result = new ArrayList<HostedJarBuilder.Calculation>();
        var pools = new TreeMap<String, Map<String, Object>>();
        for (var file : files(artifacts.resolve("pools"), ".pool")) {
            Map<String, Object> pool = JSON.readValue(file.toFile(), new TypeReference<>() { });
            pools.put(text(pool, "name") + "#" + CanonicalJson.hash(CanonicalJson.encode(pool)), pool);
        }
        for (var file : files(artifacts.resolve("calcs"), ".calc")) {
            Map<String, Object> tree = JSON.readValue(file.toFile(), new TypeReference<>() { });
            var ref = map(tree, "pool");
            var pool = pools.get(text(ref, "name") + "#" + text(ref, "schemaHash"));
            if (pool == null) throw new IllegalArgumentException("No checked pool for " + file.getFileName());
            var sinkFile = artifacts.resolve("sinks").resolve(text(pool, "name") + ".json");
            Map<String, Object> sink = Files.isRegularFile(sinkFile)
                    ? JSON.readValue(sinkFile.toFile(), new TypeReference<>() { }) : Map.of();
            result.add(new HostedJarBuilder.Calculation(tree, pool, sink));
        }
        return result;
    }

    private static Map<String, PrefabArtifact> prefabs(Path artifacts) throws Exception {
        var prefabs = new TreeMap<String, PrefabArtifact>();
        var directory = artifacts.resolve("prefabs");
        if (!Files.isDirectory(directory)) return prefabs;
        for (var file : files(directory, ".prefab")) {
            var prefab = PrefabArtifact.parse(Files.readString(file));
            if (prefabs.putIfAbsent(prefab.name(), prefab) != null)
                throw new IllegalArgumentException("Duplicate prefab " + prefab.name());
        }
        return prefabs;
    }

    private static List<Path> files(Path directory, String suffix) throws java.io.IOException {
        try (var files = Files.list(directory)) {
            return files.filter(file -> file.getFileName().toString().endsWith(suffix)).sorted().toList();
        }
    }

    private static IllegalArgumentException usage() {
        return new IllegalArgumentException("""
                source <domain> <artifact-directory> <output-source-directory>
                escrow-source <domain> <artifact-directory> <output-source-directory>
                jar <domain> <artifact-directory> <output-jar> <service> <generator-revision> <spi-classpath> <private-key-der> <smoke-json>
                escrow-jar <domain> <artifact-directory> <output-jar> <service> <generator-revision> <spi-classpath> <private-key-der> <smoke-json>
                """);
    }
}
