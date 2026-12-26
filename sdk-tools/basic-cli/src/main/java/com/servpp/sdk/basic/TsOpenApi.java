package com.servpp.sdk.basic;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.servpp.lang.models.*;
import com.servpp.lang.models.app.ApiRejections;
import com.servpp.lang.models.app.InterfaceDeclarations;
import com.servpp.lang.models.app.expr.ParticipantFactFlow;
import com.servpp.sdk.CompilationException;

import java.util.*;

/** Nest erases TypeScript types at runtime. Write the contract from the same resolved routes as the controller. */
final class TsOpenApi {
    private final ObjectNode document = JsonNodeFactory.instance.objectNode().put("openapi", "3.0.3");
    private final ObjectNode paths = document.putObject("paths");
    private final ObjectNode schemas = document.putObject("components").putObject("schemas");
    private final Map<String, Integer> statuses;
    private final Integer fallback;

    TsOpenApi(Map<String, Integer> statuses, int fallback) {
        this.statuses = statuses;
        this.fallback = fallback == 0 ? null : fallback;
        document.putObject("info").put("title", "S++ REST API").put("version", "1.0.0");
        var problem = object();
        for (String name : List.of("type", "title", "detail", "code", "status"))
            problem.withObjectProperty("properties").putObject(name).put("type", name.equals("status") ? "integer" : "string");
        schemas.set("Problem", problem);
    }

    String render() { return document.toPrettyString() + "\n"; }

    void add(SppDomain domain, SppScenario scenario, ResourceRoutes.Endpoint route,
             InterfaceDeclarations.Operation declaration) throws CompilationException {
        add(domain, scenario, route, declaration, scenario.getFuncName());
    }

    /** {@code handler} names the operation: the scenario name, or a suffixed name for a further APP interface block. */
    void add(SppDomain domain, SppScenario scenario, ResourceRoutes.Endpoint route,
             InterfaceDeclarations.Operation declaration, String handler) throws CompilationException {
        boolean projected = declaration != null && declaration.hasRequestMapping();
        String name = domain.getName() + "." + handler;
        String path = projected ? "/" + domain.getName() + "/" + declaration.path() : route.path();
        String method = projected ? Objects.requireNonNullElse(declaration.method(), "PUT") : route.method();
        var operation = paths.withObjectProperty(path).putObject(method.toLowerCase(Locale.ROOT)).put("operationId", name);
        operation.putArray("tags").add(InterfaceDeclarations.tag(scenario, declaration, domain.getName()));
        if (scenario.getDocumentation() != null) operation.put("description", scenario.getDocumentation());
        var types = new Types(domain.getName(), schemas);
        var input = object();
        var output = object();
        if (projected) {
            var parameters = new HashSet<String>();
            for (var entry : declaration.request()) {
                var field = field(scenario, entry.participant(), entry.field());
                if (entry.kind().equals("body")) types.property(input, entry.name(), field);
                else if (!entry.kind().equals("generate") && parameters.add(entry.kind() + "." + entry.name()))
                    types.parameter(operation, entry.kind(), entry.name(), field);
            }
        } else {
            for (var fact : route.pathFacts()) types.parameter(operation, "path", fact.name(), fact.field());
            for (var fact : route.input()) {
                var field = fact.field() == null ? fact.participant() : fact.field();
                if (route.queryParameters()) types.parameter(operation, "query", fact.name(), field);
                else types.property(input, fact.wirePath(),
                        types.requestSchema(field, fact.sourcePath(), route.requiredInputs(), route.pathSources(), new HashSet<>()),
                        fact.required());
            }
        }
        if (input.has("properties")) {
            schemas.set(name + "Request", input);
            content(operation.putObject("requestBody").put("required", true), "application/json", name + "Request");
        }
        if (declaration != null && !declaration.response().isEmpty()) {
            for (var entry : declaration.response())
                types.property(output, entry.wireName(), field(scenario, entry.participant(), entry.field()));
        } else if (projected) {
            for (var participant : scenario.getServiceBody().getSppLocalVarList())
                types.property(output, participant.getParticipantWireName(), participant);
        } else {
            for (var fact : route.response())
                types.property(output, fact.wirePath(), fact.field() == null ? fact.participant() : fact.field());
        }
        schemas.set(name + "Response", output);
        var responses = operation.putObject("responses");
        boolean create = !projected && route.createsRoot() && method.equals("POST");
        content(responses.putObject(create ? "201" : "200").put("description", create ? "Created" : "OK"),
                "application/json", name + "Response");
        var errors = ApiRejections.responses(scenario, statuses, fallback);
        errors.computeIfAbsent(statuses.getOrDefault("INVALID_REQUEST", fallback == null ? 400 : fallback),
                ignored -> new TreeSet<>()).add("INVALID_REQUEST");
        errors.forEach((status, codes) -> content(responses.putObject(status.toString())
                .put("description", codes.isEmpty() ? "Business rejection" : String.join(", ", codes)),
                "application/problem+json", "Problem"));
    }

    private static SppField field(SppScenario scenario, String name, String field) throws CompilationException {
        return ((SppClass) TsController.projectionParticipant(scenario, name, field).getType()).getField(field);
    }

    private static ObjectNode object() { return JsonNodeFactory.instance.objectNode().put("type", "object"); }

    private static void content(ObjectNode owner, String media, String name) {
        owner.putObject("content").putObject(media).putObject("schema").put("$ref", "#/components/schemas/" + name);
    }

    private record Types(String domain, ObjectNode schemas) {
        private void parameter(ObjectNode operation, String kind, String name, SppParameter field) {
            var parameter = operation.withArray("parameters").addObject().put("in", kind).put("name", name)
                    .put("required", kind.equals("path"));
            parameter.set("schema", schema(field));
        }

        private void property(ObjectNode owner, String path, SppParameter field) {
            property(owner, path, field, !(field instanceof SppField f) || !f.isNullableNumeric());
        }

        private void property(ObjectNode owner, String path, SppParameter field, boolean required) {
            property(owner, path, schema(field), required);
        }

        private void property(ObjectNode owner, String path, ObjectNode schema, boolean required) {
            int dot = path.indexOf('.');
            String name = dot < 0 ? path : path.substring(0, dot);
            var properties = owner.withObjectProperty("properties");
            if (required) addRequired(owner, name);
            if (dot < 0) properties.set(name, schema);
            else property(properties.withObjectProperty(name).put("type", "object"), path.substring(dot + 1), schema, required);
        }

        private static void addRequired(ObjectNode owner, String name) {
            var names = owner.withArray("required");
            for (var existing : names) if (name.equals(existing.asText())) return;
            names.add(name);
        }

        /** {@code excluded}: facts the path supplies (cart.buyer.membershipNumber); they are not body properties. */
        private ObjectNode requestSchema(SppParameter parameter, String path, Set<String> inputs, Set<String> excluded,
                                         Set<SppClass> ancestors) {
            if (!(parameter.getType() instanceof SppClass model) || model.getType() == null || !ancestors.add(model))
                return schema(parameter);
            var result = JsonNodeFactory.instance.objectNode();
            var item = parameter.getArrayDimension() == 0 ? result : result.put("type", "array").putObject("items");
            item.put("type", "object");
            if (model.getDocumentation() != null) item.put("description", model.getDocumentation());
            if (parameter instanceof SppField field && field.apiDescription() != null)
                result.put("description", field.apiDescription());
            for (var field : model.getSppFieldList()) {
                if (field.isSyntheticRolePerformer()) continue;
                String member = path + "." + field.getName();
                if (excluded.contains(member)) continue;
                property(item, field.getName(), requestSchema(field, member, inputs, excluded, ancestors),
                        ParticipantFactFlow.requires(inputs, member, field));
            }
            ancestors.remove(model);
            return result;
        }

        private ObjectNode schema(SppParameter field) {
            var result = JsonNodeFactory.instance.objectNode();
            var item = field.getArrayDimension() == 0 ? result : result.put("type", "array").putObject("items");
            var type = field.getType();
            if (field.getArrayDimension() != 0 && !field.isParticipantCollection()) item.put("nullable", true);
            if (type instanceof SppEnum enumeration) {
                var values = item.put("type", "string").putArray("enum");
                enumeration.getItems().stream().map(SppEnumItem::getWireValue).distinct().forEach(values::add);
            } else if (type instanceof SppClass model && model.getType() != null) {
                String key = domain + "." + type.getName();
                item.put("$ref", "#/components/schemas/" + key);
                if (!schemas.has(key)) {
                    var nested = object();
                    schemas.set(key, nested);
                    if (model.getDocumentation() != null) nested.put("description", model.getDocumentation());
                    for (var member : model.getSppFieldList())
                        if (!member.isSyntheticRolePerformer()) property(nested, member.getName(), member);
                }
            } else if (TsExpressions.numericType(type.getName())) {
                item.put("type", Set.of("short", "int", "long", "BigInteger").contains(type.getName()) ? "integer" : "number");
            } else if (type.getName().equals("Date")) item.put("type", "string").put("format", "date");
            else if (type.getName().equals("DateTime")) item.put("type", "string").put("format", "date-time");
            else item.put("type", type.getName().equalsIgnoreCase("boolean") ? "boolean" : "string");
            if (field instanceof SppField member && member.apiDescription() != null)
                result.put("description", member.apiDescription());
            return result;
        }
    }
}
