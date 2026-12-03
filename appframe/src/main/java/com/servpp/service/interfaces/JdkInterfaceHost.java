package com.servpp.service.interfaces;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Reference host: serves an {@link InterfaceDispatcher} with the JDK HTTP server. Production hosts use a web framework. */
public final class JdkInterfaceHost implements AutoCloseable {
    private final InterfaceDispatcher dispatcher;
    private final ObjectMapper json;
    private HttpServer server;

    public JdkInterfaceHost(InterfaceDispatcher dispatcher, ObjectMapper json) {
        this.dispatcher = dispatcher;
        this.json = DecimalJson.configure(json);
    }

    /** Starts on a free loopback port and returns it. */
    public int start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        if (server != null) server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        Map<String, String> query = new HashMap<>();
        String raw = exchange.getRequestURI().getRawQuery();
        if (raw != null) for (String pair : raw.split("&")) {
            String[] kv = pair.split("=", 2);
            query.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8),
                    kv.length > 1 ? URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "");
        }
        byte[] in = exchange.getRequestBody().readAllBytes();
        InterfaceDispatcher.Reply reply;
        try {
            JsonNode body = in.length == 0 ? null : json.readTree(in);
            reply = dispatcher.handle(exchange.getRequestMethod(), exchange.getRequestURI().getRawPath(), query, body,
                    exchange.getRequestHeaders().getFirst("Accept-Language"));
        } catch (IOException malformed) {
            reply = new InterfaceDispatcher.Reply(400, json.createObjectNode().put("code", "MALFORMED_REQUEST")
                    .put("message", "Body is not JSON"));
        }
        byte[] bytes = json.writeValueAsBytes(reply.body());
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(reply.status(), bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
