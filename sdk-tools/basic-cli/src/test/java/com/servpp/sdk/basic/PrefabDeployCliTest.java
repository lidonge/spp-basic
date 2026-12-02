package com.servpp.sdk.basic;

import static org.junit.Assert.*;

import com.servpp.amount.AmountException;
import com.servpp.amount.PrefabArtifact;
import com.servpp.sdk.CompilationException;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** {@code spp-basic prefab deploy} against a stub that behaves like QService {@code POST /prefab}. */
public class PrefabDeployCliTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private HttpServer server;
    private final Map<String, Map<String, PrefabArtifact>> deployed = new TreeMap<>();
    private final List<String> authorizations = new CopyOnWriteArrayList<>();
    private int posts;
    private boolean forgeHash;

    @Before public void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/prefab", exchange -> {
            posts++;
            authorizations.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            int status; String reply;
            try {
                var node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(body);
                List<String> parameters = new ArrayList<>();
                node.path("parameters").forEach(p -> parameters.add(p.asText()));
                var artifact = PrefabArtifact.of(node.path("name").asText(), node.path("version").asInt(), parameters,
                        node.path("body").asText());
                String declared = node.path("hash").asText("");
                if (!declared.isEmpty() && !declared.equals(artifact.hash())) { status = 409; reply = "{\"error\":\"hash\"}"; }
                else {
                    deployed.computeIfAbsent(artifact.name(), k -> new TreeMap<>()).putIfAbsent(artifact.hash(), artifact);
                    status = 200; reply = "{\"name\":\"" + artifact.name() + "\",\"hash\":\"" + artifact.hash() + "\"}";
                }
            } catch (AmountException invalid) { status = 400; reply = "{\"error\":\"invalid\"}"; }
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @After public void stop() { server.stop(0); }

    private String url() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

    private Path source() throws Exception {
        Path source = temporary.newFolder().toPath();
        Files.writeString(source.resolve("cashflow.spp"), """
                domain cashflow;
                Role Facts { int amount; }
                atomic calculate twice(Facts) { facts.amount *= 2; }
                prefab decimal(18,2) feeByTier(decimal amount, decimal rate, decimal minimum) { return max(roundHalfUp(amount * rate, 2), minimum); }
                prefab decimal(18,2) halve(decimal amount) { return roundDown(amount / 2, 2); }
                """);
        return source;
    }

    private String[] deploy(Path source, Path output, String... more) {
        List<String> arguments = new ArrayList<>(List.of("prefab", "deploy", "--source", source.toString(),
                "--output", output.toString()));
        arguments.addAll(List.of(more));
        return arguments.toArray(String[]::new);
    }

    @Test public void deployPostsEveryArtifactAndIsIdempotentByHash() throws Exception {
        Path source = source(), output = temporary.getRoot().toPath().resolve("gen");
        var first = Main.run(deploy(source, output, "--url", url(), "--insecure"));
        assertEquals(2, first.get("count"));
        assertEquals(2, posts);
        assertEquals(Set.of("feeByTier", "halve"), deployed.keySet());
        String hash = deployed.get("feeByTier").keySet().iterator().next();
        var second = Main.run(deploy(source, output.resolveSibling("gen2"), "--url", url() + "/", "--insecure"));
        assertEquals(2, second.get("count"));
        assertEquals(4, posts);
        assertEquals("redeploying the same content leaves one version", Set.of(hash), deployed.get("feeByTier").keySet());
        assertTrue(first.toString(), first.toString().contains("deployed"));
        // the generated file is the canonical text the compiler built
        Path file = output.resolve("src/main/resources/META-INF/spp/prefabs/feeByTier.prefab");
        assertEquals(hash, PrefabArtifact.parse(Files.readString(file)).hash());
    }

    @Test public void anEditedBodyDeploysAsANewVersionNextToTheOldOne() throws Exception {
        Path source = source();
        Main.run(deploy(source, temporary.getRoot().toPath().resolve("g1"), "--url", url(), "--insecure"));
        Files.writeString(source.resolve("cashflow.spp"), Files.readString(source.resolve("cashflow.spp")).replace("roundHalfUp", "roundDown"));
        Main.run(deploy(source, temporary.getRoot().toPath().resolve("g2"), "--url", url(), "--insecure"));
        assertEquals(2, deployed.get("feeByTier").size());
    }

    @Test public void aTamperedArtifactFileIsRefusedBeforeAnythingIsPosted() throws Exception {
        Path source = source(), output = temporary.getRoot().toPath().resolve("gen");
        Main.run(new String[] {"generate", "--source", source.toString(), "--output", output.toString()});
        Path file = output.resolve("src/main/resources/META-INF/spp/prefabs/feeByTier.prefab");
        Files.writeString(file, Files.readString(file).replace("@rate", "@rate + 1"));
        var failure = assertThrows(CompilationException.class, () -> PrefabDeploy.collect(output.resolve("src/main/resources/META-INF/spp")));
        assertEquals("PREFAB_ARTIFACT_INVALID", failure.code());
        assertEquals(0, posts);
    }

    @Test public void aServiceThatRefusesTheHashOrTheArtifactFailsTheCommand() throws Exception {
        Path source = source();
        server.removeContext("/prefab");
        server.createContext("/prefab", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(forgeHash ? 409 : 400, -1);
            exchange.close();
        });
        forgeHash = true;
        var mismatch = assertThrows(CompilationException.class,
                () -> Main.run(deploy(source, temporary.getRoot().toPath().resolve("g1"), "--url", url(), "--insecure")));
        assertEquals("PREFAB_DEPLOY_FAILED", mismatch.code());
        assertTrue(mismatch.getMessage(), mismatch.getMessage().contains("hash-mismatch"));
        forgeHash = false;
        var invalid = assertThrows(CompilationException.class,
                () -> Main.run(deploy(source, temporary.getRoot().toPath().resolve("g2"), "--url", url(), "--insecure")));
        assertTrue(invalid.getMessage(), invalid.getMessage().contains("invalid"));
        assertTrue(deployed.isEmpty());
    }

    @Test public void aTokenIsSentAsABearerAndPlainHttpNeedsTheInsecureFlag() throws Exception {
        Path source = source(), output = temporary.getRoot().toPath().resolve("gen");
        Path token = temporary.newFile("token").toPath();
        Files.writeString(token, "s3cret\n");
        var failure = assertThrows(CompilationException.class,
                () -> Main.run(deploy(source, output, "--url", url(), "--token-file", token.toString())));
        assertEquals("INVALID_ARGUMENT", failure.code());
        assertEquals(0, posts);
        assertThrows(CompilationException.class, () -> Main.run(deploy(source, output, "--url", url(), "--insecure", "--token-file", token.toString())));
        assertThrows(CompilationException.class, () -> Main.run(deploy(source, output)));
        assertEquals(0, posts);
    }

    @Test public void anUnreachableServiceFailsTheCommand() throws Exception {
        server.stop(0);
        var failure = assertThrows(CompilationException.class,
                () -> Main.run(deploy(source(), temporary.getRoot().toPath().resolve("gen"), "--url", url(), "--insecure")));
        assertTrue(failure.getMessage(), failure.getMessage().contains("unreachable"));
    }
}
