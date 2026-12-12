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

    /**
     * One declared quantum attribute of the call. {@code variable} holds the participant (for a collection, each member);
     * {@code ownerPath} reaches the object that owns the property ({@code receive} of {@code hold.receive.outstanding}),
     * {@code leaf} is the property on that owner.
     */
    private record Position(int argument, String variable, String property, String group, String attributeId,
                            String javaType, List<SppService.QuantumEndpointView> endpoints, String accountKey,
                            boolean member, String elementType, String ownerPath, String leaf, SppClass ownerClass) {
        String attr() { return "$qa" + argument + "_" + property; }
        String id() { return "$qi" + argument + "_" + property; }
        String held() { return "$qh" + argument + "_" + property; }
        String before() { return "$qb" + argument + "_" + property; }
        String unset() { return "$qu" + argument + "_" + property; }
        String getter() { return variable + ".get" + cap(property) + "()"; }
        String setter(String value) { return variable + ".set" + cap(property) + "(" + value + ")"; }
    }

    /**
     * {@code dynamic}: positions are known per call (members of a collection argument, aliases reached through paths,
     * rows the body creates); {@code aggregate}: the transfers use bound endpoints (paths, created rows).
     */
    private record Plan(List<Position> positions, boolean dynamic, boolean aggregate, java.util.Set<String> wholeGroups) { }

    private static Plan plan(SppService s) {
        if (System.getenv("SPP_NGR_QUANTUM") == null && System.getProperty("spp.ngr.quantum") == null) return null;
        if (!s.isDeclaredQuantumService() || s.usesQuantumParticipantGraph() || s.hasPushdownDeclaration()
                || !s.hasBusinessImplementation() || s.getDeclaredJavaStatements() == null) return null;
        boolean aggregate = s.usesBoundTransferEndpoints();
        var renderer = new com.servpp.lang.models.app.expr.NumericJavaRenderer(s);
        List<QuantumTransferStatement> transfers = new ArrayList<>();
        collectTransfers(s.getDeclaredJavaStatements(), transfers);
        if (transfers.isEmpty()) return null;
        List<String> operands = new ArrayList<>();
        for (var transfer : transfers) {
            if (!renderer.needsStoreAmount(transfer)) continue;
            var read = renderer.quantumOperands(transfer);
            if (read == null) return null;
            operands.addAll(read);
        }
        var attributes = s.getQuantumServiceAttributes();
        if (attributes.isEmpty()) return null;
        var participants = s.getServiceBody().getSppLocalVarList();
        List<Position> positions = new ArrayList<>();
        for (QuantumServiceAttribute attribute : attributes) {
            if (attribute.getArgumentIndex() < 0) {
                if (!aggregate) return null;
                continue; // a row the body creates: its position opens when the transfer reaches it
            }
            SppLocalVar participant = participants.get(attribute.getArgumentIndex());
            boolean member = participant.isParticipantCollection();
            if ((participant.getArrayDimension() != 0 && !member) || !(participant.getType() instanceof SppClass cls)) return null;
            String property = attribute.getPropertyName();
            int dot = property.lastIndexOf('.');
            if (dot >= 0 && !aggregate) return null;
            String ownerPath = dot < 0 ? null : property.substring(0, dot), leaf = property.substring(dot + 1);
            SppClass owner = ownerPath == null ? cls : classAt(cls, ownerPath);
            if (owner == null) return null;
            SppField field = owner.getField(leaf);
            if (field == null || field.getNumericAdapter() != null) return null;
            String type = decimalType(field.getJavaType());
            if (type == null) return null;
            var endpoints = dot >= 0 ? null : s.quantumEndpointViews(attribute.getAttributeId());
            if ((member || aggregate) && endpoints != null) return null;
            String account = endpoints == null && !member && dot < 0 ? s.quantumAccountKey(attribute.getAttributeId()) : null;
            String elementType = member ? cls.getPackageName() + "." + cls.getName() : null;
            var position = new Position(attribute.getArgumentIndex(), member ? "$qm" + attribute.getArgumentIndex() : participant.getName(),
                    property, attribute.getGroupId(), attribute.getAttributeId(), type, endpoints, account,
                    member, elementType, ownerPath, leaf, owner);
            for (var seen : positions)
                if (seen.argument() == position.argument() && seen.property().equals(position.property())) return null;
            positions.add(position);
        }
        boolean dynamic = aggregate || positions.stream().anyMatch(Position::member);
        if (dynamic && positions.stream().anyMatch(position -> position.endpoints() != null)) return null;
        for (String operand : operands)
            if (dynamic ? !knownLeaf(positions, operand) : endpointOf(positions, operand) == null) return null;
        for (var transfer : transfers)
            for (var endpoint : List.of(transfer.source(), transfer.destination())) {
                if (dynamic ? !knownLeaf(positions, endpoint.getValue()) && s.createdTransferLocal(endpoint) == null
                        : endpointOf(positions, endpoint.getValue()) == null) return null;
            }
        // A member conserves its group alone unless a scalar shares the group, several collection arguments share it,
        // or the group has a single attribute (many members, one netting).
        java.util.Set<String> whole = new java.util.HashSet<>();
        java.util.Map<String, java.util.Set<Integer>> arguments = new java.util.HashMap<>();
        java.util.Map<String, java.util.Set<String>> ids = new java.util.HashMap<>();
        for (var position : positions) {
            if (!position.member()) { whole.add(position.group()); continue; }
            arguments.computeIfAbsent(position.group(), k -> new java.util.HashSet<>()).add(position.argument());
            ids.computeIfAbsent(position.group(), k -> new java.util.HashSet<>()).add(position.attributeId());
        }
        arguments.forEach((group, indices) -> { if (indices.size() > 1 || ids.get(group).size() == 1) whole.add(group); });
        return new Plan(positions, dynamic, aggregate, whole);
    }

    private static SppClass classAt(SppClass cls, String path) {
        SppClass current = cls;
        for (String part : path.split("\\.")) {
            SppField field = current.getField(part);
            if (field == null || field.getArrayDimension() != 0 || !(field.getType() instanceof SppClass next)) return null;
            current = next;
        }
        return current;
    }

    private static boolean knownLeaf(List<Position> positions, String path) {
        String leaf = path.substring(path.lastIndexOf('.') + 1);
        return path.indexOf('.') > 0 && positions.stream().anyMatch(position -> position.leaf().equals(leaf));
    }

    /** Every transfer of the body, also inside rule branches and blocks. */
    private static void collectTransfers(List<? extends com.servpp.lang.models.app.expr.IJavaStatement> statements,
                                         List<QuantumTransferStatement> transfers) {
        if (statements == null) return;
        for (var statement : statements) {
            if (statement instanceof QuantumTransferStatement transfer) transfers.add(transfer);
            else if (statement instanceof com.servpp.lang.models.app.expr.CalculationRule rule) {
                collectTransfers(rule.getWhenTrue(), transfers);
                collectTransfers(rule.getWhenFalse(), transfers);
            } else if (statement instanceof com.servpp.lang.models.app.expr.CalculationControl control) {
                collectTransfers(control.init, transfers);
                collectTransfers(control.body, transfers);
                collectTransfers(control.update, transfers);
            }
        }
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

    /**
     * The Java expression of the object identity of a non-played position, derived from APP: the declared account
     * field; the storage identity of a loaded row; the APP table primary key; its index candidates in declaration
     * order; the object keys of the snapshot rules; else the global position (a table with a platform key has none).
     */
    private static String identity(SppService s, Position position) {
        String type = objectType(position.attributeId());
        SppClass cls = position.ownerClass();
        List<String> alternatives = new ArrayList<>();
        if (cls.getName().equals(type))
            alternatives.add("com.servpp.service.repository.RepositoryParticipantSnapshots.objectIdentity(" + position.variable()
                    + ", \"" + type + "\").orElse(null)");
        var domain = s.getDeclaringDomain();
        var table = domain == null ? null : domain.resolveAppTable(type);
        List<String> platform = List.of();
        String platformTable = null;
        if (table != null && table.getEntity() != null && table.getEntity().getName().equals(cls.getName())) {
            List<List<String>> candidates = new ArrayList<>();
            List<String> primary = new ArrayList<>();
            for (var key : table.getPrimaryKeys()) primary.add(key.getObjectPath());
            if (!primary.isEmpty()) candidates.add(primary);
            for (var index : table.getAppIndexes())
                if (index.getName() != null)
                    candidates.add(index.getPaths().stream().map(path -> relative(type, path)).toList());
            for (String index : table.getIndexes()) candidates.add(List.of(relative(type, index)));
            for (var candidate : candidates) {
                if (candidate.isEmpty() || !candidate.stream().allMatch(path -> hasPath(cls, path))) continue;
                alternatives.add(CALL + ".composite(" + candidate.stream().map(path -> read(position.variable(), path))
                        .collect(Collectors.joining(", ")) + ")");
            }
            platform = table.getAppColumns().stream().filter(column -> column.isPrimaryKey() && !column.isObjectBacked())
                    .map(com.servpp.lang.models.app.AppColumn::getName).filter(name -> name != null && !name.isBlank()).toList();
            platformTable = table.getName();
        }
        String fallback = platform.isEmpty() ? null : "\"Quantum object identity for " + type
                + " is incomplete: APP DDL table " + platformTable + " requires platform primary key " + platform + ", missing "
                + platform + ". Bind the Role performer identity and current Contract composition before execution.\"";
        var scope = s.getScopeItem();
        if (scope != null && position.ownerPath() == null) {
            for (var rule : scope.getObjectSnapshotRules()) {
                if (rule.source() != com.servpp.lang.models.app.ObjectSnapshotRule.Source.argument || !rule.appDdlInferred()
                        || rule.argumentIndex() != position.argument()
                        || !objectType(position.attributeId()).equals(rule.getObjectType())) continue;
                alternatives.add(CALL + ".composite(" + rule.objectIdPaths().stream()
                        .map(path -> read(position.variable(), path)).collect(Collectors.joining(", ")) + ")");
            }
        }
        if (position.accountKey() != null) alternatives.add(0, read(position.variable(), position.accountKey()));
        String identity = fallback == null ? "\"GLOBAL\"" : "null";
        for (int i = alternatives.size() - 1; i >= 0; i--)
            identity = CALL + ".keyOr(" + alternatives.get(i) + ", " + identity + ")";
        return fallback == null ? identity : CALL + ".required(" + identity + ", " + fallback + ")";
    }

    private static String relative(String type, String path) {
        return path.startsWith(type + ".") ? path.substring(type.length() + 1) : path;
    }

    private static boolean hasPath(SppClass cls, String path) {
        SppClass current = cls;
        String[] parts = path.split("\\.");
        for (int i = 0; i < parts.length; i++) {
            SppField field = current.getField(parts[i]);
            if (field == null) return false;
            if (i < parts.length - 1) {
                if (!(field.getType() instanceof SppClass nested)) return false;
                current = nested;
            }
        }
        return true;
    }

    /** A straight provider can run a test fake inside its quantum envelope (no played positions). */
    public static String envelopeInterface(SppService s) {
        var plan = plan(s);
        return plan == null || plan.positions().stream().anyMatch(p -> p.endpoints() != null) ? ""
                : ", com.servpp.service.ngr.QuantumEnvelope";
    }

    /**
     * The quantum envelope of the provider around another body (a functional-test fake of this provider): the same
     * positions, locks, bookings and conservation as the service body, over the arguments the caller projected.
     */
    private static String envelope(SppService s, Plan plan) {
        if (envelopeInterface(s).isEmpty()) return "";
        var participants = s.getServiceBody().getSppLocalVarList();
        StringBuilder java = new StringBuilder("    @Override public void $quantum(Object[] $a, Runnable $body) {\n");
        java.util.Set<Integer> declared = new java.util.TreeSet<>();
        for (var position : plan.positions()) declared.add(position.argument());
        for (int index : declared) {
            var participant = participants.get(index);
            var cls = (SppClass) participant.getType();
            if (participant.isParticipantCollection())
                java.append("        final Object ").append(participant.getName()).append(" = $a[").append(index).append("];\n");
            else {
                String type = cls.getPackageName() + "." + cls.getName();
                java.append("        final ").append(type).append(' ').append(participant.getName()).append(" = (").append(type)
                        .append(") $a[").append(index).append("];\n");
            }
        }
        java.append("        com.servpp.service.transaction.SourceTransactionBoundary.requireQuantumExecution();\n");
        java.append("        final ").append(CALL).append(" $q = ").append(CALL).append(".open();\n");
        java.append(dynamicPrologue(s, plan));
        java.append("        $q.envelope($body);\n");
        if (!plan.aggregate()) java.append("        $q.requireApplied();\n");
        java.append("        $q.bookPositions();\n        $q.conserve();\n    }\n");
        return java.toString();
    }

    /** Constants of the plan: the code tables of played endpoints. */
    public static String members(SppService s) {
        var plan = plan(s);
        if (plan == null) return "";
        StringBuilder members = new StringBuilder(envelope(s, plan));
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
        if (plan.dynamic()) return java.append(dynamicPrologue(s, plan)).toString();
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
        if (plan.dynamic()) return (plan.aggregate() ? "" : "        $q.requireApplied();\n")
                + "        $q.bookPositions();\n        $q.conserve();\n";
        java.append("        $q.requireApplied();\n");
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
        if (plan.dynamic()) {
            String position = dynamicEndpoint(path);
            return new String[]{position + ".attributeId()", position + ".objectId()"};
        }
        if (parts.length != 2) return null;
        for (var position : plan.positions())
            if (position.variable().equals(parts[0]) && position.property().equals(parts[1]))
                return new String[]{position.attr(), position.id()};
        return null;
    }

    /** The position an endpoint path selects at run time: {@code hold.receive.outstanding} is (hold.getReceive(), outstanding). */
    private static String dynamicEndpoint(String path) {
        String[] parts = path.split("\\.");
        StringBuilder owner = new StringBuilder(parts[0]);
        for (int i = 1; i < parts.length - 1; i++) owner.append(".get").append(cap(parts[i])).append("()");
        return "$q.position(" + owner + ", \"" + parts[parts.length - 1] + "\")";
    }

    /** Whether transfers of this service move nothing when the amount is zero or both endpoints are one position. */
    public static boolean aggregates(SppService s) {
        var plan = plan(s);
        return plan != null && plan.aggregate();
    }

    /** Opens the position of a row the body creates, before a transfer reaches it; empty for any other endpoint. */
    public static String openCreated(SppService s, com.servpp.lang.models.app.expr.Reference endpoint, String rendered) {
        var local = s.createdTransferLocal(endpoint);
        if (local == null || !(local.getType() instanceof SppClass cls)) return "";
        String[] parts = rendered.split("\\.");
        if (parts.length != 2) throw new IllegalStateException("QUANTUM_CREATED_ENDPOINT_PATH: " + endpoint.getValue());
        SppField field = cls.getField(parts[1]);
        String type = decimalType(field.getJavaType());
        return "$q.openCreated(" + parts[0] + ", \"" + parts[1] + "\", \"" + cls.getName() + "." + parts[1] + "\", \""
                + s.transferGroupId() + "\", () -> " + parts[0] + ".get" + cap(parts[1]) + "(), $v -> " + parts[0] + ".set"
                + cap(parts[1]) + "(" + fromDecimal(type, "$v") + "));\n";
    }

    /** The balance a position held at lock time, before any transfer of the body (amounts that read balances). */
    public static String startValue(SppService s, String path) {
        var plan = plan(s);
        String[] parts = path.split("\\.");
        if (plan.dynamic()) return dynamicEndpoint(path) + ".before()";
        return endpointOf(plan.positions(), path).before();
    }

    /** Positions known per call: every scalar, and every member of a collection argument, added with its constants. */
    private static String dynamicPrologue(SppService s, Plan plan) {
        StringBuilder java = new StringBuilder();
        var participants = s.getServiceBody().getSppLocalVarList();
        if (plan.aggregate()) java.append("        $q.aggregate();\n");
        java.util.Map<Integer, List<Position>> byArgument = new java.util.LinkedHashMap<>();
        for (var position : plan.positions()) byArgument.computeIfAbsent(position.argument(), k -> new ArrayList<>()).add(position);
        for (var entry : byArgument.entrySet()) {
            var first = entry.getValue().get(0);
            String indent = "        ";
            if (first.member()) {
                java.append("        for (Object $o").append(entry.getKey()).append(" : ").append(CALL).append(".members(")
                        .append(participants.get(entry.getKey()).getName()).append(")) {\n");
                java.append("            final ").append(first.elementType()).append(' ').append(first.variable()).append(" = (")
                        .append(first.elementType()).append(") $o").append(entry.getKey()).append(";\n");
                indent = "            ";
            }
            int owners = 0;
            for (var position : entry.getValue()) {
                boolean alone = position.member() && !plan.wholeGroups().contains(position.group());
                var owned = position;
                String close = "";
                if (position.ownerPath() != null) {
                    String owner = "$qo" + entry.getKey() + "_" + owners++;
                    java.append(indent).append("{ final ").append(position.ownerClass().getPackageName()).append('.')
                            .append(position.ownerClass().getName()).append(' ').append(owner).append(" = ")
                            .append(read(position.variable(), position.ownerPath())).append(";\n");
                    java.append(indent).append("  if (").append(owner).append(" != null) ");
                    owned = new Position(position.argument(), owner, position.leaf(), position.group(), position.attributeId(),
                            position.javaType(), null, null, position.member(), position.elementType(), null, position.leaf(),
                            position.ownerClass());
                    close = " }";
                } else java.append(indent);
                java.append("$q.add(\"").append(owned.group()).append("\", \"").append(owned.attributeId())
                        .append("\", ").append(identity(s, owned)).append(", ").append(owned.variable()).append(", \"")
                        .append(owned.property()).append("\", () -> ").append(owned.getter()).append(", $v -> ")
                        .append(owned.setter(fromDecimal(owned.javaType(), "$v"))).append(", false, ").append(alone)
                        .append(", ").append(owned.member()).append(");").append(close).append("\n");
            }
            if (first.member()) java.append("        }\n");
        }
        java.append("        $q.lockPositions();\n");
        return java.toString();
    }
}
