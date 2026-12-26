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
import com.servpp.lang.emit.native_.*;

/**
 * @author lidong@date 2023-11-02@version 1.0
 */
public class SppService extends SppClass{
    public boolean systemIdempotencyEnabled = true;
    public boolean systemDuplicateGuardEnabled = true;
    public boolean systemPartialUpdateEnabled = true;
    public void setSystemPartialUpdateEnabled(boolean enabled) { systemPartialUpdateEnabled = enabled; }
    public void setSystemRequestServices(boolean idempotency, boolean duplicateGuard) {
        systemIdempotencyEnabled = idempotency;
        systemDuplicateGuardEnabled = duplicateGuard;
    }
    public List<com.servpp.lang.models.app.TechnicalServices.Binding> technicalBindings = List.of();
    public void setTechnicalBindings(List<com.servpp.lang.models.app.TechnicalServices.Binding> bindings) { technicalBindings = bindings; }
    public List<com.servpp.lang.models.app.TechnicalServices.Binding> getTechnicalBindings() { return technicalBindings; }
    private boolean implicitParticipantCrud;
    public boolean isImplicitParticipantCrud() { return implicitParticipantCrud; }
    public void setImplicitParticipantCrud(boolean value) { implicitParticipantCrud = value; }
    public SppClass implicitCrudTarget;
    public SppClass getImplicitCrudTarget() { return implicitCrudTarget; }
    public void setImplicitCrudTarget(SppClass value) { implicitCrudTarget = value; }
    private Map<String, SppConstant> businessConstants = Map.of();
    public void setBusinessConstants(Map<String, SppConstant> constants) { businessConstants = constants; }
    public SppConstant getBusinessConstant(String name) { return businessConstants.get(name); }
    /** Paths such as slot.start read inside a filter [...] (recorded by the calculation validator). */
    public final java.util.Set<String> filterPaths = new java.util.LinkedHashSet<>();
    /** Set by the calculation validator when a body computes with a DateTime value (a local, literal or fact). */
    public boolean usesInstants;
    /** Calculations this calculation calls (calculate to calculate), recorded by the calculation validator. */
    public final java.util.Set<SppService> calledCalculations = new java.util.LinkedHashSet<>();
    public SppDomain declaringDomain;
    public void setDeclaringDomain(SppDomain domain) { declaringDomain = domain; }
    public SppDomain getDeclaringDomain() { return declaringDomain; }

    public final List<com.servpp.lang.models.app.ServiceScheduleBindings.Invocation> scheduleInvocations = new ArrayList<>();
    public boolean continuousSchedule;
    public void setContinuousSchedule(boolean value) { continuousSchedule = value; }
    public void addScheduleInvocation(com.servpp.lang.models.app.ServiceScheduleBindings.Invocation invocation) {
        if (!scheduleInvocations.contains(invocation)) scheduleInvocations.add(invocation);
    }

    List<com.servpp.lang.models.app.ServiceScheduleBindings.Invocation> scheduleInvocations() {
        return List.copyOf(scheduleInvocations);
    }

    public String getScheduleInterface() {
        return TxEmit.getScheduleInterface(this);
    }

    public String getDirectScheduleStatement() {
        return TxEmit.getDirectScheduleStatement(this);
    }

    public String getScheduleMethods() {
        return TxEmit.getScheduleMethods(this);
    }

    public String getTestProbeEntry() {
        return com.servpp.lang.emit.native_.TestEmit.probeEntry(declaringDomain == null ? null : declaringDomain.getRuleBlock(), getDeploymentServiceName());
    }
    public String getTestProbeExit() {
        return com.servpp.lang.emit.native_.TestEmit.probeExit(declaringDomain == null ? null : declaringDomain.getRuleBlock(), getDeploymentServiceName());
    }

    public String getTraceMetadataJava() {
        return InterceptEmit.getTraceMetadataJava(this);
    }

    public SppSourcePosition sourceOf(Object statement) {
        return declaringDomain == null || !SppSourcePosition.capturing() ? null : declaringDomain.sourceOf(statement);
    }

    private boolean domainQualifiedDeployment;
    public void setDomainQualifiedDeployment(boolean qualified) { domainQualifiedDeployment = qualified; }
    public String getDeploymentServiceName() { return domainQualifiedDeployment ? getDomainName() + "." + getFuncName() : getFuncName(); }
    public com.servpp.lang.models.app.LocalServiceBinding localServiceBinding;
    public SppService localServiceProvider;
    public String persistenceOperation;
    public com.servpp.lang.models.app.LocalServiceBinding getLocalServiceBinding() { return localServiceBinding; }
    public String getPersistenceOperation() { return persistenceOperation; }
    public void setPersistenceOperation(String operation) { persistenceOperation = operation; }
    public boolean hasLocalServiceBinding() { return localServiceBinding != null; }
    public void setLocalServiceProvider(SppService provider) { localServiceProvider = provider; }
    public void setLocalServiceBinding(com.servpp.lang.models.app.LocalServiceBinding binding) { localServiceBinding = binding; }
    public String getRepositoryTablesClass() { return com.servpp.lang.emit.native_.RepoEmit.tablesSimpleName(getDomainName()); }
    public String getLocalDelegateMetadataInterface() {
        return RoleEmit.getLocalDelegateMetadataInterface(this);
    }
    public String getLocalDelegateMetadataMethod() {
        return RoleEmit.getLocalDelegateMetadataMethod(this);
    }
    public String getLocalServiceBindingStatement() {
        return RoleEmit.getLocalServiceBindingStatement(this);
    }
    public boolean queryFromPerformers;
    public boolean isQueryFromPerformers() { return queryFromPerformers; }
    public void setQueryFromPerformers(boolean value) { queryFromPerformers = value; }
    public record RoleHydration(int participantIndex, com.servpp.lang.models.app.LocalServiceBinding binding,
                                SppRoleMapper mapper, SppClass performer) { }
    public final List<RoleHydration> roleHydrations = new ArrayList<>();
    public List<RoleHydration> getRoleHydrations() { return roleHydrations; }
    public record OwnedRoleWrite(int participantIndex, String operation, SppRoleMapper mapper, SppClass performer, List<String> keys) { }
    public final List<OwnedRoleWrite> ownedRoleWrites = new ArrayList<>();
    public List<OwnedRoleWrite> getOwnedRoleWrites() { return ownedRoleWrites; }
    public record PlayQuery(String service, String providerClass, Map<String, String> fields, List<String> keyPaths,
                     Map<String, PlayCodeBinding> codeTables) { }
    public final Map<Integer, List<PlayQuery>> playQueries = new LinkedHashMap<>();
    Map<Integer, List<PlayQuery>> getPlayQueries() { return playQueries; }

    public String getPlayCodeTables() {
        return RoleEmit.getPlayCodeTables(this);
    }

    public String getRoleAttachMethod() { return com.servpp.lang.emit.native_.RoleEmit.roleAttachMethod(this) + com.servpp.lang.emit.native_.RoleEmit.roleBindMembers(this); }
    public String getRoleAttachStatement() { return com.servpp.lang.emit.native_.RoleEmit.roleAttachStatement(this); }
    public String getRoleHydrationStatement() {
        return RoleEmit.getRoleHydrationStatement(this);
    }
    public IConstance.ServiceType serviceType;
    public String funcName;

    public ServiceBody serviceBody;

    public ScopeItem scopeItem;

    public List<IOperationExpression> expressions;
    public List<IJavaStatement> javaStatements;
    private boolean numericGeneration;
    public boolean businessImplementation;
    private RoleProviderUpdate roleProviderUpdate;
    private boolean playedRoleUpdate;
    /** A built-in update of a same-domain played role: the player does the persistence. */
    public boolean isPlayedRoleUpdate() { return playedRoleUpdate; }
    public void setPlayedRoleUpdate(boolean value) { playedRoleUpdate = value; }
    public RoleProviderUpdate getRoleProviderUpdate() { return roleProviderUpdate; }
    public void setRoleProviderUpdate(RoleProviderUpdate update) { roleProviderUpdate = update; }
    public boolean hasBusinessImplementation() { return businessImplementation; }
    public List<IJavaStatement> declaredBusinessStatements;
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
        memberEndpoints.clear();
        allTransferEndpointsBound = true;
        collectBusinessAssignments(statements, new LinkedHashMap<>(), new LinkedHashMap<>());
    }
    public final Map<String, String> memberNumbers = new LinkedHashMap<>();
    public final Set<String> transferPaths = new LinkedHashSet<>();
    Set<String> getTransferPaths() { return transferPaths; }

    /** Uses statically bound positions, including durable rows awaiting an APP insert. */
    public boolean usesBoundTransferEndpoints() {
        return declaredQuantumService && !transferPaths.isEmpty()
                && allTransferEndpointsBound && (
                        constructedTransferLocals.values().stream().anyMatch(local ->
                                local.getType().getType() == IConstance.CompilationUnitType.entity)
                        || transferParameters.keySet().stream().anyMatch(endpoint ->
                                endpoint.getValue().indexOf('.') != endpoint.getValue().lastIndexOf('.')));
    }

    private boolean allTransferEndpointsBound;
    private final Map<Reference, SppLocalVar> transferParameters = new java.util.IdentityHashMap<>();
    private final Map<Reference, SppLocalVar> constructedTransferLocals = new java.util.IdentityHashMap<>();

    // A local selected from (or inserted into) a participant array names a position of
    // the member, not a position of the owner. Keep the path for bounds and the member
    // type for store and conservation resolution.
    private final Map<Reference, String> memberEndpoints = new java.util.IdentityHashMap<>();

    public boolean hasMemberEndpoints() { return !memberEndpoints.isEmpty(); }
    public String memberPath(String local) {
        for (var entry : memberEndpoints.entrySet())
            if (entry.getKey().getValue().startsWith(local + ".")) return entry.getValue();
        return null;
    }

    public String memberPath(Reference endpoint) { return memberEndpoints.get(endpoint); }

    public boolean isMemberPosition(String owner, String property) {
        return memberEndpoints.entrySet().stream().anyMatch(entry ->
                (entry.getValue() + entry.getKey().getValue().substring(entry.getKey().getValue().indexOf('.')))
                        .equals(owner + "." + property));
    }

    private SppField memberField(String path) {
        int dot = path.indexOf('.');
        if (dot < 0) return null;
        var owner = getLocalVar(path.substring(0, dot));
        if (owner == null || !(owner.getType() instanceof SppClass type)) return null;
        var field = type.getFieldPath(path.substring(dot + 1));
        return field != null && field.getArrayDimension() <= 1 && field.getType() instanceof SppClass ? field : null;
    }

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
        for (var entry : memberEndpoints.entrySet()) {
            if (entry.getKey().getValue().equals(path)) return quantumAttributeId(memberField(entry.getValue()).getType(), parts);
        }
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
        // a pick local is visible to the statements after it in the same list; restore the outer meaning at the end
        Map<String, String> pickScope = new java.util.HashMap<>();
        for (IJavaStatement statement : statements) {
            if (statement instanceof com.servpp.lang.models.app.expr.CalculationControl pick
                    && pick.kind == com.servpp.lang.models.app.expr.CalculationControl.Kind.PICK && pick.local != null
                    && pick.condition instanceof com.servpp.lang.models.app.expr.Reference ref
                    && !ref.getValue().contains(".") && getLocalVar(ref.getValue()) != null) {
                pickScope.putIfAbsent(pick.local.getName(), elements.get(pick.local.getName()));
                elements.put(pick.local.getName(), ref.getValue());
            }
            if (statement instanceof com.servpp.lang.models.app.expr.QuantumTransferStatement transfer) {
                String[] parts = transfer.source().getValue().split("\\.");
                if (parts.length < 2) continue;
                String parameter = getLocalVar(parts[0]) != null ? parts[0] : elements.get(parts[0]);
                var local = parameter == null ? null : getLocalVar(parameter);
                if (local != null) debited.computeIfAbsent(serviceBody.getSppLocalVarList().indexOf(local), k -> new LinkedHashSet<>())
                        .add(String.join(".", java.util.Arrays.copyOfRange(parts, 1, parts.length)));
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
        pickScope.forEach((name, outer) -> { if (outer == null) elements.remove(name); else elements.put(name, outer); });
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

    public record QuantumEndpoint(String attributeId, List<String> keyPaths, Map<String, PlayCodeBinding> codeTables, String storageType) { }
    public Map<String, List<QuantumEndpoint>> quantumEndpoints = Map.of();

    void setQuantumEndpoints(Map<String, List<QuantumEndpoint>> endpoints) {
        quantumEndpoints = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(endpoints));
        quantumServiceAttributes = new ArrayList<>();
    }

    public boolean hasMappedQuantumEndpoints() { return !quantumEndpoints.isEmpty(); }

    boolean hasCanonicalQuantumEndpoint(String logicalAttribute) {
        return quantumEndpoints.containsKey(logicalAttribute);
    }

    private void collectBusinessAssignments(List<IJavaStatement> statements, Map<String, SppLocalVar> loopParameters,
                                            Map<String, SppLocalVar> freshLocals) {
        collectBusinessAssignments(statements, loopParameters, freshLocals, new LinkedHashMap<>());
    }

    private void collectBusinessAssignments(List<IJavaStatement> statements, Map<String, SppLocalVar> loopParameters,
                                            Map<String, SppLocalVar> freshLocals, Map<String, String> members) {
        for (IJavaStatement statement : statements) {
            if (statement instanceof IOperationExpression expression) {
                expressions.add(expression);
                if (expression.getOperation() instanceof IAssignOperation op && "+".equals(op.getAssocOperation())
                        && expression.getLeft() instanceof Reference array && expression.getRight() instanceof Reference value
                        && memberField(array.getValue()) != null && memberField(array.getValue()).isParticipantCollection() && getLocalVar(value.getValue()) == null)
                    members.putIfAbsent(value.getValue(), array.getValue());
            }
            if (statement instanceof com.servpp.lang.models.app.expr.QuantumTransferStatement transfer) {
                transferPaths.add(transfer.source().getValue());
                transferPaths.add(transfer.destination().getValue());
                for (var endpoint : List.of(transfer.source(), transfer.destination())) {
                    String root = endpoint.getValue().split("\\.", 2)[0];
                    SppLocalVar parameter = getLocalVar(root);
                    if (parameter == null) parameter = loopParameters.get(root);
                    if (parameter != null) transferParameters.put(endpoint, parameter);
                    else if (freshLocals.containsKey(root)) constructedTransferLocals.put(endpoint, freshLocals.get(root));
                    else {
                        if (members.containsKey(root)) memberEndpoints.put(endpoint, members.get(root));
                        allTransferEndpointsBound = false;
                    }
                }
                expressions.addAll(transfer.movements(transfer.amount()));
            }
            if (statement instanceof com.servpp.lang.models.app.expr.CalculationControl control) {
                if (control.local != null && control.condition instanceof com.servpp.lang.models.app.expr.ArrayExpression array) {
                    IExpression source = array.source;
                    while (source instanceof com.servpp.lang.models.app.expr.ArrayExpression filter) source = filter.source;
                    if (source instanceof Reference ref && memberField(ref.getValue()) != null)
                        members.put(control.local.getName(), ref.getValue());
                }
                // A direct scalar alias has the same identity and bounds path as the participant field.
                if (control.kind == com.servpp.lang.models.app.expr.CalculationControl.Kind.LOCAL
                        && control.local != null && control.condition instanceof Reference ref) {
                    var field = memberField(ref.getValue());
                    if (field != null && field.getArrayDimension() == 0 && field.getType() == control.local.getType())
                        members.put(control.local.getName(), ref.getValue());
                }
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
                collectBusinessAssignments(control.children(), nested, new LinkedHashMap<>(freshLocals), new LinkedHashMap<>(members));
            }
            if (statement instanceof com.servpp.lang.models.app.expr.CalculationRule rule) {
                collectBusinessAssignments(rule.getWhenTrue(), loopParameters, new LinkedHashMap<>(freshLocals), new LinkedHashMap<>(members));
                collectBusinessAssignments(rule.getWhenFalse(), loopParameters, new LinkedHashMap<>(freshLocals), new LinkedHashMap<>(members));
            }
        }
    }
    public void setNumericGeneration(boolean value) { numericGeneration = value; }
    private StringCollation stringCollation = StringCollation.BINARY;
    public void setStringCollation(StringCollation value) { stringCollation = value; }
    public StringCollation getStringCollation() { return stringCollation; }


    public String deploymentTransactionMode;
    public String getDeploymentTransactionMode() { return deploymentTransactionMode; }
    public void setDeploymentTransactionMode(String mode) { deploymentTransactionMode = mode; }
    public boolean quantumService;
    public boolean declaredQuantumService;
    private List<QuantumServiceAttribute> quantumServiceAttributes = new ArrayList<>();

    private String requestSuffix = "Request";
    private String responseSuffix = "Response";

    public ServiceBody returns = new ServiceBody(this);

    public SppCompilationUnit defaultClass;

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

    public String getArrayRetirementScopeStart() {
        return RoleEmit.getArrayRetirementScopeStart(this);
    }

    public String getArrayRetirementScopeEnd() {
        return RoleEmit.getArrayRetirementScopeEnd(this);
    }

    public String getArrayRetirementStatement() {
        return RoleEmit.getArrayRetirementStatement(this);
    }

    public String getQuantumTransferCompletion() {
        return QuantumEmit.getQuantumTransferCompletion(this);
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
        return QuantumEmit.getQuantumExecutionRequirementStatement(this);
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
        return TxEmit.getTransactionModeName(this);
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

    /**
     * the quantum update holds statements other than transfers and was accepted only by the migration warning
     * (an APP push group member, or spp.rule.QUANTUM_UPDATE_STATEMENT=warning); it keeps the legacy running reads.
     */
    private Boolean legacyQuantumBody;
    public boolean isLegacyQuantumBody() {
        if (legacyQuantumBody == null)
            legacyQuantumBody = com.servpp.lang.models.app.expr.BusinessCalculationValidator.legacyQuantumBody(this);
        return legacyQuantumBody;
    }

    public boolean quantumParticipantGraph;
    public void enableQuantumParticipantGraph() {
        if (!usesBoundTransferEndpoints()) quantumParticipantGraph = true;
    }
    public boolean usesQuantumParticipantGraph() { return quantumParticipantGraph; }

    /**
     * The body assigns a whole participant to a participant fact ({@code p.f = v}), which makes {@code p.f} refer to
     * {@code v}. Set by the calculation validator; a native optimistic retry of a step that reaches such a body puts
     * every slot back to the object it referred to before the attempt.
     */
    public boolean assignsParticipantFact;

    public String getQuantumConservationImports() {
        return QuantumEmit.getQuantumConservationImports(this);
    }

    public String getQuantumServiceMetadataInterface() {
        return QuantumEmit.getQuantumServiceMetadataInterface(this);
    }

    public String getQuantumServiceMetadataMethod() {
        return QuantumEmit.getQuantumServiceMetadataMethod(this);
    }

    public boolean hasTransferBody() {
        return QuantumEmit.hasTransferBody(this);
    }


    public String getQuantumConservationParticipantMethod() {
        return QuantumEmit.getQuantumConservationParticipantMethod(this);
    }

    public String getScenarioBodyJava() {
        return TxEmit.getScenarioBodyJava(this);
    }


    public final java.util.Deque<String> scenarioBlocks = new java.util.ArrayDeque<>();
    public int scenarioBlockSequence;
    /**
     * Emits statements into the current bare block without opening a new break label. The bodies of if/else and of a
     * guarded check are transparent: a failing check there ends the enclosing bare block, not just its own body.
     */
    public boolean restHasTransfer, restAfterCurrent;
    /**
     * A failing plain check ends its enclosing bare block. When that block is the source transaction itself, the
     * transaction rolls back. Bodies of if/else and check guards are transparent: only an explicit serial or
     * parallel block, a transaction block or a failure handler is a bare block.
     */
    public String getHostedPushInterface() {
        return QuantumEmit.getHostedPushInterface(this);
    }

    public String getHostedPushBindingMethod() {
        return QuantumEmit.getHostedPushBindingMethod(this);
    }

    public String getHostedPushInvocationStatement() {
        return QuantumEmit.getHostedPushInvocationStatement(this);
    }


    private static boolean hasQuantumFields(SppCompilationUnit type) {
        return TxEmit.hasQuantumFields(type);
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
    private TransactionBlock queryTransaction(SppServiceCall call) {
        return TxEmit.queryTransaction(this, call);
    }

    private void collectOrdinarySceneMutations(List<IServiceBodyStatement> statements, Set<String> paths) {
        TxEmit.collectOrdinarySceneMutations(this, statements, paths);
    }

    public Set<String> ordinaryMutationPaths(Set<SppService> visiting) {
        return TxEmit.ordinaryMutationPaths(this, visiting);
    }

    private int invocationSequence;
    public int allocateInvocationOrdinal() { return invocationSequence++; }

    public final Map<String,String> caughtScenarioFailures=new LinkedHashMap<>();
    public int caughtScenarioSequence;
    public static String storageType(SppService callee, String type) {
        return TxEmit.storageType(callee, type);
    }

    /** Resolved order shared by backends that execute a source transaction on one local connection. */
    public List<IServiceBodyStatement> transactionStatementsInSourceOrder(TransactionBlock boundary) {
        return "LOCAL".equals(boundary.getDeclaredMode())
                ? localTransactionStatements(boundary) : boundary.getTransactionCallList();
    }

    private List<IServiceBodyStatement> localTransactionStatements(TransactionBlock boundary) {
        return TxEmit.localTransactionStatements(this, boundary);
    }


    /** Callee fields and the constructor the generated application class wires them through (NGR S7). */
    public String getInjectedConstructorJava() { return com.servpp.lang.emit.native_.AppWiringEmit.injectedConstructor(this); }
    /** The calculate callees of a generated atomic service as constructor-injected final fields (NGR S7). */
    public String getCalculationCalleesJava() { return com.servpp.lang.emit.native_.AppWiringEmit.calculationCallees(this); }

    public String getTechnicalExecuteCall() { return com.servpp.lang.emit.native_.InterceptEmit.executeCall(this); }
    public String getTechnicalFrameMembers() { return com.servpp.lang.emit.native_.InterceptEmit.frameMembers(this); }
    public String getTechnicalScenarioOpen() { return com.servpp.lang.emit.native_.InterceptEmit.scenarioOpen(this); }
    public String getTechnicalScenarioClose() { return com.servpp.lang.emit.native_.InterceptEmit.scenarioClose(this); }
    /**
     * Whether the update's body runs on the caller's LocalTx as {@code $body(tx, ...)}: a writing update, or a quantum
     * update (its positions book into the block's quantum context carried on the tx). A hosted-push update's $body
     * hands the call to QService first when its group is bound (see {@link #hostedPushBody}).
     */
    public boolean hasLocalTxBody() {
        return hasPersistenceRules() || "ATOMIC_UPDATE".equals(getGeneratedServiceKindLiteral()) && QuantumEmit.straight(this)
                || localTxDelegate() || memoryUpdate();
    }

    /**
     * An update that writes no repository and moves no quantum (e.g. an implicit update of a role without an APP
     * scope): its body runs on the caller's LocalTx too, which only holds the restore of its arguments (NGR LocalTx b2).
     * Called through its interface it runs as before (no LocalTx; its default argument participant inside a block).
     */
    public boolean memoryUpdate() {
        return "ATOMIC_UPDATE".equals(getGeneratedServiceKindLiteral()) && !hasPersistenceRules() && localServiceBinding == null
                && !isDeclaredQuantumService() && getQuantumServiceAttributes().isEmpty() && !quantumParticipantGraph
                && QuantumEmit.hostedPushGroup(this) == null && !hasObjectSnapshotRules();
    }

    /**
     * A hosted-push quantum update: its $body registers no argument restore. When the group is bound the call commits
     * in QService (a local rollback cannot undo it); run locally its request-data undo is the quantum graph's.
     */
    public boolean hostedPushBody() {
        return hasLocalTxBody() && !hasPersistenceRules() && QuantumEmit.hostedPushGroup(this) != null;
    }

    /**
     * A local-provider delegate update whose provider runs on a LocalTx: its {@code $body(tx, ...)} projects the
     * arguments and calls the provider's {@code $body(tx, ...)} on the same LocalTx (NGR LocalTx (d)).
     */
    public boolean localTxDelegate() {
        return localServiceBinding != null && localServiceProvider != null && localServiceProvider != this
                && "ATOMIC_UPDATE".equals(getGeneratedServiceKindLiteral())
                && "ATOMIC_UPDATE".equals(localServiceProvider.getGeneratedServiceKindLiteral())
                && localServiceProvider.hasLocalTxBody();
    }

    /** Marks the handler interface so the runtime checks the callee's PHY backend at install (local JDBC only). */
    public String getLocalTxBodyMarker() {
        return hasLocalTxBody() ? ", com.servpp.service.ngr.LocalTxBody" : "";
    }

    /** A writing update runs on the caller's LocalTx: $body(tx, ...); hand-written implementations join it through the interface method. */
    public String getLocalTxBodyDeclaration() {
        if (!hasLocalTxBody()) return "";
        String signature = getParameterSignatureJava(), names = getParameterNamesJava();
        var parameters = serviceBody.getSppLocalVarList();
        String casts = java.util.stream.IntStream.range(0, parameters.size())
                .mapToObj(index -> ", (" + parameters.get(index).getServiceJavaType() + ") $sppArgs[" + index + "]")
                .collect(java.util.stream.Collectors.joining());
        return "\tdefault void $body(com.servpp.service.ngr.LocalTx $sppTx" + (signature.isBlank() ? "" : ", " + signature) + ") { "
                + getFuncName() + "(" + names + "); }\n"
                + "\t@SuppressWarnings(\"unchecked\") @Override default void $bodyOf(com.servpp.service.ngr.LocalTx $sppTx, Object[] $sppArgs) { $body($sppTx" + casts + "); }\n";
    }
    /** Every atomic handler interface: the typed array entry and the parameter type constants (NGR, no reflection). */
    public String getGeneratedCallDeclaration() {
        var parameters = serviceBody.getSppLocalVarList();
        String casts = java.util.stream.IntStream.range(0, parameters.size())
                .mapToObj(index -> "(" + parameters.get(index).getServiceJavaType() + ") $sppArgs[" + index + "]")
                .collect(java.util.stream.Collectors.joining(", "));
        String types = parameters.stream().map(parameter -> parameter.isParticipantCollection()
                        ? "com.servpp.service.ngr.SppTypes.list(" + parameter.getJavaType() + ".class)"
                        : parameter.getJavaType() + parameter.getArrayString() + ".class")
                .collect(java.util.stream.Collectors.joining(", "));
        return "\tjava.lang.reflect.Type[] $SPP_PARAMETER_TYPES = { " + types + " };\n"
                + "\t@SuppressWarnings(\"unchecked\") @Override default void $call(Object[] $sppArgs) { " + getFuncName() + "(" + casts + "); }\n"
                + "\t@Override default java.lang.reflect.Type[] $parameterTypes() { return $SPP_PARAMETER_TYPES; }\n";
    }
    public String getTechnicalAtomicBodyEntry() { return com.servpp.lang.emit.native_.InterceptEmit.atomicBodyEntry(this); }
    public String getTechnicalAtomicExecuteEntry() { return com.servpp.lang.emit.native_.InterceptEmit.atomicExecuteEntry(this); }

    public String getObjectSnapshotImports() {
        return RepoEmit.getObjectSnapshotImports(this);
    }

    public String getCalculationMetadataImports() {
        return RoleEmit.getCalculationMetadataImports(this);
    }

    public String getCalculationMetadataInterface() {
        return RoleEmit.getCalculationMetadataInterface(this);
    }

    public String getCalculationAssignmentsMethod() {
        return RoleEmit.getCalculationAssignmentsMethod(this);
    }

    /** Typed references ({@code Entity.field}) that this service's calculation assigns. */
    public List<String> assignedFieldReferences() {
        return calculationAssignmentExpressions().stream()
                .map(expression -> typedCalculationReference((Reference) expression.getLeft())).toList();
    }

    private List<IOperationExpression> calculationAssignmentExpressions() {
        return RoleEmit.calculationAssignmentExpressions(this);
    }

    public String metadataExpression(IExpression expression) {
        return RoleEmit.metadataExpression(this, expression);
    }

    private String typedCalculationReference(Reference reference) {
        return RoleEmit.typedCalculationReference(this, reference);
    }

    public String escapeJava(String value) {
        return RoleEmit.escapeJava(this, value);
    }

    public String getObjectSnapshotInterface() {
        return RepoEmit.getObjectSnapshotInterface(this);
    }

    public String getScenarioServiceInterfaces() {
        return DistEmit.getScenarioServiceInterfaces(this);
    }

    public boolean isIdempotencyExecutionRequired() {
        return systemIdempotencyEnabled && (serviceType == IConstance.ServiceType.update
                || getType() == IConstance.CompilationUnitType.scenario && updateEntry)
                || systemDuplicateGuardEnabled && getType() == IConstance.CompilationUnitType.scenario
                    && scopeItem != null && !scopeItem.getIdempotencyKeyPaths().isEmpty();
    }

    public String getOrderKeyDispatch() {
        var policy = com.servpp.lang.models.app.OrderKeyPolicy.of(this);
        if (policy == null) return "return com.servpp.service.runtime.ServiceInvocationScope.execute(arg, action);";
        return policy.nativeDispatch();
    }

    public String getOrderKeyEntry() {
        var policy = com.servpp.lang.models.app.OrderKeyPolicy.of(this);
        return policy == null ? "" : policy.nativeEntry(this);
    }

    // The service template engine treats every non-null section value as present, including false.
    public SppService getIdempotencyExecution() {
        if (scopeItem != null && scopeItem.isOrderKey()) return null;
        return isIdempotencyExecutionRequired() ? this : null;
    }
    public SppService getEntryExecution() { return serviceType == IConstance.ServiceType.update ? this : null; }

    public String getIdempotencyInvocationCondition() {
        return InterceptEmit.getIdempotencyInvocationCondition(this);
    }

    public String getGeneratedServiceKindLiteral() {
        return InterceptEmit.getGeneratedServiceKindLiteral(this);
    }

    public String getGeneratedServiceKindMethods() {
        return InterceptEmit.getGeneratedServiceKindMethods(this);
    }

    public String getScopeInputHeaderNameLiteral() {
        return InterceptEmit.getScopeInputHeaderNameLiteral(this);
    }

    public String getScopeOutputHeaderNameLiteral() {
        return InterceptEmit.getScopeOutputHeaderNameLiteral(this);
    }

    public String getScopeLocalLiteral() {
        return InterceptEmit.getScopeLocalLiteral(this);
    }

    public String getScopeAsyncLiteral() {
        return InterceptEmit.getScopeAsyncLiteral(this);
    }

    public String getIdempotencyKeyRequiredLiteral() {
        return InterceptEmit.getIdempotencyKeyRequiredLiteral(this);
    }

    public String getIdempotencyKeyFieldNameLiteral() {
        return InterceptEmit.getIdempotencyKeyFieldNameLiteral(this);
    }

    public boolean requiresIdempotencyKey() {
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

    public boolean updateEntry;
    public void setUpdateEntry(boolean value) { updateEntry = value; }
    public boolean isUpdateEntry() { return updateEntry; }

    public String getDeclaredIdempotencyMethods() {
        return InterceptEmit.getDeclaredIdempotencyMethods(this);
    }

    public String getScopeMetadataMethods() {
        return InterceptEmit.getScopeMetadataMethods(this);
    }

    public String getPhysicalBindingRequiredLiteral() {
        return InterceptEmit.getPhysicalBindingRequiredLiteral(this);
    }

    public boolean getTransactionResourceIdDeclaredInApp() {
        return scopeItem != null && scopeItem.getResourceId() != null && !scopeItem.getResourceId().isBlank();
    }

    public boolean hasPersistenceRules() {
        return scopeItem != null && !scopeItem.getPersistenceRules().isEmpty();
    }

    public SppCompilationUnit getDefaultPersistenceClass() {
        return hasPersistenceRules() ? null : defaultClass;
    }

    public String getPersistenceInterface() {
        return RepoEmit.getPersistenceInterface(this);
    }

    public record PersistenceProjection(SppClass player, SharedPlayerBinding binding, boolean requiresPerformer) { }
    public final Map<Integer, PersistenceProjection> persistenceProjections = new LinkedHashMap<>();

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
        return RepoEmit.getPersistenceRuleMethods(this);
    }

    public java.util.List<SppRoleMapper> roleBindings = java.util.List.of();
    public void setRoleBindings(java.util.List<SppRoleMapper> bindings) { roleBindings = bindings; }
    public String getRoleBindingCompletionStatement() {
        return RoleEmit.getRoleBindingCompletionStatement(this);
    }
    public java.util.List<SppRoleMapper> getRoleBindings() { return roleBindings; }
    public String getBusinessNumberAssignmentStatement() {
        return RepoEmit.getBusinessNumberAssignmentStatement(this);
    }

    public String getRepositoryReadStatement() { return RepoEmit.repositoryReadStatement(this); }
    public String getQueryBindingStatement() { return RepoEmit.queryBindingStatement(this); }
    public String getWiringInterface() { return RepoEmit.wiringInterface(this); }
    public String getWiringMethod() { return RepoEmit.wiringMethod(this); }

    public String getPersistencePreparationStatement() {
        return RepoEmit.getPersistencePreparationStatement(this);
    }

    public String getPersistenceCompletionStatement() {
        return RepoEmit.getPersistenceCompletionStatement(this);
    }

    public String getDefaultPersistenceStatement() {
        return RepoEmit.getDefaultPersistenceStatement(this);
    }

    /**
     * A generated Get/Search service is void like every participant service, so its mapper result
     * belongs to the response object that {@code execute} creates, not to the void method.
     */
    public String getDefaultQueryResponseStatement() {
        return RepoEmit.getDefaultQueryResponseStatement(this);
    }

    public String getObjectSnapshotRulesMethod() {
        return RepoEmit.getObjectSnapshotRulesMethod(this);
    }

    public final Map<String, SharedPlayerBinding> repositoryResultProjections = new LinkedHashMap<>();

    public SharedPlayerBinding getRepositoryResultProjection(String target) {
        return repositoryResultProjections.get(target);
    }

    void setRepositoryResultProjection(String target, SharedPlayerBinding projection) {
        repositoryResultProjections.put(target, projection);
    }

    /** Java for the blankable-key form of an entity key part declared with the APP {@code key} marker, or null. */
    public String blankKeyLiteral(String type, String path) {
        return RepoEmit.blankKeyLiteral(this, type, path);
    }

    public String blankKeyArgument(com.servpp.lang.models.app.RepositoryHydrationRule.KeyTarget target) {
        return RepoEmit.blankKeyArgument(this, target);
    }

    public String getSagaTransactionCallImports() {
        return DistEmit.getSagaTransactionCallImports(this);
    }

    public String getSagaTransactionCallMethods() {
        return DistEmit.getSagaTransactionCallMethods(this);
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
                                                            DistEmit.collectSagaTransactionCallServiceNames(this, statements, insideTransaction, names, delegates);
                                                        }

    public String getResponseHeaderImports() {
        return InterceptEmit.getResponseHeaderImports(this);
    }

    public String getResponseHeaderInitialization() {
        return InterceptEmit.getResponseHeaderInitialization(this);
    }

    public String getTransactionResourceIdLiteral() {
        return TxEmit.getTransactionResourceIdLiteral(this);
    }

    public boolean hasObjectSnapshotRules() {
        return scopeItem != null && scopeItem.hasObjectSnapshotRules();
    }

    public boolean hasRepositoryHydrationRules() {
        return scopeItem != null && scopeItem.hasRepositoryHydrationRules();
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

    public List<String> collectAssignedResourceIds() {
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
        String member = memberPath(reference);
        if (member != null) {
            String[] path = reference.getValue().split("\\.");
            String id = quantumAttributeId(memberField(member).getType(), path);
            int dot = member.indexOf('.');
            if (id != null) return new QuantumServiceAttribute(serviceBody.getSppLocalVarList().indexOf(
                    getLocalVar(member.substring(0, dot))), getFuncName(), id, member.substring(dot + 1) + "." + path[1]);
        }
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

    public AppHeader getOutHeader() {
        if (scopeItem == null || scopeItem.getScopeDefine() == null) {
            return null;
        }
        return scopeItem.getScopeDefine().getOut();
    }

    public String toJavaTypeName(String name) {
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
        technicalBindings = sppService.technicalBindings;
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
