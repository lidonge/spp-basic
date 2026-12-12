package com.servpp.lang.emit.native_;

import com.servpp.lang.general.IConstance;
import com.servpp.lang.general.NameUtil;
import com.servpp.lang.models.app.AppHeader;
import com.servpp.lang.models.app.ScopeItem;
import com.servpp.lang.models.app.SppExtendField;
import com.servpp.lang.models.app.StringCollation;
import com.servpp.lang.models.app.expr.IAssignOperation;
import com.servpp.lang.models.app.expr.IExpression;
import com.servpp.lang.models.app.expr.IJavaStatement;
import com.servpp.lang.models.app.expr.IOperationExpression;
import com.servpp.lang.models.app.expr.Literal;
import com.servpp.lang.models.app.expr.Reference;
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
        if (self.usesBoundTransferEndpoints())
            java.append("\n        var $sppTransfers = new com.servpp.service.transaction.QuantumTransferExecution.CheckedTransfers();");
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
        return self.pushdownReadLimit > 0 && self.usesBoundTransferEndpoints() ? "        $sppTransfers.apply();" : "";
    }

    public static String getQuantumExecutionRequirementStatement(SppService self) {
        return self.declaredQuantumService ? "        com.servpp.service.transaction.SourceTransactionBoundary.requireQuantumExecution();" : "";
    }

    public static Collection<SppClass> graphTypes(SppService self) {
        var types = new LinkedHashMap<String, SppClass>();
        for (var parameter : self.serviceBody.getSppLocalVarList()) RoleEmit.collectRetirementTypes(parameter, types);
        return types.values();
    }

    public static String graphTypesJava(SppService self) {
        var java = new StringBuilder();
        for (var type : QuantumEmit.graphTypes(self)) {
            var quantum = type.getSppFieldList().stream().filter(SppField::isQuantum).map(SppField::getName).toList();
            var children = type.getSppFieldList().stream().filter(field -> field.getArrayDimension() <= 1 && (field.getArrayDimension() == 1 || field.getType() instanceof SppClass)).map(SppField::getName).toList();
            java.append("                .graphType(").append(type.getPackageName()).append(".").append(type.getName()).append(".class, ").append(QuantumEmit.javaStringList(quantum)).append(", ").append(QuantumEmit.javaStringList(children)).append(", ").append(QuantumEmit.javaStringList(QuantumEmit.graphKeys(self, type))).append(")\n");
        }
        return java.toString();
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
        return "import java.util.List;\n" + "import com.servpp.service.runtime.QuantumServiceMetadataProvider;\n" + "import com.servpp.service.transaction.QuantumConservationParticipant;\n" + "import com.servpp.service.transaction.TransactionParticipant;\n";
    }

    public static String getQuantumServiceMetadataInterface(SppService self) {
        return (!self.quantumParticipantGraph && self.getQuantumServiceAttributes().isEmpty() ? "" : ", QuantumServiceMetadataProvider") + (QuantumEmit.hasQuantumConstraints(self) ? ", com.servpp.service.transaction.QuantumConstraintProvider" : "");
    }

    public static boolean hasQuantumConstraints(SppService self) {
        return self.declaredQuantumService && self.declaredBusinessStatements != null && self.declaredBusinessStatements.stream().anyMatch(statement -> statement instanceof com.servpp.lang.models.app.expr.RequireStatement require && require.isQuantumConstraint());
    }

    public static String quantumConstraintMethod(SppService self) {
        if (!QuantumEmit.hasQuantumConstraints(self))
            return "";
        StringBuilder method = new StringBuilder("    @Override\n    public void validateQuantumConstraints(Object[] participants) {\n");
        int index = 0;
        for (var participant : self.serviceBody.getSppLocalVarList()) method.append("        ").append(participant.getServiceJavaType()).append(" ").append(participant.getName()).append(" = (").append(participant.getServiceJavaType()).append(") participants[").append(index++).append("];\n");
        var renderer = new com.servpp.lang.models.app.expr.NumericJavaRenderer(self);
        for (var statement : self.declaredBusinessStatements) if (statement instanceof com.servpp.lang.models.app.expr.RequireStatement require && require.isQuantumConstraint())
            method.append("        ").append(renderer.statement(require)).append("\n");
        return method.append("    }\n\n").toString();
    }

    public static String getQuantumServiceMetadataMethod(SppService self) {
        List<QuantumServiceAttribute> attributes = self.getQuantumServiceAttributes();
        if (self.quantumParticipantGraph)
            return "    @Override public List<String> getQuantumAttributeIds() { return " + QuantumEmit.javaStringList(QuantumEmit.graphTypes(self).stream().flatMap(type -> type.getSppFieldList().stream().filter(SppField::isQuantum).map(field -> type.getName() + "." + field.getName())).toList()) + "; }\n    @Override public boolean hasQuantumTransfers() { return true; }\n" + QuantumEmit.quantumConstraintMethod(self);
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
        if (!self.transferPaths.isEmpty()) {
            method.append("    @Override public boolean hasQuantumTransfers() { return true; }\n\n");
        }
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

    public static String getQuantumConservationParticipantMethod(SppService self) {
        if (self.quantumParticipantGraph)
            return "    @Override public TransactionParticipant getTransactionParticipant() {\n" + "        return new QuantumConservationParticipant(getTransactionResourceId()).conserveParticipantGraph().trackGraphWrites()\n" + QuantumEmit.graphTypesJava(self) + "                ;\n    }\n";
        List<QuantumServiceAttribute> attributes = self.getQuantumServiceAttributes();
        if (attributes.isEmpty()) {
            return "";
        }
        StringBuilder method = new StringBuilder();
        method.append("    @Override\n");
        method.append("    public TransactionParticipant getTransactionParticipant() {\n");
        method.append("        return new QuantumConservationParticipant(getTransactionResourceId())\n");
        if (self.usesBoundTransferEndpoints())
            method.append("                .aggregateTransfers()\n");
        for (QuantumServiceAttribute attribute : attributes) {
            // A new entity is registered when its transfer is executed.
            if (attribute.getArgumentIndex() < 0)
                continue;
            var endpoints = attribute.getPropertyName().contains(".") ? null : self.quantumEndpoints.get(attribute.getAttributeId());
            if (endpoints != null) {
                method.append(self.serviceBody.getSppLocalVarList().get(attribute.getArgumentIndex()).isParticipantCollection() ? "                .conservePlayedEachArgument(" : "                .conservePlayedArgument(").append(attribute.getArgumentIndex()).append(", \"").append(attribute.getGroupId()).append("\", \"").append(attribute.getAttributeId()).append("\", \"").append(attribute.getPropertyName()).append("\"");
                for (var endpoint : endpoints) {
                    method.append(", new QuantumConservationParticipant.PlayEndpoint(\"").append(endpoint.attributeId()).append("\"");
                    String tables = endpoint.codeTables().entrySet().stream().map(entry -> "java.util.Map.entry(\"" + entry.getKey() + "\", " + entry.getValue().expression() + ")").collect(Collectors.joining(", "));
                    method.append(", java.util.Map.ofEntries(").append(tables).append(")");
                    for (String path : endpoint.keyPaths()) method.append(", \"").append(path).append("\"");
                    method.append(")");
                }
            } else {
                boolean collection = self.serviceBody.getSppLocalVarList().get(attribute.getArgumentIndex()).isParticipantCollection();
                method.append(collection ? "                .conserveEachArgument(" : "                .conserveArgument(").append(attribute.getArgumentIndex()).append(", \"").append(attribute.getGroupId()).append("\", \"").append(attribute.getAttributeId()).append("\", \"").append(attribute.getPropertyName()).append("\"");
                String account = collection || attribute.getPropertyName().contains(".") ? null : QuantumEmit.declaredQuantumAccountKey(self, attribute.getAttributeId());
                if (account != null)
                    method.append(")\n                .accountKey(\"").append(account).append("\"");
            }
            method.append(")\n");
        }
        method.append("                ;\n");
        method.append("    }\n\n");
        return method.toString();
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
        String value = renderer.boundEndpoint(endpoint, element.getField(bound.property));
        if (!perMember)
            return value;
        return "com.servpp.service.transaction.QuantumInvocationBounds.perMember((" + renderer.elementJavaType(element) + " " + com.servpp.lang.models.app.expr.BusinessCalculationValidator.BOUND_MEMBER + ") -> (Object) (" + value + "))";
    }

    public static String quantumBoundsExpression(SppService self, SppServiceCall call) {
        var renderer = new com.servpp.lang.models.app.expr.NumericJavaRenderer(self);
        String intervals = call.getQuantumBounds().stream().map(bound -> "new com.servpp.service.transaction.QuantumInvocationBounds.Bound(" + NameUtil.getNameCall(bound.participantPath) + ", \"" + bound.property + "\", " + QuantumEmit.perMember(renderer, bound, bound.minimum, bound.perMemberMinimum) + ", " + QuantumEmit.perMember(renderer, bound, bound.maximum, bound.perMemberMaximum) + ", " + renderer.boundAdapter(((SppClass) bound.participant.getType()).getField(bound.property)) + ")").collect(Collectors.joining(", "));
        return "java.util.List.of(" + intervals + ")";
    }
}
