package com.servpp.lang.emit.native_;

import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppField;
import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.QuantumServiceAttribute;
import com.servpp.lang.models.app.expr.QuantumTransferStatement;
import com.servpp.lang.models.app.expr.RequireStatement;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * NGR seam (docs/ngr/extension-points.md). S1: quantum update emission. For every quantum update the generator knows the
 * attributes, groups, endpoints, lock order and key paths from S++/APP; they become constants and straight-line code in
 * the service body: identity of each position, the existence test of a played performer, the value lock, the
 * before-values, the booking of each position with the bounds of the call site, and the conservation check.
 * Per-call state is the {@code QuantumCall} ledger only.
 */
public final class QuantumEmit {
    private QuantumEmit() { }

    private static final String CALL = "com.servpp.service.ngr.QuantumCall";

    /** The straight emission is used for this service (every quantum shape it has is covered). */
    public static boolean straight(SppService s) {
        return plan(s) != null;
    }

    private record Position(int argument, String variable, String property, String group, String attributeId,
                            String javaType, List<SppService.QuantumEndpointView> endpoints, String accountKey) {
        String attr() { return "$qa" + argument + "_" + property; }
        String id() { return "$qi" + argument + "_" + property; }
        String held() { return "$qh" + argument + "_" + property; }
        String before() { return "$qb" + argument + "_" + property; }
        String unset() { return "$qu" + argument + "_" + property; }
        String getter() { return variable + ".get" + cap(property) + "()"; }
        String setter(String value) { return variable + ".set" + cap(property) + "(" + value + ")"; }
    }

    private record Plan(List<Position> positions) { }

    private static Plan plan(SppService s) {
        if (System.getenv("SPP_NGR_QUANTUM") == null && System.getProperty("spp.ngr.quantum") == null) return null;
        if (!s.isDeclaredQuantumService() || s.usesQuantumParticipantGraph() || s.usesBoundTransferEndpoints()
                || !s.hasBusinessImplementation() || s.getDeclaredJavaStatements() == null) return null;
        var renderer = new com.servpp.lang.models.app.expr.NumericJavaRenderer(s);
        for (var statement : s.getDeclaredJavaStatements()) {
            if (statement instanceof RequireStatement) continue;
            if (!(statement instanceof QuantumTransferStatement transfer) || renderer.needsStoreAmount(transfer)) return null;
        }
        var attributes = s.getQuantumServiceAttributes();
        if (attributes.isEmpty()) return null;
        var participants = s.getServiceBody().getSppLocalVarList();
        List<Position> positions = new ArrayList<>();
        for (QuantumServiceAttribute attribute : attributes) {
            if (attribute.getArgumentIndex() < 0 || attribute.getPropertyName().contains(".")) return null;
            SppLocalVar participant = participants.get(attribute.getArgumentIndex());
            if (participant.getArrayDimension() != 0 || participant.isParticipantCollection()
                    || !(participant.getType() instanceof SppClass cls)) return null;
            SppField field = cls.getField(attribute.getPropertyName());
            if (field == null || field.getNumericAdapter() != null) return null;
            String type = decimalType(field.getJavaType());
            if (type == null) return null;
            var endpoints = s.quantumEndpointViews(attribute.getAttributeId());
            String account = endpoints == null ? s.quantumAccountKey(attribute.getAttributeId()) : null;
            var position = new Position(attribute.getArgumentIndex(), participant.getName(), attribute.getPropertyName(),
                    attribute.getGroupId(), attribute.getAttributeId(), type, endpoints, account);
            if (endpoints == null && identity(s, position) == null) return null;
            for (var seen : positions)
                if (seen.argument() == position.argument() && seen.property().equals(position.property())) return null;
            positions.add(position);
        }
        for (var statement : s.getDeclaredJavaStatements())
            if (statement instanceof QuantumTransferStatement transfer
                    && (endpointOf(positions, transfer.source().getValue()) == null
                        || endpointOf(positions, transfer.destination().getValue()) == null)) return null;
        return new Plan(positions);
    }

    private static Position endpointOf(List<Position> positions, String path) {
        String[] parts = path.split("\\.");
        if (parts.length != 2) return null;
        for (var position : positions)
            if (position.variable().equals(parts[0]) && position.property().equals(parts[1])) return position;
        return null;
    }

    private static String decimalType(String javaType) {
        return switch (javaType) {
            case "java.math.BigDecimal", "BigDecimal" -> "BigDecimal";
            case "long", "Long", "java.lang.Long" -> "Long";
            case "int", "Integer", "java.lang.Integer" -> "Integer";
            default -> null;
        };
    }

    private static String fromDecimal(String type, String value) {
        return switch (type) {
            case "Long" -> value + ".longValueExact()";
            case "Integer" -> value + ".intValueExact()";
            default -> value;
        };
    }

    private static String cap(String name) { return Character.toUpperCase(name.charAt(0)) + name.substring(1); }

    private static String objectType(String attributeId) {
        int index = attributeId.indexOf('.');
        return index < 0 ? attributeId : attributeId.substring(0, index);
    }

    /** The null-safe read of a dotted key path from a participant variable. */
    private static String read(String variable, String path) {
        String[] parts = path.split("\\.");
        StringBuilder expression = new StringBuilder();
        StringBuilder chain = new StringBuilder(variable);
        for (int i = 0; i < parts.length; i++) {
            if (i < parts.length - 1) expression.append(chain).append(" == null ? null : ");
            chain.append(".get").append(cap(parts[i])).append("()");
        }
        return parts.length == 1 ? "(" + variable + " == null ? null : " + chain + ")"
                : "(" + expression + chain + ")";
    }

    /** The Java expression of the object identity of a non-played position, or null when it cannot be derived statically. */
    private static String identity(SppService s, Position position) {
        String fallback = null;
        var scope = s.getScopeItem();
        if (scope != null) {
            List<String> alternatives = new ArrayList<>();
            for (var rule : scope.getObjectSnapshotRules()) {
                if (rule.source() != com.servpp.lang.models.app.ObjectSnapshotRule.Source.argument || !rule.appDdlInferred()
                        || rule.argumentIndex() != position.argument()
                        || !objectType(position.attributeId()).equals(rule.getObjectType())) continue;
                alternatives.add(CALL + ".composite(" + rule.objectIdPaths().stream()
                        .map(path -> read(position.variable(), path)).collect(Collectors.joining(", ")) + ")");
            }
            if (!alternatives.isEmpty()) {
                fallback = "\"GLOBAL\"";
                for (int i = alternatives.size() - 1; i >= 0; i--)
                    fallback = CALL + ".keyOr(" + alternatives.get(i) + ", " + fallback + ")";
            }
        }
        if (position.accountKey() != null)
            return CALL + ".keyOr(" + read(position.variable(), position.accountKey()) + ", " + (fallback == null ? "null" : fallback) + ")";
        return fallback;
    }

    /** Constants of the plan: the code tables of played endpoints. */
    public static String members(SppService s) {
        var plan = plan(s);
        if (plan == null) return "";
        StringBuilder members = new StringBuilder();
        for (var position : plan.positions()) {
            if (position.endpoints() == null) continue;
            for (int e = 0; e < position.endpoints().size(); e++)
                members.append("    private static final java.util.Map<String, com.servpp.service.runtime.PlayCodeTable<?>> $QT")
                        .append(position.argument()).append('_').append(position.property()).append('_').append(e)
                        .append(" = java.util.Map.ofEntries(")
                        .append(position.endpoints().get(e).codeTableExpressions().entrySet().stream()
                                .map(entry -> "java.util.Map.entry(\"" + entry.getKey() + "\", " + entry.getValue() + ")")
                                .collect(Collectors.joining(", ")))
                        .append(");\n");
        }
        return members.toString();
    }

    /** Before the body: identities, existence tests of played performers, value locks, before-values. */
    public static String prologue(SppService s) {
        var plan = plan(s);
        if (plan == null) return "";
        StringBuilder java = new StringBuilder();
        java.append("        final ").append(CALL).append(" $q = ").append(CALL).append(".open();\n");
        for (var position : plan.positions()) {
            if (position.endpoints() == null) {
                java.append("        final String ").append(position.attr()).append(" = \"").append(position.attributeId()).append("\";\n");
                java.append("        final String ").append(position.id()).append(" = ").append(identity(s, position)).append(";\n");
                continue;
            }
            java.append("        String ").append(position.attr()).append(" = null, ").append(position.id()).append(" = null;\n");
            java.append("        {\n");
            for (int e = 0; e < position.endpoints().size(); e++) {
                var endpoint = position.endpoints().get(e);
                String table = "$QT" + position.argument() + "_" + position.property() + "_" + e;
                String keys = endpoint.keyPaths().stream().map(path -> "com.servpp.service.runtime.PlayCodeTable.encodeField("
                        + table + ", \"" + path + "\", " + read(position.variable(), path) + ")").collect(Collectors.joining(", "));
                java.append("            String $key").append(e).append(" = ").append(CALL).append(".composite(").append(keys).append(");\n");
                java.append("            if ($key").append(e).append(" != null && $q.exists(\"").append(objectType(endpoint.attributeId()))
                        .append("\", $key").append(e).append(")) {\n");
                java.append("                if (").append(position.attr()).append(" != null) throw new IllegalStateException(\"QUANTUM_PLAY_AMBIGUOUS: ")
                        .append(position.attributeId()).append("\");\n");
                java.append("                ").append(position.attr()).append(" = \"").append(endpoint.attributeId()).append("\"; ")
                        .append(position.id()).append(" = $key").append(e).append(";\n            }\n");
            }
            java.append("        }\n");
            java.append("        if (").append(position.attr()).append(" == null) throw new IllegalStateException(\"QUANTUM_PLAY_POSITION_NOT_FOUND: ")
                    .append(position.attributeId()).append("\");\n");
        }
        java.append("        if ($q.syncs()) {\n");
        for (var position : plan.positions()) {
            boolean booked = position.endpoints() != null;
            java.append("            { java.math.BigDecimal $v = $q.current(").append(position.attr()).append(", ").append(position.id())
                    .append(", ").append(CALL).append(".decimal(").append(position.getter()).append("));\n");
            java.append("              if ($v != null").append(booked ? " || true" : "").append(") ")
                    .append(position.setter(fromDecimal(position.javaType(), "($v == null ? java.math.BigDecimal.ZERO : $v)"))).append("; }\n");
        }
        java.append("        }\n");
        for (var position : plan.positions()) {
            java.append("        final boolean ").append(position.unset()).append(" = ").append(position.getter()).append(" == null;\n");
            java.append("        if (").append(position.unset()).append(") ").append(position.setter(fromDecimal(position.javaType(), "java.math.BigDecimal.ZERO"))).append(";\n");
            java.append("        final java.math.BigDecimal ").append(position.before()).append(" = ").append(CALL).append(".decimal(")
                    .append(position.getter()).append(");\n");
        }
        java.append("        $q.restoreOnRollback(() -> {\n");
        for (var position : plan.positions())
            java.append("            ").append(position.setter(fromDecimal(position.javaType(), position.before()))).append(";\n");
        java.append("        });\n");
        return java.toString();
    }

    /** After the body: book every position with the bounds of the call site, then the conservation check. */
    public static String epilogue(SppService s) {
        var plan = plan(s);
        if (plan == null) return "";
        StringBuilder java = new StringBuilder();
        for (var position : plan.positions())
            java.append("        $q.book(\"").append(position.group()).append("\", ").append(position.attr()).append(", ").append(position.id())
                    .append(", ").append(position.variable()).append(", \"").append(position.property()).append("\", ").append(position.before())
                    .append(", ").append(CALL).append(".decimal(").append(position.getter()).append("), ").append(position.unset())
                    .append(", $v -> ").append(position.setter(fromDecimal(position.javaType(), "$v"))).append(");\n");
        java.append("        $q.conserve();\n");
        return java.toString();
    }

    /** The variables holding the attribute and identity of a transfer endpoint {@code parameter.property}, or null. */
    public static String[] endpoint(SppService s, String path) {
        var plan = plan(s);
        if (plan == null) return null;
        String[] parts = path.split("\\.");
        if (parts.length != 2) return null;
        for (var position : plan.positions())
            if (position.variable().equals(parts[0]) && position.property().equals(parts[1]))
                return new String[]{position.attr(), position.id()};
        return null;
    }
}
