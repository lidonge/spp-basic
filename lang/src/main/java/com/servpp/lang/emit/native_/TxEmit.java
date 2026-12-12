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
 * NGR seam (docs/ngr/extension-points.md). S2: scenario bodies and transaction boundaries (blocks, propagation, grouping, scheduling order).
 * Owned by one slice; SppService/SppDomain keep only one-line hook getters delegating here.
 */
public final class TxEmit {
    private TxEmit() { }

    record SchedulingInputs(Set<String> participants, Set<String> storageTypes) {

        boolean overlaps(SchedulingInputs other) {
            return participants.stream().anyMatch(path -> other.participants.stream().anyMatch(input -> path.equals(input) || path.startsWith(input + ".") || input.startsWith(path + "."))) || storageTypes.stream().anyMatch(other.storageTypes::contains);
        }
    }

    public static String getScheduleInterface(SppService self) {
        return self.scheduleInvocations.isEmpty() ? "" : ", com.servpp.service.runtime.ScheduledServices";
    }

    public static String getDirectScheduleStatement(SppService self) {
        return self.scheduleInvocations.isEmpty() ? "" : "        com.servpp.service.runtime.ScheduledServices.afterDirect(this, new Object[]{" + self.getParameterNamesJava() + "});";
    }

    public static String getScheduleMethods(SppService self) {
        var java = new StringBuilder();
        if (self.continuousSchedule)
            java.append("    public Simple").append(self.getName()).append("() {\n").append("        throw new IllegalStateException(\"SCHEDULE_CONTINUOUS_UNSUPPORTED: ").append(self.getFuncName()).append("\");\n    }\n");
        if (self.scheduleInvocations.isEmpty())
            return java.toString();
        java.append("    @Override public void runScheduledServices(com.servpp.service.transaction.DefaultTransactionManager manager, Object[] arguments) {\n");
        for (var invocation : self.scheduleInvocations) {
            var target = invocation.target();
            String handler = target.getBasePackage() + "." + target.getDomainName() + ".handler." + target.getName();
            var formals = target.getServiceBody().getSppLocalVarList();
            var actuals = self.getServiceBody().getSppLocalVarList();
            var values = new ArrayList<String>();
            var typed = new ArrayList<String>();
            var results = new java.util.LinkedHashMap<String, String>();
            if (invocation.explicit())
                java.append("        {\n");
            for (int i = 0; i < formals.size(); i++) {
                var formal = formals.get(i);
                String type = formal.getServiceJavaType();
                String value;
                var binding = invocation.bindings().get(i);
                if (!(binding instanceof com.servpp.lang.models.app.ServiceScheduleBindings.Trigger) && formal.getType().getBasePackage() != null) {
                    type = formal.getType().getPackageName() + "." + type;
                }
                switch(binding) {
                    case com.servpp.lang.models.app.ServiceScheduleBindings.Trigger trigger ->
                        value = "arguments[" + trigger.index() + "]";
                    case com.servpp.lang.models.app.ServiceScheduleBindings.Resident resident ->
                        {
                            String key = "null";
                            if (resident.ownerIndex() >= 0) {
                                var owner = actuals.get(resident.ownerIndex());
                                key = "((" + owner.getServiceJavaType() + ") arguments[" + resident.ownerIndex() + "]).get" + NameUtil.firstToLowerCase(resident.key(), false) + "()";
                            }
                            value = "com.servpp.service.runtime.ScheduledServices.resident(\"" + self.getDomainName() + "\", \"" + resident.group() + "\", " + type + ".class, " + key + ")";
                            java.append("        var $sppSchedule").append(i).append(" = ").append(value).append(";\n");
                            value = "$sppSchedule" + i;
                        }
                    case com.servpp.lang.models.app.ServiceScheduleBindings.Fresh fresh ->
                        {
                            value = "$sppSchedule" + i;
                            java.append("        var ").append(value).append(" = new ").append(type).append("();\n");
                            results.put(formal.getName(), value);
                        }
                }
                values.add(value);
                typed.add("(" + type + ") " + value);
            }
            java.append("        com.servpp.service.runtime.ScheduledServices.invoke(manager, \"").append(target.getDomainName()).append("\", \"").append(target.getFuncName()).append("\", ").append(handler).append(".class, new Object[]{").append(String.join(", ", values)).append("}, target -> target.").append(target.getFuncName()).append("(").append(String.join(", ", typed)).append("));\n");
            results.forEach((name, value) -> java.append("        com.servpp.service.runtime.ScheduledServices.publish(\"").append(self.getDomainName()).append("\", \"").append(name).append("\", ").append(value).append(");\n"));
            if (invocation.explicit())
                java.append("        }\n");
        }
        return java.append("    }\n").toString();
    }

    public static String getTransactionModeName(SppService self) {
        if (self.localServiceProvider != null)
            return self.localServiceProvider.getTransactionModeName();
        if (self.serviceType == IConstance.ServiceType.update && "LOCAL".equals(self.deploymentTransactionMode))
            return "LOCAL";
        if (!self.declaredQuantumService && self.serviceType == IConstance.ServiceType.update && "XA".equals(self.deploymentTransactionMode))
            return "XA";
        if (self.scopeItem == null) {
            return self.quantumService ? "QUANTUM" : "AT";
        }
        return self.scopeItem.getTransactionModeName();
    }

    public static String getScenarioBodyJava(SppService self) {
        if (self.serviceBody == null || self.serviceBody.getSppServiceCallList() == null) {
            return "";
        }
        StringBuilder java = new StringBuilder();
        if (!self.technicalBindings.isEmpty())
            java.append("        $sppTechnical.invoke(getName(), GeneratedServiceKind.SCENARIO, new Object[]{").append(self.serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getName).collect(Collectors.joining(", "))).append("}, () -> {\n");
        if (self instanceof SppScenario scene && scene.isUsesSystemResult()) {
            String type = self.serviceBody.getLocalVar("ResultInfo").getType().getPackageName() + ".ResultInfo";
            java.append("        final ").append(type).append(" ResultInfo = new ").append(type).append("();\n").append("        com.servpp.service.transaction.ScenarioResults.initialize(ResultInfo);\n");
            for (var participant : self.serviceBody.getSppLocalVarList()) if (participant.getArrayDimension() == 0 && participant.getType().getType() == IConstance.CompilationUnitType.contract)
                java.append("        com.servpp.service.transaction.ScenarioResults.attach(").append(participant.getName()).append(", ResultInfo);\n");
        }
        self.scenarioBlocks.clear();
        self.scenarioBlockSequence = 0;
        TxEmit.appendScenarioBlock(self, java, self.serviceBody.getSppServiceCallList(), 8);
        if (self instanceof SppScenario scene && scene.isUsesSystemResult())
            java.append("        com.servpp.service.transaction.ScenarioResults.complete(ResultInfo);\n");
        if (!self.technicalBindings.isEmpty())
            java.append("        return null;\n        });\n");
        return java.toString();
    }

    public static void appendScenarioBlock(SppService self, StringBuilder java, List<IServiceBodyStatement> statements, int indent) {
        String label = "$sppBlock" + self.scenarioBlockSequence++;
        self.scenarioBlocks.push(label);
        boolean outerRest = self.restHasTransfer;
        self.restHasTransfer = false;
        TxEmit.indent(self, java, indent).append(label).append(": {\n");
        try {
            TxEmit.appendScenarioStatements(self, java, statements, indent);
        } finally {
            self.scenarioBlocks.pop();
            self.restHasTransfer = outerRest;
        }
        TxEmit.indent(self, java, indent).append("}\n");
    }

    public static void appendTransparentBody(SppService self, StringBuilder java, List<IServiceBodyStatement> statements, int indent) {
        boolean saved = self.restHasTransfer;
        self.restHasTransfer = self.restAfterCurrent;
        // The braces of a guarded check are parsed as a serial block; they are not a bare block of their own.
        if (statements != null && statements.size() == 1 && statements.get(0) instanceof ExecuteBlock group && !(group instanceof ConditionalBlock) && "Serial".equals(group.getUpperType()) && group.getParent() instanceof SppServiceCall)
            statements = group.getExecuteCallList();
        try {
            TxEmit.appendScenarioStatements(self, java, statements, indent);
        } finally {
            self.restHasTransfer = saved;
        }
    }

    public static void appendScenarioStatements(SppService self, StringBuilder java, List<IServiceBodyStatement> statements, int indent) {
        statements = TxEmit.readyQuantumFirst(self, statements);
        {
            if (statements != null)
                for (int index = 0; index < statements.size(); ) {
                    var statement = statements.get(index);
                    if (statement instanceof SppServiceCall call && TxEmit.insideParallelTransaction(self, statement) && TxEmit.preparedOrdinaryUpdate(self, call)) {
                        var batch = new ArrayList<SppServiceCall>();
                        while (index < statements.size() && statements.get(index) instanceof SppServiceCall next && TxEmit.preparedOrdinaryUpdate(self, next)) {
                            batch.add(next);
                            index++;
                        }
                        if (batch.size() > 1) {
                            TxEmit.indent(self, java, indent + 4).append("com.servpp.service.transaction.SourceTransactionUpdates.executeParallel(java.util.List.of(\n");
                            for (int member = 0; member < batch.size(); member++) {
                                if (member > 0)
                                    java.append(",\n");
                                TxEmit.appendExecutor(self, java, batch.get(member), indent + 8);
                            }
                            java.append("));\n");
                        } else
                            TxEmit.appendScenarioStatement(self, java, batch.get(0), indent + 4);
                    } else {
                        // A transparent body leaves the enclosing block on failure, so what follows the if/guard is skipped too.
                        self.restAfterCurrent = self.restHasTransfer || TxEmit.hasRequiredTransfer(self, statements.subList(index + 1, statements.size()));
                        if (statement instanceof SppServiceCall call && TxEmit.isCheckCall(self, call) && call.getGuardStatements() == null)
                            TxEmit.appendCheck(self, java, call, indent + 4, TxEmit.insideDeclaredTransaction(self, call) && self.restAfterCurrent);
                        else
                            TxEmit.appendScenarioStatement(self, java, statement, indent + 4);
                        index++;
                    }
                }
        }
    }

    public static boolean isCheckCall(SppService self, SppServiceCall call) {
        return call.getIdentityTarget() != null || (call.getCallee() != null && call.getCallee().getServiceType() == IConstance.ServiceType.check);
    }

    public static void appendCheck(SppService self, StringBuilder java, SppServiceCall call, int indent, boolean skipsTransfer) {
        String condition = call.getIdentityTarget() != null ? "com.servpp.service.runtime.BusinessChecks.identify(" + NameUtil.getNameCall(call.getIdentityTarget()) + ")" : "com.servpp.service.runtime.BusinessChecks.evaluate(() -> " + TxEmit.scenarioInvocation(self, call) + ").passed()";
        condition = SppSourcePosition.condition(self.sourceOf(call), condition, "check", call.getIdentityTarget() == null ? call.getCallee().getFuncName() : "identify(" + call.getIdentityTarget() + ")");
        SppSourcePosition position = self.sourceOf(call);
        if (position != null)
            java.append(position.start());
        if (call.getGuardStatements() != null) {
            TxEmit.indent(self, java, indent).append("if (").append(condition).append(") {\n");
            TxEmit.appendTransparentBody(self, java, call.getGuardStatements(), indent);
            TxEmit.indent(self, java, indent).append("}\n");
        } else {
            TxEmit.indent(self, java, indent).append("if (!(").append(condition).append(")) {\n");
            if (call.isBreaksTransaction() || skipsTransfer || TxEmit.endsTransactionBlock(self, call))
                TxEmit.indent(self, java, indent + 4).append("com.servpp.service.transaction.SourceTransactionBoundary.rejectCurrent(com.servpp.service.runtime.BusinessChecks.lastResult().code());\n");
            TxEmit.indent(self, java, indent + 4).append("com.servpp.service.runtime.BusinessChecks.recordBlockFailure();\n");
            TxEmit.indent(self, java, indent + 4).append("break ").append(self.scenarioBlocks.element()).append(";\n");
            TxEmit.indent(self, java, indent).append("}\n");
        }
        if (position != null)
            java.append(SppSourcePosition.END).append('\n');
    }

    /**
     * A failing plain check ends its enclosing bare block. When that block is the source transaction itself, the
     * transaction rolls back. Bodies of if/else and check guards are transparent: only an explicit serial or
     * parallel block, a transaction block or a failure handler is a bare block.
     */
    public static boolean endsTransactionBlock(SppService self, SppServiceCall call) {
        for (ServiceBaseBody body = call.getParent(); body != null; body = body.getParent()) {
            if (body instanceof TransactionBlock)
                return true;
            if (body instanceof ConditionalBlock || body instanceof SppServiceCall)
                continue;
            if (body instanceof ExecuteBlock && (body.getParent() instanceof ConditionalBlock || body.getParent() instanceof SppServiceCall))
                continue;
            if (body instanceof ExecuteBlock || body instanceof TransactionFailureBlock)
                return false;
        }
        return false;
    }

    public static boolean hasRequiredTransfer(SppService self, List<IServiceBodyStatement> statements) {
        if (statements == null)
            return false;
        for (var statement : statements) {
            if (statement instanceof SppServiceCall call && call.getCallee() != null && call.getCallee().hasTransferBody())
                return true;
            if (statement instanceof ExecuteBlock block && TxEmit.hasRequiredTransfer(self, block.getExecuteCallList()))
                return true;
            if (statement instanceof TransactionBlock block && "REQUIRED".equals(block.getPropagation()) && TxEmit.hasRequiredTransfer(self, block.getTransactionCallList()))
                return true;
        }
        return false;
    }

    public static boolean containsChecks(SppService self, List<IServiceBodyStatement> statements) {
        if (statements == null)
            return false;
        for (var statement : statements) {
            if (statement instanceof SppServiceCall call && TxEmit.isCheckCall(self, call))
                return true;
            if (statement instanceof ExecuteBlock block && TxEmit.containsChecks(self, block.getExecuteCallList()))
                return true;
            if (statement instanceof TransactionBlock block && TxEmit.containsChecks(self, block.getTransactionCallList()))
                return true;
            if (statement instanceof ConditionalBlock block && (TxEmit.containsChecks(self, block.getThenStatements()) || TxEmit.containsChecks(self, block.getElseStatements())))
                return true;
        }
        return false;
    }

    public static void appendRepositoryScopeServices(SppService self, StringBuilder java, List<IServiceBodyStatement> statements, int indent) {
        Set<String> services = new java.util.LinkedHashSet<>();
        TxEmit.collectRepositoryScopeServices(self, statements, services);
        if (!services.isEmpty())
            TxEmit.indent(self, java, indent).append("public java.util.List<Service> getRepositoryScopeServices() { return java.util.List.of(").append(String.join(",", services)).append("); }\n");
    }

    public static void collectRepositoryScopeServices(SppService self, List<IServiceBodyStatement> statements, Set<String> services) {
        if (statements == null)
            return;
        for (var statement : statements) {
            if (statement instanceof SppServiceCall call) {
                if (call.getCallee() != null && call.getCallee().getServiceType() == IConstance.ServiceType.update)
                    services.add(call.getCallee().getFuncName());
                TxEmit.collectRepositoryScopeServices(self, call.getGuardStatements(), services);
            } else if (statement instanceof ExecuteBlock block)
                TxEmit.collectRepositoryScopeServices(self, block.getExecuteCallList(), services);
            else if (statement instanceof ConditionalBlock block) {
                TxEmit.collectRepositoryScopeServices(self, block.getThenStatements(), services);
                TxEmit.collectRepositoryScopeServices(self, block.getElseStatements(), services);
            } else if (statement instanceof TryBlock block) {
                TxEmit.collectRepositoryScopeServices(self, block.getTryStatements(), services);
                TxEmit.collectRepositoryScopeServices(self, block.getCatchStatements(), services);
            } else if (statement instanceof TransactionBlock block && "REQUIRED".equals(block.getPropagation()))
                TxEmit.collectRepositoryScopeServices(self, block.getTransactionCallList(), services);
        }
    }

    public static void appendBlockExecutor(SppService self, StringBuilder java, List<IServiceBodyStatement> statements, int indent) {
        TxEmit.indent(self, java, indent).append("new IExecutor() {\n");
        TxEmit.indent(self, java, indent + 4).append("public Service getService() { return null; }\n");
        TxEmit.appendRepositoryScopeServices(self, java, statements, indent + 4);
        TxEmit.indent(self, java, indent + 4).append("public Object[] getArguments() { return new Object[]{ ").append(self.serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getName).collect(Collectors.joining(","))).append(" }; }\n");
        TxEmit.indent(self, java, indent + 4).append("public void execute() {\n");
        // A new executor is a Java method boundary; outer block labels cannot be crossed.
        var outer = new java.util.ArrayDeque<>(self.scenarioBlocks);
        self.scenarioBlocks.clear();
        try {
            TxEmit.appendScenarioBlock(self, java, statements, indent + 8);
        } finally {
            self.scenarioBlocks.clear();
            self.scenarioBlocks.addAll(outer);
        }
        TxEmit.indent(self, java, indent + 4).append("}\n");
        TxEmit.indent(self, java, indent).append("}");
    }

    public static String scenarioInvocation(SppService self, SppServiceCall call) {
        var callee = call.getCallee();
        String value = SharedPlayerBinding.invocation(callee.getFuncName() + "." + callee.getFuncName(), call.getSppParameterList().stream().map(SppParameter::getNameCall).toList(), callee.getServiceBody().getSppLocalVarList(), call.getSharedPlayerBindings(), callee.getServiceType() == IConstance.ServiceType.query);
        value = TxEmit.transactionQueryInvocation(self, call, value);
        if (call.getResultTarget() != null) {
            SppLocalVar result = call.getCallee().getReturns().getSppLocalVarList().get(0);
            value += ".get" + NameUtil.firstToLowerCase(result.getName(), false) + "()";
            value = NameUtil.getNameCall(call.getResultTarget(), true) + "(" + value + ")";
        }
        var blankKeys = call.getBoundReadKeys().stream().filter(SppServiceCall.BoundReadKey::blank).toList();
        if (!blankKeys.isEmpty()) {
            String first = blankKeys.get(0).target();
            String participant = first.substring(0, first.indexOf('.'));
            String paths = blankKeys.stream().map(key -> "\"" + key.target().substring(participant.length() + 1) + "\"").collect(Collectors.joining(", "));
            value = "com.servpp.service.repository.BlankReadKeys.execute(" + participant + ", java.util.Set.of(" + paths + "), () -> " + value + ")";
        }
        var keys = call.getBoundReadKeys();
        // Every call is local (Community): the call is a plain block, no call-site routing (NGR S7).
        var invocation = new StringBuilder("{ ");
        var position = self.sourceOf(call);
        if (position != null)
            invocation.append("com.servpp.service.trace.ExecutionTrace.at(\"").append(position.id()).append("\", () -> { ");
        for (int index = 0; index < keys.size(); index++) {
            invocation.append("var $sppReadKey").append(index).append(" = ").append(keys.get(index).javaValue()).append("; ");
        }
        TxEmit.appendReadKeys(self, invocation, keys, false);
        if (!call.getUniquePredicatePaths().isEmpty()) {
            var target = call.getSppParameterList().get(0).getName();
            var paths = new java.util.StringJoiner(", ");
            var values = new java.util.StringJoiner(", ");
            for (int index = 0; index < keys.size(); index++) {
                String path = keys.get(index).target().substring(target.length() + 1);
                if (call.getUniquePredicatePaths().contains(path)) {
                    paths.add("\"" + path + "\"");
                    String keyValue = "$sppReadKey" + index;
                    var declared = path.contains(".") || keys.get(index).field() == null || keys.get(index).field().getParent() == null ? null : RepoEmit.blankKeyLiteral(self, keys.get(index).field().getParent().getName(), path);
                    if (declared != null && !keys.get(index).blank())
                        keyValue = declared + ".canonicalize(" + keyValue + ")";
                    if (keys.get(index).blank() && !call.isPrimaryKeyCovered())
                        keyValue = "com.servpp.service.repository.BlankReadKeys.predicateValue(" + keyValue + ")";
                    values.add(keyValue);
                }
            }
            value = "com.servpp.service.repository.UniqueRead.execute(" + NameUtil.getNameCall(target) + ", java.util.List.of(" + paths + "), java.util.Arrays.asList(" + values + "), " + call.isPrimaryKeyCovered() + ", " + call.getUniqueCodeJava() + ", () -> " + value + ")";
        }
        invocation.append(value).append("; ");
        TxEmit.appendReadKeys(self, invocation, keys, true);
        if (position != null)
            invocation.append("}); ");
        return invocation.append("}").toString();
    }

    public static void appendReadKeys(SppService self, StringBuilder java, List<SppServiceCall.BoundReadKey> keys, boolean restore) {
        var initialized = new java.util.HashSet<String>();
        for (int index = 0; index < keys.size(); index++) {
            var key = keys.get(index);
            for (var parent : key.parents()) {
                if (initialized.add(parent.path())) {
                    java.append("if (").append(NameUtil.getNameCall(parent.path())).append(" == null) ").append(NameUtil.getNameCall(parent.path(), true)).append("(new ").append(parent.type()).append("()); ");
                }
            }
            if (restore) {
                java.append("if (!java.util.Objects.equals(").append(NameUtil.getNameCall(key.target())).append(", $sppReadKey").append(index).append(")) ");
            }
            java.append(NameUtil.getNameCall(key.target(), true)).append("($sppReadKey").append(index).append("); ");
        }
    }

    public static boolean hasQuantumFields(SppCompilationUnit type) {
        return type instanceof SppClass participant && participant.getSppFieldList().stream().anyMatch(SppField::isQuantum);
    }

    public static String transactionQueryInvocation(SppService self, SppServiceCall call, String invocation) {
        SppService provider = call.getCallee();
        while (provider != null && provider.localServiceProvider != null) provider = provider.localServiceProvider;
        if (provider == null || provider.serviceType != IConstance.ServiceType.query || provider.scopeItem == null)
            return invocation;
        TransactionBlock transaction = TxEmit.queryTransaction(self, call);
        if (transaction == null)
            return invocation;
        Set<String> mutations = new LinkedHashSet<>();
        TxEmit.collectOrdinarySceneMutations(self, transaction.getTransactionCallList(), mutations);
        List<String> participants = new ArrayList<>(), policies = new ArrayList<>();
        for (var rule : provider.scopeItem.getRepositoryHydrationRules()) {
            String[] target = rule.responseMethodName().split("\\.", 2);
            var parameters = provider.serviceBody.getSppLocalVarList();
            for (int index = 0; index < parameters.size(); index++) {
                if (!parameters.get(index).getName().equals(target[0]) || index >= call.getSppParameterList().size())
                    continue;
                String path = call.getSppParameterList().get(index).getName() + (target.length == 2 ? "." + target[1] : "");
                var participant = self.serviceBody.getQualifieField(path);
                if (participant == null || !TxEmit.hasQuantumFields(participant.getType()))
                    continue;
                participants.add(NameUtil.getNameCall(path));
                policies.add(Boolean.toString(mutations.stream().anyMatch(changed -> changed.equals(path) || changed.startsWith(path + ".") || path.startsWith(changed + "."))));
            }
        }
        if (participants.isEmpty())
            return invocation;
        return "com.servpp.service.repository.TransactionQueryReads.execute(new Object[]{" + String.join(",", participants) + "}, new boolean[]{" + String.join(",", policies) + "}, () -> " + invocation + ")";
    }

    public static TransactionBlock queryTransaction(SppService self, SppServiceCall call) {
        TransactionBlock boundary = null;
        for (var parent = call.getParent(); parent != null; parent = parent.getParent()) {
            if (parent instanceof TransactionBlock block) {
                boundary = block;
                if (!"REQUIRED".equals(block.getPropagation()))
                    break;
            }
        }
        return boundary;
    }

    public static void collectOrdinarySceneMutations(SppService self, List<IServiceBodyStatement> statements, Set<String> paths) {
        if (statements == null)
            return;
        for (var statement : statements) {
            if (statement instanceof SppServiceCall call) {
                if (call.getCallee() != null)
                    TxEmit.mapOrdinaryMutations(call.getCallee(), call.getSppParameterList().stream().map(parameter -> parameter.getName()).toList(), paths);
                TxEmit.collectOrdinarySceneMutations(self, call.getGuardStatements(), paths);
            } else if (statement instanceof ConditionalBlock branch) {
                TxEmit.collectOrdinarySceneMutations(self, branch.getThenStatements(), paths);
                TxEmit.collectOrdinarySceneMutations(self, branch.getElseStatements(), paths);
            } else if (statement instanceof TryBlock block) {
                TxEmit.collectOrdinarySceneMutations(self, block.getTryStatements(), paths);
                TxEmit.collectOrdinarySceneMutations(self, block.getCatchStatements(), paths);
            } else if (statement instanceof ExecuteBlock block)
                TxEmit.collectOrdinarySceneMutations(self, block.getExecuteCallList(), paths);
            else if (statement instanceof TransactionBlock block && !"REQUIRES_NEW".equals(block.getPropagation()))
                TxEmit.collectOrdinarySceneMutations(self, block.getTransactionCallList(), paths);
        }
    }

    public static void mapOrdinaryMutations(SppService service, List<String> arguments, Set<String> paths) {
        TxEmit.mapOrdinaryMutations(service, arguments, paths, new java.util.HashSet<>());
    }

    public static void mapOrdinaryMutations(SppService service, List<String> arguments, Set<String> paths, Set<SppService> visiting) {
        var parameters = service.serviceBody.getSppLocalVarList();
        for (String mutation : service.ordinaryMutationPaths(visiting)) for (int index = 0; index < parameters.size() && index < arguments.size(); index++) {
            String name = parameters.get(index).getName();
            if (mutation.equals(name) || mutation.startsWith(name + "."))
                paths.add(arguments.get(index) + mutation.substring(name.length()));
        }
    }

    public static Set<String> ordinaryMutationPaths(SppService self, Set<SppService> visiting) {
        Set<String> paths = new LinkedHashSet<>();
        if (!visiting.add(self))
            return paths;
        if (self.localServiceProvider != null) {
            TxEmit.mapOrdinaryMutations(self.localServiceProvider, self.serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getName).toList(), paths, visiting);
        } else if (self.serviceType == IConstance.ServiceType.calculate || self.serviceType == IConstance.ServiceType.update) {
            if (self.expressions != null)
                for (var expression : self.expressions) {
                    if (!(expression.getOperation() instanceof IAssignOperation) || !(expression.getLeft() instanceof Reference reference))
                        continue;
                    SppLocalVar field = reference instanceof com.servpp.lang.models.app.expr.CalculationReference resolved ? resolved.field : self.serviceBody.getQualifieField(reference.getValue());
                    if (field == null || field.isQuantum())
                        continue;
                    String path = reference.getValue();
                    int separator = path.lastIndexOf('.');
                    if (separator < 0)
                        continue;
                    if (reference instanceof com.servpp.lang.models.app.expr.CalculationReference resolved && resolved.local) {
                        if (resolved.root != null)
                            for (var parameter : self.serviceBody.getSppLocalVarList()) if (parameter.getType().equals(resolved.root.getType()))
                                paths.add(parameter.getName());
                    } else
                        paths.add(path.substring(0, separator));
                }
            TxEmit.collectOrdinaryCalculationCalls(self.getDeclaredJavaStatements(), paths, visiting);
        }
        visiting.remove(self);
        return paths;
    }

    public static void collectOrdinaryCalculationCalls(List<IJavaStatement> statements, Set<String> paths, Set<SppService> visiting) {
        if (statements == null)
            return;
        for (var statement : statements) {
            if (statement instanceof com.servpp.lang.models.app.expr.CalculationServiceCall call && call.callee != null)
                TxEmit.mapOrdinaryMutations(call.callee, call.resolvedArguments.stream().map(Reference::getValue).toList(), paths, visiting);
            if (statement instanceof com.servpp.lang.models.app.expr.CalculationControl control)
                TxEmit.collectOrdinaryCalculationCalls(control.children(), paths, visiting);
            if (statement instanceof com.servpp.lang.models.app.expr.CalculationRule branch) {
                TxEmit.collectOrdinaryCalculationCalls(branch.getWhenTrue(), paths, visiting);
                TxEmit.collectOrdinaryCalculationCalls(branch.getWhenFalse(), paths, visiting);
            }
        }
    }

    public static String failureVariable(SppService self, String prefix) {
        String name;
        do {
            name = prefix + self.caughtScenarioSequence++;
        } while (self.getLocalVar(name) != null);
        return name;
    }

    public static void appendTry(SppService self, StringBuilder java, TryBlock block, int indent) {
        String original = TxEmit.failureVariable(self, "$sppCaught"), secondary = TxEmit.failureVariable(self, "$sppHandlerFailure");
        TxEmit.indent(self, java, indent).append("try {\n");
        for (var member : block.getTryStatements()) {
            TxEmit.appendScenarioStatement(self, java, member, indent + 4);
        }
        TxEmit.indent(self, java, indent).append("} catch (RuntimeException | Error ").append(original).append(") {\n");
        TxEmit.indent(self, java, indent + 4).append("try {\n");
        TxEmit.indent(self, java, indent + 8).append("com.servpp.service.scenario.ScenarioFailures.describe(").append(original).append(", ").append(NameUtil.getNameCall(block.getFailureTarget())).append(");\n");
        self.caughtScenarioFailures.put(block.getFailureTarget(), original);
        try {
            for (var member : block.getCatchStatements()) {
                TxEmit.appendScenarioStatement(self, java, member, indent + 8);
            }
        } finally {
            self.caughtScenarioFailures.remove(block.getFailureTarget());
        }
        TxEmit.indent(self, java, indent + 4).append("} catch (RuntimeException | Error ").append(secondary).append(") {\n");
        TxEmit.indent(self, java, indent + 8).append("if (").append(secondary).append(" != ").append(original).append(") ").append(original).append(".addSuppressed(").append(secondary).append(");\n");
        TxEmit.indent(self, java, indent + 8).append("throw ").append(original).append(";\n");
        TxEmit.indent(self, java, indent + 4).append("}\n");
        TxEmit.indent(self, java, indent).append("}\n");
    }

    public static SchedulingInputs schedulingInputs(SppService self, SppServiceCall call) {
        var callee = call.getCallee();
        while (callee.getLocalServiceProvider() != null) callee = callee.getLocalServiceProvider();
        Set<String> participants = new LinkedHashSet<>();
        Set<String> storageTypes = new LinkedHashSet<>();
        for (var parameter : call.getSppParameterList()) {
            String path = parameter.getName();
            participants.add(path);
            var participant = self.serviceBody.getQualifieField(path);
            if (participant != null && participant.getType() instanceof SppClass type)
                storageTypes.add(type.getReferenceSource() == null ? self.getDomainName() + "." + type.getName() : type.getReferenceSource());
        }
        call.getBoundReadKeys().stream().map(SppServiceCall.BoundReadKey::sourcePath).filter(java.util.Objects::nonNull).forEach(participants::add);
        if (call.getResultTarget() != null)
            participants.add(call.getResultTarget());
        for (var bound : call.getQuantumBounds()) {
            UnusedParticipantWarnings.expression(bound.minimum, participants);
            UnusedParticipantWarnings.expression(bound.maximum, participants);
        }
        if (callee.scopeItem != null) {
            for (var rule : callee.scopeItem.getPersistenceRules()) storageTypes.add(TxEmit.storageType(callee, rule.objectType()));
            for (var rule : callee.scopeItem.getRepositoryHydrationRules()) storageTypes.add(TxEmit.storageType(callee, rule.objectType()));
        }
        // A played quantum position can share storage with an ordinary write on a Reference.
        for (var endpoints : callee.quantumEndpoints.values()) for (var endpoint : endpoints) storageTypes.add(endpoint.storageType());
        return new SchedulingInputs(participants, storageTypes);
    }

    public static String storageType(SppService callee, String type) {
        return type.contains(".") ? type : callee.getDomainName() + "." + type;
    }

    public static boolean schedulableLocalCall(SppService self, IServiceBodyStatement statement) {
        if (!(statement instanceof SppServiceCall call) || TxEmit.isCheckCall(self, call) || call.getCallee() == null)
            return false;
        var callee = call.getCallee();
        return callee.getType() == IConstance.CompilationUnitType.atomicservice && (callee.getServiceType() != IConstance.ServiceType.update || TxEmit.preparedOrdinaryUpdate(self, call) || TxEmit.quantumUpdate(self, call));
    }

    public static List<IServiceBodyStatement> localQuantumFirst(SppService self, List<IServiceBodyStatement> statements) {
        var ordered = new ArrayList<>(statements);
        int lastQuantum = -1;
        for (int index = ordered.size() - 1; index >= 0; index--) {
            var statement = ordered.get(index);
            if (!TxEmit.schedulableLocalCall(self, statement)) {
                lastQuantum = -1;
                continue;
            }
            var call = (SppServiceCall) statement;
            if (TxEmit.quantumUpdate(self, call) && lastQuantum < 0) {
                lastQuantum = index;
            } else if (lastQuantum >= 0 && TxEmit.preparedOrdinaryUpdate(self, call)) {
                var inputs = TxEmit.schedulingInputs(self, call);
                // Moving a save past a producer could change the values it persists. Moving
                // it past a consumer could hide a participant or a row that consumer needs.
                boolean required = false;
                for (int later = index + 1; later <= lastQuantum && !required; later++) required = inputs.overlaps(TxEmit.schedulingInputs(self, (SppServiceCall) ordered.get(later)));
                if (!required) {
                    ordered.remove(index);
                    ordered.add(lastQuantum--, call);
                }
            }
        }
        return ordered;
    }

    public static List<IServiceBodyStatement> localTransactionStatements(SppService self, TransactionBlock boundary) {
        var statements = new ArrayList<IServiceBodyStatement>();
        for (var statement : boundary.getTransactionCallList()) {
            if (statement instanceof TransactionBlock child && "REQUIRED".equals(child.getPropagation()) && "LOCAL".equals(child.getDeclaredMode()) && !TxEmit.containsChecks(self, child.getTransactionCallList())) {
                statements.addAll(TxEmit.localTransactionStatements(self, child));
            } else
                statements.add(statement);
        }
        return TxEmit.localQuantumFirst(self, statements);
    }

    public static List<IServiceBodyStatement> readyQuantumFirst(SppService self, List<IServiceBodyStatement> statements) {
        if (statements == null)
            return null;
        if (!statements.isEmpty()) {
            var boundary = TxEmit.enclosingTransaction(self, statements.get(0));
            if (boundary != null && "LOCAL".equals(boundary.getDeclaredMode()))
                return TxEmit.localQuantumFirst(self, statements);
        }
        var result = new ArrayList<IServiceBodyStatement>();
        var pending = new ArrayList<SppServiceCall>();
        for (var statement : statements) {
            if (statement instanceof SppServiceCall call && TxEmit.insideParallelTransaction(self, call) && !"LOCAL".equals(TxEmit.enclosingTransaction(self, call).getDeclaredMode()) && (TxEmit.preparedOrdinaryUpdate(self, call) || TxEmit.quantumUpdate(self, call)))
                pending.add(call);
            else {
                TxEmit.flushReadyCalls(self, pending, result);
                result.add(statement);
            }
        }
        TxEmit.flushReadyCalls(self, pending, result);
        return result;
    }

    public static void flushReadyCalls(SppService self, List<SppServiceCall> pending, List<IServiceBodyStatement> result) {
        pending.stream().filter(call -> TxEmit.quantumUpdate(self, call)).forEach(result::add);
        pending.stream().filter(call -> !TxEmit.quantumUpdate(self, call)).forEach(result::add);
        pending.clear();
    }

    public static boolean quantumUpdate(SppService self, SppServiceCall call) {
        var callee = call.getCallee();
        if (callee == null)
            return false;
        while (callee.getLocalServiceProvider() != null) callee = callee.getLocalServiceProvider();
        if (callee.getServiceType() != IConstance.ServiceType.update)
            return false;
        return callee.isDeclaredQuantumService() || !callee.getQuantumServiceAttributes().isEmpty();
    }

    public static boolean preparedOrdinaryUpdate(SppService self, SppServiceCall call) {
        var callee = call.getCallee();
        if (callee == null || callee.getServiceType() != IConstance.ServiceType.update || callee.isDeclaredQuantumService() || !callee.getQuantumServiceAttributes().isEmpty())
            return false;
        while (callee.getLocalServiceProvider() != null) callee = callee.getLocalServiceProvider();
        return !callee.hasBusinessImplementation() && !callee.isDeclaredQuantumService() && callee.getQuantumServiceAttributes().isEmpty();
    }

    public static boolean insideParallelTransaction(SppService self, IServiceBodyStatement statement) {
        for (ServiceBaseBody body = statement.getParent(); body != null; body = body.getParent()) {
            if (body instanceof TransactionBlock block)
                return block.isParallelOrdinaryUpdates();
            if (body instanceof ExecuteBlock block && block.getScenarioType() == IConstance.ScenarioType.serial)
                return false;
        }
        return false;
    }

    public static boolean insideDeclaredTransaction(SppService self, IServiceBodyStatement statement) {
        return TxEmit.enclosingTransaction(self, statement) != null;
    }

    public static TransactionBlock enclosingTransaction(SppService self, IServiceBodyStatement statement) {
        for (ServiceBaseBody body = statement.getParent(); body != null; body = body.getParent()) if (body instanceof TransactionBlock block)
            return block;
        return null;
    }

    public static void appendScenarioStatement(SppService self, StringBuilder java, IServiceBodyStatement statement, int indent) {
        SppSourcePosition position = self.sourceOf(statement);
        if (position != null)
            java.append(position.start());
        TxEmit.renderScenarioStatement(self, java, statement, indent);
        if (position != null)
            java.append(SppSourcePosition.END).append('\n');
    }

    public static void renderScenarioStatement(SppService self, StringBuilder java, IServiceBodyStatement statement, int indent) {
        if (statement instanceof TransactionFailureBlock failureBlock) {
            TxEmit.indent(self, java, indent).append("com.servpp.service.transaction.TransactionFailureHandling.execute(ResultInfo, ").append(NameUtil.getNameCall(failureBlock.getContractTarget())).append(", () -> {\n");
            TxEmit.appendTransactionGroup(self, java, failureBlock.getTransaction(), indent + 4, true);
            TxEmit.indent(self, java, indent).append("}, () -> {\n");
            TxEmit.appendScenarioBlock(self, java, failureBlock.getFailureHandler().getExecuteCallList(), indent + 4);
            TxEmit.indent(self, java, indent).append("});\n");
        } else if (statement instanceof ScenarioThrow rethrow) {
            TxEmit.indent(self, java, indent).append("throw ").append(self.caughtScenarioFailures.get(rethrow.getTarget())).append(";\n");
        } else if (statement instanceof TryBlock block) {
            TxEmit.appendTry(self, java, block, indent);
        } else if (statement instanceof SppServiceCall serviceCall) {
            if (TxEmit.isCheckCall(self, serviceCall)) {
                TxEmit.appendCheck(self, java, serviceCall, indent, false);
                return;
            }
            if (serviceCall.getCallee().getType() == IConstance.CompilationUnitType.atomicservice && (serviceCall.getCallee().getServiceType() == IConstance.ServiceType.update || TxEmit.quantumUpdate(self, serviceCall)) && TxEmit.insideDeclaredTransaction(self, statement)) {
                TxEmit.indent(self, java, indent).append("com.servpp.service.transaction.SourceTransactionUpdates.execute(\n");
                TxEmit.appendExecutor(self, java, serviceCall, indent + 4);
                java.append(");\n");
            } else {
                TxEmit.indent(self, java, indent).append(TxEmit.scenarioInvocation(self, serviceCall)).append(";\n");
            }
        } else if (statement instanceof ConditionalBlock conditional) {
            TxEmit.appendConditional(self, java, conditional, indent);
        } else if (statement instanceof ExecuteBlock executeBlock) {
            TxEmit.appendExecuteGroup(self, java, executeBlock.getUpperType(), executeBlock.getExecuteCallList(), indent, true);
        } else if (statement instanceof TransactionBlock transactionBlock) {
            TxEmit.appendTransactionGroup(self, java, transactionBlock, indent, true);
        }
    }

    public static void appendExecutor(SppService self, StringBuilder java, IServiceBodyStatement statement, int indent) {
        if (statement instanceof TransactionFailureBlock || statement instanceof TryBlock || statement instanceof ScenarioThrow) {
            TxEmit.indent(self, java, indent).append("new IExecutor() {\n");
            TxEmit.indent(self, java, indent + 4).append("public Service getService() { return null; }\n");
            TxEmit.appendRepositoryScopeServices(self, java, List.of(statement), indent + 4);
            TxEmit.indent(self, java, indent + 4).append("public void execute() {\n");
            TxEmit.appendScenarioStatement(self, java, statement, indent + 8);
            TxEmit.indent(self, java, indent + 4).append("}\n");
            TxEmit.indent(self, java, indent).append("}");
        } else if (statement instanceof SppServiceCall serviceCall) {
            if (TxEmit.isCheckCall(self, serviceCall)) {
                TxEmit.appendBlockExecutor(self, java, List.of(serviceCall), indent);
                return;
            }
            TxEmit.indent(self, java, indent).append("new IExecutor() {\n");
            TxEmit.indent(self, java, indent + 4).append("@Override\n");
            TxEmit.indent(self, java, indent + 4).append("public Service getService() {\n");
            TxEmit.indent(self, java, indent + 8).append("return ").append(serviceCall.getCallee().getFuncName()).append(";\n");
            TxEmit.indent(self, java, indent + 4).append("}\n\n");
            TxEmit.indent(self, java, indent + 4).append("@Override\n");
            if (TxEmit.insideParallelTransaction(self, serviceCall) && serviceCall.getCallee().getServiceType() == IConstance.ServiceType.update) {
                TxEmit.indent(self, java, indent + 4).append("public com.servpp.service.transaction.TransactionMode getTransactionModeHint() { return com.servpp.service.transaction.TransactionMode.").append(serviceCall.getCallee().getTransactionModeName()).append("; }\n");
                TxEmit.indent(self, java, indent + 4).append("@Override\n");
            }
            if (TxEmit.preparedOrdinaryUpdate(self, serviceCall)) {
                TxEmit.indent(self, java, indent + 4).append("public boolean isPreparedOrdinaryUpdate() { return true; }\n");
                TxEmit.indent(self, java, indent + 4).append("public void prepareForParallelExecution() {\n");
                var callee = serviceCall.getCallee();
                if (callee.getScopeItem() != null)
                    for (var number : callee.getScopeItem().getBusinessNumbers()) {
                        TxEmit.indent(self, java, indent + 8).append("com.servpp.service.runtime.BusinessNumbering.assign(").append(serviceCall.getSppParameterList().get(number.target().argumentIndex()).getNameCall()).append(", \"").append(number.target().getObjectIdPath()).append("\", \"").append(number.prefix()).append("\");\n");
                    }
                TxEmit.indent(self, java, indent + 4).append("}\n");
                TxEmit.indent(self, java, indent + 4).append("@Override\n");
            }
            if (TxEmit.quantumUpdate(self, serviceCall)) {
                TxEmit.indent(self, java, indent + 4).append("public boolean isQuantumUpdate() { return true; }\n");
                TxEmit.indent(self, java, indent + 4).append("@Override\n");
            }
            TxEmit.indent(self, java, indent + 4).append("public Object[] getArguments() {\n");
            TxEmit.indent(self, java, indent + 8).append("return new Object[]{ ").append(TxEmit.joinScenarioArguments(self, serviceCall)).append(" };\n");
            TxEmit.indent(self, java, indent + 4).append("}\n\n");
            if (!serviceCall.getSharedPlayerBindings().isEmpty()) {
                TxEmit.indent(self, java, indent + 4).append("@Override\n");
                TxEmit.indent(self, java, indent + 4).append("public com.servpp.service.runtime.LocalDomainServices.RoleArgument[] getRoleArguments() {\n");
                TxEmit.indent(self, java, indent + 8).append("return ").append(SharedPlayerBinding.roleArguments(serviceCall.getCallee().getServiceBody().getSppLocalVarList(), serviceCall.getSharedPlayerBindings())).append(";\n");
                TxEmit.indent(self, java, indent + 4).append("}\n\n");
            }
            TxEmit.indent(self, java, indent + 4).append("@Override\n");
            if (!serviceCall.getQuantumBounds().isEmpty()) {
                TxEmit.indent(self, java, indent + 4).append("public java.util.List<com.servpp.service.transaction.QuantumInvocationBounds.Bound> getQuantumBounds() {\n");
                TxEmit.indent(self, java, indent + 8).append("return ").append(QuantumEmit.quantumBoundsExpression(self, serviceCall)).append(";\n");
                TxEmit.indent(self, java, indent + 4).append("}\n");
                TxEmit.indent(self, java, indent + 4).append("@Override\n");
            }
            TxEmit.indent(self, java, indent + 4).append("public void execute() {\n");
            TxEmit.indent(self, java, indent + 8).append(SppSourcePosition.wrap(self.sourceOf(serviceCall), TxEmit.scenarioInvocation(self, serviceCall) + ";"));
            TxEmit.indent(self, java, indent + 4).append("}\n");
            TxEmit.indent(self, java, indent).append("}");
        } else if (statement instanceof ConditionalBlock conditional) {
            TxEmit.indent(self, java, indent).append("new IExecutor() {\n");
            TxEmit.indent(self, java, indent + 4).append("public Service getService() { return null; }\n");
            TxEmit.appendRepositoryScopeServices(self, java, List.of(conditional), indent + 4);
            TxEmit.indent(self, java, indent + 4).append("public void execute() {\n");
            var outer = new java.util.ArrayDeque<>(self.scenarioBlocks);
            self.scenarioBlocks.clear();
            try {
                TxEmit.appendScenarioBlock(self, java, List.of(conditional), indent + 8);
            } finally {
                self.scenarioBlocks.clear();
                self.scenarioBlocks.addAll(outer);
            }
            TxEmit.indent(self, java, indent + 4).append("}\n");
            TxEmit.indent(self, java, indent).append("}");
        } else if (statement instanceof ExecuteBlock executeBlock) {
            TxEmit.appendExecuteGroup(self, java, executeBlock.getUpperType(), executeBlock.getExecuteCallList(), indent, false);
        } else if (statement instanceof TransactionBlock transactionBlock) {
            TxEmit.appendTransactionGroup(self, java, transactionBlock, indent, false);
        }
    }

    public static void appendExecuteGroup(SppService self, StringBuilder java, String groupType, List<IServiceBodyStatement> statements, int indent, boolean execute) {
        if ("Serial".equals(groupType)) {
            if (execute)
                TxEmit.appendScenarioBlock(self, java, statements, indent);
            else
                TxEmit.appendBlockExecutor(self, java, statements, indent);
            return;
        }
        TxEmit.indent(self, java, indent).append("new I").append(groupType).append("ExecuteGroup() {\n");
        TxEmit.appendGroupExecutors(self, java, statements, indent);
        TxEmit.indent(self, java, indent).append("}");
        if (execute) {
            java.append(".execute();");
        }
        java.append("\n");
    }

    public static void appendConditional(SppService self, StringBuilder java, ConditionalBlock block, int indent) {
        String condition = new com.servpp.lang.models.app.expr.NumericJavaRenderer(self).condition(block.getCondition());
        TxEmit.indent(self, java, indent).append("if (").append(SppSourcePosition.condition(self.sourceOf(block), condition)).append(") {\n");
        TxEmit.appendTransparentBody(self, java, block.getThenStatements(), indent);
        TxEmit.indent(self, java, indent).append("}");
        if (!block.getElseStatements().isEmpty()) {
            java.append(" else {\n");
            TxEmit.appendTransparentBody(self, java, block.getElseStatements(), indent);
            TxEmit.indent(self, java, indent).append("}");
        }
        java.append("\n");
    }

    public static void appendTransactionGroup(SppService self, StringBuilder java, TransactionBlock block, int indent, boolean execute) {
        TxEmit.indent(self, java, indent).append("new ITransactionGroup() {\n");
        if (block.isParallelOrdinaryUpdates())
            TxEmit.indent(self, java, indent + 4).append("@Override public boolean parallelOrdinaryUpdates() { return true; }\n");
        if (block.isSourcePlan())
            TxEmit.indent(self, java, indent + 4).append("@Override public boolean usesSourceTransactionPlan() { return true; }\n");
        if (block.getDeclaredMode() != null) {
            TxEmit.indent(self, java, indent + 4).append("@Override\n");
            TxEmit.indent(self, java, indent + 4).append("public com.servpp.service.transaction.TransactionMode getDeclaredTransactionMode() {\n");
            TxEmit.indent(self, java, indent + 8).append("return com.servpp.service.transaction.TransactionMode.").append(block.getDeclaredMode()).append(";\n");
            TxEmit.indent(self, java, indent + 4).append("}\n");
        }
        TxEmit.indent(self, java, indent + 4).append("@Override public com.servpp.service.transaction.TransactionPropagation getPropagation() { return com.servpp.service.transaction.TransactionPropagation.").append(block.getPropagation()).append("; }\n");
        var statements = self.transactionStatementsInSourceOrder(block);
        if (TxEmit.containsChecks(self, statements)) {
            TxEmit.indent(self, java, indent + 4).append("public IExecutor[] getServices() { return new IExecutor[]{\n");
            TxEmit.appendBlockExecutor(self, java, statements, indent + 8);
            java.append("\n");
            TxEmit.indent(self, java, indent + 4).append("}; }\n");
        } else
            TxEmit.appendGroupExecutors(self, java, statements, indent);
        TxEmit.indent(self, java, indent).append("}");
        if (execute) {
            java.append(".execute();");
        }
        java.append("\n");
    }

    public static void appendGroupExecutors(SppService self, StringBuilder java, List<IServiceBodyStatement> statements, int indent) {
        TxEmit.indent(self, java, indent + 4).append("@Override\n");
        TxEmit.indent(self, java, indent + 4).append("public IExecutor[] getServices() {\n");
        TxEmit.indent(self, java, indent + 8).append("return new IExecutor[]{\n");
        if (statements != null) {
            for (int i = 0; i < statements.size(); i++) {
                if (i > 0) {
                    java.append(",\n");
                }
                TxEmit.appendExecutor(self, java, statements.get(i), indent + 12);
            }
            if (!statements.isEmpty()) {
                java.append("\n");
            }
        }
        TxEmit.indent(self, java, indent + 8).append("};\n");
        TxEmit.indent(self, java, indent + 4).append("}\n");
    }

    public static String joinScenarioArguments(SppService self, SppServiceCall serviceCall) {
        return serviceCall.getSppParameterList().stream().map(SppParameter::getNameCall).collect(Collectors.joining(","));
    }

    public static StringBuilder indent(SppService self, StringBuilder java, int spaces) {
        for (int i = 0; i < spaces; i++) {
            java.append(' ');
        }
        return java;
    }

    public static String getTransactionResourceIdLiteral(SppService self) {
        if (self.localServiceProvider != null)
            return self.localServiceProvider.getTransactionResourceIdLiteral();
        if (self.scopeItem != null && self.scopeItem.getResourceId() != null && !self.scopeItem.getResourceId().isBlank()) {
            return self.scopeItem.getResourceId();
        }
        List<QuantumServiceAttribute> attributes = self.getQuantumServiceAttributes();
        if (!attributes.isEmpty()) {
            return attributes.get(0).getGroupId();
        }
        List<String> assignedResources = self.collectAssignedResourceIds();
        if (!assignedResources.isEmpty()) {
            return String.join("+", assignedResources);
        }
        List<SppLocalVar> localVars = self.serviceBody.getSppLocalVarList();
        if (!localVars.isEmpty()) {
            return localVars.get(0).getType().getName();
        }
        return self.getFuncName();
    }
}
