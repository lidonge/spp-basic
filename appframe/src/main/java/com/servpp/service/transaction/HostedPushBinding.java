package com.servpp.service.transaction;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servpp.calc.CanonicalJson;
import com.servpp.hosted.spi.PushDecimal;
import com.servpp.hosted.spi.PushEncoding;
import com.servpp.service.repository.ObjectPropertyAccess;
import com.servpp.service.runtime.ClassMemo;
import com.servpp.service.runtime.ScheduledServices;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Deployment binding for an APP push group. Generated calls use the local body when unbound. */
public final class HostedPushBinding {
    public interface GeneratedService {
        boolean hasHostedPushBinding();
    }

    private static final ClassMemo<Method> SETTERS = new ClassMemo<>();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, HostedPushBinding> BINDINGS = new ConcurrentHashMap<>();

    private record Field(String path, String owner, PushEncoding.Field wire) { }
    private record Projection(List<Field> fields, List<PushEncoding.Field> schema, List<String> outputs, Map<String, Class<?>> scheduleResults) { }

    private final String domain;
    private final PushEncoding encoding;
    private final Map<String, Projection> services;
    private final URI endpoint;
    private final String release;
    private final Duration timeout;
    private final QServiceClientSecurity security;
    private final HttpClient client;

    private HostedPushBinding(ClassLoader loader, String domain, String group, URI endpoint, String release,
                              Duration timeout, QServiceClientSecurity security) {
        if (!release.matches("[0-9a-f]{64}") || timeout.isNegative() || timeout.isZero())
            throw new IllegalArgumentException("PUSH_DEPLOYMENT_INVALID");
        this.domain = domain;
        this.endpoint = endpoint.resolve("/hosted/push/commands");
        security.requireEndpoint(this.endpoint);
        this.release = release;
        this.timeout = timeout;
        this.security = security;
        this.client = security.newHttpClient();
        String resource = "META-INF/spp/domains/" + domain + "/push-groups.json";
        try (var input = loader.getResourceAsStream(resource)) {
            if (input == null) throw new IllegalArgumentException("PUSH_SCHEMA_MISSING");
            JsonNode manifest = JSON.readTree(input);
            if (manifest.path("version").asInt() != 1 || !domain.equals(manifest.path("domain").asText()))
                throw new IllegalArgumentException("PUSH_SCHEMA_INVALID");
            JsonNode declaration = manifest.required("groups").required(group);
            encoding = PushEncoding.named(declaration.required("encoding").asText());
            var projections = new HashMap<String, Projection>();
            declaration.required("services").fields().forEachRemaining(entry ->
                    projections.put(entry.getKey(), projection(entry.getValue(), loader)));
            services = Map.copyOf(projections);
        } catch (IOException failure) {
            throw new IllegalArgumentException("PUSH_SCHEMA_INVALID", failure);
        }
    }

    /** Install a verified-release endpoint during application bootstrap. Close to remove this binding. */
    public static AutoCloseable install(ClassLoader loader, String domain, String group, URI endpoint, String release,
                                        Duration timeout, QServiceClientSecurity security) {
        String id = domain + "." + group;
        var binding = new HostedPushBinding(loader, domain, group, endpoint, release, timeout, security);
        if (BINDINGS.putIfAbsent(id, binding) != null) {
            binding.client.close();
            throw new IllegalStateException("PUSH_GROUP_ALREADY_BOUND");
        }
        return () -> {
            if (BINDINGS.remove(id, binding)) binding.client.close();
        };
    }

    public static boolean isBound(String domain, String group) {
        return BINDINGS.containsKey(domain + "." + group);
    }

    /** Called from the normal generated atomic-service body. */
    public static boolean invoke(String domain, String group, String service, String[] names, Object[] arguments) {
        var binding = BINDINGS.get(domain + "." + group);
        if (binding == null) return false;
        var parameters = new HashMap<String, Object>();
        for (int index = 0; index < names.length; index++) parameters.put(names[index], arguments[index]);
        binding.invoke(service, parameters);
        return true;
    }

    private void invoke(String service, Map<String, Object> parameters) {
        var projection = services.get(service);
        if (projection == null) throw new IllegalStateException("PUSH_SERVICE_MISSING");
        var values = projection.fields().stream().map(field -> wire(field.wire().kind(),
                ObjectPropertyAccess.read(parameters, field.path()))).toList();
        var bounds = new ArrayList<Map<String, Object>>();
        for (var bound : QuantumInvocationBounds.current()) {
            if (bound.minimum() == null && bound.maximum() == null) continue;
            var field = projection.fields().stream().filter(candidate -> candidate.owner() != null
                    && ObjectPropertyAccess.read(parameters, candidate.owner()) == bound.participant()).findFirst()
                    .orElseThrow(() -> new IllegalStateException("QUANTUM_BOUND_PARTICIPANT_NOT_PROJECTED"));
            var interval = new LinkedHashMap<String, Object>();
            interval.put("target", field.owner());
            interval.put("property", bound.property());
            interval.put("min", QuantumInvocationBounds.decimal(bound.minimum()));
            interval.put("max", QuantumInvocationBounds.decimal(bound.maximum()));
            bounds.add(interval);
        }
        String key = UUID.randomUUID().toString();
        byte[] body = CanonicalJson.encodeBusinessNumbers(Map.of("release", release, "key", key, "service", service,
                "input", Base64.getEncoder().encodeToString(encoding.encode(projection.schema(), values)), "bounds", bounds));
        var reply = post(body);
        if (reply.has("error")) throw new IllegalStateException(reply.required("error").required("code").asText());
        if (reply.has("code")) SourceTransactionBoundary.rejectCurrent(reply.required("code").asText());
        if (!reply.isObject() || reply.size() != projection.outputs().size())
            throw new IllegalStateException("PUSH_REPLY_INVALID");
        if (projection.scheduleResults().isEmpty()) {
            for (var path : projection.outputs()) assign(parameters, path, reply.required(path));
            return;
        }
        var results = new LinkedHashMap<String, Object>();
        projection.scheduleResults().forEach((name, type) -> {
            try {
                results.put(name, type.getConstructor().newInstance());
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("PUSH_SCHEDULE_RESULT_INVALID " + name, failure);
            }
        });
        for (var path : projection.outputs()) {
            int separator = path.indexOf('.');
            String root = separator < 0 ? path : path.substring(0, separator);
            assign(results.containsKey(root) ? results : parameters, path, reply.required(path));
        }
        results.forEach((name, result) -> ScheduledServices.publish(domain, name, result));
    }

    private JsonNode post(byte[] body) {
        try {
            var request = HttpRequest.newBuilder(endpoint).timeout(timeout).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body));
            security.authorize(request);
            var response = client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
            QServiceClientSecurity.requireAuthorized(response.statusCode(), "QService push");
            if (response.statusCode() != 200) throw new IllegalStateException("QService push HTTP " + response.statusCode());
            return JSON.readTree(response.body());
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("QService push interrupted", failure);
        } catch (IOException failure) {
            throw new IllegalStateException("QService push I/O failed", failure);
        }
    }

    private static Projection projection(JsonNode service, ClassLoader loader) {
        var fields = new ArrayList<Field>();
        service.required("inputs").forEach(field -> {
            String type = field.required("type").asText();
            PushEncoding.Kind kind = field.has("members") ? PushEncoding.Kind.ENUM : switch (type) {
                case "boolean" -> PushEncoding.Kind.BOOLEAN;
                case "short", "int" -> PushEncoding.Kind.INTEGER;
                case "long" -> PushEncoding.Kind.LONG;
                case "BigDecimal", "java.math.BigDecimal", "decimal" -> PushEncoding.Kind.DECIMAL;
                case "String" -> PushEncoding.Kind.STRING;
                default -> throw new IllegalArgumentException("PUSH_SCHEMA_INVALID");
            };
            var members = new ArrayList<String>();
            field.path("members").forEach(member -> members.add(member.asText()));
            var decimal = kind == PushEncoding.Kind.DECIMAL
                    ? new PushDecimal(field.required("precision").asInt(), field.required("scale").asInt()) : null;
            var wire = new PushEncoding.Field(kind, field.path("nullable").asBoolean(),
                    field.path("length").asInt(255), decimal, members);
            fields.add(new Field(field.required("path").asText(), field.path("keyOwner").asText(null), wire));
        });
        var outputs = new ArrayList<String>();
        service.required("outputs").forEach(output -> outputs.add(output.asText()));
        var scheduleResults = new LinkedHashMap<String, Class<?>>();
        service.path("scheduleResults").fields().forEachRemaining(result -> {
            try {
                scheduleResults.put(result.getKey(), Class.forName(result.getValue().asText(), false, loader));
            } catch (ClassNotFoundException failure) {
                throw new IllegalArgumentException("PUSH_SCHEDULE_RESULT_INVALID", failure);
            }
        });
        return new Projection(List.copyOf(fields), fields.stream().map(Field::wire).toList(), List.copyOf(outputs),
                Map.copyOf(scheduleResults));
    }

    private static Object wire(PushEncoding.Kind kind, Object value) {
        if (value == null) return null;
        return switch (kind) {
            case ENUM -> value.toString();
            case INTEGER -> ((Number) value).intValue();
            case LONG -> ((Number) value).longValue();
            case DECIMAL -> QuantumInvocationBounds.decimal(value);
            default -> value;
        };
    }

    private static void assign(Map<String, Object> parameters, String path, JsonNode value) {
        int split = path.lastIndexOf('.');
        if (split < 0) throw new IllegalStateException("PUSH_REPLY_PATH_INVALID " + path);
        Object owner = ObjectPropertyAccess.read(parameters, path.substring(0, split));
        String setter = "set" + capitalize(path.substring(split + 1));
        var method = SETTERS.get(owner.getClass(), setter, name -> Arrays.stream(owner.getClass().getMethods())
                .filter(candidate -> candidate.getName().equals(name) && candidate.getParameterCount() == 1)
                .findFirst().orElse(null));
        if (method == null) throw new IllegalStateException("PUSH_REPLY_PATH_INVALID " + path);
        try {
            var type = JSON.constructType(method.getGenericParameterTypes()[0]);
            Object decoded = JSON.convertValue(value, type);
            method.invoke(owner, decoded);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("PUSH_REPLY_PATH_INVALID " + path, failure);
        }
    }

    private static String capitalize(String value) {
        return Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }
}
