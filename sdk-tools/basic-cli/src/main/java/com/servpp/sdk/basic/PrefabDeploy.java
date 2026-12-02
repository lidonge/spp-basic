package com.servpp.sdk.basic;

import com.servpp.amount.AmountException;
import com.servpp.amount.PrefabArtifact;
import com.servpp.sdk.CompilationException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.stream.Stream;

/**
 * {@code spp-basic prefab deploy --url URL [--token-file FILE] [--insecure] [generate options]}: compiles the SPP
 * sources (the {@code generate} step, which verifies every {@code prefab} declaration), then posts each generated
 * artifact to QService {@code POST /prefab}. Deployment is idempotent by content hash: QService answers 200 for an
 * artifact it already holds. It answers 409 when the declared hash is not the hash of the content and 400 for an
 * artifact that is not valid; either fails the command. https is required unless {@code --insecure} (development).
 */
final class PrefabDeploy {
    private PrefabDeploy() { }

    static Map<String, Object> run(String[] arguments) throws Exception {
        if (arguments.length < 2 || !arguments[1].equals("deploy")) throw invalid("Use: prefab deploy --url URL [options].");
        String url = null, tokenFile = null, output = "target/spp-basic";
        boolean insecure = false;
        var generate = new ArrayList<String>(List.of("generate"));
        for (int i = 2; i < arguments.length; i++) {
            String option = arguments[i];
            if (option.equals("--insecure")) { insecure = true; continue; }
            if (i + 1 == arguments.length || arguments[i + 1].startsWith("--")) throw invalid("Unknown, duplicate option or missing value.");
            String value = arguments[++i];
            switch (option) {
                case "--url" -> { if (url != null) throw invalid("Duplicate --url."); url = value; }
                case "--token-file" -> { if (tokenFile != null) throw invalid("Duplicate --token-file."); tokenFile = value; }
                case "--source", "--output", "--package", "--profile", "--environment", "--timeout-seconds" -> {
                    if (option.equals("--output")) output = value;
                    generate.add(option); generate.add(value);
                }
                default -> throw invalid("Unknown, duplicate option or missing value.");
            }
        }
        if (url == null) throw invalid("--url is required.");
        URI base = URI.create(url.endsWith("/") ? url.substring(0, url.length() - 1) : url);
        if (base.getScheme() == null || !Set.of("http", "https").contains(base.getScheme()))
            throw invalid("--url must be an http(s) URL.");
        if (!insecure && !base.getScheme().equals("https"))
            throw invalid("An https:// QService URL is required unless --insecure is set (development only).");
        if (insecure && tokenFile != null) throw invalid("--insecure excludes a token.");
        String token = tokenFile == null ? null : Files.readString(Path.of(tokenFile), StandardCharsets.UTF_8).trim();

        Main.run(generate.toArray(String[]::new));
        List<PrefabArtifact> artifacts = collect(Path.of(output).resolve("src/main/resources/META-INF/spp"));
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        var results = new ArrayList<Map<String, Object>>();
        boolean failed = false;
        for (PrefabArtifact artifact : artifacts) {
            var request = HttpRequest.newBuilder(URI.create(base + "/prefab")).timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(artifact.deploymentJson(), StandardCharsets.UTF_8));
            if (token != null) request.header("Authorization", "Bearer " + token);
            var entry = new LinkedHashMap<String, Object>();
            entry.put("name", artifact.name());
            entry.put("hash", artifact.hash());
            try {
                var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                int status = response.statusCode();
                entry.put("status", status);
                entry.put("outcome", status == 200 ? "deployed" : status == 409 ? "hash-mismatch" : status == 400 ? "invalid" : "failed");
                if (status != 200) { entry.put("detail", response.body()); failed = true; }
            } catch (java.io.IOException unreachable) {
                entry.put("outcome", "unreachable");
                entry.put("detail", Objects.toString(unreachable.getMessage(), unreachable.getClass().getSimpleName()));
                failed = true;
            }
            results.add(entry);
        }
        if (failed) throw new CompilationException("PREFAB_DEPLOY_FAILED", "Prefab deployment failed: " + results);
        return new LinkedHashMap<>(Map.of("prefabs", results, "count", results.size()));
    }

    /** Reads (and re-verifies) every generated {@code prefabs/*.prefab}; a tampered text or hash is refused. */
    static List<PrefabArtifact> collect(Path domains) throws Exception {
        var artifacts = new ArrayList<PrefabArtifact>();
        if (!Files.isDirectory(domains)) return artifacts;
        try (Stream<Path> files = Files.walk(domains)) {
            for (Path file : files.filter(f -> f.getParent() != null && f.getParent().getFileName().toString().equals("prefabs") && f.toString().endsWith(".prefab")).sorted().toList()) {
                try {
                    artifacts.add(PrefabArtifact.parse(Files.readString(file, StandardCharsets.UTF_8)));
                } catch (AmountException invalid) {
                    throw new CompilationException("PREFAB_ARTIFACT_INVALID", file + ": " + invalid.getMessage());
                }
            }
        }
        return artifacts;
    }

    private static CompilationException invalid(String message) { return new CompilationException("INVALID_ARGUMENT", message); }
}
