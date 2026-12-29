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
import java.util.HashSet;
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
        java.append("    @Override public void runScheduledServices(Object[] arguments) {\n");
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
                            var owner = actuals.get(resident.ownerIndex());
                            String key = "((" + owner.getServiceJavaType() + ") arguments[" + resident.ownerIndex() + "]).get" + NameUtil.firstToLowerCase(resident.key(), false) + "()";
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
            java.append("        com.servpp.service.runtime.ScheduledServices.invoke(\"").append(target.getDomainName()).append("\", \"").append(target.getFuncName()).append("\", ").append(handler).append(".class, new Object[]{").append(String.join(", ", values)).append("}, target -> target.").append(target.getFuncName()).append("(").append(String.join(", ", typed)).append("));\n");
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
        return scenarioBody(self);
    }

    static String scenarioBody(SppService self) {
        StringBuilder java = new StringBuilder();
        if (!self.technicalBindings.isEmpty())
            java.append("        $sppIntercept(new Object[]{").append(self.getParameterNamesJava())
                    .append("}, $sppSource -> { $sppScenarioBody(").append(self.getParameterNamesJava()).append("); return null; });\n    }\n\n")
                    .append("    private void $sppScenarioBody(").append(self.getParameterSignatureJava()).append(") {\n");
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
        return java.toString();
    }

    public static void appendScenarioBlock(SppService self, StringBuilder java, List<IServiceBodyStatement> statements, int indent) {
        String label = "$sppBlock" + self.scenarioBlockSequence++;
        self.scenarioBlocks.push(label);
        boolean outerRest = self.restHasTransfer;
        self.restHasTransfer = false;
        TxEmit.indent(self, java, indent).append(label).append(": {\n");
        try {
            appendSerialSteps(self, java, statements, indent);
        } finally {
            self.scenarioBlocks.pop();
            self.restHasTransfer = outerRest;
        }
        TxEmit.indent(self, java, indent).append("}\n");
    }

    /** A serial read/compute/write step ends at its transaction. Never replay a preceding commit. */
    private static void appendSerialSteps(SppService self, StringBuilder java, List<IServiceBodyStatement> statements, int depth) {
        if (statements == null) return;
        int first = 0, emitted = 0;
        for (int i = 0; i < statements.size(); i++) {
            var statement = statements.get(i);
            if (continuesStep(statement)) continue;
            var step = statements.subList(first, i + 1);
            if (statement instanceof TransactionBlock tx && retryable(self, step, tx)) {
                if (emitted < first) appendScenarioStatements(self, java, statements.subList(emitted, first), depth);
                appendRetry(self, java, step, depth);
                emitted = i + 1;
            }
            first = i + 1;
        }
        if (emitted < statements.size()) appendScenarioStatements(self, java, statements.subList(emitted, statements.size()), depth);
    }

    /**
     * True when {@code step} (the statements since the previous step, ending at {@code tx}) is an optimistic step:
     * a top-level REQUIRED transaction with an ordinary versioned write or a quantum transfer, a repository read
     * in the step and no separate nested commit. Every emit target groups and replays steps with this one rule: after a
     * confirmed rollback with one of {@link #RETRIED_CODES}. The quantum code counts only when the transfer's bound check
     * raised it, never when an explicit reject or guard names it.
     */
    public static boolean retryable(SppService self, List<IServiceBodyStatement> step, TransactionBlock tx) {
        if (enclosingTransaction(self, tx) != null || !"REQUIRED".equals(tx.getPropagation())) return false;
        var writes = new ArrayList<SppService>();
        collectScopeCallees(self, tx.getTransactionCallList(), writes);
        boolean versioned = false;
        for (var write : writes) {
            if (write.getLocalServiceProvider() != null) write = write.getLocalServiceProvider();
            var scope = write.getScopeItem();
            if (scope != null && (!scope.getPersistenceVersions().isEmpty()
                    || scope.getPersistenceRules().stream().anyMatch(r -> Set.of("update", "delete", "upsert").contains(r.operation()))))
                versioned = true;
        }
        return (versioned || transfers(self, tx.getTransactionCallList())) && step.stream().anyMatch(TxEmit::readsForRetry)
                && tx.getTransactionCallList().stream().noneMatch(TxEmit::independentCommit);
    }

    /** The codes after which a target replays an optimistic step: version conflict and quantum bound rejection. */
    public static final List<String> RETRIED_CODES = List.of("PERSISTENCE_VERSION_CONFLICT", "QUANTUM_BOUND_REJECTED");

    /** A quantum transfer anywhere in the transaction: its bound may reject a value computed from a stale read. */
    private static boolean transfers(SppService self, List<IServiceBodyStatement> statements) {
        if (statements == null) return false;
        for (var statement : statements) {
            if (statement instanceof SppServiceCall call) {
                if (quantumUpdate(self, call) || transfers(self, call.getGuardStatements())) return true;
            } else if (statement instanceof ConditionalBlock branch) {
                if (transfers(self, branch.getThenStatements()) || transfers(self, branch.getElseStatements())) return true;
            } else if (statement instanceof TryBlock attempt) {
                if (transfers(self, attempt.getTryStatements()) || transfers(self, attempt.getCatchStatements())) return true;
            } else if (statement instanceof TransactionBlock nested) {
                if (transfers(self, nested.getTransactionCallList())) return true;
            } else if (statement instanceof ExecuteBlock group && transfers(self, group.getExecuteCallList())) return true;
        }
        return false;
    }

    /** An unguarded atomic call joins the step that the next transaction ends; any other statement starts a new one. */
    public static boolean continuesStep(IServiceBodyStatement statement) {
        return statement instanceof SppServiceCall call && call.getGuardStatements() == null
                && (call.getCallee() == null || call.getCallee().getType() == IConstance.CompilationUnitType.atomicservice);
    }

    private static boolean readsForRetry(IServiceBodyStatement statement) {
        if (statement instanceof SppServiceCall call)
            return call.getCallee() != null && call.getCallee().getServiceType() == IConstance.ServiceType.query;
        if (statement instanceof TransactionBlock tx) return tx.getTransactionCallList().stream().anyMatch(TxEmit::readsForRetry);
        return statement instanceof ExecuteBlock group && group.getExecuteCallList() != null
                && group.getExecuteCallList().stream().anyMatch(TxEmit::readsForRetry);
    }

    private static boolean independentCommit(IServiceBodyStatement statement) {
        if (statement instanceof TransactionBlock tx) return !"REQUIRED".equals(tx.getPropagation())
                || tx.getTransactionCallList().stream().anyMatch(TxEmit::independentCommit);
        if (statement instanceof ConditionalBlock branch)
            return branch.getThenStatements().stream().anyMatch(TxEmit::independentCommit)
                    || branch.getElseStatements().stream().anyMatch(TxEmit::independentCommit);
        if (statement instanceof SppServiceCall call) return call.getGuardStatements() != null
                && call.getGuardStatements().stream().anyMatch(TxEmit::independentCommit);
        return statement instanceof ExecuteBlock group && group.getExecuteCallList() != null
                && group.getExecuteCallList().stream().anyMatch(TxEmit::independentCommit);
    }

    private static void appendRetry(SppService self, StringBuilder java, List<IServiceBodyStatement> step, int depth) {
        int retries = com.servpp.lang.models.app.InterfaceDeclarations.optimisticRetries(self.getDeclaringDomain());
        String runtime = "com.servpp.service.runtime.";
        String transaction = "com.servpp.service.transaction.";
        indent(self, java, depth).append("{\n");
        var restore = new StringBuilder();
        var participants = self.serviceBody.getSppLocalVarList();
        if (!participants.isEmpty() && assignsParticipantFacts(self, step, new HashSet<>())) {
            // A step that assigns a participant fact moves pointers: put every slot, list and nested object back to the
            // object it referred to before the attempt, then restore the facts and their metadata into those objects.
            indent(self, java, depth + 4).append("final Runnable $pointers = com.servpp.service.ngr.ArgumentRestore.capture(")
                    .append(participants.stream().map(SppLocalVar::getName).collect(Collectors.joining(", "))).append(");\n");
            indent(self, restore, depth + 12).append("$pointers.run();\n");
        }
        for (var participant : participants) {
            String name = participant.getName(), image = "$before_" + name;
            indent(self, java, depth + 4).append("final var ").append(image).append(" = ")
                    .append(runtime).append("ParticipantCopies.copy(").append(name).append(");\n");
            if (participant.isParticipantCollection()) {
                indent(self, restore, depth + 12).append("if (").append(name).append(" != null) { ")
                        .append(name).append(".clear(); ").append(name).append(".addAll(").append(runtime)
                        .append("ParticipantCopies.copy(").append(image).append(")); }\n");
            } else {
                indent(self, restore, depth + 12).append(runtime).append("ParticipantFacts.assign(")
                        .append(name).append(", ").append(image).append(");\n");
            }
        }
        indent(self, java, depth + 4).append("RuntimeException $previousConflict = null;\n");
        indent(self, java, depth + 4).append("for (int $attempt = 0; ; $attempt++) {\n");
        indent(self, java, depth + 8).append("try (var $insertRace = com.servpp.service.repository.")
                .append("InsertRaceRetry.replay($previousConflict)) {\n");
        appendScenarioStatements(self, java, step, depth + 8);
        indent(self, java, depth + 12).append("break;\n");
        // QuantumBoundRejection is raised only by a transfer's bound check; an explicit reject is a plain
        // BusinessTransactionRejection and is never replayed. Bound exhaustion returns the last rejection unchanged.
        indent(self, java, depth + 8).append("} catch (RuntimeException $conflict) {\n");
        indent(self, java, depth + 12).append("final boolean $bound = $conflict instanceof ").append(transaction)
                .append("QuantumBoundRejection;\n");
        indent(self, java, depth + 12).append("final boolean $duplicate = $conflict instanceof IllegalStateException")
                .append(" && \"PERSISTENCE_ALREADY_EXISTS\".equals($conflict.getMessage());\n");
        indent(self, java, depth + 12).append("if (!$bound && !$duplicate && !($conflict instanceof IllegalStateException")
                .append(" && \"PERSISTENCE_VERSION_CONFLICT\".equals($conflict.getMessage()))")
                .append(" || $conflict.getSuppressed().length != 0 || ").append(transaction)
                .append("TransactionOutcomes.outcome($conflict) != ").append(transaction)
                .append("TransactionOutcomes.Outcome.ROLLED_BACK) throw $conflict;\n");
        java.append(restore);
        // A rolled-back strict insert restores the caller's inputs without replaying any part of the step.
        indent(self, java, depth + 12).append("if ($duplicate) throw $conflict;\n");
        indent(self, java, depth + 12).append("if ($attempt >= ").append(retries).append(") throw $bound ? $conflict : new ")
                .append(transaction).append("BusinessTransactionRejection(\"PERSISTENCE_VERSION_CONFLICT\", $conflict);\n");
        indent(self, java, depth + 12).append("$previousConflict = $conflict;\n");
        indent(self, java, depth + 8).append("}\n");
        indent(self, java, depth + 4).append("}\n");
        indent(self, java, depth).append("}\n");
    }

    /**
     * True when a statement of {@code statements}, through any call, guard, branch or nested block and any calculate a
     * reached calculate calls, assigns a whole participant to a participant fact.
     */
    static boolean assignsParticipantFacts(SppService self, List<IServiceBodyStatement> statements, Set<SppService> visited) {
        if (statements == null) return false;
        for (var statement : statements) {
            boolean found = switch (statement) {
                case SppServiceCall call -> assignsParticipantFacts(call.getCallee(), visited)
                        || call.getCallee() != null && assignsParticipantFacts(call.getCallee().getLocalServiceProvider(), visited)
                        || assignsParticipantFacts(self, call.getGuardStatements(), visited);
                case ConditionalBlock branch -> assignsParticipantFacts(self, branch.getThenStatements(), visited)
                        || assignsParticipantFacts(self, branch.getElseStatements(), visited);
                case TryBlock attempt -> assignsParticipantFacts(self, attempt.getTryStatements(), visited)
                        || assignsParticipantFacts(self, attempt.getCatchStatements(), visited);
                case TransactionBlock nested -> assignsParticipantFacts(self, nested.getTransactionCallList(), visited);
                case ExecuteBlock group -> assignsParticipantFacts(self, group.getExecuteCallList(), visited);
                default -> false;
            };
            if (found) return true;
        }
        return false;
    }

    private static boolean assignsParticipantFacts(SppService service, Set<SppService> visited) {
        if (service == null || !visited.add(service)) return false;
        if (service.assignsParticipantFact) return true;
        for (var callee : AppWiringEmit.calculationCalls(service).values())
            if (assignsParticipantFacts(callee, visited)) return true;
        return false;
    }

    public static void appendTransparentBody(SppService self, StringBuilder java, List<IServiceBodyStatement> statements, int indent) {
        boolean saved = self.restHasTransfer;
        self.restHasTransfer = self.restAfterCurrent;
        // The braces of a guarded check are parsed as a serial block; they are not a bare block of their own.
        if (statements != null && statements.size() == 1 && statements.get(0) instanceof ExecuteBlock group && !(group instanceof ConditionalBlock) && !(group instanceof LoopBlock) && "Serial".equals(group.getUpperType()) && group.getParent() instanceof SppServiceCall)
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
                        LocalBlock local = LOCAL_BLOCK.get();
                        if (batch.size() > 1 && local != null)
                            appendLocalParallel(self, java, batch, indent + 4, local.tx(), local.q(), local.resource(), local.mode());
                        else if (batch.size() > 1)
                            throw unsupported(self, "parallel prepared updates outside a LocalTx block");
                        else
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
            if (body instanceof ConditionalBlock || body instanceof SppServiceCall || body instanceof LoopBlock)
                continue; // if/else, guard and loop bodies are transparent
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
                    java.append("if (").append(NameUtil.getNameCall(parent.path())).append(" == null) ").append(NameUtil.getNameCall(parent.path(), true)).append("(new ").append(RepoWriteEmit.modelType(parent.model())).append("()); ");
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
                // the call's own scope also resolves a scenario loop variable
                var participant = (call.getParent() != null ? call.getParent() : self.serviceBody).getQualifieField(path);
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

    /** Writes the declared failure facts with typed setters (NGR S7: no reflective setter lookup at run time). */
    static void appendFailureFacts(SppService self, StringBuilder java, TryBlock block, String failure, int indent) {
        String facts = TxEmit.failureVariable(self, "$sppFacts");
        String helper = "com.servpp.service.transaction.ScenarioFailures.";
        TxEmit.indent(self, java, indent).append("var ").append(facts).append(" = ").append(helper).append("required(")
                .append(NameUtil.getNameCall(block.getFailureTarget())).append(");\n");
        var model = (com.servpp.lang.models.SppClass) block.getFailureModel();
        String[][] fields = {{"code", "code"}, {"message", "code"}, {"kind", "kind"},
                {"transactionOutcome", "transactionOutcome"}, {"suppressedCodes", "suppressedCodes"}};
        for (String[] field : fields) {
            if (model.getField(field[0]) == null) continue;
            TxEmit.indent(self, java, indent).append(facts).append(".set").append(Character.toUpperCase(field[0].charAt(0)))
                    .append(field[0].substring(1)).append("(").append(helper).append(field[1]).append("(").append(failure).append("));\n");
        }
    }

    public static void appendTry(SppService self, StringBuilder java, TryBlock block, int indent) {
        String original = TxEmit.failureVariable(self, "$sppCaught"), secondary = TxEmit.failureVariable(self, "$sppHandlerFailure");
        TxEmit.indent(self, java, indent).append("try {\n");
        for (var member : block.getTryStatements()) {
            TxEmit.appendScenarioStatement(self, java, member, indent + 4);
        }
        TxEmit.indent(self, java, indent).append("} catch (RuntimeException | Error ").append(original).append(") {\n");
        TxEmit.indent(self, java, indent + 4).append("try {\n");
        TxEmit.appendFailureFacts(self, java, block, original, indent + 8);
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
            var participant = (call.getParent() != null ? call.getParent() : self.serviceBody).getQualifieField(path);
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
            if (body instanceof ExecuteBlock block && (block.getScenarioType() == IConstance.ScenarioType.serial || block instanceof LoopBlock))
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
            // All scenario participants but the ResultInfo, as Spring checkpoints and TypeScript restores.
            String participants = self.serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getName)
                    .filter(name -> !"ResultInfo".equals(name)).collect(Collectors.joining(", "));
            TxEmit.indent(self, java, indent).append("com.servpp.service.transaction.TransactionFailureHandling.execute(ResultInfo, ").append(NameUtil.getNameCall(failureBlock.getContractTarget()))
                    .append(", new Object[]{").append(participants).append("}, () -> {\n");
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
                LocalBlock local = LOCAL_BLOCK.get();
                if (local != null) appendLocalCall(self, java, serviceCall, indent, local.tx(), local.q(), false, local.resource(), local.mode());
                else throw unsupported(self, "update " + serviceCall.getCallee().getFuncName() + " outside a LocalTx block");
            } else {
                TxEmit.indent(self, java, indent).append(TxEmit.scenarioInvocation(self, serviceCall)).append(";\n");
            }
        } else if (statement instanceof LoopBlock loop) {
            TxEmit.appendLoop(self, java, loop, indent);
        } else if (statement instanceof ConditionalBlock conditional) {
            TxEmit.appendConditional(self, java, conditional, indent);
        } else if (statement instanceof ExecuteBlock executeBlock) {
            TxEmit.appendExecuteGroup(self, java, executeBlock.getUpperType(), executeBlock.getExecuteCallList(), indent, true);
        } else if (statement instanceof TransactionBlock transactionBlock) {
            TxEmit.appendTransactionGroup(self, java, transactionBlock, indent, true);
        }
    }

    /**
     * The bounded, sequential scenario loop. A collection longer than {@code max} is refused at loop entry;
     * otherwise a snapshot of the element references is taken and visited in order; the body is transparent (a failing check leaves the enclosing bare block, so no
     * further item runs), and no label is added for the loop itself.
     */
    public static void appendLoop(SppService self, StringBuilder java, LoopBlock loop, int indent) {
        if (loop.getElement() == null || loop.getMaximum() < 1)
            throw new IllegalStateException("SPP_SCENARIO_LOOP: unresolved loop over " + loop.getHeader() + " in " + self.getFuncName());
        String snapshot = "$sppLoop" + self.scenarioBlockSequence++;
        String element = loopElementType(loop);
        TxEmit.indent(self, java, indent).append("{\n");
        appendLoopSnapshot(self, java, loop, NameUtil.getNameCall(loop.getCollectionPath()), element, snapshot, indent + 4);
        TxEmit.indent(self, java, indent + 4).append("for (final ").append(element).append(' ')
                .append(NameUtil.getNameCall(loop.getVariable())).append(" : ").append(snapshot).append(") {\n");
        TxEmit.appendTransparentBody(self, java, loop.getBody(), indent + 4);
        TxEmit.indent(self, java, indent + 4).append("}\n");
        TxEmit.indent(self, java, indent).append("}\n");
    }

    /**
     * The snapshot of a scenario loop: the element references of the collection; a collection left out of the request
     * is empty. A collection longer than the bound refuses the request before the first item; a loop never truncates.
     */
    static void appendLoopSnapshot(SppService self, StringBuilder java, LoopBlock loop, String collection, String element,
                                   String snapshot, int indent) {
        String source = snapshot + "Source", list = "java.util.List<" + element + ">";
        TxEmit.indent(self, java, indent).append("final ").append(list).append(' ').append(source).append(" = ").append(collection).append(";\n");
        TxEmit.indent(self, java, indent).append("if (").append(source).append(" != null && ").append(source).append(".size() > ")
                .append(loop.getMaximum()).append(") throw new com.servpp.service.transaction.ScenarioRequestRefusal(\"")
                .append(ScenarioLoopRules.BOUND_EXCEEDED).append("\");\n");
        TxEmit.indent(self, java, indent).append("final ").append(list).append(' ').append(snapshot).append(" = ").append(source)
                .append(" == null ? java.util.List.of() : new java.util.ArrayList<>(").append(source).append(");\n");
    }

    static String loopElementType(LoopBlock loop) {
        var element = loop.getElement();
        String type = element.getJavaType();
        if (element.getPhysicalJavaType() == null && element.getType().getBasePackage() != null && element.getType().getType() != null)
            type = element.getType().getPackageName() + "." + type;
        return type;
    }

    /** Whether the statements hold a scenario loop at any depth. */
    static boolean containsLoop(List<IServiceBodyStatement> statements) {
        if (statements == null) return false;
        for (var statement : statements) {
            if (statement instanceof LoopBlock) return true;
            if (statement instanceof SppServiceCall call && containsLoop(call.getGuardStatements())) return true;
            if (statement instanceof TransactionBlock block && containsLoop(block.getTransactionCallList())) return true;
            if (statement instanceof TryBlock block && (containsLoop(block.getTryStatements()) || containsLoop(block.getCatchStatements()))) return true;
            if (statement instanceof ServiceBaseBody block && !(statement instanceof SppServiceCall) && containsLoop(block.getSppServiceCallList())) return true;
        }
        return false;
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

    // ------------------------------------------------------------------------------------------------------------
    // NGR S2: explicit transaction blocks. Every decision the generic transaction manager used to take per request
    // (flattening of nested REQUIRED blocks, quantum-first order, resource/mode map, repository scopes, whether the
    // block can move quantum) is taken here; the emitted code is a generated LocalTx form (no generic engine).

    private static final String LB = "com.servpp.service.ngr.LocalBlocks";

    /**
     * NGR (owner 12-12): every transaction block is a generated LocalTx form; one that none of them covers is a
     * generation error, never a generic-engine fallback.
     */
    static IllegalStateException unsupported(SppService self, String what) {
        String reason = REFUSAL.get();
        REFUSAL.remove();
        return new IllegalStateException("NGR_TRANSACTION_FORM_UNSUPPORTED: " + what + " in " + self.getDomainName() + "." + self.getFuncName() + " has no generated LocalTx form"
                + (reason == null ? "" : " (" + reason + ")"));
    }
    private static final String MODE = "com.servpp.service.transaction.TransactionMode.";

    /** One entry of a transaction block: a call site (callee non-null) or an opaque statement. */
    record TxEntry(IServiceBodyStatement statement, SppServiceCall call, boolean joinedChecks) {
        TxEntry(IServiceBodyStatement statement, SppServiceCall call) { this(statement, call, false); }
        boolean opaque() { return call == null; }
    }

    static SppService provider(SppService callee) {
        while (callee.getLocalServiceProvider() != null) callee = callee.getLocalServiceProvider();
        return callee;
    }

    static String kind(SppService callee) { return InterceptEmit.getGeneratedServiceKindLiteral(callee); }

    /** Whether the callee's generated getQuantumAttributeIds() is non-empty. */
    static boolean quantumAttributeIds(SppService callee) {
        if (callee.quantumParticipantGraph)
            return QuantumEmit.graphTypes(callee).stream().anyMatch(type -> type.getSppFieldList().stream().anyMatch(SppField::isQuantum));
        return !callee.getQuantumServiceAttributes().isEmpty();
    }

    /** The callee, or the local provider it delegates to, can take part in a quantum transfer. */
    static boolean mayTransfer(SppService callee, int depth) {
        if (callee == null || depth > 8) return false;
        if (quantumAttributeIds(callee) || "QUANTUM".equals(callee.getTransactionModeName())) return true;
        return callee.localServiceBinding != null && mayTransfer(callee.getLocalServiceProvider(), depth + 1);
    }

    static boolean ordinaryUpdate(SppService self, SppServiceCall call) {
        var callee = call.getCallee();
        return !quantumUpdate(self, call) && !quantumAttributeIds(callee) && "ATOMIC_UPDATE".equals(kind(callee));
    }

    static int callFlags(SppService self, SppServiceCall call) {
        var callee = call.getCallee();
        int flags = 0;
        if (preparedOrdinaryUpdate(self, call)) flags |= 1;
        if (quantumUpdate(self, call)) flags |= 2;
        if (ordinaryUpdate(self, call)) flags |= 4;
        if (quantumAttributeIds(callee)) flags |= 8;
        String kind = kind(callee);
        if ("ATOMIC_QUERY".equals(kind) || "ATOMIC_CALCULATE".equals(kind) || "ATOMIC_CHECK".equals(kind)) flags |= 16;
        if (quantumUpdate(self, call) || mayTransfer(callee, 0)) flags |= 32;
        return flags;
    }

    /** Old executor argument lists: what the block publishes as its current objects. */
    static List<String> entryObjects(SppService self, IServiceBodyStatement statement) {
        if (statement instanceof SppServiceCall call) {
            if (isCheckCall(self, call)) return self.serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getName).toList();
            return call.getSppParameterList().stream().map(SppParameter::getNameCall).toList();
        }
        // A loop publishes every participant, as a serial block does: its calls may change any of them (and the
        // elements of the iterated collection), and a rolled-back block restores them all.
        if (statement instanceof LoopBlock
                || statement instanceof ExecuteBlock group && !(group instanceof ConditionalBlock) && "Serial".equals(group.getUpperType()))
            return self.serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getName).toList();
        return List.of();
    }

    static void collectScopeCallees(SppService self, List<IServiceBodyStatement> statements, List<SppService> callees) {
        if (statements == null) return;
        for (var statement : statements) {
            if (statement instanceof SppServiceCall call) {
                if (call.getCallee() != null && call.getCallee().getServiceType() == IConstance.ServiceType.update) callees.add(call.getCallee());
                collectScopeCallees(self, call.getGuardStatements(), callees);
            } else if (statement instanceof ExecuteBlock block) collectScopeCallees(self, block.getExecuteCallList(), callees);
            else if (statement instanceof ConditionalBlock block) {
                collectScopeCallees(self, block.getThenStatements(), callees);
                collectScopeCallees(self, block.getElseStatements(), callees);
            } else if (statement instanceof TryBlock block) {
                collectScopeCallees(self, block.getTryStatements(), callees);
                collectScopeCallees(self, block.getCatchStatements(), callees);
            } else if (statement instanceof TransactionBlock block && "REQUIRED".equals(block.getPropagation()))
                collectScopeCallees(self, block.getTransactionCallList(), callees);
        }
    }

    /** Nested REQUIRED blocks of a source plan join it: their entries take part in its single transaction. */
    static void flatten(SppService self, List<IServiceBodyStatement> statements, List<TxEntry> entries) {
        for (var statement : statements) {
            if (statement instanceof TransactionBlock nested && "REQUIRED".equals(nested.getPropagation())) {
                var members = self.transactionStatementsInSourceOrder(nested);
                if (TxEmit.containsChecks(self, members)) entries.add(new TxEntry(nested, null, true));
                else flatten(self, members, entries);
            } else entries.add(new TxEntry(statement, statement instanceof SppServiceCall call && !isCheckCall(self, call) ? call : null));
        }
    }

    static boolean readyEntry(SppService self, TxEntry entry) {
        return !entry.opaque() && (preparedOrdinaryUpdate(self, entry.call()) || quantumUpdate(self, entry.call())
                || quantumAttributeIds(entry.call().getCallee()));
    }

    static boolean quantumEntry(SppService self, TxEntry entry) {
        return quantumUpdate(self, entry.call()) || quantumAttributeIds(entry.call().getCallee());
    }

    /** Quantum-first order of each segment of ready updates (the official update scheduling order). */
    static List<TxEntry> quantumFirst(SppService self, List<TxEntry> entries) {
        List<TxEntry> ordered = new ArrayList<>(), ready = new ArrayList<>();
        for (var entry : entries) {
            if (readyEntry(self, entry)) { ready.add(entry); continue; }
            ready.stream().filter(e -> quantumEntry(self, e)).forEach(ordered::add);
            ready.stream().filter(e -> !quantumEntry(self, e)).forEach(ordered::add);
            ready.clear();
            ordered.add(entry);
        }
        ready.stream().filter(e -> quantumEntry(self, e)).forEach(ordered::add);
        ready.stream().filter(e -> !quantumEntry(self, e)).forEach(ordered::add);
        return ordered;
    }

    static boolean isUpdate(SppService self, SppServiceCall call) {
        return quantumUpdate(self, call) || quantumAttributeIds(call.getCallee()) || "ATOMIC_UPDATE".equals(kind(call.getCallee()));
    }

    /** The transaction mode of a call within a source plan (the stage it would belong to). */
    /** The executor of a call inside a parallel transaction declared its callee's mode as a hint. */
    static boolean modeHint(SppService self, SppServiceCall call) {
        return TxEmit.insideParallelTransaction(self, call) && call.getCallee().getServiceType() == IConstance.ServiceType.update;
    }

    static String planMode(SppService self, SppServiceCall call) {
        var callee = call.getCallee();
        if (modeHint(self, call)) return callee.getTransactionModeName();
        boolean quantum = quantumUpdate(self, call) || quantumAttributeIds(callee);
        boolean local = callee.getScopeItem() == null || callee.getScopeItem().isLocal();
        if (!local && isUpdate(self, call) && "ATOMIC_UPDATE".equals(kind(callee))) return "SAGA";
        if (!"ATOMIC_UPDATE".equals(kind(callee)) && !quantum) return "AT";
        return callee.getTransactionModeName();
    }

    public static void appendTransactionGroup(SppService self, StringBuilder java, TransactionBlock block, int indent, boolean execute) {
        // A block emitted inside a LocalTx block's statements opens its own boundary: its updates never use the
        // enclosing block's tx variable directly (a REQUIRED one joins it at run time).
        LocalBlock enclosing = LOCAL_BLOCK.get();
        String outerPropagation = PROPAGATION.get();
        LOCAL_BLOCK.remove();
        PROPAGATION.set(block.getPropagation());
        try { appendTransactionGroupBody(self, java, block, indent, execute); }
        finally {
            if (enclosing == null) LOCAL_BLOCK.remove(); else LOCAL_BLOCK.set(enclosing);
            if (outerPropagation == null) PROPAGATION.remove(); else PROPAGATION.set(outerPropagation);
        }
    }

    static void appendTransactionGroupBody(SppService self, StringBuilder java, TransactionBlock block, int indent, boolean execute) {
        REFUSAL.remove();
        var top = self.transactionStatementsInSourceOrder(block);
        boolean checks = TxEmit.containsChecks(self, top);
        List<TxEntry> entries = new ArrayList<>();
        if (checks) entries.add(new TxEntry(null, null));
        else if (block.isSourcePlan()) flatten(self, top, entries);
        else for (var statement : top) entries.add(new TxEntry(statement, statement instanceof SppServiceCall call && !isCheckCall(self, call) ? call : null));
        String mode = block.getDeclaredMode();
        if (tccBlock(self, block, entries)) {
            // TCC is an Enterprise transaction coordinator (Seata/DTM): the Community generator refuses it
            // (DistEmit.communityDiagnostics); code generated without that check fails clearly, never runs it locally.
            TxEmit.indent(self, java, indent).append("if (true) throw ").append(LB).append(".enterpriseOnly(").append(MODE).append("TCC);\n");
            return;
        }
        if (block.isSourcePlan()) {
            Set<String> modes = new LinkedHashSet<>();
            for (var entry : entries) if (!entry.opaque() && isUpdate(self, entry.call())) modes.add(planMode(self, entry.call()));
            if (mode != null) modes.add(mode);
            boolean independent = entries.stream().anyMatch(entry -> independentEntry(entry));
            if (modes.size() > 1 || modes.contains("SAGA")
                    || independent && !modes.isEmpty() && !modes.contains("AT") && !modes.contains("LOCAL")) {
                if (containsLoop(top)) throw unsupported(self, "staged transaction block (modes " + modes + ", scenario loop)");
                appendStagedGroup(self, java, block, top, block.isParallelOrdinaryUpdates() ? quantumFirst(self, entries) : entries, indent);
                return;
            }
            mode = modes.isEmpty() ? "AT" : modes.iterator().next();
            if (block.isParallelOrdinaryUpdates() && !"LOCAL".equals(mode)) entries = quantumFirst(self, entries);
            // AT / XA / QUANTUM blocks of the Community build are local JDBC transactions as well (a LocalTx
            // body bound to another PHY adapter fails at install); prepared-update batching is LocalBlocks.parallel.
            boolean localTx = "LOCAL".equals(mode) || LOCAL_TX_MODES.contains(mode);
            if (localTx && !checks && plainLocal(self, block, entries, mode)) {
                appendLocalPlan(self, java, top, entries, indent, mode, true, block.isParallelOrdinaryUpdates());
                return;
            }
            LocalCalls localUpdates = localTx ? localBlockUpdates(self, block, top, entries, checks, mode) : null;
            if (localUpdates != null) {
                appendLocalBlock(self, java, top, entries, localUpdates, checks, indent, mode, true);
                return;
            }
        } else {
            if (!checks) {
                String conflict = unplannedConflict(self, block, entries);
                if (conflict != null) {
                    TxEmit.indent(self, java, indent).append("if (true) throw new IllegalStateException(\"").append(SppSourcePosition.escapeJava(conflict)).append("\");\n");
                    return;
                }
            }
            // A declared block of an app without a transactions policy: the same LocalTx forms, outside a source plan.
            if ("SAGA".equals(mode) && !checks && sagaStages(self, java, block, top, entries, indent)) return;
            boolean localTx = "LOCAL".equals(mode) || LOCAL_TX_MODES.contains(mode);
            if (localTx && !checks && plainLocal(self, block, entries, mode)) {
                appendLocalPlan(self, java, top, entries, indent, mode, false, false);
                return;
            }
            LocalCalls localUpdates = localTx ? localBlockUpdates(self, block, top, entries, checks, mode) : null;
            if (localUpdates != null) {
                appendLocalBlock(self, java, top, entries, localUpdates, checks, indent, mode, false);
                return;
            }
        }
        throw unsupported(self, "transaction block (mode " + mode + ", propagation " + block.getPropagation() + (checks ? ", checks" : "")
                + (containsLoop(top) ? ", scenario loop" : "") + ")");
    }

    /**
     * A LOCAL source block run on a LocalTx (NGR LocalTx steps 3 and c): REQUIRED, only writing LOCAL updates on one
     * resource, no roles, read keys, schedules, quantum constraints, hosted push, local providers or technical bindings.
     * It is emitted as {@code try (LocalTx tx = ...)} around the updates' {@code $body(tx, ...)}; a block that moves
     * quantum (or carries call-site bounds) also opens the quantum frame on the tx ({@link #quantumLocal}).
     */
    static boolean plainLocal(SppService self, TransactionBlock block, List<TxEntry> entries, String mode) {
        if (!localPropagation(self, block, entries) || entries.isEmpty()) return false;
        String resource = null;
        for (var entry : entries) {
            if (entry.opaque()) return false;
            var call = entry.call();
            var callee = call.getCallee();
            if (callee == null) return false;
            if (plainRead(self, call)) continue;
            if (!localUpdate(self, call, mode)) return false;
            if (resource == null) resource = callee.getTransactionResourceIdLiteral();
            // A LOCAL plan is one resource; the other modes enlist several (each data source its own connection).
            else if ("LOCAL".equals(mode) && !resource.equals(callee.getTransactionResourceIdLiteral())) return false;
        }
        return resource != null;
    }

    /**
     * Propagations a LocalTx block takes: REQUIRED, REQUIRES_NEW (own boundary, suspended caller) and NESTED (a
     * savepoint of the caller's connection; a NESTED block that moves quantum opens a quantum frame of its own, see
     * {@link com.servpp.service.ngr.LocalBlocks#quantum(com.servpp.service.ngr.LocalTx,
     * com.servpp.service.transaction.TransactionPropagation, com.servpp.service.transaction.TransactionMode, String[])}).
     */
    static boolean localPropagation(SppService self, TransactionBlock block, List<TxEntry> entries) {
        String propagation = block.getPropagation();
        return "REQUIRED".equals(propagation) || "REQUIRES_NEW".equals(propagation) || "NESTED".equals(propagation);
    }

    /** Block modes besides LOCAL whose blocks run on a LocalTx (a data source per connection, see LocalTx#alongside). */
    static final Set<String> LOCAL_TX_MODES = Set.of("AT", "XA", "QUANTUM");

    static final Set<String> XA_AT_MODES = Set.of("AT", "XA");

    /**
     * Community has no two-phase commit: an XA or AT block runs as one local JDBC transaction. When PHY resolves the
     * updates' resources to more than one data source the block is rejected here (SPP_XA_MULTI_DATASOURCE); what PHY
     * does not resolve is checked at the call by {@code LocalTx.alongside(service, mode)}.
     */
    static void requireSingleDataSource(SppService self, List<SppService> updates, String mode) {
        if (!XA_AT_MODES.contains(mode)) return;
        Map<String, String> sources = new LinkedHashMap<>();   // data source key -> first resource on it
        for (var update : updates) {
            String resource = update.getTransactionResourceIdLiteral();
            String key = dataSourceKey(update.getDeclaringDomain(), resource);
            if (key != null) sources.putIfAbsent(key, resource);
        }
        if (sources.size() > 1)
            throw new IllegalStateException("SPP_XA_MULTI_DATASOURCE: " + self.getFuncName() + " declares a " + mode
                    + " block that updates " + sources.size() + " data sources (resources " + String.join(", ", sources.values())
                    + "). The Community build runs " + mode + " as one local transaction and has no two-phase commit across"
                    + " databases: use the Enterprise transaction coordinator (Seata/DTM), or merge the resources into a single data source.");
    }

    /** The PHY connection a resource id resolves to (its at/xa binding, else the domain's only connection), or null. */
    static String dataSourceKey(SppDomain domain, String resource) {
        if (domain == null || domain.getRuleBlock() == null) return null;
        String only = null; int connections = 0;
        for (var backend : domain.getRuleBlock().getAppPhysicalBackends()) {
            var config = backend.getConfiguration();
            if (config.get("datasourceUrl") == null) continue;
            String key = String.join("\u0000", java.util.Arrays.asList(config.get("driverClassName"), config.get("datasourceUrl"),
                    config.get("username"), config.get("user"), config.get("password"), config.get("schema")));
            for (var binding : backend.getBindings())
                if ((binding.getKind() == com.servpp.lang.models.app.AppPhysicalBinding.Kind.at
                        || binding.getKind() == com.servpp.lang.models.app.AppPhysicalBinding.Kind.xa)
                        && !binding.isAllTargets() && resource.equals(binding.getTargetName())) return key;
            if (!key.equals(only)) { only = key; connections++; }
        }
        return connections == 1 ? only : null;
    }

    /**
     * A writing update of the block's mode a LocalTx block runs as {@code $body(tx, ...)}. An update with APP
     * after-schedules or quantum constraints runs them through {@link #managed} (not for a role passed to a parameter
     * of its player: the projected arguments are not the call's); a hosted-push update hands itself to QService in its
     * $body when its group is bound.
     */
    static boolean plainUpdate(SppService self, SppServiceCall call, String mode) {
        var callee = call.getCallee();
        return callee.hasLocalTxBody() && "ATOMIC_UPDATE".equals(kind(callee))
                && mode.equals(callee.getTransactionModeName())
                && (callee.localServiceBinding == null || plainProvider(callee, mode))
                && call.getBoundReadKeys().isEmpty() && call.getUniquePredicatePaths().isEmpty()
                && call.getResultTarget() == null && (!managed(callee) || call.getSharedPlayerBindings().isEmpty());
    }

    /**
     * An update of the block's mode without a LocalTx body (it writes no repository: e.g. an update of quantum
     * positions the generator has no straight quantum plan for). A LocalTx block calls it through its interface inside
     * the block's frames (its quantum positions are tracked by the frame's {@code call}), restoring its arguments if the
     * block fails, as its old argument participant did.
     */
    static boolean interfaceUpdate(SppService self, SppServiceCall call, String mode) {
        var callee = call.getCallee();
        return !callee.hasLocalTxBody() && "ATOMIC_UPDATE".equals(kind(callee)) && !writesRepository(callee)
                && mode.equals(callee.getTransactionModeName()) && callee.getTechnicalBindings().isEmpty()
                && callee.localServiceBinding == null && QuantumEmit.hostedPushGroup(callee) == null
                && call.getBoundReadKeys().isEmpty() && call.getUniquePredicatePaths().isEmpty()
                && call.getResultTarget() == null && call.getSharedPlayerBindings().isEmpty();
    }

    /**
     * An update of the block's mode bound to technical services (APP {@code intercept services}): a LocalTx block calls
     * it through its interface, where the generated technical frame runs; its repository write joins the block's
     * LocalTx (a LocalTx body restores its own arguments), its quantum positions are tracked by the frame's call. The
     * old engine called the same interface method inside its block.
     */
    static boolean technicalUpdate(SppService self, SppServiceCall call, String mode) {
        var callee = call.getCallee();
        return !callee.getTechnicalBindings().isEmpty() && "ATOMIC_UPDATE".equals(kind(callee))
                && mode.equals(callee.getTransactionModeName()) && callee.localServiceBinding == null
                && QuantumEmit.hostedPushGroup(callee) == null
                && call.getBoundReadKeys().isEmpty() && call.getUniquePredicatePaths().isEmpty()
                && call.getResultTarget() == null && (!managed(callee) || call.getSharedPlayerBindings().isEmpty());
    }

    /** An update a LocalTx block of {@code mode} runs: as {@code $body(tx, ...)} or through its interface. */
    static boolean localUpdate(SppService self, SppServiceCall call, String mode) {
        return plainUpdate(self, call, mode) || interfaceUpdate(self, call, mode) || technicalUpdate(self, call, mode);
    }

    /** The update runs APP after-schedules or validates quantum constraints after its body (LocalBlocks.managed/schedules). */
    static boolean managed(SppService callee) {
        return !getScheduleInterface(callee).isEmpty() || QuantumEmit.hasQuantumConstraints(callee);
    }

    /** The LocalTx block whose statements are being emitted (updates inside branches and checked bodies join it). */
    record LocalBlock(String tx, String q, String resource, String mode) { }
    /** The propagation of the transaction block whose LocalTx form is being emitted (REQUIRED when unset). */
    private static final ThreadLocal<String> PROPAGATION = new ThreadLocal<>();
    private static final ThreadLocal<LocalBlock> LOCAL_BLOCK = new ThreadLocal<>();

    /**
     * A LOCAL source block with checks, branches or other statements that are not calls (NGR LocalTx (d4)): it runs on
     * a LocalTx when every call it can reach is a plain LocalTx update on one resource, a check, or a read that needs
     * no block of its own, and it holds no parallel group, failure handler or try block (nested blocks are emitted as
     * blocks of their own: a REQUIRED one joins this block at run time, REQUIRES_NEW / NESTED commit on their own). The
     * statements are emitted as before (a failing check still breaks its bare block and rejects the transaction);
     * only the updates become {@code $body(tx, ...)} calls on the block's LocalTx. Returns the updates, or null.
     */
    static LocalCalls localBlockUpdates(SppService self, TransactionBlock block, List<IServiceBodyStatement> top,
                                        List<TxEntry> entries, boolean checks, String mode) {
        if (!localPropagation(self, block, entries))
            return null;
        List<SppServiceCall> updates = new ArrayList<>(), reads = new ArrayList<>();
        if (checks) {
            if (!localStatements(self, top, updates, reads, mode)) return null;
        } else for (var entry : entries) {
            if (!entry.opaque()) {
                var call = entry.call();
                if (call.getCallee() == null) return null;
                if (plainRead(self, call)) continue;
                if (!localUpdate(self, call, mode)) return null;
                updates.add(call);
            } else if (entry.joinedChecks()) {
                var nested = (TransactionBlock) entry.statement();
                if (!localStatements(self, self.transactionStatementsInSourceOrder(nested), updates, reads, mode)) return null;
            } else if (!localStatements(self, List.of(entry.statement()), updates, reads, mode)) return null;
        }
        // Updates naming another resource run on the block's LocalTx only if their repository shares its data
        // source (checked at the call, LOCAL_TRANSACTION_REQUIRES_SHARED_JDBC_RESOURCE otherwise). A block of reads and
        // checks only runs on a LocalTx too; a read of quantum positions opens the quantum frame (see LocalCalls).
        return new LocalCalls(updates, reads);
    }

    /**
     * The updates and the reads/checks of a LocalTx block. It opens the quantum frame when an update may transfer or a
     * call carries bounds, or a read declares quantum positions (the old block opened the quantum access scope for
     * it: its reads see the journal's transaction).
     */
    record LocalCalls(List<SppServiceCall> updates, List<SppServiceCall> reads) {
        boolean quantum(SppService self) {
            return updates.stream().anyMatch(call -> mayTransfer(call.getCallee(), 0) || quantumUpdate(self, call) || !call.getQuantumBounds().isEmpty())
                    || reads.stream().anyMatch(call -> quantumAttributeIds(call.getCallee()) || !call.getQuantumBounds().isEmpty());
        }
    }

    /** Statements a LocalTx block can emit as they are; collects the updates and the reads/checks they call. */
    static boolean localStatements(SppService self, List<IServiceBodyStatement> statements, List<SppServiceCall> updates, List<SppServiceCall> reads, String mode) {
        if (statements == null) return true;
        for (var statement : statements) {
            if (statement instanceof SppServiceCall call) {
                if (call.getIdentityTarget() == null) {
                    var callee = call.getCallee();
                    if (callee == null || callee.getType() != IConstance.CompilationUnitType.atomicservice)
                        return refuse("call " + (callee == null ? "?" : callee.getFuncName()) + " is not an atomic service");
                    if (!isCheckCall(self, call) && (callee.getServiceType() == IConstance.ServiceType.update || quantumUpdate(self, call))) {
                        if (!localUpdate(self, call, mode)) return refuse("update " + callee.getFuncName() + " has no LocalTx body of mode " + mode);
                        updates.add(call);
                    } else {
                        if (!getScheduleInterface(callee).isEmpty()) return refuse("read " + callee.getFuncName() + " runs APP schedules");
                        if (callee.localServiceBinding != null && !localReadDelegate(callee))
                            return refuse("read " + callee.getFuncName() + " is bound to " + callee.localServiceBinding.getTarget());
                        reads.add(call);
                    }
                }
                if (!localStatements(self, call.getGuardStatements(), updates, reads, mode)) return false;
            } else if (statement instanceof ConditionalBlock branch) {
                if (!localStatements(self, branch.getThenStatements(), updates, reads, mode) || !localStatements(self, branch.getElseStatements(), updates, reads, mode)) return false;
            } else if (statement instanceof LoopBlock loop) {
                if (!localStatements(self, loop.getBody(), updates, reads, mode)) return false;
            } else if (statement instanceof ExecuteBlock group) {
                if (!"Serial".equals(group.getUpperType())) return refuse(group.getUpperType().toLowerCase(java.util.Locale.ROOT) + " group");
                if (!localStatements(self, group.getExecuteCallList(), updates, reads, mode)) return false;
            } else if (statement instanceof TransactionBlock) {
                // A nested block is emitted as a block of its own: REQUIRES_NEW / NESTED commit on their own, a
                // REQUIRED one joins this block at run time (its frames and LocalTx join the open ones).
            } else return refuse(statement.getClass().getSimpleName().replaceFirst("^Spp", "").toLowerCase(java.util.Locale.ROOT) + " statement");
        }
        return true;
    }

    /**
     * A read bound to another service (APP {@code bind}) that a LocalTx block calls through its interface, as it calls an
     * unbound read: a check or calculate whose provider (after its own bindings) is a check or calculate, or a query whose
     * provider is a query. The provider's repository reads take the thread's connection of their data source (the
     * block's when they share it); the block's restore of its objects covers what the delegate writes back.
     */
    static boolean localReadDelegate(SppService callee) {
        SppService provider = callee;
        for (int depth = 0; provider != null && provider.localServiceBinding != null && depth < 8; depth++) {
            provider = provider.getLocalServiceProvider();
        }
        if (provider == null || provider.localServiceBinding != null) return false;
        Set<String> pure = Set.of("ATOMIC_CHECK", "ATOMIC_CALCULATE");
        String calleeKind = kind(callee), providerKind = kind(provider);
        boolean read = pure.contains(calleeKind) && pure.contains(providerKind)
                || "ATOMIC_QUERY".equals(calleeKind) && "ATOMIC_QUERY".equals(providerKind);
        return read
                && getScheduleInterface(provider).isEmpty() && provider.getTechnicalBindings().isEmpty()
                && !quantumAttributeIds(provider);
    }

    /** Why the last LocalTx form was refused (the NGR_TRANSACTION_FORM_UNSUPPORTED message names it). */
    private static final ThreadLocal<String> REFUSAL = new ThreadLocal<>();

    static boolean refuse(String reason) {
        REFUSAL.set(reason);
        return false;
    }

    /** See {@link #localBlockUpdates}. */
    static void appendLocalBlock(SppService self, StringBuilder java, List<IServiceBodyStatement> top, List<TxEntry> entries,
                                 LocalCalls calls, boolean checks, int indent, String mode, boolean plan) {
        appendLocalBlock(self, java, top, entries, calls, checks, indent, mode, plan, true);
    }

    private static void appendLocalBlock(SppService self, StringBuilder java, List<IServiceBodyStatement> top, List<TxEntry> entries,
                                         LocalCalls calls, boolean checks, int indent, String mode, boolean plan, boolean framed) {
        List<String> objects = new ArrayList<>();
        if (checks) objects.addAll(self.serviceBody.getSppLocalVarList().stream().map(SppLocalVar::getName).toList());
        else for (var statement : top) objects.addAll(entryObjects(self, statement));
        String tx = TxEmit.failureVariable(self, "$sppTx");
        String q = tx.replace("$sppTx", "$sppQ");
        var updates = calls.updates();
        boolean quantum = calls.quantum(self);
        // No writing update: the quantum journal's boundary (the old block's quantum access scope), except for a LOCAL
        // block that moves no quantum (a plain JDBC block opened no transaction for its reads).
        String boundary = "LOCAL".equals(mode) && !quantum && updates.isEmpty() ? "com.servpp.service.ngr.LocalTx.detached()" : LB + ".quantumTx()";
        for (var update : updates)
            if (writesRepository(update.getCallee())) {
                boundary = "com.servpp.service.ngr.LocalTx.forService(" + update.getCallee().getFuncName() + ")";
                break;
            }
        // The resources the quantum frame enlists: the updates', else the reads' (a block of reads only).
        var enlisted = (updates.isEmpty() ? calls.reads() : updates).stream().map(SppServiceCall::getCallee).toList();
        requireSingleDataSource(self, updates.stream().map(SppServiceCall::getCallee).toList(), mode);
        openLocalBlock(self, java, objects, tx, q, boundary, quantum, enlisted, indent, mode, plan, framed);
        LocalBlock previous = LOCAL_BLOCK.get();
        String resource = enlisted.isEmpty() ? null : enlisted.get(0).getTransactionResourceIdLiteral();
        LOCAL_BLOCK.set(new LocalBlock(tx, quantum ? q : null, resource, mode));
        try {
            boolean parallel = plan && entries.stream().anyMatch(entry -> entry.statement() != null && insideParallelTransaction(self, entry.statement()));
            if (checks) appendOpaque(self, java, null, top, indent + 12);
            else for (int index = 0; index < entries.size();) {
                var entry = entries.get(index);
                if (!entry.opaque()) index = appendLocalEntries(self, java, entries, index, indent + 12, tx, quantum ? q : null, resource, mode, parallel);
                else {
                    if (entry.joinedChecks()) appendOpaque(self, java, null, self.transactionStatementsInSourceOrder((TransactionBlock) entry.statement()), indent + 12);
                    else appendOpaque(self, java, entry.statement(), null, indent + 12);
                    index++;
                }
            }
        } finally {
            if (previous == null) LOCAL_BLOCK.remove(); else LOCAL_BLOCK.set(previous);
        }
        TxEmit.indent(self, java, indent + 12).append("com.servpp.service.transaction.SourceTransactionBoundary.assertCommittable();\n");
        if (quantum) TxEmit.indent(self, java, indent + 12).append(q).append(".commit();\n");
        TxEmit.indent(self, java, indent + 12).append(tx).append(".commit();\n");
        TxEmit.indent(self, java, indent + 8).append("} catch (java.sql.SQLException | RuntimeException | Error $sppFailure) { ")
                .append(tx).append(".fail($sppFailure); ").append(quantum ? q + ".fail($sppFailure); " : "").append("throw $sppFailure; }\n");
        TxEmit.indent(self, java, indent + 4).append("} catch (java.sql.SQLException $sppSql) { throw new IllegalStateException(\"Cannot execute repository transaction\", $sppSql); }\n");
        if (framed) TxEmit.indent(self, java, indent).append("});\n");
    }

    /**
     * Opens a LocalTx block: its request frames ({@link com.servpp.service.ngr.LocalBlocks#localPlan}), the LocalTx and,
     * for a block that moves quantum, the quantum frame. A LOCAL block keeps its one-resource form; the other modes
     * name the mode and enlist every resource of their updates in the quantum frame. {@code plan}: a source plan
     * ({@code localPlan}), else a declared block of an app without a transactions policy ({@code localBlock}).
     */
    static void openLocalBlock(SppService self, StringBuilder java, List<String> objects, String tx, String q, String boundary,
                               boolean quantum, List<SppService> updates, int indent, String mode, boolean plan) {
        openLocalBlock(self, java, objects, tx, q, boundary, quantum, updates, indent, mode, plan, true);
    }

    static void openLocalBlock(SppService self, StringBuilder java, List<String> objects, String tx, String q, String boundary,
                               boolean quantum, List<SppService> updates, int indent, String mode, boolean plan, boolean framed) {
        boolean local = "LOCAL".equals(mode);
        String propagation = PROPAGATION.get();
        boolean required = propagation == null || "REQUIRED".equals(propagation);
        if (framed) TxEmit.indent(self, java, indent).append(LB).append(plan ? ".localPlan(" : ".localBlock(")
                .append(required ? "" : "com.servpp.service.transaction.TransactionPropagation." + propagation + ", ")
                .append(local && plan && required ? "" : MODE + mode + ", ").append("new Object[]{")
                .append(String.join(", ", objects)).append("}, () -> {\n");
        TxEmit.indent(self, java, indent + 4).append("try (com.servpp.service.ngr.LocalTx ").append(tx).append(" = ").append(boundary);
        if (quantum) {
            java.append(";\n").append(" ".repeat(indent + 9)).append(LB).append(".Quantum ").append(q).append(" = ").append(LB).append(".quantum(").append(tx);
            if ("NESTED".equals(propagation)) java.append(", com.servpp.service.transaction.TransactionPropagation.NESTED, ").append(MODE).append(mode).append(", ")
                    .append(stringArray(updates.stream().map(SppService::getTransactionResourceIdLiteral).distinct().toList())).append(")");
            else if (local) java.append(", \"").append(SppSourcePosition.escapeJava(updates.get(0).getTransactionResourceIdLiteral())).append("\")");
            else {
                Set<String> resources = new LinkedHashSet<>();
                for (var update : updates) resources.add(update.getTransactionResourceIdLiteral());
                java.append(", ").append(MODE).append(mode).append(", ").append(stringArray(new ArrayList<>(resources))).append(")");
            }
        }
        java.append(") {\n");
        TxEmit.indent(self, java, indent + 8).append("try {\n");
    }

    /** A statement of a LocalTx block that is not a call: a failure inside it without an origin of its own is the block's. */
    static void appendOpaque(SppService self, StringBuilder java, IServiceBodyStatement statement, List<IServiceBodyStatement> fresh, int indent) {
        TxEmit.indent(self, java, indent).append("try {\n");
        if (fresh != null) appendFreshBlock(self, java, fresh, indent + 4);
        else appendExecutorBody(self, java, statement, indent + 4);
        TxEmit.indent(self, java, indent).append("} catch (RuntimeException | Error $sppOpaqueFailure) { com.servpp.service.transaction.TransactionFailureHandling.recordOrigin($sppOpaqueFailure, \"\", \"unknown\", \"EXECUTION\"); throw $sppOpaqueFailure; }\n");
    }

    /**
     * A query or calculate of a LocalTx block (a check decides the block): called through its interface inside the block (its reads join the
     * block's connection), its arguments restored if the block fails, as its old argument participant did.
     */
    static boolean plainRead(SppService self, SppServiceCall call) {
        var callee = call.getCallee();
        String kind = kind(callee);
        // A technical binding of the read runs in its interface method; a read of quantum positions opens the frame.
        return ("ATOMIC_QUERY".equals(kind) || "ATOMIC_CALCULATE".equals(kind))
                && (callee.localServiceBinding == null || localReadDelegate(callee)) && !quantumUpdate(self, call) && call.getQuantumBounds().isEmpty()
                && getScheduleInterface(callee).isEmpty();
    }

    /** A delegate's local provider runs on the block's LocalTx: a plain LocalTx update itself. */
    static boolean plainProvider(SppService delegate, String mode) {
        if (!delegate.localTxDelegate()) return false;
        var provider = delegate.getLocalServiceProvider();
        return mode.equals(provider.getTransactionModeName())
                && provider.localServiceBinding == null && getScheduleInterface(provider).isEmpty()
                && !QuantumEmit.hasQuantumConstraints(provider) && QuantumEmit.hostedPushGroup(provider) == null;
    }

    /**
     * A calculation that adds or removes members of a stored member collection ({@code +=} / {@code -=}, with a
     * {@code number(...)} assigned on {@code +=}): the member store writes the member and link rows at once, on the
     * connection the current LocalTx holds on its data source.
     */
    static boolean memberCalculation(SppService callee) {
        return callee != null && "ATOMIC_CALCULATE".equals(kind(callee))
                && MemberStorage.mutations(callee, false).stream().anyMatch(field -> field.memberStorage() != null);
    }

    /**
     * The boundary of a member calculation stage: a LocalTx on the data source of the member store (the JDBC quantum
     * journal store the member rows use), detached when that store is not JDBC.
     */
    static String memberBoundary(String store) {
        return "com.servpp.service.ngr.QuantumStores.current().getQuantumJournalStore() instanceof com.servpp.service.transaction.JdbcQuantumJournalStore "
                + store + " ? com.servpp.service.ngr.LocalTx.begin(" + store + ".getDataSource()) : com.servpp.service.ngr.LocalTx.detached()";
    }

    /**
     * The generated update of the block that writes the owner of the stored collections a member calculation stage
     * changes, named in that stage's updates so the staged block sees its data source (the stage then joins a LOCAL /
     * XA transaction the block holds there). It writes through its repository with row images, so a compensation of
     * the stage never calls it; null when the block has no such update.
     */
    static String memberStageWriter(SppService self, List<TxEntry> stage, List<List<TxEntry>> stages) {
        Set<String> owners = new LinkedHashSet<>();
        for (var entry : stage)
            if (!entry.opaque() && memberCalculation(entry.call().getCallee()))
                for (var field : MemberStorage.mutations(entry.call().getCallee(), false))
                    if (field.memberStorage() != null && field.getParent() != null) owners.add(field.getParent().getName());
        Set<String> writers = new LinkedHashSet<>();
        for (var other : stages)
            for (var entry : other) {
                if (entry.opaque() || entry.call().getCallee() == null || plainRead(self, entry.call())) continue;
                var callee = entry.call().getCallee();
                if (callee.localServiceBinding != null || !callee.hasPersistenceRules()) continue;
                for (var rule : callee.getScopeItem().getPersistenceRules())
                    if (owners.stream().anyMatch(owner -> owner.equalsIgnoreCase(rule.objectType()))) writers.add(callee.getFuncName());
            }
        return writers.isEmpty() ? null : String.join(", ", writers);
    }

    /** The update (or the provider it delegates to) writes repository rows: the block's boundary is its data source. */
    static boolean writesRepository(SppService callee) {
        return callee.hasPersistenceRules() || callee.localServiceBinding != null && callee.getLocalServiceProvider() != null
                && callee.getLocalServiceProvider().hasPersistenceRules();
    }

    /** Whether a LocalTx block moves quantum: an update that may transfer or a call with call-site bounds. */
    static boolean quantumLocal(SppService self, List<TxEntry> entries) {
        for (var entry : entries)
            if (mayTransfer(entry.call().getCallee(), 0) || quantumUpdate(self, entry.call()) || !entry.call().getQuantumBounds().isEmpty())
                return true;
        return false;
    }

    static void appendLocalPlan(SppService self, StringBuilder java, List<IServiceBodyStatement> top, List<TxEntry> entries, int indent, String mode, boolean plan, boolean parallel) {
        appendLocalPlan(self, java, top, entries, indent, mode, plan, parallel, true);
    }

    /** As above; {@code framed} false: only the LocalTx block (a stage of {@link #appendStagedGroup}, frames are the stage's). */
    static void appendLocalPlan(SppService self, StringBuilder java, List<IServiceBodyStatement> top, List<TxEntry> entries, int indent, String mode, boolean plan, boolean parallel, boolean framed) {
        List<String> objects = new ArrayList<>();
        for (var statement : top) objects.addAll(entryObjects(self, statement));
        String tx = TxEmit.failureVariable(self, "$sppTx");
        boolean quantum = quantumLocal(self, entries);
        String q = tx.replace("$sppTx", "$sppQ");
        List<SppService> updates = entries.stream().filter(entry -> !plainRead(self, entry.call())).map(entry -> entry.call().getCallee()).toList();
        // A post-settlement calculation has no JDBC work. Quantum updates use the journal, ordinary writes
        // use the first repository. Other resources must share that connection for LOCAL, XA and AT.
        String boundary = updates.isEmpty() ? "com.servpp.service.ngr.LocalTx.detached()" : LB + ".quantumTx()";
        for (var entry : entries)
            if (writesRepository(entry.call().getCallee())) {
                boundary = "com.servpp.service.ngr.LocalTx.forService(" + entry.call().getCallee().getFuncName() + ")";
                break;
            }
        // A calculation stage of a staged block that adds or removes stored members writes their rows at once, as in
        // a LOCAL block: its boundary is a real LocalTx on the data source of the member store.
        if (!framed && updates.isEmpty() && entries.stream().anyMatch(entry -> memberCalculation(entry.call().getCallee())))
            boundary = memberBoundary(tx.replace("$sppTx", "$sppMembers"));
        requireSingleDataSource(self, updates, mode);
        openLocalBlock(self, java, objects, tx, q, boundary, quantum, updates, indent, mode, plan, framed);
        String resource = updates.isEmpty() ? null : updates.getFirst().getTransactionResourceIdLiteral();
        for (int index = 0; index < entries.size();)
            index = appendLocalEntries(self, java, entries, index, indent + 12, tx, quantum ? q : null, resource, mode, plan && parallel);
        TxEmit.indent(self, java, indent + 12).append("com.servpp.service.transaction.SourceTransactionBoundary.assertCommittable();\n");
        if (!framed && quantum && "QUANTUM".equals(mode) && self.getDeclaringDomain() != null
                && self.getDeclaringDomain().getRuleBlock().getAppQuantumStoreAdapters().stream()
                    .anyMatch(store -> "quantumService".equals(store.getAdapterName())))
            appendOpenings(self, java, top, q, indent + 12);
        if (quantum) TxEmit.indent(self, java, indent + 12).append(q).append(".commit();\n");
        TxEmit.indent(self, java, indent + 12).append(tx).append(".commit();\n");
        TxEmit.indent(self, java, indent + 8).append("} catch (java.sql.SQLException | RuntimeException | Error $sppFailure) { ")
                .append(tx).append(".fail($sppFailure); ").append(quantum ? q + ".fail($sppFailure); " : "").append("throw $sppFailure; }\n");
        TxEmit.indent(self, java, indent + 4).append("} catch (java.sql.SQLException $sppSql) { throw new IllegalStateException(\"Cannot execute repository transaction\", $sppSql); }\n");
        if (framed) TxEmit.indent(self, java, indent).append("});\n");
    }

    private static void appendOpenings(SppService self, StringBuilder java, List<IServiceBodyStatement> statements,
                                       String frame, int indent) {
        for (var statement : statements) {
            if (statement instanceof ConditionalBlock branch) {
                var yes = new StringBuilder();
                var no = new StringBuilder();
                appendOpenings(self, yes, branch.getThenStatements(), frame, indent + 4);
                appendOpenings(self, no, branch.getElseStatements(), frame, indent + 4);
                if (yes.isEmpty() && no.isEmpty()) continue;
                String condition = new com.servpp.lang.models.app.expr.NumericJavaRenderer(self).condition(branch.getCondition());
                indent(self, java, indent).append("if (").append(condition).append(") {\n").append(yes);
                if (!no.isEmpty()) indent(self, java, indent).append("} else {\n").append(no);
                indent(self, java, indent).append("}\n");
            } else if (statement instanceof SppServiceCall call && "AT".equals(planMode(self, call)))
                java.append(RepoWriteEmit.openings(call.getCallee(), call, frame, " ".repeat(indent)));
            else if (statement instanceof TransactionBlock nested && "REQUIRED".equals(nested.getPropagation()))
                appendOpenings(self, java, self.transactionStatementsInSourceOrder(nested), frame, indent);
        }
    }

    /**
     * The call entry at {@code index} of a LocalTx block, or with {@code parallel} (APP {@code ordinaryUpdates:
     * PARALLEL} on a source block) the run of consecutive prepared ordinary updates starting there as one
     * {@link com.servpp.service.ngr.LocalBlocks#parallel} batch. Returns the index after what was emitted.
     */
    static int appendLocalEntries(SppService self, StringBuilder java, List<TxEntry> entries, int index, int indent, String tx, String q,
                                  String resource, String mode, boolean parallel) {
        List<SppServiceCall> batch = new ArrayList<>();
        if (parallel)
            for (int next = index; next < entries.size() && !entries.get(next).opaque() && preparedOrdinaryUpdate(self, entries.get(next).call()); next++)
                batch.add(entries.get(next).call());
        if (batch.size() < 2) {
            appendLocalCall(self, java, entries.get(index).call(), indent, tx, q, true, resource, mode);
            return index + 1;
        }
        appendLocalParallel(self, java, batch, indent, tx, q, resource, mode);
        return index + batch.size();
    }

    /**
     * Consecutive prepared ordinary updates of a LocalTx block batched by the update scheduler: each runs its
     * {@code $body(tx, ...)} on a worker (business numbers assigned first, on the caller's thread); all of them finish
     * before the block goes on, in no fixed order.
     */
    static void appendLocalParallel(SppService self, StringBuilder java, List<SppServiceCall> batch, int indent, String tx, String q,
                                    String resource, String mode) {
        TxEmit.indent(self, java, indent).append(LB).append(".parallel(").append(q == null ? "null" : q);
        for (var call : batch) {
            var callee = call.getCallee();
            String numbers = numbering(self, call);
            java.append(",\n");
            TxEmit.indent(self, java, indent + 4).append("new ").append(LB).append(".Update(").append(callee.getFuncName())
                    .append(", new Object[]{ ").append(joinScenarioArguments(self, call)).append(" }, ")
                    .append(numbers.isEmpty() ? "null" : "() -> {" + numbers + " }").append(", () -> {\n");
            appendLocalCall(self, java, call, indent + 8, tx, q, false, resource, mode);
            TxEmit.indent(self, java, indent + 4).append("})");
        }
        java.append(");\n");
    }

    /** The business numbers a prepared update's arguments draw before it runs (statements on one line). */
    static String numbering(SppService self, SppServiceCall call) {
        var callee = call.getCallee();
        var numbers = new StringBuilder();
        if (preparedOrdinaryUpdate(self, call) && callee.getScopeItem() != null)
            for (var number : callee.getScopeItem().getBusinessNumbers())
                numbers.append(" com.servpp.service.runtime.BusinessNumbering.assign(").append(call.getSppParameterList().get(number.target().argumentIndex()).getNameCall())
                        .append(", \"").append(number.target().getObjectIdPath()).append("\", \"").append(number.prefix()).append("\");");
        return numbers.toString();
    }

    /**
     * One call of a LocalTx block: an update runs as {@code $body(tx, ...)} (a quantum block wraps it in the frame's
     * {@code call} with its call-site bounds), a plain read through its interface with its arguments restored if the
     * block fails; failures record the call as their origin. {@code numbering}: assign business numbers first (a block
     * entry; an update inside a branch or checked body never did).
     */
    static void appendLocalCall(SppService self, StringBuilder java, SppServiceCall call, int indent, String tx, String q, boolean numbering) {
        appendLocalCall(self, java, call, indent, tx, q, numbering, null, "LOCAL");
    }

    /** As above; an update naming another resource than {@code resource} (non-null) checks it shares the LocalTx's data source. */
    static void appendLocalCall(SppService self, StringBuilder java, SppServiceCall call, int indent, String tx, String q, boolean numbering, String resource, String mode) {
        var callee = call.getCallee();
        String bodyTx = resource != null && !plainRead(self, call) && !resource.equals(callee.getTransactionResourceIdLiteral())
                ? tx + ("LOCAL".equals(mode) ? ".shared(" : ".alongside(") + callee.getFuncName()
                + (XA_AT_MODES.contains(mode) ? ", \"" + mode + "\"" : "") + ")" : tx;
        if (numbering && preparedOrdinaryUpdate(self, call) && callee.getScopeItem() != null)
            for (var number : callee.getScopeItem().getBusinessNumbers())
                TxEmit.indent(self, java, indent).append("com.servpp.service.runtime.BusinessNumbering.assign(")
                        .append(call.getSppParameterList().get(number.target().argumentIndex()).getNameCall()).append(", \"")
                        .append(number.target().getObjectIdPath()).append("\", \"").append(number.prefix()).append("\");\n");
        String args = call.getSppParameterList().stream().map(SppParameter::getNameCall).collect(Collectors.joining(", "));
        String capture = "com.servpp.service.ngr.ArgumentRestore.capture(" + args + ")";
        String restore = args.isEmpty() ? "" : "ATOMIC_CALCULATE".equals(kind(callee))
                ? "com.servpp.service.ngr.SagaStageImages.beforeCalculation(" + tx + ", " + capture + "); "
                : tx + ".onRollback(" + capture + "); ";
        var position = self.sourceOf(call);
        String invocation;
        if (plainRead(self, call) || !callee.hasLocalTxBody()) invocation = restore + scenarioInvocation(self, call);
        else {
            if (call.getSharedPlayerBindings().isEmpty()) invocation = callee.getFuncName() + ".$body(" + bodyTx + (args.isEmpty() ? "" : ", " + args) + ");";
            else {
                // A role passed to a parameter of its player: the update runs on the projected role arguments,
                // the caller's own arguments are restored if the block fails.
                String receiver = callee.getFuncName() + ".$body";
                invocation = restore + SharedPlayerBinding.invocation(receiver, call.getSppParameterList().stream().map(SppParameter::getNameCall).toList(),
                        callee.getServiceBody().getSppLocalVarList(), call.getSharedPlayerBindings(), false)
                        .replace("$sppRoleArgs -> " + receiver + "(", "$sppRoleArgs -> " + receiver + "(" + bodyTx + ", ") + ";";
            }
            if (position != null)
                invocation = "com.servpp.service.trace.ExecutionTrace.at(\"" + position.id() + "\", () -> { " + invocation + " });";
        }
        // Constraints are validated under the call-site bounds right after the body, the schedules run after it.
        boolean managed = !plainRead(self, call) && managed(callee);
        String arguments = "new Object[]{" + args + "}";
        if (managed && QuantumEmit.hasQuantumConstraints(callee))
            invocation = LB + ".managed(" + callee.getFuncName() + ", " + arguments + ", () -> { " + invocation + " });";
        else if (managed)
            invocation = "com.servpp.service.runtime.ScheduledServices.managedCall(" + callee.getFuncName() + ", () -> { " + invocation + " });";
        if (q != null)
            invocation = q + ".call(" + callee.getFuncName() + ", " + callFlags(self, call) + ", "
                    + (call.getQuantumBounds().isEmpty() ? "null" : QuantumEmit.quantumBoundsExpression(self, call)) + ", () -> { " + invocation + " });";
        if (managed && !getScheduleInterface(callee).isEmpty())
            invocation = invocation + " " + LB + ".schedules(" + callee.getFuncName() + ", " + arguments + ");";
        TxEmit.indent(self, java, indent).append("try {\n");
        TxEmit.indent(self, java, indent + 4).append(SppSourcePosition.wrap(position, invocation));
        if (java.charAt(java.length() - 1) != '\n') java.append('\n');
        TxEmit.indent(self, java, indent).append("} catch (RuntimeException | Error $sppCallFailure) { com.servpp.service.transaction.TransactionFailureHandling.recordOrigin($sppCallFailure, \"")
                .append(SppSourcePosition.escapeJava(callee.getDomainName() + "." + callee.getFuncName())).append("\", \"")
                .append(SppSourcePosition.escapeJava(callee.getTransactionResourceIdLiteral())).append("\", \"EXECUTION\"); throw $sppCallFailure; }\n");
    }

    /** A nested block that does not join (REQUIRES_NEW / NESTED, or any nested block of an unplanned block). */
    static boolean independentEntry(TxEntry entry) {
        return entry.opaque() && entry.statement() instanceof TransactionBlock && !entry.joinedChecks();
    }

    static String entryMode(SppService self, TxEntry entry) {
        return entry.opaque() ? "AT" : planMode(self, entry.call());
    }

    /**
     * A source block whose calls use several transaction modes: stages fixed here (ready updates grouped by mode with
     * the quantum stage first, every other call a stage of its own, independent nested blocks between segments). At run
     * time the LOCAL and XA stages share one LocalTx per data source committed after the others, and committed AT / SAGA
     * stages are compensated by row images ({@link com.servpp.service.ngr.LocalBlocks#staged}).
     */
    static void appendStagedGroup(SppService self, StringBuilder java, TransactionBlock block, List<IServiceBodyStatement> top,
                                  List<TxEntry> entries, int indent) {
        List<String> objects = new ArrayList<>();
        for (var statement : top) objects.addAll(entryObjects(self, statement));
        if (entries.stream().anyMatch(e -> e.statement() instanceof ConditionalBlock)
                && conditionalStages(self, java, block, top, entries, objects, indent)) return;
        List<List<TxEntry>> stages = new ArrayList<>();
        List<String> stageModes = new ArrayList<>();
        List<TxEntry> ready = new ArrayList<>();
        for (var entry : entries) {
            if (!entry.opaque() && (preparedOrdinaryUpdate(self, entry.call()) || quantumEntry(self, entry))) { ready.add(entry); continue; }
            readyStages(self, ready, stages, stageModes);
            stages.add(List.of(entry));
            stageModes.add(independentEntry(entry) ? null : entryMode(self, entry));
        }
        readyStages(self, ready, stages, stageModes);
        if (localStages(self, block, stages, stageModes)) {
            appendLocalStages(self, java, block, top, stages, stageModes, objects, indent);
            return;
        }
        throw unsupported(self, "staged block (modes " + stageModes + ")");
    }

    /**
     * EXT-4. Run the transfers together, then the prepared ordinary writes, then the conditional
     * statements. Both branches stay inside the final AT transaction. The stage owns its frame.
     */
    private static boolean conditionalStages(SppService self, StringBuilder java, TransactionBlock block,
                                             List<IServiceBodyStatement> top, List<TxEntry> entries,
                                             List<String> objects, int indent) {
        List<TxEntry> transfers = new ArrayList<>(), ordinary = new ArrayList<>();
        for (var entry : entries) {
            if (entry.opaque() && !(entry.statement() instanceof ConditionalBlock)) return false;
            switch (entryMode(self, entry)) {
                case "QUANTUM" -> transfers.add(entry);
                case "AT" -> ordinary.add(entry);
                default -> { return false; }
            }
        }
        if (transfers.isEmpty()) return false;
        // Preserve source order among the prepared writes and among the calculations and branches.
        ordinary.sort(Comparator.comparing(e -> e.opaque() || !preparedOrdinaryUpdate(self, e.call())));
        var calls = localBlockUpdates(self, block, top, ordinary, false, "AT");
        if (calls == null || !localStages(self, block, List.of(transfers), List.of("QUANTUM"))) return false;
        appendLocalStages(self, java, block, top, List.of(transfers, ordinary), List.of("QUANTUM", "AT"),
                objects, indent, calls);
        return true;
    }

    /**
     * Whether a staged block runs as generated LocalTx stages ({@link com.servpp.service.ngr.LocalBlocks#staged}): no
     * independent nested block, every stage of a local mode (LOCAL, AT, XA, QUANTUM) or SAGA (one stage per resource,
     * committing on its own). A calculation is a separate stage after settlement. Resource aliases in a LOCAL
     * stage must resolve to one data source (checked by LocalBlocks and LocalTx.shared).
     */
    static boolean localStages(SppService self, TransactionBlock block, List<List<TxEntry>> stages, List<String> stageModes) {
        for (int index = 0; index < stages.size(); index++) {
            String mode = stageModes.get(index);
            if (mode == null || !"LOCAL".equals(mode) && !"SAGA".equals(mode) && !LOCAL_TX_MODES.contains(mode)) return false;
            for (var entry : stages.get(index)) {
                if (entry.opaque() || entry.call().getCallee() == null) return false;
                if (plainRead(self, entry.call())) {
                    if (!"ATOMIC_CALCULATE".equals(kind(entry.call().getCallee()))) return false;
                    continue;
                }
                if (!localUpdate(self, entry.call(), mode)) return false;
            }
        }
        return true;
    }

    /**
     * See {@link #localStages}: each stage is a LocalTx block; the runtime commits them in order (LOCAL / XA stages on
     * one shared LocalTx, last) and reverses on failure. A stage's updates on more than one data source are rejected
     * for XA / AT by {@link #appendLocalPlan}; the runtime also rejects LOCAL / XA stages on two data sources.
     */
    static void appendLocalStages(SppService self, StringBuilder java, TransactionBlock block, List<IServiceBodyStatement> top,
                                  List<List<TxEntry>> stages, List<String> stageModes, List<String> objects, int indent) {
        appendLocalStages(self, java, block, top, stages, stageModes, objects, indent, null);
    }

    private static void appendLocalStages(SppService self, StringBuilder java, TransactionBlock block,
                                          List<IServiceBodyStatement> top, List<List<TxEntry>> stages,
                                          List<String> stageModes, List<String> objects, int indent, LocalCalls conditional) {
        TxEmit.indent(self, java, indent).append(TransactionCoordinatorEmit.stagedCall(self, block, stageModes))
                .append("com.servpp.service.transaction.TransactionPropagation.")
                .append(block.getPropagation()).append(", new Object[]{").append(String.join(", ", objects)).append("}");
        for (int index = 0; index < stages.size(); index++) {
            var members = stages.get(index);
            boolean branch = conditional != null && "AT".equals(stageModes.get(index));
            var writes = branch ? conditional.updates().stream()
                    : members.stream().map(TxEntry::call).filter(call -> !plainRead(self, call));
            String updates = writes.map(call -> call.getCallee().getFuncName()).distinct().collect(Collectors.joining(", "));
            if (!branch && updates.isEmpty()) {
                String writer = memberStageWriter(self, members, stages);
                if (writer != null) updates = writer;
            }
            java.append(",\n");
            TxEmit.indent(self, java, indent + 4).append("new ").append(LB).append(".Stage(").append(MODE).append(stageModes.get(index))
                    .append(", new Service[]{").append(updates).append("}, () -> {\n");
            if (branch) appendLocalBlock(self, java, top, members, conditional, false, indent + 4, "AT", true, false);
            else appendLocalPlan(self, java, top, members, indent + 4, stageModes.get(index), true, block.isParallelOrdinaryUpdates(), false);
            TxEmit.indent(self, java, indent + 4).append("})");
        }
        java.append(");\n");
    }

    static void readyStages(SppService self, List<TxEntry> ready, List<List<TxEntry>> stages, List<String> stageModes) {
        if (ready.isEmpty()) return;
        Map<String, List<TxEntry>> groups = new LinkedHashMap<>();
        for (var entry : ready) groups.computeIfAbsent(planMode(self, entry.call()), ignored -> new ArrayList<>()).add(entry);
        var quantum = groups.remove("QUANTUM");
        if (quantum != null) { stages.add(quantum); stageModes.add("QUANTUM"); }
        groups.forEach((mode, members) -> {
            if (!"SAGA".equals(mode)) { stages.add(members); stageModes.add(mode); return; }
            // A SAGA stage commits once per transaction resource.
            Map<String, List<TxEntry>> byResource = new LinkedHashMap<>();
            for (var entry : members)
                byResource.computeIfAbsent(entry.call().getCallee().getTransactionResourceIdLiteral(), ignored -> new ArrayList<>()).add(entry);
            byResource.values().forEach(group -> { stages.add(group); stageModes.add(mode); });
        });
        ready.clear();
    }

    /** A block of TCC mode (declared, or an update of the block planned as TCC). */
    static boolean tccBlock(SppService self, TransactionBlock block, List<TxEntry> entries) {
        if ("TCC".equals(block.getDeclaredMode())) return true;
        for (var entry : entries)
            if (!entry.opaque() && entry.call().getCallee() != null && isUpdate(self, entry.call()) && "TCC".equals(planMode(self, entry.call())))
                return true;
        return false;
    }

    /**
     * A declared SAGA block of an app without a transactions policy, emitted as generated stages
     * ({@link com.servpp.service.ngr.LocalBlocks#staged}): its updates, one stage per transaction resource in call order,
     * each committing on its own LocalTx; a later failure reverses committed stages (quantum by reverse transfers; a
     * committed local stage by automatic technical compensation from row images).
     * Consecutive updates on one resource share a stage (calls keep their order). Only blocks of SAGA updates; returns
     * whether it was emitted.
     */
    static boolean sagaStages(SppService self, StringBuilder java, TransactionBlock block, List<IServiceBodyStatement> top,
                              List<TxEntry> entries, int indent) {
        List<List<TxEntry>> stages = new ArrayList<>();
        String last = null;
        for (var entry : entries) {
            if (entry.opaque() || entry.call().getCallee() == null || !localUpdate(self, entry.call(), "SAGA")) return false;
            String resource = entry.call().getCallee().getTransactionResourceIdLiteral();
            if (!resource.equals(last)) stages.add(new ArrayList<>());
            stages.get(stages.size() - 1).add(entry);
            last = resource;
        }
        if (stages.isEmpty()) return false;
        List<String> objects = new ArrayList<>();
        for (var statement : top) objects.addAll(entryObjects(self, statement));
        List<String> modes = new ArrayList<>();
        for (int index = 0; index < stages.size(); index++) modes.add("SAGA");
        appendLocalStages(self, java, block, top, stages, modes, objects, indent);
        return true;
    }

    /** The runtime validation of a declared block without a transaction policy, decided here. */
    static String unplannedConflict(SppService self, TransactionBlock block, List<TxEntry> entries) {
        String mode = block.getDeclaredMode();
        if (mode == null) return null;
        if (entries.isEmpty()) return "Empty declared transaction " + mode + " group";
        for (var entry : entries) {
            if (entry.opaque()) continue;
            var callee = entry.call().getCallee();
            String kind = kind(callee);
            if ("SCENARIO".equals(kind)) return "TRANSACTION_REQUIRES_ATOMIC_SERVICES";
            if ("ATOMIC_QUERY".equals(kind) || "ATOMIC_CHECK".equals(kind) || "ATOMIC_CALCULATE".equals(kind)) continue;
            if (!mode.equals(callee.getTransactionModeName()))
                return "Declared transaction " + mode + " conflicts with service " + callee.getDeploymentServiceName() + " mode " + callee.getTransactionModeName();
        }
        return null;
    }

    static String stringArray(List<String> values) {
        return "new String[]{" + values.stream().map(value -> "\"" + SppSourcePosition.escapeJava(value) + "\"").collect(Collectors.joining(", ")) + "}";
    }

    /** A block body in a new Java method/lambda boundary: outer block labels cannot be crossed. */
    static void appendFreshBlock(SppService self, StringBuilder java, List<IServiceBodyStatement> statements, int indent) {
        var outer = new java.util.ArrayDeque<>(self.scenarioBlocks);
        self.scenarioBlocks.clear();
        try {
            TxEmit.appendScenarioBlock(self, java, statements, indent);
        } finally {
            self.scenarioBlocks.clear();
            self.scenarioBlocks.addAll(outer);
        }
    }

    /** The code of one block entry or parallel group member that is run as a unit. */
    public static void appendExecutorBody(SppService self, StringBuilder java, IServiceBodyStatement statement, int indent) {
        if (statement instanceof TransactionFailureBlock || statement instanceof TryBlock || statement instanceof ScenarioThrow) {
            TxEmit.appendScenarioStatement(self, java, statement, indent);
        } else if (statement instanceof SppServiceCall serviceCall) {
            if (TxEmit.isCheckCall(self, serviceCall)) appendFreshBlock(self, java, List.of(serviceCall), indent);
            else {
                TxEmit.indent(self, java, indent).append(SppSourcePosition.wrap(self.sourceOf(serviceCall), TxEmit.scenarioInvocation(self, serviceCall) + ";"));
                if (java.charAt(java.length() - 1) != '\n') java.append('\n');
            }
        } else if (statement instanceof ConditionalBlock || statement instanceof LoopBlock) {
            appendFreshBlock(self, java, List.of(statement), indent);
        } else if (statement instanceof ExecuteBlock executeBlock) {
            if ("Serial".equals(executeBlock.getUpperType())) appendFreshBlock(self, java, executeBlock.getExecuteCallList(), indent);
            else appendConcurrently(self, java, executeBlock.getExecuteCallList(), indent);
        } else if (statement instanceof TransactionBlock transactionBlock) {
            TxEmit.appendTransactionGroup(self, java, transactionBlock, indent, true);
        }
    }

    static void appendConcurrently(SppService self, StringBuilder java, List<IServiceBodyStatement> statements, int indent) {
        TxEmit.indent(self, java, indent).append("com.servpp.service.ngr.ParallelGroup.concurrently(");
        if (statements != null)
            for (int i = 0; i < statements.size(); i++) {
                java.append(i == 0 ? "() -> {\n" : ", () -> {\n");
                appendExecutorBody(self, java, statements.get(i), indent + 4);
                TxEmit.indent(self, java, indent).append("}");
            }
        java.append(");\n");
    }

    public static void appendExecuteGroup(SppService self, StringBuilder java, String groupType, List<IServiceBodyStatement> statements, int indent, boolean execute) {
        if ("Serial".equals(groupType)) TxEmit.appendScenarioBlock(self, java, statements, indent);
        else appendConcurrently(self, java, statements, indent);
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
