package com.servpp.service.runtime;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.servpp.service.interfaces.DecimalJson;
import com.servpp.service.transaction.BusinessTransactionRejection;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * PHY adapter {@code openApiClient}: calls a remote REST service described like an OpenAPI operation (BIAN service
 * domains, other S++ APIs, any JSON REST service). It replaces nothing in SPP: the remote atomic keeps its
 * participants; this adapter only translates them.
 *
 * <pre>
 * remote lookupParty {
 *     adapter openApiClient;
 *     config baseUrl = "https://directory.example/api";
 *     config method = "GET";                                  // default POST
 *     config path = "/Party/{partyId}/Retrieve";
 *     config send = "path.partyId=PartyReference.partyId, query.view=PartyReference.view, body.Customer.Name=PartyReference.name";
 *     config receive = "PartyReference.name=Customer.Name, PartyReference.status=Status";
 *     config status = "404=ABSENT, 409=PARTY_CLOSED";          // ABSENT: leave participants unhydrated
 *     config bearerToken = "${directory.token}";               // or authHeaders = "com.acme.AuthHeaders"
 *     config idempotencyHeader = "Idempotency-Key";
 *     config retries = "2"; config backoffMillis = "200"; config timeoutMillis = "3000";
 * }
 * </pre>
 *
 * Participants are addressed by their simple class name (the S++ type name). Any 2xx is success. A status listed in
 * {@code status} is a business outcome: {@code ABSENT} leaves the participants as they are (the SPP decides with
 * identify or a check), any other value is a rejection code and aborts the scenario with that code. Every other status
 * is a technical failure. Without {@code send} a body method sends the first participant as JSON; without
 * {@code receive} the response body is hydrated into the first participant.
 */
public class OpenApiClientRemoteAdapter implements MethodAwareRemoteServiceAdapter {
    /** Supplies authentication headers for each call (bearer, signatures, mTLS-derived tokens). */
    public interface AuthHeaders {
        Map<String, String> headers(String serviceName);
    }

    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");
    private static final int DEFAULT_TIMEOUT_MILLIS = 5000;

    private final String serviceName;
    private final Map<String, String> configuration;
    private final ObjectMapper json;
    private final HttpClient http;
    private final AuthHeaders auth;
    private final String method;
    private final List<Entry> send;
    private final List<Entry> receive;
    private final Map<Integer, String> statuses;

    private record Entry(String left, String right) { }

    public OpenApiClientRemoteAdapter(PhysicalRuntimeCatalog.RemoteAdapter adapter) {
        this(adapter.serviceName(), adapter.configuration(), new ObjectMapper().findAndRegisterModules(),
                HttpClient.newHttpClient(), null);
    }

    public OpenApiClientRemoteAdapter(String serviceName, Map<String, String> configuration, ObjectMapper json,
                                      HttpClient http, AuthHeaders auth) {
        this.serviceName = serviceName;
        this.configuration = Map.copyOf(configuration);
        this.json = DecimalJson.configure(json).configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        this.http = http;
        this.auth = auth != null ? auth : configuredAuth(configuration.get("authHeaders"));
        this.method = configuration.getOrDefault("method", "POST").toUpperCase();
        this.send = entries(configuration.get("send"));
        this.receive = entries(configuration.get("receive"));
        this.statuses = new LinkedHashMap<>();
        for (Entry entry : entries(configuration.get("status")))
            try { statuses.put(Integer.parseInt(entry.left()), entry.right()); } catch (NumberFormatException ignored) { }
    }

    @Override public Set<String> serviceNames() { return Set.of(serviceName); }
    @Override public String implementationType() { return "openApiClient"; }
    @Override public Map<String, String> configuration() { return configuration; }

    @Override
    public List<String> validationErrors(String serviceName) {
        return validate(serviceName, configuration);
    }

    /** Static configuration checks, shared with the compiler's PHY validation. */
    public static List<String> validate(String serviceName, Map<String, String> configuration) {
        List<String> errors = new ArrayList<>();
        String prefix = "Remote service " + serviceName + " openApiClient adapter ";
        String base = configuration.get("baseUrl");
        if (base == null || base.isBlank()) errors.add(prefix + "must configure baseUrl.");
        else if (!base.contains("${")) {
            try {
                URI uri = URI.create(base);
                if (uri.getHost() == null || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())))
                    errors.add(prefix + "baseUrl must be an absolute http or https URI.");
            } catch (IllegalArgumentException invalid) {
                errors.add(prefix + "baseUrl is invalid: " + base + ".");
            }
        }
        String path = configuration.get("path");
        if (path == null || !path.startsWith("/")) errors.add(prefix + "must configure path starting with /.");
        String method = configuration.getOrDefault("method", "POST").toUpperCase();
        if (!METHODS.contains(method)) errors.add(prefix + "method must be one of " + METHODS + ".");
        java.util.Set<String> placeholders = new java.util.HashSet<>();
        var matcher = Pattern.compile("\\{(\\w+)}").matcher(path == null ? "" : path);
        while (matcher.find()) placeholders.add(matcher.group(1));
        java.util.Set<String> mapped = new java.util.HashSet<>();
        for (String entry : split(configuration.get("send"))) {
            String[] parts = entry.split("=", 2);
            if (parts.length != 2 || !parts[1].contains(".") || !Pattern.matches("(path|query|body)\\..+", parts[0]))
                errors.add(prefix + "send entry must be path.x|query.x|body.x=Participant.field: " + entry + ".");
            else if (parts[0].startsWith("path.")) mapped.add(parts[0].substring(5));
            else if (parts[0].startsWith("body.") && (method.equals("GET") || method.equals("DELETE")))
                errors.add(prefix + method + " carries no body: " + entry + ".");
        }
        if (!split(configuration.get("send")).isEmpty()) for (String placeholder : placeholders)
            if (!mapped.contains(placeholder)) errors.add(prefix + "path {" + placeholder + "} is not mapped by send.");
        for (String entry : split(configuration.get("receive"))) {
            String[] parts = entry.split("=", 2);
            if (parts.length != 2 || !parts[0].contains("."))
                errors.add(prefix + "receive entry must be Participant.field=wire.name: " + entry + ".");
        }
        for (String entry : split(configuration.get("status"))) {
            String[] parts = entry.split("=", 2);
            boolean ok = parts.length == 2 && !parts[1].isBlank();
            if (ok) try {
                int status = Integer.parseInt(parts[0].trim());
                ok = status >= 100 && status <= 599 && !(status >= 200 && status < 300);
            } catch (NumberFormatException invalid) { ok = false; }
            if (!ok) errors.add(prefix + "status entry must be a non-2xx HTTP status=ABSENT|REJECTION_CODE: " + entry + ".");
        }
        for (String key : List.of("timeoutMillis", "retries", "backoffMillis")) {
            String value = configuration.get(key);
            if (value != null && !value.contains("${") && !value.matches("\\d+"))
                errors.add(prefix + key + " must be a non-negative number.");
        }
        return List.copyOf(errors);
    }

    @Override
    public Object execute(String serviceName, Object... arguments) { return invoke(serviceName, arguments); }

    @Override
    public Object execute(String serviceName, Method method, Object... arguments) { return invoke(serviceName, arguments); }

    private Object invoke(String requested, Object[] arguments) {
        if (!serviceName.equals(requested))
            throw new IllegalArgumentException("Adapter for remote service " + serviceName + " cannot execute " + requested + ".");
        Object[] participants = arguments == null ? new Object[0] : arguments;
        HttpRequest request = request(participants);
        int attempts = 1 + Integer.parseInt(configuration.getOrDefault("retries", "0"));
        long backoff = Long.parseLong(configuration.getOrDefault("backoffMillis", "0"));
        IllegalStateException last = null;
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                int code = response.statusCode();
                if (code >= 200 && code < 300) {
                    hydrate(response.body(), participants);
                    return null;
                }
                String outcome = statuses.get(code);
                if (outcome != null) {
                    if (outcome.equals("ABSENT")) {
                        for (Object participant : participants) if (participant != null) ParticipantIdentity.confirm(participant, false);
                        return null;
                    }
                    throw new BusinessTransactionRejection(outcome);
                }
                last = new IllegalStateException("Remote service " + serviceName + " HTTP " + code + ": " + response.body());
                if (code != 502 && code != 503 && code != 504) throw last;
            } catch (IOException failure) {
                last = new IllegalStateException("Remote service " + serviceName + " HTTP call failed.", failure);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Remote service " + serviceName + " HTTP call interrupted.", interrupted);
            }
            if (attempt < attempts && backoff > 0) {
                try { Thread.sleep(backoff); } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw last;
                }
            }
        }
        throw last;
    }

    private HttpRequest request(Object[] participants) {
        String path = configuration.get("path");
        Map<String, String> query = new LinkedHashMap<>();
        ObjectNode body = json.createObjectNode();
        boolean bodyMethod = !(method.equals("GET") || method.equals("DELETE"));
        if (send.isEmpty()) {
            if (bodyMethod && participants.length > 0) body.setAll((ObjectNode) json.valueToTree(participants[0]));
        } else for (Entry entry : send) {
            JsonNode value = participantField(participants, entry.right());
            if (value == null || value.isNull()) continue;
            String[] target = entry.left().split("\\.", 2);
            switch (target[0]) {
                case "path" -> path = path.replace("{" + target[1] + "}", URLEncoder.encode(DecimalJson.text(value), StandardCharsets.UTF_8).replace("+", "%20"));
                case "query" -> query.put(target[1], DecimalJson.text(value));
                default -> set(body, target[1], value);
            }
        }
        StringBuilder url = new StringBuilder(trimTrailingSlash(configuration.get("baseUrl"))).append(path);
        char separator = '?';
        for (var parameter : query.entrySet()) {
            url.append(separator).append(URLEncoder.encode(parameter.getKey(), StandardCharsets.UTF_8)).append('=')
                    .append(URLEncoder.encode(parameter.getValue(), StandardCharsets.UTF_8));
            separator = '&';
        }
        var builder = HttpRequest.newBuilder(URI.create(url.toString())).timeout(timeout())
                .header("Accept", "application/json");
        HttpRequest.BodyPublisher publisher = HttpRequest.BodyPublishers.noBody();
        if (bodyMethod) {
            builder.header("Content-Type", "application/json");
            try { publisher = HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)); }
            catch (IOException failure) { throw new IllegalStateException(failure); }
        }
        builder.method(method, publisher);
        String bearer = configuration.get("bearerToken");
        if (bearer != null && !bearer.isBlank()) builder.header("Authorization", "Bearer " + bearer);
        if (auth != null) auth.headers(serviceName).forEach(builder::header);
        String idempotency = configuration.get("idempotencyHeader");
        if (idempotency != null && !idempotency.isBlank()) {
            var identity = OutboundRequestContext.current().orElse(null);
            builder.header(idempotency, identity == null ? java.util.UUID.randomUUID().toString() : identity.requestSerialNumber());
        }
        return builder.build();
    }

    private void hydrate(String body, Object[] participants) throws IOException {
        if (participants.length == 0 || body == null || body.isBlank()) return;
        JsonNode response = json.readTree(body);
        if (receive.isEmpty()) {
            ParticipantFacts.hydrate(participants[0], json.treeToValue(response, participants[0].getClass()));
            ParticipantIdentity.confirmFacts(participants[0]);
            return;
        }
        Map<Object, ObjectNode> patches = new LinkedHashMap<>();
        for (Entry entry : receive) {
            String[] target = entry.left().split("\\.", 2);
            Object participant = participantNamed(participants, target[0]);
            JsonNode value = wire(response, entry.right());
            if (participant == null || value == null || value.isNull()) continue;
            set(patches.computeIfAbsent(participant, key -> json.createObjectNode()), target[1], value);
        }
        for (var patch : patches.entrySet()) {
            // Hydration replaces every property, so start from a copy of the participant and apply only what was received.
            Object target = patch.getKey();
            Object merged = json.readerForUpdating(json.treeToValue(json.valueToTree(target), target.getClass()))
                    .readValue(patch.getValue());
            ParticipantFacts.hydrate(target, merged);
            ParticipantIdentity.confirmFacts(target);
        }
    }

    private JsonNode participantField(Object[] participants, String reference) {
        String[] parts = reference.split("\\.", 2);
        Object participant = participantNamed(participants, parts[0]);
        return participant == null ? null : wire(json.valueToTree(participant), parts[1]);
    }

    private static Object participantNamed(Object[] participants, String simpleName) {
        for (Object participant : participants)
            if (participant != null && participant.getClass().getSimpleName().equals(simpleName)) return participant;
        return null;
    }

    private static JsonNode wire(JsonNode node, String dotted) {
        JsonNode current = node;
        for (String part : dotted.split("\\.")) {
            if (current == null || !current.has(part)) return null;
            current = current.get(part);
        }
        return current;
    }

    private static void set(ObjectNode root, String dotted, JsonNode value) {
        String[] parts = dotted.split("\\.");
        ObjectNode current = root;
        for (int i = 0; i < parts.length - 1; i++) current = current.withObject("/" + parts[i]);
        current.set(parts[parts.length - 1], value);
    }

    private static String trimTrailingSlash(String base) {
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    private Duration timeout() {
        return Duration.ofMillis(Long.parseLong(configuration.getOrDefault("timeoutMillis", Integer.toString(DEFAULT_TIMEOUT_MILLIS))));
    }

    private static List<String> split(String text) {
        if (text == null || text.isBlank()) return List.of();
        List<String> items = new ArrayList<>();
        for (String item : text.split(",")) if (!item.isBlank()) items.add(item.trim());
        return items;
    }

    private static List<Entry> entries(String text) {
        List<Entry> entries = new ArrayList<>();
        for (String item : split(text)) {
            String[] parts = item.split("=", 2);
            if (parts.length == 2) entries.add(new Entry(parts[0].trim(), parts[1].trim()));
        }
        return List.copyOf(entries);
    }

    private static AuthHeaders configuredAuth(String className) {
        if (className == null || className.isBlank()) return null;
        try {
            return (AuthHeaders) Class.forName(className, true, Thread.currentThread().getContextClassLoader())
                    .getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException | ClassCastException failure) {
            throw new IllegalStateException("openApiClient authHeaders class cannot be created: " + className, failure);
        }
    }
}
