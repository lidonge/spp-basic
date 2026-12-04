package com.servpp.sdk.basic;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.calc.CanonicalJson;
import com.servpp.sdk.CompilationException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.servpp.calc.CalcTree.*;
import static org.junit.Assert.*;

public class CalcDeployTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void deploysPoolBeforeCalculateAndAcceptsTheSameVersionTwice() throws Exception {
        var artifact = artifacts();
        try (var host = new Host(List.of("HOSTED_CALCULATE"), List.of("spp-calc/1"), 256)) {
            assertEquals(1, CalcDeploy.deploy(artifact, host.uri(), null).get("count"));
            assertEquals(1, CalcDeploy.deploy(artifact, host.uri(), null).get("count"));
            assertEquals(List.of("/capabilities", "/pool", "/calculate", "/capabilities", "/pool", "/calculate"), host.requests);
            assertEquals(2, host.stored.size());
        }
    }

    @Test public void rejectsAnUnsupportedBackendBeforeUploadingEitherArtifact() throws Exception {
        var artifact = artifacts();
        for (var versions : List.of(List.of("spp-calc/0"), List.<String>of())) {
            try (var host = new Host(List.of("HOSTED_CALCULATE"), versions, 256)) {
                var failure = assertThrows(CompilationException.class, () -> CalcDeploy.deploy(artifact, host.uri(), null));
                assertEquals("SPP_PUSHDOWN_BACKEND_UNSUPPORTED", failure.code());
                assertEquals(List.of("/capabilities"), host.requests);
            }
        }
    }

    @Test public void checksAdvertisedLimitsBeforeUploading() throws Exception {
        var artifact = artifacts();
        try (var host = new Host(List.of("HOSTED_CALCULATE"), List.of("spp-calc/1"), 1)) {
            var failure = assertThrows(CompilationException.class, () -> CalcDeploy.deploy(artifact, host.uri(), null));
            assertEquals("SPP_PUSHDOWN_POOL_UNBOUNDED", failure.code());
            assertEquals(List.of("/capabilities"), host.requests);
        }
    }

    private Path artifacts() throws IOException {
        var directory = temporary.newFolder().toPath();
        var id = object("kind", "string", "length", 16);
        var fields = object("id", object("type", id, "nullable", false, "storage", "ordinary"));
        var pool = object("format", "spp-pool/1", "name", "pool", "entity", "Row", "sequenceDomain", "spot",
                "fields", fields, "primaryKey", List.of("id"), "indexes", Map.of(), "sequence", null);
        var row = object("kind", "record", "name", "Row", "fields", fields);
        var query = object("target", "rows", "terms", List.of(), "index", "$primary", "first", 4,
                "order", List.of(object("field", "id", "direction", "ASC")), "forUpdate", true);
        var calc = object("format", "spp-calc/1", "name", "match",
                "pool", object("name", "pool", "schemaHash", CanonicalJson.hash(CanonicalJson.encode(pool))),
                "parameters", List.of(object("name", "rows", "type", object("kind", "collection", "element", row), "mode", "in")),
                "queries", object("locked", query), "prefabs", Map.of(), "body", List.of());
        write(directory, "calcs", ".calc", calc);
        write(directory, "pools", ".pool", pool);
        return directory;
    }

    private static void write(Path root, String group, String suffix, Map<String, Object> value) throws IOException {
        Path directory = Files.createDirectory(root.resolve(group));
        String name = text(value, "name");
        byte[] bytes = CanonicalJson.encode(value);
        Files.write(directory.resolve(name + suffix), bytes);
        Files.writeString(root.resolve(group + ".properties"), name + "=" + CanonicalJson.hash(bytes) + "\n");
    }

    private static final class Host implements AutoCloseable {
        final List<String> requests = Collections.synchronizedList(new ArrayList<>());
        final Set<String> stored = Collections.synchronizedSet(new HashSet<>());
        private final HttpServer server;

        Host(List<String> capabilities, List<String> versions, int maxPoolRead) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/capabilities", exchange -> {
                requests.add(exchange.getRequestURI().getPath());
                respond(exchange, object("capabilities", capabilities, "artifactVersions", versions,
                        "maxPoolRead", maxPoolRead, "maxSteps", 65536, "maxLegs", 4096));
            });
            server.createContext("/pool", this::upload);
            server.createContext("/calculate", this::upload);
            server.start();
        }

        URI uri() { return URI.create("http://127.0.0.1:" + server.getAddress().getPort()); }

        private void upload(HttpExchange exchange) throws IOException {
            String route = exchange.getRequestURI().getPath();
            requests.add(route);
            var body = new ObjectMapper().readValue(exchange.getRequestBody(), new TypeReference<Map<String, Object>>() { });
            var artifact = map(body, "artifact");
            String hash = text(body, "hash");
            if (!hash.equals(CanonicalJson.hash(CanonicalJson.encode(artifact)))
                    || route.equals("/calculate") && !stored.contains(text(map(artifact, "pool"), "schemaHash"))) {
                exchange.sendResponseHeaders(409, -1);
                exchange.close();
                return;
            }
            stored.add(hash);
            respond(exchange, object("name", artifact.get("name"), "hash", hash));
        }

        private static void respond(HttpExchange exchange, Map<String, Object> body) throws IOException {
            byte[] bytes = CanonicalJson.encode(body);
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        }

        @Override public void close() { server.stop(0); }
    }
}
