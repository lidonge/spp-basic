package com.servpp.service.interfaces;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Value helpers called by the generated {@code <Domain>Replies} classes: data handling only, no catalog and no decisions. */
public final class ReplyRendering {
    /** A DateTime fact is projected as its canonical text YYYY-MM-DDTHH:MM:SS.SSSZ, never as epoch seconds. */
    private static final ObjectMapper JSON = com.servpp.service.ngr.CycleCut.on(
            DecimalJson.configure(new ObjectMapper().findAndRegisterModules())
                    .registerModule(com.servpp.service.runtime.SppDateTimeJson.module()));
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-zA-Z_][a-zA-Z_0-9]*)}");

    private ReplyRendering() { }

    /** The request participants as a JSON tree (the reply facts). */
    public static ObjectNode facts(Object request) { return JSON.valueToTree(request); }

    /** The best supported locale for an {@code Accept-Language} value, else the default. */
    public static String locale(String acceptLanguage, String defaultLocale, List<String> supported) {
        if (acceptLanguage == null || acceptLanguage.isBlank()) return defaultLocale;
        try {
            String chosen = Locale.lookupTag(Locale.LanguageRange.parse(acceptLanguage.replace('_', '-')).stream()
                    .filter(range -> range.getWeight() > 0).toList(), supported);
            if (chosen != null) return chosen;
        } catch (IllegalArgumentException invalid) {
            // Invalid language headers take the application default.
        }
        return defaultLocale;
    }

    /** Fills {@code {name}} placeholders from name/value pairs; a missing value renders empty. */
    public static String fill(String template, String... namesAndValues) {
        var names = PLACEHOLDER.matcher(template);
        StringBuilder result = new StringBuilder();
        while (names.find()) {
            String value = null;
            for (int i = 0; i < namesAndValues.length; i += 2)
                if (namesAndValues[i].equals(names.group(1))) value = namesAndValues[i + 1];
            names.appendReplacement(result, Matcher.quoteReplacement(value == null ? "" : value));
        }
        return names.appendTail(result).toString();
    }

    /** A value shown plainly: a date by the locale's date pattern, a number by its number pattern. */
    public static String plain(JsonNode value, boolean date, String datePattern, String numberPattern, String locale) {
        if (date) {
            LocalDate day;
            if (value.isArray()) day = LocalDate.of(value.get(0).asInt(), value.get(1).asInt(), value.get(2).asInt());
            else if (value.isNumber()) day = java.time.Instant.ofEpochMilli(value.longValue())
                    .atOffset(java.time.ZoneOffset.UTC).toLocalDate();
            else day = LocalDate.parse(value.asText().split("T", 2)[0]);
            return datePattern == null ? day.toString()
                    : DateTimeFormatter.ofPattern(datePattern, Locale.forLanguageTag(locale)).format(day);
        }
        if (value.isNumber()) {
            BigDecimal decimal = value.decimalValue();
            return numberPattern == null ? decimal.toPlainString()
                    : new DecimalFormat(numberPattern, DecimalFormatSymbols.getInstance(Locale.forLanguageTag(locale))).format(decimal);
        }
        return value.asText();
    }

    /** Writes a rendered text at a dotted path; a null text leaves the reply as it is. */
    public static void set(ObjectNode root, String path, String text) {
        if (text != null) write(root, path, TextNode.valueOf(text));
    }

    public static ObjectNode payload() { return JSON.createObjectNode(); }

    /** Adds one selected field using the native APP wire representation. */
    public static void project(ObjectNode target, String path, Object fact) { project(target, path, fact, NO_ANCESTORS); }

    private static final Object[] NO_ANCESTORS = new Object[0];

    /**
     * As {@link #project(ObjectNode, String, Object)} for a fact below objects that a reply cuts cycles against: the
     * ancestors (the participant, then each object down to the fact's owner; null entries are skipped) are on the
     * output path while the fact is written, so a fact that refers back to one of them is cut as in the whole reply.
     */
    public static void project(ObjectNode target, String path, Object fact, Object... ancestors) {
        if (fact == null) return;
        var factory = JSON.getNodeFactory();
        JsonNode value = switch (fact) {
            case JsonNode node -> node;
            case String text -> factory.textNode(text);
            case Boolean flag -> factory.booleanNode(flag);
            case Integer number -> factory.numberNode(number.intValue());
            case Long number -> factory.numberNode(number.longValue());
            default -> tree(fact, ancestors);
        };
        if (!value.isNull() && !value.isMissingNode()) write(target, path, value);
    }

    private static JsonNode tree(Object fact, Object[] ancestors) {
        var above = java.util.Arrays.stream(ancestors).filter(java.util.Objects::nonNull).toArray();
        if (above.length == 0) return JSON.valueToTree(fact);
        // a fact that is one of the objects above it is left out, a collection loses the elements that are
        fact = com.servpp.service.ngr.CycleCut.belowAncestors(fact, above);
        if (fact == null) return com.fasterxml.jackson.databind.node.MissingNode.getInstance();
        try {
            var buffer = new com.fasterxml.jackson.databind.util.TokenBuffer(JSON, false);
            for (Object ancestor : above) {
                buffer.writeStartObject(ancestor);
                buffer.writeFieldName("f");
            }
            JSON.writeValue(buffer, fact);
            for (int index = 0; index < above.length; index++) buffer.writeEndObject();
            JsonNode node = JSON.readTree(buffer.asParser());
            for (int index = 0; index < above.length; index++) node = node.get("f");
            return node;
        } catch (java.io.IOException failure) {
            throw new IllegalStateException(failure);
        }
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

    public static JsonNode read(JsonNode root, String path) {
        if (path == null) return null;
        JsonNode current = root;
        for (String part : path.split("\\.")) {
            if (current == null) return null;
            current = current.get(property(current, part));
        }
        return current;
    }

    static void write(ObjectNode root, String path, JsonNode value) {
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
