package com.servpp.generator.deploy;

import com.servpp.service.runtime.AppDdlCatalog;
import com.servpp.service.runtime.RoleParticipantPlan;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Collectors;
import static com.servpp.generator.deploy.JavaConstant.emit;

/** Writes one extractor per role or stored type. Only argument values and the actual take variant vary per call. */
final class IdentityEmitter {
    private static final String VALUES = "com.servpp.service.runtime.IdentityValues.";
    private static final String KEY = "com.servpp.service.repository.RepositoryHydratingServiceProxy.RoleIdentity";
    private final RoleKeys keys = new RoleKeys();
    private final Map<String, List<RoleParticipantPlan>> roles = new LinkedHashMap<>();
    private final Map<String, AppDdlCatalog.Table> tables = new LinkedHashMap<>();

    IdentityEmitter(AppDdlCatalog ddl, Properties declarations) {
        for (var role : keys.parse(declarations))
            roles.computeIfAbsent(role.roleType(), ignored -> new ArrayList<>()).add(role);
        for (var table : ddl.tables()) {
            tables.putIfAbsent(table.businessType(), table);
            roles.computeIfAbsent(table.businessType(), ignored -> new ArrayList<>());
        }
    }

    String methods() {
        var out = new StringBuilder("    private static java.util.Optional<" + KEY + "> identity(String type, Object[] args) {\n"
                + "        if (type == null || args == null || args.length == 0) return java.util.Optional.empty();\n"
                + "        switch (type) {\n");
        int index = 0;
        for (String type : roles.keySet())
            out.append("            case ").append(emit(type)).append(": return java.util.Optional.ofNullable(key")
                    .append(index++).append("(args));\n");
        out.append("            default: return java.util.Optional.empty();\n        }\n    }\n");
        index = 0;
        for (var entry : roles.entrySet()) {
            String type = entry.getKey();
            out.append("    private static ").append(KEY).append(" key").append(index++).append("(Object[] args) {\n")
                    .append("        ").append(KEY).append(" key;\n");
            var plans = entry.getValue();
            if (!plans.isEmpty()) {
                out.append("        Object value = ").append(VALUES).append("argument(args, ").append(emit(type)).append(");\n")
                        .append("        Object[] p = ").append(VALUES).append("performers(value, ").append(emit(type)).append(", args);\n");
                for (var plan : plans) {
                    if (!plan.complete() || !plan.performerKeyComplete() || plan.performerKeyPaths().isEmpty()) continue;
                    out.append("        if (p != null && p.length == ").append(plan.performerCount());
                    for (int i = 0; i < plan.performerCount(); i++)
                        out.append(" && p[").append(i).append("] != null && ").append(emit(plan.performerTypes().get(i)))
                                .append(".equals(p[").append(i).append("].getClass().getSimpleName())");
                    out.append(") {\n");
                    appendKey(out, type, "value == null ? \"PERFORMER\" : \"ROLE_CONTEXT\"", plan.performerKeyPaths(),
                            plan.platformColumns(), plan.performerKeyPaths().stream().map(path -> performer(plan, path)).toList());
                    out.append("        }\n");
                }
                var first = plans.getFirst();
                if (first.complete() && !first.roleSourceKeyPaths().isEmpty()) {
                    out.append("        if (value != null && p == null) {\n");
                    appendKey(out, type, "\"ROLE\"", first.roleSourceKeyPaths(), first.platformColumns(),
                            first.roleSourceKeyPaths().stream().map(path -> read("value", path)).toList());
                    out.append("        }\n");
                }
            }
            var table = tables.get(type);
            if (table != null) {
                out.append("        for (Object candidate : args) {\n")
                        .append("            if (candidate == null || !").append(emit(type))
                        .append(".equals(candidate.getClass().getSimpleName())) continue;\n");
                var candidates = new ArrayList<List<String>>();
                if (!table.primaryKeys().isEmpty()) {
                    var take = plans.stream().filter(RoleParticipantPlan::complete)
                            .filter(plan -> keys.samePaths(plan.platformColumns(), table.primaryKeys())).findFirst();
                    if (take.isPresent() && !take.get().roleSourceKeyPaths().isEmpty())
                        candidates.add(take.get().roleSourceKeyPaths());
                    candidates.add(table.primaryKeys());
                }
                // The first complete key wins. Map.copyOf does not retain the APP declaration order.
                for (String name : table.indexNames()) candidates.add(table.indexPathsByName().get(name));
                table.indexes().forEach(path -> candidates.add(List.of(path)));
                for (var candidate : candidates.stream().distinct().toList()) {
                    var paths = keys.normalizeRepositoryPaths(candidate, type);
                    if (!paths.isEmpty()) appendKey(out, type, "\"APP_DDL_OBJECT_KEY\"", paths,
                            keys.repositoryColumns(table, paths), paths.stream().map(path -> read("candidate", path)).toList());
                }
                out.append("        }\n");
            }
            out.append("        return null;\n    }\n");
        }
        return out.toString();
    }

    private static String performer(RoleParticipantPlan plan, String path) {
        String[] parts = path.split("\\.", 2);
        int i = plan.performerTypes().indexOf(parts[0]);
        if (i < 0) return "(Object) null";
        return read("p[" + i + "]", parts.length == 1 ? "" : parts[1]);
    }

    private static String read(String value, String path) {
        if (!path.isEmpty()) for (String segment : path.split("\\."))
            value = VALUES + "field(" + value + ", " + emit(segment) + ")";
        return value;
    }

    private static void appendKey(StringBuilder out, String type, String source, List<String> paths, List<String> columns,
                                  List<String> values) {
        out.append("            key = ").append(VALUES).append("key(").append(emit(type)).append(", ").append(source)
                .append(", ").append(emit(paths)).append(", ").append(emit(columns)).append(", ")
                .append(String.join(", ", values)).append(");\n            if (key != null) return key;\n");
    }
}
