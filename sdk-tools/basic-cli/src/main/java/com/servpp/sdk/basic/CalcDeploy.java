package com.servpp.sdk.basic;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.servpp.calc.CanonicalJson;
import com.servpp.pushdown.HostedCapabilities;
import com.servpp.pushdown.PushdownException;
import com.servpp.pushdown.PushdownVerifier;
import com.servpp.sdk.CompilationException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

import static com.servpp.calc.CalcTree.*;

final class CalcDeploy {
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() { };
    private static final Set<String> GENERATED = Set.of("--source", "--output", "--package", "--profile",
            "--environment", "--timeout-seconds");

    private CalcDeploy() { }

    record Artifact(Map<String, Object> content, String hash) {
        byte[] envelope() { return CanonicalJson.encode(object("hash", hash, "artifact", content)); }
    }

    static Map<String, Object> run(String[] arguments) throws Exception {
        if (arguments.length < 2 || !arguments[1].equals("deploy"))
            throw invalid("Use calc deploy --url URL [options].");
        var options = new LinkedHashMap<String, String>();
        var generate = new ArrayList<>(List.of("generate"));
        for (int i = 2; i < arguments.length; i++) {
            String option = arguments[i];
            if (options.containsKey(option)) throw invalid("Duplicate option " + option);
            if (option.equals("--insecure")) {
                options.put(option, "true");
                continue;
            }
            if ((!GENERATED.contains(option) && !Set.of("--url", "--token-file").contains(option))
                    || i + 1 == arguments.length || arguments[i + 1].startsWith("--"))
                throw invalid("Unknown option or missing value: " + option);
            String value = arguments[++i];
            options.put(option, value);
            if (GENERATED.contains(option)) {
                generate.add(option);
                generate.add(value);
            }
        }
        if (!options.containsKey("--url")) throw invalid("--url is required.");
        URI base;
        try {
            base = URI.create(options.get("--url").replaceFirst("/+$", ""));
        } catch (IllegalArgumentException failure) {
            throw invalid("Invalid QService URL.");
        }
        boolean insecure = options.containsKey("--insecure");
        if (base.getHost() == null || base.getRawQuery() != null || base.getRawFragment() != null || base.getRawUserInfo() != null
                || !("https".equals(base.getScheme()) || insecure && "http".equals(base.getScheme())))
            throw invalid("Use an HTTPS QService URL, or HTTP with --insecure for development.");
        if (insecure && options.containsKey("--token-file")) throw invalid("--insecure excludes a token.");
        String token = options.containsKey("--token-file") ? Files.readString(Path.of(options.get("--token-file"))).trim() : null;
        Path resources = Path.of(options.getOrDefault("--output", "target/spp-basic")).resolve("src/main/resources/META-INF/spp");
        Main.run(generate.toArray(String[]::new));
        return deploy(resources, base, token);
    }

    static Map<String, Object> deploy(Path resources, URI base, String token) throws Exception {
        var calculations = artifacts(resources, "calcs", ".calc");
        if (calculations.isEmpty()) throw failure("SPP_PUSHDOWN_TARGET_UNKNOWN", "No generated calculate artifacts.");
        var pools = artifacts(resources, "pools", ".pool");
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        var advertised = send(client, request(base, "/capabilities", token).GET().build(), "SPP_PUSHDOWN_BACKEND_UNSUPPORTED");
        HostedCapabilities capabilities;
        try {
            capabilities = new HostedCapabilities(Set.copyOf(list(advertised, "capabilities")),
                    Set.copyOf(list(advertised, "artifactVersions")), integer(advertised, "maxPoolRead"),
                    integer(advertised, "maxSteps"), integer(advertised, "maxLegs"));
            capabilities.require(base.toString());
        } catch (PushdownException rejected) {
            throw failure(rejected.code(), rejected.getMessage());
        } catch (IllegalArgumentException invalid) {
            throw failure("SPP_PUSHDOWN_BACKEND_UNSUPPORTED", "Invalid hosted capability advertisement: " + invalid.getMessage());
        }
        var requiredPools = new LinkedHashMap<String, Artifact>();
        for (Artifact artifact : calculations) {
            var reference = map(artifact.content(), "pool");
            String hash = text(reference, "schemaHash");
            var pool = pools.stream().filter(candidate -> candidate.hash().equals(hash)).findFirst()
                    .orElseThrow(() -> failure("SPP_PUSHDOWN_POOL_MISMATCH", "Missing pool schema " + hash));
            try {
                PushdownVerifier.verify(artifact.content(), pool.content(), capabilities.maxPoolRead(),
                        capabilities.maxSteps(), capabilities.maxLegs());
            } catch (PushdownException rejected) {
                throw failure(rejected.code(), rejected.getMessage());
            }
            requiredPools.putIfAbsent(hash, pool);
        }
        var results = new ArrayList<Map<String, Object>>();
        for (Artifact pool : requiredPools.values()) post(client, base, token, "/pool", pool);
        for (Artifact calculate : calculations) results.add(post(client, base, token, "/calculate", calculate));
        return object("calcs", results, "count", results.size(), "pools", requiredPools.size());
    }

    private static Map<String, Object> post(HttpClient client, URI base, String token, String endpoint, Artifact artifact)
            throws Exception {
        var reply = send(client, request(base, endpoint, token).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(artifact.envelope())).build(), "CALC_DEPLOY_FAILED");
        if (!artifact.hash().equals(reply.get("hash")) || !Objects.equals(artifact.content().get("name"), reply.get("name")))
            throw failure("CALC_DEPLOY_FAILED", "Unexpected deployment reply from " + endpoint);
        return object("name", reply.get("name"), "hash", reply.get("hash"));
    }

    private static Map<String, Object> send(HttpClient client, HttpRequest request, String code) throws Exception {
        try {
            var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() < 200 || response.statusCode() >= 300)
                throw failure(code, request.uri().getPath() + " returned HTTP " + response.statusCode());
            return JSON.readValue(response.body(), OBJECT);
        } catch (IOException invalid) {
            throw failure(code, request.uri().getPath() + ": " + invalid.getMessage());
        }
    }

    private static HttpRequest.Builder request(URI base, String route, String token) {
        var request = HttpRequest.newBuilder(URI.create(base + route)).timeout(Duration.ofSeconds(30));
        if (token != null) request.header("Authorization", "Bearer " + token);
        return request;
    }

    private static List<Artifact> artifacts(Path resources, String directory, String suffix) throws Exception {
        if (!Files.isDirectory(resources)) return List.of();
        try (var files = Files.walk(resources)) {
            var result = new ArrayList<Artifact>();
            for (Path file : files.filter(Files::isRegularFile).filter(path -> path.getParent().getFileName().toString().equals(directory)
                    && path.getFileName().toString().endsWith(suffix)).sorted().toList()) {
                byte[] bytes = Files.readAllBytes(file);
                Map<String, Object> content;
                try {
                    content = JSON.readValue(bytes, OBJECT);
                    if (!Arrays.equals(bytes, CanonicalJson.encode(content)))
                        throw new IllegalArgumentException("Noncanonical wire bytes.");
                } catch (IOException | IllegalArgumentException invalid) {
                    throw failure("CALC_ARTIFACT_INVALID", file + ": " + invalid.getMessage());
                }
                String name = text(content, "name");
                String hash = CanonicalJson.hash(bytes);
                Path manifest = file.getParent().getParent().resolve(directory + ".properties");
                var index = new Properties();
                try (var input = Files.newInputStream(manifest)) {
                    index.load(input);
                }
                if (!file.getFileName().toString().equals(name + suffix) || !hash.equals(index.getProperty(name)))
                    throw failure("CALC_ARTIFACT_INVALID", file + ": name or manifest hash mismatch.");
                result.add(new Artifact(content, hash));
            }
            return result;
        }
    }

    private static CompilationException failure(String code, String message) {
        return new CompilationException(code, message);
    }

    private static CompilationException invalid(String message) {
        return failure("INVALID_ARGUMENT", message);
    }
}
