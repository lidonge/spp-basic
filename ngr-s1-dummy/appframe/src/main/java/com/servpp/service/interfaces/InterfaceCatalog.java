package com.servpp.service.interfaces;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * Runtime form of the APP interface declarations (generated {@code interface.properties}): which HTTP method and
 * path reaches which scenario, how path, query and body map to request participants, how the response is shaped with
 * wire names, and which HTTP status a business rejection code maps to.
 */
public final class InterfaceCatalog {
    /** {@code kind} is path, query or body; the target is a field of a request participant. */
    public record Input(String participant, String field, String kind, String name) { }

    public record Output(String wireName, String participant, String field) { }

    public record Operation(String service, String requestClass, String method, String path, List<Input> inputs,
                            List<Output> outputs) {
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

    public static InterfaceCatalog load(InputStream stream) throws IOException {
        Properties properties = new Properties();
        properties.load(stream);
        List<Operation> operations = new ArrayList<>();
        int count = Integer.parseInt(properties.getProperty("operation.count", "0"));
        for (int i = 0; i < count; i++) {
            String prefix = "operation." + i + ".";
            List<Input> inputs = new ArrayList<>();
            for (int n = 0; properties.containsKey(prefix + "in." + n); n++) {
                String[] entry = properties.getProperty(prefix + "in." + n).split("=", 2);
                String[] target = entry[0].split("\\.", 2);
                String[] source = entry[1].split("\\.", 2);
                inputs.add(new Input(target[0], target[1], source[0], source[1]));
            }
            List<Output> outputs = new ArrayList<>();
            for (int n = 0; properties.containsKey(prefix + "out." + n); n++) {
                String[] entry = properties.getProperty(prefix + "out." + n).split("=", 2);
                String[] source = entry[1].split("\\.", 2);
                outputs.add(new Output(entry[0], source[0], source[1]));
            }
            operations.add(new Operation(properties.getProperty(prefix + "service"),
                    properties.getProperty(prefix + "request"), properties.getProperty(prefix + "method", "PUT"),
                    properties.getProperty(prefix + "path"), inputs, outputs));
        }
        Map<String, Integer> statuses = new LinkedHashMap<>();
        Integer fallback = null;
        for (String name : properties.stringPropertyNames()) {
            if (!name.startsWith("status.")) continue;
            int status = Integer.parseInt(properties.getProperty(name).trim());
            if (name.equals("status.fallback")) fallback = status;
            else statuses.put(name.substring("status.".length()), status);
        }
        return new InterfaceCatalog(operations, statuses, fallback);
    }

    /** Reads the catalog of one domain from the generated classpath resources, or null when it declared none. */
    public static InterfaceCatalog loadDomain(ClassLoader loader, String domain) throws IOException {
        try (InputStream in = loader.getResourceAsStream("META-INF/spp/domains/" + domain + "/interface.properties")) {
            return in == null ? null : load(in);
        }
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
