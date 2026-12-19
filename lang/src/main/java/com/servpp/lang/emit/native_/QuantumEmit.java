package com.servpp.lang.emit.native_;

import com.servpp.lang.general.IConstance;
import com.servpp.lang.general.NameUtil;
import com.servpp.lang.models.app.AppHeader;
import com.servpp.lang.models.app.ScopeItem;
import com.servpp.lang.models.app.SppExtendField;
import com.servpp.lang.models.app.StringCollation;
import com.servpp.lang.models.app.expr.ArrayExpression;
import com.servpp.lang.models.app.expr.CalculationControl;
import com.servpp.lang.models.app.expr.CalculationReference;
import com.servpp.lang.models.app.expr.CollectionChain;
import com.servpp.lang.models.app.expr.NumericJavaRenderer;
import com.servpp.lang.models.app.expr.IAssignOperation;
import com.servpp.lang.models.app.expr.IExpression;
import com.servpp.lang.models.app.expr.IJavaStatement;
import com.servpp.lang.models.app.expr.IOperationExpression;
import com.servpp.lang.models.app.expr.Literal;
import com.servpp.lang.models.app.expr.Reference;
import com.servpp.lang.models.SppClass;
import com.servpp.lang.models.SppField;
import com.servpp.lang.models.SppLocalVar;
import com.servpp.lang.models.SppService;
import com.servpp.lang.models.QuantumServiceAttribute;
import com.servpp.lang.models.app.expr.QuantumTransferStatement;
import com.servpp.lang.models.app.expr.RequireStatement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import com.servpp.lang.models.*;
import com.servpp.lang.models.SppService.*;

/**
 * NGR seam (docs/ngr/extension-points.md). S1: quantum update emission (plan constants, value locks, bounds, journal rows, conservation checks).
 * Owned by one slice; SppService/SppDomain keep only one-line hook getters delegating here.
 */
public final class QuantumEmit {
    private QuantumEmit() { }

    public static String getPushdownBudgetStatement(SppService self) {
        if (self.pushdownReadLimit == 0)
            return "";
        var budget = "com.servpp.calc.CalcBudget";
        var java = new StringBuilder("        var $sppBudget = new " + budget + "(" + budget + ".MAX_STEPS, " + budget + ".MAX_LEGS);");
        for (var parameter : self.serviceBody.getSppLocalVarList()) {
            if (parameter.getArrayDimension() != 0 || !(parameter.getType() instanceof SppClass contract) || contract.getType() != IConstance.CompilationUnitType.contract)
                continue;
            for (var field : contract.getSppFieldList()) {
                var size = com.servpp.lang.models.app.NumericBinding.dimensions(field.getDeclaredNumericSpecification());
                if (field.getArrayDimension() != 0 || size == null)
                    continue;
                java.append("\n        if (").append(parameter.getName()).append(" != null) ").append("com.servpp.calc.CalcNumbers.checkedStorage(").append(NameUtil.getNameCall(parameter.getName() + "." + field.getName())).append(", ").append(size[0]).append(", ").append(size[1]).append(");");
            }
        }
        return java.toString();
    }

    public static String getPushdownTransferCompletion(SppService self) {
        return straight(self) ? epilogue(self) : "";
    }

    public static String getQuantumExecutionRequirementStatement(SppService self) {
        if (!self.declaredQuantumService) return "";
        String hosted = hostedPushGroup(self) != null ? hostedInvocation(self) + "\n" : "";
        return "        com.servpp.service.transaction.SourceTransactionBoundary.requireQuantumExecution();\n"
                + hosted + prologue(self);
    }

    public static Collection<SppClass> graphTypes(SppService self) {
        var types = new LinkedHashMap<String, SppClass>();
        for (var parameter : self.serviceBody.getSppLocalVarList()) RoleEmit.collectRetirementTypes(parameter, types);
        return types.values();
    }

    public static List<String> graphKeys(SppService self, SppClass type) {
        var explicit = self.declaringDomain.getRuleBlock().getPrimaryKeys().getKeys().stream().filter(key -> type.getName().equals(key.getOwnerTypeName())).map(com.servpp.lang.models.app.SppFieldReference::getObjectPath).toList();
        return explicit.isEmpty() ? ParticipantRoleBindings.primaryKeys(self.declaringDomain, type) : explicit;
    }

    public static String javaStringList(List<String> values) {
        return values.stream().map(value -> "\"" + value + "\"").collect(Collectors.joining(", ", "List.of(", ")"));
    }

    public static String getQuantumConservationImports(SppService self) {
        if (!self.quantumParticipantGraph && self.getQuantumServiceAttributes().isEmpty()) {
            return "";
        }
        return "import java.util.List;\n" + "import com.servpp.service.runtime.QuantumServiceMetadataProvider;\n" + "import com.servpp.service.transaction.TransactionParticipant;\n";
    }

    public static String getQuantumServiceMetadataInterface(SppService self) {
        return (!self.quantumParticipantGraph && self.getQuantumServiceAttributes().isEmpty() ? "" : ", QuantumServiceMetadataProvider") + (QuantumEmit.hasQuantumConstraints(self) ? ", com.servpp.service.transaction.QuantumConstraintProvider" : "")
                + envelopeInterface(self);
    }

    public static boolean hasQuantumConstraints(SppService self) {
        return self.declaredQuantumService && self.declaredBusinessStatements != null && self.declaredBusinessStatements.stream().anyMatch(statement -> statement instanceof com.servpp.lang.models.app.expr.RequireStatement require && require.isQuantumConstraint() && !require.capturesLocal());
    }

    public static String quantumConstraintMethod(SppService self) {
        if (!QuantumEmit.hasQuantumConstraints(self))
            return "";
        StringBuilder method = new StringBuilder("    @Override\n    public void validateQuantumConstraints(Object[] participants) {\n");
        int index = 0;
        for (var participant : self.serviceBody.getSppLocalVarList()) method.append("        ").append(participant.getServiceJavaType()).append(" ").append(participant.getName()).append(" = (").append(participant.getServiceJavaType()).append(") participants[").append(index++).append("];\n");
        var renderer = new com.servpp.lang.models.app.expr.NumericJavaRenderer(self);
        for (var statement : self.declaredBusinessStatements) if (statement instanceof com.servpp.lang.models.app.expr.RequireStatement require && require.isQuantumConstraint() && !require.capturesLocal())
            method.append("        ").append(renderer.statement(require)).append("\n");
        return method.append("    }\n\n").toString();
    }

    public static String getQuantumServiceMetadataMethod(SppService self) {
        List<QuantumServiceAttribute> attributes = self.getQuantumServiceAttributes();
        if (self.quantumParticipantGraph)
            return "    @Override public List<String> getQuantumAttributeIds() { return " + QuantumEmit.javaStringList(QuantumEmit.graphTypes(self).stream().flatMap(type -> type.getSppFieldList().stream().filter(SppField::isQuantum).map(field -> type.getName() + "." + field.getName())).toList()) + "; }\n" + QuantumEmit.quantumConstraintMethod(self);
        if (attributes.isEmpty()) {
            return QuantumEmit.quantumConstraintMethod(self);
        }
        StringBuilder method = new StringBuilder();
        method.append("    @Override\n");
        method.append("    public List<String> getQuantumAttributeIds() {\n");
        method.append("        return List.of(");
        method.append(attributes.stream().flatMap(attribute -> {
            var endpoints = self.quantumEndpoints.get(attribute.getAttributeId());
            return endpoints == null ? java.util.stream.Stream.of(attribute.getAttributeId()) : endpoints.stream().map(QuantumEndpoint::attributeId);
        }).distinct().map(id -> "\"" + id + "\"").collect(Collectors.joining(", ")));
        method.append(");\n");
        method.append("    }\n\n");
        method.append(QuantumEmit.quantumConstraintMethod(self));
        return method.toString();
    }

    public static boolean hasTransferBody(SppService self) {
        return self.localServiceProvider == null ? !self.transferPaths.isEmpty() : self.localServiceProvider.hasTransferBody();
    }

    /**
     * The field named by APP {@code attribute X.q account X.field;} for this attribute, or null.
     */
    public static String declaredQuantumAccountKey(SppService self, String attributeId) {
        if (self.declaringDomain == null || self.declaringDomain.getRuleBlock() == null)
            return null;
        for (var store : self.declaringDomain.getRuleBlock().getAppQuantumStores()) {
            String key = store.getAccountKeys().get(attributeId);
            if (key != null)
                return key.substring(key.indexOf('.') + 1);
        }
        return null;
    }

    /** The emitted members of a quantum update (code tables, the fake envelope, graph visitors); see {@link #members}. */
    public static String getQuantumConservationParticipantMethod(SppService self) {
        if (self.declaredQuantumService && !straight(self) && !self.getQuantumServiceAttributes().isEmpty())
            throw new IllegalStateException("QUANTUM_UPDATE_SHAPE_UNSUPPORTED: " + self.getFuncName());
        return straight(self) ? members(self) : "";
    }

    public static String hostedPushGroup(SppService self) {
        if (!self.isDeclaredQuantumService() || self.declaringDomain == null || self.declaringDomain.getRuleBlock() == null)
            return null;
        return self.declaringDomain.getRuleBlock().getPushGroups().stream().filter(group -> group.services().contains(self.getFuncName())).map(group -> group.name()).findFirst().orElse(null);
    }

    public static String getHostedPushInterface(SppService self) {
        return QuantumEmit.hostedPushGroup(self) == null ? "" : ", com.servpp.service.transaction.HostedPushBinding.GeneratedService";
    }

    public static String getHostedPushBindingMethod(SppService self) {
        String group = QuantumEmit.hostedPushGroup(self);
        if (group == null)
            return "";
        return "@Override public boolean hasHostedPushBinding() { return " + "com.servpp.service.transaction.HostedPushBinding.isBound(\"" + self.getDomainName() + "\", \"" + group + "\"); }";
    }

    public static String getHostedPushInvocationStatement(SppService self) {
        if (self.declaredQuantumService) return "";
        return hostedInvocation(self);
    }

    private static String hostedInvocation(SppService self) {
        String group = QuantumEmit.hostedPushGroup(self);
        if (group == null)
            return "";
        String names = self.serviceBody.getSppLocalVarList().stream().map(argument -> "\"" + argument.getName() + "\"").collect(Collectors.joining(", "));
        return "if (com.servpp.service.transaction.HostedPushBinding.invoke(\"" + self.getDomainName() + "\", \"" + group + "\", \"" + self.getFuncName() + "\", new String[]{ " + names + " }, new Object[]{ " + self.getParameterNamesJava() + " })) return;";
    }

    /**
     * An endpoint that reads {@code collection.field} becomes a function of the member; the runtime applies it to each member.
     */
    public static String perMember(com.servpp.lang.models.app.expr.NumericJavaRenderer renderer, QuantumCallBound bound, com.servpp.lang.models.app.expr.IExpression endpoint, boolean perMember) {
        var element = (SppClass) bound.participant.getType();
        String value = renderer.boundEndpoint(endpoint, bound.position());
        if (!perMember)
            return value;
        return "com.servpp.service.transaction.QuantumInvocationBounds.perMember((" + renderer.elementJavaType(element) + " " + com.servpp.lang.models.app.expr.BusinessCalculationValidator.BOUND_MEMBER + ") -> (Object) (" + value + "))";
    }

    /** For a graph-path bound, the typed, null-safe accessor from a member to the object holding the position; otherwise nothing. */
    private static String pathAccessor(com.servpp.lang.models.app.expr.NumericJavaRenderer renderer, QuantumCallBound bound) {
        int cut = bound.property.lastIndexOf('.');
        if (cut < 0) return "";
        var element = (SppClass) bound.participant.getType();
        StringBuilder body = new StringBuilder();
        String previous = "$m";
        int n = 0;
        for (String step : bound.property.substring(0, cut).split("\\.")) {
            String next = "$p" + (++n);
            body.append("var ").append(next).append(" = ").append(previous).append(" == null ? null : ")
                    .append(NameUtil.getNameCall(previous + "." + step)).append("; ");
            previous = next;
        }
        return ", com.servpp.service.transaction.QuantumInvocationBounds.via((" + renderer.elementJavaType(element) + " $m) -> { "
                + body + "return " + previous + "; })";
    }

    public static String quantumBoundsExpression(SppService self, SppServiceCall call) {
        var renderer = new com.servpp.lang.models.app.expr.NumericJavaRenderer(self);
        String intervals = call.getQuantumBounds().stream().map(bound -> "new com.servpp.service.transaction.QuantumInvocationBounds.Bound(" + NameUtil.getNameCall(bound.participantPath) + ", \"" + bound.property.substring(bound.property.lastIndexOf('.') + 1) + "\", " + QuantumEmit.perMember(renderer, bound, bound.minimum, bound.perMemberMinimum) + ", " + QuantumEmit.perMember(renderer, bound, bound.maximum, bound.perMemberMaximum) + ", " + renderer.boundAdapter(bound.position()) + pathAccessor(renderer, bound) + ")").collect(Collectors.joining(", "));
        return "java.util.List.of(" + intervals + ")";
    }

    // ---- S1 straight emission ----

    /** A mapped provider endpoint of a logical quantum attribute: its attribute, key paths and code tables. */
    public record QuantumEndpointView(String attributeId, List<String> keyPaths, Map<String, String> codeTableExpressions) { }

    /** The mapped provider endpoints of {@code logicalAttribute}, or null when it is not played. */
    static List<QuantumEndpointView> quantumEndpointViews(SppService s, String logicalAttribute) {
        var endpoints = s.quantumEndpoints.get(logicalAttribute);
        if (endpoints == null) return null;
        List<QuantumEndpointView> views = new ArrayList<>();
        for (var endpoint : endpoints) {
            Map<String, String> tables = new LinkedHashMap<>();
            endpoint.codeTables().forEach((path, binding) -> tables.put(path, binding.expression()));
            views.add(new QuantumEndpointView(endpoint.attributeId(), endpoint.keyPaths(), tables));
        }
        return views;
    }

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
                            String javaType, List<QuantumEndpointView> endpoints, String accountKey,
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
    private record Plan(List<Position> positions, boolean dynamic, boolean aggregate, java.util.Set<String> wholeGroups,
                        boolean graph, boolean transfers) { }

    private static Plan plan(SppService s) {
        if (!s.isDeclaredQuantumService() || !s.hasBusinessImplementation() || s.getDeclaredJavaStatements() == null) return null;
        if (s.usesQuantumParticipantGraph()) return new Plan(List.of(), true, true, java.util.Set.of(), true, true);
        boolean aggregate = s.usesBoundTransferEndpoints();
        if (checked(s) && !aggregate) return null;
        var renderer = new com.servpp.lang.models.app.expr.NumericJavaRenderer(s);
        List<QuantumTransferStatement> transfers = new ArrayList<>();
        collectTransfers(s.getDeclaredJavaStatements(), transfers);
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
            var endpoints = dot >= 0 ? null : quantumEndpointViews(s, attribute.getAttributeId());
            String account = endpoints == null && !member && dot < 0 ? declaredQuantumAccountKey(s, attribute.getAttributeId()) : null;
            String elementType = member ? cls.getPackageName() + "." + cls.getName() : null;
            var position = new Position(attribute.getArgumentIndex(), member ? "$qm" + attribute.getArgumentIndex() : participant.getName(),
                    property, attribute.getGroupId(), attribute.getAttributeId(), type, endpoints, account,
                    member, elementType, ownerPath, leaf, owner);
            for (var seen : positions)
                if (seen.argument() == position.argument() && seen.property().equals(position.property())) return null;
            positions.add(position);
        }
        boolean dynamic = aggregate || positions.stream().anyMatch(p -> p.member() || p.endpoints() != null);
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
        return new Plan(positions, dynamic, aggregate, whole, false, !transfers.isEmpty());
    }

    /** A pushdown (checked) quantum update: transfers are staged and applied once, from the lock-time balances. */
    private static boolean checked(SppService s) { return s.getPushdownReadLimit() > 0; }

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

    static String decimalType(String javaType) {
        return switch (javaType) {
            case "java.math.BigDecimal", "BigDecimal", "decimal" -> "BigDecimal";
            case "long", "Long", "java.lang.Long" -> "Long";
            case "int", "Integer", "java.lang.Integer" -> "Integer";
            case "short", "Short", "java.lang.Short" -> "Short";
            case "double", "Double", "java.lang.Double" -> "Double";
            case "float", "Float", "java.lang.Float" -> "Float";
            case "java.math.BigInteger", "BigInteger" -> "BigInteger";
            default -> null;
        };
    }

    /** Bound SQL returns ordinary facts. Project the provider's separately stored balances by mapped key. */
    static String queryBalances(SppService service, com.servpp.lang.models.app.QueryBindingRule rule, String root) {
        var domain = service.getDeclaringDomain();
        var role = rule.rowClass();
        if (domain == null || role == null || !"mybatis".equals(rule.provider())) return "";
        var plays = domain.getRuleBlock().getRolePlays().stream().filter(p -> p.role().equals(role.getName())).toList();
        if (plays.size() != 1) return "";
        var play = plays.getFirst();
        var owner = domain.getProject().getDomain(play.providerDomain());
        if (owner == null || !(owner.getSppClass(play.providerType()) instanceof SppClass player)) return "";
        var fields = role.getSppFieldList().stream().filter(SppField::isQuantum)
                .filter(f -> play.fields().containsKey(f.getName())).toList();
        if (fields.isEmpty()) return "";
        var keys = new ArrayList<String>();
        for (String key : ParticipantRoleBindings.primaryKeys(owner, player)) {
            var mapped = play.fields().entrySet().stream().filter(e -> key.equals(e.getValue())).toList();
            if (mapped.size() != 1 || play.codeTables().containsKey(mapped.getFirst().getKey()))
                throw new IllegalStateException("QUERY_QUANTUM_KEY: " + role.getName() + "." + key);
            keys.add(read("$row", mapped.getFirst().getKey()));
        }
        if (keys.isEmpty()) throw new IllegalStateException("QUERY_QUANTUM_KEY: " + role.getName());
        String rows = rule.member().isEmpty() ? root : read(root, rule.member());
        String attributes = fields.stream().map(f -> "\"" + player.getName() + "." + play.fields().get(f.getName()) + "\"")
                .collect(Collectors.joining(", "));
        var java = new StringBuilder("\n        {\n");
        java.append("            if (!(com.servpp.service.ngr.QuantumStores.current().getQuantumJournalStore() instanceof ")
                .append("com.servpp.service.transaction.QuantumFactLedger $ledger)) throw new IllegalStateException(\"QUERY_QUANTUM_LEDGER_REQUIRED\");\n");
        if (rule.collection()) java.append("            for (var $row : ").append(rows).append(") {\n");
        else java.append("            var $row = ").append(rows).append(";\n")
                .append("            if ($row != null && com.servpp.service.runtime.ParticipantIdentity.isIdentified($row)) {\n");
        java.append("                var $id = ").append(CALL).append(".composite(").append(String.join(", ", keys)).append(");\n")
                .append("                if ($id == null) throw new IllegalStateException(\"QUERY_QUANTUM_KEY_REQUIRED\");\n")
                .append("                var $values = $ledger.findCurrentValues(java.util.List.of(").append(attributes).append("), $id);\n");
        for (var field : fields) {
            String value = "$values.get(\"" + player.getName() + "." + play.fields().get(field.getName()) + "\")";
            java.append("                if (").append(value)
                    .append(" == null) throw new IllegalStateException(\"QUANTUM_FACT_NOT_PROVISIONED\");\n");
            java.append("                $row.set").append(cap(field.getName())).append("(")
                    .append(fromDecimal(decimalType(field.getJavaType()), value)).append(");\n");
        }
        return java.append("            }\n        }\n").toString();
    }

    static String fromDecimal(String type, String value) {
        return switch (type) {
            case "Long" -> value + ".longValueExact()";
            case "Integer" -> value + ".intValueExact()";
            case "Short" -> value + ".shortValueExact()";
            case "Double" -> value + ".doubleValue()";
            case "Float" -> value + ".floatValue()";
            case "BigInteger" -> value + ".toBigIntegerExact()";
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
            alternatives.add(RepoEmit.storageIdentity(position.variable()));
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
        return plan == null || plan.graph() || plan.positions().stream().anyMatch(p -> p.endpoints() != null) ? ""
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
        if (!plan.aggregate() && plan.transfers()) java.append("        if (!$q.hasAppliedTransfer()) return;\n");
        java.append("        $q.bookPositions();\n        $q.conserve();\n    }\n");
        return java.toString();
    }

    /** Constants of the plan: the code tables of played endpoints. */
    public static String members(SppService s) {
        var plan = plan(s);
        if (plan == null) return "";
        // A graph update restores its rows through the undo of its tracked writes, not through argument snapshots.
        if (plan.graph()) return "    @Override public com.servpp.service.transaction.TransactionParticipant getTransactionParticipant() {\n"
                + "        return com.servpp.service.transaction.TransactionParticipant.noop(getTransactionResourceId());\n    }\n"
                + graphVisitors(s);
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
        // A writing update's body runs on the caller's LocalTx: it books into the block's context carried on the tx.
        java.append("        final ").append(CALL).append(" $q = ").append(CALL).append(s.hasLocalTxBody() ? ".open($sppTx);\n" : ".open();\n");
        if (plan.graph()) return java.append(graphPrologue(s)).toString();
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
        // Lexical locals live only in the generated body. Check the final values before booking.
        if (plan.dynamic() && checked(s)) java.append("        $q.applyStaged();\n");
        if (s.declaredBusinessStatements != null) {
            var renderer = new com.servpp.lang.models.app.expr.NumericJavaRenderer(s);
            for (var statement : s.declaredBusinessStatements)
                if (statement instanceof com.servpp.lang.models.app.expr.RequireStatement require && require.capturesLocal())
                    java.append("        ").append(renderer.statement(require)).append("\n");
        }
        if (!plan.aggregate() && plan.transfers()) java.append("        if (!$q.hasAppliedTransfer()) return;\n");
        if (plan.dynamic()) return java.toString()
                + "        $q.bookPositions();\n        $q.conserve();\n";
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

    /** The run-time position object a dynamic endpoint path selects. */
    public static String position(SppService s, String path) {
        return plan(s) == null ? null : dynamicEndpoint(path);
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

    /**
     * A-534: a read of a quantum field anywhere in the body (condition, local, amount) sees the snapshot taken when the
     * update started, never a value an earlier transfer of the same update produced. Only the fields the body moves can
     * differ from the snapshot, so other reads keep their plain rendering (null). {@code current} is the plain value,
     * used when the read row holds no position of this call.
     */
    public static String snapshotRead(SppService s, String path, String current) {
        var plan = plan(s);
        if (plan == null || path.indexOf('.') < 0) return null;
        String leaf = path.substring(path.lastIndexOf('.') + 1);
        List<QuantumTransferStatement> transfers = new ArrayList<>();
        collectTransfers(s.getDeclaredJavaStatements(), transfers);
        boolean moved = transfers.stream().anyMatch(transfer -> transfer.source().getValue().endsWith("." + leaf)
                || transfer.destination().getValue().endsWith("." + leaf));
        if (!moved) return null;
        if (plan.dynamic()) {
            String position = dynamicEndpoint(path);
            String owner = position.substring("$q.position(".length(), position.lastIndexOf(", \""));
            return "$q.snapshot(" + owner + ", \"" + leaf + "\", " + current + ")";
        }
        var position = endpointOf(plan.positions(), path);
        return position == null ? null : position.before();
    }

    /** Whether the service updates a participant graph (its transfer amounts are plain values, never store-evaluated). */
    public static boolean graph(SppService s) {
        var plan = plan(s);
        return plan != null && plan.graph();
    }

    private static String typeName(SppClass type) { return type.getPackageName() + "." + type.getName(); }

    private static boolean inGraph(SppService s, SppClass type) {
        return graphTypes(s).stream().anyMatch(t -> typeName(t).equals(typeName(type)));
    }

    /** The walk of the arguments: every argument row (or collection member) whose type is in the graph. */
    private static String graphPrologue(SppService s) {
        var java = new StringBuilder();
        // A keyed first read in the update itself must join the initial position lock set.
        if (s.hasMemberEndpoints()) for (var statement : s.getDeclaredJavaStatements()) {
            if (!(statement instanceof CalculationControl local) || local.local == null
                    || !(local.condition instanceof ArrayExpression array)) continue;
            var chain = CollectionChain.of(array);
            if (chain == null || chain.uniqueLookup() == null || chain.uniqueLookup() instanceof CalculationReference ref && ref.local
                    || !(chain.base instanceof CalculationReference base) || base.local
                    || !(base.field instanceof SppField field) || field.memberStorage() == null) continue;
            java.append("        ").append(new NumericJavaRenderer(s).expression(array)).append(";\n");
        }
        java.append("        $q.graph(getTransactionResourceId(), $g -> {\n");
        for (var participant : s.getServiceBody().getSppLocalVarList()) {
            if (participant.getArrayDimension() > 1 || !(participant.getType() instanceof SppClass type) || !inGraph(s, type)) continue;
            String visitor = "$gv_" + type.getName();
            if (participant.getArrayDimension() == 1)
                java.append("            if (").append(participant.getName()).append(" != null) for (var $e : ").append(participant.getName())
                        .append(") ").append(visitor).append("($g, ")
                        .append(MemberStorage.isStoredMember(s.getDeclaringDomain(), type) ? "$g.argument($e)" : "$e")
                        .append(", true);\n");
            else java.append("            ").append(visitor).append("($g, ").append(participant.getName()).append(", false);\n");
        }
        return java.append("        });\n        $q.lockPositions();\n").toString();
    }

    /**
     * One visitor per graph type, from S++/APP: its quantum properties with their identity (the APP key), and its row
     * children; plus the initialiser of a row the body creates (its quantum properties start at zero).
     */
    private static String graphVisitors(SppService s) {
        StringBuilder java = new StringBuilder();
        String graph = "com.servpp.service.ngr.QuantumGraph";
        for (SppClass type : graphTypes(s)) {
            String name = typeName(type);
            List<String> keys = graphKeys(s, type);
            String key = graph + ".key(\"" + type.getName() + "\", new String[]{"
                    + keys.stream().map(k -> "\"" + k + "\"").collect(Collectors.joining(", ")) + "}"
                    + keys.stream().map(k -> ", " + read("$v", k)).collect(Collectors.joining()) + ")";
            java.append("    private static void $gv_").append(type.getName()).append('(').append(graph).append(" $g, ").append(name)
                    .append(" $v, boolean $member) {\n        if (!$g.visit($v, $member)) return;\n");
            StringBuilder zero = new StringBuilder();
            var plays = s.getDeclaringDomain().getRuleBlock().getRolePlays().stream()
                    .filter(p -> p.role().equals(type.getName()) && (s.hasMemberEndpoints() || !MemberStorage.mutations(s, false).isEmpty())).toList();
            var play = plays.size() == 1 ? plays.getFirst() : null;
            if (play != null) {
                var provider = s.getDeclaringDomain().getProject().getDomain(play.providerDomain());
                var entity = (SppClass) provider.getSppClass(play.providerType());
                var parts = new ArrayList<String>();
                for (var part : ParticipantRoleBindings.primaryKeys(provider, entity)) {
                    var mapped = play.fields().entrySet().stream().filter(e -> part.equals(e.getValue())).toList();
                    if (mapped.size() != 1 || play.codeTables().containsKey(mapped.getFirst().getKey()))
                        throw new IllegalStateException("QUANTUM_GRAPH_PROVIDER_KEY: " + type.getName());
                    parts.add(read("$v", mapped.getFirst().getKey()));
                }
                key = CALL + ".composite(" + String.join(", ", parts) + ")";
                java.append("        if (").append(key).append(" == null) return;\n");
            }
            for (SppField field : type.getSppFieldList()) {
                if (!field.isQuantum()) continue;
                String javaType = decimalType(field.getJavaType());
                if (javaType == null) throw new IllegalStateException("QUANTUM_GRAPH_PROPERTY_TYPE: " + type.getName() + "." + field.getName());
                String property = field.getName(), cap = cap(property);
                String attribute = play == null ? type.getName() + "." + property : play.providerType() + "." + play.fields().get(property);
                java.append("        $g.position($v, \"").append(attribute).append("\", \"").append(property)
                        .append("\", () -> $v.get").append(cap).append("(), $x -> $v.set").append(cap).append('(')
                        .append(fromDecimal(javaType, "$x")).append("), () -> ").append(key).append(");\n");
                zero.append("        $v.set").append(cap).append('(').append(fromDecimal(javaType, "java.math.BigDecimal.ZERO")).append(");\n");
            }
            for (SppField field : type.getSppFieldList()) {
                if (field.getArrayDimension() > 1 || !(field.getType() instanceof SppClass child) || !inGraph(s, child)) continue;
                String getter = "$v.get" + cap(field.getName()) + "()";
                String visitor = "$gv_" + child.getName();
                if (field.memberStorage() != null)
                    getter = "$g.storedMembers(" + getter + ")";
                if (field.getArrayDimension() == 1)
                    java.append("        { var $c = ").append(getter).append("; if ($c != null) for (var $i : $c) { $g.parent($i, $v); ")
                            .append(visitor).append("($g, $i, true); } }\n");
                else java.append("        { var $c = ").append(getter).append("; if ($c != null) { $g.parent($c, $v); ").append(visitor)
                        .append("($g, $c, false); } }\n");
            }
            java.append("    }\n");
            java.append("    private static ").append(name).append(" $gz_").append(type.getName()).append('(').append(name)
                    .append(" $v) {\n").append(zero).append("        return $v;\n    }\n");
        }
        return java.toString();
    }

    /** A row the body of a graph update creates: marked created, its quantum properties at zero. */
    public static String graphCreated(SppService s, String javaType, String value) {
        var plan = plan(s);
        if (plan == null || !plan.graph()) return null;
        for (SppClass type : graphTypes(s))
            if (typeName(type).equals(javaType) || type.getName().equals(javaType))
                return "$gz_" + type.getName() + "($q.created(" + value + "))";
        return "$q.created(" + value + ")";
    }

    /** The provider key of endpoint {@code e} of a played position: its key paths through the code tables. */
    private static String playKey(Position position, int e) {
        var endpoint = position.endpoints().get(e);
        String table = "$QT" + position.argument() + "_" + position.property() + "_" + e;
        return CALL + ".composite(" + endpoint.keyPaths().stream().map(path -> "com.servpp.service.runtime.PlayCodeTable.encodeField("
                + table + ", \"" + path + "\", " + read(position.variable(), path) + ")").collect(Collectors.joining(", ")) + ")";
    }

    /** Positions known per call: every scalar, and every member of a collection argument, added with its constants. */
    private static String dynamicPrologue(SppService s, Plan plan) {
        StringBuilder java = new StringBuilder();
        var participants = s.getServiceBody().getSppLocalVarList();
        if (plan.aggregate()) java.append("        $q.aggregate();\n");
        java.util.Map<Integer, List<Position>> byArgument = new java.util.LinkedHashMap<>();
        for (var position : plan.positions()) byArgument.computeIfAbsent(position.argument(), k -> new ArrayList<>()).add(position);
        if (plan.positions().stream().anyMatch(p -> p.endpoints() != null && (!p.member() || p.endpoints().size() > 1))) {
            // Every performer the call can reach is tested (row-locked) in one order, whatever the loop visits first.
            for (var entry : byArgument.entrySet()) {
                var first = entry.getValue().get(0);
                List<Position> played = entry.getValue().stream().filter(p -> p.endpoints() != null
                        && (!p.member() || p.endpoints().size() > 1)).toList();
                if (played.isEmpty()) continue;
                String indent = "        ";
                if (first.member()) {
                    java.append("        for (Object $o").append(entry.getKey()).append(" : ").append(CALL).append(".members(")
                            .append(participants.get(entry.getKey()).getName()).append(")) {\n");
                    java.append("            final ").append(first.elementType()).append(' ').append(first.variable()).append(" = (")
                            .append(first.elementType()).append(") $o").append(entry.getKey()).append(";\n");
                    indent = "            ";
                }
                for (var position : played)
                    for (int e = 0; e < position.endpoints().size(); e++)
                        java.append(indent).append("$q.reach(\"").append(objectType(position.endpoints().get(e).attributeId()))
                                .append("\", ").append(playKey(position, e)).append(");\n");
                if (first.member()) java.append("        }\n");
            }
            java.append("        $q.lockReached();\n");
        }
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
                String attribute = "\"" + owned.attributeId() + "\"", identity;
                if (position.endpoints() != null) {
                    String chosen = "$qc" + entry.getKey() + "_" + position.property();
                    java.append("{ final ").append(CALL).append(".Chosen ").append(chosen).append(" = $q.selectPlay(\"")
                            .append(position.attributeId()).append("\", ").append(position.member() && position.endpoints().size() == 1)
                            .append(", new String[]{").append(position.endpoints().stream().map(e -> "\"" + e.attributeId() + "\"")
                                    .collect(Collectors.joining(", "))).append("}, new String[]{");
                    for (int e = 0; e < position.endpoints().size(); e++)
                        java.append(e == 0 ? "" : ", ").append(playKey(position, e));
                    java.append("});\n").append(indent).append("  if (").append(chosen).append(" == null) $q.missingPlay(")
                            .append(owned.variable()).append(", \"").append(owned.property()).append("\", \"")
                            .append(position.attributeId()).append("\"); else ");
                    attribute = chosen + ".attributeId()";
                    identity = chosen + ".objectId()";
                    close = close + " }";
                } else identity = identity(s, owned);
                java.append("$q.add(\"").append(owned.group()).append("\", ").append(attribute)
                        .append(", ").append(identity).append(", ").append(owned.variable()).append(", \"")
                        .append(owned.property()).append("\", () -> ").append(owned.getter()).append(", $v -> ")
                        .append(owned.setter(fromDecimal(owned.javaType(), "$v"))).append(", ").append(position.endpoints() != null)
                        .append(", ").append(alone).append(", ").append(owned.member()).append(");").append(close).append("\n");
            }
            if (first.member()) java.append("        }\n");
        }
        java.append("        $q.lockPositions();\n");
        return java.toString();
    }
}
