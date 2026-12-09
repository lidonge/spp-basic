package com.servpp.sdk.basic;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.SppScenario;
import com.servpp.lang.models.app.InterfaceDeclarations;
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
    private final ResourceRoutes.Paths paths = new ResourceRoutes.Paths();

    TsController(SppDomain domain, TsRepository repository, TsScenarios scenarios) {
        this.domain = domain;
        this.scenarios = scenarios;
        routes = new ResourceRoutes(domain, repository::keys, paths, scenarios::fieldUsage);
    }

    String emit() throws CompilationException {
        var ts = new StringBuilder("""
                import { Body, Controller as NestController, Delete, Get, HttpCode, Inject, Param, Patch, Post, Put, Query } from '@nestjs/common';
                import * as model from './model';
                import { Service } from './service';
                import { randomUUID } from 'node:crypto';
                import { inputObject, inputAt, projectReply, wireFact } from './wire';

                """);
        if (TsRequests.needed(domain)) ts.insert(0, INGRESS_IMPORTS);
        var statuses = new TreeMap<>(InterfaceDeclarations.rejectionStatuses(domain));
        statuses.values().removeIf(status -> status < 400 || status >= 500);
        Integer fallback = InterfaceDeclarations.fallbackStatus(domain);
        ts.append("export const rejectionStatuses = ").append(json(statuses)).append(";\n");
        ts.append("export const fallbackStatus = ")
                .append(fallback != null && fallback >= 400 && fallback < 500 ? fallback : 0).append(";\n");
        ts.append("""

                @NestController()
                export class Controller {
                  constructor(@Inject(Service) private readonly service: Service) {}
                """);
        var web = domain.getRuleBlock().getWebServiceNames();
        var exposed = scenarios.all().stream().filter(scenario -> web.contains(scenario.getFuncName())).toList();
        for (var scenario : exposed) emitEndpoint(ts, scenario);
        return ts.append("}\n").toString();
    }

    String envelope() throws CompilationException {
        var ts = new StringBuilder("""
                import { Body, Controller as NestController, HttpCode, Inject, Post, UseFilters } from '@nestjs/common';
                import * as model from './model';
                import { Service } from './service';
                import { EnvelopeFilter } from './problem';
                import { inputAt, inputObject, wireFact } from './wire';
                import { randomUUID } from 'node:crypto';

                @NestController('api')
                @UseFilters(EnvelopeFilter)
                export class EnvelopeController {
                  constructor(@Inject(Service) private readonly service: Service) {}
                """);
        if (TsRequests.needed(domain)) ts.insert(0, INGRESS_IMPORTS);
        boolean qualified = !domain.getRuleBlock().getApplicationDeployments().isEmpty();
        var web = domain.getRuleBlock().getWebServiceNames();
        for (var scenario : scenarios.all()) {
            if (web.contains(scenario.getFuncName()) && !hasProjectedRequest(scenario)) emitEnvelope(ts, scenario, qualified);
        }
        return ts.append("}\n").toString();
    }

    private void emitEndpoint(StringBuilder ts, SppScenario scenario) throws CompilationException {
        var declaration = InterfaceDeclarations.operation(scenario);
        if (declaration != null && declaration.hasRequestMapping()) {
            emitProjectedEndpoint(ts, scenario, declaration);
            return;
        }
        var endpoint = routes.derive(scenario, declaration);
        String decorator = DECORATORS.get(endpoint.method());
        if (decorator == null) throw unsupported("HTTP method " + endpoint.method());
        ts.append("\n  @").append(decorator).append("(")
                .append(quote(endpoint.path().replaceAll("\\{([^}]+)}", ":$1"))).append(")\n")
                .append("  @HttpCode(").append(endpoint.createsRoot() && "POST".equals(endpoint.method()) ? 201 : 200)
                .append(")\n  async ").append(scenario.getFuncName()).append("(");
        var args = new ArrayList<String>();
        if (!endpoint.pathFacts().isEmpty()) args.add("@Param() path: Record<string, string>");
        if (!endpoint.input().isEmpty()) args.add((endpoint.queryParameters() ? "@Query()" : "@Body()") + " input: unknown");
        if (TsRequests.context(scenario)) args.add(INGRESS_ARGS);
        ts.append(String.join(", ", args)).append(") {\n");
        if (TsRequests.context(scenario)) ts.append("    const context = webRequestContext(request, response);\n");
        if (!endpoint.input().isEmpty()) ts.append("    const fields = inputObject(input);\n");
        ts.append("    const result = await this.service.").append(scenario.getFuncName()).append("(\n");
        for (var participant : parameters(scenario)) {
            if (participant.getArrayDimension() != 0 || !(participant.getType() instanceof SppClass model)
                    || model.getType() == null) {
                String value = endpoint.input().stream().filter(fact -> fact.participant() == participant)
                        .findFirst().map(fact -> "fields[" + quote(fact.name()) + "]").orElse("undefined");
                ts.append("      ").append(decodeParticipant(participant, value)).append(",\n");
                continue;
            }
            ts.append("      model.read").append(participant.getType().getName()).append("({\n");
            for (var fact : endpoint.pathFacts()) {
                if (fact.participant() == participant)
                    ts.append("        ").append(fact.field().getName()).append(": path.").append(fact.name()).append(",\n");
            }
            for (var fact : endpoint.input()) {
                if (fact.participant() == participant)
                    ts.append("        ").append(fact.field().getName()).append(": fields.").append(fact.name()).append(",\n");
            }
            ts.append("      }),\n");
        }
        if (TsRequests.coordinated(scenario)) ts.append("      context,\n");
        ts.append("    );\n");
        if (declaration != null && !declaration.response().isEmpty()) {
            emitReply(ts, scenario, declaration.response());
        } else {
            ts.append("    return {\n");
            for (var fact : endpoint.response()) {
                String value = "result[" + quote(fact.participant().getParticipantWireName()) + "]";
                if (fact.field() != null) value += "." + fact.field().getName();
                ts.append("      ").append(fact.name()).append(": wireFact(").append(value).append("),\n");
            }
            ts.append("    };\n");
        }
        ts.append("  }\n");
    }

    private static boolean hasProjectedRequest(SppScenario scenario) {
        var operation = InterfaceDeclarations.operation(scenario);
        return operation != null && operation.hasRequestMapping();
    }

    private void emitProjectedEndpoint(StringBuilder ts, SppScenario scenario, InterfaceDeclarations.Operation operation)
            throws CompilationException {
        if (operation.path() == null) throw unsupported("APP payload without an explicit path on " + scenario.getFuncName());
        String method = Objects.requireNonNullElse(operation.method(), "PUT");
        String path = "/" + domain.getName() + "/" + operation.path();
        paths.reserveResourcePath(method, path);
        var inputs = new LinkedHashMap<SppLocalVar, List<String>>();
        var sources = new LinkedHashSet<String>();
        for (var entry : operation.request()) {
            var participant = projectionParticipant(scenario, entry.participant(), entry.field());
            sources.add(entry.kind());
            String name = quote(entry.name());
            String value = switch (entry.kind()) {
                case "path", "query" -> entry.kind() + "[" + name + "]";
                case "body" -> "inputAt(body, " + json(entry.name().split("\\.")) + ")";
                case "generate" -> "randomUUID()";
                default -> throw unsupported("APP payload input " + entry.kind());
            };
            inputs.computeIfAbsent(participant, ignored -> new ArrayList<>()).add(quote(entry.field()) + ": " + value);
        }
        var args = new ArrayList<String>();
        if (sources.contains("path")) args.add("@Param() path: Record<string, string>");
        if (sources.contains("query")) args.add("@Query() query: Record<string, string>");
        if (sources.contains("body")) args.add("@Body() body: unknown");
        if (TsRequests.context(scenario)) args.add(INGRESS_ARGS);
        ts.append("\n  @").append(DECORATORS.get(method)).append("(")
                .append(quote(path.replaceAll("\\{([^}]+)}", ":$1"))).append(")\n  @HttpCode(200)\n  async ")
                .append(scenario.getFuncName()).append("(").append(String.join(", ", args)).append(") {\n");
        if (TsRequests.context(scenario)) ts.append("    const context = webRequestContext(request, response);\n");
        ts.append("    const result = await this.service.").append(scenario.getFuncName()).append("(\n");
        for (var participant : parameters(scenario)) {
            ts.append("      ").append(decodeParticipant(participant,
                    "{ " + String.join(", ", inputs.getOrDefault(participant, List.of())) + " }")).append(",\n");
        }
        if (TsRequests.coordinated(scenario)) ts.append("      context,\n");
        ts.append("    );\n");
        if (operation.response().isEmpty()) ts.append("    return wireFact(result);\n");
        else emitReply(ts, scenario, operation.response());
        ts.append("  }\n");
    }

    private static void emitReply(StringBuilder ts, SppScenario scenario, List<InterfaceDeclarations.ResponseEntry> entries)
            throws CompilationException {
        ts.append("    return projectReply([\n");
        for (var entry : entries) {
            var participant = projectionParticipant(scenario, entry.participant(), entry.field());
            ts.append("      [").append(json(entry.wireName().split("\\."))).append(", result[")
                    .append(quote(participant.getParticipantWireName())).append("][")
                    .append(quote(entry.field())).append("]],\n");
        }
        ts.append("    ]);\n");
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
        return TsNestEmitter.decode(participant, value, "model.");
    }

    private void emitEnvelope(StringBuilder ts, SppScenario scenario, boolean qualified) throws CompilationException {
        String name = scenario.getFuncName();
        ts.append("\n  @Post(").append(quote(qualified ? domain.getName() + "." + name : name))
                .append(")\n  @HttpCode(200)\n  async ").append(name).append("(@Body() input: unknown");
        if (TsRequests.context(scenario)) ts.append(", ").append(INGRESS_ARGS);
        ts.append(") {\n    const participants = inputObject(input);\n");
        if (TsRequests.context(scenario)) ts.append("    const context = webRequestContext(request, response);\n");
        ts.append("    const result = await this.service.").append(name).append("(\n");
        for (var param : parameters(scenario)) {
            ts.append("      ").append(decodeParticipant(param, "participants["
                    + quote(param.getParticipantWireName()) + "]")).append(",\n");
        }
        if (TsRequests.coordinated(scenario)) ts.append("      context,\n");
        ts.append("    );\n    return { result: { technicalStatus: null }, replayed: ")
                .append(TsRequests.coordinated(scenario) ? "context.replayed" : "false").append(", participants: {\n");
        var header = TsRequests.header(scenario);
        if (header != null) {
            if (!header.getExtendsHeaders().isEmpty()) throw unsupported("inherited request header " + header.getName());
            ts.append("      AppHeader: {\n");
            for (var field : header.getSppExtendFields()) {
                if (field.getArrayDimension() != 0 || !header.isStringField(field) || field.getDefaultValue() != null)
                    throw unsupported("request header field " + field.getName());
                String source = switch (field.getName()) {
                    case "callerId" -> "context.caller";
                    case "requestSerialNumber" -> "context.serial";
                    case "callMode" -> "'REMOTE'";
                    case "callOrigin" -> "context.origin";
                    default -> {
                        String supplied = "model.inputString(inputAt(input, ['AppHeader', " + quote(field.getName()) + "]))";
                        yield field.getName().equals(header.getPreferredUniqueIdempotencyFieldName())
                                ? "(" + supplied + "?.trim() || " + quote(name + ":") + " + randomUUID())" : supplied;
                    }
                };
                ts.append("        ").append(quote(field.getName())).append(": ").append(source).append(",\n");
            }
            ts.append("      },\n");
        }
        for (var param : parameters(scenario)) {
            String key = quote(param.getParticipantWireName());
            ts.append("      ").append(key).append(": wireFact(result[").append(key).append("]),\n");
        }
        ts.append("    } };\n  }\n");
    }
}
