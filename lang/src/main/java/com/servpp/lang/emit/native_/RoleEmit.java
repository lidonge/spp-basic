package com.servpp.lang.emit.native_;

import com.servpp.lang.general.IConstance;
import com.servpp.lang.general.NameUtil;
import com.servpp.lang.models.app.AppHeader;
import com.servpp.lang.models.app.ScopeItem;
import com.servpp.lang.models.app.SppExtendField;
import com.servpp.lang.models.app.StringCollation;
import com.servpp.lang.models.app.expr.ArrayExpression;
import com.servpp.lang.models.app.expr.EnumConstruction;
import com.servpp.lang.models.app.expr.IAssignOperation;
import com.servpp.lang.models.app.expr.IExpression;
import com.servpp.lang.models.app.expr.IJavaStatement;
import com.servpp.lang.models.app.expr.IOperationExpression;
import com.servpp.lang.models.app.expr.Literal;
import com.servpp.lang.models.app.expr.ParticipantConstruction;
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
 *
 * <p>Typed model access: every generated model class implements {@code com.servpp.service.ngr.SppModel} with accessors
 * emitted from its schema (property names, typed get/set/convert, shallow assign, deep copy, fresh instance), so the
 * runtime never reads or writes a model through reflection.
 */
public final class RoleEmit {
    private RoleEmit() { }

    public static String getLocalDelegateMetadataInterface(SppService self) {
        return (self.localServiceBinding == null ? "" : ", com.servpp.service.runtime.LocalServiceDelegateProvider")
                + (roleAttachStatement(self).isEmpty() ? "" : ", com.servpp.service.ngr.RoleAttaching");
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
        return "        com.servpp.service.runtime.LocalDomainServices.invoke(" + (self.localTxDelegate() ? "$sppTx, " : "") + "\"" + self.localServiceBinding.getTarget() + "\", new Object[]{" + arguments + "}, new Class<?>[]{" + participants.stream().map(participant -> participant.getType().getName() + ".class").collect(java.util.stream.Collectors.joining(",")) + "}, new String[][]{" + facts + "}, new String[][]{" + identities + "}, new boolean[]{" + existing + "}, " + (self.getServiceType() == IConstance.ServiceType.query) + ");";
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
        return "        com.servpp.service.runtime.RoleBoundArguments.invoke(" + (self.localTxDelegate() ? "$sppTx, " : "") + "\"" + self.localServiceBinding.getTarget() + "\", new Object[]{" + participants.stream().map(SppLocalVar::getName).collect(Collectors.joining(",")) + "}, new Class<?>[]{" + participants.stream().map(p -> p.getType().getName() + ".class").collect(Collectors.joining(",")) + "}, new com.servpp.service.runtime.RoleBoundArguments.Adapter[]{" + adapters + "}, " + (self.getServiceType() == IConstance.ServiceType.query) + ");";
    }

    public static String roleMapper(SppService self, SppRoleMapper mapper) {
        return "new " + self.getBasePackage() + "." + self.getDomainName() + ".model." + mapper.getName() + "()";
    }

    public static String roleSnapshotFacts(SppRoleMapper mapper) {
        return "java.util.List.of(" + mapper.getRole().getSppFieldList().stream().filter(SppField::isSnapshotStorageFact).map(field -> "\"" + field.getName() + "\"").collect(Collectors.joining(", ")) + ")";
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
            return "        com.servpp.service.runtime.ParticipantRoleQueries.play(" + parameter.getName() + ", new String[]{" + quantumFields + "}, " + alternatives + ");\n" + RepoEmit.memberReads(self, parameter);
        }).collect(Collectors.joining());
    }

    public static String getRoleHydrationStatement(SppService self) {
        String model = self.getBasePackage() + "." + self.getDomainName() + ".model.";
        String begin = self.queryFromPerformers ? "        com.servpp.service.runtime.ParticipantRoleQueries.begin(" + self.serviceBody.getLocalVar(0).getName() + ");\n" : "";
        return begin + RoleEmit.playQueryStatements(self) + self.roleHydrations.stream().map(hydration -> {
            var parameter = self.serviceBody.getLocalVar(hydration.participantIndex());
            var facts = hydration.binding().getParticipantFacts().get(0).stream().map(fact -> "\"" + fact + "\"").collect(Collectors.joining(","));
            return "        com.servpp.service.runtime.ParticipantRoleQueries.complete(" + parameter.getName() + ", new com.servpp.service.runtime.ParticipantRoleQueries.Step(\"" + hydration.binding().getTarget() + "\", " + model + hydration.performer().getName() + ".class, new String[]{" + facts + "}, " + RoleEmit.roleMapper(self, hydration.mapper()) + ", " + RoleEmit.roleSnapshotFacts(hydration.mapper()) + "));";
        }).collect(Collectors.joining("\n"));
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
        if (expression instanceof ArrayExpression array) {
            RoleEmit.collectSourceReferencePaths(self, array.source, paths);
            RoleEmit.collectSourceReferencePaths(self, array.condition, paths);
        }
        if (expression instanceof EnumConstruction enumeration) {
            RoleEmit.collectSourceReferencePaths(self, enumeration.getCode(), paths);
        }
        if (expression instanceof ParticipantConstruction construction) {
            construction.getElements().forEach(element -> RoleEmit.collectSourceReferencePaths(self, element, paths));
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
        if (expression instanceof ArrayExpression array) {
            String source = RoleEmit.metadataExpression(self, array.source);
            return array.member != null ? source + "." + array.member
                    : source + "[" + RoleEmit.metadataExpression(self, array.condition) + "]";
        }
        if (expression instanceof EnumConstruction enumeration) {
            return enumeration.getReturnType().getName() + "(" + RoleEmit.metadataExpression(self, enumeration.getCode()) + ")";
        }
        if (expression instanceof ParticipantConstruction construction) {
            String type = construction.getReturnType().getName();
            return "new " + type + (construction.isCollection()
                    ? "[] {" + construction.getElements().stream().map(self::metadataExpression).collect(Collectors.joining(", ")) + "}"
                    : "()");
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
        return roleBindStatement(self);
    }

    private static final String IMPLEMENTS_OLD =
            "{{#vendorExtensions.x-implements}}{{#-first}} implements {{{.}}}{{/-first}}{{^-first}}, {{{.}}}{{/-first}}{{/vendorExtensions.x-implements}} {";
    private static final String IMPLEMENTS_NEW =
            " implements com.servpp.service.ngr.SppModel{{#vendorExtensions.x-implements}}, {{{.}}}{{/vendorExtensions.x-implements}} {";

    private static final String NULLABLE =
            "{{#openApiNullable}}{{#isNullable}}JsonNullable<{{{datatypeWithEnum}}}>{{/isNullable}}{{^isNullable}}{{{datatypeWithEnum}}}{{/isNullable}}{{/openApiNullable}}{{^openApiNullable}}{{{datatypeWithEnum}}}{{/openApiNullable}}";

    private static final String GETTER = "get{{#lambda.titlecase}}{{baseName}}{{/lambda.titlecase}}";
    private static final String SETTER = "set{{#lambda.titlecase}}{{baseName}}{{/lambda.titlecase}}";

    /** The pojo template of the native target with the typed model access block (see class comment). */
    public static String modelAccessTemplate(String pojo) {
        return modelAccessTemplate(pojo, false);
    }

    /**
     * As above; {@code referenceCycles}: some model of the project lies on a reference cycle of its participant facts
     * ({@code SppClass.onReferenceCycle}). Only then does the template carry the branch that gives such a model an
     * identity-preserving copy, and the marker by which a model that can reach such a cycle has its cycles cut in a
     * reply or refused in storage ({@code SppModel.ReachesCycle}); a project without one gets the template unchanged.
     */
    public static String modelAccessTemplate(String pojo, boolean referenceCycles) {
        if (!pojo.contains(IMPLEMENTS_OLD)) throw new IllegalStateException("MODEL_TEMPLATE_UNEXPECTED: class declaration");
        pojo = pojo.replace(IMPLEMENTS_OLD, referenceCycles ? IMPLEMENTS_NEW.replace("SppModel{{", "SppModel"
                + "{{#vendorExtensions.x-spp-reaches-cycle}}, com.servpp.service.ngr.SppModel.ReachesCycle"
                + "{{/vendorExtensions.x-spp-reaches-cycle}}{{") : IMPLEMENTS_NEW);
        int end = pojo.lastIndexOf('}');
        if (end < 0) throw new IllegalStateException("MODEL_TEMPLATE_UNEXPECTED: no class end");
        String block = """

  // ---- generated typed model access (com.servpp.service.ngr.SppModel) ----
  private static final String[] $SPP_PROPERTIES = { {{#allVars}}"{{baseName}}"{{^-last}}, {{/-last}}{{/allVars}} };

  @Override
  public String[] sppProperties() { return $SPP_PROPERTIES; }
  {{#vendorExtensions.x-spp-zero-fields}}

  @com.fasterxml.jackson.annotation.JsonCreator
  public static {{classname}} $sppInput() {
    return com.servpp.service.numeric.NumericDefaults.fillNumbers(new {{classname}}());
  }
  {{/vendorExtensions.x-spp-zero-fields}}
  {{#vendorExtensions.x-spp-nullable-fields}}

  @Override
  public boolean sppNullableNumeric(String property) {
    switch (property) {
    {{#allVars}}
    {{#vendorExtensions.x-spp-nullable-number}}
      case "{{baseName}}": return true;
    {{/vendorExtensions.x-spp-nullable-number}}
    {{/allVars}}
      default: return false;
    }
  }
  {{/vendorExtensions.x-spp-nullable-fields}}

  @Override
  public Object sppGet(String property) {
    switch (property) {
    {{#allVars}}
      case "{{baseName}}": return @GETTER@();
    {{/allVars}}
      default: throw new IllegalArgumentException("MODEL_PROPERTY_UNKNOWN: {{classname}}." + property);
    }
  }

  @Override
  public void sppEach(java.util.function.BiConsumer<String, Object> visitor) {
    {{#allVars}}
    visitor.accept("{{baseName}}", @GETTER@());
    {{/allVars}}
  }

  @Override
  @SuppressWarnings("unchecked")
  public void sppSet(String property, Object value) {
    switch (property) {
    {{#allVars}}
      case "{{baseName}}": @SETTER@((@NULLABLE@) value); return;
    {{/allVars}}
      default: throw new IllegalArgumentException("MODEL_PROPERTY_UNKNOWN: {{classname}}." + property);
    }
  }

  @Override
  public void sppSetNumber(String property, java.math.BigDecimal value) {
    switch (property) {
    {{#allVars}}
    {{#isNumeric}}
      case "{{baseName}}": @SETTER@(com.servpp.service.ngr.ModelFacts.numberAs(value, {{{datatypeWithEnum}}}.class)); return;
    {{/isNumeric}}
    {{/allVars}}
      default: throw new IllegalArgumentException("MODEL_PROPERTY_NOT_NUMERIC: {{classname}}." + property);
    }
  }

  @Override
  public Class<?> sppType(String property) {
    switch (property) {
    {{#allVars}}
      case "{{baseName}}": return {{#isArray}}java.util.List.class{{/isArray}}{{#isMap}}java.util.Map.class{{/isMap}}{{^isContainer}}{{{datatypeWithEnum}}}.class{{/isContainer}};
    {{/allVars}}
      default: throw new IllegalArgumentException("MODEL_PROPERTY_UNKNOWN: {{classname}}." + property);
    }
  }

  @Override
  public Object sppNewFact(String property) {
    switch (property) {
    {{#allVars}}
    {{#isModel}}
      case "{{baseName}}": return new {{{datatypeWithEnum}}}();
    {{/isModel}}
    {{/allVars}}
      default: return null;
    }
  }

  @Override
  public Object sppConvert(String property, Object value, com.fasterxml.jackson.databind.ObjectMapper mapper) {
    switch (property) {
    {{#allVars}}
      case "{{baseName}}": return mapper.convertValue(value, new com.fasterxml.jackson.core.type.TypeReference<@NULLABLE@>() { });
    {{/allVars}}
      default: throw new IllegalArgumentException("MODEL_PROPERTY_UNKNOWN: {{classname}}." + property);
    }
  }

  @Override
  public {{classname}} sppNew() { return new {{classname}}(); }

  @Override
  public void sppAssign(com.servpp.service.ngr.SppModel target) {
    {{classname}} to = ({{classname}}) target;
    {{#allVars}}
    to.@SETTER@(@GETTER@());
    {{/allVars}}
  }

  @Override
  public {{classname}} sppCopy() {
@CYCLE_START@    {{classname}} copy = new {{classname}}();
    {{#allVars}}
    copy.@SETTER@(com.servpp.service.ngr.ModelFacts.copy(@GETTER@()));
    {{/allVars}}
    return copy;
@CYCLE_END@  }
""".replace("@CYCLE_START@", referenceCycles ? """
    {{#vendorExtensions.x-spp-reference-cycle}}
    return com.servpp.service.ngr.ModelFacts.copyGraph(this);
    {{/vendorExtensions.x-spp-reference-cycle}}
    {{^vendorExtensions.x-spp-reference-cycle}}
""" : "").replace("@CYCLE_END@", referenceCycles ? "    {{/vendorExtensions.x-spp-reference-cycle}}\n" : "")
                .replace("@GETTER@", GETTER).replace("@SETTER@", SETTER).replace("@NULLABLE@", NULLABLE);
        return pojo.substring(0, end) + block + pojo.substring(end);
    }

    /**
     * The per-request role attach code of the service: a typed walk over exactly the request paths whose declared role
     * type has several takes with all performer sidecars declared on the request (declared-type pruning at generation
     * time). For each such role value the emitted code clears its identity context when a take's sidecars are
     * supplied and attaches the performers of the take selected by which sidecars are present (a statically expanded
     * selection table). Emitted from the domain's take mappings and the request schema; the runtime reads no catalog
     * and walks no metadata.
     */
    public static String roleAttachMethod(com.servpp.lang.models.SppService service) {
        String body = new RoleAttach(service).body();
        if (body.isEmpty()) return "";
        String request = service.getName() + service.getRequestSuffix();
        return "    public void sppAttachRoles(Object request) { if (request instanceof " + request + " arg) $sppAttachRoles(arg); }\n"
                + "    static void $sppAttachRoles(" + request + " arg) {\n"
                + "        if (arg == null) return;\n" + body + "    }\n";
    }

    public static String roleAttachStatement(com.servpp.lang.models.SppService service) {
        if (service.getRequestSuffix() == null || service.getRequestSuffix().isEmpty()) return "";
        return new RoleAttach(service).body().isEmpty() ? "" : "        $sppAttachRoles(arg);";
    }

    /** Generation-time walk of the request schema; mirrors the request class built by the OpenAPI generator. */
    private static final class RoleAttach {
        private record Prop(String name, com.servpp.lang.models.SppClass type, boolean list) { }
        private final java.util.List<Prop> root = new java.util.ArrayList<>();
        private final java.util.Map<String, java.util.List<java.util.List<String>>> plans = new java.util.LinkedHashMap<>();
        private final StringBuilder out = new StringBuilder();
        private int counter;
        private boolean visited;

        RoleAttach(com.servpp.lang.models.SppService service) {
            var domain = service.getDeclaringDomain();
            var takes = new java.util.ArrayList<com.servpp.lang.models.SppRoleMapper>();
            var performersByRole = new java.util.LinkedHashMap<String, java.util.List<com.servpp.lang.models.SppClass>>();
            for (var unit : domain.getMapsOfClass().values())
                if (unit instanceof com.servpp.lang.models.SppRoleMapper mapper && mapper.getRole() != null
                        && mapper.getEntities() != null && !mapper.getEntities().isEmpty()) {
                    takes.add(mapper);
                    var known = performersByRole.computeIfAbsent(mapper.getRole().getName(), ignored -> new java.util.ArrayList<>());
                    for (var entity : mapper.getEntities())
                        if (entity != null && entity.getName() != null && !entity.getName().isBlank()
                                && known.stream().noneMatch(k -> k.getName().equals(entity.getName()))) known.add(entity);
                }
            var perRole = new java.util.LinkedHashMap<String, Integer>();
            for (var mapper : takes) perRole.merge(mapper.getRole().getName(), 1, Integer::sum);
            for (var mapper : takes) {
                if (perRole.get(mapper.getRole().getName()) < 2) continue;
                var performers = new java.util.ArrayList<String>();
                for (var entity : mapper.getEntities()) if (entity != null && entity.getName() != null && !entity.getName().isBlank()) performers.add(entity.getName());
                if (!performers.isEmpty()) plans.computeIfAbsent(mapper.getRole().getName(), ignored -> new java.util.ArrayList<>()).add(performers);
            }
            if (service.getRequestSuffix() == null || service.getRequestSuffix().isEmpty() || plans.isEmpty()) return;
            for (var variable : service.getServiceBody().getSppLocalVarList()) {
                root.add(new Prop(variable.getParticipantWireName(), variable.getType() instanceof com.servpp.lang.models.SppClass c ? c : null,
                        variable.getArrayDimension() != 0));
                if (variable.getType() instanceof com.servpp.lang.models.SppClass roleClass && !performersByRole.isEmpty())
                    sidecars(variable.getParticipantWireName(), roleClass, 0, new java.util.LinkedHashSet<>(), performersByRole); // as OpenApiGenerator: from dimension 0
            }
        }

        /** The performer sidecar properties of the request, in the order the OpenAPI generator adds them. */
        private void sidecars(String rolePath, com.servpp.lang.models.SppClass roleClass, int dimension, java.util.Set<String> visiting,
                              java.util.Map<String, java.util.List<com.servpp.lang.models.SppClass>> performersByRole) {
            for (var performer : performersByRole.getOrDefault(roleClass.getName(), java.util.List.of())) {
                String name = rolePath + capitalize(lowerFirst(performer.getName()));
                if (root.stream().noneMatch(p -> p.name().equals(name))) root.add(new Prop(name, performer, dimension != 0));
            }
            if (!visiting.add(roleClass.getName())) return;
            for (var field : roleClass.getSppFieldList())
                if (field.getType() instanceof com.servpp.lang.models.SppClass nested)
                    sidecars(rolePath + capitalize(field.getName()), nested, dimension + field.getArrayDimension(), visiting, performersByRole);
            visiting.remove(roleClass.getName());
        }

        String body() {
            if (root.isEmpty()) return "";
            var code = new StringBuilder();
            for (var prop : root) code.append(property("arg." + getter(prop.name()) + "()", prop.name(), prop.type(), prop.list(), new java.util.LinkedHashSet<>(), 2));
            if (code.isEmpty()) return "";
            return (visited ? "        java.util.Set<Object> $sppSeen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());\n"
                    + "        $sppSeen.add(arg);\n" : "") + code;
        }

        private String property(String read, String path, com.servpp.lang.models.SppClass type, boolean list, java.util.Set<String> visiting, int depth) {
            if (type == null || type.getName() == null) return "";
            String pad = "    ".repeat(depth);
            if (!list) {
                String v = "$sppV" + counter++;
                String inner = value(v, path, type, null, visiting, depth + 2);
                return inner.isEmpty() ? "" : pad + "{\n" + pad + "    var " + v + " = " + read + ";\n" + pad + "    if (" + v + " != null) {\n" + inner + pad + "    }\n" + pad + "}\n";
            }
            String items = "$sppL" + counter++, item = "$sppE" + counter++, index = "$sppI" + counter++;
            String inner = value(item, path, type, index, visiting, depth + 3);
            if (inner.isEmpty()) return "";
            return pad + "{\n" + pad + "    var " + items + " = " + read + ";\n" + pad + "    if (" + items + " != null) {\n"
                    + pad + "        int " + index + " = 0;\n" + pad + "        for (var " + item + " : " + items + ") {\n"
                    + pad + "            if (" + item + " != null) {\n" + inner + pad + "            }\n"
                    + pad + "            " + index + "++;\n" + pad + "        }\n" + pad + "    }\n" + pad + "}\n";
        }

        private String value(String v, String path, com.servpp.lang.models.SppClass type, String index, java.util.Set<String> visiting, int depth) {
            String binding = binding(v, path, type.getName(), index, depth);
            String nested = "";
            if (visiting.add(type.getName())) {
                var code = new StringBuilder();
                for (var field : type.getSppFieldList()) {
                    if (field.isSyntheticRolePerformer() || !(field.getType() instanceof com.servpp.lang.models.SppClass nestedType)) continue;
                    code.append(property(v + "." + getter(field.getName()) + "()", path + capitalize(field.getName()), nestedType,
                            field.getArrayDimension() != 0, visiting, depth + 1));
                }
                visiting.remove(type.getName());
                if (!code.isEmpty()) {
                    visited = true;
                    String pad = "    ".repeat(depth);
                    nested = pad + "if ($sppSeen.add(" + v + ")) {\n" + code + pad + "}\n";
                }
            }
            return binding + nested;
        }

        /** The declared request property named {@code name} up to the case of its first letter (bean getter naming). */
        private String declared(String name) {
            for (var prop : root)
                if (prop.name().length() == name.length() && !name.isEmpty()
                        && Character.toUpperCase(prop.name().charAt(0)) == Character.toUpperCase(name.charAt(0))
                        && prop.name().regionMatches(1, name, 1, name.length() - 1)) return prop.name();
            return null;
        }

        private String binding(String v, String path, String roleType, String index, int depth) {
            var rolePlans = plans.getOrDefault(roleType, java.util.List.of());
            if (rolePlans.isEmpty()) return "";
            var bindable = rolePlans.stream().filter(plan -> plan.stream().allMatch(actor -> declared(path + actor) != null)).toList();
            if (bindable.isEmpty()) return "";
            String pad = "    ".repeat(depth);
            var code = new StringBuilder();
            // A take whose sidecar containers are all supplied resets the role's identity context.
            var clear = new java.util.ArrayList<String>();
            for (var plan : bindable)
                clear.add(String.join(" && ", plan.stream().map(actor -> "arg." + getter(declared(path + actor)) + "() != null").toList()));
            code.append(pad).append("if (").append(clear.stream().map(c -> "(" + c + ")").collect(java.util.stream.Collectors.joining(" || ")))
                    .append(") com.servpp.service.runtime.RoleIdentityContext.clear(").append(v).append(");\n");
            var actors = new java.util.ArrayList<String>();
            for (var plan : rolePlans) for (String actor : plan) if (!actors.contains(actor) && declared(path + actor) != null) actors.add(actor);
            String mask = "$sppM" + counter++;
            var reads = new java.util.ArrayList<String>();
            for (int i = 0; i < actors.size(); i++) {
                String read = "arg." + getter(declared(path + actors.get(i))) + "()";
                if (index != null) read = "com.servpp.service.ngr.ModelFacts.at(" + read + ", " + index + ")";
                code.append(pad).append("Object ").append(mask).append("p").append(i).append(" = ").append(read).append(";\n");
                reads.add("(" + mask + "p" + i + " != null ? " + (1 << i) + " : 0)");
            }
            code.append(pad).append("switch (").append(String.join(" | ", reads)).append(") {\n");
            for (int set = 1; set < (1 << actors.size()); set++) {
                var present = new java.util.LinkedHashSet<String>();
                for (int i = 0; i < actors.size(); i++) if ((set & (1 << i)) != 0) present.add(actors.get(i));
                var matching = bindable.stream().filter(plan -> new java.util.LinkedHashSet<>(plan).equals(present)).toList();
                java.util.List<String> selected = matching.size() == 1 ? matching.get(0) : matching.isEmpty() ? joint(bindable, present) : null;
                code.append(pad).append("    case ").append(set).append(": ");
                if (selected == null) {
                    code.append("throw new IllegalStateException(\"ROLE_PERFORMER_VARIANT_INVALID: ").append(roleType).append("\");\n");
                    continue;
                }
                code.append("com.servpp.service.runtime.RoleIdentityContext.attachPerformers(").append(v).append(", \"").append(roleType).append("\"");
                for (String actor : selected) code.append(", ").append(mask).append("p").append(actors.indexOf(actor));
                code.append("); break;\n");
            }
            code.append(pad).append("    default: break;\n").append(pad).append("}\n");
            return code.toString();
        }

        /** Takes whose sidecars are supplied together are joint when the present performers are a union of whole takes. */
        private static java.util.List<String> joint(java.util.List<java.util.List<String>> bindable, java.util.Set<String> present) {
            var covered = new java.util.LinkedHashSet<String>();
            for (var plan : bindable) if (present.containsAll(plan)) covered.addAll(plan);
            return covered.equals(present) ? new java.util.ArrayList<>(present) : null;
        }

        private static String getter(String property) { return "get" + capitalize(property); }
    }

    /**
     * The bind step of a service: a typed walk from the service's participants to every value whose declared type is
     * the role of a take mapping of the domain, calling the generated {@code bind} of each mapping. Only types that can
     * reach such a role are entered (declared-type pruning); one walk method per type keeps recursive models exact.
     */
    public static String roleBindMembers(com.servpp.lang.models.SppService service) {
        var walk = new RoleBind(service);
        return walk.statement().isEmpty() ? "" : walk.members();
    }

    public static String roleBindStatement(com.servpp.lang.models.SppService service) {
        return new RoleBind(service).statement();
    }

    /** A stored row becomes a role participant when its facts and positions have been hydrated. */
    static String bindLoadedMember(com.servpp.lang.models.SppService service, com.servpp.lang.models.SppClass member) {
        var walk = new RoleBind(service);
        return walk.reaching.containsKey(member.getName())
                ? RoleBind.method(member) + "($m, java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>())); "
                : "";
    }

    private static final class RoleBind {
        private final com.servpp.lang.models.SppService service;
        private final String model;
        private final java.util.Map<String, java.util.List<com.servpp.lang.models.SppRoleMapper>> mappersByRole = new java.util.LinkedHashMap<>();
        private final java.util.Map<String, com.servpp.lang.models.SppClass> reaching = new java.util.LinkedHashMap<>();

        RoleBind(com.servpp.lang.models.SppService service) {
            this.service = service;
            this.model = service.getBasePackage() + "." + service.getDomainName() + ".model.";
            if (service.isCheckService()) return;
            for (var mapper : service.getRoleBindings())
                if (mapper.getRole() != null && mapper.getEntities() != null && !mapper.getEntities().isEmpty())
                    mappersByRole.computeIfAbsent(mapper.getRole().getName(), ignored -> new java.util.ArrayList<>()).add(mapper);
            if (mappersByRole.isEmpty()) return;
            var types = new java.util.LinkedHashMap<String, com.servpp.lang.models.SppClass>();
            for (var variable : service.getServiceBody().getSppLocalVarList())
                if (variable.getType() instanceof com.servpp.lang.models.SppClass type) collect(type, types);
            boolean changed = true;
            while (changed) {
                changed = false;
                for (var type : types.values()) {
                    if (reaching.containsKey(type.getName())) continue;
                    boolean reaches = mappersByRole.containsKey(type.getName());
                    for (var field : fields(type)) if (reaching.containsKey(((com.servpp.lang.models.SppClass) field.getType()).getName())) reaches = true;
                    if (reaches) { reaching.put(type.getName(), type); changed = true; }
                }
            }
        }

        private boolean local(com.servpp.lang.models.SppClass type) {
            return type.getName() != null && (type.getDomainName() == null || type.getDomainName().equals(service.getDomainName()));
        }

        private java.util.List<com.servpp.lang.models.SppField> fields(com.servpp.lang.models.SppClass type) {
            var result = new java.util.ArrayList<com.servpp.lang.models.SppField>();
            for (var field : type.getSppFieldList())
                if (!field.isSyntheticRolePerformer() && field.getType() instanceof com.servpp.lang.models.SppClass nested && local(nested)) result.add(field);
            return result;
        }

        private void collect(com.servpp.lang.models.SppClass type, java.util.Map<String, com.servpp.lang.models.SppClass> types) {
            if (!local(type) || types.containsKey(type.getName())) return;
            types.put(type.getName(), type);
            for (var field : fields(type)) collect((com.servpp.lang.models.SppClass) field.getType(), types);
        }

        String statement() {
            if (reaching.isEmpty()) return "";
            var code = new StringBuilder("        {\n            java.util.Set<Object> $sppBound = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());\n");
            for (var variable : service.getServiceBody().getSppLocalVarList()) {
                if (!(variable.getType() instanceof com.servpp.lang.models.SppClass type) || !reaching.containsKey(type.getName()) || !local(type)) continue;
                if (variable.getArrayDimension() != 0)
                    code.append("            if (").append(variable.getName()).append(" != null && $sppBound.add(").append(variable.getName()).append(")) for (var $sppItem : ")
                        .append(variable.getName()).append(") ").append(method(type)).append("($sppItem, $sppBound);\n");
                else code.append("            ").append(method(type)).append("(").append(variable.getName()).append(", $sppBound);\n");
            }
            return code.append("        }").toString();
        }

        String members() {
            var code = new StringBuilder();
            for (var mappers : mappersByRole.values())
                for (var mapper : mappers)
                    if (reaching.containsKey(mapper.getRole().getName()))
                        code.append("    private static final ").append(model).append(mapper.getName()).append(" ").append(constant(mapper))
                            .append(" = new ").append(model).append(mapper.getName()).append("();\n");
            for (var type : reaching.values()) {
                code.append("    private static void ").append(method(type)).append("(").append(model).append(type.getName())
                    .append(" v, java.util.Set<Object> seen) {\n        if (v == null || !seen.add(v)) return;\n");
                for (var mapper : mappersByRole.getOrDefault(type.getName(), java.util.List.of()))
                    code.append("        ").append(constant(mapper)).append(".bind(v);\n");
                for (var field : fields(type)) {
                    var nested = (com.servpp.lang.models.SppClass) field.getType();
                    if (!reaching.containsKey(nested.getName())) continue;
                    String read = "v.get" + capitalize(field.getName()) + "()";
                    if (field.memberStorage() != null)
                        read = "com.servpp.service.repository.JdbcMembers.accessed(" + read + ")";
                    if (field.getArrayDimension() != 0)
                        code.append("        { var items = ").append(read).append("; if (items != null && seen.add(items)) for (var item : items) ")
                            .append(method(nested)).append("(item, seen); }\n");
                    else code.append("        ").append(method(nested)).append("(").append(read).append(", seen);\n");
                }
                code.append("    }\n");
            }
            return code.toString();
        }

        private static String constant(com.servpp.lang.models.SppRoleMapper mapper) { return "$sppTake" + mapper.getName(); }
        private static String method(com.servpp.lang.models.SppClass type) { return "$sppBind" + type.getName(); }
    }

    /**
     * The take selection and materialization of a generated role mapper ({@code RoleMapping.active/materialize/bind}):
     * the alternatives of the role are expanded at generation time into a table from the observed performer types to
     * the outcome, and the performer entities are found or created by typed {@code instanceof}/constructor code.
     */
    public static String mapperMembers(com.servpp.lang.models.SppRoleMapper mapper) {
        String role = mapper.getRole().getName();
        var entities = new java.util.ArrayList<String>();
        for (var entity : mapper.getEntities()) if (entity != null && entity.getName() != null && !entities.contains(entity.getName())) entities.add(entity.getName());
        var branches = new java.util.ArrayList<java.util.LinkedHashSet<String>>();
        for (var branch : mapper.getAlternatives()) {
            var names = new java.util.LinkedHashSet<String>();
            for (var actor : branch) names.add(actor.getName());
            branches.add(names);
        }
        var code = new StringBuilder();
        code.append("    private static java.util.List<Object> $sppActors(").append(role).append(" role) {\n")
            .append("        java.util.List<Object> actors = new java.util.ArrayList<>(com.servpp.service.runtime.RoleIdentityContext.performers(role, \"")
            .append(role).append("\").orElse(java.util.List.of()));\n")
            .append("        role.sppEach((name, value) -> { if (value != null) actors.add(value); });\n")
            .append("        return actors;\n    }\n");
        // active: which branch the observed performer types select
        code.append("    @Override public boolean active(").append(role).append(" role, boolean requireSelection) {\n");
        if (branches.size() < 2) code.append("        return true;\n");
        else {
            var common = new java.util.LinkedHashSet<>(branches.get(0));
            var possible = new java.util.LinkedHashSet<String>();
            for (var branch : branches) { common.retainAll(branch); possible.addAll(branch); }
            var observable = new java.util.ArrayList<String>();
            for (String type : possible) if (!common.contains(type)) observable.add(type);
            code.append("        int observed = 0;\n        for (Object actor : $sppActors(role)) {\n");
            for (int i = 0; i < observable.size(); i++)
                code.append("            if (actor instanceof ").append(observable.get(i)).append(") observed |= ").append(1 << i).append(";\n");
            code.append("        }\n        switch (observed) {\n");
            var own = new java.util.LinkedHashSet<>(entities);
            own.removeAll(common);
            for (int mask = 0; mask < (1 << observable.size()); mask++) {
                var seen = new java.util.LinkedHashSet<String>();
                for (int i = 0; i < observable.size(); i++) if ((mask & (1 << i)) != 0) seen.add(observable.get(i));
                var matching = new java.util.ArrayList<java.util.LinkedHashSet<String>>();
                for (var branch : branches) {
                    var distinct = new java.util.LinkedHashSet<>(branch); distinct.removeAll(common);
                    if (distinct.equals(seen)) matching.add(branch);
                }
                String outcome;
                if (matching.size() > 1) outcome = "throw new IllegalStateException(\"ROLE_PERFORMER_VARIANT_AMBIGUOUS: " + role + "\");";
                else if (matching.size() == 1) outcome = "return " + matching.get(0).equals(new java.util.LinkedHashSet<>(entities)) + ";";
                else {
                    String joint = null;
                    if (!seen.isEmpty()) {
                        var covered = new java.util.LinkedHashSet<String>();
                        for (var branch : branches) {
                            var distinct = new java.util.LinkedHashSet<>(branch); distinct.removeAll(common);
                            if (seen.containsAll(distinct)) covered.addAll(distinct);
                        }
                        if (covered.equals(seen)) joint = "return " + seen.containsAll(own) + ";";
                    }
                    if (joint != null) outcome = joint;
                    else if (seen.isEmpty()) outcome = "if (requireSelection) throw new IllegalStateException(\"ROLE_PERFORMER_VARIANT_INVALID: " + role + "\"); return false;";
                    else outcome = "throw new IllegalStateException(\"ROLE_PERFORMER_VARIANT_INVALID: " + role + "\");";
                }
                code.append("            case ").append(mask).append(": ").append(outcome).append("\n");
            }
            code.append("            default: throw new IllegalStateException(\"ROLE_PERFORMER_VARIANT_INVALID: ").append(role).append("\");\n        }\n");
        }
        code.append("    }\n");
        // materialize: bound or new performers, written from the role facts and attached
        code.append("    @Override public java.util.Map<String, Object> materialize(").append(role).append(" role) {\n")
            .append("        if (!active(role, false)) throw new IllegalStateException(\"ROLE_PERFORMER_VARIANT_REQUIRED: ").append(role).append("\");\n")
            .append("        java.util.List<Object> previous = $sppActors(role);\n");
        for (int i = 0; i < entities.size(); i++) code.append("        Object e").append(i).append(" = null;\n");
        code.append("        for (Object actor : previous) {\n");
        for (int i = 0; i < entities.size(); i++)
            code.append("            if (e").append(i).append(" == null && actor instanceof ").append(entities.get(i)).append(") e").append(i).append(" = actor;\n");
        code.append("        }\n        java.util.Map<String, Object> entities = new java.util.LinkedHashMap<>();\n");
        for (int i = 0; i < entities.size(); i++)
            code.append("        entities.put(\"").append(entities.get(i)).append("\", e").append(i).append(" != null ? e").append(i).append(" : new ").append(entities.get(i)).append("());\n");
        code.append("        roleToEntity(role, entities);\n")
            .append("        com.servpp.service.runtime.RoleIdentityContext.attachPerformers(role, \"").append(role).append("\", entities.values().toArray());\n")
            .append("        return entities;\n    }\n");
        // bind: a role never found and never filled carries no facts and is not materialized
        code.append("    @Override public void bind(").append(role).append(" role) {\n")
            .append("        if (!active(role, false)) return;\n")
            .append("        if (!com.servpp.service.runtime.ParticipantIdentity.isIdentified(role)) {\n")
            .append("            boolean[] blank = {true};\n");
        if (mapper.getRole().getSppFieldList().stream().anyMatch(f -> f.memberStorage() != null)) {
            // Only inspect a stored array for emptiness if no other fact answers the question.
            code.append("            role.sppEach((name, value) -> { if (blank[0] && value != null && !(value instanceof com.servpp.service.repository.JdbcMembers<?>) && !(value instanceof Iterable<?> items && !items.iterator().hasNext())) blank[0] = false; });\n")
                .append("            if (blank[0]) role.sppEach((name, value) -> { if (blank[0] && value instanceof com.servpp.service.repository.JdbcMembers<?> items && !items.isEmpty()) blank[0] = false; });\n");
        } else {
            code.append("            role.sppEach((name, value) -> { if (value != null && !(value instanceof Iterable<?> items && !items.iterator().hasNext())) blank[0] = false; });\n");
        }
        code.append("            if (blank[0]) return;\n        }\n");
        code.append("        materialize(role);\n    }\n");
        return code.toString();
    }

    private static String capitalize(String value) {
        return value == null || value.isEmpty() ? "" : Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }

    private static String lowerFirst(String value) {
        return value == null || value.isEmpty() ? "" : Character.toLowerCase(value.charAt(0)) + value.substring(1);
    }
}
