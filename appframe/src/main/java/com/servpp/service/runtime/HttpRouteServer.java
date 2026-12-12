package com.servpp.service.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.servpp.service.Service;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;

/**
 * Thin JDK HttpServer adapter for the generated {@code <App>Application}. Every route is a typed object the
 * generated class built at generation time (request class literal, service instance, header binding); nothing here
 * looks a service or a class up by name, reads a catalog, or reflects over a request.
 */
public final class HttpRouteServer implements AutoCloseable {
    /** Binds the call context into the typed request header; generated per service. */
    @FunctionalInterface public interface HeaderBinding { void bind(Object request, InvocationContext.Header invocation); }

    /** One exposed service: its request type, its instance and its generated header binding (null when it has none). */
    public record Route(Class<?> requestType, Service service, HeaderBinding header,
                        com.servpp.service.interfaces.ReplyPresenter presenter) {
        public Route(Class<?> requestType, Service service, HeaderBinding header) { this(requestType, service, header, null); }
    }

    private final HttpServer server;
    private final ObjectMapper mapper;
    private final Map<String, Route> routes;
    private final java.util.concurrent.ExecutorService executor = Executors.newFixedThreadPool(8);
    private volatile boolean ready;

    public HttpRouteServer(Map<String, Route> routes, ObjectMapper mapper, InetSocketAddress address) throws IOException {
        this.routes = Map.copyOf(routes);
        this.mapper = mapper;
        server = HttpServer.create(address, 0);
        server.setExecutor(executor);
        server.createContext("/api/", this::execute);
        server.createContext("/spp/readiness", exchange -> {
            if (!"GET".equals(exchange.getRequestMethod())) { json(exchange, 405, Map.of("error", "GET_REQUIRED")); return; }
            json(exchange, ready ? 200 : 503, Map.of("ready", ready));
        });
        server.createContext("/", this::staticResource);
    }
    /** Runs a front-end scenario the way a request does (entry check, invocation scope); used for start-up services. */
    public static Object enter(Service service, Object request) {
        return GeneratedServiceEntry.dispatch(service, () -> service.execute(request));
    }
    /** Adds the endpoints of an APP-declared web extension; the generated application calls this, typed, before {@link #start()}. */
    public void register(com.servpp.service.extension.WebServerExtension extension) { extension.register(server, mapper); }
    public void start() { server.start(); }
    public void markReady() { ready = true; }
    public int port() { return server.getAddress().getPort(); }
    @Override public void close() { server.stop(0); executor.shutdownNow(); }

    private void execute(HttpExchange exchange) throws IOException {
        if (!ready) { json(exchange, 503, Map.of("error", "APP_DEPLOYMENT_NOT_READY")); return; }
        if (!"POST".equals(exchange.getRequestMethod())) { json(exchange, 405, Map.of("error", "POST_REQUIRED")); return; }
        String name = exchange.getRequestURI().getPath().substring("/api/".length());
        Route route = routes.get(name);
        if (route == null) { json(exchange, 404, Map.of("error", "UNDECLARED_WEB_SERVICE")); return; }
        try {
            byte[] body = exchange.getRequestBody().readNBytes(1024 * 1024 + 1);
            if (body.length > 1024 * 1024) { json(exchange, 413, Map.of("error", "REQUEST_TOO_LARGE")); return; }
            Object request = mapper.readValue(body, route.requestType());
            String serial = exchange.getRequestHeaders().getFirst("X-SPP-Request-Serial");
            if (serial == null || serial.isBlank()) serial = UUID.randomUUID().toString();
            InvocationContext.Header invocation = new InvocationContext.Header(InvocationContext.Mode.REMOTE,
                    InvocationContext.Origin.USER, browserCaller(exchange), serial);
            if (route.header() != null) route.header().bind(request, invocation);
            BusinessChecks.restoreScenarioResult(null);
            com.servpp.service.idempotency.BusinessIdempotencyManager.resetReplay();
            String requestedLocale = exchange.getRequestHeaders().getFirst("Accept-Language");
            String locale = requestedLocale == null ? null : requestedLocale.split("[,;]", 2)[0].trim();
            Object result = InternationalizedConstants.withLocale(locale, () -> InvocationContext.with(invocation,
                    () -> GeneratedServiceEntry.dispatch(route.service(), () -> route.service().execute(request))));
            Map<String, Object> response = new LinkedHashMap<>();
            BusinessChecks.Result checked = BusinessChecks.scenarioResult();
            Object participants = request;
            if (checked.passed() && route.presenter() != null)
                participants = route.presenter().apply(com.servpp.service.interfaces.ReplyRendering.facts(request), requestedLocale);
            response.put("participants", participants); response.put("result", result);
            response.put("replayed", com.servpp.service.idempotency.BusinessIdempotencyManager.wasReplay());
            if (!checked.passed()) response.put("error", checked.code());
            json(exchange, checked.passed() ? 200 : 400, response);
        } catch (Exception failure) {
            Throwable cause = failure;
            while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
            String detail = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
            switch (FailureClassification.classify(failure)) {
                case OUTCOME_UNKNOWN -> {
                    exchange.getResponseHeaders().set("Retry-After", "1");
                    json(exchange, 503, Map.of("error", FailureClassification.OUTCOME_UNKNOWN, "detail", detail, "retry", "same-request-key"));
                }
                case INFRA_UNAVAILABLE -> {
                    exchange.getResponseHeaders().set("Retry-After", "1");
                    json(exchange, 503, Map.of("error", FailureClassification.INFRA_UNAVAILABLE, "detail", detail, "retry", "same-request-key"));
                }
                default -> json(exchange, 400, Map.of("error", detail));
            }
        }
    }
    private String browserCaller(HttpExchange exchange) {
        String cookies = exchange.getRequestHeaders().getFirst("Cookie");
        if (cookies != null) for (String cookie : cookies.split(";")) {
            String[] parts = cookie.trim().split("=", 2);
            if (parts.length == 2 && "spp-client".equals(parts[0]) && parts[1].matches("[a-fA-F0-9-]{36}"))
                return "browser:" + parts[1];
        }
        String client = UUID.randomUUID().toString();
        exchange.getResponseHeaders().add("Set-Cookie", "spp-client=" + client + "; Path=/; HttpOnly; SameSite=Lax");
        return "browser:" + client;
    }
    private void staticResource(HttpExchange exchange) throws IOException {
        if (!"GET".equals(exchange.getRequestMethod())) { json(exchange, 405, Map.of("error", "GET_REQUIRED")); return; }
        String path = exchange.getRequestURI().getPath();
        if (path.equals("/")) path = "/index.html";
        if (path.contains("..") || !path.matches("/[a-zA-Z0-9_./-]+")) { json(exchange, 404, Map.of("error", "NOT_FOUND")); return; }
        try (var stream = getClass().getResourceAsStream("/web" + path)) {
            if (stream == null) { json(exchange, 404, Map.of("error", "NOT_FOUND")); return; }
            String type = path.endsWith(".html") ? "text/html" : path.endsWith(".js") ? "text/javascript" : path.endsWith(".css") ? "text/css" : "application/octet-stream";
            byte[] content = stream.readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
            exchange.sendResponseHeaders(200, content.length); exchange.getResponseBody().write(content); exchange.close();
        }
    }
    private void json(HttpExchange exchange, int status, Object value) throws IOException {
        byte[] data = mapper.writeValueAsBytes(value);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, data.length); exchange.getResponseBody().write(data); exchange.close();
    }
}
