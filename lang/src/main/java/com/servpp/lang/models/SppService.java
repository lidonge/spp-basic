package com.servpp.lang.models;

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

/**
 * @author lidong@date 2023-11-02@version 1.0
 */
public class SppService extends SppClass{
    private boolean systemIdempotencyEnabled = true;
    private boolean systemDuplicateGuardEnabled = true;
    private boolean systemPartialUpdateEnabled = true;
    public void setSystemPartialUpdateEnabled(boolean enabled) { systemPartialUpdateEnabled = enabled; }
    public void setSystemRequestServices(boolean idempotency, boolean duplicateGuard) {
        systemIdempotencyEnabled = idempotency;
        systemDuplicateGuardEnabled = duplicateGuard;
    }
    private List<com.servpp.lang.models.app.TechnicalServices.Binding> technicalBindings = List.of();
    private boolean updateFieldFence;
    /** True for an unbound update service of a domain that has interceptors: it must not see an outer service's field plan. */
    public void setUpdateFieldFence(boolean fence) { updateFieldFence = fence; }
    public void setTechnicalBindings(List<com.servpp.lang.models.app.TechnicalServices.Binding> bindings) { technicalBindings = bindings; }
    public List<com.servpp.lang.models.app.TechnicalServices.Binding> getTechnicalBindings() { return technicalBindings; }
    private boolean implicitParticipantCrud;
    public boolean isImplicitParticipantCrud() { return implicitParticipantCrud; }
    public void setImplicitParticipantCrud(boolean value) { implicitParticipantCrud = value; }
    private SppClass implicitCrudTarget;
    public SppClass getImplicitCrudTarget() { return implicitCrudTarget; }
    public void setImplicitCrudTarget(SppClass value) { implicitCrudTarget = value; }
    private Map<String, SppConstant> businessConstants = Map.of();
    public void setBusinessConstants(Map<String, SppConstant> constants) { businessConstants = constants; }
    public SppConstant getBusinessConstant(String name) { return businessConstants.get(name); }
    private SppDomain declaringDomain;
    public void setDeclaringDomain(SppDomain domain) { declaringDomain = domain; }
    public SppDomain getDeclaringDomain() { return declaringDomain; }

    private final List<com.servpp.lang.models.app.ServiceScheduleBindings.Invocation> scheduleInvocations = new ArrayList<>();
    private boolean continuousSchedule;
    public void setContinuousSchedule(boolean value) { continuousSchedule = value; }
    public void addScheduleInvocation(com.servpp.lang.models.app.ServiceScheduleBindings.Invocation invocation) {
        if (!scheduleInvocations.contains(invocation)) scheduleInvocations.add(invocation);
    }

    List<com.servpp.lang.models.app.ServiceScheduleBindings.Invocation> scheduleInvocations() {
        return List.copyOf(scheduleInvocations);
    }

    public String getScheduleInterface() {
        return scheduleInvocations.isEmpty() ? "" : ", com.servpp.service.runtime.ScheduledServices";
    }

    public String getDirectScheduleStatement() {
        return scheduleInvocations.isEmpty() ? "" : "        com.servpp.service.runtime.ScheduledServices.afterDirect(this, new Object[]{"
                + getParameterNamesJava() + "});";
    }

    public String getScheduleMethods() {
        var java = new StringBuilder();
        if (continuousSchedule) java.append("    public Simple").append(getName()).append("() {\n")
                .append("        throw new IllegalStateException(\"SCHEDULE_CONTINUOUS_UNSUPPORTED: ")
                .append(getFuncName()).append("\");\n    }\n");
        if (scheduleInvocations.isEmpty()) return java.toString();
        java.append("    @Override public void runScheduledServices(com.servpp.service.transaction.DefaultTransactionManager manager, Object[] arguments) {\n");
        for (var invocation : scheduleInvocations) {
            var target = invocation.target();
            String handler = target.getBasePackage() + "." + target.getDomainName() + ".handler." + target.getName();
            var formals = target.getServiceBody().getSppLocalVarList();
            var actuals = getServiceBody().getSppLocalVarList();
            var values = new ArrayList<String>();
            var typed = new ArrayList<String>();
            var results = new java.util.LinkedHashMap<String, String>();
            if (invocation.explicit()) java.append("        {\n");
            for (int i = 0; i < formals.size(); i++) {
                var formal = formals.get(i);
                String type = formal.getServiceJavaType();
                String value;
                var binding = invocation.bindings().get(i);
                if (!(binding instanceof com.servpp.lang.models.app.ServiceScheduleBindings.Trigger)
                        && formal.getType().getBasePackage() != null) {
                    type = formal.getType().getPackageName() + "." + type;
                }
                switch (binding) {
                    case com.servpp.lang.models.app.ServiceScheduleBindings.Trigger trigger ->
                            value = "arguments[" + trigger.index() + "]";
                    case com.servpp.lang.models.app.ServiceScheduleBindings.Resident resident -> {
                        String key = "null";
                        if (resident.ownerIndex() >= 0) {
                            var owner = actuals.get(resident.ownerIndex());
                            key = "((" + owner.getServiceJavaType() + ") arguments[" + resident.ownerIndex()
                                    + "]).get" + NameUtil.firstToLowerCase(resident.key(), false) + "()";
                        }
                        value = "com.servpp.service.runtime.ScheduledServices.resident(\"" + getDomainName()
                                + "\", \"" + resident.group() + "\", " + type + ".class, " + key + ")";
                        java.append("        var $sppSchedule").append(i).append(" = ").append(value).append(";\n");
                        value = "$sppSchedule" + i;
                    }
                    case com.servpp.lang.models.app.ServiceScheduleBindings.Fresh fresh -> {
                        value = "$sppSchedule" + i;
                        java.append("        var ").append(value).append(" = new ").append(type).append("();\n");
                        results.put(formal.getName(), value);
                    }
                }
                values.add(value);
                typed.add("(" + type + ") " + value);
            }
            java.append("        com.servpp.service.runtime.ScheduledServices.invoke(manager, \"").append(target.getDomainName())
                    .append("\", \"").append(target.getFuncName()).append("\", ").append(handler).append(".class, new Object[]{")
                    .append(String.join(", ", values)).append("}, target -> target.").append(target.getFuncName())
                    .append("(").append(String.join(", ", typed)).append("));\n");
            results.forEach((name, value) -> java.append("        com.servpp.service.runtime.ScheduledServices.publish(\"")
                    .append(getDomainName()).append("\", \"").append(name).append("\", ").append(value).append(");\n"));
            if (invocation.explicit()) java.append("        }\n");
        }
        return java.append("    }\n").toString();
    }

    public String getTraceMetadataJava() {
        var source = sourceOf(this);
        if (source == null && implicitCrudTarget != null) source = sourceOf(implicitCrudTarget);
        String position = source == null ? "" : source.id();
        String level = declaringDomain == null ? "off"
                : declaringDomain.getRuleBlock().getPhysicalConfiguration().getOrDefault("executionTrace", "off");
        return "private final com.servpp.service.trace.TraceSite $sppTraceSite = new com.servpp.service.trace.TraceSite("
                + "\"" + getDomainName() + "." + getFuncName() + "\", GeneratedServiceKind." + getGeneratedServiceKindLiteral()
                + ", \"" + position + "\", " + getServiceParameterNamesLiteral() + ", "
                + (getRequestSuffix() != null && !getRequestSuffix().isEmpty()) + ", Simple" + getName() + ".class);\n"
                + "@Override public com.servpp.service.trace.TraceSite sppTraceSite() { return $sppTraceSite; }\n"
                + "@Override public String sppTraceLevel() { return \"" + SppSourcePosition.escapeJava(level) + "\"; }\n";
    }

    public SppSourcePosition sourceOf(Object statement) {
        return declaringDomain == null || !SppSourcePosition.capturing() ? null : declaringDomain.sourceOf(statement);
    }

    private boolean domainQualifiedDeployment;
    public void setDomainQualifiedDeployment(boolean qualified) { domainQualifiedDeployment = qualified; }
    public String getDeploymentServiceName() { return domainQualifiedDeployment ? getDomainName() + "." + getFuncName() : getFuncName(); }
    private com.servpp.lang.models.app.LocalServiceBinding localServiceBinding;
    private SppService localServiceProvider;
    private String persistenceOperation;
    public com.servpp.lang.models.app.LocalServiceBinding getLocalServiceBinding() { return localServiceBinding; }
    public String getPersistenceOperation() { return persistenceOperation; }
    public void setPersistenceOperation(String operation) { persistenceOperation = operation; }
    public boolean hasLocalServiceBinding() { return localServiceBinding != null; }
    public void setLocalServiceProvider(SppService provider) { localServiceProvider = provider; }
    public void setLocalServiceBinding(com.servpp.lang.models.app.LocalServiceBinding binding) { localServiceBinding = binding; }
    public String getLocalDelegateMetadataInterface() {
        return localServiceBinding == null ? "" : ", com.servpp.service.runtime.LocalServiceDelegateProvider";
    }
    public String getLocalDelegateMetadataMethod() {
        return localServiceBinding == null ? "" : "    @Override public String getLocalDelegateServiceName() { return \""
                + localServiceBinding.getTarget() + "\"; }";
    }
    public String getLocalServiceBindingStatement() {
        if (localServiceBinding == null) return "";
        if (localServiceBinding.isRoleBinding()) return getParticipantRoleBindingStatement();
        var participants = getServiceBody().getSppLocalVarList();
        String arguments = participants.stream().map(SppLocalVar::getName).collect(java.util.stream.Collectors.joining(", "));
        String facts = java.util.stream.IntStream.range(0, participants.size()).mapToObj(index ->
                "new String[]{" + localServiceBinding.getParticipantFacts().get(index).stream()
                    .map(name -> "\"" + name + "\"").collect(java.util.stream.Collectors.joining(",")) + "}")
                .collect(java.util.stream.Collectors.joining(","));
        String identities = java.util.stream.IntStream.range(0, participants.size()).mapToObj(index -> "new String[]{"
                + localServiceBinding.getParticipantIdentities().getOrDefault(index, List.of()).stream()
                .map(name -> "\"" + name + "\"").collect(java.util.stream.Collectors.joining(",")) + "}")
                .collect(java.util.stream.Collectors.joining(","));
        String existing = java.util.stream.IntStream.range(0, participants.size()).mapToObj(index -> Boolean.toString(localServiceBinding.getExistingCollections().contains(index)))
                .collect(java.util.stream.Collectors.joining(","));
        return "        com.servpp.service.runtime.LocalDomainServices.invoke(\"" + localServiceBinding.getTarget()
                + "\", new Object[]{" + arguments + "}, new Class<?>[]{"
                + participants.stream().map(participant -> participant.getType().getName() + ".class").collect(java.util.stream.Collectors.joining(","))
                + "}, new String[][]{" + facts + "}, new String[][]{" + identities + "}, new boolean[]{" + existing + "}, "
                + (getServiceType() == IConstance.ServiceType.query) + ");";
    }
    private String getParticipantRoleBindingStatement() {
        var participants = serviceBody.getSppLocalVarList();
        String model = getBasePackage() + "." + getDomainName() + ".model.";
        var adapters = java.util.stream.IntStream.range(0, participants.size()).mapToObj(index -> {
            var role = localServiceBinding.getParticipantRoles().get(index);
            if (role == null) throw new IllegalStateException("Missing participant role binding " + getFuncName());
            var keys = localServiceBinding.getParticipantIdentities().getOrDefault(index, List.of());
            var facts = localServiceBinding.getParticipantFacts().get(index);
            String viewClass = role.performerView() ? getBasePackage() + "." + role.mapperDomain() + ".model." + role.view().getName() : model + role.view().getName();
            String mapperClass = role.mapper() == null ? null : role.performerView()
                    ? getBasePackage() + "." + role.mapperDomain() + ".model." + role.mapper().getName() : model + role.mapper().getName();
            return "new com.servpp.service.runtime.RoleBoundArguments.Adapter(" + viewClass + ".class, "
                    + (role.mapper() == null ? "null" : "new " + mapperClass + "()") + ", "
                    + (role.performerName() == null ? "null" : "\"" + role.performerName() + "\"")
                    + ", new String[]{" + facts.stream().map(f -> "\"" + f + "\"").collect(Collectors.joining(",")) + "}"
                    + ", new String[]{" + keys.stream().map(f -> "\"" + f + "\"").collect(Collectors.joining(",")) + "}, "
                    + localServiceBinding.getExistingCollections().contains(index) + ", " + role.performerView() + ")";
        }).collect(Collectors.joining(","));
        return "        com.servpp.service.runtime.RoleBoundArguments.invoke(\"" + localServiceBinding.getTarget()
                + "\", new Object[]{" + participants.stream().map(SppLocalVar::getName).collect(Collectors.joining(","))
                + "}, new Class<?>[]{" + participants.stream().map(p -> p.getType().getName() + ".class").collect(Collectors.joining(","))
                + "}, new com.servpp.service.runtime.RoleBoundArguments.Adapter[]{" + adapters + "}, "
                + (getServiceType() == IConstance.ServiceType.query) + ");";
    }
    private boolean queryFromPerformers;
    public boolean isQueryFromPerformers() { return queryFromPerformers; }
    public void setQueryFromPerformers(boolean value) { queryFromPerformers = value; }
    public record RoleHydration(int participantIndex, com.servpp.lang.models.app.LocalServiceBinding binding,
                                SppRoleMapper mapper, SppClass performer) { }
    private final List<RoleHydration> roleHydrations = new ArrayList<>();
    public List<RoleHydration> getRoleHydrations() { return roleHydrations; }
    public record OwnedRoleWrite(int participantIndex, String operation, SppRoleMapper mapper, SppClass performer, List<String> keys) { }
    private final List<OwnedRoleWrite> ownedRoleWrites = new ArrayList<>();
    public List<OwnedRoleWrite> getOwnedRoleWrites() { return ownedRoleWrites; }
    private String roleDefinition(SppRoleMapper mapper) {
        String model = getBasePackage() + "." + getDomainName() + ".model.";
        return "new com.servpp.service.runtime.MaterializedRolePerformers.Definition(" + model + mapper.getRole().getName()
                + ".class, java.util.List.of(" + mapper.getEntities().stream().map(entity -> model + entity.getName() + ".class")
                .collect(Collectors.joining(",")) + "), new " + model + mapper.getName() + "(), java.util.List.of("
                + mapper.getRole().getSppFieldList().stream().filter(SppField::isSnapshotStorageFact)
                    .map(field -> "\"" + field.getName() + "\"").collect(Collectors.joining(", ")) + "), " + roleAlternatives(mapper, model) + ")";
    }
    private String roleAlternatives(SppRoleMapper mapper, String model) {
        return "java.util.List.of(" + mapper.getAlternatives().stream().map(actors -> "java.util.List.of("
                + actors.stream().map(actor -> model + actor.getName() + ".class").collect(Collectors.joining(","))
                + ")").collect(Collectors.joining(",")) + ")";
    }
    record PlayQuery(String service, String providerClass, Map<String, String> fields, List<String> keyPaths,
                     Map<String, PlayCodeBinding> codeTables) { }
    private final Map<Integer, List<PlayQuery>> playQueries = new LinkedHashMap<>();
    Map<Integer, List<PlayQuery>> getPlayQueries() { return playQueries; }

    private static String codeTableName(int parameter, int alternative, String field) {
        return "$codes$" + parameter + "$" + alternative + "$" + field;
    }

    public String getPlayCodeTables() {
        var declarations = new StringBuilder();
        playQueries.forEach((parameter, steps) -> {
            for (int index = 0; index < steps.size(); index++) {
                for (var mapping : steps.get(index).codeTables().entrySet()) {
                    String name = codeTableName(parameter, index, mapping.getKey());
                    declarations.append(mapping.getValue().declaration(name));
                }
            }
        });
        return declarations.toString();
    }

    private String playQueryStatements() {
        return playQueries.entrySet().stream().map(entry -> {
            var parameter = serviceBody.getLocalVar(entry.getKey());
            var role = (SppClass) parameter.getType();
            String quantumFields = role.getSppFieldList().stream().filter(SppField::isQuantum)
                    .map(field -> "\"" + field.getName() + "\"").collect(Collectors.joining(", "));
            String alternatives = java.util.stream.IntStream.range(0, entry.getValue().size()).mapToObj(index -> {
                var step = entry.getValue().get(index);
                String mappings = step.fields().entrySet().stream().map(mapping ->
                        "java.util.Map.entry(\"" + mapping.getKey() + "\", \"" + mapping.getValue() + "\")")
                        .collect(Collectors.joining(", "));
                String codeTables = step.codeTables().entrySet().stream().map(mapping ->
                        "java.util.Map.entry(\"" + mapping.getKey() + "\", " + codeTableName(entry.getKey(), index, mapping.getKey()) + ")")
                        .collect(Collectors.joining(", "));
                String keys = step.keyPaths().stream().map(path -> "\"" + path + "\"").collect(Collectors.joining(", "));
                return "new com.servpp.service.runtime.ParticipantRoleQueries.Play(\"" + step.service()
                        + "\", " + getBasePackage() + "." + step.providerClass() + ".class, java.util.Map.ofEntries("
                        + mappings + "), java.util.List.of(" + keys + "), java.util.Map.ofEntries(" + codeTables + "))";
            }).collect(Collectors.joining(", "));
            return "        com.servpp.service.runtime.ParticipantRoleQueries.play(" + parameter.getName()
                    + ", new String[]{" + quantumFields + "}, " + alternatives + ");\n";
        }).collect(Collectors.joining());
    }

    public String getRoleHydrationStatement() {
        String model = getBasePackage() + "." + getDomainName() + ".model.";
        String begin = queryFromPerformers ? "        com.servpp.service.runtime.ParticipantRoleQueries.begin(" + serviceBody.getLocalVar(0).getName() + ");\n" : "";
        return begin + playQueryStatements() + roleHydrations.stream().map(hydration -> {
            var parameter = serviceBody.getLocalVar(hydration.participantIndex());
            var facts = hydration.binding().getParticipantFacts().get(0).stream()
                    .map(fact -> "\"" + fact + "\"").collect(Collectors.joining(","));
            return "        com.servpp.service.runtime.ParticipantRoleQueries.complete(" + parameter.getName()
                    + ", new com.servpp.service.runtime.ParticipantRoleQueries.Step(\"" + hydration.binding().getTarget()
                    + "\", " + model + hydration.performer().getName() + ".class, new String[]{" + facts + "}, "
                    + roleDefinition(hydration.mapper()) + "));";
        }).collect(Collectors.joining("\n"));
    }
    private String ownedRolePersistenceStatement() {
        String model = getBasePackage() + "." + getDomainName() + ".model.";
        return ownedRoleWrites.stream().map(write ->
                "        com.servpp.service.runtime.ParticipantRolePersistence.persist(" + serviceBody.getLocalVar(write.participantIndex()).getName()
                        + ", this.$sppRepositorySupplier, com.servpp.service.repository.RepositoryWriteRule.Operation." + write.operation().toUpperCase()
                        + ", new com.servpp.service.runtime.ParticipantRolePersistence.Step(" + model + write.performer().getName()
                        + ".class, java.util.List.of(" + write.keys().stream().map(key -> "\"" + key + "\"").collect(Collectors.joining(","))
                        + "), " + roleDefinition(write.mapper()) + "));" ).collect(Collectors.joining("\n"));
    }
    protected IConstance.ServiceType serviceType;
    protected String funcName;

    protected ServiceBody serviceBody;

    private ScopeItem scopeItem;

    private List<IOperationExpression> expressions;
    private List<IJavaStatement> javaStatements;
    private boolean numericGeneration;
    private boolean businessImplementation;
    private RoleProviderUpdate roleProviderUpdate;
    private boolean playedRoleUpdate;
    /** A built-in update of a same-domain played role: the player does the persistence. */
    public boolean isPlayedRoleUpdate() { return playedRoleUpdate; }
    public void setPlayedRoleUpdate(boolean value) { playedRoleUpdate = value; }
    public RoleProviderUpdate getRoleProviderUpdate() { return roleProviderUpdate; }
    public void setRoleProviderUpdate(RoleProviderUpdate update) { roleProviderUpdate = update; }
    public boolean hasBusinessImplementation() { return businessImplementation; }
    private List<IJavaStatement> declaredBusinessStatements;
    public List<IJavaStatement> getDeclaredJavaStatements() { return declaredBusinessStatements == null ? javaStatements : declaredBusinessStatements; }
    public void setBusinessImplementation(List<IJavaStatement> statements) {
        businessImplementation = true;
        numericGeneration = true;
        javaStatements = statements;
        declaredBusinessStatements = statements;
        expressions = new java.util.ArrayList<>();
        transferPaths.clear();
        transferParameters.clear();
        constructedTransferLocals.clear();
        allTransferEndpointsBound = true;
        collectBusinessAssignments(statements, new LinkedHashMap<>(), new LinkedHashMap<>());
    }
    private final Set<String> transferPaths = new LinkedHashSet<>();
    Set<String> getTransferPaths() { return transferPaths; }

    /** Uses statically bound positions, including durable rows awaiting an APP insert. */
    public boolean usesBoundTransferEndpoints() {
        return declaredQuantumService && !transferPaths.isEmpty()
                && (hasPushdownDeclaration()
                    || allTransferEndpointsBound && (
                        constructedTransferLocals.values().stream().anyMatch(local ->
                                local.getType().getType() == IConstance.CompilationUnitType.entity)
                        || transferParameters.keySet().stream().anyMatch(endpoint ->
                                endpoint.getValue().indexOf('.') != endpoint.getValue().lastIndexOf('.'))));
    }

    private boolean allTransferEndpointsBound;
    private final Map<Reference, SppLocalVar> transferParameters = new java.util.IdentityHashMap<>();
    private final Map<Reference, SppLocalVar> constructedTransferLocals = new java.util.IdentityHashMap<>();

    public SppLocalVar createdTransferLocal(Reference endpoint) {
        return usesBoundTransferEndpoints() ? constructedTransferLocals.get(endpoint) : null;
    }

    public boolean createsTransferPosition(SppLocalVar local) {
        return usesBoundTransferEndpoints() && constructedTransferLocals.containsValue(local);
    }

    public String transferGroupId() {
        return getQuantumServiceAttributes().getFirst().getGroupId();
    }

    private static String quantumAttributeId(SppCompilationUnit type, String[] path) {
        for (int i = 1; i < path.length; i++) {
            if (!(type instanceof SppClass owner)) return null;
            SppField field = owner.getField(path[i]);
            if (field == null || field.getArrayDimension() != 0) return null;
            if (i == path.length - 1) return field.isQuantum() ? owner.getName() + "." + path[i] : null;
            type = field.getType();
        }
        return null;
    }

    /** The attribute a transfer endpoint such as {@code source.pieces} names: its root is a parameter or a for-each element. */
    String transferAttributeId(String path) {
        String[] parts = path.split("\\.");
        var parameter = getLocalVar(parts[0]);
        if (parameter == null) parameter = constructedTransferLocals.entrySet().stream()
                .filter(entry -> entry.getKey().getValue().equals(path)).map(Map.Entry::getValue).findFirst().orElse(null);
        SppCompilationUnit type = parameter != null ? parameter.getType() : loopElementType(declaredBusinessStatements, parts[0]);
        return quantumAttributeId(type, parts);
    }

    /** Parameter index to the quantum properties that a transfer of this service debits (source endpoints, loop elements mapped to their collection parameter). */
    public Map<Integer, Set<String>> debitedQuantumPositions() {
        Map<Integer, Set<String>> debited = new LinkedHashMap<>();
        collectDebits(declaredBusinessStatements, new java.util.HashMap<>(), debited);
        return debited;
    }

    private void collectDebits(List<IJavaStatement> statements, Map<String, String> elements, Map<Integer, Set<String>> debited) {
        if (statements == null) return;
        for (IJavaStatement statement : statements) {
            if (statement instanceof com.servpp.lang.models.app.expr.QuantumTransferStatement transfer) {
                String[] parts = transfer.source().getValue().split("\\.");
                if (parts.length != 2) continue;
                String parameter = getLocalVar(parts[0]) != null ? parts[0] : elements.get(parts[0]);
                var local = parameter == null ? null : getLocalVar(parameter);
                if (local != null) debited.computeIfAbsent(serviceBody.getSppLocalVarList().indexOf(local), k -> new LinkedHashSet<>()).add(parts[1]);
            } else if (statement instanceof com.servpp.lang.models.app.expr.CalculationControl control) {
                String element = control.kind == com.servpp.lang.models.app.expr.CalculationControl.Kind.EACH && control.local != null
                        && control.condition instanceof com.servpp.lang.models.app.expr.Reference ref
                        && !ref.getValue().contains(".") && getLocalVar(ref.getValue()) != null ? control.local.getName() : null;
                String previous = element == null ? null : elements.put(element, ((com.servpp.lang.models.app.expr.Reference) control.condition).getValue());
                collectDebits(control.children(), elements, debited);
                if (element != null) { if (previous == null) elements.remove(element); else elements.put(element, previous); }
            } else if (statement instanceof com.servpp.lang.models.app.expr.CalculationRule rule) {
                collectDebits(rule.getWhenTrue(), elements, debited); collectDebits(rule.getWhenFalse(), elements, debited);
            }
        }
    }

    private static SppCompilationUnit loopElementType(List<IJavaStatement> statements, String element) {
        if (statements == null) return null;
        for (IJavaStatement statement : statements) {
            if (statement instanceof com.servpp.lang.models.app.expr.CalculationControl control) {
                if ((control.kind == com.servpp.lang.models.app.expr.CalculationControl.Kind.EACH
                        || control.kind == com.servpp.lang.models.app.expr.CalculationControl.Kind.PICK)
                        && control.local != null && element.equals(control.local.getName())) return control.local.getType();
                var found = loopElementType(control.children(), element);
                if (found != null) return found;
            } else if (statement instanceof com.servpp.lang.models.app.expr.CalculationRule rule) {
                var found = loopElementType(rule.getWhenTrue(), element);
                if (found == null) found = loopElementType(rule.getWhenFalse(), element);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** The picks of the body whose picked element is a transfer endpoint, with the endpoint attribute each feeds. */
    Map<com.servpp.lang.models.app.expr.CalculationControl, Set<String>> pickEndpoints() {
        Map<com.servpp.lang.models.app.expr.CalculationControl, Set<String>> result = new LinkedHashMap<>();
        collectPicks(declaredBusinessStatements, result);
        return result;
    }

    private void collectPicks(List<IJavaStatement> statements,
                              Map<com.servpp.lang.models.app.expr.CalculationControl, Set<String>> result) {
        if (statements == null) return;
        for (IJavaStatement statement : statements) {
            if (statement instanceof com.servpp.lang.models.app.expr.CalculationControl control) {
                if (control.kind == com.servpp.lang.models.app.expr.CalculationControl.Kind.PICK) {
                    for (String path : transferPaths) {
                        String[] parts = path.split("\\.");
                        if (parts.length == 2 && parts[0].equals(control.local.getName()) && getLocalVar(parts[0]) == null)
                            result.computeIfAbsent(control, ignored -> new LinkedHashSet<>())
                                    .add(control.local.getType().getName() + "." + parts[1]);
                    }
                }
                collectPicks(control.children(), result);
            } else if (statement instanceof com.servpp.lang.models.app.expr.CalculationRule rule) {
                collectPicks(rule.getWhenTrue(), result); collectPicks(rule.getWhenFalse(), result);
            }
        }
    }

    /** The key paths that identify one position of a logical quantum attribute, or empty if it is not mapped. */
    Set<String> quantumKeyPaths(String logicalAttribute) {
        Set<String> keys = new LinkedHashSet<>();
        for (var endpoint : quantumEndpoints.getOrDefault(logicalAttribute, List.of())) keys.addAll(endpoint.keyPaths());
        return keys;
    }

    record QuantumEndpoint(String attributeId, List<String> keyPaths, Map<String, PlayCodeBinding> codeTables, String storageType) { }
    private Map<String, List<QuantumEndpoint>> quantumEndpoints = Map.of();

    void setQuantumEndpoints(Map<String, List<QuantumEndpoint>> endpoints) {
        quantumEndpoints = Map.copyOf(endpoints);
        quantumServiceAttributes = new ArrayList<>();
    }

    public boolean hasMappedQuantumEndpoints() { return !quantumEndpoints.isEmpty(); }

    boolean hasCanonicalQuantumEndpoint(String logicalAttribute) {
        return quantumEndpoints.containsKey(logicalAttribute);
    }

    private void collectBusinessAssignments(List<IJavaStatement> statements, Map<String, SppLocalVar> loopParameters,
                                            Map<String, SppLocalVar> freshLocals) {
        for (IJavaStatement statement : statements) {
            if (statement instanceof IOperationExpression expression) { expressions.add(expression); }
            if (statement instanceof com.servpp.lang.models.app.expr.QuantumTransferStatement transfer) {
                transferPaths.add(transfer.source().getValue());
                transferPaths.add(transfer.destination().getValue());
                for (var endpoint : List.of(transfer.source(), transfer.destination())) {
                    String root = endpoint.getValue().split("\\.", 2)[0];
                    SppLocalVar parameter = getLocalVar(root);
                    if (parameter == null) parameter = loopParameters.get(root);
                    if (parameter != null) transferParameters.put(endpoint, parameter);
                    else if (freshLocals.containsKey(root)) constructedTransferLocals.put(endpoint, freshLocals.get(root));
                    else allTransferEndpointsBound = false;
                }
                expressions.addAll(transfer.movements(transfer.amount()));
            }
            if (statement instanceof com.servpp.lang.models.app.expr.CalculationControl control) {
                var nested = loopParameters;
                if ((control.kind == com.servpp.lang.models.app.expr.CalculationControl.Kind.EACH
                        || control.kind == com.servpp.lang.models.app.expr.CalculationControl.Kind.PICK)
                        && control.local != null && control.condition instanceof Reference reference) {
                    var parameter = getLocalVar(reference.getValue());
                    if (parameter != null && parameter.isParticipantCollection()) {
                        nested = new LinkedHashMap<>(loopParameters);
                        nested.put(control.local.getName(), parameter);
                    }
                }
                if (control.kind == com.servpp.lang.models.app.expr.CalculationControl.Kind.LOCAL && control.local != null
                        && control.condition instanceof com.servpp.lang.models.app.expr.ParticipantConstruction construction
                        && !construction.isCollection() && control.local.getType().getType() == IConstance.CompilationUnitType.entity) {
                    freshLocals.put(control.local.getName(), control.local);
                }
                collectBusinessAssignments(control.children(), nested, new LinkedHashMap<>(freshLocals));
            }
            if (statement instanceof com.servpp.lang.models.app.expr.CalculationRule rule) {
                collectBusinessAssignments(rule.getWhenTrue(), loopParameters, new LinkedHashMap<>(freshLocals));
                collectBusinessAssignments(rule.getWhenFalse(), loopParameters, new LinkedHashMap<>(freshLocals));
            }
        }
    }
    public void setNumericGeneration(boolean value) { numericGeneration = value; }
    private StringCollation stringCollation = StringCollation.BINARY;
    public void setStringCollation(StringCollation value) { stringCollation = value; }
    public StringCollation getStringCollation() { return stringCollation; }


    private String deploymentTransactionMode;
    public String getDeploymentTransactionMode() { return deploymentTransactionMode; }
    public void setDeploymentTransactionMode(String mode) { deploymentTransactionMode = mode; }
    private boolean quantumService;
    private boolean declaredQuantumService;
    private List<QuantumServiceAttribute> quantumServiceAttributes = new ArrayList<>();

    private String requestSuffix = "Request";
    private String responseSuffix = "Response";

    private ServiceBody returns = new ServiceBody(this);

    private SppCompilationUnit defaultClass;

    public SppCompilationUnit getDefaultClass() {
        return defaultClass;
    }

    public void setDefaultClass(SppCompilationUnit defaultClass) {
        this.defaultClass = defaultClass;
    }

    public String getReturnType(){
        String ret = "void";
        List<SppLocalVar> sppLocalVarList = returns.getSppLocalVarList();
        if(sppLocalVarList.size() == 1){
            SppLocalVar sppLocalVar = sppLocalVarList.get(0);
            ret = sppLocalVar.getJavaType();
            if(sppLocalVar.getArrayDimension() != 0){
                ret = "List<"+ret+">";
            }
        }else if(sppLocalVarList.size() > 1){
            ret = "List";
        }
        return ret;
    }
    public SppService(String name) {
        super(name);
        this.serviceBody = new ServiceBody(this);
    }
    public SppService(String name, IConstance.CompilationUnitType type) {
        super(name,type);
        this.serviceBody = new ServiceBody(this);
    }

    public ServiceBody getReturns() {
        return returns;
    }

    public String getRequestSuffix() {
        return requestSuffix;
    }

    public void setRequestSuffix(String requestSuffix) {
        this.requestSuffix = requestSuffix;
    }

    public String getResponseSuffix() {
        return responseSuffix;
    }

    public void setResponseSuffix(String responseSuffix) {
        this.responseSuffix = responseSuffix;
    }

    public List<IOperationExpression> getExpressions() {
        return expressions;
    }

    public List<IJavaStatement> getJavaStatements() { return getPhysicalJavaStatements(); }

    private int pushdownReadLimit;
    public boolean hasPushdownDeclaration() {
        return declaringDomain != null
                && declaringDomain.getRuleBlock().getPushdowns().stream()
                        .anyMatch(declaration -> declaration.calculate().equals(getFuncName()));
    }
    public int getPushdownReadLimit() { return pushdownReadLimit; }
    public void setPushdownReadLimit(int limit) { pushdownReadLimit = limit; }

    public String getArrayRetirementScopeStart() {
        return hasBusinessImplementation()
                ? "        try (var $sppRetirement = com.servpp.service.runtime.ArrayRetirement.open()) {" : "";
    }

    public String getArrayRetirementScopeEnd() { return hasBusinessImplementation() ? "        }" : ""; }

    public String getArrayRetirementStatement() {
        if (!hasBusinessImplementation() || serviceType == IConstance.ServiceType.check || declaringDomain == null) return "";
        var participants = serviceBody.getSppLocalVarList();
        var reachable = new LinkedHashMap<String, SppClass>();
        for (var parameter : participants) collectRetirementTypes(parameter, reachable);
        if (reachable.values().stream().noneMatch(type -> type.getRetireCondition() != null)) return "";

        var java = new StringBuilder();
        for (var type : reachable.values()) {
            String model = type.getPackageName() + "." + type.getName();
            if (type.getRetireCondition() != null) {
                var renderer = new com.servpp.lang.models.app.expr.NumericJavaRenderer(declaringDomain.retirementScope(type));
                java.append("        $sppRetirement.condition(").append(model).append(".class, $sppRetire -> ")
                        .append(renderer.condition(type.getRetireCondition())).append(", ")
                        .append(com.servpp.lang.models.app.expr.NumericJavaRenderer.removable(type)).append(");\n");
            }
            for (var field : type.getSppFieldList()) {
                if (!(field.getType() instanceof SppClass child) || !reachable.containsKey(child.getName())) continue;
                String suffix = NameUtil.firstToLowerCase(field.getName(), false);
                if (field.getArrayDimension() == 1) {
                    java.append("        $sppRetirement.array(").append(model).append(".class, \"").append(field.getName())
                            .append("\", ").append(model)
                            .append("::get").append(suffix).append(", ").append(model).append("::set").append(suffix).append(");\n");
                } else if (field.getArrayDimension() == 0) {
                    java.append("        $sppRetirement.child(").append(model).append(".class, ").append(model)
                            .append("::get").append(suffix).append(");\n");
                }
            }
        }
        for (var parameter : participants) {
            if (reachable.containsKey(parameter.getType().getName()) && parameter.getArrayDimension() <= 1)
                java.append(parameter.getArrayDimension() == 1 ? "        $sppRetirement.visitArray(" : "        $sppRetirement.visit(")
                        .append(parameter.getName()).append(");\n");
        }
        return java.toString();
    }

    private static void collectRetirementTypes(SppLocalVar value, Map<String, SppClass> reachable) {
        if (value.getArrayDimension() > 1 || !(value.getType() instanceof SppClass type) || type.getType() == null
                || reachable.putIfAbsent(type.getName(), type) != null) return;
        type.getSppFieldList().forEach(field -> collectRetirementTypes(field, reachable));
    }

    public String getPushdownBudgetStatement() {
        if (pushdownReadLimit == 0) return "";
        var budget = "com.servpp.calc.CalcBudget";
        var java = new StringBuilder("        var $sppBudget = new " + budget
                + "(" + budget + ".MAX_STEPS, " + budget + ".MAX_LEGS);");
        if (usesBoundTransferEndpoints())
            java.append("\n        var $sppTransfers = new com.servpp.service.transaction.QuantumTransferExecution.CheckedTransfers();");
        for (var parameter : serviceBody.getSppLocalVarList()) {
            if (parameter.getArrayDimension() != 0 || !(parameter.getType() instanceof SppClass contract)
                    || contract.getType() != IConstance.CompilationUnitType.contract) continue;
            for (var field : contract.getSppFieldList()) {
                var size = com.servpp.lang.models.app.NumericBinding.dimensions(field.getDeclaredNumericSpecification());
                if (field.getArrayDimension() != 0 || size == null) continue;
                java.append("\n        if (").append(parameter.getName()).append(" != null) ")
                        .append("com.servpp.calc.CalcNumbers.checkedStorage(")
                        .append(NameUtil.getNameCall(parameter.getName() + "." + field.getName()))
                        .append(", ").append(size[0]).append(", ").append(size[1]).append(");");
            }
        }
        return java.toString();
    }

    public String getPushdownTransferCompletion() {
        return pushdownReadLimit > 0 && usesBoundTransferEndpoints() ? "        $sppTransfers.apply();" : "";
    }

    public List<IJavaStatement> getPhysicalJavaStatements() {
        List<IJavaStatement> implementation = javaStatements;
        if (declaredQuantumService && javaStatements == declaredBusinessStatements && implementation != null)
            implementation = implementation.stream().filter(statement -> !(statement instanceof com.servpp.lang.models.app.expr.RequireStatement require)
                    || !require.isQuantumConstraint()).toList();
        if (!numericGeneration || implementation == null) { return implementation; }
        var renderer = new com.servpp.lang.models.app.expr.NumericJavaRenderer(this);
        return implementation.stream().map(statement -> (IJavaStatement) new com.servpp.lang.models.app.expr.RenderedJavaStatement(
                renderer.statement(statement), statement.getParent())).toList();
    }

    public boolean isQuantumService() {
        return quantumService;
    }

    public String getQuantumExecutionRequirementStatement() {
        return declaredQuantumService
                ? "        com.servpp.service.transaction.SourceTransactionBoundary.requireQuantumExecution();"
                : "";
    }

    public boolean isDeclaredQuantumService() {
        return declaredQuantumService;
    }

    public void setDeclaredQuantumService(boolean declaredQuantumService) {
        this.declaredQuantumService = declaredQuantumService;
    }

    public String getServiceInterfaceName() {
        return quantumService ? "QuantumService" : "AtomicService";
    }

    public SppService getLocalServiceProvider() { return localServiceProvider; }

    public String getTransactionModeName() {
        if (localServiceProvider != null) return localServiceProvider.getTransactionModeName();
        if (serviceType == IConstance.ServiceType.update
                && "LOCAL".equals(deploymentTransactionMode)) return "LOCAL";
        if (!declaredQuantumService && serviceType == IConstance.ServiceType.update && "XA".equals(deploymentTransactionMode)) return "XA";
        if (scopeItem == null) {
            return quantumService ? "QUANTUM" : "AT";
        }
        return scopeItem.getTransactionModeName();
    }

    public void setQuantumService(boolean quantumService) {
        this.quantumService = quantumService;
    }

    public List<QuantumServiceAttribute> getQuantumServiceAttributes() {
        if (quantumServiceAttributes.isEmpty() && quantumService) {
            collectQuantumServiceAttributes();
        }
        return quantumServiceAttributes;
    }

    public boolean isHasQuantumServiceAttributes() {
        return !getQuantumServiceAttributes().isEmpty();
    }

    public void addQuantumServiceAttribute(QuantumServiceAttribute attribute) {
        quantumServiceAttributes.add(attribute);
    }

    private boolean quantumParticipantGraph;
    public void enableQuantumParticipantGraph() {
        if (!usesBoundTransferEndpoints()) quantumParticipantGraph = true;
    }
    public boolean usesQuantumParticipantGraph() { return quantumParticipantGraph; }

    private Collection<SppClass> graphTypes() {
        var types = new LinkedHashMap<String, SppClass>();
        for (var parameter : serviceBody.getSppLocalVarList()) collectRetirementTypes(parameter, types);
        return types.values();
    }

    private String graphTypesJava() {
        var java = new StringBuilder();
        for (var type : graphTypes()) {
            var quantum = type.getSppFieldList().stream().filter(SppField::isQuantum).map(SppField::getName).toList();
            var children = type.getSppFieldList().stream()
                    .filter(field -> field.getArrayDimension() <= 1 && (field.getArrayDimension() == 1 || field.getType() instanceof SppClass))
                    .map(SppField::getName).toList();
            java.append("                .graphType(").append(type.getPackageName()).append(".").append(type.getName())
                    .append(".class, ").append(javaStringList(quantum)).append(", ").append(javaStringList(children))
                    .append(", ").append(javaStringList(graphKeys(type))).append(")\n");
        }
        return java.toString();
    }

    private List<String> graphKeys(SppClass type) {
        var explicit = declaringDomain.getRuleBlock().getPrimaryKeys().getKeys().stream()
                .filter(key -> type.getName().equals(key.getOwnerTypeName()))
                .map(com.servpp.lang.models.app.SppFieldReference::getObjectPath).toList();
        return explicit.isEmpty() ? ParticipantRoleBindings.primaryKeys(declaringDomain, type) : explicit;
    }

    private static String javaStringList(List<String> values) {
        return values.stream().map(value -> "\"" + value + "\"").collect(Collectors.joining(", ", "List.of(", ")"));
    }

    public String getQuantumConservationImports() {
        if (!quantumParticipantGraph && getQuantumServiceAttributes().isEmpty()) {
            return "";
        }
        return "import java.util.List;\n"
                + "import com.servpp.service.runtime.QuantumServiceMetadataProvider;\n"
                + "import com.servpp.service.transaction.QuantumConservationParticipant;\n"
                + "import com.servpp.service.transaction.TransactionParticipant;\n";
    }

    public String getQuantumServiceMetadataInterface() {
        return (!quantumParticipantGraph && getQuantumServiceAttributes().isEmpty() ? "" : ", QuantumServiceMetadataProvider")
                + (hasQuantumConstraints() ? ", com.servpp.service.transaction.QuantumConstraintProvider" : "");
    }

    private boolean hasQuantumConstraints() {
        return declaredQuantumService && declaredBusinessStatements != null && declaredBusinessStatements.stream()
                .anyMatch(statement -> statement instanceof com.servpp.lang.models.app.expr.RequireStatement require
                        && require.isQuantumConstraint());
    }
    private String quantumConstraintMethod() {
        if (!hasQuantumConstraints()) return "";
        StringBuilder method = new StringBuilder("    @Override\n    public void validateQuantumConstraints(Object[] participants) {\n");
        int index = 0;
        for (var participant : serviceBody.getSppLocalVarList()) method.append("        ")
                .append(participant.getServiceJavaType()).append(" ").append(participant.getName())
                .append(" = (").append(participant.getServiceJavaType()).append(") participants[")
                .append(index++).append("];\n");
        var renderer = new com.servpp.lang.models.app.expr.NumericJavaRenderer(this);
        for (var statement : declaredBusinessStatements)
            if (statement instanceof com.servpp.lang.models.app.expr.RequireStatement require && require.isQuantumConstraint())
                method.append("        ").append(renderer.statement(require)).append("\n");
        return method.append("    }\n\n").toString();
    }

    public String getQuantumServiceMetadataMethod() {
        List<QuantumServiceAttribute> attributes = getQuantumServiceAttributes();
        if (quantumParticipantGraph)
            return "    @Override public List<String> getQuantumAttributeIds() { return "
                    + javaStringList(graphTypes().stream().flatMap(type -> type.getSppFieldList().stream()
                        .filter(SppField::isQuantum).map(field -> type.getName() + "." + field.getName())).toList())
                    + "; }\n    @Override public boolean hasQuantumTransfers() { return true; }\n" + quantumConstraintMethod();
        if (attributes.isEmpty()) {
            return quantumConstraintMethod();
        }
        StringBuilder method = new StringBuilder();
        method.append("    @Override\n");
        method.append("    public List<String> getQuantumAttributeIds() {\n");
        method.append("        return List.of(");
        method.append(attributes.stream().flatMap(attribute -> {
            var endpoints = quantumEndpoints.get(attribute.getAttributeId());
            return endpoints == null ? java.util.stream.Stream.of(attribute.getAttributeId())
                    : endpoints.stream().map(QuantumEndpoint::attributeId);
        }).distinct().map(id -> "\"" + id + "\"").collect(Collectors.joining(", ")));
        method.append(");\n");
        method.append("    }\n\n");
        if (!transferPaths.isEmpty()) {
            method.append("    @Override public boolean hasQuantumTransfers() { return true; }\n\n");
        }
        method.append(quantumConstraintMethod());
        return method.toString();
    }

    private boolean hasTransferBody() {
        return localServiceProvider == null ? !transferPaths.isEmpty() : localServiceProvider.hasTransferBody();
    }

    /** The field named by APP {@code attribute X.q account X.field;} for this attribute, or null. */
    private String declaredQuantumAccountKey(String attributeId) {
        if (declaringDomain == null || declaringDomain.getRuleBlock() == null) return null;
        for (var store : declaringDomain.getRuleBlock().getAppQuantumStores()) {
            String key = store.getAccountKeys().get(attributeId);
            if (key != null) return key.substring(key.indexOf('.') + 1);
        }
        return null;
    }

    public String getQuantumConservationParticipantMethod() {
        if (quantumParticipantGraph)
            return "    @Override public TransactionParticipant getTransactionParticipant() {\n"
                    + "        return new QuantumConservationParticipant(getTransactionResourceId()).conserveParticipantGraph().trackGraphWrites()\n"
                    + graphTypesJava() + "                ;\n    }\n";
        List<QuantumServiceAttribute> attributes = getQuantumServiceAttributes();
        if (attributes.isEmpty()) {
            return "";
        }
        StringBuilder method = new StringBuilder();
        method.append("    @Override\n");
        method.append("    public TransactionParticipant getTransactionParticipant() {\n");
        method.append("        return new QuantumConservationParticipant(getTransactionResourceId())\n");
        if (usesBoundTransferEndpoints()) method.append("                .aggregateTransfers()\n");
        for (QuantumServiceAttribute attribute : attributes) {
            if (attribute.getArgumentIndex() < 0) continue; // A new entity is registered when its transfer is executed.
            var endpoints = attribute.getPropertyName().contains(".") ? null : quantumEndpoints.get(attribute.getAttributeId());
            if (endpoints != null) {
                method.append(serviceBody.getSppLocalVarList().get(attribute.getArgumentIndex()).isParticipantCollection()
                                ? "                .conservePlayedEachArgument(" : "                .conservePlayedArgument(")
                        .append(attribute.getArgumentIndex())
                        .append(", \"").append(attribute.getGroupId()).append("\", \"")
                        .append(attribute.getAttributeId()).append("\", \"").append(attribute.getPropertyName()).append("\"");
                for (var endpoint : endpoints) {
                    method.append(", new QuantumConservationParticipant.PlayEndpoint(\"")
                            .append(endpoint.attributeId()).append("\"");
                    String tables = endpoint.codeTables().entrySet().stream().map(entry -> "java.util.Map.entry(\""
                            + entry.getKey() + "\", " + entry.getValue().expression() + ")").collect(Collectors.joining(", "));
                    method.append(", java.util.Map.ofEntries(").append(tables).append(")");
                    for (String path : endpoint.keyPaths()) method.append(", \"").append(path).append("\"");
                    method.append(")");
                }
            } else {
                boolean collection = serviceBody.getSppLocalVarList().get(attribute.getArgumentIndex()).isParticipantCollection();
                method.append(collection ? "                .conserveEachArgument(" : "                .conserveArgument(")
                        .append(attribute.getArgumentIndex()).append(", \"").append(attribute.getGroupId())
                        .append("\", \"").append(attribute.getAttributeId()).append("\", \"")
                        .append(attribute.getPropertyName()).append("\"");
                String account = collection || attribute.getPropertyName().contains(".") ? null
                        : declaredQuantumAccountKey(attribute.getAttributeId());
                if (account != null) method.append(")\n                .accountKey(\"").append(account).append("\"");
            }
            method.append(")\n");
        }
        method.append("                ;\n");
        method.append("    }\n\n");
        return method.toString();
    }

    public String getScenarioBodyJava() {
        if (serviceBody == null || serviceBody.getSppServiceCallList() == null) {
            return "";
        }
        StringBuilder java = new StringBuilder();
        if (!technicalBindings.isEmpty()) java.append("        $sppTechnical.invoke(getName(), GeneratedServiceKind.SCENARIO, new Object[]{")
                .append(serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getName).collect(Collectors.joining(", ")))
                .append("}, () -> {\n");
        if (this instanceof SppScenario scene && scene.isUsesSystemResult()) {
            String type = serviceBody.getLocalVar("ResultInfo").getType().getPackageName() + ".ResultInfo";
            java.append("        final ").append(type).append(" ResultInfo = new ").append(type).append("();\n")
                    .append("        com.servpp.service.transaction.ScenarioResults.initialize(ResultInfo);\n");
            for (var participant : serviceBody.getSppLocalVarList())
                if (participant.getArrayDimension() == 0 && participant.getType().getType() == IConstance.CompilationUnitType.contract)
                    java.append("        com.servpp.service.transaction.ScenarioResults.attach(").append(participant.getName())
                            .append(", ResultInfo);\n");
        }
        scenarioBlocks.clear();
        scenarioBlockSequence = 0;
        straightMembers.setLength(0); straightSequence = 0;
        var direct = directPlan();
        if (direct != null) appendDirectBody(java, direct);
        appendScenarioBlock(java, serviceBody.getSppServiceCallList(), 8);
        if (this instanceof SppScenario scene && scene.isUsesSystemResult())
            java.append("        com.servpp.service.transaction.ScenarioResults.complete(ResultInfo);\n");
        if (!technicalBindings.isEmpty()) java.append("        return null;\n        });\n");
        return java.toString();
    }

    private final java.util.Deque<String> scenarioBlocks = new java.util.ArrayDeque<>();
    private int scenarioBlockSequence;
    private void appendScenarioBlock(StringBuilder java, List<IServiceBodyStatement> statements, int indent) {
        String label = "$sppBlock" + scenarioBlockSequence++;
        scenarioBlocks.push(label);
        boolean outerRest = restHasTransfer; restHasTransfer = false;
        indent(java, indent).append(label).append(": {\n");
        try { appendScenarioStatements(java, statements, indent); }
        finally { scenarioBlocks.pop(); restHasTransfer = outerRest; }
        indent(java, indent).append("}\n");
    }
    /**
     * Emits statements into the current bare block without opening a new break label. The bodies of if/else and of a
     * guarded check are transparent: a failing check there ends the enclosing bare block, not just its own body.
     */
    private boolean restHasTransfer, restAfterCurrent;
    private void appendTransparentBody(StringBuilder java, List<IServiceBodyStatement> statements, int indent) {
        boolean saved = restHasTransfer; restHasTransfer = restAfterCurrent;
        // The braces of a guarded check are parsed as a serial block; they are not a bare block of their own.
        if (statements != null && statements.size() == 1 && statements.get(0) instanceof ExecuteBlock group
                && !(group instanceof ConditionalBlock) && "Serial".equals(group.getUpperType())
                && group.getParent() instanceof SppServiceCall) statements = group.getExecuteCallList();
        try { appendScenarioStatements(java, statements, indent); }
        finally { restHasTransfer = saved; }
    }
    private void appendScenarioStatements(StringBuilder java, List<IServiceBodyStatement> statements, int indent) {
        statements = readyQuantumFirst(statements);
        {
            if (statements != null) for (int index = 0; index < statements.size();) {
                var statement = statements.get(index);
                if (statement instanceof SppServiceCall call && insideParallelTransaction(statement) && preparedOrdinaryUpdate(call)) {
                    var batch = new ArrayList<SppServiceCall>();
                    while (index < statements.size() && statements.get(index) instanceof SppServiceCall next && preparedOrdinaryUpdate(next)) {
                        batch.add(next); index++;
                    }
                    if (batch.size() > 1) {
                        indent(java, indent + 4).append("com.servpp.service.transaction.SourceTransactionUpdates.executeParallel(java.util.List.of(\n");
                        for (int member = 0; member < batch.size(); member++) {
                            if (member > 0) java.append(",\n");
                            appendExecutor(java, batch.get(member), indent + 8);
                        }
                        java.append("));\n");
                    } else appendScenarioStatement(java, batch.get(0), indent + 4);
                } else {
                    // A transparent body leaves the enclosing block on failure, so what follows the if/guard is skipped too.
                    restAfterCurrent = restHasTransfer || hasRequiredTransfer(statements.subList(index + 1, statements.size()));
                    if (statement instanceof SppServiceCall call && isCheckCall(call) && call.getGuardStatements() == null)
                        appendCheck(java, call, indent + 4, insideDeclaredTransaction(call) && restAfterCurrent);
                    else appendScenarioStatement(java, statement, indent + 4);
                    index++;
                }
            }
        }
    }
    private boolean isCheckCall(SppServiceCall call) {
        return call.getIdentityTarget() != null || (call.getCallee() != null
                && call.getCallee().getServiceType() == IConstance.ServiceType.check);
    }
    private void appendCheck(StringBuilder java, SppServiceCall call, int indent, boolean skipsTransfer) {
        String condition = call.getIdentityTarget() != null
                ? "com.servpp.service.runtime.BusinessChecks.identify(" + NameUtil.getNameCall(call.getIdentityTarget()) + ")"
                : "com.servpp.service.runtime.BusinessChecks.evaluate(() -> " + scenarioInvocation(call) + ").passed()";
        condition = SppSourcePosition.condition(sourceOf(call), condition, "check",
                call.getIdentityTarget() == null ? call.getCallee().getFuncName() : "identify(" + call.getIdentityTarget() + ")");
        SppSourcePosition position = sourceOf(call);
        if (position != null) java.append(position.start());
        if (call.getGuardStatements() != null) {
            indent(java, indent).append("if (").append(condition).append(") {\n");
            appendTransparentBody(java, call.getGuardStatements(), indent);
            indent(java, indent).append("}\n");
        } else {
            indent(java, indent).append("if (!(").append(condition).append(")) {\n");
            if (call.isBreaksTransaction() || skipsTransfer || endsTransactionBlock(call)) indent(java, indent + 4)
                    .append("com.servpp.service.transaction.SourceTransactionBoundary.rejectCurrent(com.servpp.service.runtime.BusinessChecks.lastResult().code());\n");
            indent(java, indent + 4).append("com.servpp.service.runtime.BusinessChecks.recordBlockFailure();\n");
            indent(java, indent + 4).append("break ").append(scenarioBlocks.element()).append(";\n");
            indent(java, indent).append("}\n");
        }
        if (position != null) java.append(SppSourcePosition.END).append('\n');
    }

    /**
     * A failing plain check ends its enclosing bare block. When that block is the source transaction itself, the
     * transaction rolls back. Bodies of if/else and check guards are transparent: only an explicit serial or
     * parallel block, a transaction block or a failure handler is a bare block.
     */
    private boolean endsTransactionBlock(SppServiceCall call) {
        for (ServiceBaseBody body = call.getParent(); body != null; body = body.getParent()) {
            if (body instanceof TransactionBlock) return true;
            if (body instanceof ConditionalBlock || body instanceof SppServiceCall) continue;
            if (body instanceof ExecuteBlock && (body.getParent() instanceof ConditionalBlock || body.getParent() instanceof SppServiceCall)) continue;
            if (body instanceof ExecuteBlock || body instanceof TransactionFailureBlock) return false;
        }
        return false;
    }

    private boolean hasRequiredTransfer(List<IServiceBodyStatement> statements) {
        if (statements == null) return false;
        for (var statement : statements) {
            if (statement instanceof SppServiceCall call && call.getCallee() != null && call.getCallee().hasTransferBody()) return true;
            if (statement instanceof ExecuteBlock block && hasRequiredTransfer(block.getExecuteCallList())) return true;
            if (statement instanceof TransactionBlock block && "REQUIRED".equals(block.getPropagation())
                    && hasRequiredTransfer(block.getTransactionCallList())) return true;
        }
        return false;
    }
    private boolean containsChecks(List<IServiceBodyStatement> statements) {
        if (statements == null) return false;
        for (var statement : statements) {
            if (statement instanceof SppServiceCall call && isCheckCall(call)) return true;
            if (statement instanceof ExecuteBlock block && containsChecks(block.getExecuteCallList())) return true;
            if (statement instanceof TransactionBlock block && containsChecks(block.getTransactionCallList())) return true;
            if (statement instanceof ConditionalBlock block && (containsChecks(block.getThenStatements()) || containsChecks(block.getElseStatements()))) return true;
        }
        return false;
    }
    private void appendRepositoryScopeServices(StringBuilder java, List<IServiceBodyStatement> statements, int indent) {
        Set<String> services=new java.util.LinkedHashSet<>();collectRepositoryScopeServices(statements,services);
        if(!services.isEmpty())indent(java,indent).append("public java.util.List<Service> getRepositoryScopeServices() { return java.util.List.of(")
                .append(String.join(",",services)).append("); }\n");
    }
    private void collectRepositoryScopeServices(List<IServiceBodyStatement> statements, Set<String> services) {
        if(statements==null)return;
        for(var statement:statements) {
            if(statement instanceof SppServiceCall call) {
                if(call.getCallee()!=null && call.getCallee().getServiceType()==IConstance.ServiceType.update)services.add(call.getCallee().getFuncName());
                collectRepositoryScopeServices(call.getGuardStatements(),services);
            } else if(statement instanceof ExecuteBlock block)collectRepositoryScopeServices(block.getExecuteCallList(),services);
            else if(statement instanceof ConditionalBlock block){collectRepositoryScopeServices(block.getThenStatements(),services);collectRepositoryScopeServices(block.getElseStatements(),services);}
            else if(statement instanceof TryBlock block){collectRepositoryScopeServices(block.getTryStatements(),services);collectRepositoryScopeServices(block.getCatchStatements(),services);}
            else if(statement instanceof TransactionBlock block && "REQUIRED".equals(block.getPropagation()))collectRepositoryScopeServices(block.getTransactionCallList(),services);
        }
    }
    private void appendBlockExecutor(StringBuilder java, List<IServiceBodyStatement> statements, int indent) {
        indent(java, indent).append("new IExecutor() {\n");
        indent(java, indent + 4).append("public Service getService() { return null; }\n");
        appendRepositoryScopeServices(java,statements,indent+4);
        indent(java, indent + 4).append("public Object[] getArguments() { return new Object[]{ ")
                .append(serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getName).collect(Collectors.joining(","))).append(" }; }\n");
        indent(java, indent + 4).append("public void execute() {\n");
        // A new executor is a Java method boundary; outer block labels cannot be crossed.
        var outer = new java.util.ArrayDeque<>(scenarioBlocks); scenarioBlocks.clear();
        try { appendScenarioBlock(java, statements, indent + 8); }
        finally { scenarioBlocks.clear(); scenarioBlocks.addAll(outer); }
        indent(java, indent + 4).append("}\n");
        indent(java, indent).append("}");
    }

    private String hostedPushGroup() {
        if (!isDeclaredQuantumService() || declaringDomain == null || declaringDomain.getRuleBlock() == null) return null;
        return declaringDomain.getRuleBlock().getPushGroups().stream().filter(group -> group.services().contains(getFuncName()))
                .map(group -> group.name()).findFirst().orElse(null);
    }

    public String getHostedPushInterface() {
        return hostedPushGroup() == null ? "" : ", com.servpp.service.transaction.HostedPushBinding.GeneratedService";
    }

    public String getHostedPushBindingMethod() {
        String group = hostedPushGroup();
        if (group == null) return "";
        return "@Override public boolean hasHostedPushBinding() { return "
                + "com.servpp.service.transaction.HostedPushBinding.isBound(\"" + getDomainName() + "\", \""
                + group + "\"); }";
    }

    public String getHostedPushInvocationStatement() {
        String group = hostedPushGroup();
        if (group == null) return "";
        String names = serviceBody.getSppLocalVarList().stream().map(argument -> "\"" + argument.getName() + "\"")
                .collect(Collectors.joining(", "));
        return "if (com.servpp.service.transaction.HostedPushBinding.invoke(\"" + getDomainName() + "\", \""
                + group + "\", \"" + getFuncName() + "\", new String[]{ " + names + " }, new Object[]{ "
                + getParameterNamesJava() + " })) return;";
    }

    /** An endpoint that reads {@code collection.field} becomes a function of the member; the runtime applies it to each member. */
    private static String perMember(com.servpp.lang.models.app.expr.NumericJavaRenderer renderer, QuantumCallBound bound,
                                    com.servpp.lang.models.app.expr.IExpression endpoint, boolean perMember) {
        var element = (SppClass) bound.participant.getType();
        String value = renderer.boundEndpoint(endpoint, element.getField(bound.property));
        if (!perMember) return value;
        return "com.servpp.service.transaction.QuantumInvocationBounds.perMember((" + renderer.elementJavaType(element) + " "
                + com.servpp.lang.models.app.expr.BusinessCalculationValidator.BOUND_MEMBER + ") -> (Object) (" + value + "))";
    }

    private String quantumBoundsExpression(SppServiceCall call) {
        var renderer = new com.servpp.lang.models.app.expr.NumericJavaRenderer(this);
        String intervals = call.getQuantumBounds().stream().map(bound ->
            "new com.servpp.service.transaction.QuantumInvocationBounds.Bound("
            + NameUtil.getNameCall(bound.participantPath) + ", \"" + bound.property + "\", "
            + perMember(renderer, bound, bound.minimum, bound.perMemberMinimum)
            + ", " + perMember(renderer, bound, bound.maximum, bound.perMemberMaximum)
            + ", " + renderer.boundAdapter(((SppClass) bound.participant.getType()).getField(bound.property)) + ")")
            .collect(Collectors.joining(", "));
        return "java.util.List.of(" + intervals + ")";
    }

    private String scenarioInvocation(SppServiceCall call) {
        var callee = call.getCallee();
        String value = SharedPlayerBinding.invocation(callee.getFuncName() + "." + callee.getFuncName(),
                call.getSppParameterList().stream().map(SppParameter::getNameCall).toList(),
                callee.getServiceBody().getSppLocalVarList(), call.getSharedPlayerBindings(), callee.getServiceType() == IConstance.ServiceType.query);
        value = transactionQueryInvocation(call, value);
        if (call.getResultTarget()!=null) {
            SppLocalVar result=call.getCallee().getReturns().getSppLocalVarList().get(0);
            value += ".get" + NameUtil.firstToLowerCase(result.getName(),false) + "()";
            value = NameUtil.getNameCall(call.getResultTarget(),true) + "(" + value + ")";
        }
        var blankKeys = call.getBoundReadKeys().stream().filter(SppServiceCall.BoundReadKey::blank).toList();
        if (!blankKeys.isEmpty()) {
            String first = blankKeys.get(0).target();
            String participant = first.substring(0, first.indexOf('.'));
            String paths = blankKeys.stream().map(key -> "\"" + key.target().substring(participant.length() + 1) + "\"")
                    .collect(Collectors.joining(", "));
            value = "com.servpp.service.repository.BlankReadKeys.execute(" + participant + ", java.util.Set.of("
                    + paths + "), () -> " + value + ")";
        }
        String site=getDomainName()+"."+getFuncName()+":"+call.getInvocationOrdinal();
        var keys = call.getBoundReadKeys();
        var invocation = new StringBuilder("com.servpp.service.runtime.DomainServiceRouter.atCallSite(\"")
                .append(site).append("\", () -> { ");
        var position = sourceOf(call);
        if (position != null) invocation.append("com.servpp.service.trace.ExecutionTrace.at(\"")
                .append(position.id()).append("\", () -> { ");

        for (int index = 0; index < keys.size(); index++) {
            invocation.append("var $sppReadKey").append(index).append(" = ")
                    .append(keys.get(index).javaValue()).append("; ");
        }
        appendReadKeys(invocation, keys, false);
        if (!call.getUniquePredicatePaths().isEmpty()) {
            var target = call.getSppParameterList().get(0).getName();
            var paths = new java.util.StringJoiner(", ");
            var values = new java.util.StringJoiner(", ");
            for (int index = 0; index < keys.size(); index++) {
                String path = keys.get(index).target().substring(target.length() + 1);
                if (call.getUniquePredicatePaths().contains(path)) {
                    paths.add("\"" + path + "\"");
                    String keyValue = "$sppReadKey" + index;
                    var declared = path.contains(".") || keys.get(index).field() == null || keys.get(index).field().getParent() == null
                            ? null : blankKeyLiteral(keys.get(index).field().getParent().getName(), path);
                    if (declared != null && !keys.get(index).blank()) keyValue = declared + ".canonicalize(" + keyValue + ")";
                    if (keys.get(index).blank() && !call.isPrimaryKeyCovered())
                        keyValue = "com.servpp.service.repository.BlankReadKeys.predicateValue(" + keyValue + ")";
                    values.add(keyValue);
                }
            }
            value = "com.servpp.service.repository.UniqueRead.execute(" + NameUtil.getNameCall(target)
                    + ", java.util.List.of(" + paths + "), java.util.Arrays.asList(" + values + "), "
                    + call.isPrimaryKeyCovered() + ", " + call.getUniqueCodeJava() + ", () -> " + value + ")";
        }
        invocation.append(value).append("; ");
        appendReadKeys(invocation, keys, true);
        if (position != null) invocation.append("}); ");
        return invocation.append("})").toString();
    }

    private void appendReadKeys(StringBuilder java, List<SppServiceCall.BoundReadKey> keys, boolean restore) {
        var initialized = new java.util.HashSet<String>();
        for (int index = 0; index < keys.size(); index++) {
            var key = keys.get(index);
            for (var parent : key.parents()) {
                if (initialized.add(parent.path())) {
                    java.append("if (").append(NameUtil.getNameCall(parent.path())).append(" == null) ")
                            .append(NameUtil.getNameCall(parent.path(), true)).append("(new ").append(parent.type()).append("()); ");
                }
            }
            if (restore) {
                java.append("if (!java.util.Objects.equals(").append(NameUtil.getNameCall(key.target()))
                        .append(", $sppReadKey").append(index).append(")) ");
            }
            java.append(NameUtil.getNameCall(key.target(), true)).append("($sppReadKey").append(index).append("); ");
        }
    }

    private static boolean hasQuantumFields(SppCompilationUnit type) {
        return type instanceof SppClass participant && participant.getSppFieldList().stream().anyMatch(SppField::isQuantum);
    }

    /** Whether a query requires a database lock in its enclosing source transaction. */
    public boolean requiresLockedQuery(SppServiceCall call) {
        SppService provider=call.getCallee();
        while (provider!=null && provider.localServiceProvider!=null) provider=provider.localServiceProvider;
        if (provider==null || provider.serviceType!=IConstance.ServiceType.query || provider.scopeItem==null) return false;
        TransactionBlock boundary = queryTransaction(call);
        if (boundary==null) return false;
        Set<String> mutations=new LinkedHashSet<>();
        collectOrdinarySceneMutations(boundary.getTransactionCallList(),mutations);
        for (var rule : provider.scopeItem.getRepositoryHydrationRules()) {
            String[] target=rule.responseMethodName().split("\\.",2);
            var parameters=provider.serviceBody.getSppLocalVarList();
            for (int index=0;index<parameters.size() && index<call.getSppParameterList().size();index++) {
                if (!parameters.get(index).getName().equals(target[0])) continue;
                String path=call.getSppParameterList().get(index).getName()+(target.length==2?"."+target[1]:"");
                var participant=serviceBody.getQualifieField(path);
                if (participant==null || !hasQuantumFields(participant.getType()) || mutations.stream().anyMatch(changed ->
                        changed.equals(path) || changed.startsWith(path+".") || path.startsWith(changed+"."))) return true;
            }
        }
        return false;
    }
    private String transactionQueryInvocation(SppServiceCall call, String invocation) {
        SppService provider = call.getCallee();
        while (provider != null && provider.localServiceProvider != null) provider = provider.localServiceProvider;
        if (provider == null || provider.serviceType != IConstance.ServiceType.query || provider.scopeItem == null) return invocation;
        TransactionBlock transaction = queryTransaction(call);
        if (transaction == null) return invocation;
        Set<String> mutations = new LinkedHashSet<>();
        collectOrdinarySceneMutations(transaction.getTransactionCallList(), mutations);
        List<String> participants = new ArrayList<>(), policies = new ArrayList<>();
        for (var rule : provider.scopeItem.getRepositoryHydrationRules()) {
            String[] target = rule.responseMethodName().split("\\.", 2);
            var parameters = provider.serviceBody.getSppLocalVarList();
            for (int index = 0; index < parameters.size(); index++) {
                if (!parameters.get(index).getName().equals(target[0]) || index >= call.getSppParameterList().size()) continue;
                String path = call.getSppParameterList().get(index).getName() + (target.length == 2 ? "." + target[1] : "");
                var participant = serviceBody.getQualifieField(path);
                if (participant == null || !hasQuantumFields(participant.getType())) continue;
                participants.add(NameUtil.getNameCall(path));
                policies.add(Boolean.toString(mutations.stream().anyMatch(changed -> changed.equals(path)
                        || changed.startsWith(path + ".") || path.startsWith(changed + "."))));
            }
        }
        if (participants.isEmpty()) return invocation;
        return "com.servpp.service.repository.TransactionQueryReads.execute(new Object[]{" + String.join(",", participants)
                + "}, new boolean[]{" + String.join(",", policies) + "}, () -> " + invocation + ")";
    }

    private TransactionBlock queryTransaction(SppServiceCall call) {
        TransactionBlock boundary = null;
        for (var parent = call.getParent(); parent != null; parent = parent.getParent()) {
            if (parent instanceof TransactionBlock block) {
                boundary = block;
                if (!"REQUIRED".equals(block.getPropagation())) break;
            }
        }
        return boundary;
    }

    private void collectOrdinarySceneMutations(List<IServiceBodyStatement> statements, Set<String> paths) {
        if (statements == null) return;
        for (var statement : statements) {
            if (statement instanceof SppServiceCall call) {
                if (call.getCallee() != null) mapOrdinaryMutations(call.getCallee(),
                        call.getSppParameterList().stream().map(parameter -> parameter.getName()).toList(), paths);
                collectOrdinarySceneMutations(call.getGuardStatements(), paths);
            } else if (statement instanceof ConditionalBlock branch) {
                collectOrdinarySceneMutations(branch.getThenStatements(), paths);
                collectOrdinarySceneMutations(branch.getElseStatements(), paths);
            } else if (statement instanceof TryBlock block) {
                collectOrdinarySceneMutations(block.getTryStatements(), paths);
                collectOrdinarySceneMutations(block.getCatchStatements(), paths);
            } else if (statement instanceof ExecuteBlock block) collectOrdinarySceneMutations(block.getExecuteCallList(), paths);
            else if (statement instanceof TransactionBlock block && !"REQUIRES_NEW".equals(block.getPropagation()))
                collectOrdinarySceneMutations(block.getTransactionCallList(), paths);
        }
    }

    private static void mapOrdinaryMutations(SppService service, List<String> arguments, Set<String> paths) {
        mapOrdinaryMutations(service, arguments, paths, new java.util.HashSet<>());
    }

    private static void mapOrdinaryMutations(SppService service, List<String> arguments, Set<String> paths, Set<SppService> visiting) {
        var parameters = service.serviceBody.getSppLocalVarList();
        for (String mutation : service.ordinaryMutationPaths(visiting))
            for (int index = 0; index < parameters.size() && index < arguments.size(); index++) {
                String name = parameters.get(index).getName();
                if (mutation.equals(name) || mutation.startsWith(name + "."))
                    paths.add(arguments.get(index) + mutation.substring(name.length()));
            }
    }

    private Set<String> ordinaryMutationPaths(Set<SppService> visiting) {
        Set<String> paths = new LinkedHashSet<>();
        if (!visiting.add(this)) return paths;
        if (localServiceProvider != null) {
            mapOrdinaryMutations(localServiceProvider, serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getName).toList(), paths, visiting);
        } else if (serviceType == IConstance.ServiceType.calculate || serviceType == IConstance.ServiceType.update) {
            if (expressions != null) for (var expression : expressions) {
                if (!(expression.getOperation() instanceof IAssignOperation) || !(expression.getLeft() instanceof Reference reference)) continue;
                SppLocalVar field = reference instanceof com.servpp.lang.models.app.expr.CalculationReference resolved
                        ? resolved.field : serviceBody.getQualifieField(reference.getValue());
                if (field == null || field.isQuantum()) continue;
                String path = reference.getValue();
                int separator = path.lastIndexOf('.');
                if (separator < 0) continue;
                if (reference instanceof com.servpp.lang.models.app.expr.CalculationReference resolved && resolved.local) {
                    if (resolved.root != null) for (var parameter : serviceBody.getSppLocalVarList())
                        if (parameter.getType().equals(resolved.root.getType())) paths.add(parameter.getName());
                } else paths.add(path.substring(0, separator));
            }
            collectOrdinaryCalculationCalls(getDeclaredJavaStatements(), paths, visiting);
        }
        visiting.remove(this);
        return paths;
    }

    private static void collectOrdinaryCalculationCalls(List<IJavaStatement> statements, Set<String> paths, Set<SppService> visiting) {
        if (statements == null) return;
        for (var statement : statements) {
            if (statement instanceof com.servpp.lang.models.app.expr.CalculationServiceCall call && call.callee != null)
                mapOrdinaryMutations(call.callee, call.resolvedArguments.stream().map(Reference::getValue).toList(), paths, visiting);
            if (statement instanceof com.servpp.lang.models.app.expr.CalculationControl control)
                collectOrdinaryCalculationCalls(control.children(), paths, visiting);
            if (statement instanceof com.servpp.lang.models.app.expr.CalculationRule branch) {
                collectOrdinaryCalculationCalls(branch.getWhenTrue(), paths, visiting); collectOrdinaryCalculationCalls(branch.getWhenFalse(), paths, visiting);
            }
        }
    }

    private int invocationSequence;
    public int allocateInvocationOrdinal() { return invocationSequence++; }

    private final Map<String,String> caughtScenarioFailures=new LinkedHashMap<>();
    private int caughtScenarioSequence;
    private String failureVariable(String prefix) {
        String name;
        do { name=prefix + caughtScenarioSequence++; } while(getLocalVar(name)!=null);
        return name;
    }
    private void appendTry(StringBuilder java,TryBlock block,int indent) {
        String original=failureVariable("$sppCaught"), secondary=failureVariable("$sppHandlerFailure");
        indent(java,indent).append("try {\n");
        for(var member:block.getTryStatements()) { appendScenarioStatement(java,member,indent+4); }
        indent(java,indent).append("} catch (RuntimeException | Error ").append(original).append(") {\n");
        indent(java,indent+4).append("try {\n");
        indent(java,indent+8).append("com.servpp.service.scenario.ScenarioFailures.describe(")
                .append(original).append(", ")
                .append(NameUtil.getNameCall(block.getFailureTarget())).append(");\n");
        caughtScenarioFailures.put(block.getFailureTarget(),original);
        try { for(var member:block.getCatchStatements()) { appendScenarioStatement(java,member,indent+8); } }
        finally { caughtScenarioFailures.remove(block.getFailureTarget()); }
        indent(java,indent+4).append("} catch (RuntimeException | Error ").append(secondary).append(") {\n");
        indent(java,indent+8).append("if (").append(secondary).append(" != ").append(original).append(") ")
                .append(original).append(".addSuppressed(").append(secondary).append(");\n");
        indent(java,indent+8).append("throw ").append(original).append(";\n");
        indent(java,indent+4).append("}\n");
        indent(java,indent).append("}\n");
    }

    private record SchedulingInputs(Set<String> participants, Set<String> storageTypes) {
        boolean overlaps(SchedulingInputs other) {
            return participants.stream().anyMatch(path -> other.participants.stream().anyMatch(
                    input -> path.equals(input) || path.startsWith(input + ".") || input.startsWith(path + ".")))
                    || storageTypes.stream().anyMatch(other.storageTypes::contains);
        }
    }

    private SchedulingInputs schedulingInputs(SppServiceCall call) {
        var callee = call.getCallee();
        while (callee.getLocalServiceProvider() != null) callee = callee.getLocalServiceProvider();
        Set<String> participants = new LinkedHashSet<>();
        Set<String> storageTypes = new LinkedHashSet<>();
        for (var parameter : call.getSppParameterList()) {
            String path = parameter.getName();
            participants.add(path);
            var participant = serviceBody.getQualifieField(path);
            if (participant != null && participant.getType() instanceof SppClass type)
                storageTypes.add(type.getReferenceSource() == null
                        ? getDomainName() + "." + type.getName() : type.getReferenceSource());
        }
        call.getBoundReadKeys().stream().map(SppServiceCall.BoundReadKey::sourcePath)
                .filter(java.util.Objects::nonNull).forEach(participants::add);
        if (call.getResultTarget() != null) participants.add(call.getResultTarget());
        for (var bound : call.getQuantumBounds()) {
            UnusedParticipantWarnings.expression(bound.minimum, participants);
            UnusedParticipantWarnings.expression(bound.maximum, participants);
        }
        if (callee.scopeItem != null) {
            for (var rule : callee.scopeItem.getPersistenceRules())
                storageTypes.add(storageType(callee, rule.objectType()));
            for (var rule : callee.scopeItem.getRepositoryHydrationRules())
                storageTypes.add(storageType(callee, rule.objectType()));
        }
        // A played quantum position can share storage with an ordinary write on a Reference.
        for (var endpoints : callee.quantumEndpoints.values())
            for (var endpoint : endpoints) storageTypes.add(endpoint.storageType());
        return new SchedulingInputs(participants, storageTypes);
    }

    private static String storageType(SppService callee, String type) {
        return type.contains(".") ? type : callee.getDomainName() + "." + type;
    }

    private boolean schedulableLocalCall(IServiceBodyStatement statement) {
        if (!(statement instanceof SppServiceCall call) || isCheckCall(call) || call.getCallee() == null) return false;
        var callee = call.getCallee();
        return callee.getType() == IConstance.CompilationUnitType.atomicservice
                && (callee.getServiceType() != IConstance.ServiceType.update || preparedOrdinaryUpdate(call) || quantumUpdate(call));
    }

    private List<IServiceBodyStatement> localQuantumFirst(List<IServiceBodyStatement> statements) {
        var ordered = new ArrayList<>(statements);
        int lastQuantum = -1;
        for (int index = ordered.size() - 1; index >= 0; index--) {
            var statement = ordered.get(index);
            if (!schedulableLocalCall(statement)) {
                lastQuantum = -1;
                continue;
            }
            var call = (SppServiceCall) statement;
            if (quantumUpdate(call) && lastQuantum < 0) {
                lastQuantum = index;
            } else if (lastQuantum >= 0 && preparedOrdinaryUpdate(call)) {
                var inputs = schedulingInputs(call);
                // Moving a save past a producer could change the values it persists. Moving
                // it past a consumer could hide a participant or a row that consumer needs.
                boolean required = false;
                for (int later = index + 1; later <= lastQuantum && !required; later++)
                    required = inputs.overlaps(schedulingInputs((SppServiceCall) ordered.get(later)));
                if (!required) {
                    ordered.remove(index);
                    ordered.add(lastQuantum--, call);
                }
            }
        }
        return ordered;
    }

    /** Resolved order shared by backends that execute a source transaction on one local connection. */
    public List<IServiceBodyStatement> transactionStatementsInSourceOrder(TransactionBlock boundary) {
        return "LOCAL".equals(boundary.getDeclaredMode())
                ? localTransactionStatements(boundary) : boundary.getTransactionCallList();
    }

    private List<IServiceBodyStatement> localTransactionStatements(TransactionBlock boundary) {
        var statements = new ArrayList<IServiceBodyStatement>();
        for (var statement : boundary.getTransactionCallList()) {
            if (statement instanceof TransactionBlock child && "REQUIRED".equals(child.getPropagation())
                    && "LOCAL".equals(child.getDeclaredMode()) && !containsChecks(child.getTransactionCallList())) {
                statements.addAll(localTransactionStatements(child));
            } else statements.add(statement);
        }
        return localQuantumFirst(statements);
    }

    private List<IServiceBodyStatement> readyQuantumFirst(List<IServiceBodyStatement> statements) {
        if (statements == null) return null;
        if (!statements.isEmpty()) {
            var boundary = enclosingTransaction(statements.get(0));
            if (boundary != null && "LOCAL".equals(boundary.getDeclaredMode())) return localQuantumFirst(statements);
        }
        var result = new ArrayList<IServiceBodyStatement>();
        var pending = new ArrayList<SppServiceCall>();
        for (var statement : statements) {
            if (statement instanceof SppServiceCall call && insideParallelTransaction(call)
                    && !"LOCAL".equals(enclosingTransaction(call).getDeclaredMode())
                    && (preparedOrdinaryUpdate(call) || quantumUpdate(call))) pending.add(call);
            else { flushReadyCalls(pending, result); result.add(statement); }
        }
        flushReadyCalls(pending, result); return result;
    }
    private void flushReadyCalls(List<SppServiceCall> pending, List<IServiceBodyStatement> result) {
        pending.stream().filter(call -> quantumUpdate(call)).forEach(result::add);
        pending.stream().filter(call -> !quantumUpdate(call)).forEach(result::add);
        pending.clear();
    }
    private boolean quantumUpdate(SppServiceCall call) {
        var callee = call.getCallee();
        if (callee == null) return false;
        while (callee.getLocalServiceProvider() != null) callee = callee.getLocalServiceProvider();
        if (callee.getServiceType() != IConstance.ServiceType.update) return false;
        return callee.isDeclaredQuantumService() || !callee.getQuantumServiceAttributes().isEmpty();
    }
    private boolean preparedOrdinaryUpdate(SppServiceCall call) {
        var callee = call.getCallee();
        if (callee == null || callee.getServiceType() != IConstance.ServiceType.update
                || callee.isDeclaredQuantumService() || !callee.getQuantumServiceAttributes().isEmpty()) return false;
        while (callee.getLocalServiceProvider() != null) callee = callee.getLocalServiceProvider();
        return !callee.hasBusinessImplementation() && !callee.isDeclaredQuantumService()
                && callee.getQuantumServiceAttributes().isEmpty();
    }
    private boolean insideParallelTransaction(IServiceBodyStatement statement) {
        for (ServiceBaseBody body = statement.getParent(); body != null; body = body.getParent()) {
            if (body instanceof TransactionBlock block) return block.isParallelOrdinaryUpdates();
            if (body instanceof ExecuteBlock block && block.getScenarioType() == IConstance.ScenarioType.serial) return false;
        }
        return false;
    }
    private boolean insideDeclaredTransaction(IServiceBodyStatement statement) {
        return enclosingTransaction(statement) != null;
    }
    private TransactionBlock enclosingTransaction(IServiceBodyStatement statement) {
        for (ServiceBaseBody body = statement.getParent(); body != null; body = body.getParent())
            if (body instanceof TransactionBlock block) return block;
        return null;
    }

    private void appendScenarioStatement(StringBuilder java, IServiceBodyStatement statement, int indent) {
        SppSourcePosition position = sourceOf(statement);
        if (position != null) java.append(position.start());
        renderScenarioStatement(java, statement, indent);
        if (position != null) java.append(SppSourcePosition.END).append('\n');
    }

    private void renderScenarioStatement(StringBuilder java, IServiceBodyStatement statement, int indent) {
        if (statement instanceof TransactionFailureBlock failureBlock) {
            indent(java, indent).append("com.servpp.service.transaction.TransactionFailureHandling.execute(ResultInfo, ")
                    .append(NameUtil.getNameCall(failureBlock.getContractTarget())).append(", () -> {\n");
            var straight = straightPlan(failureBlock.getTransaction());
            if (straight != null) appendStraightTransaction(java, failureBlock.getTransaction(), straight, indent + 4);
            else appendTransactionGroup(java, failureBlock.getTransaction(), indent + 4, true);
            indent(java, indent).append("}, () -> {\n");
            appendScenarioBlock(java, failureBlock.getFailureHandler().getExecuteCallList(), indent + 4);
            indent(java, indent).append("});\n");
        } else if (statement instanceof ScenarioThrow rethrow) {
            indent(java,indent).append("throw ").append(caughtScenarioFailures.get(rethrow.getTarget())).append(";\n");
        } else if (statement instanceof TryBlock block) {
            appendTry(java,block,indent);
        } else if (statement instanceof SppServiceCall serviceCall) {
            if (isCheckCall(serviceCall)) { appendCheck(java, serviceCall, indent, false); return; }
            if (serviceCall.getCallee().getType() == IConstance.CompilationUnitType.atomicservice
                    && (serviceCall.getCallee().getServiceType() == IConstance.ServiceType.update || quantumUpdate(serviceCall))
                    && insideDeclaredTransaction(statement)) {
                indent(java, indent).append("com.servpp.service.transaction.SourceTransactionUpdates.execute(\n");
                appendExecutor(java, serviceCall, indent + 4);
                java.append(");\n");
            } else {
                indent(java, indent).append(scenarioInvocation(serviceCall)).append(";\n");
            }
        } else if (statement instanceof ConditionalBlock conditional) {
            appendConditional(java, conditional, indent);
        } else if (statement instanceof ExecuteBlock executeBlock) {
            appendExecuteGroup(java, executeBlock.getUpperType(), executeBlock.getExecuteCallList(), indent, true);
        } else if (statement instanceof TransactionBlock transactionBlock) {
            appendTransactionGroup(java, transactionBlock, indent, true);
        }
    }

    private void appendExecutor(StringBuilder java, IServiceBodyStatement statement, int indent) {
        if (statement instanceof TransactionFailureBlock || statement instanceof TryBlock || statement instanceof ScenarioThrow) {
            indent(java,indent).append("new IExecutor() {\n");
            indent(java,indent+4).append("public Service getService() { return null; }\n");
            appendRepositoryScopeServices(java, List.of(statement), indent + 4);
            indent(java,indent+4).append("public void execute() {\n");
            appendScenarioStatement(java,statement,indent+8);
            indent(java,indent+4).append("}\n");
            indent(java,indent).append("}");
        } else if (statement instanceof SppServiceCall serviceCall) {
            if (isCheckCall(serviceCall)) { appendBlockExecutor(java, List.of(serviceCall), indent); return; }
            indent(java, indent).append("new IExecutor() {\n");
            indent(java, indent + 4).append("@Override\n");
            indent(java, indent + 4).append("public Service getService() {\n");
            indent(java, indent + 8).append("return ").append(serviceCall.getCallee().getFuncName()).append(";\n");
            indent(java, indent + 4).append("}\n\n");
            indent(java, indent + 4).append("@Override\n");
            if (insideParallelTransaction(serviceCall) && serviceCall.getCallee().getServiceType() == IConstance.ServiceType.update) {
                indent(java, indent + 4).append("public com.servpp.service.transaction.TransactionMode getTransactionModeHint() { return com.servpp.service.transaction.TransactionMode.")
                        .append(serviceCall.getCallee().getTransactionModeName()).append("; }\n");
                indent(java, indent + 4).append("@Override\n");
            }
            if (preparedOrdinaryUpdate(serviceCall)) {
                indent(java, indent + 4).append("public boolean isPreparedOrdinaryUpdate() { return true; }\n");
                indent(java, indent + 4).append("public void prepareForParallelExecution() {\n");
                var callee = serviceCall.getCallee();
                if (callee.getScopeItem() != null) for (var number : callee.getScopeItem().getBusinessNumbers()) {
                    indent(java, indent + 8).append("com.servpp.service.runtime.BusinessNumbering.assign(")
                        .append(serviceCall.getSppParameterList().get(number.target().argumentIndex()).getNameCall())
                        .append(", \"").append(number.target().getObjectIdPath()).append("\", \"")
                        .append(number.prefix()).append("\");\n");
                }
                indent(java, indent + 4).append("}\n");
                indent(java, indent + 4).append("@Override\n");
            }
            if (quantumUpdate(serviceCall)) {
                indent(java, indent + 4).append("public boolean isQuantumUpdate() { return true; }\n");
                indent(java, indent + 4).append("@Override\n");
            }
            indent(java, indent + 4).append("public Object[] getArguments() {\n");
            indent(java, indent + 8).append("return new Object[]{ ")
                    .append(joinScenarioArguments(serviceCall)).append(" };\n");
            indent(java, indent + 4).append("}\n\n");
            if (!serviceCall.getSharedPlayerBindings().isEmpty()) {
                indent(java, indent + 4).append("@Override\n");
                indent(java, indent + 4).append("public com.servpp.service.runtime.LocalDomainServices.RoleArgument[] getRoleArguments() {\n");
                indent(java, indent + 8).append("return ").append(SharedPlayerBinding.roleArguments(
                        serviceCall.getCallee().getServiceBody().getSppLocalVarList(),
                        serviceCall.getSharedPlayerBindings())).append(";\n");
                indent(java, indent + 4).append("}\n\n");
            }
            indent(java, indent + 4).append("@Override\n");
            if (!serviceCall.getQuantumBounds().isEmpty()) {
                indent(java, indent + 4).append("public java.util.List<com.servpp.service.transaction.QuantumInvocationBounds.Bound> getQuantumBounds() {\n");
                indent(java, indent + 8).append("return ").append(quantumBoundsExpression(serviceCall)).append(";\n");
                indent(java, indent + 4).append("}\n");
                indent(java, indent + 4).append("@Override\n");
            }
            indent(java, indent + 4).append("public void execute() {\n");
            indent(java, indent + 8).append(SppSourcePosition.wrap(sourceOf(serviceCall),
                    scenarioInvocation(serviceCall) + ";"));
            indent(java, indent + 4).append("}\n");
            indent(java, indent).append("}");
        } else if (statement instanceof ConditionalBlock conditional) {
            indent(java, indent).append("new IExecutor() {\n");
            indent(java, indent + 4).append("public Service getService() { return null; }\n");
            appendRepositoryScopeServices(java,List.of(conditional),indent+4);
            indent(java, indent + 4).append("public void execute() {\n");
            var outer = new java.util.ArrayDeque<>(scenarioBlocks); scenarioBlocks.clear();
            try { appendScenarioBlock(java, List.of(conditional), indent + 8); }
            finally { scenarioBlocks.clear(); scenarioBlocks.addAll(outer); }
            indent(java, indent + 4).append("}\n");
            indent(java, indent).append("}");
        } else if (statement instanceof ExecuteBlock executeBlock) {
            appendExecuteGroup(java, executeBlock.getUpperType(), executeBlock.getExecuteCallList(), indent, false);
        } else if (statement instanceof TransactionBlock transactionBlock) {
            appendTransactionGroup(java, transactionBlock, indent, false);
        }
    }

    private void appendExecuteGroup(StringBuilder java, String groupType,
                                    List<IServiceBodyStatement> statements, int indent, boolean execute) {
        if ("Serial".equals(groupType)) {
            if (execute) appendScenarioBlock(java, statements, indent);
            else appendBlockExecutor(java, statements, indent);
            return;
        }
        indent(java, indent).append("new I").append(groupType).append("ExecuteGroup() {\n");
        appendGroupExecutors(java, statements, indent);
        indent(java, indent).append("}");
        if (execute) {
            java.append(".execute();");
        }
        java.append("\n");
    }

    private void appendConditional(StringBuilder java, ConditionalBlock block, int indent) {
        String condition = new com.servpp.lang.models.app.expr.NumericJavaRenderer(this)
                .condition(block.getCondition());
        indent(java, indent).append("if (").append(SppSourcePosition.condition(sourceOf(block), condition)).append(") {\n");
        appendTransparentBody(java, block.getThenStatements(), indent);
        indent(java, indent).append("}");
        if (!block.getElseStatements().isEmpty()) {
            java.append(" else {\n");
            appendTransparentBody(java, block.getElseStatements(), indent);
            indent(java, indent).append("}");
        }
        java.append("\n");
    }

    private void appendTransactionGroup(StringBuilder java,
                                        TransactionBlock block, int indent, boolean execute) {
        indent(java, indent).append("new ITransactionGroup() {\n");
        if (block.isParallelOrdinaryUpdates()) indent(java, indent + 4).append("@Override public boolean parallelOrdinaryUpdates() { return true; }\n");
        if (block.isSourcePlan()) indent(java, indent + 4).append("@Override public boolean usesSourceTransactionPlan() { return true; }\n");
        if (block.getDeclaredMode() != null) {
            indent(java, indent + 4).append("@Override\n");
            indent(java, indent + 4).append("public com.servpp.service.transaction.TransactionMode getDeclaredTransactionMode() {\n");
            indent(java, indent + 8).append("return com.servpp.service.transaction.TransactionMode.")
                    .append(block.getDeclaredMode()).append(";\n");
            indent(java, indent + 4).append("}\n");
        }
        indent(java, indent + 4).append("@Override public com.servpp.service.transaction.TransactionPropagation getPropagation() { return com.servpp.service.transaction.TransactionPropagation.")
                .append(block.getPropagation()).append("; }\n");
        var statements = transactionStatementsInSourceOrder(block);
        if (containsChecks(statements)) {
            indent(java, indent + 4).append("public IExecutor[] getServices() { return new IExecutor[]{\n");
            appendBlockExecutor(java, statements, indent + 8);
            java.append("\n"); indent(java, indent + 4).append("}; }\n");
        } else appendGroupExecutors(java, statements, indent);
        indent(java, indent).append("}");
        if (execute) {
            java.append(".execute();");
        }
        java.append("\n");
    }


    // ---------------------------------------------------------------------------------------------------------------
    // Straight-line LOCAL scenario path (APP scenarioPath: straight). A declared LOCAL transaction whose steps are
    // lock reads, plain calculates and versioned upserts of typed APP tables runs as plain typed code: direct reads,
    // the business code of the calculates, versioned writes and one commit. Anything else keeps the generic path.
    // ---------------------------------------------------------------------------------------------------------------
    private final StringBuilder straightMembers = new StringBuilder();
    private int straightSequence;

    private static final class StraightPlan {
        final List<Object> steps = new ArrayList<>();
        final Map<String, String> serviceFields = new LinkedHashMap<>();   // handler field -> Simple class
        final Map<String, String> locked = new LinkedHashMap<>();          // scenario variable -> entity
        final List<String> writeFields = new ArrayList<>();
        final List<String> writeArguments = new ArrayList<>();
    }
    private record StraightRead(String variable, String tableClass, boolean forUpdate, String service, String resource) { }
    private record StraightCalc(String field, String simple, String arguments, String service, String resource) { }
    private record StraightWrite(String argument, String entity, String tableClass, String service, String resource) { }
    private record StraightIf(String condition, List<Object> then, List<Object> otherwise) { }

    /** Generated members of the scenario class for its straight-line transactions (empty when there are none). */
    public String getStraightScenarioMembers() {
        if (declaringDomain == null || !declaringDomain.getRuleBlock().isStraightScenarioPath()) return "";
        getScenarioBodyJava();
        return straightMembers.toString();
    }

    /** The business body of an atomic calculate without trace, role binding or entry checks, for straight-line callers. */
    public String getStraightCalculateMethod() {
        if (declaringDomain == null || !declaringDomain.getRuleBlock().isStraightScenarioPath()) return "";
        if (!straightCalculable()) return getDirectQuantumMethod();
        var m = new StringBuilder();
        m.append("    public void $sppStraight(").append(getParameterSignatureJava()).append(") {\n");
        String scopeStart = getArrayRetirementScopeStart();
        if (!scopeStart.isEmpty()) m.append(scopeStart).append('\n');
        for (var statement : getPhysicalJavaStatements()) m.append("        ").append(statement.getJavaStatement()).append('\n');
        String retirement = getArrayRetirementStatement();
        if (!retirement.isBlank()) m.append(retirement).append('\n');
        String scopeEnd = getArrayRetirementScopeEnd();
        if (!scopeEnd.isEmpty()) m.append(scopeEnd).append('\n');
        return m.append("    }\n").toString() + getDirectQuantumMethod();
    }

    private boolean plainStraightScope() {
        var scope = scopeItem;
        if (scope == null) return true;
        return scope.getPersistenceRules().isEmpty() && scope.getPersistenceVersions().isEmpty()
                && scope.getObjectSnapshotRules().isEmpty() && scope.getBusinessNumbers().isEmpty()
                && scope.getIdempotencyKeyPaths().isEmpty() && scope.getTccReservationRules().isEmpty()
                && scope.getCompensationServiceNames().isEmpty() && scope.getRemoteCompensationServiceNames().isEmpty()
                && scope.getRecordValues().isEmpty() && scope.getPendingRepositoryQueries().isEmpty()
                && !scope.isBusinessManagedIdempotency() && scope.isLocal() && !scope.isAsync()
                && (scope.getTransactionType() == null || scope.getTransactionType() == IConstance.TransactionType.db
                    || scope.getTransactionType() == IConstance.TransactionType.at)
                && technicalBindings.isEmpty() && localServiceProvider == null;
    }

    private boolean straightCalculable() {
        boolean result = straightCalculable0();
        if (!result && STRAIGHT_DEBUG) System.err.println("straight: calculate " + getFuncName() + " not calculable: type=" + serviceType + " impl=" + hasBusinessImplementation()
                + " plain=" + plainStraightScope() + " hydrationFree=" + scopeItemHydrationFree() + " pushdown=" + hasPushdownDeclaration()
                + " quantum=" + isDeclaredQuantumService() + " hydr=[" + getRoleHydrationStatement() + "] persist=[" + getPersistenceCompletionStatement() + "] bind=" + roleBindings.size());
        return result;
    }
    private boolean straightCalculable0() {
        if (serviceType != IConstance.ServiceType.calculate && !(serviceType == IConstance.ServiceType.check && directDomain())
                || getType() != IConstance.CompilationUnitType.atomicservice
                || !hasBusinessImplementation() || !plainStraightScope() || !scopeItemHydrationFree()
                || hasPushdownDeclaration() || isDeclaredQuantumService() || !getQuantumServiceAttributes().isEmpty()) return false;
        if (!getQuantumExecutionRequirementStatement().isBlank() || !getHostedPushInvocationStatement().isBlank()
                || !getPushdownBudgetStatement().isBlank() || !getBusinessNumberAssignmentStatement().isBlank()
                || !getPersistencePreparationStatement().isBlank() || !getLocalServiceBindingStatement().isBlank()
                || !getPushdownTransferCompletion().isBlank() || !getDefaultPersistenceStatement().isBlank()
                || !getRoleHydrationStatement().isBlank() || !getPersistenceCompletionStatement().isBlank()
                || !getDirectScheduleStatement().isBlank()) return false;
        // The generic body binds the role performers of the domain after the business code; skipping it is only
        // sound when no role or performer type of a binding can be reached from the parameters.
        var reachable = new java.util.HashSet<String>();
        for (var parameter : serviceBody.getSppLocalVarList()) collectStraightTypes(parameter.getType(), reachable);
        for (var mapper : roleBindings) {
            if (mapper.getRole() != null && mapper.getRole().isSystemBuiltin()) continue;   // ResultInfo is driven by ScenarioResults
            if (mapper.getRole() != null && reachable.contains(mapper.getRole().getName())) return false;
            for (var performer : mapper.getEntities()) if (reachable.contains(performer.getName())) return false;
        }
        return true;
    }

    private boolean scopeItemHydrationFree() {
        return scopeItem == null || scopeItem.getRepositoryHydrationRules().isEmpty();
    }

    private static void collectStraightTypes(SppCompilationUnit type, java.util.Set<String> into) {
        if (type == null || !into.add(type.getName())) return;
        if (type instanceof SppClass cls) for (var field : cls.getSppFieldList()) collectStraightTypes(field.getType(), into);
    }

    private StraightPlan straightPlan(TransactionBlock block) {
        if (STRAIGHT_DEBUG) System.err.println("straight: " + getFuncName() + " plan? domain=" + (declaringDomain != null) + " straight=" + (declaringDomain != null && declaringDomain.getRuleBlock().isStraightScenarioPath())
                + " scenario=" + (this instanceof SppScenario) + " mode=" + block.getDeclaredMode() + " prop=" + block.getPropagation() + " parallel=" + block.isParallelOrdinaryUpdates());
        if (declaringDomain == null || !declaringDomain.getRuleBlock().isStraightScenarioPath()
                || !(this instanceof SppScenario)
                || !"LOCAL".equals(block.getDeclaredMode()) || !"REQUIRED".equals(block.getPropagation())
                || block.isParallelOrdinaryUpdates()) return null;
        var plan = new StraightPlan();
        if (STRAIGHT_DEBUG) System.err.println("straight: " + getFuncName() + " considering transaction");
        var steps = straightSteps(transactionStatementsInSourceOrder(block), plan);
        if (STRAIGHT_DEBUG) System.err.println("straight: " + getFuncName() + " steps=" + (steps == null ? "rejected" : steps.size()) + " writes=" + plan.writeFields);
        if (steps == null || steps.isEmpty() || plan.writeFields.isEmpty()) return null;
        plan.steps.addAll(steps);
        for (var argument : plan.writeArguments) if (plan.locked.containsKey(argument)) return null;
        // Every locked table is also written here, so one data source (that of the writes) serves the transaction.
        var writtenTables = new java.util.HashSet<String>();
        collectStraightWrites(plan.steps, writtenTables);
        for (var table : plan.locked.values()) if (!writtenTables.contains(table)) return null;
        return plan;
    }

    private void collectStraightWrites(List<Object> steps, java.util.Set<String> into) {
        for (var step : steps) {
            if (step instanceof StraightWrite write) into.add(write.entity());
            else if (step instanceof StraightIf cond) { collectStraightWrites(cond.then(), into); collectStraightWrites(cond.otherwise(), into); }
        }
    }

    private List<IServiceBodyStatement> straightFlatten(List<IServiceBodyStatement> statements) {
        if (statements == null) return List.of();
        var flat = new ArrayList<IServiceBodyStatement>();
        for (var statement : statements) {
            if (statement instanceof ExecuteBlock group && !(statement instanceof ConditionalBlock)
                    && !(statement instanceof TransactionFailureBlock) && "Serial".equals(group.getUpperType()))
                flat.addAll(straightFlatten(group.getExecuteCallList()));
            else flat.add(statement);
        }
        return flat;
    }

    private List<Object> straightSteps(List<IServiceBodyStatement> statements, StraightPlan plan) {
        var steps = new ArrayList<Object>();
        for (var statement : straightFlatten(statements)) {
            if (statement instanceof SppServiceCall call) {
                var step = straightCall(call, plan);
                if (step == null) return null;
                steps.add(step);
            } else if (statement instanceof ConditionalBlock conditional) {
                var then = straightSteps(conditional.getThenStatements(), plan);
                var otherwise = straightSteps(conditional.getElseStatements(), plan);
                if (then == null || otherwise == null) return null;
                String condition = new com.servpp.lang.models.app.expr.NumericJavaRenderer(this).condition(conditional.getCondition());
                steps.add(new StraightIf(SppSourcePosition.condition(sourceOf(conditional), condition), then, otherwise));
            } else return null;
        }
        return steps;
    }

    private static final boolean STRAIGHT_DEBUG = Boolean.getBoolean("spp.straight.debug");
    private Object straightCall(SppServiceCall call, StraightPlan plan) {
        Object step = straightCall0(call, plan);
        if (step == null && STRAIGHT_DEBUG) System.err.println("straight: " + getFuncName() + " rejects call " + (call.getCallee() == null ? "?" : call.getCallee().getFuncName()));
        return step;
    }

    private Object straightCall0(SppServiceCall call, StraightPlan plan) {
        var callee = call.getCallee();
        if (callee == null || isCheckCall(call) || call.getResultTarget() != null
                || call.getGuardStatements() != null && !call.getGuardStatements().isEmpty()
                || !call.getBoundReadKeys().isEmpty() || !call.getUniquePredicatePaths().isEmpty()
                || !call.getSharedPlayerBindings().isEmpty() || !call.getQuantumBounds().isEmpty()
                || callee.getType() != IConstance.CompilationUnitType.atomicservice || callee.getLocalServiceProvider() != null
                || callee.isDeclaredQuantumService() || !callee.getQuantumServiceAttributes().isEmpty()
                || !java.util.Objects.equals(callee.getDomainName(), getDomainName())
                || !callee.getTechnicalBindings().isEmpty()) return null;
        String field = callee.getFuncName(), simple = "Simple" + callee.getName();
        String service = callee.getDomainName() + "." + callee.getFuncName(), resource = callee.getTransactionResourceIdLiteral();
        var parameters = call.getSppParameterList();
        switch (callee.getServiceType()) {
            case calculate -> {
                if (!callee.straightCalculable()) return null;
                plan.serviceFields.put(field, simple);
                return new StraightCalc(field, simple, joinScenarioArguments(call), service, resource);
            }
            case query -> {
                var scope = callee.getScopeItem();
                if (scope == null || callee.hasBusinessImplementation() || parameters.size() != 1
                        || parameters.get(0).getArrayDimension() != 0 || scope.getRepositoryHydrationRules().size() != 1
                        || !scope.getPersistenceRules().isEmpty() || !scope.getObjectSnapshotRules().isEmpty()
                        || !scope.getBusinessNumbers().isEmpty() || !scope.getIdempotencyKeyPaths().isEmpty()
                        || scope.getRecordValues().size() > 0 || !scope.getPendingRepositoryQueries().isEmpty()) return null;
                var rule = scope.getRepositoryHydrationRules().get(0);
                var table = declaringDomain.getStraightTables().get(rule.getObjectType());
                if (table == null || rule.queryForm() || !rule.keyRewrites().isEmpty() || rule.limit() != 0
                        || !callee.repositoryResultProjections.isEmpty()
                        || !parameters.get(0).getType().getName().equals(rule.getObjectType())) return null;
                var ids = new java.util.HashSet<String>();
                for (var key : rule.keyTargets()) {
                    if (key.argumentIndex() != 0 || key.op() != com.servpp.lang.models.app.RepositoryHydrationRule.Op.EQ || key.tuple()
                            || !key.getObjectType().equals(rule.getObjectType())
                            || !key.objectPath().equals(key.repositoryObjectPath()) || !callee.blankKeyArgument(key).isEmpty()) return null;
                    ids.add(key.getObjectIdPath());
                }
                if (!ids.equals(new java.util.HashSet<>(table.keyFields()))) return null;
                String variable = parameters.get(0).getNameCall();
                if (!variable.matches("[A-Za-z_][A-Za-z0-9_]*")) return null;
                plan.serviceFields.put(field, simple);
                plan.locked.put(variable, rule.getObjectType());
                return new StraightRead(variable, table.className(), scope.isRepositoryReadLocked(), service, resource);
            }
            case update -> {
                var scope = callee.getScopeItem();
                if (scope == null || !preparedOrdinaryUpdate(call) || parameters.size() != 1 || parameters.get(0).getArrayDimension() != 0
                        || scope.getPersistenceRules().size() != 1 || !scope.getPersistenceVersions().isEmpty()
                        || !scope.getRepositoryHydrationRules().isEmpty() || !scope.getObjectSnapshotRules().isEmpty()
                        || !scope.getBusinessNumbers().isEmpty() || !scope.getIdempotencyKeyPaths().isEmpty()
                        || !scope.getTccReservationRules().isEmpty() || !scope.getRecordValues().isEmpty()
                        || !callee.persistenceProjections.isEmpty()) return null;
                var rule = scope.getPersistenceRules().get(0);
                var table = declaringDomain.getStraightTables().get(rule.objectType());
                if (table == null || !"upsert".equals(rule.operation()) || rule.argumentIndex() != 0
                        || !parameters.get(0).getType().getName().equals(rule.objectType())) return null;
                var ids = new java.util.HashSet<String>();
                for (var key : rule.keys()) {
                    if (key.argumentIndex() != 0 || !key.getObjectType().equals(rule.objectType())) return null;
                    ids.add(key.getObjectIdPath());
                    if (callee.blankKeyLiteral(rule.objectType(), key.getObjectIdPath()) != null) return null;
                }
                if (!ids.equals(new java.util.HashSet<>(table.keyFields()))) return null;
                plan.serviceFields.put(field, simple);
                plan.writeFields.add(field);
                String argument = parameters.get(0).getNameCall();
                plan.writeArguments.add(argument);
                return new StraightWrite(argument, rule.objectType(), table.className(), service, resource);
            }
            default -> { return null; }
        }
    }

    private void appendStraightTransaction(StringBuilder java, TransactionBlock block, StraightPlan plan, int indent) {
        int id = straightSequence++;
        // Members: the service/data-source check and the transaction opener of this block.
        var checks = new StringBuilder();
        for (var entry : plan.serviceFields.entrySet()) {
            String field = entry.getKey(), type = entry.getValue();
            straightMembers.append("    private volatile Object $sw").append(id).append('_').append(field).append(";\n");
            straightMembers.append("    private ").append(type).append(" $sp").append(id).append('_').append(field).append(";\n");
            straightMembers.append("    private ").append(type).append(" $sp").append(id).append('_').append(field).append("() {\n");
            straightMembers.append("        Object wrapper = ").append(field).append(";\n");
            straightMembers.append("        if (wrapper == $sw").append(id).append('_').append(field).append(") return $sp").append(id).append('_').append(field).append(";\n");
            straightMembers.append("        Object plain = com.servpp.service.straight.StraightTx.plain(wrapper);\n");
            straightMembers.append("        $sp").append(id).append('_').append(field).append(" = plain instanceof ").append(type).append(" simple ? simple : null;\n");
            straightMembers.append("        $sw").append(id).append('_').append(field).append(" = wrapper;\n");
            straightMembers.append("        return $sp").append(id).append('_').append(field).append(";\n    }\n");
            checks.append(checks.length() == 0 ? "" : " || ").append("$sp").append(id).append('_').append(field).append("() == null");
        }
        straightMembers.append("    private volatile javax.sql.DataSource $straightDs").append(id).append(";\n");
        straightMembers.append("    private com.servpp.service.straight.StraightTx $straightTx").append(id).append("() {\n");
        straightMembers.append("        if (").append(checks).append(") return null;\n");
        straightMembers.append("        javax.sql.DataSource ds = $straightDs").append(id).append(";\n");
        straightMembers.append("        if (ds == null) {\n            try {\n                Object resource = null;\n");
        for (var write : plan.writeFields) {
            straightMembers.append("                { Object r = com.servpp.service.repository.RepositoryWriteRuleProvider.transactionResource(").append(write)
                    .append("); if (!(r instanceof javax.sql.DataSource) || resource != null && resource != r) return null; resource = r; }\n");
        }
        straightMembers.append("                ds = (javax.sql.DataSource) resource;\n");
        straightMembers.append("            } catch (IllegalStateException unavailable) { return null; }\n");
        straightMembers.append("            $straightDs").append(id).append(" = ds;\n        }\n");
        straightMembers.append("        try { return com.servpp.service.straight.StraightTx.begin(ds); }\n");
        straightMembers.append("        catch (java.sql.SQLException failure) { throw new IllegalStateException(failure.getMessage(), failure); }\n    }\n");

        indent(java, indent).append("com.servpp.service.straight.StraightTx $tx").append(id).append(" = $straightTx").append(id).append("();\n");
        indent(java, indent).append("if ($tx").append(id).append(" != null) {\n");
        int in = indent + 4;
        String tx = "$tx" + id;
        for (var entry : plan.locked.entrySet()) {
            var table = declaringDomain.getStraightTables().get(entry.getValue());
            indent(java, in).append(modelType(entry.getValue())).append(" $before").append(id).append('_').append(entry.getKey())
                    .append(" = ").append(table.className()).append(".copy(").append(entry.getKey()).append(");\n");
        }
        indent(java, in).append("String $svc").append(id).append(" = \"\", $res").append(id).append(" = \"\";\n");
        indent(java, in).append("try {\n");
        appendStraightSteps(java, plan.steps, in + 4, id);
        indent(java, in + 4).append("$svc").append(id).append(" = \"").append(getDeploymentServiceName()).append("\";\n");
        indent(java, in + 4).append(tx).append(".commit();\n");
        indent(java, in).append("} catch (RuntimeException | Error $failure) {\n");
        appendStraightFailure(java, plan, in + 4, id, "$failure");
        indent(java, in + 4).append("throw $failure;\n");
        indent(java, in).append("} catch (java.sql.SQLException $failure) {\n");
        indent(java, in + 4).append("var $wrapped = new IllegalStateException($failure.getMessage(), $failure);\n");
        appendStraightFailure(java, plan, in + 4, id, "$wrapped");
        indent(java, in + 4).append("throw $wrapped;\n");
        indent(java, in).append("} finally {\n");
        indent(java, in + 4).append(tx).append(".close();\n");
        indent(java, in).append("}\n");
        indent(java, indent).append("} else {\n");
        appendTransactionGroup(java, block, indent + 4, true);
        indent(java, indent).append("}\n");
    }

    private String modelType(String entity) {
        return getBasePackage() + "." + getDomainName() + ".model." + entity;
    }

    private void appendStraightFailure(StringBuilder java, StraightPlan plan, int indent, int id, String failure) {
        indent(java, indent).append("$tx").append(id).append(".failed(").append(failure).append(", $svc").append(id).append(", $res").append(id).append(");\n");
        for (var entry : plan.locked.entrySet())
            indent(java, indent).append(declaringDomain.getStraightTables().get(entry.getValue()).className()).append(".restore(")
                    .append(entry.getKey()).append(", $before").append(id).append('_').append(entry.getKey()).append(");\n");
    }

    private void appendStraightSteps(StringBuilder java, List<Object> steps, int indent, int id) {
        for (var step : steps) {
            if (step instanceof StraightRead read) {
                indent(java, indent).append("$svc").append(id).append(" = \"").append(read.service()).append("\"; $res").append(id)
                        .append(" = \"").append(read.resource()).append("\";\n");
                indent(java, indent).append(read.tableClass()).append(".read($tx").append(id).append(", ").append(read.variable())
                        .append(", ").append(read.forUpdate()).append(");\n");
            } else if (step instanceof StraightCalc calc) {
                indent(java, indent).append("$svc").append(id).append(" = \"").append(calc.service()).append("\"; $res").append(id)
                        .append(" = \"").append(calc.resource()).append("\";\n");
                indent(java, indent).append("$sp").append(id).append('_').append(calc.field()).append("().$sppStraight(")
                        .append(calc.arguments()).append(");\n");
            } else if (step instanceof StraightWrite write) {
                indent(java, indent).append("$svc").append(id).append(" = \"").append(write.service()).append("\"; $res").append(id)
                        .append(" = \"").append(write.resource()).append("\";\n");
                indent(java, indent).append(write.tableClass()).append(".save($tx").append(id).append(", ").append(write.argument()).append(");\n");
            } else if (step instanceof StraightIf cond) {
                indent(java, indent).append("if (").append(cond.condition()).append(") {\n");
                appendStraightSteps(java, cond.then(), indent + 4, id);
                indent(java, indent).append("}");
                if (!cond.otherwise().isEmpty()) {
                    java.append(" else {\n");
                    appendStraightSteps(java, cond.otherwise(), indent + 4, id);
                    indent(java, indent).append("}");
                }
                java.append("\n");
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Direct scenario path (APP scenarioPath: direct). When every step of a scenario is a check, a key read (also one
    // served by another domain of the deployment), a plain calculate, a branch, or a LOCAL transaction of inserts and
    // fixed-amount quantum updates, the scenario body runs first as typed code on one connection: the reads in
    // auto-commit (the generic hydration reads), each transaction block as one JDBC transaction, the quantum positions
    // locked, settled with the bounds of the call site and journalled with the conservation check at commit. A runtime
    // that is not the plain local one (wrappers, tracing, remote routing, an enclosing transaction) runs the generic body.
    // ---------------------------------------------------------------------------------------------------------------
    private boolean directDomain() { return declaringDomain != null && declaringDomain.getRuleBlock().isDirectScenarioPath(); }

    private static final class DirectPlan {
        final Map<String, String> localFields = new LinkedHashMap<>();     // handler field -> Simple class (checks, calculates)
        final Map<String, String[]> findFields = new LinkedHashMap<>();    // handler field -> {entity, quantum properties}
        final Map<String, String> writeFields = new LinkedHashMap<>();     // handler field -> entity (inserts)
        final Map<String, String[]> remoteFinds = new LinkedHashMap<>();   // provider service -> {entity, quantum properties}
        final Map<String, String> quantumProviders = new LinkedHashMap<>(); // provider service -> provider Simple class
        final java.util.Set<String> delegates = new java.util.LinkedHashSet<>(); // handler fields of cross-domain calls
        final java.util.Set<String> roleChecks = new java.util.LinkedHashSet<>(); // participant -> simple type, for performer checks
        boolean quantum;
        int labels, temporaries;
    }
    private record DirectBlock(String label, List<Object> steps) { }
    private record DirectCheck(String condition, String start) { }
    private record DirectCall(String statement, String start) { }
    private record DirectIf(String condition, String start, List<Object> then, List<Object> otherwise) { }
    private record DirectTransaction(List<DirectStep> steps, String start) { }
    /** A statement of a direct transaction; {@code after} runs once it committed (the participants keep their state on rollback). */
    private record DirectStep(String service, String resource, String statement, String after, String start) { }

    private List<Object> directPlanSteps;
    private DirectPlan directPlan;

    /** The direct plan of this scenario, or null when it keeps only the generic body. */
    private DirectPlan directPlan() {
        if (!directDomain() || !(this instanceof SppScenario scene) || scene.isUsesSystemResult() || !technicalBindings.isEmpty()
                || serviceBody == null || serviceBody.getSppServiceCallList() == null) return null;
        for (var participant : serviceBody.getSppLocalVarList())
            if (participant.getArrayDimension() != 0 || !participant.getName().matches("[A-Za-z_][A-Za-z0-9_]*")) return null;
        var plan = new DirectPlan();
        var steps = directSteps(serviceBody.getSppServiceCallList(), plan);
        if (STRAIGHT_DEBUG) System.err.println("direct: " + getFuncName() + (steps == null ? " not direct" : " direct"));
        if (steps == null) return null;
        directPlanSteps = steps;
        return plan;
    }

    private List<Object> directSteps(List<IServiceBodyStatement> statements, DirectPlan plan) {
        var steps = new ArrayList<Object>();
        if (statements == null) return steps;
        for (var statement : readyQuantumFirst(statements)) {
            if (statement instanceof SppServiceCall call) {
                Object step = isCheckCall(call) ? directCheck(call, plan) : directCall(call, plan);
                if (step == null && STRAIGHT_DEBUG) System.err.println("direct: " + getFuncName() + " rejects " + (call.getCallee() == null ? "?" : call.getCallee().getFuncName()));
                if (step == null) return null;
                if (step instanceof DirectCall plain) {
                    SppSourcePosition at = sourceOf(call);
                    step = new DirectCall(plain.statement(), at == null ? null : at.start());
                }
                steps.add(step);
            } else if (statement instanceof ConditionalBlock conditional) {
                var then = directSteps(conditional.getThenStatements(), plan);
                var otherwise = directSteps(conditional.getElseStatements(), plan);
                if (then == null || otherwise == null) return null;
                String condition = new com.servpp.lang.models.app.expr.NumericJavaRenderer(this).condition(conditional.getCondition());
                SppSourcePosition position = sourceOf(conditional);
                steps.add(new DirectIf(SppSourcePosition.condition(position, condition), position == null ? null : position.start(), then, otherwise));
            } else if (statement instanceof TransactionBlock block) {
                var transaction = directTransaction(block, plan);
                if (transaction == null && STRAIGHT_DEBUG) System.err.println("direct: " + getFuncName() + " rejects transaction");
                if (transaction == null) return null;
                steps.add(transaction);
            } else if (statement instanceof ExecuteBlock group && !(statement instanceof TransactionFailureBlock)
                    && "Serial".equals(group.getUpperType()) && group.getScenarioType() == IConstance.ScenarioType.serial) {
                var inner = directSteps(group.getExecuteCallList(), plan);
                if (inner == null) return null;
                steps.add(new DirectBlock("$sppDirectBlock" + plan.labels++, inner));
            } else {
                if (STRAIGHT_DEBUG) System.err.println("direct: " + getFuncName() + " rejects " + statement.getClass().getSimpleName());
                return null;
            }
        }
        return steps;
    }

    private boolean directCallShape(SppServiceCall call) {
        var callee = call.getCallee();
        return callee != null && call.getResultTarget() == null && call.getIdentityTarget() == null
                && (call.getGuardStatements() == null || call.getGuardStatements().isEmpty())
                && call.getBoundReadKeys().isEmpty() && call.getUniquePredicatePaths().isEmpty()
                && call.getSharedPlayerBindings().isEmpty() && callee.getType() == IConstance.CompilationUnitType.atomicservice
                && callee.getTechnicalBindings().isEmpty() && !call.isBreaksTransaction()
                && call.getSppParameterList().stream().allMatch(p -> p.getArrayDimension() == 0
                        && p.getNameCall().matches("[A-Za-z_][A-Za-z0-9_]*"));
    }

    private Object directCheck(SppServiceCall call, DirectPlan plan) {
        var callee = call.getCallee();
        if (!directCallShape(call) || call.getGuardStatements() != null || insideDeclaredTransaction(call)
                || endsTransactionBlock(call) || callee.getLocalServiceProvider() != null
                || !java.util.Objects.equals(callee.getDomainName(), getDomainName()) || !callee.straightCalculable()
                || !call.getQuantumBounds().isEmpty()) return null;
        plan.localFields.put(callee.getFuncName(), "Simple" + callee.getName());
        String invocation = "com.servpp.service.runtime.BusinessChecks.evaluate(() -> $direct_" + callee.getFuncName()
                + ".$sppStraight(" + joinScenarioArguments(call) + ")).passed()";
        SppSourcePosition position = sourceOf(call);
        return new DirectCheck(SppSourcePosition.condition(position, invocation, "check", callee.getFuncName()),
                position == null ? null : position.start());
    }

    private Object directCall(SppServiceCall call, DirectPlan plan) {
        var callee = call.getCallee();
        if (!directCallShape(call) || insideDeclaredTransaction(call) || !call.getQuantumBounds().isEmpty()) return null;
        var parameters = call.getSppParameterList();
        if (callee.getLocalServiceProvider() == null) {
            if (!java.util.Objects.equals(callee.getDomainName(), getDomainName())) return null;
            if (callee.getServiceType() == IConstance.ServiceType.calculate) {
                if (!callee.straightCalculable()) return null;
                plan.localFields.put(callee.getFuncName(), "Simple" + callee.getName());
                return new DirectCall("$direct_" + callee.getFuncName() + ".$sppStraight(" + joinScenarioArguments(call) + ");", null);
            }
            if (callee.getServiceType() != IConstance.ServiceType.query || parameters.size() != 1) return null;
            var table = callee.directReadTable();
            if (table == null) return null;
            var quantum = directQuantumProperties(callee, table.entity());
            if (quantum == null) return null;
            if (!quantum.isEmpty()) plan.quantum = true;
            plan.findFields.put(callee.getFuncName(), new String[]{table.entity(), String.join(",", quantum)});
            return new DirectCall(table.className() + ".find($tx, " + parameters.get(0).getNameCall()
                    + (quantum.isEmpty() ? "" : ", $directStore") + "); com.servpp.service.trace.ExecutionTrace.directRead(\"" + table.entity()
                    + "\", " + parameters.get(0).getNameCall() + ");", null);
        }
        // A query served by another domain of the deployment: the same facts travel to the provider and back.
        var provider = callee.getLocalServiceProvider();
        var binding = callee.getLocalServiceBinding();
        if (callee.getServiceType() != IConstance.ServiceType.query || parameters.size() != 1 || !directDelegate(callee)
                || provider.getServiceType() != IConstance.ServiceType.query || !provider.directDomain()) return null;
        var table = provider.directReadTable();
        if (table == null) return null;
        var quantum = directQuantumProperties(provider, table.entity());
        if (quantum == null) return null;
        String variable = parameters.get(0).getNameCall(), view = "$direct" + plan.temporaries++;
        String copy = directCopy(callee, provider, 0, variable, view, binding.getParticipantFacts().get(0));
        if (copy == null) return null;
        if (!quantum.isEmpty()) plan.quantum = true;
        plan.remoteFinds.put(binding.getTarget(), new String[]{table.entity(), String.join(",", quantum)});
        plan.delegates.add(callee.getFuncName());
        plan.roleChecks.add(variable + "|" + callee.getServiceBody().getSppLocalVarList().get(0).getType().getName());
        String[] parts = copy.split("\u0000", -1);
        // A test that fakes the provider serves the read itself; otherwise the typed read of the provider table runs.
        return new DirectCall("{\n" + providerModel(provider, 0) + " " + view + " = new " + providerModel(provider, 0) + "();\n"
                + parts[0] + "if (com.servpp.service.runtime.CrossDomainHook.intercepts(\"" + binding.getTarget() + "\")) {\n"
                + "com.servpp.service.runtime.ParticipantIdentity.confirm(" + view + ", com.servpp.service.runtime.ParticipantIdentity.isIdentified(" + variable + "));\n"
                + "{ Object[] $views = new Object[]{" + view + "}; com.servpp.service.repository.BlankReadKeys.project(com.servpp.service.repository.BlankReadKeys.capture(new Object[]{" + variable
                + "}), $views, () -> com.servpp.service.runtime.LocalDomainServices.serveFake(\"" + binding.getTarget() + "\", $views, true)); }\n} else {\n"
                + table.className() + ".find($tx, " + view + (quantum.isEmpty() ? "" : ", $directStore") + ");\n"
                + "com.servpp.service.trace.ExecutionTrace.directRead(\"" + table.entity() + "\", " + view + ");\n}\n"
                + parts[1] + "com.servpp.service.runtime.ParticipantIdentity.confirm(" + variable
                + ", com.servpp.service.runtime.ParticipantIdentity.isIdentified(" + view + "));\n}", null);
    }

    private boolean directDelegate(SppService callee) {
        var binding = callee.getLocalServiceBinding();
        var provider = callee.getLocalServiceProvider();
        if (binding == null || !binding.isRoleBinding() || provider == null || provider.getLocalServiceProvider() != null
                || provider.getType() != IConstance.CompilationUnitType.atomicservice || !provider.getTechnicalBindings().isEmpty()
                || !binding.getExistingCollections().isEmpty()) return false;
        int count = callee.getServiceBody().getSppLocalVarList().size();
        if (provider.getServiceBody().getSppLocalVarList().size() != count) return false;
        for (int i = 0; i < count; i++) {
            var role = binding.getParticipantRoles().get(i);
            if (role == null || role.mapper() != null || role.performerView() || role.performerName() != null
                    || !binding.getParticipantIdentities().getOrDefault(i, List.of()).isEmpty()
                    || binding.getParticipantFacts().get(i) == null) return false;
            if (callee.getServiceBody().getSppLocalVarList().get(i).getArrayDimension() != 0
                    || provider.getServiceBody().getSppLocalVarList().get(i).getArrayDimension() != 0) return false;
        }
        return true;
    }

    private String providerPackage(SppService provider) {
        return getBasePackage() + "." + provider.getDeclaringDomain().getName();
    }

    private String providerModel(SppService provider, int index) {
        return providerPackage(provider) + ".model."
                + provider.getServiceBody().getSppLocalVarList().get(index).getType().getName();
    }

    /**
     * Copies of the listed facts between a participant and its view in the providing domain (JSON projection of the
     * generic path: same values, enums by their wire value), as "in \0 out"; null when a fact does not map one to one.
     */
    private String directCopy(SppService callee, SppService provider, int index, String participant, String view, List<String> facts) {
        if (!(callee.getServiceBody().getSppLocalVarList().get(index).getType() instanceof SppClass from)
                || !(provider.getServiceBody().getSppLocalVarList().get(index).getType() instanceof SppClass to)) return null;
        var in = new StringBuilder(); var out = new StringBuilder();
        for (String fact : facts) {
            var a = from.getField(fact); var b = to.getField(fact);
            if (a == null || b == null || a.getArrayDimension() != 0 || b.getArrayDimension() != 0 || !fact.matches("[a-z][A-Za-z0-9]*")) return null;
            String accessor = Character.toUpperCase(fact.charAt(0)) + fact.substring(1);
            if (a.getType() instanceof SppEnum x && b.getType() instanceof SppEnum y) {
                if (!directPlainEnum(x) || !directPlainEnum(y) || !directEnumValues(x).equals(directEnumValues(y))) return null;
                String toEnum = providerPackage(provider) + ".model." + y.getName();
                String fromEnum = getBasePackage() + "." + getDomainName() + ".model." + x.getName();
                in.append("{ var $x = ").append(participant).append(".get").append(accessor).append("(); ").append(view).append(".set").append(accessor)
                        .append("($x == null ? null : ").append(toEnum).append(".fromValue($x.getValue())); }\n");
                out.append("{ var $x = ").append(view).append(".get").append(accessor).append("(); ").append(participant).append(".set").append(accessor)
                        .append("($x == null ? null : ").append(fromEnum).append(".fromValue($x.getValue())); }\n");
                continue;
            }
            if (a.getType() instanceof SppEnum || b.getType() instanceof SppEnum || !(a.getType() instanceof SppClass ta)
                    || !(b.getType() instanceof SppClass tb) || !java.util.Objects.equals(directValueType(a), directValueType(b))
                    || directValueType(a) == null) return null;
            in.append(view).append(".set").append(accessor).append("(").append(participant).append(".get").append(accessor).append("());\n");
            out.append(participant).append(".set").append(accessor).append("(").append(view).append(".get").append(accessor).append("());\n");
        }
        return in + "\u0000" + out;
    }

    private static String directValueType(SppField field) {
        return switch (field.getJavaType()) {
            case "String", "java.lang.String" -> "String";
            case "long", "Long", "java.lang.Long" -> "Long";
            case "int", "Integer", "java.lang.Integer" -> "Integer";
            case "boolean", "Boolean", "java.lang.Boolean" -> "Boolean";
            case "java.time.LocalDate" -> "LocalDate";
            default -> null;
        };
    }

    private static boolean directPlainEnum(SppEnum type) {
        return type.getValueFields().isEmpty() && !type.preservesUnknownWireValues()
                && type.getItems().stream().allMatch(item -> item.getAliases().isEmpty());
    }

    private static List<String> directEnumValues(SppEnum type) {
        return type.getItems().stream().map(SppEnumItem::getWireValue).toList();
    }

    /** The quantum facts a key read of {@code entity} hydrates (sorted), or null when they are not plain long positions. */
    private static List<String> directQuantumProperties(SppService service, String entity) {
        var unit = service.getServiceBody().getSppLocalVarList().get(0).getType();
        if (!(unit instanceof SppClass cls) || !cls.getName().equals(entity)) return null;
        var result = new ArrayList<String>();
        for (var field : cls.getSppFieldList()) if (field.isQuantum()) {
            if (!"Long".equals(directValueType(field))) return null;
            result.add(field.getName());
        }
        java.util.Collections.sort(result);
        return result;
    }

    /** The typed table a single-participant key read of this query service is served from on the direct path, or null. */
    com.servpp.lang.models.app.StraightTable directReadTable() {
        var scope = scopeItem;
        var parameters = serviceBody.getSppLocalVarList();
        if (scope == null || hasBusinessImplementation() || parameters.size() != 1 || parameters.get(0).getArrayDimension() != 0
                || scope.getRepositoryHydrationRules().size() != 1 || !scope.getPersistenceRules().isEmpty()
                || !scope.getObjectSnapshotRules().isEmpty() || !scope.getBusinessNumbers().isEmpty()
                || !scope.getIdempotencyKeyPaths().isEmpty() || !scope.getRecordValues().isEmpty()
                || !scope.getPendingRepositoryQueries().isEmpty() || scope.isRepositoryReadLocked()
                || !technicalBindings.isEmpty() || localServiceProvider != null) return null;
        var rule = scope.getRepositoryHydrationRules().get(0);
        var table = declaringDomain.getStraightTables().get(rule.getObjectType());
        if (table == null || rule.queryForm() || !rule.keyRewrites().isEmpty() || rule.limit() != 0
                || !repositoryResultProjections.isEmpty() || !parameters.get(0).getType().getName().equals(rule.getObjectType())
                || table.keyFields().size() != 1) return null;
        var ids = new java.util.HashSet<String>();
        for (var key : rule.keyTargets()) {
            if (key.argumentIndex() != 0 || key.op() != com.servpp.lang.models.app.RepositoryHydrationRule.Op.EQ || key.tuple()
                    || !key.getObjectType().equals(rule.getObjectType()) || "@singleton".equals(key.getObjectIdPath())
                    || !key.objectPath().equals(key.repositoryObjectPath()) || !blankKeyArgument(key).isEmpty()) return null;
            ids.add(key.getObjectIdPath());
        }
        return ids.equals(new java.util.HashSet<>(table.keyFields())) ? table : null;
    }

    private DirectTransaction directTransaction(TransactionBlock block, DirectPlan plan) {
        if (!"LOCAL".equals(block.getDeclaredMode()) || !"REQUIRED".equals(block.getPropagation())
                || block.isParallelOrdinaryUpdates()) return null;
        var statements = transactionStatementsInSourceOrder(block);
        if (statements == null || statements.isEmpty() || containsChecks(statements)) return null;
        var steps = new ArrayList<DirectStep>();
        int quantumCalls = 0;
        for (var statement : statements) {
            if (!(statement instanceof SppServiceCall call) || !directCallShape(call)) return null;
            var callee = call.getCallee();
            String service = callee.getDomainName() + "." + callee.getFuncName(), resource = callee.getTransactionResourceIdLiteral();
            if (quantumUpdate(call)) {
                if (++quantumCalls > 1) return null;
                var step = directQuantumCall(call, plan, service, resource);
                if (step == null) return null;
                SppSourcePosition at = sourceOf(call);
                steps.add(new DirectStep(step.service(), step.resource(), step.statement(), step.after(), at == null ? null : at.start()));
                continue;
            }
            if (!call.getQuantumBounds().isEmpty()) return null;
            var insert = directInsert(call, plan);
            if (insert == null) return null;
            SppSourcePosition at = sourceOf(call);
            steps.add(new DirectStep(service, resource, insert, "", at == null ? null : at.start()));
        }
        SppSourcePosition at = sourceOf(block);
        return new DirectTransaction(steps, at == null ? null : at.start());
    }

    private String directInsert(SppServiceCall call, DirectPlan plan) {
        var callee = call.getCallee();
        var scope = callee.getScopeItem();
        var parameters = call.getSppParameterList();
        if (scope == null || callee.getLocalServiceProvider() != null || !preparedOrdinaryUpdate(call)
                || !java.util.Objects.equals(callee.getDomainName(), getDomainName())
                || parameters.size() != 1 || scope.getPersistenceRules().size() != 1 || !scope.getPersistenceVersions().isEmpty()
                || !scope.getRepositoryHydrationRules().isEmpty() || !scope.getObjectSnapshotRules().isEmpty()
                || !scope.getBusinessNumbers().isEmpty() || !scope.getIdempotencyKeyPaths().isEmpty()
                || !scope.getTccReservationRules().isEmpty() || !scope.getRecordValues().isEmpty()
                || !callee.persistenceProjections.isEmpty()) return null;
        var rule = scope.getPersistenceRules().get(0);
        var table = declaringDomain.getStraightTables().get(rule.objectType());
        if (table == null || !"insert".equals(rule.operation()) || rule.argumentIndex() != 0
                || !parameters.get(0).getType().getName().equals(rule.objectType())) return null;
        var ids = new java.util.HashSet<String>();
        for (var key : rule.keys()) {
            if (key.argumentIndex() != 0 || !key.getObjectType().equals(rule.objectType())
                    || callee.blankKeyLiteral(rule.objectType(), key.getObjectIdPath()) != null) return null;
            ids.add(key.getObjectIdPath());
        }
        if (!ids.equals(new java.util.HashSet<>(table.keyFields()))) return null;
        var quantum = directQuantumProperties(callee, rule.objectType());
        if (quantum == null || !quantum.isEmpty()) return null;
        plan.writeFields.put(callee.getFuncName(), rule.objectType());
        return table.className() + ".insert($tx, " + parameters.get(0).getNameCall() + ");";
    }

    private DirectStep directQuantumCall(SppServiceCall call, DirectPlan plan, String service, String resource) {
        var callee = call.getCallee();
        var provider = callee.getLocalServiceProvider();
        if (provider == null || !directDelegate(callee) || !provider.directDomain() || provider.getDirectQuantumMethod().isEmpty()) return null;
        var binding = callee.getLocalServiceBinding();
        var parameters = call.getSppParameterList();
        var prepare = new StringBuilder(); var back = new StringBuilder(); var arguments = new StringBuilder();
        String[] views = new String[parameters.size()];
        for (int i = 0; i < parameters.size(); i++) {
            String variable = parameters.get(i).getNameCall();
            views[i] = "$direct" + plan.temporaries++;
            String copy = directCopy(callee, provider, i, variable, views[i], binding.getParticipantFacts().get(i));
            if (copy == null) return null;
            String[] parts = copy.split("\u0000", -1);
            prepare.append(providerModel(provider, i)).append(' ').append(views[i]).append(" = new ").append(providerModel(provider, i)).append("();\n").append(parts[0]);
            back.append(parts[1]);
            arguments.append(", ").append(views[i]);
            plan.roleChecks.add(variable + "|" + callee.getServiceBody().getSppLocalVarList().get(i).getType().getName());
        }
        var renderer = new com.servpp.lang.models.app.expr.NumericJavaRenderer(this);
        var bounds = new ArrayList<String>();
        for (var bound : call.getQuantumBounds()) {
            if (bound.perMemberMinimum || bound.perMemberMaximum || bound.participant == null) return null;
            int index = -1;
            for (int i = 0; i < parameters.size(); i++)
                if (parameters.get(i).getNameCall().equals(NameUtil.getNameCall(bound.participantPath))) index = i;
            if (index < 0 || !binding.getParticipantFacts().get(index).contains(bound.property)
                    || !(bound.participant.getType() instanceof SppClass element) || element.getField(bound.property) == null
                    || element.getField(bound.property).getNumericAdapter() != null) return null;
            var field = element.getField(bound.property);
            bounds.add("new com.servpp.service.straight.StraightQuantum.Bound(" + index + ", \"" + bound.property + "\", "
                    + renderer.boundEndpoint(bound.minimum, field) + ", " + renderer.boundEndpoint(bound.maximum, field) + ")");
        }
        plan.quantum = true;
        String simple = providerPackage(provider) + ".service.Simple" + provider.getName();
        plan.quantumProviders.put(binding.getTarget(), simple);
        plan.delegates.add(callee.getFuncName());
        String field = "$directQuantum_" + binding.getTarget().replace('.', '_');
        String statement = prepare + field + ".$sppDirect($tx.quantum($directStore, \"" + provider.getTransactionResourceIdLiteral()
                + "\"), new com.servpp.service.straight.StraightQuantum.Bound[]{" + String.join(", ", bounds) + "}" + arguments + ");";
        return new DirectStep(service, resource, statement, back.toString(), null);
    }

    /**
     * The quantum update of the direct path, in the providing service: lock and synchronise the positions in the
     * declared order (an absent position is opened at the value the participant holds), run the transfer body, record
     * every position with the bounds of the call site and settle them. Empty when the update does not qualify.
     */
    public String getDirectQuantumMethod() {
        if (!directDomain() || serviceType != IConstance.ServiceType.update || getType() != IConstance.CompilationUnitType.atomicservice
                || !hasBusinessImplementation() || localServiceProvider != null || !technicalBindings.isEmpty()
                || usesQuantumParticipantGraph() || usesBoundTransferEndpoints()) return "";
        var attributes = getQuantumServiceAttributes();
        if (attributes.isEmpty() || javaStatements == null) return "";
        var participants = serviceBody.getSppLocalVarList();
        var seen = new java.util.HashSet<String>();
        for (var attribute : attributes) {
            if (attribute.getArgumentIndex() < 0 || attribute.getPropertyName().contains(".")
                    || quantumEndpoints.get(attribute.getAttributeId()) != null || declaredQuantumAccountKey(attribute.getAttributeId()) != null
                    || !seen.add(attribute.getArgumentIndex() + ":" + attribute.getPropertyName())) return "";
            var participant = participants.get(attribute.getArgumentIndex());
            if (participant.getArrayDimension() != 0 || participant.isParticipantCollection()
                    || !(participant.getType() instanceof SppClass cls) || cls.getField(attribute.getPropertyName()) == null
                    || !"Long".equals(directValueType(cls.getField(attribute.getPropertyName())))
                    || !attribute.getAttributeId().equals(cls.getName() + "." + attribute.getPropertyName())) return "";
            var table = declaringDomain.getStraightTables().get(cls.getName());
            if (table == null || table.keyFields().size() != 1) return "";
        }
        for (var statement : javaStatements)
            if (statement instanceof com.servpp.lang.models.app.expr.RequireStatement) return "";
        String body = new com.servpp.lang.models.app.expr.NumericJavaRenderer(this).directQuantumBody(javaStatements);
        if (body == null) return "";
        var m = new StringBuilder();
        m.append("    public void $sppDirect(com.servpp.service.straight.StraightQuantum $q, com.servpp.service.straight.StraightQuantum.Bound[] $bounds, ")
                .append(getParameterSignatureJava()).append(") {\n");
        var ids = new LinkedHashMap<Integer, String>();
        for (var attribute : attributes) {
            int index = attribute.getArgumentIndex();
            String name = participants.get(index).getName();
            var table = declaringDomain.getStraightTables().get(participants.get(index).getType().getName());
            String key = table.keyFields().get(0);
            if (!ids.containsKey(index)) {
                ids.put(index, "$id" + index);
                m.append("        String $id").append(index).append(" = com.servpp.service.straight.StraightQuantum.objectId(").append(name)
                        .append(".get").append(Character.toUpperCase(key.charAt(0))).append(key.substring(1)).append("());\n");
            }
        }
        // Positions of one participant that follow each other in the declared order are locked in one statement.
        for (int from = 0; from < attributes.size();) {
            int index = attributes.get(from).getArgumentIndex(), to = from;
            while (to < attributes.size() && attributes.get(to).getArgumentIndex() == index) to++;
            String name = participants.get(index).getName();
            var group = attributes.subList(from, to);
            m.append("        { java.math.BigDecimal[] $v = $q.lock(new String[]{")
                    .append(group.stream().map(a -> "\"" + a.getAttributeId() + "\"").collect(Collectors.joining(", ")))
                    .append("}, ").append(ids.get(index)).append(", new java.math.BigDecimal[]{");
            for (int k = 0; k < group.size(); k++) {
                String accessor = Character.toUpperCase(group.get(k).getPropertyName().charAt(0)) + group.get(k).getPropertyName().substring(1);
                m.append(k == 0 ? "" : ", ").append(name).append(".get").append(accessor).append("() == null ? null : com.servpp.service.straight.StraightQuantum.decimal(")
                        .append(name).append(".get").append(accessor).append("())");
            }
            m.append("});\n");
            for (int k = 0; k < group.size(); k++) {
                String accessor = Character.toUpperCase(group.get(k).getPropertyName().charAt(0)) + group.get(k).getPropertyName().substring(1);
                m.append("          if ($v[").append(k).append("] != null) ").append(name).append(".set").append(accessor).append("($v[").append(k).append("].longValueExact());\n");
            }
            m.append("        }\n");
            from = to;
        }
        int i = 0;
        for (var attribute : attributes) {
            String name = participants.get(attribute.getArgumentIndex()).getName();
            String accessor = Character.toUpperCase(attribute.getPropertyName().charAt(0)) + attribute.getPropertyName().substring(1);
            m.append("        if (").append(name).append(".get").append(accessor).append("() == null) ").append(name).append(".set").append(accessor).append("(0L);\n");
        }
        i = 0;
        for (var attribute : attributes) {
            String name = participants.get(attribute.getArgumentIndex()).getName();
            String accessor = Character.toUpperCase(attribute.getPropertyName().charAt(0)) + attribute.getPropertyName().substring(1);
            m.append("        java.math.BigDecimal $before").append(i++).append(" = com.servpp.service.straight.StraightQuantum.decimal(")
                    .append(name).append(".get").append(accessor).append("());\n");
        }
        // A test that fakes this service supplies the transfers; the positions are still locked, recorded and settled.
        m.append("        if (com.servpp.service.runtime.CrossDomainHook.intercepts(\"").append(getDomainName() + "." + getFuncName()).append("\")) {\n");
        m.append("            com.servpp.service.runtime.LocalDomainServices.serveFake(\"").append(getDomainName() + "." + getFuncName()).append("\", new Object[]{")
                .append(participants.stream().map(SppLocalVar::getName).collect(Collectors.joining(", "))).append("}, false);\n        } else {\n");
        String scopeStart = getArrayRetirementScopeStart();
        if (!scopeStart.isEmpty()) m.append(scopeStart).append('\n');
        m.append(body);
        String scopeEnd = getArrayRetirementScopeEnd();
        if (!scopeEnd.isEmpty()) m.append(scopeEnd).append('\n');
        m.append("        }\n");
        i = 0;
        for (var attribute : attributes) {
            String name = participants.get(attribute.getArgumentIndex()).getName();
            String accessor = Character.toUpperCase(attribute.getPropertyName().charAt(0)) + attribute.getPropertyName().substring(1);
            m.append("        $q.record(\"").append(attribute.getGroupId()).append("\", \"").append(attribute.getAttributeId()).append("\", ")
                    .append(ids.get(attribute.getArgumentIndex())).append(", $before").append(i++).append(", com.servpp.service.straight.StraightQuantum.decimal(")
                    .append(name).append(".get").append(accessor).append("()), com.servpp.service.straight.StraightQuantum.bound($bounds, ")
                    .append(attribute.getArgumentIndex()).append(", \"").append(attribute.getPropertyName()).append("\"));\n");
        }
        m.append("        $q.settle();\n    }\n");
        return m.toString();
    }

    /** The direct body at the head of the scenario method: runs the scenario and returns, or falls through to the generic body. */
    private void appendDirectBody(StringBuilder java, DirectPlan plan) {
        appendDirectMembers(plan);
        java.append("        $sppDirect: {\n");
        java.append("            com.servpp.service.straight.StraightTx $tx = $directOpen(")
                .append(serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getName).collect(Collectors.joining(", "))).append(");\n");
        java.append("            if ($tx == null) break $sppDirect;\n");
        java.append("            try {\n");
        appendDirectSteps(java, directPlanSteps, 16, "$sppDirectBody", plan);
        java.append("            } catch (java.sql.SQLException $failure) {\n");
        java.append("                throw new IllegalStateException($failure.getMessage(), $failure);\n");
        java.append("            } finally {\n                $tx.close();\n            }\n");
        java.append("            return;\n        }\n");
    }

    private void appendDirectSteps(StringBuilder java, List<Object> steps, int indent, String label, DirectPlan plan) {
        indent(java, indent).append(label).append(": {\n");
        appendDirectStatements(java, steps, indent + 4, label, plan);
        indent(java, indent).append("}\n");
    }

    private void appendDirectStatements(StringBuilder java, List<Object> steps, int indent, String label, DirectPlan plan) {
        for (var step : steps) {
            if (step instanceof DirectBlock block) appendDirectSteps(java, block.steps(), indent, block.label(), plan);
            else if (step instanceof DirectCheck check) {
                if (check.start() != null) java.append(check.start());
                indent(java, indent).append("if (!(").append(check.condition()).append(")) {\n");
                indent(java, indent + 4).append("com.servpp.service.runtime.BusinessChecks.recordBlockFailure();\n");
                indent(java, indent + 4).append("break ").append(label).append(";\n");
                indent(java, indent).append("}\n");
                if (check.start() != null) java.append(SppSourcePosition.END).append('\n');
            } else if (step instanceof DirectCall call) {
                if (call.start() != null) java.append(call.start());
                for (String line : call.statement().split("\n")) indent(java, indent).append(line).append('\n');
                if (call.start() != null) java.append(SppSourcePosition.END).append('\n');
            } else if (step instanceof DirectIf branch) {
                if (branch.start() != null) java.append(branch.start());
                indent(java, indent).append("if (").append(branch.condition()).append(") {\n");
                appendDirectStatements(java, branch.then(), indent + 4, label, plan);
                indent(java, indent).append("}");
                if (!branch.otherwise().isEmpty()) {
                    java.append(" else {\n");
                    appendDirectStatements(java, branch.otherwise(), indent + 4, label, plan);
                    indent(java, indent).append("}");
                }
                java.append('\n');
                if (branch.start() != null) java.append(SppSourcePosition.END).append('\n');
            } else if (step instanceof DirectTransaction transaction) {
                if (transaction.start() != null) java.append(transaction.start());
                indent(java, indent).append("{\n");
                int in = indent + 4;
                indent(java, in).append("String $svc = \"\", $res = \"\";\n");
                indent(java, in).append("$tx.beginTransaction();\n");
                indent(java, in).append("try {\n");
                for (var s : transaction.steps()) {
                    indent(java, in + 4).append("$svc = \"").append(s.service()).append("\"; $res = \"").append(s.resource()).append("\";\n");
                    if (s.start() != null) java.append(s.start());
                    for (String line : s.statement().split("\n")) indent(java, in + 4).append(line).append('\n');
                    if (s.start() != null) java.append(SppSourcePosition.END).append('\n');
                }
                indent(java, in + 4).append("$svc = \"").append(getDeploymentServiceName()).append("\";\n");
                indent(java, in + 4).append("$tx.commit();\n");
                for (var s : transaction.steps())
                    for (String line : s.after().split("\n")) if (!line.isEmpty()) indent(java, in + 4).append(line).append('\n');
                indent(java, in).append("} catch (RuntimeException | Error $failure) {\n");
                indent(java, in + 4).append("$tx.failed($failure, $svc, $res);\n");
                indent(java, in + 4).append("throw $failure;\n");
                indent(java, in).append("} catch (java.sql.SQLException $failure) {\n");
                indent(java, in + 4).append("var $wrapped = new IllegalStateException($failure.getMessage(), $failure);\n");
                indent(java, in + 4).append("$tx.failed($wrapped, $svc, $res);\n");
                indent(java, in + 4).append("throw $wrapped;\n");
                indent(java, in).append("} finally {\n");
                indent(java, in + 4).append("$tx.endTransaction();\n");
                indent(java, in).append("}\n");
                indent(java, indent).append("}\n");
                if (transaction.start() != null) java.append(SppSourcePosition.END).append('\n');
            }
        }
    }

    /** Members of the scenario class for its direct body: plain services, data source and quantum store, resolved once. */
    private void appendDirectMembers(DirectPlan plan) {
        var m = straightMembers;
        String pkg = getBasePackage() + "." + getDomainName() + ".service.";
        var wrappers = new ArrayList<String>();
        wrappers.addAll(plan.localFields.keySet());
        for (var f : plan.findFields.keySet()) if (!wrappers.contains(f)) wrappers.add(f);
        for (var f : plan.writeFields.keySet()) if (!wrappers.contains(f)) wrappers.add(f);
        for (var f : plan.delegates) if (!wrappers.contains(f)) wrappers.add(f);
        for (var entry : plan.localFields.entrySet())
            m.append("    private ").append(pkg).append(entry.getValue()).append(" $direct_").append(entry.getKey()).append(";\n");
        for (var entry : plan.quantumProviders.entrySet())
            m.append("    private ").append(entry.getValue()).append(" $directQuantum_").append(entry.getKey().replace('.', '_')).append(";\n");
        m.append("    private javax.sql.DataSource $directDs;\n");
        m.append("    private com.servpp.service.transaction.JdbcQuantumJournalStore $directStore;\n");
        m.append("    private volatile Object[] $directWrappers;\n");
        m.append("    private boolean $directUsable;\n");
        m.append("    private com.servpp.service.straight.StraightTx $directOpen(").append(getParameterSignatureJava()).append(") {\n");
        m.append("        Object[] wrappers = $directWrappers;\n");
        m.append("        if (wrappers == null");
        for (int i = 0; i < wrappers.size(); i++) m.append(" || wrappers[").append(i).append("] != ").append(wrappers.get(i));
        m.append(") wrappers = $directResolve();\n");
        m.append("        if (!$directUsable\n");
        m.append("                || com.servpp.service.transaction.DefaultTransactionManager.getInstance().isExecutingTransaction()");
        var remote = new java.util.LinkedHashSet<String>();
        remote.addAll(plan.remoteFinds.keySet()); remote.addAll(plan.quantumProviders.keySet());
        for (var name : remote) m.append("\n                || com.servpp.service.runtime.DomainServiceRouter.isRemote(\"").append(name)
                .append("\")");
        for (var check : plan.roleChecks) {
            String[] parts = check.split("\\|");
            m.append("\n                || com.servpp.service.runtime.RoleIdentityContext.performers(").append(parts[0]).append(", \"")
                    .append(parts[1]).append("\").isPresent()");
        }
        m.append(") return null;\n");
        m.append("        try { return com.servpp.service.straight.StraightTx.open($directDs); }\n");
        m.append("        catch (java.sql.SQLException failure) { throw new IllegalStateException(failure.getMessage(), failure); }\n    }\n");
        m.append("    private synchronized Object[] $directResolve() {\n");
        m.append("        Object[] wrappers = new Object[]{").append(String.join(", ", wrappers)).append("};\n");
        m.append("        $directUsable = $directResolve0();\n");
        m.append("        $directWrappers = wrappers;\n        return wrappers;\n    }\n");
        m.append("    private boolean $directResolve0() {\n");
        m.append("        var container = com.servpp.service.server.DefaultServiceContainer.getInstance();\n");
        m.append("        javax.sql.DataSource ds = null;\n");
        m.append("        var repositories = new java.util.ArrayList<Object[]>();\n");
        for (var entry : plan.localFields.entrySet()) {
            m.append("        if (!(com.servpp.service.straight.StraightTx.plain(").append(entry.getKey()).append(") instanceof ").append(pkg).append(entry.getValue())
                    .append(" s_").append(entry.getKey()).append(")) return false;\n");
            m.append("        $direct_").append(entry.getKey()).append(" = s_").append(entry.getKey()).append(";\n");
        }
        for (var f : plan.delegates) m.append("        if (com.servpp.service.straight.StraightTx.plain(").append(f).append(") == null) return false;\n");
        for (var entry : plan.findFields.entrySet()) {
            m.append("        if (com.servpp.service.straight.StraightTx.plain(").append(entry.getKey()).append(") == null) return false;\n");
            m.append("        repositories.add(new Object[]{com.servpp.service.repository.RepositoryHydratingServiceProxy.directRepository(")
                    .append(entry.getKey()).append("), \"").append(entry.getValue()[0]).append("\", \"").append(entry.getValue()[1]).append("\"});\n");
        }
        for (var entry : plan.remoteFinds.entrySet()) {
            m.append("        { Object p = container.getService(\"").append(entry.getKey()).append("\");\n");
            m.append("          if (p == null || com.servpp.service.straight.StraightTx.plain(p) == null) return false;\n");
            m.append("          repositories.add(new Object[]{com.servpp.service.repository.RepositoryHydratingServiceProxy.directRepository(p), \"")
                    .append(entry.getValue()[0]).append("\", \"").append(entry.getValue()[1]).append("\"}); }\n");
        }
        for (var entry : plan.quantumProviders.entrySet()) {
            m.append("        if (!(com.servpp.service.straight.StraightTx.plain(container.getService(\"").append(entry.getKey()).append("\")) instanceof ")
                    .append(entry.getValue()).append(" q_").append(entry.getKey().replace('.', '_')).append(")) return false;\n");
            m.append("        $directQuantum_").append(entry.getKey().replace('.', '_')).append(" = q_").append(entry.getKey().replace('.', '_')).append(";\n");
        }
        m.append("        for (Object[] r : repositories) {\n");
        m.append("            if (!(r[0] instanceof com.servpp.service.repository.JdbcObjectRepository j) || !j.directMapped((String) r[1])) return false;\n");
        m.append("            if (ds != null && ds != j.directDataSource()) return false;\n");
        m.append("            ds = j.directDataSource();\n        }\n");
        for (var f : plan.writeFields.keySet()) {
            m.append("        { Object r = com.servpp.service.repository.RepositoryWriteRuleProvider.transactionResource(").append(f)
                    .append("); if (!(r instanceof javax.sql.DataSource) || ds != null && ds != r) return false; ds = (javax.sql.DataSource) r; }\n");
        }
        m.append("        if (ds == null) return false;\n");
        if (plan.quantum) {
            m.append("        var store = com.servpp.service.straight.StraightQuantum.localStore(ds);\n");
            m.append("        if (store == null) return false;\n");
        } else m.append("        com.servpp.service.transaction.JdbcQuantumJournalStore store = null;\n");
        m.append("        for (Object[] r : repositories) {\n");
        m.append("            var j = (com.servpp.service.repository.JdbcObjectRepository) r[0];\n");
        m.append("            String quantum = (String) r[2];\n");
        m.append("            if (quantum.isEmpty() ? !j.directQuantumFree((String) r[1])\n");
        m.append("                    : j.directQuantumLedger((String) r[1], java.util.Set.of(quantum.split(\",\"))) != store) return false;\n");
        m.append("        }\n");
        m.append("        $directDs = ds; $directStore = store;\n        return true;\n    }\n");
    }

    private void appendGroupExecutors(StringBuilder java, List<IServiceBodyStatement> statements, int indent) {
        indent(java, indent + 4).append("@Override\n");
        indent(java, indent + 4).append("public IExecutor[] getServices() {\n");
        indent(java, indent + 8).append("return new IExecutor[]{\n");
        if (statements != null) {
            for (int i = 0; i < statements.size(); i++) {
                if (i > 0) {
                    java.append(",\n");
                }
                appendExecutor(java, statements.get(i), indent + 12);
            }
            if (!statements.isEmpty()) {
                java.append("\n");
            }
        }
        indent(java, indent + 8).append("};\n");
        indent(java, indent + 4).append("}\n");
    }

    private String joinScenarioArguments(SppServiceCall serviceCall) {
        return serviceCall.getSppParameterList().stream()
                .map(SppParameter::getNameCall)
                .collect(Collectors.joining(","));
    }

    private StringBuilder indent(StringBuilder java, int spaces) {
        for (int i = 0; i < spaces; i++) {
            java.append(' ');
        }
        return java;
    }

    public String getTccParticipantImports() {
        return isTccService() && getQuantumServiceAttributes().isEmpty()
                ? "import com.servpp.service.transaction.DefaultTccTransactionParticipant;\n"
                + "import com.servpp.service.transaction.TransactionParticipant;\n"
                + getTccLifecycleRuleProviderImport()
                + getTccReservationRuleProviderImport()
                : "";
    }

    private String getTccLifecycleRuleProviderImport() {
        return hasTccLifecycleServices()
                ? "import com.servpp.service.transaction.TccLifecycleRuleProvider;\n"
                : "";
    }

    private String getTccReservationRuleProviderImport() {
        return hasTccReservationRules()
                ? "import com.servpp.service.transaction.TccReservationRule;\n"
                + "import com.servpp.service.transaction.TccReservationRuleProvider;\n"
                + "import java.util.List;\n"
                : "";
    }

    public String getTccTransactionParticipantMethod() {
        if (!isTccService() || !getQuantumServiceAttributes().isEmpty()) {
            return "";
        }
        StringBuilder method = new StringBuilder();
        method.append("    @Override\n");
        method.append("    public TransactionParticipant getTransactionParticipant() {\n");
        method.append("        return new DefaultTccTransactionParticipant(getTransactionResourceId(), getName())");
        if (scopeItem != null && scopeItem.hasTccLifecycleServices()) {
            method.append("\n")
                    .append("                .confirmWithService(\"")
                    .append(scopeItem.getTccConfirmServiceName())
                    .append("\")\n")
                    .append("                .cancelWithService(\"")
                    .append(scopeItem.getTccCancelServiceName())
                    .append("\")");
        }
        method.append(";\n");
        method.append("    }\n\n");
        return method.toString();
    }

    public String getTccLifecycleInterface() {
        StringBuilder interfaces = new StringBuilder();
        if (hasTccLifecycleServices()) {
            interfaces.append(", TccLifecycleRuleProvider");
        }
        if (hasTccReservationRules()) {
            interfaces.append(", TccReservationRuleProvider");
        }
        return interfaces.toString();
    }

    public String getTccLifecycleRuleMethods() {
        if (!hasTccLifecycleServices()) {
            return "";
        }
        return "    @Override\n"
                + "    public String getTccConfirmServiceName() {\n"
                + "        return \"" + scopeItem.getTccConfirmServiceName() + "\";\n"
                + "    }\n\n"
                + "    @Override\n"
                + "    public String getTccCancelServiceName() {\n"
                + "        return \"" + scopeItem.getTccCancelServiceName() + "\";\n"
                + "    }\n\n";
    }

    /**
     * Interception is generated, not assembled: each APP-bound technical service is constructed directly in this
     * class, the three hook lists are constants, and a service without a binding gets none of this code.
     */
    public String getTechnicalFrameMembers() {
        if (technicalBindings.isEmpty()) return "";
        var names = new ArrayList<String>();
        var fields = new StringBuilder();
        for (var binding : technicalBindings) {
            if (names.contains(binding.name())) continue;
            names.add(binding.name());
            String config = binding.implementation().configuration().entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .map(entry -> "java.util.Map.entry(" + com.servpp.lang.models.app.TechnicalServices.quote(entry.getKey()) + ", "
                            + com.servpp.lang.models.app.TechnicalServices.quote(entry.getValue()) + ")")
                    .collect(Collectors.joining(", "));
            fields.append("    private static final com.servpp.service.technical.TechnicalService $sppTechnical_").append(names.size() - 1)
                    .append(" = com.servpp.service.technical.TechnicalFrame.configured(new ")
                    .append(binding.implementation().className()).append("(), java.util.Map.ofEntries(").append(config).append("));\n");
        }
        fields.append("    private static final com.servpp.service.technical.TechnicalFrame $sppTechnical = new com.servpp.service.technical.TechnicalFrame(")
                .append(technicalPhase(names, "before")).append(", ").append(technicalPhase(names, "after")).append(", ")
                .append(technicalPhase(names, "failure")).append(");\n");
        return fields.toString();
    }

    private String technicalPhase(List<String> names, String phase) {
        return "new com.servpp.service.technical.TechnicalService[]{" + technicalBindings.stream()
                .filter(binding -> binding.phase().equalsIgnoreCase(phase)).map(binding -> "$sppTechnical_" + names.indexOf(binding.name()))
                .collect(Collectors.joining(", ")) + "}";
    }

    public String getTechnicalScenarioOpen() {
        return technicalBindings.isEmpty() ? "{" : "$sppTechnical.invoke(getName(), GeneratedServiceKind.SCENARIO, params, () -> {";
    }
    public String getTechnicalScenarioClose() { return technicalBindings.isEmpty() ? "" : ")"; }

    /** Atomic entry: closes a generated wrapper that runs the frame and opens the private method holding the body. */
    public String getTechnicalAtomicBodyEntry() {
        String names = getParameterNamesJava();
        if (technicalBindings.isEmpty()) {
            if (!updateFieldFence || !"ATOMIC_UPDATE".equals(getGeneratedServiceKindLiteral())) return "";
            return "        com.servpp.service.technical.UpdateFieldPlans.invoke(() -> { $sppBody_" + getFuncName() + "(" + names
                    + "); return null; });\n    }\n\n    private void $sppBody_" + getFuncName() + "(" + getParameterSignatureJava() + ") {\n";
        }
        return "        $sppTechnical.invoke(getName(), GeneratedServiceKind." + getGeneratedServiceKindLiteral() + ", new Object[]{" + names
                + "}, () -> { $sppBody_" + getFuncName() + "(" + names + "); return null; });\n    }\n\n"
                + "    private void $sppBody_" + getFuncName() + "(" + getParameterSignatureJava() + ") {\n";
    }
    public String getTechnicalAtomicExecuteEntry() {
        if (technicalBindings.isEmpty()) return "";
        return "        return $sppTechnical.invoke(getName(), GeneratedServiceKind." + getGeneratedServiceKindLiteral()
                + ", params, () -> $sppExecute(params));\n    }\n\n    private Object $sppExecute(Object... params) {\n";
    }

    public String getTccReservationRuleMethods() {
        if (!hasTccReservationRules()) {
            return "";
        }
        StringBuilder method = new StringBuilder();
        method.append("    @Override\n");
        method.append("    public List<TccReservationRule> getTccReservationRules() {\n");
        method.append("        return List.of(\n");
        List<com.servpp.lang.models.app.TccReservationRule> rules = scopeItem.getTccReservationRules();
        for (int i = 0; i < rules.size(); i++) {
            com.servpp.lang.models.app.TccReservationRule rule = rules.get(i);
            method.append("                new TccReservationRule(\"")
                    .append(rule.sourceAttributeId())
                    .append("\", \"")
                    .append(rule.reservationAttributeId())
                    .append("\")");
            if (i < rules.size() - 1) {
                method.append(",");
            }
            method.append("\n");
        }
        method.append("        );\n");
        method.append("    }\n\n");
        return method.toString();
    }

    public String getObjectSnapshotImports() {
        if (!hasObjectSnapshotRules() && !hasRepositoryHydrationRules()) {
            return "";
        }
        StringBuilder imports = new StringBuilder();
        imports.append("import java.util.List;\n");
        if (hasObjectSnapshotRules()) {
            imports.append("import com.servpp.service.repository.ObjectSnapshotRule;\n")
                    .append("import com.servpp.service.repository.ObjectSnapshotRuleProvider;\n");
        }
        if (hasRepositoryHydrationRules()) {
            imports.append("import com.servpp.service.repository.RepositoryHydrationRuleProvider;\n")
                    .append("import com.servpp.service.repository.RepositoryHydratingServiceProxy.HydrationRule;\n");
        }
        return imports.toString();
    }

    public String getCalculationMetadataImports() {
        return hasCalculationAssignments()
                ? "import com.servpp.service.runtime.CalculationAssignment;\n"
                + "import com.servpp.service.runtime.CalculationMetadataProvider;\n"
                : "";
    }

    public String getCalculationMetadataInterface() {
        return hasCalculationAssignments() ? ", CalculationMetadataProvider" : "";
    }

    public String getCalculationAssignmentsMethod() {
        List<IOperationExpression> assignments = calculationAssignmentExpressions();
        if (assignments.isEmpty()) {
            return "";
        }
        StringBuilder method = new StringBuilder();
        method.append("    @Override\n");
        method.append("    public java.util.List<CalculationAssignment> getCalculationAssignments() {\n");
        method.append("        return java.util.List.of(\n");
        for (int i = 0; i < assignments.size(); i++) {
            IOperationExpression expression = assignments.get(i);
            method.append("                new CalculationAssignment(\"")
                    .append(escapeJava(typedCalculationReference((Reference) expression.getLeft())))
                    .append("\", java.util.List.of(");
            List<String> sourcePaths = sourceReferencePaths(expression);
            for (int sourceIndex = 0; sourceIndex < sourcePaths.size(); sourceIndex++) {
                if (sourceIndex > 0) {
                    method.append(", ");
                }
                method.append("\"").append(escapeJava(sourcePaths.get(sourceIndex))).append("\"");
            }
            method.append("), \"")
                    .append(escapeJava(metadataExpression(expression.getRight())))
                    .append("\")");
            if (i < assignments.size() - 1) {
                method.append(",");
            }
            method.append("\n");
        }
        method.append("        );\n");
        method.append("    }\n\n");
        return method.toString();
    }

    /** Typed references ({@code Entity.field}) that this service's calculation assigns. */
    public List<String> assignedFieldReferences() {
        return calculationAssignmentExpressions().stream()
                .map(expression -> typedCalculationReference((Reference) expression.getLeft())).toList();
    }

    private boolean hasCalculationAssignments() {
        return !calculationAssignmentExpressions().isEmpty();
    }

    private List<IOperationExpression> calculationAssignmentExpressions() {
        if (serviceType != IConstance.ServiceType.calculate || expressions == null) {
            return List.of();
        }
        return expressions.stream()
                .filter(expression -> expression != null
                        && expression.getOperation() instanceof IAssignOperation
                        && expression.getLeft() instanceof Reference reference
                        && (!businessImplementation || reference.getValue().contains(".")))
                .toList();
    }

    private List<String> sourceReferencePaths(IOperationExpression expression) {
        LinkedHashSet<String> paths = new LinkedHashSet<>();
        if (expression.getOperation() instanceof IAssignOperation assignOperation
                && assignOperation.getAssocOperation() != null
                && !assignOperation.getAssocOperation().isBlank()
                && expression.getLeft() instanceof Reference leftReference) {
            paths.add(typedCalculationReference(leftReference));
        }
        collectSourceReferencePaths(expression.getRight(), paths);
        return List.copyOf(paths);
    }

    private void collectSourceReferencePaths(IExpression expression, LinkedHashSet<String> paths) {
        if (expression == null) {
            return;
        }
        if (expression instanceof Reference reference) {
            if (!(reference instanceof com.servpp.lang.models.app.expr.CalculationReference ref && ref.local && !ref.getValue().contains("."))) {
                paths.add(typedCalculationReference(reference));
            }
            return;
        }
        if (expression instanceof IOperationExpression operationExpression) {
            collectSourceReferencePaths(operationExpression.getLeft(), paths);
            collectSourceReferencePaths(operationExpression.getRight(), paths);
        }
        if (expression instanceof com.servpp.lang.models.app.expr.CalculationFunction function) {
            function.getArguments().forEach(argument -> collectSourceReferencePaths(argument, paths));
        }
        if (expression instanceof com.servpp.lang.models.app.expr.ConditionalExpression conditional) {
            collectSourceReferencePaths(conditional.getCondition(), paths);
            collectSourceReferencePaths(conditional.getWhenTrue(), paths);
            collectSourceReferencePaths(conditional.getWhenFalse(), paths);
        }
    }

    private String metadataExpression(IExpression expression) {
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
            return function.getName() + "(" + function.getArguments().stream().map(this::metadataExpression)
                    .collect(Collectors.joining(", ")) + ")";
        }
        if (expression instanceof com.servpp.lang.models.app.expr.ConditionalExpression conditional) {
            return "(" + metadataExpression(conditional.getCondition()) + " ? " + metadataExpression(conditional.getWhenTrue())
                    + " : " + metadataExpression(conditional.getWhenFalse()) + ")";
        }
        if (expression instanceof IOperationExpression operationExpression) {
            String operator = operationExpression.getOperation() == null
                    ? ""
                    : operationExpression.getOperation().getOperator();
            String left = metadataExpression(operationExpression.getLeft());
            String right = metadataExpression(operationExpression.getRight());
            if (operationExpression.getOperation() instanceof com.servpp.lang.general.app.BracketOperation brackets
                    && left.isBlank()) {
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

    private String typedCalculationReference(Reference reference) {
        if (reference instanceof com.servpp.lang.models.app.expr.CalculationReference ref && ref.local && ref.root != null
                && reference.getValue().contains(".")) {
            return ref.root.getType().getName() + reference.getValue().substring(reference.getValue().indexOf('.'));
        }
        return typedReferencePath(reference.getValue());
    }

    private String typedReferencePath(String path) {
        if (path == null || path.isBlank() || serviceBody == null) {
            return path;
        }
        int dot = path.indexOf('.');
        if (dot <= 0) {
            return path;
        }
        String root = path.substring(0, dot);
        String suffix = path.substring(dot + 1);
        for (SppLocalVar localVar : serviceBody.getSppLocalVarList()) {
            if (root.equals(localVar.getName()) && localVar.getType() != null) {
                return localVar.getType().getName() + "." + suffix;
            }
        }
        return path;
    }

    private String escapeJava(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    public String getObjectSnapshotInterface() {
        StringBuilder interfaces = new StringBuilder();
        if (scopeItem != null && scopeItem.hasQueryBindings()) {
            interfaces.append(", com.servpp.service.query.QueryBindingProvider");
        }
        if (hasObjectSnapshotRules()) {
            interfaces.append(", ObjectSnapshotRuleProvider");
        }
        if (hasRepositoryHydrationRules()) {
            interfaces.append(", RepositoryHydrationRuleProvider");
        }
        return interfaces.toString();
    }

    public String getCompensationImports() {
        if (!hasCompensationServices()) {
            return "";
        }
        return ((hasObjectSnapshotRules() || hasRepositoryHydrationRules()) ? "" : "import java.util.List;\n")
                + "import com.servpp.service.transaction.CompensationRuleProvider;\n";
    }

    public String getCompensationInterface() {
        return hasCompensationServices() ? ", CompensationRuleProvider" : "";
    }

    public String getCompensationScenarioInterface() {
        return hasCompensationServices() ? " implements CompensationRuleProvider" : "";
    }

    public String getRemoteCompensationImports() {
        if (!hasRemoteCompensationServices()) {
            return "";
        }
        return "import com.servpp.service.runtime.RemoteCompensationRuleProvider;\n"
                + "import java.util.List;\n";
    }

    public String getRemoteCompensationInterface() {
        return hasRemoteCompensationServices() ? ", RemoteCompensationRuleProvider" : "";
    }

    public String getScenarioServiceInterfaces() {
        List<String> interfaces = new ArrayList<>();
        if (hasCompensationServices()) {
            interfaces.add("CompensationRuleProvider");
        }
        if (hasSagaTransactionCallServices()) {
            interfaces.add("SagaTransactionCallProvider");
        }
        interfaces.add("ScopeMetadataProvider");
        interfaces.add("GeneratedServiceKindProvider");
        return " implements " + String.join(", ", interfaces);
    }

    public boolean isIdempotencyExecutionRequired() {
        return systemIdempotencyEnabled && (serviceType == IConstance.ServiceType.update
                || getType() == IConstance.CompilationUnitType.scenario && updateEntry)
                || systemDuplicateGuardEnabled && getType() == IConstance.CompilationUnitType.scenario
                    && scopeItem != null && !scopeItem.getIdempotencyKeyPaths().isEmpty();
    }

    // The service template engine treats every non-null section value as present, including false.
    public SppService getIdempotencyExecution() { return isIdempotencyExecutionRequired() ? this : null; }
    public SppService getEntryExecution() { return serviceType == IConstance.ServiceType.update ? this : null; }

    public String getIdempotencyInvocationCondition() {
        List<String> origins = new ArrayList<>();
        if (systemIdempotencyEnabled && updateEntry) origins.add("invocation.origin() == InvocationContext.Origin.SERVICE");
        if (systemDuplicateGuardEnabled && getType() == IConstance.CompilationUnitType.scenario
                && scopeItem != null && !scopeItem.getIdempotencyKeyPaths().isEmpty())
            origins.add("invocation.origin() == InvocationContext.Origin.USER");
        return "invocation.mode() == InvocationContext.Mode.REMOTE && (" + String.join(" || ", origins) + ")";
    }

    public String getGeneratedServiceKindLiteral() {
        if (getType() == IConstance.CompilationUnitType.scenario) {
            return "SCENARIO";
        }
        if (serviceType == IConstance.ServiceType.query) {
            return "ATOMIC_QUERY";
        }
        if (serviceType == IConstance.ServiceType.update) {
            return "ATOMIC_UPDATE";
        }
        if (serviceType == IConstance.ServiceType.check) {
            return "ATOMIC_CHECK";
        }
        if (serviceType == IConstance.ServiceType.calculate) {
            return "ATOMIC_CALCULATE";
        }
        return "UNKNOWN";
    }

    public String getGeneratedServiceKindMethods() {
        return "    private static final GeneratedServiceKind $SPP_KIND = GeneratedServiceKind." + getGeneratedServiceKindLiteral() + ";\n\n"
                + "    @Override\n"
                + "    public GeneratedServiceKind getGeneratedServiceKind() {\n"
                + "        return $SPP_KIND;\n"
                + "    }\n\n";
    }

    public String getScopeInputHeaderNameLiteral() {
        return headerNameLiteral(scopeItem == null || scopeItem.getScopeDefine() == null
                ? null
                : scopeItem.getScopeDefine().getIn());
    }

    public String getScopeOutputHeaderNameLiteral() {
        return headerNameLiteral(scopeItem == null || scopeItem.getScopeDefine() == null
                ? null
                : scopeItem.getScopeDefine().getOut());
    }

    public String getScopeLocalLiteral() {
        return String.valueOf(scopeItem == null || scopeItem.isLocal());
    }

    public String getScopeAsyncLiteral() {
        return String.valueOf(scopeItem != null && scopeItem.isAsync());
    }

    public String getIdempotencyKeyRequiredLiteral() {
        return String.valueOf(requiresIdempotencyKey());
    }

    public String getIdempotencyKeyFieldNameLiteral() {
        if (scopeItem == null || scopeItem.getScopeDefine() == null || scopeItem.getScopeDefine().getIn() == null) {
            return "null";
        }
        String fieldName = scopeItem.getScopeDefine().getIn().getPreferredUniqueIdempotencyFieldName();
        if (fieldName == null || fieldName.isBlank()) {
            return "null";
        }
        return "\"" + fieldName + "\"";
    }

    private boolean requiresIdempotencyKey() {
        return systemIdempotencyEnabled && scopeItem != null && !scopeItem.isLocal() && updateEntry;
    }

    private boolean requiresLocalAtomicUpdateBinding() {
        return scopeItem != null
                && (scopeItem.getResourceId() != null
                || scopeItem.getTransactionType() == IConstance.TransactionType.at
                || scopeItem.getTransactionType() == IConstance.TransactionType.tcc
                || scopeItem.getTransactionType() == IConstance.TransactionType.quantum);
    }

    public boolean isBusinessManagedIdempotency() { return scopeItem != null && scopeItem.isBusinessManagedIdempotency(); }

    private boolean updateEntry;
    public void setUpdateEntry(boolean value) { updateEntry = value; }
    public boolean isUpdateEntry() { return updateEntry; }

    public String getDeclaredIdempotencyMethods() {
        if (scopeItem == null || scopeItem.getIdempotencyKeyPaths().isEmpty()) return "";
        String keys = scopeItem.getIdempotencyKeyPaths().stream().map(path -> "\"" + path + "\"")
                .collect(Collectors.joining(",", "java.util.List.of(", ")"));
        return (scopeItem.getDuplicateWindow() == null ? "" : "    @Override public String getDuplicateWindow() { return \"" + scopeItem.getDuplicateWindow() + "\"; }\n")
                + "    @Override public java.util.List<String> getDeclaredIdempotencyKeyPaths() { return " + keys + "; }\n"
                + (scopeItem.getIdempotencyFactsPath() == null ? "" : "    @Override public String getDeclaredIdempotencyFactsPath() { return \"" + scopeItem.getIdempotencyFactsPath() + "\"; }\n")
                + "    @Override public java.util.List<String> getDeclaredIdempotencyFactsPaths() { return "
                + scopeItem.getIdempotencyFactsPaths().stream().map(path -> "\"" + path + "\"").collect(Collectors.joining(",", "java.util.List.of(", ")")) + "; }\n";
    }

    public String getScopeMetadataMethods() {
        return (scopeItem != null && scopeItem.isIrreversible()
                    ? "    @Override public boolean isIrreversibleExternal() { return true; }\n" : "")
                + "    @Override public boolean isSystemIdempotencyEnabled() { return " + systemIdempotencyEnabled + "; }\n"
                + "    @Override public boolean isSystemDuplicateGuardEnabled() { return " + systemDuplicateGuardEnabled + "; }\n"
                + "    @Override public boolean isSystemPartialUpdateEnabled() { return " + systemPartialUpdateEnabled + "; }\n"
                + "    @Override public boolean isUpdateEntry() { return " + updateEntry + "; }\n" + getDeclaredIdempotencyMethods() + "    @Override\n"
                + "    public boolean isLocalScope() {\n"
                + "        return " + getScopeLocalLiteral() + ";\n"
                + "    }\n\n"
                + "    @Override\n"
                + "    public boolean isAsyncScope() {\n"
                + "        return " + getScopeAsyncLiteral() + ";\n"
                + "    }\n\n"
                + "    @Override\n"
                + "    public String getInputHeaderName() {\n"
                + "        return " + getScopeInputHeaderNameLiteral() + ";\n"
                + "    }\n\n"
                + "    @Override\n"
                + "    public String getOutputHeaderName() {\n"
                + "        return " + getScopeOutputHeaderNameLiteral() + ";\n"
                + "    }\n\n"
                + "    @Override\n"
                + "    public boolean requiresPhysicalBackendBinding() {\n"
                + "        return " + getPhysicalBindingRequiredLiteral() + ";\n"
                + "    }\n\n"
                + "    @Override\n"
                + "    public boolean requiresIdempotencyKey() {\n"
                + "        return " + getIdempotencyKeyRequiredLiteral() + ";\n"
                + "    }\n\n"
                + "    @Override\n"
                + "    public String getIdempotencyKeyFieldName() {\n"
                + "        return " + getIdempotencyKeyFieldNameLiteral() + ";\n"
                + "    }\n\n"
                + "    @Override\n"
                + "    public java.util.List<String> getServiceParameterNames() {\n"
                + "        return " + getServiceParameterNamesLiteral() + ";\n"
                + "    }\n\n"
                + "    @Override\n"
                + "    public java.util.List<String> getServiceContextParameterNames() {\n"
                + "        return " + getServiceContextParameterNamesLiteral() + ";\n"
                + "    }\n\n";
    }

    private String getServiceParameterNamesLiteral() {
        if (serviceBody == null || serviceBody.getSppLocalVarList().isEmpty()) {
            return "java.util.List.of()";
        }
        return serviceBody.getSppLocalVarList().stream()
                .map(SppLocalVar::getParticipantWireName)
                .map(name -> "\"" + name + "\"")
                .collect(Collectors.joining(", ", "java.util.List.of(", ")"));
    }

    private String getServiceContextParameterNamesLiteral() {
        if (serviceBody == null || serviceBody.getSppLocalVarList().isEmpty()) {
            return "java.util.List.of()";
        }
        return serviceBody.getSppLocalVarList().stream()
                .filter(SppLocalVar::isContextParameter)
                .map(SppLocalVar::getParticipantWireName)
                .map(name -> "\"" + name + "\"")
                .collect(Collectors.joining(", ", "java.util.List.of(", ")"));
    }

    public String getPhysicalBindingRequiredLiteral() {
        return String.valueOf(scopeItem != null
                && scopeItem.isLocal()
                && (getTransactionResourceIdDeclaredInApp() || "SAGA".equals(getTransactionModeName())));
    }

    private boolean getTransactionResourceIdDeclaredInApp() {
        return scopeItem != null && scopeItem.getResourceId() != null && !scopeItem.getResourceId().isBlank();
    }

    private String headerNameLiteral(AppHeader header) {
        if (header == null || header.getName() == null || header.getName().isBlank()) {
            return "null";
        }
        return "\"" + header.getName() + "\"";
    }

    public boolean hasPersistenceRules() {
        return scopeItem != null && !scopeItem.getPersistenceRules().isEmpty();
    }

    public SppCompilationUnit getDefaultPersistenceClass() {
        return hasPersistenceRules() ? null : defaultClass;
    }

    public String getPersistenceInterface() {
        return hasPersistenceRules() ? ", com.servpp.service.repository.RepositoryWriteRuleProvider" : "";
    }

    public record PersistenceProjection(SppClass player, SharedPlayerBinding binding, boolean requiresPerformer) { }
    private final Map<Integer, PersistenceProjection> persistenceProjections = new LinkedHashMap<>();

    void setPersistenceProjection(int argument, SppClass player, SharedPlayerBinding binding, boolean requiresPerformer) {
        persistenceProjections.put(argument, new PersistenceProjection(player, binding, requiresPerformer));
    }

    public PersistenceProjection getPersistenceProjection(int argument) {
        return persistenceProjections.get(argument);
    }

    boolean hasPersistenceProjection(int argument, SppClass player) {
        var projection = persistenceProjections.get(argument);
        return projection != null && projection.player() == player;
    }

    public String getPersistenceRuleMethods() {
        if (!hasPersistenceRules()) { return ""; }
        String prefix = "com.servpp.service.repository.";
        java.util.List<String> rules = new java.util.ArrayList<>();
        for (var rule : scopeItem.getPersistenceRules()) {
            var version = scopeItem.getPersistenceVersions().stream()
                    .filter(v -> v.proposed().argumentIndex() == rule.argumentIndex()).findFirst().orElse(null);
            String guard = version == null ? "null" : "new " + prefix + "RepositoryWriteRule.VersionCheck("
                    + version.expected().argumentIndex() + ", \"" + version.expected().getObjectIdPath()
                    + "\", \"" + version.proposed().getObjectIdPath() + "\", " + version.advanceVersion() + ")";
            String keys = rule.keys().stream().map(k -> "\"" + (k.getObjectType().equals(rule.objectType()) ? k.getObjectIdPath() : "@performer:" + k.objectPath()) + "\"")
                    .collect(Collectors.joining(", ", "java.util.List.of(", ")"));
            var projection = persistenceProjections.get(rule.argumentIndex());
            String projectionArgument = projection == null ? "" : ", new " + prefix
                    + "RepositoryWriteRule.ArgumentProjection(" + getBasePackage() + "." + getDomainName()
                    + ".model." + projection.player().getName() + ".class, " + projection.binding().javaFields() + ", "
                    + projection.requiresPerformer() + ")";
            var blankKeys = new java.util.ArrayList<String>();
            String keyOwner = projection == null ? rule.objectType() : projection.player().getName();
            for (var key : rule.keys()) {
                if (!key.getObjectType().equals(rule.objectType())) continue;
                String literal = blankKeyLiteral(keyOwner, key.getObjectIdPath());
                if (literal != null) blankKeys.add("\"" + key.getObjectIdPath() + "\", " + literal);
            }
            if (!blankKeys.isEmpty()) projectionArgument = (projection == null ? ", null" : projectionArgument)
                    + ", java.util.Map.of(" + String.join(", ", blankKeys) + ")";
            rules.add("new " + prefix + "RepositoryWriteRule(" + prefix + "RepositoryWriteRule.Operation."
                    + (rule.operation().equals("insertIfAbsent") ? "INSERT_IF_ABSENT" : rule.operation().toUpperCase(java.util.Locale.ROOT)) + ", " + rule.argumentIndex()
                    + ", \"" + rule.objectType() + "\", " + keys + ", " + guard + projectionArgument + ")");
        }
        return "    private java.util.function.Supplier<" + prefix + "ObjectRepository> $sppRepositorySupplier;\n"
                + "    @Override public void configureRepositoryWrites(java.util.function.Supplier<" + prefix
                + "ObjectRepository> repository) { this.$sppRepositorySupplier = repository; }\n"
                + "    @Override public Object getRepositoryTransactionResource() {\n"
                + "        if ($sppRepositorySupplier == null) throw new IllegalStateException(\"PERSISTENCE_REPOSITORY_REQUIRED\");\n"
                + "        return $sppRepositorySupplier.get().transactionResourceIdentity();\n    }\n"
                + "    @Override public void executeInRepositoryScope(Runnable action) {\n"
                + "        if ($sppRepositorySupplier == null) throw new IllegalStateException(\"PERSISTENCE_REPOSITORY_REQUIRED\");\n"
                + "        $sppRepositorySupplier.get().executeInTransaction(action);\n    }\n"
                + "    @Override public java.util.List<" + prefix + "RepositoryWriteRule> getRepositoryWriteRules() {\n"
                + "        return java.util.List.of(" + String.join(",\n                ", rules) + ");\n    }\n";
    }

    private java.util.List<SppRoleMapper> roleBindings = java.util.List.of();
    public void setRoleBindings(java.util.List<SppRoleMapper> bindings) { roleBindings = bindings; }
    public String getRoleBindingCompletionStatement() {
        if (isCheckService() || roleBindings.isEmpty()) return "";
        String model = getBasePackage()+"."+getDomainName()+".model.";
        var definitions = roleBindings.stream().map(this::roleDefinition).collect(Collectors.joining(", "));
        var roots = serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getName).collect(Collectors.joining(", "));
        return "        com.servpp.service.runtime.MaterializedRolePerformers.bind(java.util.List.of("+definitions+"), new Object[]{"+roots+"});";
    }
    public String getBusinessNumberAssignmentStatement() {
        if (scopeItem == null) return "";
        return java.util.stream.Stream.concat(scopeItem.getBusinessNumbers().stream().map(number ->
            "        com.servpp.service.runtime.BusinessNumbering.assign("+serviceBody.getLocalVar(number.target().argumentIndex()).getName()
            +", \""+number.target().getObjectIdPath()+"\", \""+number.prefix()+"\");"),
            scopeItem.getRecordValues().stream().map(value ->
            "        " + com.servpp.lang.models.app.TechnicalServices.javaRecordInsert(
                serviceBody.getLocalVar(value.target().argumentIndex()).getName(), value))).collect(Collectors.joining("\n"));
    }

    public String getPersistencePreparationStatement() {
        if (!hasPersistenceRules()) { return ""; }
        String arguments = serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getName)
                .collect(Collectors.joining(", "));
        return "        var $sppPersistenceSession = com.servpp.service.repository.RepositoryWriteSession.prepare("
                + "this.$sppRepositorySupplier, getRepositoryWriteRules(), new Object[]{" + arguments + "});";
    }

    public String getPersistenceCompletionStatement() {
        if (!hasPersistenceRules()) return "";
        String owned = ownedRolePersistenceStatement();
        return owned.isEmpty() ? "        $sppPersistenceSession.persist();"
                : "delete".equals(persistenceOperation) ? "        $sppPersistenceSession.persist();\n" + owned
                : owned + "\n        $sppPersistenceSession.persist();";
    }

    public String getDefaultPersistenceStatement() {
        if (getDefaultPersistenceClass() == null || returnsDefaultQueryResult()) {
            return "";
        }
        String arguments = serviceBody.getSppLocalVarList().stream()
                .map(SppLocalVar::getName)
                .collect(Collectors.joining(","));
        return "        mapper" + defaultClass.getName() + "." + funcName + "(" + arguments + ");";
    }

    /**
     * A generated Get/Search service is void like every participant service, so its mapper result
     * belongs to the response object that {@code execute} creates, not to the void method.
     */
    public String getDefaultQueryResponseStatement() {
        if (getDefaultPersistenceClass() == null || !returnsDefaultQueryResult()) {
            return "";
        }
        String arguments = serviceBody.getSppLocalVarList().stream()
                .map(SppLocalVar::getRequestArgumentCall)
                .collect(Collectors.joining(","));
        SppLocalVar returnValue = returns.getSppLocalVarList().get(0);
        return "        ret.set" + NameUtil.firstToLowerCase(returnValue.getParticipantWireName(), false)
                + "(  mapper" + defaultClass.getName() + "."
                + funcName + "(" + arguments + ") );";
    }

    private boolean returnsDefaultQueryResult() {
        return serviceType == IConstance.ServiceType.query && !returns.getSppLocalVarList().isEmpty();
    }

    private String queryBindingsMethod() {
        if (scopeItem == null || !scopeItem.hasQueryBindings()) return "";
        var method = new StringBuilder("    @Override\n    public java.util.List<com.servpp.service.query.QueryBinding> getQueryBindings() {\n        return java.util.List.of(\n");
        var rules = scopeItem.getQueryBindings();
        for (int i = 0; i < rules.size(); i++) {
            var rule = rules.get(i);
            method.append("                new com.servpp.service.query.QueryBinding(\"").append(getFuncName()).append("\", \"")
                    .append(escapeJava(rule.provider())).append("\", \"").append(escapeJava(rule.reference())).append("\", ")
                    .append(rule.argumentIndex()).append(", \"").append(escapeJava(rule.member())).append("\")")
                    .append(i < rules.size() - 1 ? ",\n" : "\n");
        }
        return method.append("        );\n    }\n\n").toString();
    }

    public String getObjectSnapshotRulesMethod() {
        if (!hasObjectSnapshotRules() && !hasRepositoryHydrationRules()) {
            return queryBindingsMethod();
        }
        StringBuilder method = new StringBuilder(queryBindingsMethod());
        if (hasObjectSnapshotRules()) {
            method.append("    @Override\n");
            method.append("    public List<ObjectSnapshotRule> getObjectSnapshotRules() {\n");
            method.append("        return List.of(\n");
            List<com.servpp.lang.models.app.ObjectSnapshotRule> rules = scopeItem.getObjectSnapshotRules();
            for (int i = 0; i < rules.size(); i++) {
                com.servpp.lang.models.app.ObjectSnapshotRule rule = rules.get(i);
                method.append("                ObjectSnapshotRule.");
                if (rule.source() == com.servpp.lang.models.app.ObjectSnapshotRule.Source.argument) {
                    method.append(rule.appDdlInferred() ? "appDdlArgument(" : "argument(")
                            .append(rule.argumentIndex())
                            .append(", \"")
                            .append(rule.getObjectType())
                            .append("\", ");
                    appendObjectSnapshotIdPaths(method, rule);
                    appendObjectSnapshotTimingAndRepository(method, rule);
                    method.append(")");
                } else if (rule.source() == com.servpp.lang.models.app.ObjectSnapshotRule.Source.current) {
                    method.append("current(\"")
                            .append(rule.getObjectType())
                            .append("\", ");
                    appendObjectSnapshotIdPaths(method, rule);
                    appendObjectSnapshotTimingAndRepository(method, rule);
                    method.append(")");
                } else {
                    method.append("transaction(");
                    if (rule.repositoryName() != null) {
                        method.append("ObjectSnapshotRule.Timing.")
                                .append(objectSnapshotRuntimeTimingName(rule.timing()))
                                .append(", \"")
                                .append(rule.repositoryName())
                                .append("\"");
                    } else if (rule.timing() != com.servpp.lang.models.app.ObjectSnapshotRule.Timing.afterCommit) {
                        method.append("ObjectSnapshotRule.Timing.")
                                .append(objectSnapshotRuntimeTimingName(rule.timing()));
                    }
                    method.append(")");
                }
                if (i < rules.size() - 1) {
                    method.append(",");
                }
                method.append("\n");
            }
            method.append("        );\n");
            method.append("    }\n\n");
        }
        if (hasRepositoryHydrationRules()) {
            method.append("    @Override\n");
            method.append("    public List<HydrationRule> getRepositoryHydrationRules() {\n");
            method.append("        return List.of(\n");
            List<com.servpp.lang.models.app.RepositoryHydrationRule> rules =
                    scopeItem.getRepositoryHydrationRules();
            for (int i = 0; i < rules.size(); i++) {
                com.servpp.lang.models.app.RepositoryHydrationRule rule = rules.get(i);
                method.append("                ");
                appendRepositoryHydrationRule(method, rule);
                appendRepositoryKeyRewrites(method, rule);
                var projection = repositoryResultProjections.get(rule.responseMethodName());
                if (projection != null) {
                    method.append(".projectResult(").append(getBasePackage()).append(".").append(getDomainName())
                            .append(".model.").append(projection.source().getName()).append(".class, ")
                            .append(projection.javaFields()).append(")");
                }
                if (scopeItem.isOptionalRepository()) { method.append(".asOptional()"); }
                var readTarget = serviceBody.getQualifieField(rule.responseMethodName());
                if (readTarget != null) method.append(".transactionRead(").append(!hasQuantumFields(readTarget.getType())).append(")");
                if (scopeItem.isRepositoryReadLocked()) { method.append(".forUpdate()"); }
                if (i < rules.size() - 1) {
                    method.append(",");
                }
                method.append("\n");
            }
            method.append("        );\n");
            method.append("    }\n\n");
        }
        return method.toString();
    }

    private final Map<String, SharedPlayerBinding> repositoryResultProjections = new LinkedHashMap<>();

    public SharedPlayerBinding getRepositoryResultProjection(String target) {
        return repositoryResultProjections.get(target);
    }

    void setRepositoryResultProjection(String target, SharedPlayerBinding projection) {
        repositoryResultProjections.put(target, projection);
    }

    private String repositoryParticipantTarget(com.servpp.lang.models.app.RepositoryHydrationRule rule) {
        String[] path = rule.responseMethodName().split("\\.", 2);
        var parameters = serviceBody.getSppLocalVarList();
        for (int index = 0; index < parameters.size(); index++) if (parameters.get(index).getName().equals(path[0]))
            return "@participant:" + index + ":" + (path.length == 1 ? "" : path[1]);
        throw new IllegalStateException("Undefined query participant " + rule.responseMethodName());
    }

    private void appendRepositoryKeyRewrites(StringBuilder method,
                                             com.servpp.lang.models.app.RepositoryHydrationRule rule) {
        if (rule.keyRewrites().isEmpty()) return;
        var entries = new java.util.StringJoiner(", ", ".interceptKeys(java.util.Map.ofEntries(", "))");
        for (var target : rule.keyTargets()) {
            String path = target.getRepositoryObjectIdPath();
            var expression = rule.keyRewrites().get(path);
            if (expression == null) continue;
            var terms = new java.util.StringJoiner(" + ");
            for (var term : expression) {
                terms.add(term.literal() ? repositoryKeyJavaLiteral(term.text()) : "keys.apply(\"" + term.text() + "\")");
            }
            entries.add("java.util.Map.entry(\"" + path + "\", keys -> " + terms + ")");
        }
        method.append(entries);
    }

    private String repositoryKeyJavaLiteral(String token) {
        StringBuilder java = new StringBuilder(token.length());
        for (int index = 0; index < token.length(); index++) {
            char ch = token.charAt(index);
            if (ch == '\\') {
                int start = index++;
                if (token.charAt(index) == 'u') {
                    int end = index + 5;
                    int value = Integer.parseInt(token.substring(index + 1, end), 16);
                    // Java expands Unicode escapes before it recognizes string literals.
                    if (value < 256) java.append(String.format("\\%03o", value));
                    else java.append(token, start, end);
                    index = end - 1;
                } else {
                    java.append(token, start, index + 1);
                }
            } else if (ch == '\n') {
                java.append("\\n");
            } else if (ch == '\r') {
                java.append("\\r");
            } else {
                java.append(ch);
            }
        }
        return java.toString();
    }

    /** Java for the blankable-key form of an entity key part declared with the APP {@code key} marker, or null. */
    private String blankKeyLiteral(String type, String path) {
        if (declaringDomain == null || type == null || path == null || path.isEmpty()
                || path.contains(".") || path.startsWith("@")) return null;
        var policy = com.servpp.lang.models.app.BlankPolicy.declaredKey(declaringDomain, type, path);
        if (policy == null || !(declaringDomain.getSppClass(type) instanceof SppClass owner)
                || owner.getField(path) == null) return null;
        return "new com.servpp.service.repository.BlankKey(" + policy.readsNull() + ", " + policy.readsEmpty()
                + ", " + policy.readsSpaces() + ", " + policy.canonicalJava(owner.getField(path)) + ")";
    }

    private String blankKeyArgument(com.servpp.lang.models.app.RepositoryHydrationRule.KeyTarget target) {
        String literal = blankKeyLiteral(com.servpp.lang.models.app.RepositoryHydrationRule.objectType(
                target.repositoryObjectPath()), target.getRepositoryObjectIdPath());
        return literal == null ? "" : ", " + literal;
    }

    private void appendRepositoryHydrationRule(StringBuilder method,
                                               com.servpp.lang.models.app.RepositoryHydrationRule rule) {
        if (!rule.queryForm() && rule.keyTargets().size() == 1) {
            com.servpp.lang.models.app.RepositoryHydrationRule.KeyTarget target = rule.firstKey();
            if (target.objectPath().equals(target.repositoryObjectPath()) && blankKeyArgument(target).isEmpty()) {
                method.append("new HydrationRule(\"")
                        .append(getFuncName())
                        .append("\", ")
                        .append(rule.argumentIndex())
                        .append(", \"")
                        .append(rule.getObjectType())
                        .append("\", \"")
                        .append(rule.getObjectIdPath())
                        .append("\", \"")
                        .append(repositoryParticipantTarget(rule))
                        .append("\", ")
                        .append(rule.repositoryName() == null ? "null" : "\"" + rule.repositoryName() + "\"")
                        .append(", ")
                        .append(rule.appDdlInferred())
                        .append(", ")
                        .append(rule.sourceHint() == null ? "null" : "\"" + rule.sourceHint() + "\"")
                        .append(")");
                return;
            }
            method.append("new HydrationRule(\"")
                    .append(getFuncName())
                    .append("\", \"")
                    .append(rule.getObjectType())
                    .append("\", List.of(new HydrationRule.KeyTarget(")
                    .append(target.argumentIndex())
                    .append(", \"")
                    .append(target.getObjectType())
                    .append("\", \"")
                    .append(target.getObjectIdPath())
                    .append("\", \"")
                    .append(target.getRepositoryObjectIdPath())
                    .append("\"").append(blankKeyArgument(target)).append(")), \"")
                    .append(repositoryParticipantTarget(rule))
                    .append("\", ")
                    .append(rule.repositoryName() == null ? "null" : "\"" + rule.repositoryName() + "\"")
                    .append(", ")
                    .append(rule.appDdlInferred())
                    .append(", ")
                    .append(rule.sourceHint() == null ? "null" : "\"" + rule.sourceHint() + "\"")
                    .append(")");
            return;
        }
        method.append("new HydrationRule(\"")
                .append(getFuncName())
                .append("\", \"")
                .append(rule.getObjectType())
                .append("\", List.of(");
        for (int i = 0; i < rule.keyTargets().size(); i++) {
            com.servpp.lang.models.app.RepositoryHydrationRule.KeyTarget target = rule.keyTargets().get(i);
            method.append("new HydrationRule.KeyTarget(")
                    .append(target.argumentIndex())
                    .append(", \"")
                    .append(target.getObjectType())
                    .append("\", \"")
                    .append(target.getObjectIdPath())
                    .append("\", \"")
                    .append(target.getRepositoryObjectIdPath())
                    .append("\"").append(blankKeyArgument(target)).append(")");
            if (target.op() != com.servpp.lang.models.app.RepositoryHydrationRule.Op.EQ) {
                method.append(".condition(\"").append(target.op()).append("\", ").append(target.tuple()).append(")");
            }
            if (target.isConstant()) method.append(".constant(").append(target.constant()).append(")");
            if (i < rule.keyTargets().size() - 1) {
                method.append(", ");
            }
        }
        method.append("), \"")
                .append(repositoryParticipantTarget(rule))
                .append("\", ")
                .append(rule.repositoryName() == null ? "null" : "\"" + rule.repositoryName() + "\"")
                .append(", ")
                .append(rule.appDdlInferred())
                .append(", ")
                .append(rule.sourceHint() == null ? "null" : "\"" + rule.sourceHint() + "\"")
                .append(")");
        if (rule.queryForm()) {
            method.append(".query(").append(rule.limit());
            if (rule.descending()) method.append(", true");
            method.append(")");
        }
    }

    private void appendObjectSnapshotTiming(StringBuilder method,
                                            com.servpp.lang.models.app.ObjectSnapshotRule rule) {
        if (rule.timing() == com.servpp.lang.models.app.ObjectSnapshotRule.Timing.afterCommit) {
            return;
        }
        method.append(", ObjectSnapshotRule.Timing.")
                .append(objectSnapshotRuntimeTimingName(rule.timing()));
    }

    private void appendObjectSnapshotTimingAndRepository(StringBuilder method,
                                                         com.servpp.lang.models.app.ObjectSnapshotRule rule) {
        if (rule.repositoryName() != null) {
            method.append(", ObjectSnapshotRule.Timing.")
                    .append(objectSnapshotRuntimeTimingName(rule.timing()))
                    .append(", \"")
                    .append(rule.repositoryName())
                    .append("\"");
            return;
        }
        appendObjectSnapshotTiming(method, rule);
    }

    private String objectSnapshotRuntimeTimingName(com.servpp.lang.models.app.ObjectSnapshotRule.Timing timing) {
        return switch (timing) {
            case before -> "BEFORE";
            case after -> "AFTER";
            case commit -> "COMMIT";
            case afterCommit -> "AFTER_COMMIT";
        };
    }

    private void appendObjectSnapshotIdPaths(StringBuilder method,
                                             com.servpp.lang.models.app.ObjectSnapshotRule rule) {
        if (rule.objectIdPaths().size() == 1) {
            method.append("\"").append(rule.getObjectIdPath()).append("\"");
            return;
        }
        method.append("List.of(");
        for (int i = 0; i < rule.objectIdPaths().size(); i++) {
            if (i > 0) {
                method.append(", ");
            }
            method.append("\"").append(rule.objectIdPaths().get(i)).append("\"");
        }
        method.append(")");
    }

    public String getCompensationServiceNamesMethod() {
        if (!hasCompensationServices()) {
            return "";
        }
        StringBuilder method = new StringBuilder();
        method.append("    @Override\n");
        method.append("    public List<String> getCompensationServiceNames() {\n");
        method.append("        return List.of(");
        List<String> serviceNames = scopeItem.getCompensationServiceNames();
        for (int i = 0; i < serviceNames.size(); i++) {
            if (i > 0) {
                method.append(", ");
            }
            method.append("\"").append(serviceNames.get(i)).append("\"");
        }
        method.append(");\n");
        method.append("    }\n\n");
        return method.toString();
    }

    public String getRemoteCompensationServiceNamesMethod() {
        if (!hasRemoteCompensationServices()) {
            return "";
        }
        StringBuilder method = new StringBuilder();
        method.append("    @Override\n");
        method.append("    public List<String> getRemoteCompensationServiceNames() {\n");
        method.append("        return List.of(");
        List<String> serviceNames = scopeItem.getRemoteCompensationServiceNames();
        for (int i = 0; i < serviceNames.size(); i++) {
            if (i > 0) {
                method.append(", ");
            }
            method.append("\"").append(serviceNames.get(i)).append("\"");
        }
        method.append(");\n");
        method.append("    }\n\n");
        return method.toString();
    }

    public String getSagaTransactionCallImports() {
        if (!hasSagaTransactionCallServices()) {
            return "";
        }
        return (hasCompensationServices() ? "" : "import java.util.List;\n")
                + "import com.servpp.service.runtime.SagaTransactionCallProvider;\n";
    }

    public String getSagaTransactionCallMethods() {
        List<String> serviceNames = getSagaTransactionCallServiceNames();
        if (serviceNames.isEmpty()) {
            return "";
        }
        StringBuilder method = new StringBuilder();
        method.append("    @Override\n");
        method.append("    public List<String> getSagaTransactionCallServiceNames() {\n");
        method.append("        return List.of(");
        for (int i = 0; i < serviceNames.size(); i++) {
            if (i > 0) {
                method.append(", ");
            }
            method.append("\"").append(serviceNames.get(i)).append("\"");
        }
        method.append(");\n");
        method.append("    }\n\n");
        return method.toString();
    }

    public boolean hasSagaTransactionCallServices() {
        return !getSagaTransactionCallServiceNames().isEmpty();
    }

    public List<String> getSagaTransactionCallServiceNames() {
        if (getType() != IConstance.CompilationUnitType.scenario
                || serviceBody == null
                || serviceBody.getSppServiceCallList() == null) {
            return List.of();
        }
        Set<String> names = new LinkedHashSet<>();
        Set<SppService> delegates = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        delegates.add(this);
        collectSagaTransactionCallServiceNames(serviceBody.getSppServiceCallList(), false, names, delegates);
        return List.copyOf(names);
    }

    private void collectSagaTransactionCallServiceNames(List<IServiceBodyStatement> statements,
                                                        boolean insideTransaction,
                                                        Set<String> names, Set<SppService> delegates) {
        if (statements == null) {
            return;
        }
        for (IServiceBodyStatement statement : statements) {
            if (statement instanceof SppServiceCall serviceCall) {
                collectSagaTransactionCallServiceNames(serviceCall.getGuardStatements(), insideTransaction, names, delegates);
                if (insideTransaction && serviceCall.getCallee() != null) {
                    names.add(serviceCall.getCallee().getFuncName());
                } else if (scopeItem != null && scopeItem.getTransactionType() == IConstance.TransactionType.saga
                        && serviceCall.getCallee() instanceof SppScenario callee
                        && callee.getScopeItem() != null && callee.getScopeItem().isLocal()
                        && delegates.add(callee)) {
                    collectSagaTransactionCallServiceNames(callee.getServiceBody().getSppServiceCallList(), false, names, delegates);
                }
            } else if (statement instanceof TransactionBlock transactionBlock) {
                collectSagaTransactionCallServiceNames(transactionBlock.getTransactionCallList(), true, names, delegates);
            } else if (statement instanceof ExecuteBlock executeBlock) {
                collectSagaTransactionCallServiceNames(executeBlock.getExecuteCallList(), insideTransaction, names, delegates);
            }
        }
    }

    public String getResponseHeaderImports() {
        AppHeader out = getOutHeader();
        if (out == null || !hasResponseHeaderDefaults(out)) {
            return "";
        }
        return "import " + getBasePackage() + "." + getDomainName() + ".model." + toJavaTypeName(out.getName()) + ";\n";
    }

    public String getResponseHeaderInitialization() {
        AppHeader out = getOutHeader();
        if (out == null || !hasResponseHeaderDefaults(out)) {
            return "";
        }
        StringBuilder initialization = new StringBuilder();
        initialization.append("        ret.appHeader(new ")
                .append(toJavaTypeName(out.getName()))
                .append("()");
        for (SppExtendField field : out.getSppExtendFields()) {
            if (field.getDefaultValue() == null || field.getDefaultValue().isBlank()) {
                continue;
            }
            initialization.append(".")
                    .append(field.getName())
                    .append("(")
                    .append(field.getDefaultValue())
                    .append(")");
        }
        initialization.append(");\n");
        return initialization.toString();
    }

    public String getTransactionResourceIdLiteral() {
        if (localServiceProvider != null) return localServiceProvider.getTransactionResourceIdLiteral();
        if (scopeItem != null && scopeItem.getResourceId() != null && !scopeItem.getResourceId().isBlank()) {
            return scopeItem.getResourceId();
        }
        List<QuantumServiceAttribute> attributes = getQuantumServiceAttributes();
        if (!attributes.isEmpty()) {
            return attributes.get(0).getGroupId();
        }
        List<String> assignedResources = collectAssignedResourceIds();
        if (!assignedResources.isEmpty()) {
            return String.join("+", assignedResources);
        }
        List<SppLocalVar> localVars = serviceBody.getSppLocalVarList();
        if (!localVars.isEmpty()) {
            return localVars.get(0).getType().getName();
        }
        return getFuncName();
    }

    private boolean isTccService() {
        return "TCC".equals(getTransactionModeName());
    }

    private boolean hasObjectSnapshotRules() {
        return scopeItem != null && scopeItem.hasObjectSnapshotRules();
    }

    private boolean hasRepositoryHydrationRules() {
        return scopeItem != null && scopeItem.hasRepositoryHydrationRules();
    }

    private boolean hasTccLifecycleServices() {
        return scopeItem != null && scopeItem.hasTccLifecycleServices();
    }

    private boolean hasTccReservationRules() {
        return scopeItem != null && scopeItem.hasTccReservationRules();
    }

    private boolean hasCompensationServices() {
        return scopeItem != null && scopeItem.hasCompensationServices();
    }

    private boolean hasRemoteCompensationServices() {
        return scopeItem != null && scopeItem.hasRemoteCompensationServices();
    }

    public boolean hasWriteOperations() {
        return !collectAssignedResourceIds().isEmpty();
    }

    public List<String> getWriteOperationPaths() {
        return collectAssignedReferencePaths();
    }

    public List<String> getAssignedQuantumAttributeIds() {
        return collectAssignedQuantumServiceAttributes().stream()
                .map(QuantumServiceAttribute::getAttributeId).distinct()
                .toList();
    }

    public Map<String, Set<String>> getAssignedQuantumAttributeDirections() {
        if (expressions == null || expressions.isEmpty()) {
            return Map.of();
        }
        Map<String, Set<String>> directions = new LinkedHashMap<>();
        for (IOperationExpression expression : expressions) {
            if (!(expression.getOperation() instanceof IAssignOperation assignOperation)) {
                continue;
            }
            String direction = quantumAssignmentDirection(expression, assignOperation);
            if (direction == null) {
                continue;
            }
            IExpression left = expression.getLeft();
            if (left instanceof Reference reference) {
                QuantumServiceAttribute attribute = toQuantumServiceAttribute(reference);
                if (attribute != null) {
                    directions.computeIfAbsent(attribute.getAttributeId(), key -> new LinkedHashSet<>())
                            .add(direction);
                }
            }
        }
        return directions;
    }

    private String quantumAssignmentDirection(IOperationExpression expression, IAssignOperation assignOperation) {
        String assocOperation = assignOperation.getAssocOperation();
        if ("+".equals(assocOperation)) {
            return "increase";
        }
        if ("-".equals(assocOperation)) {
            return "decrease";
        }
        if (assocOperation == null && isZeroLiteral(expression.getRight())) {
            return "decrease";
        }
        if (assocOperation == null && expression.getLeft() instanceof Reference assignedReference) {
            return inferSimpleAssignmentDirection(assignedReference, expression.getRight());
        }
        return null;
    }

    private String inferSimpleAssignmentDirection(Reference assignedReference, IExpression rightExpression) {
        if (!(rightExpression instanceof IOperationExpression operationExpression)) {
            return null;
        }
        String operator = operationExpression.getOperation().getOperator();
        if ("+".equals(operator)
                && (isSameReference(assignedReference, operationExpression.getLeft())
                || isSameReference(assignedReference, operationExpression.getRight()))) {
            return "increase";
        }
        if ("-".equals(operator) && isSameReference(assignedReference, operationExpression.getLeft())) {
            return "decrease";
        }
        return null;
    }

    private boolean isSameReference(Reference reference, IExpression expression) {
        return expression instanceof Reference otherReference
                && reference.getValue() != null
                && reference.getValue().equals(otherReference.getValue());
    }

    private boolean isZeroLiteral(IExpression expression) {
        return expression instanceof Literal literal
                && literal.getValue() != null
                && literal.getValue().matches("0+(\\.0+)?");
    }

    private void collectQuantumServiceAttributes() {
        // The provider owns its conservation records; an APP-bound facade must not record the same movement twice.
        if (localServiceBinding != null || !quantumService && !declaredQuantumService
                && (scopeItem == null || !scopeItem.hasQuantumConservationAttributes())) return;
        // Enlisted persistence stores a prepared record; value movement belongs to its conserved service.
        if (hasPersistenceRules() && !scopeItem.hasQuantumConservationAttributes()) { return; }
        List<QuantumServiceAttribute> assignedAttributes = collectAssignedQuantumServiceAttributes();
        if (usesBoundTransferEndpoints()
                || !assignedAttributes.isEmpty() && (scopeItem == null || !scopeItem.hasQuantumConservationAttributes())) {
            assignedAttributes.forEach(this::addQuantumServiceAttribute);
            return;
        }

        Map<String, Set<Integer>> writers = assignedAttributes.stream().collect(Collectors.groupingBy(
                QuantumServiceAttribute::getAttributeId,
                Collectors.mapping(QuantumServiceAttribute::getArgumentIndex, Collectors.toSet())));
        List<SppLocalVar> localVars = serviceBody.getSppLocalVarList();
        for (int i = 0; i < localVars.size(); i++) {
            SppLocalVar localVar = localVars.get(i);
            if (localVar.getType() instanceof SppClass sppClass) {
                for (SppField field : sppClass.getSppFieldList()) {
                    if (field.isQuantum()) {
                        String attributeId = sppClass.getName() + "." + field.getName();
                        boolean conserved = conservesQuantumAttribute(attributeId);
                        var argumentIndices = writers.get(attributeId);
                        if (argumentIndices == null && !conserved) continue;
                        if (!transferPaths.isEmpty() && argumentIndices != null && !argumentIndices.contains(i)) continue;
                        // APP conservation selection must never omit an actual quantum write.
                        addQuantumServiceAttribute(new QuantumServiceAttribute(i,
                                conserved ? getQuantumConservationGroupId() : "$state",
                                attributeId, field.getName()));
                    }
                }
            }
        }
    }

    private record ArgumentAttribute(int index, String property) { }

    private List<QuantumServiceAttribute> collectAssignedQuantumServiceAttributes() {
        if (expressions == null || expressions.isEmpty()) {
            return List.of();
        }
        Map<ArgumentAttribute, QuantumServiceAttribute> attributes = new LinkedHashMap<>();
        for (IOperationExpression expression : expressions) {
            if (!(expression.getOperation() instanceof IAssignOperation)) {
                continue;
            }
            IExpression left = expression.getLeft();
            if (left instanceof Reference reference) {
                QuantumServiceAttribute attribute = toQuantumServiceAttribute(reference);
                if (attribute != null) {
                    attributes.put(new ArgumentAttribute(attribute.getArgumentIndex(),
                            attribute.getArgumentIndex() < 0 ? attribute.getAttributeId() : attribute.getPropertyName()), attribute);
                }
            }
        }
        String groupId = getQuantumConservationGroupId(attributes.values());
        return attributes.values().stream()
                .map(attribute -> new QuantumServiceAttribute(attribute.getArgumentIndex(), groupId,
                        attribute.getAttributeId(), attribute.getPropertyName()))
                .toList();
    }

    private List<String> collectAssignedResourceIds() {
        if (expressions == null || expressions.isEmpty()) {
            return List.of();
        }
        Map<String, String> resources = new LinkedHashMap<>();
        for (IOperationExpression expression : expressions) {
            if (!(expression.getOperation() instanceof IAssignOperation)) {
                continue;
            }
            IExpression left = expression.getLeft();
            if (left instanceof Reference reference) {
                String resourceId = toAssignedResourceId(reference.getValue());
                if (resourceId != null) {
                    resources.put(resourceId, resourceId);
                }
            }
        }
        return new ArrayList<>(resources.values());
    }

    private List<String> collectAssignedReferencePaths() {
        if (expressions == null || expressions.isEmpty()) {
            return List.of();
        }
        Map<String, String> references = new LinkedHashMap<>();
        for (IOperationExpression expression : expressions) {
            if (!(expression.getOperation() instanceof IAssignOperation)) {
                continue;
            }
            IExpression left = expression.getLeft();
            if (left instanceof Reference reference) {
                references.put(reference.getValue(), reference.getValue());
            } else if (left != null) {
                references.put(left.getExpr(), left.getExpr());
            }
        }
        return new ArrayList<>(references.values());
    }

    private String toAssignedResourceId(String reference) {
        String[] parts = reference.split("\\.");
        if (parts.length < 2) {
            return null;
        }
        for (SppLocalVar localVar : serviceBody.getSppLocalVarList()) {
            if (localVar.getName().equals(parts[0])) {
                return localVar.getType().getName();
            }
        }
        return null;
    }

    private QuantumServiceAttribute toQuantumServiceAttribute(Reference reference) {
        var transferParameter = transferParameters.get(reference);
        if (transferParameter == null) transferParameter = createdTransferLocal(reference);
        if (transferParameter != null) {
            String[] path = reference.getValue().split("\\.");
            String id = quantumAttributeId(transferParameter.getType(), path);
            if (id != null) return new QuantumServiceAttribute(serviceBody.getSppLocalVarList().indexOf(transferParameter),
                    getFuncName(), id, reference.getValue().substring(path[0].length() + 1));
        }
        if (reference instanceof com.servpp.lang.models.app.expr.CalculationReference resolved
                && resolved.field instanceof SppField field && field.isQuantum() && resolved.root != null) {
            var parameters = serviceBody.getSppLocalVarList();
            var matches = parameters.stream().filter(p -> p.getType().getName().equals(resolved.root.getType().getName())
                    && (p.getName().equals(resolved.root.getName()) || resolved.local && p.isParticipantCollection())).toList();
            if (matches.size() == 1) return new QuantumServiceAttribute(parameters.indexOf(matches.get(0)), getFuncName(),
                    resolved.root.getType().getName() + "." + field.getName(), field.getName());
        }
        return toQuantumServiceAttribute(reference.getValue());
    }

    private QuantumServiceAttribute toQuantumServiceAttribute(String reference) {
        String[] parts = reference.split("\\.");
        if (parts.length != 2) {
            return null;
        }
        List<SppLocalVar> localVars = serviceBody.getSppLocalVarList();
        for (int i = 0; i < localVars.size(); i++) {
            SppLocalVar localVar = localVars.get(i);
            if (!localVar.getName().equals(parts[0]) || !(localVar.getType() instanceof SppClass sppClass)) {
                continue;
            }
            SppField field = sppClass.getField(parts[1]);
            if (field == null || !field.isQuantum()) {
                return null;
            }
            return new QuantumServiceAttribute(i, getFuncName(),
                    sppClass.getName() + "." + field.getName(), field.getName());
        }
        return null;
    }

    private String toConservationGroupId(Collection<QuantumServiceAttribute> attributes) {
        if (attributes.size() < 2) {
            return getFuncName();
        }
        return attributes.stream()
                .map(QuantumServiceAttribute::getAttributeId)
                .sorted(Comparator.naturalOrder())
                .collect(Collectors.joining("+"));
    }

    private String getQuantumConservationGroupId(Collection<QuantumServiceAttribute> attributes) {
        if (scopeItem != null && scopeItem.hasQuantumConservationAttributes()
                && !scopeItem.isQuantumResourceInferred()
                && scopeItem.getResourceId() != null && !scopeItem.getResourceId().isBlank()) {
            return scopeItem.getResourceId();
        }
        return toConservationGroupId(attributes);
    }

    private String getQuantumConservationGroupId() {
        if (scopeItem != null && scopeItem.hasQuantumConservationAttributes()
                && !scopeItem.isQuantumResourceInferred()
                && scopeItem.getResourceId() != null && !scopeItem.getResourceId().isBlank()) {
            return scopeItem.getResourceId();
        }
        return getFuncName();
    }

    public boolean conservesQuantumAttribute(String attributeId) {
        return scopeItem == null || !scopeItem.hasQuantumConservationAttributes()
                || scopeItem.getQuantumConservationAttributeIds().contains(attributeId)
                || declaringDomain != null && scopeItem.getQuantumConservationAttributeIds().stream().anyMatch(declared ->
                        DeploymentEnvironmentPlanner.quantumIdentities(declaringDomain, declared)
                                .equals(DeploymentEnvironmentPlanner.quantumIdentities(declaringDomain, attributeId)));
    }

    private AppHeader getOutHeader() {
        if (scopeItem == null || scopeItem.getScopeDefine() == null) {
            return null;
        }
        return scopeItem.getScopeDefine().getOut();
    }

    private boolean hasResponseHeaderDefaults(AppHeader header) {
        for (SppExtendField field : header.getSppExtendFields()) {
            if (field.getDefaultValue() != null && !field.getDefaultValue().isBlank()) {
                return true;
            }
        }
        return false;
    }

    private String toJavaTypeName(String name) {
        if (name == null || name.isBlank()) {
            return name;
        }
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    public void setExpressions(List<IOperationExpression> expressions) {
        this.expressions = expressions;
    }

    public void setJavaStatements(List<IJavaStatement> javaStatements) {
        this.javaStatements = javaStatements;
    }

    public ScopeItem getScopeItem() {
        return scopeItem;
    }

    public boolean isLocalService() {
        return scopeItem == null || scopeItem.isLocal();
    }

    public boolean getLocalService() {
        return isLocalService();
    }

    public String getParameterSignatureJava() {
        return serviceBody.getSppLocalVarList().stream()
                .map(parameter -> parameter.getServiceJavaType() + " " + parameter.getName())
                .collect(java.util.stream.Collectors.joining(","));
    }

    public String getParameterNamesJava() {
        return serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getName)
                .collect(java.util.stream.Collectors.joining(", "));
    }

    public String getRequestArgumentsJava() {
        return serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getRequestArgumentCall)
                .collect(java.util.stream.Collectors.joining(","));
    }

    public String getDirectArgumentCallJava() {
        var args = new java.util.ArrayList<String>();
        var parameters = serviceBody.getSppLocalVarList();
        for (int index=0;index<parameters.size();index++) {
            var parameter=parameters.get(index);
            args.add("(" + parameter.getServiceJavaType() + ") params[" + index + "]");
        }
        return String.join(",", args);
    }

    public String getAtomicReturnType() { return "void"; }
    public boolean isCheckService() { return getServiceType() == IConstance.ServiceType.check; }
    public String getCheckExecutionPrefix() { return isCheckService() ? "com.servpp.service.runtime.BusinessChecks.executeCheck(() -> " : ""; }
    public String getCheckExecutionSuffix() { return isCheckService() ? ")" : ""; }

    public String getAtomicResponseImport() {
        // Participant services have void signatures, including generated repository interfaces.
        return "";
    }

    public void setScopeItem(ScopeItem scopeItem) {
        this.scopeItem = scopeItem;
    }

    public ServiceBody getServiceBody() {
        return serviceBody;
    }
    public String addLocalVar(SppLocalVar sppLocalVar){
        return serviceBody.addLocalVar(sppLocalVar);
    }

    public SppLocalVar getLocalVar(String varName){
        return serviceBody.getLocalVar(varName);
    }
    public SppLocalVar getLocalVar(int index){
        return serviceBody.getLocalVar(index);
    }

    public String getFuncName() {
        return funcName;
    }

    public void setFuncName(String funcName) {
        this.funcName = funcName;
    }

    public IConstance.ServiceType getServiceType() {
        return serviceType;
    }

    public void setServiceType(IConstance.ServiceType returnType) {
        this.serviceType = returnType;
    }

    @Override
    public void copyFrom(SppCompilationUnit cls) {
        super.copyFrom(cls);
        SppService sppService = (SppService) cls;
        technicalBindings = sppService.technicalBindings; updateFieldFence = sppService.updateFieldFence;
        serviceBody = sppService.serviceBody;
        returns = sppService.returns;
        serviceType = sppService.serviceType;
        funcName = sppService.funcName;
        quantumService = sppService.quantumService;
        declaredQuantumService = sppService.declaredQuantumService;
        businessImplementation = sppService.businessImplementation;
        numericGeneration = sppService.numericGeneration;
        javaStatements = sppService.javaStatements;
        expressions = sppService.expressions;
        quantumServiceAttributes = sppService.quantumServiceAttributes;
    }

    @Override
    public String toString() {
        return "SppService{" +
                "serviceType=" + serviceType +
                ", funcName='" + funcName + '\'' +
                ", serviceBody=" + serviceBody +
                ", name='" + getName() + '\'' +
                ", type=" + type +
                ", sppFieldMap=" + sppFieldMap +
                ", sppFieldList=" + sppFieldList +
                '}';
    }
}
