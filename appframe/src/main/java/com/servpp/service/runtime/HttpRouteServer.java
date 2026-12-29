package com.servpp.service.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.amount.AmountException;
import com.servpp.service.interfaces.DecimalJson;
import com.servpp.service.idempotency.LocalOrderKeys;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.servpp.service.Service;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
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

    private static final System.Logger LOG = System.getLogger(HttpRouteServer.class.getName());

    private final HttpServer server;
    private final ObjectMapper mapper;
    private final ObjectMapper requestMapper;
    private final List<HttpPayloadRoute.Template> payloads = new ArrayList<>();
    private ObjectMapper payloadMapper;
    private final Map<String, Route> routes;
    private final java.util.concurrent.ExecutorService executor = Executors.newFixedThreadPool(8);
    private volatile boolean ready;

    public HttpRouteServer(Map<String, Route> routes, ObjectMapper mapper, InetSocketAddress address) throws IOException {
        this.routes = Map.copyOf(routes);
        // only the mapper that decodes caller input reads a Date strictly; the runtime's own mapper keeps reading stored facts
        this.requestMapper = mapper.copy().registerModule(SppDateJson.module());
        // Replies cut a reference cycle where it closes (CycleCut); payload replies use a copy of this mapper.
        this.mapper = com.servpp.service.ngr.CycleCut.on(mapper);
        server = HttpServer.create(address, 0);
        server.setExecutor(executor);
        // An Error from anywhere in a request (binding, the service, a failure answer, the reply) is answered 500 and the
        // exchange closed here, so the request never hangs on a pool thread that lost the failure.
        server.createContext("/api/", exchange -> {
            // A domain named api shares this prefix. Only an exact POST service name is an envelope.
            String name = exchange.getRequestURI().getPath().substring("/api/".length());
            Route route = this.routes.get(name);
            if (!"POST".equals(exchange.getRequestMethod()) || route == null) {
                try { if (executePayload(exchange)) return; }
                catch (Error error) { payloadError(exchange, error); return; }
            }
            try { execute(exchange, route); }
            catch (Error error) {
                internalError(exchange, error, () -> {
                    // an Error the transaction layer marked UNKNOWN is answered like any other unknown outcome
                    if (unknownOutcome(error)) outcomeUnknown(exchange, error);
                    else json(exchange, 500, Map.of("error", "INTERNAL_ERROR"));
                });
            }
        });
        server.createContext("/spp/readiness", exchange -> {
            if (!"GET".equals(exchange.getRequestMethod())) { json(exchange, 405, Map.of("error", "GET_REQUIRED")); return; }
            json(exchange, ready ? 200 : 503, Map.of("ready", ready));
        });
        server.createContext("/", exchange -> {
            try { if (!executePayload(exchange)) staticResource(exchange); }
            catch (Error error) { payloadError(exchange, error); }
        });
    }

    private void payloadError(HttpExchange exchange, Error error) {
        internalError(exchange, error, () -> {
            if (unknownOutcome(error)) unavailable(exchange, FailureClassification.OUTCOME_UNKNOWN, error);
            else json(exchange, 500, Map.of("error", "INTERNAL_ERROR"));
        });
    }

    /** Runs a front-end scenario the way a request does (entry check, invocation scope); used for start-up services. */
    public static Object enter(Service service, Object request) {
        return GeneratedServiceEntry.dispatch(service, () -> service.execute(request));
    }
    /** Adds the endpoints of an APP-declared web extension; the generated application calls this, typed, before {@link #start()}. */
    public void register(com.servpp.service.extension.WebServerExtension extension) { extension.register(server, mapper); }
    /** Adds generated APP operations before the server starts. */
    public void registerPayload(HttpPayloadRoute route) {
        // A DateTime path, query or body value is read by the strict reader, as a model field is (SPP_DATETIME_INVALID).
        if (payloadMapper == null) payloadMapper = DecimalJson.configure(mapper).registerModule(SppDateTimeJson.module()).registerModule(SppDateJson.module());
        payloads.add(new HttpPayloadRoute.Template(route));
        payloads.sort(Comparator.comparingInt(template -> template.names().size()));
    }
    public void start() { server.start(); }
    public void markReady() { ready = true; }
    public int port() { return server.getAddress().getPort(); }
    @Override public void close() { server.stop(0); executor.shutdownNow(); }

    private void execute(HttpExchange exchange, Route route) throws IOException {
        if (!ready) { json(exchange, 503, Map.of("error", "APP_DEPLOYMENT_NOT_READY")); return; }
        if (!"POST".equals(exchange.getRequestMethod())) { json(exchange, 405, Map.of("error", "POST_REQUIRED")); return; }
        if (route == null) { json(exchange, 404, Map.of("error", "UNDECLARED_WEB_SERVICE")); return; }
        try {
            byte[] body = exchange.getRequestBody().readNBytes(1024 * 1024 + 1);
            if (body.length > 1024 * 1024) { json(exchange, 413, Map.of("error", "REQUEST_TOO_LARGE")); return; }
            Object request;
            try { request = requestMapper.readValue(body, route.requestType()); }
            catch (com.fasterxml.jackson.core.JsonProcessingException undecodable) {
                if (decimalOverflow(undecodable)) {
                    json(exchange, 400, Map.of("error", AmountException.ARITHMETIC));
                    return;
                }
                var invalid = SppDateTimeJson.rejection(undecodable);
                if (invalid != null) { json(exchange, 400, Map.of("error", invalid.code(), "detail", invalid.getFailureReason())); return; }
                // the caller's body cannot be decoded (bad JSON, unknown enum code, wrong type): retrying the same body is pointless
                json(exchange, 400, Map.of("error", "MALFORMED_REQUEST", "detail", "Cannot decode request body"));
                return;
            }
            String requestedLocale = exchange.getRequestHeaders().getFirst("Accept-Language");
            var reply = invoke(exchange, route, request, requestedLocale, body);
            try {
                Map<String, Object> response = new LinkedHashMap<>();
                BusinessChecks.Result checked = BusinessChecks.scenarioResult();
                Object participants = reply.participants();
                if (checked.passed() && route.presenter() != null)
                    participants = route.presenter().apply(com.servpp.service.interfaces.ReplyRendering.facts(participants), requestedLocale);
                response.put("participants", participants);
                response.put("result", reply.result());
                response.put("replayed", reply.replayed() || com.servpp.service.idempotency.BusinessIdempotencyManager.wasReplay());
                if (!checked.passed()) response.put("error", checked.code());
                json(exchange, checked.passed() ? 200 : 400, response);
            } catch (IOException | RuntimeException | Error failure) {
                reply.failed(failure);
                throw failure;
            }
        } catch (Exception failure) {
            var verdict = FailureClassification.verdict(failure);
            if (verdict.kind() != FailureClassification.Kind.OUTCOME_UNKNOWN && referenceCycle(failure)) {
                json(exchange, 500, Map.of("error", com.servpp.service.ngr.ModelFacts.REFERENCE_CYCLE));
                return;
            }
            switch (verdict.kind()) {
                case OUTCOME_UNKNOWN -> outcomeUnknown(exchange, failure);
                case INFRA_UNAVAILABLE -> {
                    exchange.getResponseHeaders().set("Retry-After", "1");
                    json(exchange, 503, Map.of("error", FailureClassification.INFRA_UNAVAILABLE,
                            "detail", rootType(failure), "retry", "same-request-key"));
                }
                case REQUEST_FAILED -> json(exchange, 400, Map.of("error", verdict.rejectionCode()));
                case INTERNAL_FAILURE -> internalFailure(exchange, failure);
            }
        }
    }

    private void internalFailure(HttpExchange exchange, Throwable failure) throws IOException {
        LOG.log(System.Logger.Level.ERROR, "Web request " + exchange.getRequestURI().getPath() + " failed with an internal error", failure);
        json(exchange, 500, Map.of("error", "INTERNAL_ERROR"));
    }

    private void outcomeUnknown(HttpExchange exchange, Throwable failure) throws IOException {
        exchange.getResponseHeaders().set("Retry-After", "1");
        json(exchange, 503, Map.of("error", FailureClassification.OUTCOME_UNKNOWN,
                "detail", rootType(failure), "retry", "same-request-key"));
    }

    /** Whether the transaction layer recorded this Error's outcome as unknown; a classification that itself fails says no. */
    private static boolean unknownOutcome(Error error) {
        try { return FailureClassification.classify(error) == FailureClassification.Kind.OUTCOME_UNKNOWN; }
        catch (Throwable unclassifiable) { return false; }
    }

    interface Reply { void send() throws IOException; }

    /**
     * An Error escaped the request (a class that failed to initialise, an assertion): 500 INTERNAL_ERROR without its
     * message, logged here, and the exchange is closed even when the reply cannot be written, so the request never
     * hangs on a pool thread that lost the failure.
     */
    static void internalError(HttpExchange exchange, Error error, Reply reply) {
        try {
            reply.send();
        } catch (IOException | RuntimeException | Error unwritten) {
            if (unwritten != error) error.addSuppressed(unwritten);
        } finally {
            try {
                // logged after the reply, so a reply that could not be written shows as suppressed
                LOG.log(System.Logger.Level.ERROR, "Web request " + exchange.getRequestURI().getPath() + " failed with an error", error);
            } finally {
                // closing never depends on the log: an Error whose message or cause cannot be printed still ends the request
                exchange.close();
            }
        }
    }

    private LocalOrderKeys.Reply invoke(HttpExchange exchange, Route route, Object request, String requestedLocale, byte[] body) {
        String serial = exchange.getRequestHeaders().getFirst("X-SPP-Request-Serial");
        if (serial == null || serial.isBlank()) serial = UUID.randomUUID().toString();
        InvocationContext.Header invocation = new InvocationContext.Header(InvocationContext.Mode.REMOTE,
                InvocationContext.Origin.USER, browserCaller(exchange), serial);
        if (route.header() != null) route.header().bind(request, invocation);
        BusinessChecks.restoreScenarioResult(null);
        com.servpp.service.idempotency.BusinessIdempotencyManager.resetReplay();
        String locale = requestedLocale == null ? null : requestedLocale.split("[,;]", 2)[0].trim();
        var reply = new LocalOrderKeys.Reply(invocation.callerId(), serial,
                exchange.getRequestMethod() + " " + exchange.getRequestURI(), body);
        reply.dispatch(request, () -> InternationalizedConstants.withLocale(locale, () -> InvocationContext.with(invocation,
                () -> GeneratedServiceEntry.dispatch(route.service(), () -> route.service().execute(request)))));
        return reply;
    }

    private static boolean decimalOverflow(Throwable failure) {
        for (var cause = failure; cause != null; cause = cause.getCause() == cause ? null : cause.getCause())
            if (cause instanceof AmountException amount
                    && AmountException.ARITHMETIC.equals(amount.code())) return true;
        return false;
    }

    private boolean executePayload(HttpExchange exchange) throws IOException {
        if (payloads.isEmpty()) return false;
        String requestPath = exchange.getRequestURI().getPath();
        boolean knownPath = false;
        for (var template : payloads) {
            var path = template.match(requestPath);
            if (path == null) continue;
            knownPath = true;
            var operation = template.route();
            if (!exchange.getRequestMethod().equals(operation.method())) continue;
            if (!ready) { json(exchange, 503, Map.of("error", "APP_DEPLOYMENT_NOT_READY")); return true; }
            byte[] data = exchange.getRequestBody().readNBytes(1024 * 1024 + 1);
            if (data.length > 1024 * 1024) { json(exchange, 413, Map.of("error", "REQUEST_TOO_LARGE")); return true; }
            Object request;
            try {
                if (operation.request() == null) {
                    request = data.length == 0 ? payloadMapper.readValue("{}", operation.service().requestType())
                            : payloadMapper.readValue(data, operation.service().requestType());
                } else {
                    request = operation.request().bind(payloadMapper, path, query(exchange),
                            data.length == 0 ? null : payloadMapper.readTree(data));
                }
            } catch (IOException | IllegalArgumentException | DateRejection invalid) {
                // a DateTime read alone (a path, query or body value) throws the DateRejection itself, unwrapped
                if (decimalOverflow(invalid)) {
                    problem(exchange, 400, AmountException.ARITHMETIC);
                    return true;
                }
                var instant = SppDateTimeJson.rejection(invalid);
                if (instant != null) { problem(exchange, operation.catalog().statusOf(instant.code()), instant.code()); return true; }
                problem(exchange, 400, "MALFORMED_REQUEST");
                return true;
            } catch (RuntimeException failure) {
                payloadFailure(exchange, operation, failure);
                return true;
            }
            String language = exchange.getRequestHeaders().getFirst("Accept-Language");
            byte[] reply;
            try {
                var rendered = invoke(exchange, operation.service(), request, language, data);
                var outcome = BusinessChecks.scenarioResult();
                if (!outcome.passed()) {
                    problem(exchange, operation.catalog().statusOf(outcome.code()), outcome.code());
                    return true;
                }
                try {
                    Object participants = rendered.participants();
                    reply = payloadMapper.writeValueAsBytes(operation.reply() == null ? participants
                            : operation.reply().project(participants, language));
                } catch (com.fasterxml.jackson.core.JsonProcessingException | RuntimeException | Error failure) {
                    rendered.failed(failure);
                    throw failure;
                }
            } catch (com.fasterxml.jackson.core.JsonProcessingException | RuntimeException failure) {
                payloadFailure(exchange, operation, failure);
                return true;
            }
            writeJson(exchange, 200, "application/json; charset=utf-8", reply);
            return true;
        }
        if (knownPath) problem(exchange, 405, "METHOD_NOT_ALLOWED");
        return knownPath;
    }

    private void payloadFailure(HttpExchange exchange, HttpPayloadRoute operation, Exception failure) throws IOException {
        var verdict = FailureClassification.verdict(failure);
        switch (verdict.kind()) {
            case OUTCOME_UNKNOWN -> unavailable(exchange, FailureClassification.OUTCOME_UNKNOWN, failure);
            case INFRA_UNAVAILABLE -> unavailable(exchange, FailureClassification.INFRA_UNAVAILABLE, failure);
            case REQUEST_FAILED, INTERNAL_FAILURE -> {
                if (referenceCycle(failure)) problem(exchange, 500, com.servpp.service.ngr.ModelFacts.REFERENCE_CYCLE);
                else if (verdict.kind() == FailureClassification.Kind.REQUEST_FAILED)
                    problem(exchange, operation.catalog().statusOf(verdict.rejectionCode()), verdict.rejectionCode());
                else internalFailure(exchange, failure);
            }
        }
    }

    private static Map<String, String> query(HttpExchange exchange) {
        String raw = exchange.getRequestURI().getRawQuery();
        if (raw == null) return Map.of();
        var query = new LinkedHashMap<String, String>();
        for (String parameter : raw.split("&")) {
            String[] parts = parameter.split("=", 2);
            query.putIfAbsent(URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
                    parts.length == 1 ? "" : URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
        }
        return query;
    }

    private void problem(HttpExchange exchange, int status, String code) throws IOException {
        var body = mapper.createObjectNode();
        body.put("type", "about:blank");
        body.put("title", "Business rejection");
        body.put("status", status);
        body.put("detail", code);
        body.put("instance", exchange.getRequestURI().getPath());
        body.put("code", code);
        writeJson(exchange, status, "application/problem+json", mapper.writeValueAsBytes(body));
    }

    /**
     * 503 problem+json for an infrastructure failure or an unknown outcome on the REST route, with the code and the
     * retry advice of the envelope route. The detail is the simple class name of the root cause: a driver or transport
     * message names hosts, URLs and SQL text, and stays out of the reply.
     */
    private void unavailable(HttpExchange exchange, String code, Throwable failure) throws IOException {
        var body = mapper.createObjectNode();
        body.put("type", "about:blank");
        body.put("title", "Service unavailable");
        body.put("status", 503);
        body.put("detail", rootType(failure));
        body.put("instance", exchange.getRequestURI().getPath());
        body.put("code", code);
        body.put("retry", "same-request-key");
        exchange.getResponseHeaders().set("Retry-After", "1");
        writeJson(exchange, 503, "application/problem+json", mapper.writeValueAsBytes(body));
    }

    private static String rootType(Throwable failure) {
        Throwable root = failure;
        var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable, Boolean>());
        while (seen.add(root) && root.getCause() != null && !seen.contains(root.getCause())) root = root.getCause();
        return root.getClass().getSimpleName();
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
        writeJson(exchange, status, "application/json; charset=utf-8", mapper.writeValueAsBytes(value));
    }

    private void writeJson(HttpExchange exchange, int status, String contentType, byte[] data) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, data.length); exchange.getResponseBody().write(data); exchange.close();
    }

    /** A stored participant whose facts refer back to it was refused inside the transaction: one code, status 500. */
    private static boolean referenceCycle(Throwable failure) {
        java.util.Set<Throwable> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (Throwable current = failure; current != null && seen.add(current); current = current.getCause())
            if (current instanceof IllegalStateException
                    && com.servpp.service.ngr.ModelFacts.REFERENCE_CYCLE.equals(current.getMessage())) return true;
        return false;
    }
}
