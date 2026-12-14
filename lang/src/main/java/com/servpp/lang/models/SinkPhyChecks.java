package com.servpp.lang.models;

import com.servpp.lang.lint.CompilerDiagnostics;
import com.servpp.lang.models.app.AppQuantumStoreAdapter;
import com.servpp.lang.models.app.PushGroup;
import com.servpp.lang.spi.QuantumStoreCapability;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Platform sink libraries (APP {@code pushdown C to P}, {@code push group G}, {@code hosted.*} keys) are technical
 * bindings of the QService hosted lane. They do not promise to work under every PHY (owner, S-1205-4): a central
 * quantum store ({@code UNIFIED_STORE}) or TCC settlement commits quanta outside the hosted lane, so a sink bound
 * there would silently take a different path. This check makes that configuration a compile-time error that names
 * the APP key and the PHY. It changes no syntax; it only reads what APP and PHY already declare.
 */
public final class SinkPhyChecks {
    public static final String UNSUPPORTED = "SPP_SINK_PHY_UNSUPPORTED";
    /** Quantum systems under which no sink is supported (S-1205-4). */
    private static final Set<String> UNSUPPORTED_SYSTEMS = Set.of("UNIFIED_STORE", "TCC");

    private SinkPhyChecks() { }

    /** Run after the deployment environment has been selected for the domain (DomainDeploymentValidator). */
    public static List<String> validate(SppDomain domain) {
        var errors = new ArrayList<String>();
        var sinks = sinks(domain);
        if (sinks.isEmpty()) return errors;
        var reasons = domainReasons(domain);
        for (var sink : sinks.entrySet()) {
            var why = new ArrayList<>(reasons);
            for (String member : sink.getValue().services()) {
                if (domain.getSppClass(com.servpp.lang.general.NameUtil.firstToLowerCase(member, false)) instanceof SppService service
                        && "TCC".equals(service.getTransactionModeName()))
                    why.add("transaction mode TCC of service " + member);
            }
            if (why.isEmpty()) continue;
            report(domain, errors, sink.getValue().at(), UNSUPPORTED, "APP `" + sink.getKey()
                    + "` binds a platform sink, which does not support PHY " + String.join("; ", why)
                    + ". Sinks run only on the QService hosted lane (quantum system UNIFIED_SERVICE) or a single-process LOCAL store.",
                    "Remove the sink binding for this PHY, or deploy on a supported PHY.");
        }
        return errors;
    }

    /** One line naming the PHY the domain compiles against, for sink diagnostics. */
    public static String describePhy(SppDomain domain) {
        var rules = domain.getRuleBlock();
        var parts = new ArrayList<String>();
        if (rules.getDeploymentEnvironment() != null) parts.add("environment " + rules.getDeploymentEnvironment());
        if (rules.getDeploymentTransactionMode() != null) parts.add("transaction mode " + rules.getDeploymentTransactionMode());
        if (rules.getDeploymentQuantumSystem() != null) parts.add("quantum system " + rules.getDeploymentQuantumSystem());
        for (var store : stores(domain)) parts.add("quantumStore " + store.getName() + " (adapter " + store.getAdapterName() + ")");
        return parts.isEmpty() ? "default PHY" : String.join(", ", parts);
    }

    private record Sink(Object at, List<String> services) { }

    private static Map<String, Sink> sinks(SppDomain domain) {
        var rules = domain.getRuleBlock();
        var sinks = new LinkedHashMap<String, Sink>();
        Object first = null;
        for (var declaration : rules.getPushdowns()) {
            sinks.putIfAbsent("pushdown " + declaration.calculate() + " to " + declaration.pool(),
                    new Sink(declaration, List.of(declaration.calculate())));
            if (first == null) first = declaration;
        }
        for (PushGroup group : rules.getPushGroups()) {
            sinks.putIfAbsent("push group " + group.name(), new Sink(group, group.services()));
            if (first == null) first = group;
        }
        for (String key : rules.getHostedSettings().keySet()) sinks.putIfAbsent(key, new Sink(first, List.of()));
        return sinks;
    }

    private static List<String> domainReasons(SppDomain domain) {
        var rules = domain.getRuleBlock();
        var reasons = new ArrayList<String>();
        String environment = rules.getDeploymentEnvironment() == null ? "" : " of environment " + rules.getDeploymentEnvironment();
        String system = rules.getDeploymentQuantumSystem();
        if ("UNIFIED_STORE".equals(system)) reasons.add("quantum system UNIFIED_STORE (central quantum store)" + environment);
        else if ("TCC".equals(system)) reasons.add("quantum system TCC" + environment);
        if ("TCC".equals(rules.getDeploymentTransactionMode())) reasons.add("transaction mode TCC" + environment);
        for (var store : stores(domain)) {
            String adapter = store.getAdapterName();
            String capabilitySystem = QuantumStoreCapability.find(adapter).map(QuantumStoreCapability::quantumSystem).orElse(null);
            if ("tccObjectStore".equals(adapter) || capabilitySystem != null && UNSUPPORTED_SYSTEMS.contains(capabilitySystem)) {
                String label = "quantumStore " + store.getName() + " (adapter " + adapter + ", "
                        + ("UNIFIED_STORE".equals(capabilitySystem) ? "central quantum store" : "TCC settlement") + ")";
                if (!reasons.contains(label)) reasons.add(label);
            }
        }
        return reasons;
    }

    /** The quantum stores the selected deployment uses: the environment's resource, else every declared store. */
    private static List<AppQuantumStoreAdapter> stores(SppDomain domain) {
        var rules = domain.getRuleBlock();
        var declared = rules.getAppQuantumStoreAdapters();
        String resource = rules.getDeploymentQuantumResource();
        if (resource == null) return declared;
        var selected = declared.stream().filter(store -> resource.equals(store.getName())).toList();
        return selected.isEmpty() ? declared : selected;
    }

    private static void report(SppDomain domain, List<String> errors, Object at, String code, String message, String hint) {
        var position = at == null ? null : domain.sourceOf(at);
        if (position == null) {
            errors.add(domain.getName() + " [" + code + "] " + message);
            return;
        }
        CompilerDiagnostics.error(code, new File(position.file()), position.line(), position.column(), message, hint);
        errors.add(position.file() + ":" + position.line() + ":" + position.column() + " [" + code + "] " + message);
    }
}
