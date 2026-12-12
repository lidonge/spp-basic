package com.servpp.service.interfaces;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Typed form of the APP interface declarations (constructed by the generated {@code <Domain>Interface}): which HTTP method and
 * path reaches which scenario, how path, query and body map to request participants, how the response is shaped with
 * wire names, and which HTTP status a business rejection code maps to.
 */
public final class InterfaceCatalog {
    /** {@code kind} is path, query or body; the target is a field of a request participant. */
    public record Input(String participant, String field, String kind, String name) { }

    public record Output(String wireName, String participant, String field) { }

    /** {@code presenter} renders the localized reply of the scenario; null when the APP declares no reply formats. */
    public record Operation(String service, String requestClass, String method, String path, List<Input> inputs,
                            List<Output> outputs, ReplyPresenter presenter) {
        public Operation(String service, String requestClass, String method, String path, List<Input> inputs,
                         List<Output> outputs) { this(service, requestClass, method, path, inputs, outputs, null); }
        public boolean shapesRequest() { return !inputs.isEmpty(); }
    }

    private final List<Operation> operations;
    private final Map<String, Integer> statuses;
    private final Integer fallback;

    public InterfaceCatalog(List<Operation> operations, Map<String, Integer> statuses, Integer fallback) {
        this.operations = List.copyOf(operations);
        this.statuses = Map.copyOf(statuses);
        this.fallback = fallback;
    }

    public List<Operation> operations() { return operations; }

    /** The status of a business rejection: the declared one, else the declared fallback, else 400. */
    public int statusOf(String rejectionCode) {
        Integer declared = statuses.get(rejectionCode);
        return declared != null ? declared : fallback != null ? fallback : 400;
    }

    /** Merges the catalogs of several domains composed in one application. */
    public static InterfaceCatalog merge(List<InterfaceCatalog> catalogs) {
        List<Operation> operations = new ArrayList<>();
        Map<String, Integer> statuses = new LinkedHashMap<>();
        Integer fallback = null;
        for (InterfaceCatalog catalog : catalogs) {
            operations.addAll(catalog.operations);
            statuses.putAll(catalog.statuses);
            if (catalog.fallback != null) fallback = catalog.fallback;
        }
        return new InterfaceCatalog(operations, statuses, fallback);
    }

    static Pattern pattern(String template) {
        return Pattern.compile("^" + template.replaceAll("\\{\\w+}", "([^/]+)") + "$");
    }

    static List<String> placeholders(String template) {
        List<String> names = new ArrayList<>();
        var matcher = Pattern.compile("\\{(\\w+)}").matcher(template);
        while (matcher.find()) names.add(matcher.group(1));
        return names;
    }
}
