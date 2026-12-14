package com.servpp.lang.emit.native_;

import com.servpp.lang.models.SppDomain;
import com.servpp.lang.models.SppProject;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.TransactionBlock;
import com.servpp.lang.models.app.AppPhysicalBackend;
import com.servpp.lang.spi.TransactionCoordinator;
import com.servpp.lang.spi.TransactionCoordinator.Backend;
import com.servpp.lang.spi.TransactionCoordinator.Boundary;
import com.servpp.lang.spi.TransactionCoordinator.Resource;

import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** One native generation, shared by the template getters, PHY catalog and application writer. */
public final class TransactionCoordinatorEmit implements AutoCloseable {
    private static final ThreadLocal<TransactionCoordinatorEmit> CURRENT = new ThreadLocal<>();
    private final TransactionCoordinatorEmit previous = CURRENT.get();
    private final Map<SppDomain, Selection> selections = new IdentityHashMap<>();

    record Field(String name, Resource resource) {
        String declaration() { return resource.javaType() + " " + name; }
    }

    private static final class Selection {
        final AppPhysicalBackend backend;
        final TransactionCoordinator provider;
        final Map<SppService, Map<TransactionBlock, String>> calls = new IdentityHashMap<>();
        final Map<Resource, Field> fields = new LinkedHashMap<>();
        final Map<SppService, LinkedHashSet<Field>> injected = new IdentityHashMap<>();
        boolean wired;

        Selection(AppPhysicalBackend backend, TransactionCoordinator provider) {
            this.backend = backend;
            this.provider = provider;
        }
    }

    private TransactionCoordinatorEmit() { }

    public static TransactionCoordinatorEmit open(SppProject project,
            List<? extends TransactionCoordinator.Provider> hooks) {
        var generation = new TransactionCoordinatorEmit();
        for (var domain : project.getSppDomainMap().values()) {
            var rules = domain.getRuleBlock();
            for (var backend : rules.getAppPhysicalBackends()) {
                String selector = java.util.Objects.toString(backend.getConfiguration().get("coordinator"), "").trim();
                if (selector.isEmpty() || selector.equalsIgnoreCase("native")) continue;
                var facts = new Backend(domain.getName(), backend.getName(), selector,
                        rules.getDeploymentTransactionMode(), rules.getDeploymentQuantumSystem(), backend.getConfiguration());
                for (var hook : hooks) {
                    hook.transactionCoordinator(facts).ifPresent(provider -> {
                        if (generation.selections.putIfAbsent(domain, new Selection(backend, provider)) != null)
                            throw new IllegalStateException("Multiple transaction coordinator claims in " + domain.getName());
                    });
                }
            }
        }
        CURRENT.set(generation);
        return generation;
    }

    public void verifyWiring() {
        selections.forEach((domain, selected) -> {
            if (!selected.wired)
                throw new IllegalStateException("No application for transaction coordinator in " + domain.getName());
        });
    }

    @Override public void close() {
        if (previous == null) CURRENT.remove();
        else CURRENT.set(previous);
    }

    private static Selection selection(SppDomain domain) {
        var generation = CURRENT.get();
        return generation == null ? null : generation.selections.get(domain);
    }

    public static boolean claimed(SppDomain domain, AppPhysicalBackend backend) {
        var selected = selection(domain);
        return selected != null && selected.backend == backend;
    }

    // MustacheClassWriter preflights the body before rendering the constructor and source-mapped body.
    // Key by source block so the second rendering reuses both the decision and the boundary identity.
    static String stagedCall(SppService service, TransactionBlock block, List<String> modes) {
        var selected = selection(service.getDeclaringDomain());
        if (selected == null) return "com.servpp.service.ngr.LocalBlocks.staged(";
        var calls = selected.calls.computeIfAbsent(service, ignored -> new IdentityHashMap<>());
        return calls.computeIfAbsent(block, ignored -> {
            var boundary = new Boundary(service.getDeploymentServiceName(), calls.size(), block.getPropagation(), modes);
            var call = selected.provider.select(boundary);
            var field = selected.fields.computeIfAbsent(call.resource(), resource ->
                    new Field("$sppTx" + selected.fields.size(), resource));
            selected.injected.computeIfAbsent(service, key -> new LinkedHashSet<>()).add(field);
            return call.method() + "(this." + field.name() + ", " + AppWiringEmit.literal(boundary.id()) + ", ";
        });
    }

    static List<Field> fields(SppService service) {
        var selected = selection(service.getDeclaringDomain());
        var fields = selected == null ? null : selected.injected.get(service);
        return fields == null ? List.of() : List.copyOf(fields);
    }

    static List<Field> application(String name, List<AppWiringEmit.DomainServices> domains) {
        List<Field> fields = List.of();
        for (var unit : domains) {
            var selected = selection(unit.domain());
            if (selected == null) continue;
            if (!fields.isEmpty()) throw new IllegalStateException("Multiple transaction coordinator backends in " + name);
            if (unit.services().stream().noneMatch(selected.calls::containsKey))
                throw new IllegalStateException("No staged transaction for transaction coordinator in " + unit.domain().getName());
            fields = List.copyOf(selected.fields.values());
            selected.wired = true;
        }
        return fields;
    }
}
