package com.servpp.lang.models.app;

import com.servpp.lang.models.*;
import java.util.*;
import java.util.stream.Collectors;

/** APP matching and PHY implementations, kept out of the business service graph. */
public final class TechnicalServices {
    public record Implementation(String className, Map<String, String> configuration) { }
    public record Hook(List<String> targets, String phase, List<String> services, String field) { }
    public record Binding(String phase, String name, Implementation implementation) { }
    private final Set<String> names = new LinkedHashSet<>();
    private final Map<String, Implementation> implementations = new LinkedHashMap<>();
    private final List<Hook> hooks = new ArrayList<>();
    public Set<String> names() { return names; }
    public Map<String, Implementation> implementations() { return implementations; }
    public List<Hook> hooks() { return hooks; }

    /** Maven can opt in for one compilation without changing a parallel project's defaults. */
    public static final ScopedValue<Boolean> ALLOW_QUANTUM_INTERCEPT = ScopedValue.newInstance();

    public static boolean quantumBoundary(SppService service) {
        if (service.getServiceType() != com.servpp.lang.general.IConstance.ServiceType.update) return false;
        var seen = new HashSet<SppService>();
        for (var target = service; target != null && seen.add(target); target = target.getLocalServiceProvider())
            if (target.isDeclaredQuantumService() || target.isQuantumService()) return true;
        return false;
    }

    public List<String> validate(SppDomain domain) {
        var errors = new ArrayList<String>();
        for (String name : names) {
            if (!implementations.containsKey(name)) errors.add("Technical service " + name + " requires a PHY implementation.");
        }
        for (var item : implementations.entrySet()) {
            if (!names.contains(item.getKey())) errors.add("Undeclared technical service " + item.getKey());
            if (!item.getValue().className().matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+"))
                errors.add("Invalid technical implementation class " + item.getValue().className());
        }
        var services = domain.getMapsOfClass().values().stream().filter(unit -> unit instanceof SppService service && service.getFuncName() != null)
                .map(unit -> (SppService)unit).toList();
        for (var hook : hooks) {
            if (RecordInterceptions.isRecordPhase(hook.phase())) continue; // validated with the entity declarations
            if (!Set.of("before", "after", "failure").contains(hook.phase())) errors.add("Unknown interception phase " + hook.phase());
            for (String name : hook.services()) if (!names.contains(name)) errors.add("Undeclared technical service " + name);
            for (String target : hook.targets()) {
                if (target.equals("services") || target.equals("scenarios")) {
                    if (hook.targets().size() != 1) errors.add("Global interception target must appear alone.");
                } else if (services.stream().noneMatch(service -> target.equals(service.getFuncName())))
                    errors.add("Unknown interception service " + target);
            }
        }
        for (var service : services) {
            var bindings = new ArrayList<Binding>();
            var seen = new HashSet<String>();
            for (var hook : hooks) if (!RecordInterceptions.isRecordPhase(hook.phase()) && matches(hook, service)) for (String name : hook.services()) {
                if (!seen.add(hook.phase() + ":" + name)) errors.add("Duplicate interception " + service.getFuncName() + " " + hook.phase() + " " + name);
                var implementation = implementations.get(name);
                if (implementation != null) bindings.add(new Binding(hook.phase(), name, implementation));
            }
            if (!bindings.isEmpty() && quantumBoundary(service)
                    && !ALLOW_QUANTUM_INTERCEPT.orElse(Boolean.getBoolean("spp.allowQuantumIntercept"))) {
                for (var hook : hooks) {
                    if (RecordInterceptions.isRecordPhase(hook.phase()) || !matches(hook, service)) continue;
                    errors.add("[SPP_QUANTUM_INTERCEPT] " + domain.getName() + "." + service.getFuncName()
                            + " matched intercept " + String.join(", ", hook.targets()) + " " + hook.phase()
                            + " " + hook.services() + ". Observation requires --allow-quantum-intercept"
                            + " or -Dspp.allowQuantumIntercept=true.");
                    break;
                }
            }
            service.setTechnicalBindings(List.copyOf(bindings));
        }
        return errors;
    }
    private boolean matches(Hook hook, SppService service) {
        return hook.targets().contains("services") || hook.targets().contains(service.getFuncName())
                || hook.targets().contains("scenarios") && service instanceof SppScenario;
    }
    /** A detached insert has one independently serializable argument and one idempotency key.
     * The implementation chooses whether to take ownership in before. */
    public static boolean canProceed(SppService service) {
        if (service instanceof SppScenario) return false;
        var hooks = service.getTechnicalBindings();
        if (hooks.size() != 1 || !"before".equals(hooks.getFirst().phase())
                || !service.hasPersistenceRules() || quantumBoundary(service)
                || service.hasLocalServiceBinding() || service.hasObjectSnapshotRules()) return false;
        var rules = service.getScopeItem().getPersistenceRules();
        var args = service.getServiceBody().getSppLocalVarList();
        return rules.size() == 1 && "insert".equals(rules.getFirst().operation())
                && args.size() == 1 && args.getFirst().getArrayDimension() == 0
                && args.getFirst().getType().getName().equals(rules.getFirst().objectType())
                && service.getScopeItem().getRecordValues().isEmpty();
    }

    public static String quote(String value) {
        var out = new StringBuilder("\"");
        for (char ch : value.toCharArray()) {
            switch (ch) {
                case '\\' -> out.append("\\\\"); case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n"); case '\r' -> out.append("\\r"); case '\t' -> out.append("\\t");
                default -> out.append(ch);
            }
        }
        return out.append('"').toString();
    }
    public static String javaRecordInsert(String argument, ScopeItem.RecordValue value) {
        String config = value.configuration().entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(entry -> "java.util.Map.entry(" + quote(entry.getKey()) + ", " + com.servpp.lang.emit.native_.AppWiringEmit.physicalValue(entry.getValue()) + ")")
                .collect(Collectors.joining(", "));
        return "com.servpp.service.technical.RecordInterceptors.insert(" + argument + ", " + quote(value.entity()) + ", "
                + quote(value.field()) + ", new com.servpp.service.technical.RecordInterceptors.Binding("
                + quote(value.service()) + ", " + quote(value.implementation()) + ", java.util.Map.ofEntries(" + config + ")), "
                + value.implementation().replace('$', '.') + "::new, this.$sppRepositorySupplier);";
    }
}
