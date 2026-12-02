package com.servpp.service.interfaces;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Renders completed replies using the APP catalog, without changing the business participants. */
public final class ReplyPresentation {
    private static final ObjectMapper JSON = DecimalJson.configure(new ObjectMapper().findAndRegisterModules());
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-zA-Z_][a-zA-Z_0-9]*)}");
    private static final ClassValue<Map<String, Properties>> CATALOGS = new ClassValue<>() {
        @Override protected Map<String, Properties> computeValue(Class<?> type) { return new ConcurrentHashMap<>(); }
    };

    private ReplyPresentation() { }

    private static Properties load(Class<?> requestType, String domain) {
        return CATALOGS.get(requestType).computeIfAbsent(domain, name -> {
            var properties = new Properties();
            ClassLoader loader = requestType.getClassLoader();
            List<String> roots = new ArrayList<>();
            if (!name.isEmpty()) roots.add("META-INF/spp/domains/" + name + "/");
            roots.add("META-INF/spp/");
            for (String root : roots) {
                try (var input = loader.getResourceAsStream(root + "constants.properties")) {
                    if (input == null) continue;
                    properties.load(input);
                    if (name.isEmpty() || name.equals(properties.getProperty("domain"))) return properties;
                    properties.clear();
                } catch (IOException failure) {
                    throw new UncheckedIOException("Cannot read APP reply presentation for " + name, failure);
                }
            }
            return properties;
        });
    }

    private static String locale(Properties catalog, String acceptLanguage) {
        String defaultLocale = catalog.getProperty("defaultLocale", "en-US");
        if (acceptLanguage == null || acceptLanguage.isBlank()) return defaultLocale;
        var supported = List.of(catalog.getProperty("supportedLocales", defaultLocale).split(","));
        try {
            String chosen = Locale.lookupTag(Locale.LanguageRange.parse(acceptLanguage.replace('_', '-')).stream()
                    .filter(range -> range.getWeight() > 0).toList(), supported);
            if (chosen != null) return chosen;
        } catch (IllegalArgumentException invalid) {
            // Invalid language headers take the application default.
        }
        return defaultLocale;
    }

    /** Renders the participant reply for an in-process caller. */
    public static ObjectNode apply(Object request, String service, String requestedLocale) {
        return apply(request.getClass(), service, requestedLocale, JSON.valueToTree(request));
    }

    public static boolean hasFormats(Class<?> requestType, String service) {
        return catalog(requestType, service).containsKey(prefix(service) + "0.target");
    }

    private static Properties catalog(Class<?> requestType, String service) {
        int separator = service.indexOf('.');
        return load(requestType, separator < 0 ? "" : service.substring(0, separator));
    }

    private static String prefix(String service) {
        return "reply." + service.substring(service.indexOf('.') + 1) + ".";
    }

    public static ObjectNode apply(Class<?> requestType, String service, String requestedLocale, ObjectNode facts) {
        Properties catalog = catalog(requestType, service);
        String prefix = prefix(service);
        if (!catalog.containsKey(prefix + "0.target")) return facts;
        String locale = locale(catalog, requestedLocale);
        ObjectNode rendered = facts.deepCopy();
        for (int index = 0; catalog.containsKey(prefix + index + ".target"); index++) {
            String binding = prefix + index + ".";
            String target = catalog.getProperty(binding + "target");
            String key = catalog.getProperty(binding + "key");
            String value;
            if (key == null) {
                value = display(catalog, locale, facts, binding + "source.");
            } else {
                String template = text(catalog, locale, key);
                var names = PLACEHOLDER.matcher(template);
                StringBuilder result = new StringBuilder();
                while (names.find()) {
                    String argument = display(catalog, locale, facts, binding + "arg." + names.group(1) + ".");
                    names.appendReplacement(result, Matcher.quoteReplacement(argument == null ? "" : argument));
                }
                value = names.appendTail(result).toString();
            }
            if (value != null) write(rendered, target, TextNode.valueOf(value));
        }
        return rendered;
    }

    private static String text(Properties catalog, String locale, String key) {
        return catalog.getProperty("locale." + locale + "." + key, catalog.getProperty("default." + key, key));
    }

    private static String display(Properties catalog, String locale, ObjectNode facts, String prefix) {
        JsonNode value = read(facts, catalog.getProperty(prefix + "path"));
        if (value == null || value.isNull()) return null;
        String type = catalog.getProperty(prefix + "enum");
        if (type != null) {
            String member = catalog.getProperty("enum." + type + "." + value.asText());
            if (member == null && catalog.containsKey("default." + type + "." + value.asText())) member = value.asText();
            if (member != null) return text(catalog, locale, type + "." + member);
        }
        if ("date".equals(catalog.getProperty(prefix + "type"))) {
            LocalDate date;
            if (value.isArray()) date = LocalDate.of(value.get(0).asInt(), value.get(1).asInt(), value.get(2).asInt());
            else if (value.isNumber()) date = java.time.Instant.ofEpochMilli(value.longValue())
                    .atOffset(java.time.ZoneOffset.UTC).toLocalDate();
            else date = LocalDate.parse(value.asText().split("T", 2)[0]);
            String pattern = catalog.getProperty("presentation." + locale + ".date");
            return pattern == null ? date.toString() : DateTimeFormatter.ofPattern(pattern, Locale.forLanguageTag(locale)).format(date);
        }
        String number = catalog.getProperty("presentation." + locale + ".number");
        if (value.isNumber()) {
            BigDecimal decimal = value.decimalValue();
            return number == null ? decimal.toPlainString()
                    : new DecimalFormat(number, DecimalFormatSymbols.getInstance(Locale.forLanguageTag(locale))).format(decimal);
        }
        return value.asText();
    }

    /** Shared APP response projection. */
    public static ObjectNode shape(ObjectNode facts, List<InterfaceCatalog.Output> outputs) {
        ObjectNode result = facts.objectNode();
        for (var output : outputs) {
            JsonNode value = read(facts, output.participant() + "." + output.field());
            if (value != null && !value.isNull()) write(result, output.wireName(), value);
        }
        return result;
    }

    /** Finds the declared projection for a service for LOCAL fixture replies. */
    public static List<InterfaceCatalog.Output> outputs(Class<?> requestType, String service) {
        int separator = service.indexOf('.');
        String domain = separator < 0 ? "" : service.substring(0, separator);
        var loader = requestType.getClassLoader();
        try {
            var catalog = InterfaceCatalog.loadDomain(loader, domain);
            if (catalog == null) {
                try (var input = loader.getResourceAsStream("META-INF/spp/interface.properties")) {
                    if (input != null) catalog = InterfaceCatalog.load(input);
                }
            }
            if (catalog == null) return List.of();
            String unqualified = service.substring(separator + 1);
            return catalog.operations().stream()
                    .filter(op -> op.service().equals(service) || op.service().equals(unqualified))
                    .findFirst().map(InterfaceCatalog.Operation::outputs).orElse(List.of());
        } catch (IOException failure) {
            throw new UncheckedIOException("Cannot read APP interface for " + service, failure);
        }
    }

    static JsonNode read(JsonNode root, String path) {
        if (path == null) return null;
        JsonNode current = root;
        for (String part : path.split("\\.")) {
            if (current == null) return null;
            current = current.get(property(current, part));
        }
        return current;
    }

    private static void write(ObjectNode root, String path, JsonNode value) {
        String[] parts = path.split("\\.");
        ObjectNode current = root;
        for (int i = 0; i < parts.length - 1; i++) {
            String property = property(current, parts[i]);
            JsonNode node = current.get(property);
            if (node != null && !node.isNull() && !node.isObject()) return;
            current = node instanceof ObjectNode object ? object : current.putObject(property);
        }
        current.set(property(current, parts[parts.length - 1]), value);
    }

    static String property(JsonNode object, String name) {
        if (object.has(name)) return name;
        String match = null;
        for (var names = object.fieldNames(); names.hasNext();) {
            String property = names.next();
            if (property.equalsIgnoreCase(name)) {
                if (match != null) return name;
                match = property;
            }
        }
        return match == null ? name : match;
    }
}
