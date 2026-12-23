package com.servpp.lang.models.app;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppEnum;
import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.SppScenario;
import com.servpp.lang.models.SppService;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** APP reply presentation and the translation keys it uses. */
public final class ReplyFormats {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-zA-Z_][a-zA-Z_0-9]*)}");

    public record Format(List<String> services, String target, String key, String source, Map<String, String> arguments) { }
    public record Fact(String path, SppEnum label, boolean date) { }
    public record Binding(String target, String key, Fact source, Map<String, Fact> arguments) { }

    private final Map<String, String> templates = new LinkedHashMap<>();
    private final List<Format> formats = new ArrayList<>();
    private final Map<String, Map<String, String>> presentation = new LinkedHashMap<>();
    private Path resourceDirectory;

    public Map<String, String> templates() { return templates; }
    public List<Format> formats() { return formats; }
    public Map<String, Map<String, String>> presentation() { return presentation; }
    public Path resourceDirectory() { return resourceDirectory; }
    public void setResourceDirectory(Path directory) { resourceDirectory = directory; }

    public Map<String, String> defaults(SppDomain domain) {
        Map<String, String> defaults = new TreeMap<>();
        domain.getConstants().values().stream()
                .filter(constant -> "String".equals(constant.getType().getName()) && constant.getLiteral().startsWith("\""))
                .filter(constant -> formats.stream().anyMatch(format -> constant.getName().equals(format.key()))
                        || domain.getRuleBlock().getConstantTranslations().values().stream()
                        .anyMatch(values -> values.containsKey(constant.getName())))
                .forEach(constant -> defaults.put(constant.getName(), text(constant.getLiteral())));
        templates.forEach((key, value) -> defaults.put(key, text(value)));
        for (var unit : domain.getMapsOfClass().values()) {
            if (unit instanceof SppScenario scenario) bindings(domain, scenario).forEach(binding -> {
                addLabels(defaults, binding.source());
                binding.arguments().values().forEach(fact -> addLabels(defaults, fact));
            });
        }
        for (var unit : domain.getMapsOfClass().values()) if (unit instanceof SppEnum type)
            for (var item : type.getItems()) {
                String key = type.getName() + "." + item.getName();
                if (domain.getRuleBlock().getConstantTranslations().values().stream().anyMatch(values -> values.containsKey(key)))
                    defaults.put(key, item.getWireValue());
            }
        return defaults;
    }

    private static void addLabels(Map<String, String> defaults, Fact fact) {
        if (fact != null && fact.label() != null) for (var item : fact.label().getItems())
            defaults.put(fact.label().getName() + "." + item.getName(), item.getWireValue());
    }

    public List<Binding> bindings(SppDomain domain, SppService service) {
        Map<String, Binding> bindings = new LinkedHashMap<>();
        for (Format format : formats) {
            if (!applies(format, service)) continue;
            Fact target = fact(service, format.target());
            if (target == null) continue;
            Map<String, Fact> args = new LinkedHashMap<>();
            format.arguments().forEach((name, path) -> args.put(name, fact(service, path)));
            bindings.put(target.path(), new Binding(target.path(), format.key(), fact(service, format.source()), args));
        }
        if (domain.getRuleBlock().getDefaultLocale() == null) return List.copyOf(bindings.values());
        InterfaceDeclarations.Operation operation;
        try { operation = InterfaceDeclarations.operation(service); }
        catch (IllegalArgumentException invalid) { return List.copyOf(bindings.values()); }
        if (operation != null) for (var output : operation.response()) {
            Fact source = fact(service, output.participant() + "." + output.field());
            if (source != null && source.label() != null)
                bindings.putIfAbsent(source.path(), new Binding(source.path(), null, source, Map.of()));
        }
        return List.copyOf(bindings.values());
    }

    private static boolean applies(Format format, SppService service) {
        return format.services().isEmpty() || format.services().stream()
                .anyMatch(name -> name.equals(service.getFuncName()) || name.equals(service.getName()));
    }

    private static Fact fact(SppService service, String path) {
        if (path == null) return null;
        SppLocalVar field = service.getServiceBody().getQualifieField(path);
        if (field == null || field.getArrayDimension() > 0) return null;
        return new Fact(com.servpp.lang.general.NameUtil.normalizeParticipantReference(path),
                field.getType() instanceof SppEnum type ? type : null,
                // a DateTime is shown as its canonical UTC text, never through a locale date pattern
                Set.of("java.time.LocalDate", "java.util.Date").contains(field.getJavaType()));
    }

    public List<String> validate(SppDomain domain) {
        var errors = new ArrayList<String>();
        var rules = domain.getRuleBlock();
        var defaults = defaults(domain);
        for (String key : templates.keySet())
            if (domain.getConstants().containsKey(key))
                errors.add("[APP_I18N_DUPLICATE_TEMPLATE] " + key + " is also a constant");
        for (String locale : presentation.keySet())
            if (!rules.getSupportedLocales().contains(locale))
                errors.add("[APP_I18N_UNSUPPORTED_LOCALE] " + locale);
        for (String locale : rules.getSupportedLocales()) {
            if (locale.equals(rules.getDefaultLocale())) continue;
            var bundle = rules.getConstantTranslations().get(locale);
            if (bundle == null) {
                errors.add("[APP_I18N_MISSING_LOCALE_FILE] " + domain.getName() + " " + locale + ".properties");
                continue;
            }
            for (var entry : defaults.entrySet()) {
                String key = entry.getKey();
                String translation = bundle.get(key);
                if (translation == null) {
                    String code = key.contains(".") ? "APP_I18N_MISSING_ENUM_LABEL" : "APP_I18N_MISSING_KEY";
                    errors.add("[" + code + "] " + domain.getName() + " " + locale + " " + key);
                } else if (templates.containsKey(key)) {
                    comparePlaceholders(placeholders(entry.getValue()), placeholders(text(translation)),
                            locale + " " + key, errors);
                }
            }
        }
        Set<Format> matched = new LinkedHashSet<>();
        for (var unit : domain.getMapsOfClass().values()) {
            if (!(unit instanceof SppScenario scenario)) continue;
            Set<String> targets = new LinkedHashSet<>();
            for (Format format : formats) {
                if (!applies(format, scenario)) continue;
                Fact target = fact(scenario, format.target());
                if (target == null && format.services().isEmpty()) continue;
                matched.add(format);
                String location = scenario.getFuncName() + " " + format.target();
                if (target == null) unknownFact(format.target(), scenario, errors);
                else if (!targets.add(target.path())) errors.add("[APP_I18N_DUPLICATE_FORMAT] " + location);
                if (format.key() != null) {
                    String template = defaults.get(format.key());
                    if (template == null) errors.add("[APP_I18N_UNKNOWN_TEMPLATE] " + location + " " + format.key());
                    else comparePlaceholders(format.arguments().keySet(), placeholders(template), location, errors);
                }
                if (format.source() != null && fact(scenario, format.source()) == null)
                    unknownFact(format.source(), scenario, errors);
                for (String path : format.arguments().values())
                    if (fact(scenario, path) == null) unknownFact(path, scenario, errors);
            }
        }
        for (Format format : formats) if (!matched.contains(format)) {
            boolean hasParticipant = domain.getMapsOfClass().values().stream()
                    .filter(SppScenario.class::isInstance).map(SppScenario.class::cast)
                    .anyMatch(scenario -> scenario.getServiceBody().getQualifieField(root(format.target())) != null);
            errors.add((hasParticipant ? "[APP_I18N_UNKNOWN_FIELD] " : "[APP_I18N_UNKNOWN_PARTICIPANT] ") + format.target());
        }
        return errors;
    }

    private static void unknownFact(String path, SppService service, List<String> errors) {
        String code = service.getServiceBody().getQualifieField(root(path)) == null
                ? "APP_I18N_UNKNOWN_PARTICIPANT" : "APP_I18N_UNKNOWN_FIELD";
        errors.add("[" + code + "] " + service.getFuncName() + " " + path);
    }

    private static String root(String path) { return path.substring(0, path.indexOf('.')); }

    private static Set<String> placeholders(String value) {
        Set<String> names = new LinkedHashSet<>();
        PLACEHOLDER.matcher(value).results().forEach(match -> names.add(match.group(1)));
        return names;
    }

    private static void comparePlaceholders(Set<String> arguments, Set<String> placeholders, String location,
                                            List<String> errors) {
        for (String name : placeholders)
            if (!arguments.contains(name)) errors.add("[APP_I18N_PLACEHOLDER_WITHOUT_ARGUMENT] " + location + " {" + name + "}");
        for (String name : arguments)
            if (!placeholders.contains(name)) errors.add("[APP_I18N_ARGUMENT_WITHOUT_PLACEHOLDER] " + location + " " + name);
    }

    public static String text(String literal) {
        return org.apache.commons.lang3.StringEscapeUtils.unescapeJava(literal.substring(1, literal.length() - 1));
    }
}
