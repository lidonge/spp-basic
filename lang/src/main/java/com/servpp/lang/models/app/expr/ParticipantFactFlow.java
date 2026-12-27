package com.servpp.lang.models.app.expr;

import com.servpp.lang.models.*;
import com.servpp.lang.models.app.PersistenceRule;
import com.servpp.lang.models.app.RepositoryHydrationRule;

import static com.servpp.lang.general.IConstance.ServiceType.query;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.UnaryOperator;

/** Request dependencies and definite initialization in resolved S++ statements. */
public final class ParticipantFactFlow {
    private boolean written;
    private final Set<String> inputs = new HashSet<>();
    private final SppDomain domain;
    private final Set<String> queryResults = new HashSet<>();
    private BiConsumer<SppServiceCall, String> projectedMemberError;
    private Map<PersistenceRule, SppService.PersistenceProjection> projectedMembers;

    private ParticipantFactFlow(SppDomain domain) {
        this.domain = domain;
    }

    public static void validateProjectedMembers(SppScenario scenario,
                                                Map<PersistenceRule, SppService.PersistenceProjection> projectedMembers,
                                                List<String> errors) {
        var flow = new ParticipantFactFlow(scenario.getDeclaringDomain());
        flow.projectedMembers = projectedMembers;
        flow.projectedMemberError = (call, message) -> errors.add((call.sourceLocation == null ? "" : call.sourceLocation + " ")
                + "[STORED_COLLECTION_OWNER_UNSUPPORTED] Scenario " + scenario.getFuncName() + " calls "
                + call.getCallee().getFuncName() + " " + message);
        flow.scenario(scenario.getServiceBody().getSppServiceCallList(), new HashSet<>());
    }

    public static Set<String> requestInputs(SppScenario scenario) {
        var flow = new ParticipantFactFlow(scenario.getDeclaringDomain());
        var initialized = new HashSet<String>();
        var body = scenario.getServiceBody();
        if (scenario.getScopeItem() != null)
            scenario.getScopeItem().getIdempotencyKeyPaths().forEach(path -> flow.check(path, initialized));
        flow.scenario(body.getSppServiceCallList(), initialized);
        return Set.copyOf(flow.inputs);
    }

    public static boolean requires(Set<String> inputs, String path) {
        return inputs.stream().anyMatch(input -> input.equals(path) || input.startsWith(path + "."));
    }

    public static boolean requires(Set<String> inputs, String path, SppField field) {
        return !field.isQuantum() && !field.isSystemResult() && !field.isNullableNumeric() && requires(inputs, path);
    }

    private void scenario(List<IServiceBodyStatement> statements, Set<String> initialized) {
        if (statements == null) return;
        for (var statement : statements) {
            switch (statement) {
                case SppServiceCall call -> {
                    invocation(call, initialized);
                    // The guard body may be skipped, so its writes do not escape it.
                    scenario(call.getGuardStatements(), new HashSet<>(initialized));
                }
                case ConditionalBlock block -> {
                    readCondition(block.getCondition(), initialized, UnaryOperator.identity());
                    var whenTrue = new HashSet<>(initialized);
                    var whenFalse = new HashSet<>(initialized);
                    assumeIdentified(block.getCondition(), whenTrue, UnaryOperator.identity());
                    scenario(block.getThenStatements(), whenTrue);
                    scenario(block.getElseStatements(), whenFalse);
                    whenTrue.retainAll(whenFalse);
                    initialized.addAll(whenTrue);
                }
                case TransactionFailureBlock block -> {
                    var failed = new HashSet<>(initialized);
                    failed.add(block.getContractTarget());
                    scenario(block.getTransaction().getSppServiceCallList(), initialized);
                    scenario(block.getFailureHandler().getSppServiceCallList(), failed);
                    initialized.retainAll(failed);
                }
                case TryBlock block -> {
                    var caught = new HashSet<>(initialized);
                    caught.add(block.getFailureTarget());
                    scenario(block.getTryStatements(), initialized);
                    scenario(block.getCatchStatements(), caught);
                    initialized.retainAll(caught);
                }
                case ExecuteBlock block when block.getScenarioType()
                        == com.servpp.lang.general.IConstance.ScenarioType.parallel -> {
                    var before = new HashSet<>(initialized);
                    for (var child : block.getSppServiceCallList()) {
                        var branch = new HashSet<>(before);
                        scenario(List.of(child), branch);
                        initialized.addAll(branch);
                    }
                }
                case ServiceBaseBody block -> scenario(block.getSppServiceCallList(), initialized);
                default -> { }
            }
        }
    }

    private void invocation(SppServiceCall call, Set<String> initialized) {
        var declared = call.getCallee();
        if (declared == null) return; // identify tests the outcome of a previous read.
        var provider = declared.getLocalServiceProvider();
        var callee = provider == null ? declared : provider;
        var actuals = call.getSppParameterList();
        var formals = callee.getServiceBody().getSppLocalVarList();
        UnaryOperator<String> resolve = path -> {
            var parts = path.split("\\.", 2);
            for (int i = 0; i < Math.min(actuals.size(), formals.size()); i++) {
                if (!formals.get(i).getName().equals(parts[0])) continue;
                String member = parts.length == 1 ? "" : parts[1];
                var binding = declared.getLocalServiceBinding();
                if (provider != null && binding != null && !member.isEmpty()) {
                    var role = binding.getParticipantRoles().get(i);
                    if (role != null && role.mapper() != null) {
                        var from = declared.getServiceBody().getSppLocalVarList().get(i);
                        var view = SharedPlayerBinding.resolve(declared.getDeclaringDomain(),
                                (SppClass) from.getType(), role.view());
                        if (view != null) member = SharedPlayerBinding.sourcePath(view.fields(), member);
                    }
                }
                return member == null ? null : actualPath(actuals.get(i).getName(),
                        call.getSharedPlayerBindings().get(i), member);
            }
            return null;
        };
        for (var key : call.getBoundReadKeys()) check(key.sourcePath(), initialized);
        for (var key : call.getBoundReadKeys()) initialized.add(key.target());

        var scope = callee.getScopeItem();
        for (int i = 0; i < Math.min(actuals.size(), formals.size()); i++) {
            var actual = actuals.get(i);
            // Nested arguments need their containing object. Whole record arguments are
            // inspected at the member accesses in the callee.
            if (actual.getName().contains(".")) check(actual.getName(), initialized);
        }
        var beforeBounds = call.getQuantumBounds().isEmpty() ? initialized : new HashSet<>(initialized);
        statements(callee.getDeclaredJavaStatements(), initialized, resolve);
        if (scope != null) {
            for (var number : scope.getBusinessNumbers()) write(boundPath(number.target(), formals, resolve), initialized);
            for (var value : scope.getRecordValues()) write(boundPath(value.target(), formals, resolve), initialized);
            for (var persistence : scope.getPersistenceRules()) {
                for (var key : persistence.keys()) check(boundPath(key, formals, resolve), initialized);
                if (projectedMemberError != null)
                    checkProjectedMembers(call, callee, persistence, initialized, resolve);
            }
            for (var rule : scope.getRepositoryHydrationRules()) {
                if (!call.isUniqueRead() || call.isPrimaryKeyCovered())
                    for (var key : rule.keyTargets()) check(boundPath(key, formals, resolve), initialized);
                hydrate(resolve.apply(formalPath(formals, rule.responseMethodName())), initialized);
            }
            if (!scope.getQueryBindings().isEmpty()) {
                var owner = callee.getDeclaringDomain();
                for (var result : scope.getQueryBindings()) {
                    var sourceRoot = (owner == null ? domain : owner).getSourceRoot();
                    for (String path : result.requestPaths(sourceRoot)) {
                        var parts = path.split("\\.", 2);
                        for (var formal : formals) {
                            if (!formal.getParticipantWireName().equals(parts[0])) continue;
                            var formalPath = memberPath(formal.getName(), parts.length == 1 ? "" : parts[1]);
                            check(resolve.apply(formalPath), initialized);
                        }
                    }
                    String formal = formals.get(result.argumentIndex()).getName();
                    hydrate(resolve.apply(memberPath(formal, result.member())), initialized);
                }
            }
        }
        if (callee.isImplicitParticipantCrud() && !formals.isEmpty()
                && formals.getFirst().getType() instanceof SppClass model) {
            var owner = callee.getDeclaringDomain();
            for (String key : ParticipantRoleBindings.primaryKeys(owner == null ? domain : owner, model))
                if (callee.getServiceType() != query || call.getBoundReadKeys().isEmpty() && (scope == null
                        || scope.getRepositoryHydrationRules().isEmpty()))
                    check(resolve.apply(memberPath(formals.getFirst().getName(), key)), initialized);
            if (callee.getServiceType() == query) hydrate(resolve.apply(formals.getFirst().getName()), initialized);
        }
        for (var bound : call.getQuantumBounds()) {
            read(bound.minimum, beforeBounds, UnaryOperator.identity());
            read(bound.maximum, beforeBounds, UnaryOperator.identity());
        }
        write(call.getResultTarget(), initialized);
    }

    private void checkProjectedMembers(SppServiceCall call, SppService callee, PersistenceRule write,
                                       Set<String> initialized, UnaryOperator<String> resolve) {
        if (!"insert".equals(write.operation()) && !"upsert".equals(write.operation())
                && !"insertIfAbsent".equals(write.operation())) return;
        var projection = projectedMembers.get(write);
        if (projection == null) return;
        var role = callee.getServiceBody().getSppLocalVarList().get(write.argumentIndex());
        for (var field : projection.player().getSppFieldList()) {
            if (field.memberStorage() == null) continue;
            String member = projection.binding().fields().get(field.getName());
            if (member == null) continue;
            String path = resolve.apply(memberPath(role.getName(), member));
            if (fromRequest(path, initialized))
                projectedMemberError.accept(call, "to " + write.operation() + " request members through "
                        + role.getType().getName() + "." + member + ". Write the stored collection through "
                        + projection.player().getName() + "." + field.getName() + " instead.");
        }
    }

    private static String boundPath(RepositoryHydrationRule.KeyTarget key, List<? extends SppLocalVar> formals,
                                    UnaryOperator<String> resolve) {
        if (key.isConstant() || key.isPlatform() || key.isSingleton() || key.argumentIndex() < 0
                || key.argumentIndex() >= formals.size()) return null;
        return resolve.apply(memberPath(formals.get(key.argumentIndex()).getName(), key.getObjectIdPath()));
    }

    private static String formalPath(List<? extends SppLocalVar> formals, String path) {
        var parts = path.split("\\.", 2);
        for (var formal : formals)
            if (formal.getName().equals(parts[0]) || formal.getType().getName().equals(parts[0]))
                return memberPath(formal.getName(), parts.length == 1 ? "" : parts[1]);
        return path;
    }

    private static String memberPath(String root, String member) {
        return member.isEmpty() ? root : root + "." + member;
    }

    private static String actualPath(String actual, SharedPlayerBinding view, String member) {
        if (member.isEmpty()) return actual;
        String source = view == null ? member : SharedPlayerBinding.sourcePath(view.fields(), member);
        return source == null ? null : memberPath(actual, source);
    }

    private void hydrate(String path, Set<String> initialized) {
        if (path == null || path.isEmpty()) return;
        queryResults.add(path);
        write(path, initialized);
    }

    private String identifiedPath(IExpression condition, UnaryOperator<String> resolve) {
        if (domain != null && condition instanceof CalculationReference reference && reference.field != null
                && reference.field.getArrayDimension() == 0 && reference.field.getType() instanceof SppClass model
                && model.getType() != null) return path(reference, resolve);
        return null;
    }

    private void assumeIdentified(IExpression condition, Set<String> initialized, UnaryOperator<String> resolve) {
        String identified = identifiedPath(condition, resolve);
        if (identified != null && queryResults.contains(identified)) initialized.add(identified);
        else if (condition instanceof IOperationExpression operation && "&&".equals(operation.getOperation().getOperator())) {
            assumeIdentified(operation.getLeft(), initialized, resolve);
            assumeIdentified(operation.getRight(), initialized, resolve);
        }
    }

    private void readCondition(IExpression condition, Set<String> initialized, UnaryOperator<String> resolve) {
        if (domain == null) {
            read(condition, initialized, resolve);
        } else if (condition instanceof IOperationExpression operation) {
            switch (operation.getOperation().getOperator()) {
                case "&&" -> {
                    readCondition(operation.getLeft(), initialized, resolve);
                    var whenTrue = new HashSet<>(initialized);
                    assumeIdentified(operation.getLeft(), whenTrue, resolve);
                    readCondition(operation.getRight(), whenTrue, resolve);
                }
                case "||", "!" -> {
                    readCondition(operation.getLeft(), initialized, resolve);
                    readCondition(operation.getRight(), initialized, resolve);
                }
                default -> read(condition, initialized, resolve);
            }
        } else if (identifiedPath(condition, resolve) == null) {
            read(condition, initialized, resolve);
        }
    }

    private void write(String path, Set<String> initialized) {
        if (path == null || path.isEmpty()) return;
        written = true;
        initialized.add(path);
    }

    public static boolean isOutputOnly(SppService service, String name) {
        var checker = new ParticipantFactFlow(null);
        checker.statements(service.getDeclaredJavaStatements(), new HashSet<>(),
                path -> path.equals(name) || path.startsWith(name + ".") ? path : null);
        return checker.written && checker.inputs.isEmpty();
    }

    private void statements(java.util.List<IJavaStatement> statements, Set<String> initialized,
                            UnaryOperator<String> resolve) {
        if (statements == null) return;
        for (var statement : statements) {
            switch (statement) {
                case CalculationRule rule -> {
                    readCondition(rule.getCondition(), initialized, resolve);
                    var whenTrue = new HashSet<>(initialized);
                    var whenFalse = new HashSet<>(initialized);
                    assumeIdentified(rule.getCondition(), whenTrue, resolve);
                    statements(rule.getWhenTrue(), whenTrue, resolve);
                    statements(rule.getWhenFalse(), whenFalse, resolve);
                    whenTrue.retainAll(whenFalse);
                    initialized.addAll(whenTrue);
                }
                case CalculationControl control -> {
                    statements(control.init, initialized, resolve);
                    readCondition(control.condition, initialized, resolve);
                    control.pickKeys.forEach(key -> read(key.match(), initialized, resolve));
                    var body = control.kind == CalculationControl.Kind.BLOCK ? initialized : new HashSet<>(initialized);
                    statements(control.body, body, resolve);
                    statements(control.update, body, resolve);
                }
                case CalculationServiceCall call when call.callee != null -> {
                    var formals = call.callee.getServiceBody().getSppLocalVarList();
                    statements(call.callee.getDeclaredJavaStatements(), initialized, path -> {
                        String[] parts = path.split("\\.", 2);
                        for (int i = 0; i < formals.size(); i++) {
                            if (!formals.get(i).getName().equals(parts[0])) continue;
                            String actual = path(call.resolvedArguments.get(i), resolve);
                            if (actual == null || parts.length == 1) return actual;
                            var view = call.roleBindings.get(i);
                            String suffix = view == null ? parts[1] : SharedPlayerBinding.sourcePath(view.fields(), parts[1]);
                            return suffix == null ? null : actual + "." + suffix;
                        }
                        return null;
                    });
                }
                case RequireStatement require -> {
                    readCondition(require.getCondition(), initialized, resolve);
                    read(require.getRejectionCode(), initialized, resolve);
                }
                case QuantumTransferStatement transfer -> {
                    if (domain == null) {
                        read(transfer.source(), initialized, resolve);
                        read(transfer.destination(), initialized, resolve);
                    } else {
                        quantumIdentity(transfer.source(), initialized, resolve);
                        quantumIdentity(transfer.destination(), initialized, resolve);
                    }
                    read(transfer.amount(), initialized, resolve);
                }
                case IOperationExpression operation when operation.getOperation() instanceof IAssignOperation assignment
                        && operation.getLeft() instanceof CalculationReference target -> {
                    read(operation.getRight(), initialized, resolve);
                    if (assignment.getAssocOperation() != null) read(target, initialized, resolve);
                    String path = path(target, resolve);
                    if (path != null) {
                        int separator = path.lastIndexOf('.');
                        if (separator >= 0 && path.indexOf('.') != separator)
                            check(path.substring(0, separator), initialized);
                        write(path, initialized);
                    }
                }
                case IExpression expression -> read(expression, initialized, resolve);
                default -> { }
            }
        }
    }

    private void check(String path, Set<String> initialized) {
        if (fromRequest(path, initialized)) inputs.add(path);
    }

    private static boolean fromRequest(String path, Set<String> initialized) {
        return path != null && initialized.stream().noneMatch(value -> path.equals(value) || path.startsWith(value + "."));
    }

    private void read(IExpression expression, Set<String> initialized, UnaryOperator<String> resolve) {
        switch (expression) {
            case CalculationReference reference -> check(path(reference, resolve), initialized);
            case Reference reference -> check(resolve.apply(reference.getValue()), initialized);
            case ArrayExpression array -> {
                read(array.source, initialized, resolve);
                read(array.condition, initialized, resolve);
                if (domain != null && array.member != null) {
                    IExpression base = array.source;
                    while (base instanceof ArrayExpression selection && selection.member == null) base = selection.source;
                    if (base instanceof CalculationReference reference) {
                        String source = path(reference, resolve);
                        if (source != null) check(memberPath(source, array.member), initialized);
                    }
                }
            }
            case IOperationExpression operation -> {
                read(operation.getLeft(), initialized, resolve);
                read(operation.getRight(), initialized, resolve);
            }
            case CalculationFunction function -> function.getArguments().forEach(value -> read(value, initialized, resolve));
            case ConditionalExpression choice -> {
                readCondition(choice.getCondition(), initialized, resolve);
                var whenTrue = new HashSet<>(initialized);
                assumeIdentified(choice.getCondition(), whenTrue, resolve);
                read(choice.getWhenTrue(), whenTrue, resolve);
                read(choice.getWhenFalse(), initialized, resolve);
            }
            case ParticipantConstruction construction ->
                    construction.getElements().forEach(value -> read(value, initialized, resolve));
            case EnumConstruction construction -> read(construction.getCode(), initialized, resolve);
            case null, default -> { }
        }
    }

    private void quantumIdentity(Reference reference, Set<String> initialized, UnaryOperator<String> resolve) {
        if (!(reference instanceof CalculationReference endpoint) || endpoint.local || endpoint.root == null
                || !(endpoint.root.getType() instanceof SppClass model)) return;
        for (String key : ParticipantRoleBindings.primaryKeys(domain, model))
            check(resolve.apply(memberPath(endpoint.root.getName(), key)), initialized);
    }

    private static String path(CalculationReference reference, UnaryOperator<String> resolve) {
        if (reference.local || reference.filterReceiver != null) return null;
        return resolve.apply(reference.getValue());
    }
}
