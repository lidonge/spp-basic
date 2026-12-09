package com.servpp.sdk.basic;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppScenario;
import com.servpp.lang.models.app.InterfaceDeclarations;
import com.servpp.sdk.CompilationException;

import java.util.*;

import static com.servpp.sdk.basic.TsNestEmitter.*;
import static com.servpp.sdk.basic.TsScenarios.parameters;
import static com.servpp.sdk.basic.TsExpressions.numeric;

final class TsController {
    private static final Map<String, String> DECORATORS = Map.of(
            "GET", "Get", "POST", "Post", "PUT", "Put", "PATCH", "Patch", "DELETE", "Delete");
    private final SppDomain domain;
    private final TsScenarios scenarios;
    private final ResourceRoutes routes;

    TsController(SppDomain domain, TsRepository repository, TsScenarios scenarios) {
        this.domain = domain;
        this.scenarios = scenarios;
        routes = new ResourceRoutes(domain, repository::keys, new ResourceRoutes.Paths(), scenarios::fieldUsage);
    }

    String emit() throws CompilationException {
        var ts = new StringBuilder("""
                import { Body, Controller as NestController, Delete, Get, HttpCode, Inject, Param, Patch, Post, Put, Query } from '@nestjs/common';
                import * as model from './model';
                import { Service } from './service';
                import { inputObject, wireNumber } from './wire';

                """);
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

    String envelope() {
        var ts = new StringBuilder("""
                import { Body, Controller as NestController, HttpCode, Inject, Post, UseFilters } from '@nestjs/common';
                import * as model from './model';
                import { Service } from './service';
                import { EnvelopeFilter } from './problem';
                import { inputObject, wireParticipant } from './wire';

                @NestController('api')
                @UseFilters(EnvelopeFilter)
                export class EnvelopeController {
                  constructor(@Inject(Service) private readonly service: Service) {}
                """);
        boolean qualified = !domain.getRuleBlock().getApplicationDeployments().isEmpty();
        var web = domain.getRuleBlock().getWebServiceNames();
        for (var scenario : scenarios.all()) {
            if (web.contains(scenario.getFuncName())) emitEnvelope(ts, scenario, qualified);
        }
        return ts.append("}\n").toString();
    }

    private void emitEndpoint(StringBuilder ts, SppScenario scenario) throws CompilationException {
        var declaration = InterfaceDeclarations.operation(scenario);
        if (declaration != null && (!declaration.request().isEmpty() || !declaration.response().isEmpty()))
            throw unsupported("explicit APP payload on " + scenario.getFuncName());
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
        ts.append(String.join(", ", args)).append(") {\n");
        if (!endpoint.input().isEmpty()) ts.append("    const fields = inputObject(input);\n");
        ts.append("    const result = await this.service.").append(scenario.getFuncName()).append("(\n");
        for (var participant : parameters(scenario)) {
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
        ts.append("    );\n    return {\n");
        for (var fact : endpoint.response()) {
            String value = "result[" + quote(fact.participant().getParticipantWireName()) + "]." + fact.field().getName();
            ts.append("      ").append(fact.name()).append(": ")
                    .append(numeric(fact.field()) ? "wireNumber(" + value + ")" : value).append(",\n");
        }
        ts.append("    };\n  }\n");
    }

    private void emitEnvelope(StringBuilder ts, SppScenario scenario, boolean qualified) {
        String name = scenario.getFuncName();
        ts.append("\n  @Post(").append(quote(qualified ? domain.getName() + "." + name : name))
                .append(")\n  @HttpCode(200)\n  async ").append(name).append("(@Body() input: unknown) {\n")
                .append("    const participants = inputObject(input);\n")
                .append("    const result = await this.service.").append(name).append("(\n");
        for (var param : parameters(scenario)) {
            ts.append("      model.read").append(param.getType().getName()).append("(participants[")
                    .append(quote(param.getParticipantWireName())).append("]),\n");
        }
        ts.append("    );\n    return { result: { technicalStatus: null }, replayed: false, participants: {\n");
        for (var param : parameters(scenario)) {
            String key = quote(param.getParticipantWireName());
            ts.append("      ").append(key).append(": wireParticipant(result[").append(key).append("]),\n");
        }
        ts.append("    } };\n  }\n");
    }
}
