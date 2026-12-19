package com.servpp.lang.models.app;

import com.servpp.lang.models.SppService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** The existing idempotency key modifier guards a scenario even without HTTP headers.
 * The duplicate key modifier continues to select UI submission protection. */
public record OrderKeyPolicy(String group, String action, String window, String duplicate,
                             List<String> keys, String previous, String applied) {
    public static OrderKeyPolicy of(SppService service) {
        var scope = service.getScopeItem();
        Map<String, String> options = Map.of();
        if (service.getAnnotations() != null) for (var annotation : service.getAnnotations()) {
            if (!annotation.getName().equals("idempotencyResult")) continue;
            if (!options.isEmpty()) throw new IllegalArgumentException("Duplicate @idempotencyResult");
            options = annotation.getParameters();
        }
        if (scope == null || !scope.isOrderKey()) {
            if (!options.isEmpty()) throw new IllegalArgumentException("@idempotencyResult requires idempotency key");
            return null;
        }
        for (var option : options.entrySet()) {
            String name = option.getKey(), value = option.getValue();
            if (Set.of("group", "action", "onDuplicate").contains(name)) {
                if (!value.matches("[A-Za-z_][A-Za-z_0-9]{0,127}"))
                    throw new IllegalArgumentException("Invalid order result identifier: " + value);
            } else if (!Set.of("partition", "previous", "applied").contains(name)
                    || !value.matches("[A-Za-z_]\\w*\\.[A-Za-z_]\\w*")
                    || service.getServiceBody().getQualifieField(value) == null)
                throw new IllegalArgumentException("Invalid @idempotencyResult option: " + name + "=" + value);
        }
        var paths = new ArrayList<String>();
        if (options.containsKey("partition")) paths.add(options.get("partition"));
        paths.addAll(scope.getIdempotencyKeyPaths());
        var keys = new ArrayList<String>();
        for (String path : paths) {
            String root = path.split("\\.")[0];
            var vars = service.getServiceBody().getSppLocalVarList();
            var match = vars.stream().filter(v -> v.getName().equals(root)).toList();
            if (match.isEmpty()) match = vars.stream().filter(v -> v.getType().getName().equals(root)).toList();
            if (match.size() != 1 || !path.contains("."))
                throw new IllegalArgumentException("Expected an unambiguous order key field: " + path);
            String participant = match.getFirst().getName();
            keys.add(participant + path.substring(root.length()));
        }
        String window = scope.getDuplicateWindow();
        if (window == null) window = service.getDeclaringDomain().getRuleBlock().getRequestPolicies()
                .getOrDefault("requestIdempotencyRetention", "P3D");
        return new OrderKeyPolicy(service.getDeclaringDomain().getName() + "." + options.getOrDefault("group", service.getFuncName()),
                options.getOrDefault("action", service.getFuncName()), window,
                options.getOrDefault("onDuplicate", "REQUEST_DUPLICATE"), keys,
                options.get("previous"), options.get("applied"));
    }

    private static String upper(String name) { return Character.toUpperCase(name.charAt(0)) + name.substring(1); }
    private static String root(String name, boolean nativeTarget) {
        return nativeTarget ? "arg.get" + upper(name) + "()" : name;
    }
    private static String read(String path, boolean nativeTarget) {
        var parts = path.split("\\.");
        String expr = root(parts[0], nativeTarget);
        StringBuilder guards = new StringBuilder();
        for (int i = 1; i < parts.length; ++i) {
            guards.append(expr).append(" == null ? null : ");
            expr += ".get" + upper(parts[i]) + "()";
        }
        return guards + expr;
    }
    public String begin(String source, boolean nativeTarget) {
        return "com.servpp.service.idempotency.LocalOrderKeys.begin(" + source + ", \"" + group
                + "\", \"" + action + "\", \"" + window + "\", \"" + duplicate + "\", "
                + keys.stream().map(p -> read(p, nativeTarget)).collect(Collectors.joining(", ")) + ")";
    }
    public String assignPrevious(boolean nativeTarget) {
        var parts = previous.split("\\.");
        return root(parts[0], nativeTarget) + ".set" + upper(parts[1]) + "($claim.previous());";
    }
    public String appliedTest(boolean nativeTarget) {
        return applied == null ? "true" : "Boolean.TRUE.equals(" + read(applied, nativeTarget) + ")";
    }
    public String nativeDispatch() {
        String success = "com.servpp.service.runtime.BusinessChecks.scenarioResult().passed()";
        if (applied != null) success += " && " + appliedTest(true);
        return "Object $result = com.servpp.service.runtime.ServiceInvocationScope.execute(arg, action);\n"
                + "$claim.finish(" + success + ");\nreturn $result;";
    }

    public String nativeEntry(SppService service) {
        return """
                var $claim = %s;
                if ($claim.result() != null) {
                    if (!$claim.result().equals("success")) com.servpp.service.runtime.BusinessChecks.recordRejection($claim.result());
                    return new %s();
                }
                %s
                """.formatted(begin("com.servpp.service.idempotency.BusinessIdempotencyManager.localOrderSource()", true),
                        service.getName() + service.getResponseSuffix(), previous == null ? "" : assignPrevious(true));
    }
}
