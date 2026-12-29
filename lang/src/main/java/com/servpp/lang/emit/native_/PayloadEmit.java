package com.servpp.lang.emit.native_;

import com.servpp.lang.general.NameUtil;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppField;
import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.app.InterfaceDeclarations;
import com.servpp.lang.models.app.ReplyFormats;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;

import static com.servpp.lang.emit.native_.ReplyEmit.lit;

/** Compiles the fields of native APP HTTP operations into typed request and reply methods. */
final class PayloadEmit {
    private static final String RENDERING = "com.servpp.service.interfaces.ReplyRendering";

    record Operation(InterfaceDeclarations.Operation declaration, String name) {
        String path(SppService service) {
            return "/" + service.getDomainName() + "/" + (declaration.path() == null ? service.getFuncName() : declaration.path());
        }
    }

    static List<Operation> operations(SppService service) {
        var operations = InterfaceDeclarations.operations(service);
        var payloads = new java.util.ArrayList<Operation>();
        for (int index = 0; index < operations.size(); index++) {
            var operation = operations.get(index);
            if (operation.hasRequestMapping() || !operation.response().isEmpty())
                payloads.add(new Operation(operation, service.getFuncName() + "Payload" + (index + 1)));
        }
        return payloads;
    }

    static void emit(StringBuilder out, SppDomain domain, SppService service, Operation operation) {
        var declaration = operation.declaration();
        String requestClass = service.getBasePackage() + "." + service.getDomainName() + ".model."
                + service.getName() + service.getRequestSuffix();
        var formats = domain.getRuleBlock().getReplyFormats().bindings(domain, service);
        if (declaration.hasRequestMapping()) emitRequest(out, service, operation, requestClass);
        if (!declaration.response().isEmpty() || !formats.isEmpty()) emitReply(out, domain, service, operation, formats, requestClass);
    }

    private static void emitRequest(StringBuilder out, SppService service, Operation operation, String requestClass) {
        out.append("\n    public static ").append(requestClass).append(" bind").append(operation.name())
                .append("(com.fasterxml.jackson.databind.ObjectMapper json, java.util.Map<String, String> path, ")
                .append("java.util.Map<String, String> query, com.fasterxml.jackson.databind.JsonNode body) throws java.io.IOException {\n")
                .append("        var request = new ").append(requestClass).append("();\n");
        var initialized = new LinkedHashSet<SppLocalVar>();
        int index = 0;
        for (var entry : operation.declaration().request()) {
            var participant = participant(service, entry.participant());
            var model = (SppClass) participant.getType();
            var field = model.getField(entry.field());
            if (field == null) throw new IllegalArgumentException("nested or unknown APP payload field "
                    + entry.participant() + "." + entry.field() + " on " + service.getName());
            if (initialized.add(participant))
                out.append("        request.set").append(accessor(participant.getParticipantWireName())).append("(new ")
                        .append(modelType(service, model)).append("());\n");
            String value = "value" + index++;
            boolean body = entry.kind().equals("body");
            String source = switch (entry.kind()) {
                case "body" -> "body == null ? null : body.at(" + lit(pointer(entry.name())) + ")";
                case "path", "query" -> entry.kind() + ".get(" + lit(entry.name()) + ")";
                case "generate" -> "java.util.UUID.randomUUID().toString()";
                default -> throw new IllegalArgumentException("Unknown APP input " + entry.kind());
            };
            out.append("        var ").append(value).append(" = ").append(source).append(";\n");
            String type = boxed(field.getType().getType() == null ? field.getJavaType() : modelType(service, field.getType()));
            String decimal = field.javaRequestDecimalArguments();
            String inputType = decimal == null ? type : "java.math.BigDecimal";
            String parameter = field.getArrayDimension() == 0 ? inputType + ".class"
                    : "new com.fasterxml.jackson.core.type.TypeReference<java.util.List<" + inputType + ">>() {}";
            String node = body ? value : "json.getNodeFactory().textNode(" + value + ")";
            String decoded = "json.readValue(" + node + ".traverse(json), " + parameter + ")";
            // A mapped field is decoded directly, outside the model's Jackson setter.
            if (decimal != null) {
                String adapter = field.getNumericAdapter();
                String helper = "com.servpp.service.numeric.ExactNumbers.specification(";
                if (adapter != null || !type.equals(inputType)) {
                    helper = "com.servpp.service.runtime.SppDateJson.requestDecimal(";
                    if (adapter == null) adapter = "com.servpp.service.numeric.DecimalNumericAdapter";
                    decimal += ", " + type + ".class, " + adapter + ".class";
                }
                decoded = field.getArrayDimension() == 0 ? helper + decoded + ", " + decimal + ")"
                        : decoded + ".stream().map(item -> " + helper + "item, " + decimal + ")).collect(java.util.stream.Collectors.toList())";
            }
            if (body && field.isParticipantCollection()) {
                out.append("        if (").append(value).append(" != null && ").append(value).append(".isArray()) ")
                        .append("for (var item : ").append(value).append(") if (item.isNull()) ")
                        .append("throw new java.io.IOException(\"Null participant element\");\n");
            }
            if (parameter.equals("String.class")) decoded = body ? value + ".isTextual() ? " + value + ".textValue() : " + decoded : value;
            out.append("        if (").append(value).append(" != null")
                    .append(body ? " && !" + value + ".isMissingNode() && !" + value + ".isNull()" : "")
                    .append(") request.get").append(accessor(participant.getParticipantWireName())).append("().set")
                    .append(accessor(field.getName())).append("(").append(decoded).append(");\n");
        }
        out.append("        return com.servpp.service.numeric.NumericDefaults.fill(request);\n    }\n");
    }

    private static void emitReply(StringBuilder out, SppDomain domain, SppService service, Operation operation,
                                  List<ReplyFormats.Binding> formats, String requestClass) {
        var outputs = operation.declaration().response();
        out.append("\n    public static Object reply").append(operation.name()).append("(Object request, String language) {\n");
        String formatter = ReplyEmit.className(domain) + "." + service.getFuncName();
        if (outputs.isEmpty()) {
            out.append("        return ").append(formatter).append("(").append(RENDERING).append(".facts(request), language);\n    }\n");
            return;
        }
        out.append("        var result = (").append(requestClass).append(") request;\n");
        var facts = new LinkedHashMap<String, String>();
        var along = new LinkedHashMap<String, String>();
        var formatted = new LinkedHashSet<String>();
        var requested = new LinkedHashSet<String>();
        for (var entry : outputs) requested.add(wirePath(service, entry.participant() + "." + entry.field()));
        for (var format : formats) {
            String target = wirePath(service, format.target());
            if (!requested.contains(target)) continue;
            formatted.add(target);
            addFact(facts, along, service, format.target());
            if (format.source() != null) addFact(facts, along, service, format.source().path());
            for (var argument : format.arguments().values()) addFact(facts, along, service, argument.path());
        }
        if (!facts.isEmpty()) {
            out.append("        var facts = ").append(RENDERING).append(".payload();\n");
            facts.forEach((path, getter) -> write(out, "facts", path, getter, along.getOrDefault(path, "")));
            out.append("        var rendered = ").append(formatter).append("(facts, language);\n");
        }
        out.append("        var reply = ").append(RENDERING).append(".payload();\n");
        for (var entry : outputs) {
            String fact = entry.participant() + "." + entry.field();
            String path = wirePath(service, fact);
            String value = formatted.contains(path) ? RENDERING + ".read(rendered, " + lit(path) + ")" : getter(service, fact);
            write(out, "reply", entry.wireName(), value, formatted.contains(path) ? "" : ancestors(service, fact));
        }
        out.append("        return reply;\n    }\n");
    }

    private static void addFact(LinkedHashMap<String, String> facts, LinkedHashMap<String, String> along,
                                SppService service, String path) {
        String wire = wirePath(service, path);
        if (facts.putIfAbsent(wire, getter(service, path)) == null) along.put(wire, ancestors(service, path));
    }

    private static void write(StringBuilder out, String object, String path, String getter, String ancestors) {
        out.append("        ").append(RENDERING).append(".project(").append(object).append(", ")
                .append(lit(path)).append(", ").append(getter).append(ancestors).append(");\n");
    }

    /**
     * The objects above a projected fact, from its participant down, as extra arguments (empty unless the participant's
     * model can reach a reference cycle): a reply cuts a cycle where it closes with the participant on the path, so a
     * fact that refers back to its participant is cut the same way whether the fact is written alone or in the whole.
     */
    private static String ancestors(SppService service, String path) {
        String[] parts = path.split("\\.");
        var participant = participant(service, parts[0]);
        if (participant.getArrayDimension() != 0 || !(participant.getType() instanceof SppClass root)
                || !root.reachesReferenceCycle()) return "";
        var out = new StringBuilder();
        String value = "result.get" + accessor(participant.getParticipantWireName()) + "()";
        var checks = new java.util.ArrayList<String>();
        out.append(", ").append(value);
        var owner = root;
        for (int index = 1; index < parts.length - 1; index++) {
            SppField field = owner.getField(parts[index]);
            if (field == null || field.getArrayDimension() != 0 || !(field.getType() instanceof SppClass nested)) break;
            checks.add(value + " == null");
            value += ".get" + accessor(field.getName()) + "()";
            out.append(", ").append(String.join(" || ", checks)).append(" ? null : ").append(value);
            owner = nested;
        }
        return out.toString();
    }

    private static String getter(SppService service, String path) {
        String[] parts = path.split("\\.");
        var participant = participant(service, parts[0]);
        String value = "result.get" + accessor(participant.getParticipantWireName()) + "()";
        if (participant.getArrayDimension() != 0) return "null";
        var owner = (SppClass) participant.getType();
        var checks = new java.util.ArrayList<String>();
        for (int index = 1; index < parts.length; index++) {
            SppField field = owner.getField(parts[index]);
            if (field == null) return "null";
            checks.add(value + " == null");
            value += ".get" + accessor(field.getName()) + "()";
            if (index < parts.length - 1) {
                if (!(field.getType() instanceof SppClass nested) || field.getArrayDimension() != 0) return "null";
                owner = nested;
            }
        }
        return checks.isEmpty() ? value : String.join(" || ", checks) + " ? null : " + value;
    }

    private static String wirePath(SppService service, String fact) {
        int dot = fact.indexOf('.');
        return participant(service, fact.substring(0, dot)).getParticipantWireName() + fact.substring(dot);
    }

    private static SppLocalVar participant(SppService service, String name) {
        return service.getServiceBody().getSppLocalVarList().stream().filter(value -> value.getName().equals(name)
                || value.getParticipantWireName().equalsIgnoreCase(name) || value.getType().getName().equals(name))
                .findFirst().orElseThrow();
    }

    private static String accessor(String name) { return NameUtil.firstToLowerCase(name, false); }

    private static String pointer(String name) {
        return "/" + name.replace("~", "~0").replace("/", "~1").replace('.', '/');
    }

    private static String modelType(SppService service, com.servpp.lang.models.SppCompilationUnit model) {
        return service.getBasePackage() + "." + model.getDomainName() + ".model." + model.getName();
    }

    private static String boxed(String type) {
        return switch (type) {
            case "int" -> "Integer";
            case "long" -> "Long";
            case "boolean" -> "Boolean";
            case "short" -> "Short";
            case "float" -> "Float";
            case "double" -> "Double";
            case "char" -> "Character";
            case "byte" -> "Byte";
            default -> type;
        };
    }
}
