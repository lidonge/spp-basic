package com.servpp.service.interfaces;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.beans.IntrospectionException;
import java.beans.PropertyDescriptor;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Framework-neutral HTTP front for generated scenarios, driven only by the APP interface declarations: routes by
 * method and path template, binds path, query and body to request participants, shapes the response with the declared
 * wire names, and maps a business rejection to the declared HTTP status. No business rule lives here. Hosts (JDK
 * HttpServer, Spring, a servlet) only translate their request into {@link #handle}.
 */
public final class InterfaceDispatcher {
    public record Reply(int status, JsonNode body) { }

    private record Route(InterfaceCatalog.Operation operation, Pattern pattern, List<String> names) { }

    private final InterfaceCatalog catalog;
    private final ScenarioExecutor executor;
    private final ObjectMapper json;
    private final List<Route> routes = new ArrayList<>();

    public InterfaceDispatcher(InterfaceCatalog catalog, ScenarioExecutor executor, ObjectMapper json) {
        this.catalog = catalog;
        this.executor = executor;
        this.json = DecimalJson.configure(json);
        for (var operation : catalog.operations()) {
            if (operation.path() == null) continue;
            routes.add(new Route(operation, InterfaceCatalog.pattern(operation.path()),
                    InterfaceCatalog.placeholders(operation.path())));
        }
        // Literal paths win over templates that could also match them.
        routes.sort(Comparator.comparingInt(route -> route.names().size()));
    }

    public Reply handle(String method, String path, Map<String, String> query, JsonNode body) {
        boolean pathMatched = false;
        for (Route route : routes) {
            var matcher = route.pattern().matcher(path);
            if (!matcher.matches()) continue;
            pathMatched = true;
            if (!route.operation().method().equalsIgnoreCase(method)) continue;
            Map<String, String> pathValues = new HashMap<>();
            for (int i = 0; i < route.names().size(); i++)
                pathValues.put(route.names().get(i), URLDecoder.decode(matcher.group(i + 1), StandardCharsets.UTF_8));
            try {
                return run(route.operation(), pathValues, query == null ? Map.of() : query,
                        body == null ? json.createObjectNode() : body);
            } catch (MalformedRequest failure) {
                return error(400, "MALFORMED_REQUEST", failure.getMessage());
            } catch (RuntimeException failure) {
                return error(500, "TECHNICAL_FAILURE", String.valueOf(failure.getMessage()));
            }
        }
        return pathMatched ? error(405, "METHOD_NOT_ALLOWED", method + " " + path)
                : error(404, "NO_SUCH_OPERATION", method + " " + path);
    }

    private static final class MalformedRequest extends RuntimeException {
        MalformedRequest(String message, Throwable cause) { super(message, cause); }
    }

    private Reply run(InterfaceCatalog.Operation operation, Map<String, String> path, Map<String, String> query,
                      JsonNode body) {
        Object request = request(operation, path, query, body);
        var outcome = executor.execute(operation.service(), request);
        if (!outcome.passed()) return error(catalog.statusOf(outcome.code()), outcome.code(), "Business rejection " + outcome.code());
        JsonNode tree = json.valueToTree(request);
        return new Reply(200, operation.outputs().isEmpty() ? tree : shape(operation, tree));
    }

    private Object request(InterfaceCatalog.Operation operation, Map<String, String> path, Map<String, String> query,
                           JsonNode body) {
        try {
            Class<?> type = Class.forName(operation.requestClass(), true, Thread.currentThread().getContextClassLoader());
            Object request = type.getDeclaredConstructor().newInstance();
            instantiateParticipants(request);
            ObjectNode patch = json.createObjectNode();
            JsonNode known = json.valueToTree(request);
            if (!operation.shapesRequest()) {
                if (body.isObject()) patch.setAll((ObjectNode) body);
            } else for (var input : operation.inputs()) {
                JsonNode value = switch (input.kind()) {
                    case "path" -> path.containsKey(input.name()) ? json.getNodeFactory().textNode(path.get(input.name())) : null;
                    case "query" -> query.containsKey(input.name()) ? json.getNodeFactory().textNode(query.get(input.name())) : null;
                    case "generate" -> json.getNodeFactory().textNode(java.util.UUID.randomUUID().toString());
                    default -> wire(body, input.name());
                };
                if (value != null && !value.isNull()) set(patch, property(known, input.participant()) + "." + input.field(), value);
            }
            try {
                return json.readerForUpdating(request).readValue(patch);
            } catch (java.io.IOException | IllegalArgumentException failure) {
                throw new MalformedRequest("Request does not fit the declared fields: " + failure.getMessage(), failure);
            }
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot create request " + operation.requestClass(), failure);
        }
    }

    /** Output participants are filled by the scenario, so every participant of the request starts as an empty instance. */
    private static void instantiateParticipants(Object request) throws ReflectiveOperationException {
        try {
            for (PropertyDescriptor property : com.servpp.service.runtime.BeanProperties.of(request.getClass())) {
                Class<?> type = property.getPropertyType();
                if (property.getWriteMethod() == null || type.isPrimitive() || type.isEnum() || type.isInterface()
                        || type.getName().startsWith("java.")) continue;
                try {
                    property.getWriteMethod().invoke(request, type.getDeclaredConstructor().newInstance());
                } catch (NoSuchMethodException none) {
                    // not a plain participant
                }
            }
        } catch (IntrospectionException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private JsonNode shape(InterfaceCatalog.Operation operation, JsonNode tree) {
        ObjectNode shaped = json.createObjectNode();
        for (var output : operation.outputs()) {
            JsonNode value = wire(tree.path(property(tree, output.participant())), output.field());
            if (value != null && !value.isNull() && !value.isMissingNode()) set(shaped, output.wireName(), value);
        }
        return shaped;
    }

    /**
     * The request property of a participant. The compiler addresses a participant by its short name, or by its type
     * name when it has none; the request property is the same name in lower camel case. An exact match wins, else the
     * one property that differs only in the case of its first letter.
     */
    private static String property(JsonNode request, String participant) {
        if (request.has(participant)) return participant;
        String found = null;
        for (var names = request.fieldNames(); names.hasNext(); ) {
            String name = names.next();
            if (name.equalsIgnoreCase(participant)) {
                if (found != null) return participant;
                found = name;
            }
        }
        return found == null ? participant : found;
    }

    /** Reads a dotted wire path out of a JSON tree; null when absent. */
    private static JsonNode wire(JsonNode node, String dotted) {
        JsonNode current = node;
        for (String part : dotted.split("\\.")) {
            if (current == null || !current.has(part)) return null;
            current = current.get(part);
        }
        return current;
    }

    /** Writes a value at a dotted path, creating nested objects. */
    private static void set(ObjectNode root, String dotted, JsonNode value) {
        String[] parts = dotted.split("\\.");
        ObjectNode current = root;
        for (int i = 0; i < parts.length - 1; i++) current = current.withObject("/" + parts[i]);
        current.set(parts[parts.length - 1], value);
    }

    private Reply error(int status, String code, String message) {
        ObjectNode body = json.createObjectNode();
        body.put("code", code).put("message", message);
        return new Reply(status, body);
    }
}
