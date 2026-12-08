import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class LocalizedReplies {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-zA-Z_][a-zA-Z_0-9]*)}");
    private final MessageSource messages;

    public LocalizedReplies(MessageSource messages) {
        this.messages = messages;
    }

    public record Fact(String pointer, String enumName, boolean date) { }
    public record Binding(String target, String key, Fact source, Map<String, Fact> arguments) { }

    public ObjectNode render(ObjectNode original, String domain, String language, String fallback,
                             List<String> supported, List<Binding> bindings) {
        Locale locale = chooseLocale(language, fallback, supported);
        String prefix = "reply." + domain + ".";
        ObjectNode result = original.deepCopy();
        for (Binding binding : bindings) {
            String value;
            if (binding.key() == null) {
                value = display(original, binding.source(), prefix, locale);
            } else {
                String template = messages.getMessage(prefix + binding.key(), null, binding.key(), locale);
                value = PLACEHOLDER.matcher(template).replaceAll(match -> {
                    String argument = display(original, binding.arguments().get(match.group(1)), prefix, locale);
                    return Matcher.quoteReplacement(argument == null ? "" : argument);
                });
            }
            if (value == null) continue;
            int separator = binding.target().lastIndexOf('/');
            String parent = binding.target().substring(0, separator);
            ObjectNode target = parent.isEmpty() ? result : result.withObject(parent);
            target.put(binding.target().substring(separator + 1), value);
        }
        return result;
    }

    private String display(ObjectNode original, Fact fact, String prefix, Locale locale) {
        if (fact == null) return null;
        JsonNode value = original.at(fact.pointer());
        if (value.isNull() || value.isMissingNode()) return null;
        if (fact.enumName() != null)
            return messages.getMessage(prefix + fact.enumName() + "." + value.asText(), null, value.asText(), locale);
        if (fact.date()) {
            LocalDate date = LocalDate.parse(value.asText());
            String pattern = messages.getMessage(prefix + "presentation.date", null, null, locale);
            return pattern == null ? date.toString() : DateTimeFormatter.ofPattern(pattern, locale).format(date);
        }
        if (value.isNumber()) {
            String pattern = messages.getMessage(prefix + "presentation.number", null, null, locale);
            return pattern == null ? value.decimalValue().toPlainString()
                    : new DecimalFormat(pattern, DecimalFormatSymbols.getInstance(locale)).format(value.decimalValue());
        }
        return value.asText();
    }

    private static Locale chooseLocale(String language, String fallback, List<String> supported) {
        if (language != null && !language.isBlank()) {
            try {
                var ranges = Locale.LanguageRange.parse(language.replace('_', '-')).stream()
                        .filter(range -> range.getWeight() > 0).toList();
                String match = Locale.lookupTag(ranges, supported);
                if (match != null) return Locale.forLanguageTag(match);
            } catch (IllegalArgumentException malformed) {
                return Locale.forLanguageTag(fallback);
            }
        }
        return Locale.forLanguageTag(fallback);
    }
}
