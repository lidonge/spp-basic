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
 * NGR seam (docs/ngr/extension-points.md). S4: role binding, accessors, local delegates, calculation metadata, array retirement.
 * Owned by one slice; SppService/SppDomain keep only one-line hook getters delegating here.
 */
public final class RoleEmit {
    private RoleEmit() { }

    public static String getLocalDelegateMetadataInterface(SppService self) {
        return self.localServiceBinding == null ? "" : ", com.servpp.service.runtime.LocalServiceDelegateProvider";
    }

    public static String getLocalDelegateMetadataMethod(SppService self) {
        return self.localServiceBinding == null ? "" : "    @Override public String getLocalDelegateServiceName() { return \"" + self.localServiceBinding.getTarget() + "\"; }";
    }

    public static String getLocalServiceBindingStatement(SppService self) {
        if (self.localServiceBinding == null)
            return "";
        if (self.localServiceBinding.isRoleBinding())
            return RoleEmit.getParticipantRoleBindingStatement(self);
        var participants = self.getServiceBody().getSppLocalVarList();
        String arguments = participants.stream().map(SppLocalVar::getName).collect(java.util.stream.Collectors.joining(", "));
        String facts = java.util.stream.IntStream.range(0, participants.size()).mapToObj(index -> "new String[]{" + self.localServiceBinding.getParticipantFacts().get(index).stream().map(name -> "\"" + name + "\"").collect(java.util.stream.Collectors.joining(",")) + "}").collect(java.util.stream.Collectors.joining(","));
        String identities = java.util.stream.IntStream.range(0, participants.size()).mapToObj(index -> "new String[]{" + self.localServiceBinding.getParticipantIdentities().getOrDefault(index, List.of()).stream().map(name -> "\"" + name + "\"").collect(java.util.stream.Collectors.joining(",")) + "}").collect(java.util.stream.Collectors.joining(","));
        String existing = java.util.stream.IntStream.range(0, participants.size()).mapToObj(index -> Boolean.toString(self.localServiceBinding.getExistingCollections().contains(index))).collect(java.util.stream.Collectors.joining(","));
        return "        com.servpp.service.runtime.LocalDomainServices.invoke(\"" + self.localServiceBinding.getTarget() + "\", new Object[]{" + arguments + "}, new Class<?>[]{" + participants.stream().map(participant -> participant.getType().getName() + ".class").collect(java.util.stream.Collectors.joining(",")) + "}, new String[][]{" + facts + "}, new String[][]{" + identities + "}, new boolean[]{" + existing + "}, " + (self.getServiceType() == IConstance.ServiceType.query) + ");";
    }

    public static String getParticipantRoleBindingStatement(SppService self) {
        var participants = self.serviceBody.getSppLocalVarList();
        String model = self.getBasePackage() + "." + self.getDomainName() + ".model.";
        var adapters = java.util.stream.IntStream.range(0, participants.size()).mapToObj(index -> {
            var role = self.localServiceBinding.getParticipantRoles().get(index);
            if (role == null)
                throw new IllegalStateException("Missing participant role binding " + self.getFuncName());
            var keys = self.localServiceBinding.getParticipantIdentities().getOrDefault(index, List.of());
            var facts = self.localServiceBinding.getParticipantFacts().get(index);
            String viewClass = role.performerView() ? self.getBasePackage() + "." + role.mapperDomain() + ".model." + role.view().getName() : model + role.view().getName();
            String mapperClass = role.mapper() == null ? null : role.performerView() ? self.getBasePackage() + "." + role.mapperDomain() + ".model." + role.mapper().getName() : model + role.mapper().getName();
            return "new com.servpp.service.runtime.RoleBoundArguments.Adapter(" + viewClass + ".class, " + (role.mapper() == null ? "null" : "new " + mapperClass + "()") + ", " + (role.performerName() == null ? "null" : "\"" + role.performerName() + "\"") + ", new String[]{" + facts.stream().map(f -> "\"" + f + "\"").collect(Collectors.joining(",")) + "}" + ", new String[]{" + keys.stream().map(f -> "\"" + f + "\"").collect(Collectors.joining(",")) + "}, " + self.localServiceBinding.getExistingCollections().contains(index) + ", " + role.performerView() + ")";
        }).collect(Collectors.joining(","));
        return "        com.servpp.service.runtime.RoleBoundArguments.invoke(\"" + self.localServiceBinding.getTarget() + "\", new Object[]{" + participants.stream().map(SppLocalVar::getName).collect(Collectors.joining(",")) + "}, new Class<?>[]{" + participants.stream().map(p -> p.getType().getName() + ".class").collect(Collectors.joining(",")) + "}, new com.servpp.service.runtime.RoleBoundArguments.Adapter[]{" + adapters + "}, " + (self.getServiceType() == IConstance.ServiceType.query) + ");";
    }

    public static String roleDefinition(SppService self, SppRoleMapper mapper) {
        String model = self.getBasePackage() + "." + self.getDomainName() + ".model.";
        return "new com.servpp.service.runtime.MaterializedRolePerformers.Definition(" + model + mapper.getRole().getName() + ".class, java.util.List.of(" + mapper.getEntities().stream().map(entity -> model + entity.getName() + ".class").collect(Collectors.joining(",")) + "), new " + model + mapper.getName() + "(), java.util.List.of(" + mapper.getRole().getSppFieldList().stream().filter(SppField::isSnapshotStorageFact).map(field -> "\"" + field.getName() + "\"").collect(Collectors.joining(", ")) + "), " + RoleEmit.roleAlternatives(self, mapper, model) + ")";
    }

    public static String roleAlternatives(SppService self, SppRoleMapper mapper, String model) {
        return "java.util.List.of(" + mapper.getAlternatives().stream().map(actors -> "java.util.List.of(" + actors.stream().map(actor -> model + actor.getName() + ".class").collect(Collectors.joining(",")) + ")").collect(Collectors.joining(",")) + ")";
    }

    public static String codeTableName(int parameter, int alternative, String field) {
        return "$codes$" + parameter + "$" + alternative + "$" + field;
    }

    public static String getPlayCodeTables(SppService self) {
        var declarations = new StringBuilder();
        self.playQueries.forEach((parameter, steps) -> {
            for (int index = 0; index < steps.size(); index++) {
                for (var mapping : steps.get(index).codeTables().entrySet()) {
                    String name = RoleEmit.codeTableName(parameter, index, mapping.getKey());
                    declarations.append(mapping.getValue().declaration(name));
                }
            }
        });
        return declarations.toString();
    }

    public static String playQueryStatements(SppService self) {
        return self.playQueries.entrySet().stream().map(entry -> {
            var parameter = self.serviceBody.getLocalVar(entry.getKey());
            var role = (SppClass) parameter.getType();
            String quantumFields = role.getSppFieldList().stream().filter(SppField::isQuantum).map(field -> "\"" + field.getName() + "\"").collect(Collectors.joining(", "));
            String alternatives = java.util.stream.IntStream.range(0, entry.getValue().size()).mapToObj(index -> {
                var step = entry.getValue().get(index);
                String mappings = step.fields().entrySet().stream().map(mapping -> "java.util.Map.entry(\"" + mapping.getKey() + "\", \"" + mapping.getValue() + "\")").collect(Collectors.joining(", "));
                String codeTables = step.codeTables().entrySet().stream().map(mapping -> "java.util.Map.entry(\"" + mapping.getKey() + "\", " + RoleEmit.codeTableName(entry.getKey(), index, mapping.getKey()) + ")").collect(Collectors.joining(", "));
                String keys = step.keyPaths().stream().map(path -> "\"" + path + "\"").collect(Collectors.joining(", "));
                return "new com.servpp.service.runtime.ParticipantRoleQueries.Play(\"" + step.service() + "\", " + self.getBasePackage() + "." + step.providerClass() + ".class, java.util.Map.ofEntries(" + mappings + "), java.util.List.of(" + keys + "), java.util.Map.ofEntries(" + codeTables + "))";
            }).collect(Collectors.joining(", "));
            return "        com.servpp.service.runtime.ParticipantRoleQueries.play(" + parameter.getName() + ", new String[]{" + quantumFields + "}, " + alternatives + ");\n";
        }).collect(Collectors.joining());
    }

    public static String getRoleHydrationStatement(SppService self) {
        String model = self.getBasePackage() + "." + self.getDomainName() + ".model.";
        String begin = self.queryFromPerformers ? "        com.servpp.service.runtime.ParticipantRoleQueries.begin(" + self.serviceBody.getLocalVar(0).getName() + ");\n" : "";
        return begin + RoleEmit.playQueryStatements(self) + self.roleHydrations.stream().map(hydration -> {
            var parameter = self.serviceBody.getLocalVar(hydration.participantIndex());
            var facts = hydration.binding().getParticipantFacts().get(0).stream().map(fact -> "\"" + fact + "\"").collect(Collectors.joining(","));
            return "        com.servpp.service.runtime.ParticipantRoleQueries.complete(" + parameter.getName() + ", new com.servpp.service.runtime.ParticipantRoleQueries.Step(\"" + hydration.binding().getTarget() + "\", " + model + hydration.performer().getName() + ".class, new String[]{" + facts + "}, " + RoleEmit.roleDefinition(self, hydration.mapper()) + "));";
        }).collect(Collectors.joining("\n"));
    }

    public static String ownedRolePersistenceStatement(SppService self) {
        String model = self.getBasePackage() + "." + self.getDomainName() + ".model.";
        return self.ownedRoleWrites.stream().map(write -> "        com.servpp.service.runtime.ParticipantRolePersistence.persist(" + self.serviceBody.getLocalVar(write.participantIndex()).getName() + ", this.$sppRepositorySupplier, com.servpp.service.repository.RepositoryWriteRule.Operation." + write.operation().toUpperCase() + ", new com.servpp.service.runtime.ParticipantRolePersistence.Step(" + model + write.performer().getName() + ".class, java.util.List.of(" + write.keys().stream().map(key -> "\"" + key + "\"").collect(Collectors.joining(",")) + "), " + RoleEmit.roleDefinition(self, write.mapper()) + "));").collect(Collectors.joining("\n"));
    }

    public static String getArrayRetirementScopeStart(SppService self) {
        return self.hasBusinessImplementation() ? "        try (var $sppRetirement = com.servpp.service.runtime.ArrayRetirement.open()) {" : "";
    }

    public static String getArrayRetirementScopeEnd(SppService self) {
        return self.hasBusinessImplementation() ? "        }" : "";
    }

    public static String getArrayRetirementStatement(SppService self) {
        if (!self.hasBusinessImplementation() || self.serviceType == IConstance.ServiceType.check || self.declaringDomain == null)
            return "";
        var participants = self.serviceBody.getSppLocalVarList();
        var reachable = new LinkedHashMap<String, SppClass>();
        for (var parameter : participants) RoleEmit.collectRetirementTypes(parameter, reachable);
        if (reachable.values().stream().noneMatch(type -> type.getRetireCondition() != null))
            return "";
        var java = new StringBuilder();
        for (var type : reachable.values()) {
            String model = type.getPackageName() + "." + type.getName();
            if (type.getRetireCondition() != null) {
                var renderer = new com.servpp.lang.models.app.expr.NumericJavaRenderer(self.declaringDomain.retirementScope(type));
                java.append("        $sppRetirement.condition(").append(model).append(".class, $sppRetire -> ").append(renderer.condition(type.getRetireCondition())).append(", ").append(com.servpp.lang.models.app.expr.NumericJavaRenderer.removable(type)).append(");\n");
            }
            for (var field : type.getSppFieldList()) {
                if (!(field.getType() instanceof SppClass child) || !reachable.containsKey(child.getName()))
                    continue;
                String suffix = NameUtil.firstToLowerCase(field.getName(), false);
                if (field.getArrayDimension() == 1) {
                    java.append("        $sppRetirement.array(").append(model).append(".class, \"").append(field.getName()).append("\", ").append(model).append("::get").append(suffix).append(", ").append(model).append("::set").append(suffix).append(");\n");
                } else if (field.getArrayDimension() == 0) {
                    java.append("        $sppRetirement.child(").append(model).append(".class, ").append(model).append("::get").append(suffix).append(");\n");
                }
            }
        }
        for (var parameter : participants) {
            if (reachable.containsKey(parameter.getType().getName()) && parameter.getArrayDimension() <= 1)
                java.append(parameter.getArrayDimension() == 1 ? "        $sppRetirement.visitArray(" : "        $sppRetirement.visit(").append(parameter.getName()).append(");\n");
        }
        return java.toString();
    }

    public static void collectRetirementTypes(SppLocalVar value, Map<String, SppClass> reachable) {
        if (value.getArrayDimension() > 1 || !(value.getType() instanceof SppClass type) || type.getType() == null || reachable.putIfAbsent(type.getName(), type) != null)
            return;
        type.getSppFieldList().forEach(field -> RoleEmit.collectRetirementTypes(field, reachable));
    }

    public static String getCalculationMetadataImports(SppService self) {
        return RoleEmit.hasCalculationAssignments(self) ? "import com.servpp.service.runtime.CalculationAssignment;\n" + "import com.servpp.service.runtime.CalculationMetadataProvider;\n" : "";
    }

    public static String getCalculationMetadataInterface(SppService self) {
        return RoleEmit.hasCalculationAssignments(self) ? ", CalculationMetadataProvider" : "";
    }

    public static String getCalculationAssignmentsMethod(SppService self) {
        List<IOperationExpression> assignments = RoleEmit.calculationAssignmentExpressions(self);
        if (assignments.isEmpty()) {
            return "";
        }
        StringBuilder method = new StringBuilder();
        method.append("    @Override\n");
        method.append("    public java.util.List<CalculationAssignment> getCalculationAssignments() {\n");
        method.append("        return java.util.List.of(\n");
        for (int i = 0; i < assignments.size(); i++) {
            IOperationExpression expression = assignments.get(i);
            method.append("                new CalculationAssignment(\"").append(RoleEmit.escapeJava(self, RoleEmit.typedCalculationReference(self, (Reference) expression.getLeft()))).append("\", java.util.List.of(");
            List<String> sourcePaths = RoleEmit.sourceReferencePaths(self, expression);
            for (int sourceIndex = 0; sourceIndex < sourcePaths.size(); sourceIndex++) {
                if (sourceIndex > 0) {
                    method.append(", ");
                }
                method.append("\"").append(RoleEmit.escapeJava(self, sourcePaths.get(sourceIndex))).append("\"");
            }
            method.append("), \"").append(RoleEmit.escapeJava(self, RoleEmit.metadataExpression(self, expression.getRight()))).append("\")");
            if (i < assignments.size() - 1) {
                method.append(",");
            }
            method.append("\n");
        }
        method.append("        );\n");
        method.append("    }\n\n");
        return method.toString();
    }

    public static boolean hasCalculationAssignments(SppService self) {
        return !RoleEmit.calculationAssignmentExpressions(self).isEmpty();
    }

    public static List<IOperationExpression> calculationAssignmentExpressions(SppService self) {
        if (self.serviceType != IConstance.ServiceType.calculate || self.expressions == null) {
            return List.of();
        }
        return self.expressions.stream().filter(expression -> expression != null && expression.getOperation() instanceof IAssignOperation && expression.getLeft() instanceof Reference reference && (!self.businessImplementation || reference.getValue().contains("."))).toList();
    }

    public static List<String> sourceReferencePaths(SppService self, IOperationExpression expression) {
        LinkedHashSet<String> paths = new LinkedHashSet<>();
        if (expression.getOperation() instanceof IAssignOperation assignOperation && assignOperation.getAssocOperation() != null && !assignOperation.getAssocOperation().isBlank() && expression.getLeft() instanceof Reference leftReference) {
            paths.add(RoleEmit.typedCalculationReference(self, leftReference));
        }
        RoleEmit.collectSourceReferencePaths(self, expression.getRight(), paths);
        return List.copyOf(paths);
    }

    public static void collectSourceReferencePaths(SppService self, IExpression expression, LinkedHashSet<String> paths) {
        if (expression == null) {
            return;
        }
        if (expression instanceof Reference reference) {
            if (!(reference instanceof com.servpp.lang.models.app.expr.CalculationReference ref && ref.local && !ref.getValue().contains("."))) {
                paths.add(RoleEmit.typedCalculationReference(self, reference));
            }
            return;
        }
        if (expression instanceof IOperationExpression operationExpression) {
            RoleEmit.collectSourceReferencePaths(self, operationExpression.getLeft(), paths);
            RoleEmit.collectSourceReferencePaths(self, operationExpression.getRight(), paths);
        }
        if (expression instanceof com.servpp.lang.models.app.expr.CalculationFunction function) {
            function.getArguments().forEach(argument -> RoleEmit.collectSourceReferencePaths(self, argument, paths));
        }
        if (expression instanceof com.servpp.lang.models.app.expr.ConditionalExpression conditional) {
            RoleEmit.collectSourceReferencePaths(self, conditional.getCondition(), paths);
            RoleEmit.collectSourceReferencePaths(self, conditional.getWhenTrue(), paths);
            RoleEmit.collectSourceReferencePaths(self, conditional.getWhenFalse(), paths);
        }
    }

    public static String metadataExpression(SppService self, IExpression expression) {
        if (expression == null) {
            return "";
        }
        if (expression instanceof Reference reference) {
            return reference.getValue() == null ? "" : reference.getValue();
        }
        if (expression instanceof Literal literal) {
            return literal.getValue() == null ? "" : literal.getValue();
        }
        if (expression instanceof com.servpp.lang.models.app.expr.CalculationFunction function) {
            return function.getName() + "(" + function.getArguments().stream().map(self::metadataExpression).collect(Collectors.joining(", ")) + ")";
        }
        if (expression instanceof com.servpp.lang.models.app.expr.ConditionalExpression conditional) {
            return "(" + RoleEmit.metadataExpression(self, conditional.getCondition()) + " ? " + RoleEmit.metadataExpression(self, conditional.getWhenTrue()) + " : " + RoleEmit.metadataExpression(self, conditional.getWhenFalse()) + ")";
        }
        if (expression instanceof IOperationExpression operationExpression) {
            String operator = operationExpression.getOperation() == null ? "" : operationExpression.getOperation().getOperator();
            String left = RoleEmit.metadataExpression(self, operationExpression.getLeft());
            String right = RoleEmit.metadataExpression(self, operationExpression.getRight());
            if (operationExpression.getOperation() instanceof com.servpp.lang.general.app.BracketOperation brackets && left.isBlank()) {
                return operator + right + brackets.getRightBracket();
            }
            if (left.isBlank()) {
                return operator + right;
            }
            if (right.isBlank()) {
                return left + operator;
            }
            return left + " " + operator + " " + right;
        }
        return expression.getExpr();
    }

    public static String typedCalculationReference(SppService self, Reference reference) {
        if (reference instanceof com.servpp.lang.models.app.expr.CalculationReference ref && ref.local && ref.root != null && reference.getValue().contains(".")) {
            return ref.root.getType().getName() + reference.getValue().substring(reference.getValue().indexOf('.'));
        }
        return RoleEmit.typedReferencePath(self, reference.getValue());
    }

    public static String typedReferencePath(SppService self, String path) {
        if (path == null || path.isBlank() || self.serviceBody == null) {
            return path;
        }
        int dot = path.indexOf('.');
        if (dot <= 0) {
            return path;
        }
        String root = path.substring(0, dot);
        String suffix = path.substring(dot + 1);
        for (SppLocalVar localVar : self.serviceBody.getSppLocalVarList()) {
            if (root.equals(localVar.getName()) && localVar.getType() != null) {
                return localVar.getType().getName() + "." + suffix;
            }
        }
        return path;
    }

    public static String escapeJava(SppService self, String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    public static String getRoleBindingCompletionStatement(SppService self) {
        if (self.isCheckService() || self.roleBindings.isEmpty())
            return "";
        String model = self.getBasePackage() + "." + self.getDomainName() + ".model.";
        var definitions = self.roleBindings.stream().map(self::roleDefinition).collect(Collectors.joining(", "));
        var roots = self.serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getName).collect(Collectors.joining(", "));
        return "        com.servpp.service.runtime.MaterializedRolePerformers.bind(java.util.List.of(" + definitions + "), new Object[]{" + roots + "});";
    }
}
