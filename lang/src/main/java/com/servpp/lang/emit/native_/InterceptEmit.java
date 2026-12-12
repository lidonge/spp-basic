package com.servpp.lang.emit.native_;

import com.servpp.lang.models.SppService;
import com.servpp.lang.models.app.TechnicalServices;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * NGR seam (docs/ngr/extension-points.md). S5: b*p interception (bound technical services), trace, idempotency, scope metadata, response headers.
 * Interception is generated, not assembled: each APP-bound technical service is constructed directly in the service
 * class, the three hook lists are constants, and a service without a binding gets none of this code.
 */
public final class InterceptEmit {
    private InterceptEmit() { }

    public static String frameMembers(SppService service) {
        var bindings = service.getTechnicalBindings();
        if (bindings.isEmpty()) return "";
        var names = new ArrayList<String>();
        var fields = new StringBuilder();
        for (var binding : bindings) {
            if (names.contains(binding.name())) continue;
            names.add(binding.name());
            String config = binding.implementation().configuration().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey())
                    .map(entry -> "java.util.Map.entry(" + TechnicalServices.quote(entry.getKey()) + ", " + TechnicalServices.quote(entry.getValue()) + ")")
                    .collect(Collectors.joining(", "));
            fields.append("    private static final com.servpp.service.technical.TechnicalService $sppTechnical_").append(names.size() - 1)
                    .append(" = com.servpp.service.technical.TechnicalFrame.configured(new ")
                    .append(binding.implementation().className()).append("(), java.util.Map.ofEntries(").append(config).append("));\n");
        }
        fields.append("    private static final com.servpp.service.technical.TechnicalFrame $sppTechnical = new com.servpp.service.technical.TechnicalFrame(")
                .append(phase(bindings, names, "before")).append(", ").append(phase(bindings, names, "after")).append(", ")
                .append(phase(bindings, names, "failure")).append(");\n");
        return fields.toString();
    }

    private static String phase(List<TechnicalServices.Binding> bindings, List<String> names, String phase) {
        return "new com.servpp.service.technical.TechnicalService[]{" + bindings.stream()
                .filter(binding -> binding.phase().equalsIgnoreCase(phase)).map(binding -> "$sppTechnical_" + names.indexOf(binding.name()))
                .collect(Collectors.joining(", ")) + "}";
    }

    public static String scenarioOpen(SppService service) {
        return service.getTechnicalBindings().isEmpty() ? "{" : "$sppTechnical.invoke(getName(), GeneratedServiceKind.SCENARIO, params, () -> {";
    }
    public static String scenarioClose(SppService service) { return service.getTechnicalBindings().isEmpty() ? "" : ")"; }

    /** Atomic entry: closes a generated wrapper that runs the frame and opens the private method holding the body. */
    public static String atomicBodyEntry(SppService service) {
        String names = service.getParameterNamesJava(), func = service.getFuncName();
        String signature = service.getParameterSignatureJava();
        if (service.getTechnicalBindings().isEmpty()) {
            if (!service.isUpdateFieldFence() || !"ATOMIC_UPDATE".equals(service.getGeneratedServiceKindLiteral())) return "";
            return "        com.servpp.service.technical.UpdateFieldPlans.invoke(() -> { $sppBody_" + func + "(" + names
                    + "); return null; });\n    }\n\n    private void $sppBody_" + func + "(" + signature + ") {\n";
        }
        return "        $sppTechnical.invoke(getName(), GeneratedServiceKind." + service.getGeneratedServiceKindLiteral() + ", new Object[]{" + names
                + "}, () -> { $sppBody_" + func + "(" + names + "); return null; });\n    }\n\n"
                + "    private void $sppBody_" + func + "(" + signature + ") {\n";
    }
    public static String atomicExecuteEntry(SppService service) {
        if (service.getTechnicalBindings().isEmpty()) return "";
        return "        return $sppTechnical.invoke(getName(), GeneratedServiceKind." + service.getGeneratedServiceKindLiteral()
                + ", params, () -> $sppExecute(params));\n    }\n\n    private Object $sppExecute(Object... params) {\n";
    }
}
