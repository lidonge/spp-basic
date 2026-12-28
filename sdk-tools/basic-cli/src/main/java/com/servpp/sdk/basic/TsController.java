package com.servpp.sdk.basic;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppField;
import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.SppScenario;
import com.servpp.lang.models.app.InterfaceDeclarations;
import com.servpp.lang.models.app.NumericBinding;
import com.servpp.lang.models.app.ReplyFormats;
import com.servpp.sdk.CompilationException;

import java.util.*;

import static com.servpp.sdk.basic.TsNestEmitter.*;
import static com.servpp.sdk.basic.TsScenarios.parameters;

final class TsController {
    private static final Map<String, String> DECORATORS = Map.of(
            "GET", "Get", "POST", "Post", "PUT", "Put", "PATCH", "Patch", "DELETE", "Delete");
    private static final String INGRESS_IMPORTS = """
            import { Req, Res } from '@nestjs/common';
            import type { Request, Response } from 'express';
            import { webRequestContext } from './requests';
            """;
    private static final String INGRESS_ARGS = "@Req() request: Request, @Res({ passthrough: true }) response: Response";
    private final SppDomain domain;
    private final TsScenarios scenarios;
    private final ResourceRoutes routes;
    private final ResourceRoutes.Paths paths;
    private final boolean qualified;
    private final boolean multiple;

    TsController(SppDomain domain, TsRepository repository, TsScenarios scenarios, ResourceRoutes.Paths paths,
                 boolean multiple) {
        this.domain = domain;
        this.scenarios = scenarios;
        this.paths = paths;
        this.multiple = multiple;
        this.qualified = multiple || !domain.getRuleBlock().getApplicationDeployments().isEmpty();
        routes = new ResourceRoutes(domain, repository::keys, paths, scenarios::fieldUsage);
        cycles = TsNestEmitter.referenceCycles(domain);
    }

    /** Whether a model of the domain lies on a reference cycle of its participant facts (then cycles.ts is emitted). */
    private final boolean cycles;

    /** Whether the reply of the scenario can hold a reference cycle: it is then cut where it closes (cycles.ts). */
    private boolean cutsReply(SppScenario scenario) {
        if (!cycles) return false;
        for (var participant : parameters(scenario))
            if (participant.getType() instanceof SppClass model && model.getType() != null
                    && com.servpp.generator.openapi.OpenApiGenerator.reachesReferenceCycle(model)) return true;
        return false;
    }

    /** A domain with DateTime facts replies through the DateTime wire helpers: every instant leaves as its text. */
    private void instantReplies(StringBuilder ts, String shared, String instants) {
        if (!domain.usesDateTime()) return;
        int at = ts.indexOf(shared);
        if (at < 0) throw new IllegalStateException("TS controller imports changed");
        ts.replace(at, at + shared.length(), instants);
    }

    String emit(TsOpenApi api) throws CompilationException {
        var ts = new StringBuilder("""
                import { Body, Controller as NestController, Delete, Get, Headers, HttpCode, Inject, Param, Patch, Post, Put, Query } from '@nestjs/common';
                import * as model from './model';
                import { Service } from './service';
                import { randomUUID } from 'node:crypto';
                import { decodeRequest } from './problem';
                import { inputObject, inputAt, projectReply, renderLocalized, wireFact } from './wire';

                """);
        if (TsRequests.needed(domain)) ts.insert(0, INGRESS_IMPORTS);
        instantReplies(ts, "import { inputObject, inputAt, projectReply, renderLocalized, wireFact } from './wire';",
                "import { inputObject, inputAt, renderLocalized } from './wire';\nimport { projectReply, wireFact } from './datetimes';");
        var filters = new ArrayList<String>();
        if (multiple) {
            var statuses = restStatuses(domain);
            Integer fallback = restFallback(domain);
            if (!statuses.isEmpty() || fallback != null) {
                ts.append("import { ProblemFilter } from './problem';\n");
                filters.add("new ProblemFilter(" + json(statuses) + ", " + Objects.requireNonNullElse(fallback, 0) + ")");
            }
        }
        if (cycles) {
            ts.append("import { cutCycles, ReferenceCycleFilter } from './cycles';\n");
            filters.add("ReferenceCycleFilter");
        }
        if (!filters.isEmpty()) ts.append("import { UseFilters } from '@nestjs/common';\n");
        ts.append("\n@NestController()\n");
        if (!filters.isEmpty()) ts.append("@UseFilters(").append(String.join(", ", filters)).append(")\n");
        ts.append("""
                export class Controller {
                  constructor(@Inject(Service) private readonly service: Service) {}
                """);
        var web = domain.getRuleBlock().getWebServiceNames();
        var exposed = scenarios.all().stream().filter(scenario -> web.contains(scenario.getFuncName())).toList();
        for (var scenario : exposed) emitEndpoint(ts, scenario, api);
        return ts.append("}\n").toString();
    }

    String envelope(boolean testing, String imports) throws CompilationException {
        var ts = new StringBuilder("""
                import { Body, Controller as NestController, HttpCode, Inject, Post, UseFilters } from '@nestjs/common';
                import * as model from './model';
                import { Service } from './service';
                import { decodeRequest, EnvelopeFilter, withEnvelopeParticipants } from './problem';
                import { inputAt, inputObject, wireFact } from './wire';
                import { randomUUID } from 'node:crypto';

                @NestController('api')
                @UseFilters(EnvelopeFilter)
                export class EnvelopeController {
                  constructor(@Inject(Service) private readonly service: Service) {}
                """);
        if (TsRequests.needed(domain)) ts.insert(0, INGRESS_IMPORTS);
        instantReplies(ts, "import { inputAt, inputObject, wireFact } from './wire';",
                "import { inputAt, inputObject } from './wire';\nimport { wireFact } from './datetimes';");
        if (cycles) {
            String filters = "@UseFilters(EnvelopeFilter)\n";
            int at = ts.indexOf(filters);
            ts.replace(at, at + filters.length(), "@UseFilters(EnvelopeFilter, ReferenceCycleFilter)\n");
            at = ts.indexOf("\n@NestController('api')");
            ts.insert(at, "import { cutCycles, ReferenceCycleFilter } from './cycles';\n");
        }
        var web = domain.getRuleBlock().getWebServiceNames();
        for (var scenario : scenarios.all()) {
            boolean exposed = web.contains(scenario.getFuncName());
            if (testing ? !exposed : exposed && !hasProjectedRequest(scenario))
                emitEnvelope(ts, scenario, qualified);
        }
        return ts.append("}\n").toString().replace("from './", "from '" + imports);
    }

    private void emitEndpoint(StringBuilder ts, SppScenario scenario, TsOpenApi api) throws CompilationException {
        var declarations = InterfaceDeclarations.operations(scenario);
        var declaration = declarations.isEmpty() ? null : declarations.getFirst();
        if (declaration != null && declaration.hasRequestMapping()) {
            emitProjectedEndpoint(ts, scenario, declaration, scenario.getFuncName());
            api.add(domain, scenario, null, declaration);
        } else {
            var endpoint = routes.derive(scenario, declaration);
            api.add(domain, scenario, endpoint, declaration);
            emitResource(ts, scenario, declaration, endpoint, scenario.getFuncName());
            if (endpoint.legacyGet() != null)
                emitResource(ts, scenario, declaration, endpoint.legacyGet(), scenario.getFuncName() + "LegacyGet");
        }
        // Further APP interface blocks on the same scenario: each its own route, handler and projection.
        for (int index = 1; index < declarations.size(); index++) {
            var alias = declarations.get(index);
            if (alias.path() == null || !alias.hasRequestMapping())
                throw unsupported("additional APP interface block without an explicit path and @payload request on "
                        + scenario.getFuncName());
            String handler = scenario.getFuncName() + "_" + (index + 1);
            emitProjectedEndpoint(ts, scenario, alias, handler);
            api.add(domain, scenario, null, alias, handler);
        }
    }

    private void emitResource(StringBuilder ts, SppScenario scenario, InterfaceDeclarations.Operation declaration,
                              ResourceRoutes.Endpoint endpoint, String handler) throws CompilationException {
        String decorator = DECORATORS.get(endpoint.method());
        if (decorator == null) throw unsupported("HTTP method " + endpoint.method());
        ts.append("\n  @").append(decorator).append("(")
                .append(quote(endpoint.path().replaceAll("\\{([^}]+)}", ":$1"))).append(")\n")
                .append("  @HttpCode(").append(endpoint.createsRoot() && "POST".equals(endpoint.method()) ? 201 : 200)
                .append(")\n  async ").append(handler).append("(");
        var args = new ArrayList<String>();
        if (!endpoint.pathFacts().isEmpty()) args.add("@Param() path: Record<string, string>");
        if (!endpoint.input().isEmpty()) args.add((endpoint.queryParameters() ? "@Query()" : "@Body()") + " input: unknown");
        if (TsRequests.context(scenario)) args.add(INGRESS_ARGS);
        var formats = domain.getRuleBlock().getReplyFormats().bindings(domain, scenario);
        if (!formats.isEmpty()) args.add("@Headers('accept-language') language?: string");
        ts.append(String.join(", ", args)).append(") {\n");
        if (TsRequests.context(scenario)) ts.append("    const context = webRequestContext(request, response);\n");
        if (!endpoint.input().isEmpty()) ts.append("    const fields = decodeRequest(() => inputObject(input));\n");
        ts.append(cutsReply(scenario) ? "    const result = cutCycles(await this.service." : "    const result = await this.service.").append(scenario.getFuncName()).append("(\n");
        for (var participant : parameters(scenario)) {
            if (participant.getArrayDimension() != 0 || !(participant.getType() instanceof SppClass model)
                    || model.getType() == null) {
                String value = endpoint.input().stream().filter(fact -> fact.participant() == participant)
                        .findFirst().map(fact -> "fields[" + quote(endpoint.queryParameters()
                                ? fact.name() : participant.getParticipantWireName()) + "]").orElse("undefined");
                ts.append("      ").append(decodeParticipant(participant, value)).append(",\n");
                continue;
            }
            ts.append("      decodeRequest(() => model.read").append(participant.getType().getName()).append("({\n");
            var through = new ArrayList<ResourceRoutes.RestFact>();
            for (var fact : endpoint.pathFacts()) {
                if (fact.participant() != participant) continue;
                if (!fact.through().isEmpty()) through.add(fact);
                else ts.append("        ").append(fact.field().getName()).append(": path.").append(fact.name()).append(",\n");
            }
            var heads = new LinkedHashSet<SppField>();
            for (var fact : through) heads.add(fact.through().getFirst());
            for (var fact : endpoint.input()) {
                if (fact.participant() != participant) continue;
                String field = fact.field().getName();
                String value = endpoint.queryParameters() ? "fields." + fact.name()
                        : "inputAt(fields, " + json(List.of(participant.getParticipantWireName(), field)) + ")";
                if (heads.remove(fact.field())) value = throughValue(through, fact.field(), 0, value);
                ts.append("        ").append(field).append(": ").append(value).append(",\n");
            }
            for (var head : heads)
                ts.append("        ").append(head.getName()).append(": ").append(throughValue(through, head, 0, null)).append(",\n");
            ts.append(TsNestEmitter.hasParticipantArrays(model) ? "      }, true)),\n" : "      })),\n");
        }
        if (TsRequests.coordinated(scenario)) ts.append("      context,\n");
        ts.append(cutsReply(scenario) ? "    ));\n" : "    );\n");
        if (declaration != null && !declaration.response().isEmpty()) {
            emitReply(ts, scenario, declaration.response(), formats);
        } else {
            ts.append("    return {\n");
            for (var group : ResourceRoutes.byParticipant(endpoint.response()).entrySet()) {
                String role = quote(group.getKey().getParticipantWireName());
                String value = "result[" + role + "]";
                var facts = group.getValue();
                ts.append("      ").append(role).append(": ");
                if (facts.getFirst().field() == null) {
                    ts.append("wireFact(").append(value).append("),\n");
                    continue;
                }
                ts.append("{\n");
                for (var fact : facts) {
                    String field = quote(fact.field().getName());
                    ts.append("        ").append(field).append(": wireFact(")
                            .append(value).append("[").append(field).append("]),\n");
                }
                ts.append("      },\n");
            }
            ts.append("    };\n");
        }
        ts.append("  }\n");
    }

    /**
     * The value of a reference whose key comes from the path (buyer for cart.buyer.membershipNumber): the request's
     * object when it is also an input, with the path value written last so the path wins.
     */
    private static String throughValue(List<ResourceRoutes.RestFact> facts, SppField step, int depth, String input) {
        var entries = new ArrayList<String>();
        if (input != null) entries.add("...inputObject(" + input + ")");
        var nested = new LinkedHashSet<SppField>();
        for (var fact : facts) {
            if (fact.through().size() <= depth || fact.through().get(depth) != step) continue;
            if (fact.through().size() == depth + 1) entries.add(fact.field().getName() + ": path." + fact.name());
            else nested.add(fact.through().get(depth + 1));
        }
        for (var next : nested) entries.add(next.getName() + ": " + throughValue(facts, next, depth + 1, null));
        return "{ " + String.join(", ", entries) + " }";
    }

    private static boolean hasProjectedRequest(SppScenario scenario) {
        var operation = InterfaceDeclarations.operation(scenario);
        return operation != null && operation.hasRequestMapping();
    }

    private void emitProjectedEndpoint(StringBuilder ts, SppScenario scenario, InterfaceDeclarations.Operation operation,
                                       String handler) throws CompilationException {
        if (operation.path() == null) throw unsupported("APP payload without an explicit path on " + scenario.getFuncName());
        String method = Objects.requireNonNullElse(operation.method(), "PUT");
        String path = "/" + domain.getName() + "/" + operation.path();
        paths.reserveResourcePath(method, path);
        var inputs = new LinkedHashMap<SppLocalVar, Map<SppField, String>>();
        var sources = new LinkedHashSet<String>();
        for (var entry : operation.request()) {
            var participant = projectionParticipant(scenario, entry.participant(), entry.field());
            sources.add(entry.kind());
            String name = quote(entry.name());
            String value = switch (entry.kind()) {
                case "path", "query" -> entry.kind() + "[" + name + "]";
                case "body" -> "inputAt(fields, " + json(entry.name().split("\\.")) + ")";
                case "generate" -> "randomUUID()";
                default -> throw unsupported("APP payload input " + entry.kind());
            };
            var field = ((SppClass) participant.getType()).getField(entry.field());
            if (!field.isSystemResult())
                inputs.computeIfAbsent(participant, ignored -> new LinkedHashMap<>()).put(field, value);
        }
        var args = new ArrayList<String>();
        if (sources.contains("path")) args.add("@Param() path: Record<string, string>");
        if (sources.contains("query")) args.add("@Query() query: Record<string, string>");
        if (sources.contains("body")) args.add("@Body() body: unknown");
        if (TsRequests.context(scenario)) args.add(INGRESS_ARGS);
        var formats = domain.getRuleBlock().getReplyFormats().bindings(domain, scenario);
        if (!formats.isEmpty()) args.add("@Headers('accept-language') language?: string");
        ts.append("\n  @").append(DECORATORS.get(method)).append("(")
                .append(quote(path.replaceAll("\\{([^}]+)}", ":$1"))).append(")\n  @HttpCode(200)\n  async ")
                .append(handler).append("(").append(String.join(", ", args)).append(") {\n");
        if (TsRequests.context(scenario)) ts.append("    const context = webRequestContext(request, response);\n");
        if (sources.contains("body")) ts.append("    const fields = decodeRequest(() => inputObject(body));\n");
        var arguments = new ArrayList<String>();
        int index = 0;
        for (var participant : parameters(scenario)) {
            // Use the usual model defaults for fields the contract does not supply.
            String input = "$input" + index++;
            arguments.add(input);
            ts.append("    const ").append(input).append(" = ")
                    .append(decodeParticipant(participant, "undefined")).append(";\n");
            for (var entry : inputs.getOrDefault(participant, Map.of()).entrySet()) {
                var field = entry.getKey();
                String value = "$value" + index++;
                ts.append("    const ").append(value).append(" = ").append(entry.getValue()).append(";\n");
                ts.append("    if (").append(value).append(" !== undefined) ").append(input)
                        .append("[").append(quote(field.getName())).append("] = decodeRequest(() => ")
                        .append(TsNestEmitter.decode(field, value, "model.", "true")).append(");\n");
            }
        }
        ts.append(cutsReply(scenario) ? "    const result = cutCycles(await this.service." : "    const result = await this.service.").append(scenario.getFuncName()).append("(\n");
        for (String argument : arguments) ts.append("      ").append(argument).append(",\n");
        if (TsRequests.coordinated(scenario)) ts.append("      context,\n");
        ts.append(cutsReply(scenario) ? "    ));\n" : "    );\n");
        if (operation.response().isEmpty()) ts.append("    return wireFact(result);\n");
        else emitReply(ts, scenario, operation.response(), formats);
        ts.append("  }\n");
    }

    private void emitReply(StringBuilder ts, SppScenario scenario, List<InterfaceDeclarations.ResponseEntry> entries,
                           List<ReplyFormats.Binding> formats) throws CompilationException {
        ts.append("    return projectReply([\n");
        for (var entry : entries) {
            var participant = projectionParticipant(scenario, entry.participant(), entry.field());
            String path = participant.getName() + "." + entry.field();
            var binding = formats.stream().filter(format -> format.target().equalsIgnoreCase(path)
                    || format.target().equalsIgnoreCase(entry.participant() + "." + entry.field())).findFirst().orElse(null);
            String reply = binding == null ? "result[" + quote(participant.getParticipantWireName()) + "]?.[" + quote(entry.field()) + "]"
                    : localizedReply(scenario, binding);
            ts.append("      [").append(json(entry.wireName().split("\\."))).append(", ").append(reply).append("],\n");
        }
        ts.append("    ]);\n");
    }

    private String localizedReply(SppScenario scenario, ReplyFormats.Binding binding) throws CompilationException {
        var rules = domain.getRuleBlock();
        String fallback = Objects.requireNonNullElse(rules.getDefaultLocale(), "en-US");
        var translations = new TreeMap<String, Map<String, String>>();
        var defaults = rules.getReplyFormats().defaults(domain);
        translations.put(fallback, defaults);
        rules.getConstantTranslations().forEach((locale, terms) -> {
            var translated = new TreeMap<>(defaults);
            terms.forEach((key, value) -> translated.put(key, ReplyFormats.text(value)));
            translations.put(locale, translated);
        });
        String key = binding.key() == null ? "null" : quote(binding.key());
        var args = new ArrayList<String>();
        for (var argument : binding.arguments().entrySet())
            args.add(quote(argument.getKey()) + ": " + localizedFact(scenario, argument.getValue()));
        return "renderLocalized(language, " + quote(fallback) + ", " + json(translations) + ", " + key
                + ", {" + String.join(", ", args) + "}, " + localizedFact(scenario, binding.source()) + ")";
    }

    private static String localizedFact(SppScenario scenario, ReplyFormats.Fact fact) throws CompilationException {
        if (fact == null) return "null";
        String[] path = fact.path().split("\\.");
        var parameter = parameters(scenario).stream().filter(value -> value.getName().equalsIgnoreCase(path[0])
                || value.getParticipantWireName().equalsIgnoreCase(path[0])).findFirst()
                .orElseThrow(() -> unsupported("APP localized reply fact " + fact.path()));
        path[0] = parameter.getParticipantWireName();
        var field = scenario.getServiceBody().getQualifieField(fact.path());
        var dims = field == null ? null : NumericBinding.dimensions(Objects.toString(
                field.getPhysicalNumericSpecification(), field.getDeclaredNumericSpecification()));
        String label = fact.label() == null ? "null" : quote(fact.label().getName());
        return "[inputAt(result, " + json(path) + "), " + label + ", " + (dims == null ? "null" : dims[1]) + "]";
    }

    static SppLocalVar projectionParticipant(SppScenario scenario, String name, String field)
            throws CompilationException {
        for (var parameter : parameters(scenario)) {
            if (parameter.getArrayDimension() == 0 && parameter.getType() instanceof SppClass model
                    && (parameter.getName().equals(name) || parameter.getParticipantWireName().equalsIgnoreCase(name)
                        || model.getName().equals(name)) && model.getField(field) != null) return parameter;
        }
        throw unsupported("APP payload field " + name + "." + field + " on " + scenario.getFuncName());
    }

    private static String decodeParticipant(SppLocalVar participant, String value) throws CompilationException {
        return "decodeRequest(() => " + TsNestEmitter.decode(participant, value, "model.", "true") + ")";
    }

    private void emitEnvelope(StringBuilder ts, SppScenario scenario, boolean qualified) throws CompilationException {
        String name = scenario.getFuncName();
        ts.append("\n  @Post(").append(quote(qualified ? domain.getName() + "." + name : name))
                .append(")\n  @HttpCode(200)\n  async ").append(name).append("(@Body() input: unknown");
        if (TsRequests.context(scenario)) ts.append(", ").append(INGRESS_ARGS);
        ts.append(") {\n    const fields = decodeRequest(() => inputObject(input));\n");
        if (TsRequests.context(scenario)) ts.append("    const context = webRequestContext(request, response);\n");
        ts.append("    const participants = {\n");
        for (var param : parameters(scenario)) {
            String key = quote(param.getParticipantWireName());
            ts.append("      ").append(key).append(": ").append(decodeParticipant(param, "fields[" + key + "]")).append(",\n");
        }
        ts.append("    };\n");
        var header = TsRequests.header(scenario);
        if (header != null) {
            if (!header.getExtendsHeaders().isEmpty()) throw unsupported("inherited request header " + header.getName());
            ts.append("    const appHeader = {\n");
            for (var field : header.getSppExtendFields()) {
                if (field.getArrayDimension() != 0 || !header.isStringField(field) || field.getDefaultValue() != null)
                    throw unsupported("request header field " + field.getName());
                String source = switch (field.getName()) {
                    case "callerId" -> "context.caller";
                    case "requestSerialNumber" -> "context.serial";
                    case "callMode" -> "'REMOTE'";
                    case "callOrigin" -> "context.origin";
                    default -> {
                        String supplied = "decodeRequest(() => model.inputString(inputAt(input, ['AppHeader', " + quote(field.getName()) + "])))";
                        yield field.getName().equals(header.getPreferredUniqueIdempotencyFieldName())
                                ? "(" + supplied + "?.trim() || " + quote(name + ":") + " + randomUUID())" : supplied;
                    }
                };
                ts.append("      ").append(quote(field.getName())).append(": ").append(source).append(",\n");
            }
            ts.append("    };\n");
        }
        ts.append(cutsReply(scenario) ? "    const result = cutCycles(await withEnvelopeParticipants(\n" : "    const result = await withEnvelopeParticipants(\n")
                .append("      () => this.service.").append(name).append("(\n");
        for (var param : parameters(scenario))
            ts.append("        participants[").append(quote(param.getParticipantWireName())).append("],\n");
        if (TsRequests.coordinated(scenario)) ts.append("        context,\n");
        ts.append(cutsReply(scenario) ? "      ),\n      () => wireFact(cutCycles(" : "      ),\n      () => wireFact(")
                .append(header == null ? "participants" : "{ ...participants, AppHeader: appHeader }")
                .append(cutsReply(scenario) ? ")),\n    ));\n" : "),\n    );\n")
                .append("    return { result: { technicalStatus: null }, replayed: ")
                .append(TsRequests.coordinated(scenario) ? "context.replayed" : "false").append(", participants: {\n");
        if (header != null) ts.append("      AppHeader: appHeader,\n");
        for (var param : parameters(scenario)) {
            String key = quote(param.getParticipantWireName());
            ts.append("      ").append(key).append(": wireFact(result[").append(key).append("]),\n");
        }
        ts.append("    } };\n  }\n");
    }
}
