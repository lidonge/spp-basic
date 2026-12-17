package com.servpp.lang.models.app;

import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppEnum;
import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.SppService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * APP-layer interface declarations: how a front-end scenario is exposed over HTTP. Interface technology (verbs,
 * paths, query parameters, wire names and nesting, rejection status codes) is declared with APP annotations and never
 * appears in SPP.
 *
 * <pre>
 * &#64;parameter(path="{id}/Deposit/Initiate", method="POST")                          // verb and path
 * &#64;payload(request="order.facilityId=path.id, order.amount=body.Transaction.Amount, order.days=query.days",
 *           response="Reference=deposit.depositId, Transaction.Amount=deposit.amount")  // wire shaping
 * { initiateDeposit; }
 * &#64;rejectionStatus(FACILITY_NOT_FOUND="404", fallback="400") { }                   // domain wide
 * </pre>
 *
 * A request entry is {@code participant.field=source}; the source is {@code path.NAME}, {@code query.NAME},
 * {@code body.A.B} (nested wire name) or {@code generate.uuid} (a server generated instance reference). A response entry is {@code wire.name=participant.field}; dotted wire names
 * produce nested objects.
 */
public final class InterfaceDeclarations {
    public static final String PARAMETER = "parameter";
    public static final String PAYLOAD = "payload";
    public static final String REJECTION_STATUS = "rejectionStatus";
    public static final String FALLBACK = "fallback";
    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");

    /** {@code kind} is path, query or body. */
    public record RequestEntry(String participant, String field, String kind, String name) { }

    public record ResponseEntry(String wireName, String participant, String field) { }

    public record Operation(String method, String path, List<RequestEntry> request, List<ResponseEntry> response) {
        public boolean hasRequestMapping() { return !request.isEmpty(); }
        public List<String> queryNames() {
            return request.stream().filter(entry -> entry.kind().equals("query")).map(RequestEntry::name).distinct().toList();
        }
    }

    private InterfaceDeclarations() { }

    /** Public OpenAPI grouping is independent of routing and payload mapping. */
    public static String tag(SppService service, String domain) {
        var parameter = find(service, PARAMETER);
        String tag = parameter == null ? null : parameter.getParameters().get("tag");
        return tag == null || tag.isBlank() ? domain : tag.strip();
    }

    /** The declared interface of a service, or null when it has neither a parameter nor a payload annotation. */
    public static Operation operation(SppService service) {
        AnnotationDefine parameter = find(service, PARAMETER);
        AnnotationDefine payload = find(service, PAYLOAD);
        String method = parameter == null ? null : parameter.getParameters().get("method");
        if (payload == null && method == null && (parameter == null || parameter.getParameters().get("path") == null))
            return null;
        return new Operation(method == null ? null : method.toUpperCase(),
                parameter == null ? null : parameter.getParameters().get("path"),
                payload == null ? List.of() : parseRequest(payload.getParameters().get("request")),
                payload == null ? List.of() : parseResponse(payload.getParameters().get("response")));
    }

    /**
     * Rejection code to HTTP status. A rejection reaches the runtime by its wire code, so a status declared by enum
     * member name also applies to every wire code of that member; a key declared literally always wins. The
     * {@link #FALLBACK} key is not in the map; see {@link #fallbackStatus}.
     */
    public static Map<String, Integer> rejectionStatuses(SppDomain domain) {
        Map<String, Integer> statuses = new TreeMap<>();
        for (AnnotationDefine define : domainAnnotations(domain, REJECTION_STATUS))
            define.getParameters().forEach((code, status) -> {
                if (!code.equals(FALLBACK)) statuses.put(code, Integer.parseInt(status.trim()));
            });
        Map<String, Integer> derived = new TreeMap<>();
        for (var unit : domain.getMapsOfClass().values())
            if (unit instanceof SppEnum en) for (var item : en.getItems()) {
                Integer status = statuses.get(item.getName());
                if (status != null) for (String wire : item.getWireValues()) derived.putIfAbsent(wire, status);
            }
        derived.forEach(statuses::putIfAbsent);
        return statuses;
    }

    public static boolean hasOptimisticRetry(SppDomain domain) {
        return domain != null && !domainAnnotations(domain, "optimisticRetry").isEmpty();
    }

    public static int optimisticRetries(SppDomain domain) {
        if (!hasOptimisticRetry(domain)) return 3;
        var config = domainAnnotations(domain, "optimisticRetry").getFirst().getParameters();
        String count = config.get("retries");
        if (config.size() != 1 || count == null || !count.matches("[0-9]{1,9}"))
            throw new IllegalArgumentException("@optimisticRetry requires retries as a non-negative integer (up to nine digits).");
        return Integer.parseInt(count);
    }

    public static Integer fallbackStatus(SppDomain domain) {
        for (AnnotationDefine define : domainAnnotations(domain, REJECTION_STATUS)) {
            String value = define.getParameters().get(FALLBACK);
            if (value != null) return Integer.parseInt(value.trim());
        }
        return null;
    }

    public static List<RequestEntry> parseRequest(String text) {
        List<RequestEntry> entries = new ArrayList<>();
        for (String item : split(text)) {
            int eq = item.indexOf('=');
            if (eq < 0) throw new IllegalArgumentException("request entry needs participant.field=source: " + item);
            String[] target = item.substring(0, eq).trim().split("\\.", 2);
            String source = item.substring(eq + 1).trim();
            int dot = source.indexOf('.');
            if (target.length != 2 || dot < 0)
                throw new IllegalArgumentException("request entry needs participant.field=source: " + item);
            entries.add(new RequestEntry(target[0], target[1], source.substring(0, dot), source.substring(dot + 1)));
        }
        return List.copyOf(entries);
    }

    public static List<ResponseEntry> parseResponse(String text) {
        List<ResponseEntry> entries = new ArrayList<>();
        for (String item : split(text)) {
            int eq = item.indexOf('=');
            if (eq < 0) throw new IllegalArgumentException("response entry needs wire.name=participant.field: " + item);
            String[] source = item.substring(eq + 1).trim().split("\\.", 2);
            if (source.length != 2)
                throw new IllegalArgumentException("response entry needs wire.name=participant.field: " + item);
            entries.add(new ResponseEntry(item.substring(0, eq).trim(), source[0], source[1]));
        }
        return List.copyOf(entries);
    }

    private static List<String> split(String text) {
        if (text == null || text.isBlank()) return List.of();
        List<String> items = new ArrayList<>();
        for (String item : text.split(",")) if (!item.isBlank()) items.add(item.trim());
        return items;
    }

    private static AnnotationDefine find(SppService service, String name) {
        if (service.getAnnotations() == null) return null;
        for (AnnotationDefine define : service.getAnnotations()) if (name.equals(define.getName())) return define;
        return null;
    }

    private static List<AnnotationDefine> domainAnnotations(SppDomain domain, String name) {
        List<AnnotationDefine> found = new ArrayList<>();
        collect(domain.getRuleBlock().getAppAnnotationList(), name, found);
        return found;
    }

    private static void collect(List<? extends com.servpp.lang.models.IComponent> annotations, String name,
                                List<AnnotationDefine> found) {
        for (var component : annotations) {
            AppAnnotation annotation = (AppAnnotation) component;
            for (AnnotationDefine define : annotation.getAnnotationDefineList())
                if (name.equals(define.getName())) found.add(define);
            collect(annotation.getChildren(), name, found);
        }
    }

    /** Compile-time checks of the declarations of one domain. */
    public static List<String> validate(SppDomain domain) {
        List<String> errors = new ArrayList<>();
        if (domainAnnotations(domain, "optimisticRetry").size() > 1) errors.add("Duplicate @optimisticRetry.");
        try { optimisticRetries(domain); }
        catch (IllegalArgumentException invalid) { errors.add(invalid.getMessage()); }
        Set<String> codes = new java.util.HashSet<>();
        codes.add("PERSISTENCE_VERSION_CONFLICT");
        for (var unit : domain.getMapsOfClass().values())
            if (unit instanceof SppEnum en) en.getItems().forEach(item -> { codes.add(item.getName()); codes.addAll(item.getWireValues()); });
        for (AnnotationDefine define : domainAnnotations(domain, REJECTION_STATUS))
            define.getParameters().forEach((code, status) -> {
                if (!isStatus(status)) errors.add("rejectionStatus " + code + " must be an HTTP status 100..599: " + status + ".");
                else if (!code.equals(FALLBACK) && !codes.contains(code))
                    errors.add("rejectionStatus " + code + " is not a member of any enum in domain " + domain.getName() + ".");
            });
        errors.addAll(sharedWireCodeConflicts(domain));
        for (var unit : domain.getMapsOfClass().values()) {
            if (!(unit instanceof SppService service)) continue;
            Operation operation;
            try {
                operation = operation(service);
            } catch (IllegalArgumentException failure) {
                errors.add("Service " + service.getFuncName() + " " + failure.getMessage() + ".");
                continue;
            }
            if (operation == null) continue;
            String name = "Service " + service.getFuncName();
            if (operation.method() != null && !METHODS.contains(operation.method()))
                errors.add(name + " declares unsupported HTTP method " + operation.method() + ".");
            Set<String> placeholders = placeholders(operation.path());
            Map<String, SppLocalVar> participants = new LinkedHashMap<>();
            for (SppLocalVar variable : service.getServiceBody().getSppLocalVarList()) participants.put(variable.getName(), variable);
            Set<String> usedPath = new java.util.HashSet<>();
            for (RequestEntry entry : operation.request()) {
                checkField(name, "request", entry.participant(), entry.field(), participants, errors);
                switch (entry.kind()) {
                    case "path" -> {
                        usedPath.add(entry.name());
                        if (!placeholders.contains(entry.name()))
                            errors.add(name + " request maps path." + entry.name() + " but the path has no {" + entry.name() + "}.");
                    }
                    case "query" -> { }
                    case "generate" -> {
                        if (!entry.name().equals("uuid"))
                            errors.add(name + " request can only generate uuid, not " + entry.name() + ".");
                    }
                    case "body" -> {
                        if (operation.method() != null && (operation.method().equals("GET") || operation.method().equals("DELETE")))
                            errors.add(name + " maps body." + entry.name() + " but " + operation.method() + " carries no body.");
                    }
                    default -> errors.add(name + " request source must be path., query., body. or generate.uuid: " + entry.kind() + "." + entry.name() + ".");
                }
            }
            if (!operation.request().isEmpty()) for (String placeholder : placeholders)
                if (!usedPath.contains(placeholder))
                    errors.add(name + " path {" + placeholder + "} is not mapped by a request entry.");
            for (ResponseEntry entry : operation.response())
                checkField(name, "response", entry.participant(), entry.field(), participants, errors);
        }
        return errors;
    }

    /** Two members declared with different statuses cannot both apply to the one wire code they share. */
    private static List<String> sharedWireCodeConflicts(SppDomain domain) {
        Map<String, Integer> declared = new java.util.HashMap<>();
        for (AnnotationDefine define : domainAnnotations(domain, REJECTION_STATUS))
            define.getParameters().forEach((code, status) -> {
                if (!code.equals(FALLBACK) && isStatus(status)) declared.put(code, Integer.parseInt(status.trim()));
            });
        Map<String, String> owner = new TreeMap<>();
        List<String> errors = new ArrayList<>();
        for (var unit : domain.getMapsOfClass().values())
            if (unit instanceof SppEnum en) for (var item : en.getItems()) {
                Integer status = declared.get(item.getName());
                if (status == null) continue;
                for (String wire : item.getWireValues()) {
                    if (declared.containsKey(wire)) continue;
                    String previous = owner.putIfAbsent(wire, item.getName());
                    if (previous != null && !previous.equals(item.getName()) && !declared.get(previous).equals(status))
                        errors.add("rejectionStatus " + previous + " and " + item.getName() + " share the wire code " + wire
                                + " but declare different statuses; declare " + wire + " itself.");
                }
            }
        return errors;
    }

    private static void checkField(String service, String side, String participant, String field,
                                   Map<String, SppLocalVar> participants, List<String> errors) {
        SppLocalVar variable = participants.get(participant);
        if (variable == null) {
            errors.add(service + " " + side + " mapping names unknown participant " + participant + ".");
            return;
        }
        if (variable.getType() instanceof SppClass type && type.getField(field.split("\\.")[0]) == null)
            errors.add(service + " " + side + " mapping names unknown field " + participant + "." + field + ".");
    }

    public static Set<String> placeholders(String path) {
        Set<String> names = new java.util.LinkedHashSet<>();
        if (path == null) return names;
        var matcher = java.util.regex.Pattern.compile("\\{(\\w+)}").matcher(path);
        while (matcher.find()) names.add(matcher.group(1));
        return names;
    }

    private static boolean isStatus(String text) {
        try {
            int status = Integer.parseInt(text.trim());
            return status >= 100 && status <= 599;
        } catch (NumberFormatException failure) {
            return false;
        }
    }
}
