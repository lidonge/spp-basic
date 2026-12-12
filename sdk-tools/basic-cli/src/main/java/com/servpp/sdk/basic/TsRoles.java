package com.servpp.sdk.basic;

import com.servpp.lang.models.*;
import com.servpp.sdk.CompilationException;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import static com.servpp.lang.general.IConstance.ServiceType.query;
import static com.servpp.sdk.basic.TsNestEmitter.unsupported;

final class TsRoles {
    private final SppDomain domain;
    private final Map<String, TsRepository> repositories;
    private final Map<SppService, String> hydrations = new LinkedHashMap<>();
    private final Set<String> providerDomains = new LinkedHashSet<>();
    private final Set<SppService> active = new LinkedHashSet<>();
    private boolean providerFakes;

    TsRoles(SppDomain domain, Map<String, TsRepository> repositories) {
        this.domain = domain;
        this.repositories = repositories;
    }

    String hydrate(SppService service, int participant, String role, String db, String lock)
            throws CompilationException {
        if (service.getRoleHydrations().isEmpty()) return "true";
        return "await roles." + register(service, participant) + "(" + db + ", " + role + ", " + lock + ")";
    }

    void enableProviderFakes(boolean enable) {
        providerFakes = enable && repositories.size() > 1;
    }

    boolean providerFakes() {
        return providerFakes;
    }

    /** The domain whose application tables store the named model, when exactly one does. */
    String ownerOfTable(String model) {
        var owners = repositories.entrySet().stream().filter(entry -> entry.getValue().table(model) != null)
                .map(Map.Entry::getKey).toList();
        return owners.size() == 1 ? owners.getFirst() : null;
    }

    boolean anyQuantum() {
        return repositories.values().stream().anyMatch(TsRepository::hasQuantum);
    }

    TsRepository repository(String owner) {
        return repositories.get(owner);
    }

    boolean hasHydration() {
        return !hydrations.isEmpty();
    }

    String emit() {
        var ts = new StringBuilder("""
                import type { Kysely } from 'kysely';
                import type { Database } from './repository';
                import { confirmIdentity } from './wire';
                """);
        if (providerFakes) ts.append("import { applyProviderFake } from '../../provider-fakes';\n");
        for (String owner : providerDomains) {
            String path = owner.equals(domain.getName()) ? "." : "../" + owner;
            ts.append("import * as model_").append(owner).append(" from '").append(path).append("/model';\n")
                    .append("import * as repository_").append(owner).append(" from '").append(path).append("/repository';\n");
        }
        for (var helper : hydrations.values()) ts.append(helper);
        return ts.toString();
    }

    private String register(SppService service, int participant) throws CompilationException {
        String owner = service.getDeclaringDomain().getName();
        String function = "hydrate_" + owner + "_" + service.getFuncName();
        if (hydrations.containsKey(service)) return function;
        if (!active.add(service)) throw unsupported("recursive APP role hydration on " + service.getFuncName());
        var role = (SppClass) TsScenarios.parameters(service).get(participant).getType();
        providerDomains.add(owner);
        var ts = new StringBuilder("\nexport async function ").append(function)
                .append("(db: Kysely<Database>, value: model_").append(owner).append('.').append(role.getName())
                .append(", lock: boolean): Promise<boolean> {\n");
        for (var step : service.getRoleHydrations()) {
            if (step.participantIndex() != participant || service.isQueryFromPerformers())
                throw unsupported("APP role hydration without a local lookup result on " + service.getFuncName());
            emitStep(ts, service, step, role);
        }
        ts.append("  return true;\n}\n");
        active.remove(service);
        hydrations.put(service, ts.toString());
        return function;
    }

    private void emitStep(StringBuilder ts, SppService service, SppService.RoleHydration step, SppClass role)
            throws CompilationException {
        String target = step.binding().getTarget();
        String diagnostic = "APP role hydration " + target + " on " + service.getFuncName();
        String[] binding = target.split("\\.", 2);
        var owner = binding.length == 2 && repositories.containsKey(binding[0])
                ? domain.getProject().getDomain(binding[0]) : null;
        var provider = owner == null ? null : owner.getMapsOfClass().values().stream()
                .filter(SppService.class::isInstance).map(SppService.class::cast)
                .filter(candidate -> binding[1].equals(candidate.getFuncName())).findFirst().orElse(null);
        if (provider == null || provider.hasLocalServiceBinding() || !provider.isImplicitParticipantCrud()
                || provider.getServiceType() != query || TsScenarios.parameters(provider).size() != 1)
            throw unsupported(diagnostic + " without a LOCAL key lookup");
        var performer = (SppClass) TsScenarios.parameters(provider).getFirst().getType();
        var table = repositories.get(binding[0]).table(performer.getName());
        if (table == null || TsScenarios.parameters(provider).getFirst().getArrayDimension() != 0)
            throw unsupported(diagnostic + " without a scalar provider table");
        var slots = role.getSppFieldList().stream()
                .filter(field -> field.getType() == step.performer() && field.getArrayDimension() == 0).toList();
        if (slots.size() > 1 || slots.isEmpty() && step.mapper().getEntities().size() != 1)
            throw unsupported(diagnostic + " with ambiguous performer slots");
        providerDomains.add(binding[0]);

        var reads = new StringBuilder();
        var writes = new StringBuilder();
        for (var field : role.getSppFieldList()) {
            if (field.isSnapshotStorageFact() || !slots.isEmpty() && field.isPerformerRelation()) continue;
            String name = field.getName();
            if (step.mapper().hasExpression(name)) throw unsupported(diagnostic + " with a calculated mapping");
            var mapped = step.mapper().getField(name);
            var other = mapped instanceof SppRoleField fact ? performer.getField(fact.getEntityName())
                    : step.mapper().isMapSame() || step.mapper().isTakeAll() ? performer.getField(name) : null;
            if (other == null) continue;
            if (field.isQuantum() || other.isQuantum() || field.getArrayDimension() != 0 || other.getArrayDimension() != 0
                    || !field.getType().getName().equals(other.getType().getName()))
                throw unsupported(diagnostic + " with a converted fact " + name);
            reads.append("      $performer.").append(other.getName()).append(" = value.").append(name).append(";\n");
            writes.append("      value.").append(name).append(" = $performer.").append(other.getName()).append(";\n");
        }
        String initializer = slots.isEmpty() ? "model_" + binding[0] + ".read" + performer.getName() + "({})"
                : "value." + slots.getFirst().getName();
        if (slots.isEmpty() && reads.isEmpty()) throw unsupported(diagnostic + " without mapped facts");
        ts.append("  {\n    const $performer = ").append(initializer).append(";\n    if ($performer != null) {\n")
                .append(reads).append("      if (");
        if (providerFakes && !binding[0].equals(service.getDeclaringDomain().getName()))
            ts.append("!applyProviderFake(").append(TsNestEmitter.quote(service.getDeclaringDomain().getName()))
                    .append(", ").append(TsNestEmitter.quote(target)).append(", true, [{ name: ")
                    .append(TsNestEmitter.quote(TsScenarios.parameters(provider).getFirst().getParticipantWireName()))
                    .append(", type: ").append(TsNestEmitter.quote(performer.getName())).append(", value: $performer, read: model_")
                    .append(binding[0]).append(".read").append(performer.getName()).append(" }]) && (");
        ts.append("!await repository_").append(binding[0]).append(".find")
                .append(performer.getName()).append("(db, $performer, lock)");
        if (!provider.getRoleHydrations().isEmpty())
            ts.append(" || !await ").append(register(provider, 0)).append("(db, $performer, lock)");
        if (providerFakes && !binding[0].equals(service.getDeclaringDomain().getName())) ts.append(")");
        ts.append(") {\n        confirmIdentity(value, false);\n        return false;\n      }\n")
                .append(writes).append("    }\n  }\n");
    }
}
