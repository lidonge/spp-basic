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

    /**
     * A statement of a direct transaction; {@code after} runs once it committed (the participants keep their state on rollback).
     */
    record DirectStep(String service, String resource, String statement, String after, String start) {
    }

    record DirectTransaction(List<DirectStep> steps, String start) {
    }

    record DirectIf(String condition, String start, List<Object> then, List<Object> otherwise) {
    }

    record DirectCall(String statement, String start) {
    }

    record DirectCheck(String condition, String start) {
    }

    record DirectBlock(String label, List<Object> steps) {
    }

    record StraightIf(String condition, List<Object> then, List<Object> otherwise) {
    }

    record StraightWrite(String argument, String entity, String tableClass, String service, String resource) {
    }

    record StraightCalc(String field, String simple, String arguments, String service, String resource) {
    }

    record StraightRead(String variable, String tableClass, boolean forUpdate, String service, String resource) {
    }

    static final class StraightPlan {

        final List<Object> steps = new ArrayList<>();

        // handler field -> Simple class
        final Map<String, String> serviceFields = new LinkedHashMap<>();

        // scenario variable -> entity
        final Map<String, String> locked = new LinkedHashMap<>();

        final List<String> writeFields = new ArrayList<>();

        final List<String> writeArguments = new ArrayList<>();
    }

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
        self.straightMembers.setLength(0);
        self.straightSequence = 0;
        var direct = TxEmit.directPlan(self);
        if (direct != null)
            TxEmit.appendDirectBody(self, java, direct);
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
        String site = self.getDomainName() + "." + self.getFuncName() + ":" + call.getInvocationOrdinal();
        var keys = call.getBoundReadKeys();
        var invocation = new StringBuilder("com.servpp.service.runtime.DomainServiceRouter.atCallSite(\"").append(site).append("\", () -> { ");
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
        return invocation.append("})").toString();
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
            var straight = TxEmit.straightPlan(self, failureBlock.getTransaction());
            if (straight != null)
                TxEmit.appendStraightTransaction(self, java, failureBlock.getTransaction(), straight, indent + 4);
            else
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

    /**
     * Generated members of the scenario class for its straight-line transactions (empty when there are none).
     */
    public static String getStraightScenarioMembers(SppService self) {
        if (self.declaringDomain == null || !self.declaringDomain.getRuleBlock().isStraightScenarioPath())
            return "";
        TxEmit.getScenarioBodyJava(self);
        return self.straightMembers.toString();
    }

    /**
     * The business body of an atomic calculate without trace, role binding or entry checks, for straight-line callers.
     */
    public static String getStraightCalculateMethod(SppService self) {
        if (self.declaringDomain == null || !self.declaringDomain.getRuleBlock().isStraightScenarioPath())
            return "";
        if (!TxEmit.straightCalculable(self))
            return TxEmit.getDirectQuantumMethod(self);
        var m = new StringBuilder();
        m.append("    public void $sppStraight(").append(self.getParameterSignatureJava()).append(") {\n");
        String scopeStart = RoleEmit.getArrayRetirementScopeStart(self);
        if (!scopeStart.isEmpty())
            m.append(scopeStart).append('\n');
        for (var statement : self.getPhysicalJavaStatements()) m.append("        ").append(statement.getJavaStatement()).append('\n');
        String retirement = RoleEmit.getArrayRetirementStatement(self);
        if (!retirement.isBlank())
            m.append(retirement).append('\n');
        String scopeEnd = RoleEmit.getArrayRetirementScopeEnd(self);
        if (!scopeEnd.isEmpty())
            m.append(scopeEnd).append('\n');
        return m.append("    }\n").toString() + TxEmit.getDirectQuantumMethod(self);
    }

    public static boolean plainStraightScope(SppService self) {
        var scope = self.scopeItem;
        if (scope == null)
            return true;
        return scope.getPersistenceRules().isEmpty() && scope.getPersistenceVersions().isEmpty() && scope.getObjectSnapshotRules().isEmpty() && scope.getBusinessNumbers().isEmpty() && scope.getIdempotencyKeyPaths().isEmpty() && scope.getTccReservationRules().isEmpty() && scope.getCompensationServiceNames().isEmpty() && scope.getRemoteCompensationServiceNames().isEmpty() && scope.getRecordValues().isEmpty() && scope.getPendingRepositoryQueries().isEmpty() && !scope.isBusinessManagedIdempotency() && scope.isLocal() && !scope.isAsync() && (scope.getTransactionType() == null || scope.getTransactionType() == IConstance.TransactionType.db || scope.getTransactionType() == IConstance.TransactionType.at) && self.technicalBindings.isEmpty() && self.localServiceProvider == null;
    }

    public static boolean straightCalculable(SppService self) {
        boolean result = TxEmit.straightCalculable0(self);
        if (!result && SppService.STRAIGHT_DEBUG)
            System.err.println("straight: calculate " + self.getFuncName() + " not calculable: type=" + self.serviceType + " impl=" + self.hasBusinessImplementation() + " plain=" + TxEmit.plainStraightScope(self) + " hydrationFree=" + TxEmit.scopeItemHydrationFree(self) + " pushdown=" + self.hasPushdownDeclaration() + " quantum=" + self.isDeclaredQuantumService() + " hydr=[" + RoleEmit.getRoleHydrationStatement(self) + "] persist=[" + RepoEmit.getPersistenceCompletionStatement(self) + "] bind=" + self.roleBindings.size());
        return result;
    }

    public static boolean straightCalculable0(SppService self) {
        if (self.serviceType != IConstance.ServiceType.calculate && !(self.serviceType == IConstance.ServiceType.check && TxEmit.directDomain(self)) || self.getType() != IConstance.CompilationUnitType.atomicservice || !self.hasBusinessImplementation() || !TxEmit.plainStraightScope(self) || !TxEmit.scopeItemHydrationFree(self) || self.hasPushdownDeclaration() || self.isDeclaredQuantumService() || !self.getQuantumServiceAttributes().isEmpty())
            return false;
        if (!QuantumEmit.getQuantumExecutionRequirementStatement(self).isBlank() || !QuantumEmit.getHostedPushInvocationStatement(self).isBlank() || !QuantumEmit.getPushdownBudgetStatement(self).isBlank() || !RepoEmit.getBusinessNumberAssignmentStatement(self).isBlank() || !RepoEmit.getPersistencePreparationStatement(self).isBlank() || !RoleEmit.getLocalServiceBindingStatement(self).isBlank() || !QuantumEmit.getPushdownTransferCompletion(self).isBlank() || !RepoEmit.getDefaultPersistenceStatement(self).isBlank() || !RoleEmit.getRoleHydrationStatement(self).isBlank() || !RepoEmit.getPersistenceCompletionStatement(self).isBlank() || !TxEmit.getDirectScheduleStatement(self).isBlank())
            return false;
        // The generic body binds the role performers of the domain after the business code; skipping it is only
        // sound when no role or performer type of a binding can be reached from the parameters.
        var reachable = new java.util.HashSet<String>();
        for (var parameter : self.serviceBody.getSppLocalVarList()) TxEmit.collectStraightTypes(parameter.getType(), reachable);
        for (var mapper : self.roleBindings) {
            // ResultInfo is driven by ScenarioResults
            if (mapper.getRole() != null && mapper.getRole().isSystemBuiltin())
                continue;
            if (mapper.getRole() != null && reachable.contains(mapper.getRole().getName()))
                return false;
            for (var performer : mapper.getEntities()) if (reachable.contains(performer.getName()))
                return false;
        }
        return true;
    }

    public static boolean scopeItemHydrationFree(SppService self) {
        return self.scopeItem == null || self.scopeItem.getRepositoryHydrationRules().isEmpty();
    }

    public static void collectStraightTypes(SppCompilationUnit type, java.util.Set<String> into) {
        if (type == null || !into.add(type.getName()))
            return;
        if (type instanceof SppClass cls)
            for (var field : cls.getSppFieldList()) TxEmit.collectStraightTypes(field.getType(), into);
    }

    public static StraightPlan straightPlan(SppService self, TransactionBlock block) {
        if (SppService.STRAIGHT_DEBUG)
            System.err.println("straight: " + self.getFuncName() + " plan? domain=" + (self.declaringDomain != null) + " straight=" + (self.declaringDomain != null && self.declaringDomain.getRuleBlock().isStraightScenarioPath()) + " scenario=" + (self instanceof SppScenario) + " mode=" + block.getDeclaredMode() + " prop=" + block.getPropagation() + " parallel=" + block.isParallelOrdinaryUpdates());
        if (self.declaringDomain == null || !self.declaringDomain.getRuleBlock().isStraightScenarioPath() || !(self instanceof SppScenario) || !"LOCAL".equals(block.getDeclaredMode()) || !"REQUIRED".equals(block.getPropagation()) || block.isParallelOrdinaryUpdates())
            return null;
        var plan = new StraightPlan();
        if (SppService.STRAIGHT_DEBUG)
            System.err.println("straight: " + self.getFuncName() + " considering transaction");
        var steps = TxEmit.straightSteps(self, self.transactionStatementsInSourceOrder(block), plan);
        if (SppService.STRAIGHT_DEBUG)
            System.err.println("straight: " + self.getFuncName() + " steps=" + (steps == null ? "rejected" : steps.size()) + " writes=" + plan.writeFields);
        if (steps == null || steps.isEmpty() || plan.writeFields.isEmpty())
            return null;
        plan.steps.addAll(steps);
        for (var argument : plan.writeArguments) if (plan.locked.containsKey(argument))
            return null;
        // Every locked table is also written here, so one data source (that of the writes) serves the transaction.
        var writtenTables = new java.util.HashSet<String>();
        TxEmit.collectStraightWrites(self, plan.steps, writtenTables);
        for (var table : plan.locked.values()) if (!writtenTables.contains(table))
            return null;
        return plan;
    }

    public static void collectStraightWrites(SppService self, List<Object> steps, java.util.Set<String> into) {
        for (var step : steps) {
            if (step instanceof StraightWrite write)
                into.add(write.entity());
            else if (step instanceof StraightIf cond) {
                TxEmit.collectStraightWrites(self, cond.then(), into);
                TxEmit.collectStraightWrites(self, cond.otherwise(), into);
            }
        }
    }

    public static List<IServiceBodyStatement> straightFlatten(SppService self, List<IServiceBodyStatement> statements) {
        if (statements == null)
            return List.of();
        var flat = new ArrayList<IServiceBodyStatement>();
        for (var statement : statements) {
            if (statement instanceof ExecuteBlock group && !(statement instanceof ConditionalBlock) && !(statement instanceof TransactionFailureBlock) && "Serial".equals(group.getUpperType()))
                flat.addAll(TxEmit.straightFlatten(self, group.getExecuteCallList()));
            else
                flat.add(statement);
        }
        return flat;
    }

    public static List<Object> straightSteps(SppService self, List<IServiceBodyStatement> statements, StraightPlan plan) {
        var steps = new ArrayList<Object>();
        for (var statement : TxEmit.straightFlatten(self, statements)) {
            if (statement instanceof SppServiceCall call) {
                var step = TxEmit.straightCall(self, call, plan);
                if (step == null)
                    return null;
                steps.add(step);
            } else if (statement instanceof ConditionalBlock conditional) {
                var then = TxEmit.straightSteps(self, conditional.getThenStatements(), plan);
                var otherwise = TxEmit.straightSteps(self, conditional.getElseStatements(), plan);
                if (then == null || otherwise == null)
                    return null;
                String condition = new com.servpp.lang.models.app.expr.NumericJavaRenderer(self).condition(conditional.getCondition());
                steps.add(new StraightIf(SppSourcePosition.condition(self.sourceOf(conditional), condition), then, otherwise));
            } else
                return null;
        }
        return steps;
    }

    public static Object straightCall(SppService self, SppServiceCall call, StraightPlan plan) {
        Object step = TxEmit.straightCall0(self, call, plan);
        if (step == null && SppService.STRAIGHT_DEBUG)
            System.err.println("straight: " + self.getFuncName() + " rejects call " + (call.getCallee() == null ? "?" : call.getCallee().getFuncName()));
        return step;
    }

    public static Object straightCall0(SppService self, SppServiceCall call, StraightPlan plan) {
        var callee = call.getCallee();
        if (callee == null || TxEmit.isCheckCall(self, call) || call.getResultTarget() != null || call.getGuardStatements() != null && !call.getGuardStatements().isEmpty() || !call.getBoundReadKeys().isEmpty() || !call.getUniquePredicatePaths().isEmpty() || !call.getSharedPlayerBindings().isEmpty() || !call.getQuantumBounds().isEmpty() || callee.getType() != IConstance.CompilationUnitType.atomicservice || callee.getLocalServiceProvider() != null || callee.isDeclaredQuantumService() || !callee.getQuantumServiceAttributes().isEmpty() || !java.util.Objects.equals(callee.getDomainName(), self.getDomainName()) || !callee.getTechnicalBindings().isEmpty())
            return null;
        String field = callee.getFuncName(), simple = "Simple" + callee.getName();
        String service = callee.getDomainName() + "." + callee.getFuncName(), resource = callee.getTransactionResourceIdLiteral();
        var parameters = call.getSppParameterList();
        switch(callee.getServiceType()) {
            case calculate ->
                {
                    if (!callee.straightCalculable())
                        return null;
                    plan.serviceFields.put(field, simple);
                    return new StraightCalc(field, simple, TxEmit.joinScenarioArguments(self, call), service, resource);
                }
            case query ->
                {
                    var scope = callee.getScopeItem();
                    if (scope == null || callee.hasBusinessImplementation() || parameters.size() != 1 || parameters.get(0).getArrayDimension() != 0 || scope.getRepositoryHydrationRules().size() != 1 || !scope.getPersistenceRules().isEmpty() || !scope.getObjectSnapshotRules().isEmpty() || !scope.getBusinessNumbers().isEmpty() || !scope.getIdempotencyKeyPaths().isEmpty() || scope.getRecordValues().size() > 0 || !scope.getPendingRepositoryQueries().isEmpty())
                        return null;
                    var rule = scope.getRepositoryHydrationRules().get(0);
                    var table = self.declaringDomain.getStraightTables().get(rule.getObjectType());
                    if (table == null || rule.queryForm() || !rule.keyRewrites().isEmpty() || rule.limit() != 0 || !callee.repositoryResultProjections.isEmpty() || !parameters.get(0).getType().getName().equals(rule.getObjectType()))
                        return null;
                    var ids = new java.util.HashSet<String>();
                    for (var key : rule.keyTargets()) {
                        if (key.argumentIndex() != 0 || key.op() != com.servpp.lang.models.app.RepositoryHydrationRule.Op.EQ || key.tuple() || !key.getObjectType().equals(rule.getObjectType()) || !key.objectPath().equals(key.repositoryObjectPath()) || !callee.blankKeyArgument(key).isEmpty())
                            return null;
                        ids.add(key.getObjectIdPath());
                    }
                    if (!ids.equals(new java.util.HashSet<>(table.keyFields())))
                        return null;
                    String variable = parameters.get(0).getNameCall();
                    if (!variable.matches("[A-Za-z_][A-Za-z0-9_]*"))
                        return null;
                    plan.serviceFields.put(field, simple);
                    plan.locked.put(variable, rule.getObjectType());
                    return new StraightRead(variable, table.className(), scope.isRepositoryReadLocked(), service, resource);
                }
            case update ->
                {
                    var scope = callee.getScopeItem();
                    if (scope == null || !TxEmit.preparedOrdinaryUpdate(self, call) || parameters.size() != 1 || parameters.get(0).getArrayDimension() != 0 || scope.getPersistenceRules().size() != 1 || !scope.getPersistenceVersions().isEmpty() || !scope.getRepositoryHydrationRules().isEmpty() || !scope.getObjectSnapshotRules().isEmpty() || !scope.getBusinessNumbers().isEmpty() || !scope.getIdempotencyKeyPaths().isEmpty() || !scope.getTccReservationRules().isEmpty() || !scope.getRecordValues().isEmpty() || !callee.persistenceProjections.isEmpty())
                        return null;
                    var rule = scope.getPersistenceRules().get(0);
                    var table = self.declaringDomain.getStraightTables().get(rule.objectType());
                    if (table == null || !"upsert".equals(rule.operation()) || rule.argumentIndex() != 0 || !parameters.get(0).getType().getName().equals(rule.objectType()))
                        return null;
                    var ids = new java.util.HashSet<String>();
                    for (var key : rule.keys()) {
                        if (key.argumentIndex() != 0 || !key.getObjectType().equals(rule.objectType()))
                            return null;
                        ids.add(key.getObjectIdPath());
                        if (callee.blankKeyLiteral(rule.objectType(), key.getObjectIdPath()) != null)
                            return null;
                    }
                    if (!ids.equals(new java.util.HashSet<>(table.keyFields())))
                        return null;
                    plan.serviceFields.put(field, simple);
                    plan.writeFields.add(field);
                    String argument = parameters.get(0).getNameCall();
                    plan.writeArguments.add(argument);
                    return new StraightWrite(argument, rule.objectType(), table.className(), service, resource);
                }
            default ->
                {
                    return null;
                }
        }
    }

    public static void appendStraightTransaction(SppService self, StringBuilder java, TransactionBlock block, StraightPlan plan, int indent) {
        int id = self.straightSequence++;
        // Members: the service/data-source check and the transaction opener of this block.
        var checks = new StringBuilder();
        for (var entry : plan.serviceFields.entrySet()) {
            String field = entry.getKey(), type = entry.getValue();
            self.straightMembers.append("    private volatile Object $sw").append(id).append('_').append(field).append(";\n");
            self.straightMembers.append("    private ").append(type).append(" $sp").append(id).append('_').append(field).append(";\n");
            self.straightMembers.append("    private ").append(type).append(" $sp").append(id).append('_').append(field).append("() {\n");
            self.straightMembers.append("        Object wrapper = ").append(field).append(";\n");
            self.straightMembers.append("        if (wrapper == $sw").append(id).append('_').append(field).append(") return $sp").append(id).append('_').append(field).append(";\n");
            self.straightMembers.append("        Object plain = com.servpp.service.straight.StraightTx.plain(wrapper);\n");
            self.straightMembers.append("        $sp").append(id).append('_').append(field).append(" = plain instanceof ").append(type).append(" simple ? simple : null;\n");
            self.straightMembers.append("        $sw").append(id).append('_').append(field).append(" = wrapper;\n");
            self.straightMembers.append("        return $sp").append(id).append('_').append(field).append(";\n    }\n");
            checks.append(checks.length() == 0 ? "" : " || ").append("$sp").append(id).append('_').append(field).append("() == null");
        }
        self.straightMembers.append("    private volatile javax.sql.DataSource $straightDs").append(id).append(";\n");
        self.straightMembers.append("    private com.servpp.service.straight.StraightTx $straightTx").append(id).append("() {\n");
        self.straightMembers.append("        if (").append(checks).append(") return null;\n");
        self.straightMembers.append("        javax.sql.DataSource ds = $straightDs").append(id).append(";\n");
        self.straightMembers.append("        if (ds == null) {\n            try {\n                Object resource = null;\n");
        for (var write : plan.writeFields) {
            self.straightMembers.append("                { Object r = com.servpp.service.repository.RepositoryWriteRuleProvider.transactionResource(").append(write).append("); if (!(r instanceof javax.sql.DataSource) || resource != null && resource != r) return null; resource = r; }\n");
        }
        self.straightMembers.append("                ds = (javax.sql.DataSource) resource;\n");
        self.straightMembers.append("            } catch (IllegalStateException unavailable) { return null; }\n");
        self.straightMembers.append("            $straightDs").append(id).append(" = ds;\n        }\n");
        self.straightMembers.append("        try { return com.servpp.service.straight.StraightTx.begin(ds); }\n");
        self.straightMembers.append("        catch (java.sql.SQLException failure) { throw new IllegalStateException(failure.getMessage(), failure); }\n    }\n");
        TxEmit.indent(self, java, indent).append("com.servpp.service.straight.StraightTx $tx").append(id).append(" = $straightTx").append(id).append("();\n");
        TxEmit.indent(self, java, indent).append("if ($tx").append(id).append(" != null) {\n");
        int in = indent + 4;
        String tx = "$tx" + id;
        for (var entry : plan.locked.entrySet()) {
            var table = self.declaringDomain.getStraightTables().get(entry.getValue());
            TxEmit.indent(self, java, in).append(TxEmit.modelType(self, entry.getValue())).append(" $before").append(id).append('_').append(entry.getKey()).append(" = ").append(table.className()).append(".copy(").append(entry.getKey()).append(");\n");
        }
        TxEmit.indent(self, java, in).append("String $svc").append(id).append(" = \"\", $res").append(id).append(" = \"\";\n");
        TxEmit.indent(self, java, in).append("try {\n");
        TxEmit.appendStraightSteps(self, java, plan.steps, in + 4, id);
        TxEmit.indent(self, java, in + 4).append("$svc").append(id).append(" = \"").append(self.getDeploymentServiceName()).append("\";\n");
        TxEmit.indent(self, java, in + 4).append(tx).append(".commit();\n");
        TxEmit.indent(self, java, in).append("} catch (RuntimeException | Error $failure) {\n");
        TxEmit.appendStraightFailure(self, java, plan, in + 4, id, "$failure");
        TxEmit.indent(self, java, in + 4).append("throw $failure;\n");
        TxEmit.indent(self, java, in).append("} catch (java.sql.SQLException $failure) {\n");
        TxEmit.indent(self, java, in + 4).append("var $wrapped = new IllegalStateException($failure.getMessage(), $failure);\n");
        TxEmit.appendStraightFailure(self, java, plan, in + 4, id, "$wrapped");
        TxEmit.indent(self, java, in + 4).append("throw $wrapped;\n");
        TxEmit.indent(self, java, in).append("} finally {\n");
        TxEmit.indent(self, java, in + 4).append(tx).append(".close();\n");
        TxEmit.indent(self, java, in).append("}\n");
        TxEmit.indent(self, java, indent).append("} else {\n");
        TxEmit.appendTransactionGroup(self, java, block, indent + 4, true);
        TxEmit.indent(self, java, indent).append("}\n");
    }

    public static String modelType(SppService self, String entity) {
        return self.getBasePackage() + "." + self.getDomainName() + ".model." + entity;
    }

    public static void appendStraightFailure(SppService self, StringBuilder java, StraightPlan plan, int indent, int id, String failure) {
        TxEmit.indent(self, java, indent).append("$tx").append(id).append(".failed(").append(failure).append(", $svc").append(id).append(", $res").append(id).append(");\n");
        for (var entry : plan.locked.entrySet()) TxEmit.indent(self, java, indent).append(self.declaringDomain.getStraightTables().get(entry.getValue()).className()).append(".restore(").append(entry.getKey()).append(", $before").append(id).append('_').append(entry.getKey()).append(");\n");
    }

    public static void appendStraightSteps(SppService self, StringBuilder java, List<Object> steps, int indent, int id) {
        for (var step : steps) {
            if (step instanceof StraightRead read) {
                TxEmit.indent(self, java, indent).append("$svc").append(id).append(" = \"").append(read.service()).append("\"; $res").append(id).append(" = \"").append(read.resource()).append("\";\n");
                TxEmit.indent(self, java, indent).append(read.tableClass()).append(".read($tx").append(id).append(", ").append(read.variable()).append(", ").append(read.forUpdate()).append(");\n");
            } else if (step instanceof StraightCalc calc) {
                TxEmit.indent(self, java, indent).append("$svc").append(id).append(" = \"").append(calc.service()).append("\"; $res").append(id).append(" = \"").append(calc.resource()).append("\";\n");
                TxEmit.indent(self, java, indent).append("$sp").append(id).append('_').append(calc.field()).append("().$sppStraight(").append(calc.arguments()).append(");\n");
            } else if (step instanceof StraightWrite write) {
                TxEmit.indent(self, java, indent).append("$svc").append(id).append(" = \"").append(write.service()).append("\"; $res").append(id).append(" = \"").append(write.resource()).append("\";\n");
                TxEmit.indent(self, java, indent).append(write.tableClass()).append(".save($tx").append(id).append(", ").append(write.argument()).append(");\n");
            } else if (step instanceof StraightIf cond) {
                TxEmit.indent(self, java, indent).append("if (").append(cond.condition()).append(") {\n");
                TxEmit.appendStraightSteps(self, java, cond.then(), indent + 4, id);
                TxEmit.indent(self, java, indent).append("}");
                if (!cond.otherwise().isEmpty()) {
                    java.append(" else {\n");
                    TxEmit.appendStraightSteps(self, java, cond.otherwise(), indent + 4, id);
                    TxEmit.indent(self, java, indent).append("}");
                }
                java.append("\n");
            }
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    public static boolean directDomain(SppService self) {
        return self.declaringDomain != null && self.declaringDomain.getRuleBlock().isDirectScenarioPath();
    }

    /**
     * The direct plan of this scenario, or null when it keeps only the generic body.
     */
    public static DirectPlan directPlan(SppService self) {
        if (!TxEmit.directDomain(self) || !(self instanceof SppScenario scene) || scene.isUsesSystemResult() || !self.technicalBindings.isEmpty() || self.serviceBody == null || self.serviceBody.getSppServiceCallList() == null)
            return null;
        for (var participant : self.serviceBody.getSppLocalVarList()) if (participant.getArrayDimension() != 0 || !participant.getName().matches("[A-Za-z_][A-Za-z0-9_]*"))
            return null;
        var plan = new DirectPlan();
        var steps = TxEmit.directSteps(self, self.serviceBody.getSppServiceCallList(), plan);
        if (SppService.STRAIGHT_DEBUG)
            System.err.println("direct: " + self.getFuncName() + (steps == null ? " not direct" : " direct"));
        if (steps == null)
            return null;
        self.directPlanSteps = steps;
        return plan;
    }

    public static List<Object> directSteps(SppService self, List<IServiceBodyStatement> statements, DirectPlan plan) {
        var steps = new ArrayList<Object>();
        if (statements == null)
            return steps;
        for (var statement : TxEmit.readyQuantumFirst(self, statements)) {
            if (statement instanceof SppServiceCall call) {
                Object step = TxEmit.isCheckCall(self, call) ? TxEmit.directCheck(self, call, plan) : TxEmit.directCall(self, call, plan);
                if (step == null && SppService.STRAIGHT_DEBUG)
                    System.err.println("direct: " + self.getFuncName() + " rejects " + (call.getCallee() == null ? "?" : call.getCallee().getFuncName()));
                if (step == null)
                    return null;
                if (step instanceof DirectCall plain) {
                    SppSourcePosition at = self.sourceOf(call);
                    step = new DirectCall(plain.statement(), at == null ? null : at.start());
                }
                steps.add(step);
            } else if (statement instanceof ConditionalBlock conditional) {
                var then = TxEmit.directSteps(self, conditional.getThenStatements(), plan);
                var otherwise = TxEmit.directSteps(self, conditional.getElseStatements(), plan);
                if (then == null || otherwise == null)
                    return null;
                String condition = new com.servpp.lang.models.app.expr.NumericJavaRenderer(self).condition(conditional.getCondition());
                SppSourcePosition position = self.sourceOf(conditional);
                steps.add(new DirectIf(SppSourcePosition.condition(position, condition), position == null ? null : position.start(), then, otherwise));
            } else if (statement instanceof TransactionBlock block) {
                var transaction = TxEmit.directTransaction(self, block, plan);
                if (transaction == null && SppService.STRAIGHT_DEBUG)
                    System.err.println("direct: " + self.getFuncName() + " rejects transaction");
                if (transaction == null)
                    return null;
                steps.add(transaction);
            } else if (statement instanceof ExecuteBlock group && !(statement instanceof TransactionFailureBlock) && "Serial".equals(group.getUpperType()) && group.getScenarioType() == IConstance.ScenarioType.serial) {
                var inner = TxEmit.directSteps(self, group.getExecuteCallList(), plan);
                if (inner == null)
                    return null;
                steps.add(new DirectBlock("$sppDirectBlock" + plan.labels++, inner));
            } else {
                if (SppService.STRAIGHT_DEBUG)
                    System.err.println("direct: " + self.getFuncName() + " rejects " + statement.getClass().getSimpleName());
                return null;
            }
        }
        return steps;
    }

    public static boolean directCallShape(SppService self, SppServiceCall call) {
        var callee = call.getCallee();
        return callee != null && call.getResultTarget() == null && call.getIdentityTarget() == null && (call.getGuardStatements() == null || call.getGuardStatements().isEmpty()) && call.getBoundReadKeys().isEmpty() && call.getUniquePredicatePaths().isEmpty() && call.getSharedPlayerBindings().isEmpty() && callee.getType() == IConstance.CompilationUnitType.atomicservice && callee.getTechnicalBindings().isEmpty() && !call.isBreaksTransaction() && call.getSppParameterList().stream().allMatch(p -> p.getArrayDimension() == 0 && p.getNameCall().matches("[A-Za-z_][A-Za-z0-9_]*"));
    }

    public static Object directCheck(SppService self, SppServiceCall call, DirectPlan plan) {
        var callee = call.getCallee();
        if (!TxEmit.directCallShape(self, call) || call.getGuardStatements() != null || TxEmit.insideDeclaredTransaction(self, call) || TxEmit.endsTransactionBlock(self, call) || callee.getLocalServiceProvider() != null || !java.util.Objects.equals(callee.getDomainName(), self.getDomainName()) || !callee.straightCalculable() || !call.getQuantumBounds().isEmpty())
            return null;
        plan.localFields.put(callee.getFuncName(), "Simple" + callee.getName());
        String invocation = "com.servpp.service.runtime.BusinessChecks.evaluate(() -> $direct_" + callee.getFuncName() + ".$sppStraight(" + TxEmit.joinScenarioArguments(self, call) + ")).passed()";
        SppSourcePosition position = self.sourceOf(call);
        return new DirectCheck(SppSourcePosition.condition(position, invocation, "check", callee.getFuncName()), position == null ? null : position.start());
    }

    public static Object directCall(SppService self, SppServiceCall call, DirectPlan plan) {
        var callee = call.getCallee();
        if (!TxEmit.directCallShape(self, call) || TxEmit.insideDeclaredTransaction(self, call) || !call.getQuantumBounds().isEmpty())
            return null;
        var parameters = call.getSppParameterList();
        if (callee.getLocalServiceProvider() == null) {
            if (!java.util.Objects.equals(callee.getDomainName(), self.getDomainName()))
                return null;
            if (callee.getServiceType() == IConstance.ServiceType.calculate) {
                if (!callee.straightCalculable())
                    return null;
                plan.localFields.put(callee.getFuncName(), "Simple" + callee.getName());
                return new DirectCall("$direct_" + callee.getFuncName() + ".$sppStraight(" + TxEmit.joinScenarioArguments(self, call) + ");", null);
            }
            if (callee.getServiceType() != IConstance.ServiceType.query || parameters.size() != 1)
                return null;
            var table = callee.directReadTable();
            if (table == null)
                return null;
            var quantum = TxEmit.directQuantumProperties(callee, table.entity());
            if (quantum == null)
                return null;
            if (!quantum.isEmpty())
                plan.quantum = true;
            plan.findFields.put(callee.getFuncName(), new String[] { table.entity(), String.join(",", quantum) });
            return new DirectCall(table.className() + ".find($tx, " + parameters.get(0).getNameCall() + (quantum.isEmpty() ? "" : ", $directStore") + "); com.servpp.service.trace.ExecutionTrace.directRead(\"" + table.entity() + "\", " + parameters.get(0).getNameCall() + ");", null);
        }
        // A query served by another domain of the deployment: the same facts travel to the provider and back.
        var provider = callee.getLocalServiceProvider();
        var binding = callee.getLocalServiceBinding();
        if (callee.getServiceType() != IConstance.ServiceType.query || parameters.size() != 1 || !TxEmit.directDelegate(self, callee) || provider.getServiceType() != IConstance.ServiceType.query || !provider.directDomain())
            return null;
        var table = provider.directReadTable();
        if (table == null)
            return null;
        var quantum = TxEmit.directQuantumProperties(provider, table.entity());
        if (quantum == null)
            return null;
        String variable = parameters.get(0).getNameCall(), view = "$direct" + plan.temporaries++;
        String copy = TxEmit.directCopy(self, callee, provider, 0, variable, view, binding.getParticipantFacts().get(0));
        if (copy == null)
            return null;
        if (!quantum.isEmpty())
            plan.quantum = true;
        plan.remoteFinds.put(binding.getTarget(), new String[] { table.entity(), String.join(",", quantum) });
        plan.delegates.add(callee.getFuncName());
        plan.roleChecks.add(variable + "|" + callee.getServiceBody().getSppLocalVarList().get(0).getType().getName());
        String[] parts = copy.split("\u0000", -1);
        // A test that fakes the provider serves the read itself; otherwise the typed read of the provider table runs.
        return new DirectCall("{\n" + TxEmit.providerModel(self, provider, 0) + " " + view + " = new " + TxEmit.providerModel(self, provider, 0) + "();\n" + parts[0] + "if (com.servpp.service.runtime.CrossDomainHook.intercepts(\"" + binding.getTarget() + "\")) {\n" + "com.servpp.service.runtime.ParticipantIdentity.confirm(" + view + ", com.servpp.service.runtime.ParticipantIdentity.isIdentified(" + variable + "));\n" + "{ Object[] $views = new Object[]{" + view + "}; com.servpp.service.repository.BlankReadKeys.project(com.servpp.service.repository.BlankReadKeys.capture(new Object[]{" + variable + "}), $views, () -> com.servpp.service.runtime.LocalDomainServices.serveFake(\"" + binding.getTarget() + "\", $views, true)); }\n} else {\n" + table.className() + ".find($tx, " + view + (quantum.isEmpty() ? "" : ", $directStore") + ");\n" + "com.servpp.service.trace.ExecutionTrace.directRead(\"" + table.entity() + "\", " + view + ");\n}\n" + parts[1] + "com.servpp.service.runtime.ParticipantIdentity.confirm(" + variable + ", com.servpp.service.runtime.ParticipantIdentity.isIdentified(" + view + "));\n}", null);
    }

    public static boolean directDelegate(SppService self, SppService callee) {
        var binding = callee.getLocalServiceBinding();
        var provider = callee.getLocalServiceProvider();
        if (binding == null || !binding.isRoleBinding() || provider == null || provider.getLocalServiceProvider() != null || provider.getType() != IConstance.CompilationUnitType.atomicservice || !provider.getTechnicalBindings().isEmpty() || !binding.getExistingCollections().isEmpty())
            return false;
        int count = callee.getServiceBody().getSppLocalVarList().size();
        if (provider.getServiceBody().getSppLocalVarList().size() != count)
            return false;
        for (int i = 0; i < count; i++) {
            var role = binding.getParticipantRoles().get(i);
            if (role == null || role.mapper() != null || role.performerView() || role.performerName() != null || !binding.getParticipantIdentities().getOrDefault(i, List.of()).isEmpty() || binding.getParticipantFacts().get(i) == null)
                return false;
            if (callee.getServiceBody().getSppLocalVarList().get(i).getArrayDimension() != 0 || provider.getServiceBody().getSppLocalVarList().get(i).getArrayDimension() != 0)
                return false;
        }
        return true;
    }

    public static String providerPackage(SppService self, SppService provider) {
        return self.getBasePackage() + "." + provider.getDeclaringDomain().getName();
    }

    public static String providerModel(SppService self, SppService provider, int index) {
        return TxEmit.providerPackage(self, provider) + ".model." + provider.getServiceBody().getSppLocalVarList().get(index).getType().getName();
    }

    /**
     * Copies of the listed facts between a participant and its view in the providing domain (JSON projection of the
     * generic path: same values, enums by their wire value), as "in \0 out"; null when a fact does not map one to one.
     */
    public static String directCopy(SppService self, SppService callee, SppService provider, int index, String participant, String view, List<String> facts) {
        if (!(callee.getServiceBody().getSppLocalVarList().get(index).getType() instanceof SppClass from) || !(provider.getServiceBody().getSppLocalVarList().get(index).getType() instanceof SppClass to))
            return null;
        var in = new StringBuilder();
        var out = new StringBuilder();
        for (String fact : facts) {
            var a = from.getField(fact);
            var b = to.getField(fact);
            if (a == null || b == null || a.getArrayDimension() != 0 || b.getArrayDimension() != 0 || !fact.matches("[a-z][A-Za-z0-9]*"))
                return null;
            String accessor = Character.toUpperCase(fact.charAt(0)) + fact.substring(1);
            if (a.getType() instanceof SppEnum x && b.getType() instanceof SppEnum y) {
                if (!TxEmit.directPlainEnum(x) || !TxEmit.directPlainEnum(y) || !TxEmit.directEnumValues(x).equals(TxEmit.directEnumValues(y)))
                    return null;
                String toEnum = TxEmit.providerPackage(self, provider) + ".model." + y.getName();
                String fromEnum = self.getBasePackage() + "." + self.getDomainName() + ".model." + x.getName();
                in.append("{ var $x = ").append(participant).append(".get").append(accessor).append("(); ").append(view).append(".set").append(accessor).append("($x == null ? null : ").append(toEnum).append(".fromValue($x.getValue())); }\n");
                out.append("{ var $x = ").append(view).append(".get").append(accessor).append("(); ").append(participant).append(".set").append(accessor).append("($x == null ? null : ").append(fromEnum).append(".fromValue($x.getValue())); }\n");
                continue;
            }
            if (a.getType() instanceof SppEnum || b.getType() instanceof SppEnum || !(a.getType() instanceof SppClass ta) || !(b.getType() instanceof SppClass tb) || !java.util.Objects.equals(TxEmit.directValueType(a), TxEmit.directValueType(b)) || TxEmit.directValueType(a) == null)
                return null;
            in.append(view).append(".set").append(accessor).append("(").append(participant).append(".get").append(accessor).append("());\n");
            out.append(participant).append(".set").append(accessor).append("(").append(view).append(".get").append(accessor).append("());\n");
        }
        return in + "\u0000" + out;
    }

    public static String directValueType(SppField field) {
        return switch(field.getJavaType()) {
            case "String", "java.lang.String" ->
                "String";
            case "long", "Long", "java.lang.Long" ->
                "Long";
            case "int", "Integer", "java.lang.Integer" ->
                "Integer";
            case "boolean", "Boolean", "java.lang.Boolean" ->
                "Boolean";
            case "java.time.LocalDate" ->
                "LocalDate";
            default ->
                null;
        };
    }

    public static boolean directPlainEnum(SppEnum type) {
        return type.getValueFields().isEmpty() && !type.preservesUnknownWireValues() && type.getItems().stream().allMatch(item -> item.getAliases().isEmpty());
    }

    public static List<String> directEnumValues(SppEnum type) {
        return type.getItems().stream().map(SppEnumItem::getWireValue).toList();
    }

    /**
     * The quantum facts a key read of {@code entity} hydrates (sorted), or null when they are not plain long positions.
     */
    public static List<String> directQuantumProperties(SppService service, String entity) {
        var unit = service.getServiceBody().getSppLocalVarList().get(0).getType();
        if (!(unit instanceof SppClass cls) || !cls.getName().equals(entity))
            return null;
        var result = new ArrayList<String>();
        for (var field : cls.getSppFieldList()) if (field.isQuantum()) {
            if (!"Long".equals(TxEmit.directValueType(field)))
                return null;
            result.add(field.getName());
        }
        java.util.Collections.sort(result);
        return result;
    }

    /**
     * The typed table a single-participant key read of this query service is served from on the direct path, or null.
     */
    public static com.servpp.lang.models.app.StraightTable directReadTable(SppService self) {
        var scope = self.scopeItem;
        var parameters = self.serviceBody.getSppLocalVarList();
        if (scope == null || self.hasBusinessImplementation() || parameters.size() != 1 || parameters.get(0).getArrayDimension() != 0 || scope.getRepositoryHydrationRules().size() != 1 || !scope.getPersistenceRules().isEmpty() || !scope.getObjectSnapshotRules().isEmpty() || !scope.getBusinessNumbers().isEmpty() || !scope.getIdempotencyKeyPaths().isEmpty() || !scope.getRecordValues().isEmpty() || !scope.getPendingRepositoryQueries().isEmpty() || scope.isRepositoryReadLocked() || !self.technicalBindings.isEmpty() || self.localServiceProvider != null)
            return null;
        var rule = scope.getRepositoryHydrationRules().get(0);
        var table = self.declaringDomain.getStraightTables().get(rule.getObjectType());
        if (table == null || rule.queryForm() || !rule.keyRewrites().isEmpty() || rule.limit() != 0 || !self.repositoryResultProjections.isEmpty() || !parameters.get(0).getType().getName().equals(rule.getObjectType()) || table.keyFields().size() != 1)
            return null;
        var ids = new java.util.HashSet<String>();
        for (var key : rule.keyTargets()) {
            if (key.argumentIndex() != 0 || key.op() != com.servpp.lang.models.app.RepositoryHydrationRule.Op.EQ || key.tuple() || !key.getObjectType().equals(rule.getObjectType()) || "@singleton".equals(key.getObjectIdPath()) || !key.objectPath().equals(key.repositoryObjectPath()) || !RepoEmit.blankKeyArgument(self, key).isEmpty())
                return null;
            ids.add(key.getObjectIdPath());
        }
        return ids.equals(new java.util.HashSet<>(table.keyFields())) ? table : null;
    }

    public static DirectTransaction directTransaction(SppService self, TransactionBlock block, DirectPlan plan) {
        if (!"LOCAL".equals(block.getDeclaredMode()) || !"REQUIRED".equals(block.getPropagation()) || block.isParallelOrdinaryUpdates())
            return null;
        var statements = self.transactionStatementsInSourceOrder(block);
        if (statements == null || statements.isEmpty() || TxEmit.containsChecks(self, statements))
            return null;
        var steps = new ArrayList<DirectStep>();
        int quantumCalls = 0;
        for (var statement : statements) {
            if (!(statement instanceof SppServiceCall call) || !TxEmit.directCallShape(self, call))
                return null;
            var callee = call.getCallee();
            String service = callee.getDomainName() + "." + callee.getFuncName(), resource = callee.getTransactionResourceIdLiteral();
            if (TxEmit.quantumUpdate(self, call)) {
                if (++quantumCalls > 1)
                    return null;
                var step = TxEmit.directQuantumCall(self, call, plan, service, resource);
                if (step == null)
                    return null;
                SppSourcePosition at = self.sourceOf(call);
                steps.add(new DirectStep(step.service(), step.resource(), step.statement(), step.after(), at == null ? null : at.start()));
                continue;
            }
            if (!call.getQuantumBounds().isEmpty())
                return null;
            var insert = TxEmit.directInsert(self, call, plan);
            if (insert == null)
                return null;
            SppSourcePosition at = self.sourceOf(call);
            steps.add(new DirectStep(service, resource, insert, "", at == null ? null : at.start()));
        }
        SppSourcePosition at = self.sourceOf(block);
        return new DirectTransaction(steps, at == null ? null : at.start());
    }

    public static String directInsert(SppService self, SppServiceCall call, DirectPlan plan) {
        var callee = call.getCallee();
        var scope = callee.getScopeItem();
        var parameters = call.getSppParameterList();
        if (scope == null || callee.getLocalServiceProvider() != null || !TxEmit.preparedOrdinaryUpdate(self, call) || !java.util.Objects.equals(callee.getDomainName(), self.getDomainName()) || parameters.size() != 1 || scope.getPersistenceRules().size() != 1 || !scope.getPersistenceVersions().isEmpty() || !scope.getRepositoryHydrationRules().isEmpty() || !scope.getObjectSnapshotRules().isEmpty() || !scope.getBusinessNumbers().isEmpty() || !scope.getIdempotencyKeyPaths().isEmpty() || !scope.getTccReservationRules().isEmpty() || !scope.getRecordValues().isEmpty() || !callee.persistenceProjections.isEmpty())
            return null;
        var rule = scope.getPersistenceRules().get(0);
        var table = self.declaringDomain.getStraightTables().get(rule.objectType());
        if (table == null || !"insert".equals(rule.operation()) || rule.argumentIndex() != 0 || !parameters.get(0).getType().getName().equals(rule.objectType()))
            return null;
        var ids = new java.util.HashSet<String>();
        for (var key : rule.keys()) {
            if (key.argumentIndex() != 0 || !key.getObjectType().equals(rule.objectType()) || callee.blankKeyLiteral(rule.objectType(), key.getObjectIdPath()) != null)
                return null;
            ids.add(key.getObjectIdPath());
        }
        if (!ids.equals(new java.util.HashSet<>(table.keyFields())))
            return null;
        var quantum = TxEmit.directQuantumProperties(callee, rule.objectType());
        if (quantum == null || !quantum.isEmpty())
            return null;
        plan.writeFields.put(callee.getFuncName(), rule.objectType());
        return table.className() + ".insert($tx, " + parameters.get(0).getNameCall() + ");";
    }

    public static DirectStep directQuantumCall(SppService self, SppServiceCall call, DirectPlan plan, String service, String resource) {
        var callee = call.getCallee();
        var provider = callee.getLocalServiceProvider();
        if (provider == null || !TxEmit.directDelegate(self, callee) || !provider.directDomain() || provider.getDirectQuantumMethod().isEmpty())
            return null;
        var binding = callee.getLocalServiceBinding();
        var parameters = call.getSppParameterList();
        var prepare = new StringBuilder();
        var back = new StringBuilder();
        var arguments = new StringBuilder();
        String[] views = new String[parameters.size()];
        for (int i = 0; i < parameters.size(); i++) {
            String variable = parameters.get(i).getNameCall();
            views[i] = "$direct" + plan.temporaries++;
            String copy = TxEmit.directCopy(self, callee, provider, i, variable, views[i], binding.getParticipantFacts().get(i));
            if (copy == null)
                return null;
            String[] parts = copy.split("\u0000", -1);
            prepare.append(TxEmit.providerModel(self, provider, i)).append(' ').append(views[i]).append(" = new ").append(TxEmit.providerModel(self, provider, i)).append("();\n").append(parts[0]);
            back.append(parts[1]);
            arguments.append(", ").append(views[i]);
            plan.roleChecks.add(variable + "|" + callee.getServiceBody().getSppLocalVarList().get(i).getType().getName());
        }
        var renderer = new com.servpp.lang.models.app.expr.NumericJavaRenderer(self);
        var bounds = new ArrayList<String>();
        for (var bound : call.getQuantumBounds()) {
            if (bound.perMemberMinimum || bound.perMemberMaximum || bound.participant == null)
                return null;
            int index = -1;
            for (int i = 0; i < parameters.size(); i++) if (parameters.get(i).getNameCall().equals(NameUtil.getNameCall(bound.participantPath)))
                index = i;
            if (index < 0 || !binding.getParticipantFacts().get(index).contains(bound.property) || !(bound.participant.getType() instanceof SppClass element) || element.getField(bound.property) == null || element.getField(bound.property).getNumericAdapter() != null)
                return null;
            var field = element.getField(bound.property);
            bounds.add("new com.servpp.service.straight.StraightQuantum.Bound(" + index + ", \"" + bound.property + "\", " + renderer.boundEndpoint(bound.minimum, field) + ", " + renderer.boundEndpoint(bound.maximum, field) + ")");
        }
        plan.quantum = true;
        String simple = TxEmit.providerPackage(self, provider) + ".service.Simple" + provider.getName();
        plan.quantumProviders.put(binding.getTarget(), simple);
        plan.delegates.add(callee.getFuncName());
        String field = "$directQuantum_" + binding.getTarget().replace('.', '_');
        String statement = prepare + field + ".$sppDirect($tx.quantum($directStore, \"" + provider.getTransactionResourceIdLiteral() + "\"), new com.servpp.service.straight.StraightQuantum.Bound[]{" + String.join(", ", bounds) + "}" + arguments + ");";
        return new DirectStep(service, resource, statement, back.toString(), null);
    }

    /**
     * The quantum update of the direct path, in the providing service: lock and synchronise the positions in the
     * declared order (an absent position is opened at the value the participant holds), run the transfer body, record
     * every position with the bounds of the call site and settle them. Empty when the update does not qualify.
     */
    public static String getDirectQuantumMethod(SppService self) {
        if (!TxEmit.directDomain(self) || self.serviceType != IConstance.ServiceType.update || self.getType() != IConstance.CompilationUnitType.atomicservice || !self.hasBusinessImplementation() || self.localServiceProvider != null || !self.technicalBindings.isEmpty() || self.usesQuantumParticipantGraph() || self.usesBoundTransferEndpoints())
            return "";
        var attributes = self.getQuantumServiceAttributes();
        if (attributes.isEmpty() || self.javaStatements == null)
            return "";
        var participants = self.serviceBody.getSppLocalVarList();
        var seen = new java.util.HashSet<String>();
        for (var attribute : attributes) {
            if (attribute.getArgumentIndex() < 0 || attribute.getPropertyName().contains(".") || self.quantumEndpoints.get(attribute.getAttributeId()) != null || QuantumEmit.declaredQuantumAccountKey(self, attribute.getAttributeId()) != null || !seen.add(attribute.getArgumentIndex() + ":" + attribute.getPropertyName()))
                return "";
            var participant = participants.get(attribute.getArgumentIndex());
            if (participant.getArrayDimension() != 0 || participant.isParticipantCollection() || !(participant.getType() instanceof SppClass cls) || cls.getField(attribute.getPropertyName()) == null || !"Long".equals(TxEmit.directValueType(cls.getField(attribute.getPropertyName()))) || !attribute.getAttributeId().equals(cls.getName() + "." + attribute.getPropertyName()))
                return "";
            var table = self.declaringDomain.getStraightTables().get(cls.getName());
            if (table == null || table.keyFields().size() != 1)
                return "";
        }
        for (var statement : self.javaStatements) if (statement instanceof com.servpp.lang.models.app.expr.RequireStatement)
            return "";
        String body = new com.servpp.lang.models.app.expr.NumericJavaRenderer(self).directQuantumBody(self.javaStatements);
        if (body == null)
            return "";
        var m = new StringBuilder();
        m.append("    public void $sppDirect(com.servpp.service.straight.StraightQuantum $q, com.servpp.service.straight.StraightQuantum.Bound[] $bounds, ").append(self.getParameterSignatureJava()).append(") {\n");
        var ids = new LinkedHashMap<Integer, String>();
        for (var attribute : attributes) {
            int index = attribute.getArgumentIndex();
            String name = participants.get(index).getName();
            var table = self.declaringDomain.getStraightTables().get(participants.get(index).getType().getName());
            String key = table.keyFields().get(0);
            if (!ids.containsKey(index)) {
                ids.put(index, "$id" + index);
                m.append("        String $id").append(index).append(" = com.servpp.service.straight.StraightQuantum.objectId(").append(name).append(".get").append(Character.toUpperCase(key.charAt(0))).append(key.substring(1)).append("());\n");
            }
        }
        // Positions of one participant that follow each other in the declared order are locked in one statement.
        for (int from = 0; from < attributes.size(); ) {
            int index = attributes.get(from).getArgumentIndex(), to = from;
            while (to < attributes.size() && attributes.get(to).getArgumentIndex() == index) to++;
            String name = participants.get(index).getName();
            var group = attributes.subList(from, to);
            m.append("        { java.math.BigDecimal[] $v = $q.lock(new String[]{").append(group.stream().map(a -> "\"" + a.getAttributeId() + "\"").collect(Collectors.joining(", "))).append("}, ").append(ids.get(index)).append(", new java.math.BigDecimal[]{");
            for (int k = 0; k < group.size(); k++) {
                String accessor = Character.toUpperCase(group.get(k).getPropertyName().charAt(0)) + group.get(k).getPropertyName().substring(1);
                m.append(k == 0 ? "" : ", ").append(name).append(".get").append(accessor).append("() == null ? null : com.servpp.service.straight.StraightQuantum.decimal(").append(name).append(".get").append(accessor).append("())");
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
            m.append("        java.math.BigDecimal $before").append(i++).append(" = com.servpp.service.straight.StraightQuantum.decimal(").append(name).append(".get").append(accessor).append("());\n");
        }
        // A test that fakes this service supplies the transfers; the positions are still locked, recorded and settled.
        m.append("        if (com.servpp.service.runtime.CrossDomainHook.intercepts(\"").append(self.getDomainName() + "." + self.getFuncName()).append("\")) {\n");
        m.append("            com.servpp.service.runtime.LocalDomainServices.serveFake(\"").append(self.getDomainName() + "." + self.getFuncName()).append("\", new Object[]{").append(participants.stream().map(SppLocalVar::getName).collect(Collectors.joining(", "))).append("}, false);\n        } else {\n");
        String scopeStart = RoleEmit.getArrayRetirementScopeStart(self);
        if (!scopeStart.isEmpty())
            m.append(scopeStart).append('\n');
        m.append(body);
        String scopeEnd = RoleEmit.getArrayRetirementScopeEnd(self);
        if (!scopeEnd.isEmpty())
            m.append(scopeEnd).append('\n');
        m.append("        }\n");
        i = 0;
        for (var attribute : attributes) {
            String name = participants.get(attribute.getArgumentIndex()).getName();
            String accessor = Character.toUpperCase(attribute.getPropertyName().charAt(0)) + attribute.getPropertyName().substring(1);
            m.append("        $q.record(\"").append(attribute.getGroupId()).append("\", \"").append(attribute.getAttributeId()).append("\", ").append(ids.get(attribute.getArgumentIndex())).append(", $before").append(i++).append(", com.servpp.service.straight.StraightQuantum.decimal(").append(name).append(".get").append(accessor).append("()), com.servpp.service.straight.StraightQuantum.bound($bounds, ").append(attribute.getArgumentIndex()).append(", \"").append(attribute.getPropertyName()).append("\"));\n");
        }
        m.append("        $q.settle();\n    }\n");
        return m.toString();
    }

    /**
     * The direct body at the head of the scenario method: runs the scenario and returns, or falls through to the generic body.
     */
    public static void appendDirectBody(SppService self, StringBuilder java, DirectPlan plan) {
        TxEmit.appendDirectMembers(self, plan);
        java.append("        $sppDirect: {\n");
        java.append("            com.servpp.service.straight.StraightTx $tx = $directOpen(").append(self.serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getName).collect(Collectors.joining(", "))).append(");\n");
        java.append("            if ($tx == null) break $sppDirect;\n");
        java.append("            try {\n");
        TxEmit.appendDirectSteps(self, java, self.directPlanSteps, 16, "$sppDirectBody", plan);
        java.append("            } catch (java.sql.SQLException $failure) {\n");
        java.append("                throw new IllegalStateException($failure.getMessage(), $failure);\n");
        java.append("            } finally {\n                $tx.close();\n            }\n");
        java.append("            return;\n        }\n");
    }

    public static void appendDirectSteps(SppService self, StringBuilder java, List<Object> steps, int indent, String label, DirectPlan plan) {
        TxEmit.indent(self, java, indent).append(label).append(": {\n");
        TxEmit.appendDirectStatements(self, java, steps, indent + 4, label, plan);
        TxEmit.indent(self, java, indent).append("}\n");
    }

    public static void appendDirectStatements(SppService self, StringBuilder java, List<Object> steps, int indent, String label, DirectPlan plan) {
        for (var step : steps) {
            if (step instanceof DirectBlock block)
                TxEmit.appendDirectSteps(self, java, block.steps(), indent, block.label(), plan);
            else if (step instanceof DirectCheck check) {
                if (check.start() != null)
                    java.append(check.start());
                TxEmit.indent(self, java, indent).append("if (!(").append(check.condition()).append(")) {\n");
                TxEmit.indent(self, java, indent + 4).append("com.servpp.service.runtime.BusinessChecks.recordBlockFailure();\n");
                TxEmit.indent(self, java, indent + 4).append("break ").append(label).append(";\n");
                TxEmit.indent(self, java, indent).append("}\n");
                if (check.start() != null)
                    java.append(SppSourcePosition.END).append('\n');
            } else if (step instanceof DirectCall call) {
                if (call.start() != null)
                    java.append(call.start());
                for (String line : call.statement().split("\n")) TxEmit.indent(self, java, indent).append(line).append('\n');
                if (call.start() != null)
                    java.append(SppSourcePosition.END).append('\n');
            } else if (step instanceof DirectIf branch) {
                if (branch.start() != null)
                    java.append(branch.start());
                TxEmit.indent(self, java, indent).append("if (").append(branch.condition()).append(") {\n");
                TxEmit.appendDirectStatements(self, java, branch.then(), indent + 4, label, plan);
                TxEmit.indent(self, java, indent).append("}");
                if (!branch.otherwise().isEmpty()) {
                    java.append(" else {\n");
                    TxEmit.appendDirectStatements(self, java, branch.otherwise(), indent + 4, label, plan);
                    TxEmit.indent(self, java, indent).append("}");
                }
                java.append('\n');
                if (branch.start() != null)
                    java.append(SppSourcePosition.END).append('\n');
            } else if (step instanceof DirectTransaction transaction) {
                if (transaction.start() != null)
                    java.append(transaction.start());
                TxEmit.indent(self, java, indent).append("{\n");
                int in = indent + 4;
                TxEmit.indent(self, java, in).append("String $svc = \"\", $res = \"\";\n");
                TxEmit.indent(self, java, in).append("$tx.beginTransaction();\n");
                TxEmit.indent(self, java, in).append("try {\n");
                for (var s : transaction.steps()) {
                    TxEmit.indent(self, java, in + 4).append("$svc = \"").append(s.service()).append("\"; $res = \"").append(s.resource()).append("\";\n");
                    if (s.start() != null)
                        java.append(s.start());
                    for (String line : s.statement().split("\n")) TxEmit.indent(self, java, in + 4).append(line).append('\n');
                    if (s.start() != null)
                        java.append(SppSourcePosition.END).append('\n');
                }
                TxEmit.indent(self, java, in + 4).append("$svc = \"").append(self.getDeploymentServiceName()).append("\";\n");
                TxEmit.indent(self, java, in + 4).append("$tx.commit();\n");
                for (var s : transaction.steps()) for (String line : s.after().split("\n")) if (!line.isEmpty())
                    TxEmit.indent(self, java, in + 4).append(line).append('\n');
                TxEmit.indent(self, java, in).append("} catch (RuntimeException | Error $failure) {\n");
                TxEmit.indent(self, java, in + 4).append("$tx.failed($failure, $svc, $res);\n");
                TxEmit.indent(self, java, in + 4).append("throw $failure;\n");
                TxEmit.indent(self, java, in).append("} catch (java.sql.SQLException $failure) {\n");
                TxEmit.indent(self, java, in + 4).append("var $wrapped = new IllegalStateException($failure.getMessage(), $failure);\n");
                TxEmit.indent(self, java, in + 4).append("$tx.failed($wrapped, $svc, $res);\n");
                TxEmit.indent(self, java, in + 4).append("throw $wrapped;\n");
                TxEmit.indent(self, java, in).append("} finally {\n");
                TxEmit.indent(self, java, in + 4).append("$tx.endTransaction();\n");
                TxEmit.indent(self, java, in).append("}\n");
                TxEmit.indent(self, java, indent).append("}\n");
                if (transaction.start() != null)
                    java.append(SppSourcePosition.END).append('\n');
            }
        }
    }

    /**
     * Members of the scenario class for its direct body: plain services, data source and quantum store, resolved once.
     */
    public static void appendDirectMembers(SppService self, DirectPlan plan) {
        var m = self.straightMembers;
        String pkg = self.getBasePackage() + "." + self.getDomainName() + ".service.";
        var wrappers = new ArrayList<String>();
        wrappers.addAll(plan.localFields.keySet());
        for (var f : plan.findFields.keySet()) if (!wrappers.contains(f))
            wrappers.add(f);
        for (var f : plan.writeFields.keySet()) if (!wrappers.contains(f))
            wrappers.add(f);
        for (var f : plan.delegates) if (!wrappers.contains(f))
            wrappers.add(f);
        for (var entry : plan.localFields.entrySet()) m.append("    private ").append(pkg).append(entry.getValue()).append(" $direct_").append(entry.getKey()).append(";\n");
        for (var entry : plan.quantumProviders.entrySet()) m.append("    private ").append(entry.getValue()).append(" $directQuantum_").append(entry.getKey().replace('.', '_')).append(";\n");
        m.append("    private javax.sql.DataSource $directDs;\n");
        m.append("    private com.servpp.service.transaction.JdbcQuantumJournalStore $directStore;\n");
        m.append("    private volatile Object[] $directWrappers;\n");
        m.append("    private boolean $directUsable;\n");
        m.append("    private com.servpp.service.straight.StraightTx $directOpen(").append(self.getParameterSignatureJava()).append(") {\n");
        m.append("        Object[] wrappers = $directWrappers;\n");
        m.append("        if (wrappers == null");
        for (int i = 0; i < wrappers.size(); i++) m.append(" || wrappers[").append(i).append("] != ").append(wrappers.get(i));
        m.append(") wrappers = $directResolve();\n");
        m.append("        if (!$directUsable\n");
        m.append("                || com.servpp.service.transaction.DefaultTransactionManager.getInstance().isExecutingTransaction()");
        var remote = new java.util.LinkedHashSet<String>();
        remote.addAll(plan.remoteFinds.keySet());
        remote.addAll(plan.quantumProviders.keySet());
        for (var name : remote) m.append("\n                || com.servpp.service.runtime.DomainServiceRouter.isRemote(\"").append(name).append("\")");
        for (var check : plan.roleChecks) {
            String[] parts = check.split("\\|");
            m.append("\n                || com.servpp.service.runtime.RoleIdentityContext.performers(").append(parts[0]).append(", \"").append(parts[1]).append("\").isPresent()");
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
            m.append("        if (!(com.servpp.service.straight.StraightTx.plain(").append(entry.getKey()).append(") instanceof ").append(pkg).append(entry.getValue()).append(" s_").append(entry.getKey()).append(")) return false;\n");
            m.append("        $direct_").append(entry.getKey()).append(" = s_").append(entry.getKey()).append(";\n");
        }
        for (var f : plan.delegates) m.append("        if (com.servpp.service.straight.StraightTx.plain(").append(f).append(") == null) return false;\n");
        for (var entry : plan.findFields.entrySet()) {
            m.append("        if (com.servpp.service.straight.StraightTx.plain(").append(entry.getKey()).append(") == null) return false;\n");
            m.append("        repositories.add(new Object[]{com.servpp.service.repository.RepositoryHydratingServiceProxy.directRepository(").append(entry.getKey()).append("), \"").append(entry.getValue()[0]).append("\", \"").append(entry.getValue()[1]).append("\"});\n");
        }
        for (var entry : plan.remoteFinds.entrySet()) {
            m.append("        { Object p = container.getService(\"").append(entry.getKey()).append("\");\n");
            m.append("          if (p == null || com.servpp.service.straight.StraightTx.plain(p) == null) return false;\n");
            m.append("          repositories.add(new Object[]{com.servpp.service.repository.RepositoryHydratingServiceProxy.directRepository(p), \"").append(entry.getValue()[0]).append("\", \"").append(entry.getValue()[1]).append("\"}); }\n");
        }
        for (var entry : plan.quantumProviders.entrySet()) {
            m.append("        if (!(com.servpp.service.straight.StraightTx.plain(container.getService(\"").append(entry.getKey()).append("\")) instanceof ").append(entry.getValue()).append(" q_").append(entry.getKey().replace('.', '_')).append(")) return false;\n");
            m.append("        $directQuantum_").append(entry.getKey().replace('.', '_')).append(" = q_").append(entry.getKey().replace('.', '_')).append(";\n");
        }
        m.append("        for (Object[] r : repositories) {\n");
        m.append("            if (!(r[0] instanceof com.servpp.service.repository.JdbcObjectRepository j) || !j.directMapped((String) r[1])) return false;\n");
        m.append("            if (ds != null && ds != j.directDataSource()) return false;\n");
        m.append("            ds = j.directDataSource();\n        }\n");
        for (var f : plan.writeFields.keySet()) {
            m.append("        { Object r = com.servpp.service.repository.RepositoryWriteRuleProvider.transactionResource(").append(f).append("); if (!(r instanceof javax.sql.DataSource) || ds != null && ds != r) return false; ds = (javax.sql.DataSource) r; }\n");
        }
        m.append("        if (ds == null) return false;\n");
        if (plan.quantum) {
            m.append("        var store = com.servpp.service.straight.StraightQuantum.localStore(ds);\n");
            m.append("        if (store == null) return false;\n");
        } else
            m.append("        com.servpp.service.transaction.JdbcQuantumJournalStore store = null;\n");
        m.append("        for (Object[] r : repositories) {\n");
        m.append("            var j = (com.servpp.service.repository.JdbcObjectRepository) r[0];\n");
        m.append("            String quantum = (String) r[2];\n");
        m.append("            if (quantum.isEmpty() ? !j.directQuantumFree((String) r[1])\n");
        m.append("                    : j.directQuantumLedger((String) r[1], java.util.Set.of(quantum.split(\",\"))) != store) return false;\n");
        m.append("        }\n");
        m.append("        $directDs = ds; $directStore = store;\n        return true;\n    }\n");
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
