package com.servpp.lang.models;

import com.servpp.lang.lint.CompilerDiagnostics;
import com.servpp.lang.models.app.PushGroup;
import com.servpp.lang.models.app.expr.*;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Checks placement after business typing has resolved the referenced fields and calls. */
final class PushGroupChecks {
    private PushGroupChecks() { }

    static void validate(SppDomain domain, List<String> errors) {
        var rules = domain.getRuleBlock();
        var services = new LinkedHashMap<String, SppService>();
        for (var unit : domain.getMapsOfClass().values()) {
            if (unit instanceof SppService service && (service.isDeclaredQuantumService() || groupCalculate(rules, service))
                    && service.hasBusinessImplementation()) services.put(service.getFuncName(), service);
        }
        var owners = new LinkedHashMap<String, PushGroup>();
        var groupNames = new LinkedHashSet<String>();
        for (var group : rules.getPushGroups()) {
            var position = domain.sourceOf(group);
            if (!groupNames.add(group.name()))
                report(errors, position, true, "PUSH_GROUP_DUPLICATE", "Duplicate push group " + group.name());
            var members = new LinkedHashSet<String>();
            for (String member : group.services()) {
                if (!services.containsKey(member)) {
                    report(errors, position, true, "PUSH_GROUP_SERVICE", "Expected a quantum update or a calculate with a body: " + member);
                } else if (!members.add(member)) {
                    report(errors, position, true, "PUSH_GROUP_SERVICE", "Duplicate service in " + group.name() + ": " + member);
                } else if (owners.putIfAbsent(member, group) != null) {
                    report(errors, position, rules.getStrictPushdown() != null, "PUSH_GROUP_MULTIPLE_HOMES",
                            member + " is declared in both " + owners.get(member).name() + " and " + group.name());
                }
            }
        }

        // a calculate runs in the group only as a scheduled step of a member (the matcher round computes inside
        // QService, then a quantum update moves the positions). A step runs in the command of the member that schedules
        // it, so the application never calls it as an entry point.
        var called = new LinkedHashSet<String>();
        for (var unit : domain.getMapsOfClass().values())
            if (unit instanceof SppScenario scenario) scenarioCalls(scenario.getServiceBody().getSppServiceCallList(), called);
        var looped = new LinkedHashSet<String>();
        for (var unit : domain.getMapsOfClass().values())
            if (unit instanceof SppScenario scenario) loopCalls(scenario.getServiceBody().getSppServiceCallList(), looped);
        for (var group : rules.getPushGroups()) {
            for (String member : group.services()) {
                var service = services.get(member);
                if (service == null) continue;
                if (looped.contains(member))
                    report(errors, domain.sourceOf(group), true, "PUSH_GROUP_SERVICE", member + " of " + group.name()
                            + " is called inside a scenario loop; a push group member runs once per command, never per loop item");
                if (!service.isDeclaredQuantumService() && !step(rules, group, member))
                    report(errors, domain.sourceOf(group), true, "PUSH_GROUP_SERVICE", "Calculate " + member
                            + " in " + group.name() + " runs only as a scheduled step: schedule it after a member of the group");
                else if (step(rules, group, member) && called.contains(member))
                    report(errors, domain.sourceOf(group), true, "PUSH_GROUP_SERVICE", member + " is a scheduled step of "
                            + group.name() + " and runs in the command of the member that schedules it; a scenario cannot call it");
            }
        }

        for (var entry : rules.getPushRollbackChecks().entrySet()) {
            var trigger = services.get(entry.getKey());
            var check = domain.getSppClass(com.servpp.lang.general.NameUtil.firstToLowerCase(entry.getValue(), false));
            if (!owners.containsKey(entry.getKey()) || !(check instanceof SppService service)
                    || service.getServiceType() != com.servpp.lang.general.IConstance.ServiceType.check
                    || !service.hasBusinessImplementation()) {
                errors.add("Push rollback requires a pushed service and an atomic check: " + entry);
            } else {
                com.servpp.lang.models.app.ServiceScheduleBindings.arguments(trigger, service, errors);
            }
        }

        boolean strict = rules.getStrictPushdown() != null;
        var usage = new LinkedHashMap<SppClass, Set<String>>();
        var mutable = new LinkedHashSet<SppClass>();
        for (var entry : services.entrySet()) {
            String name = entry.getKey();
            var service = entry.getValue();
            var facts = new Facts();
            facts.scan(service);
            facts.structures.forEach(type -> usage.computeIfAbsent(type, ignored -> new LinkedHashSet<>()).add(name));
            mutable.addAll(facts.mutable);
            if (!owners.containsKey(name) && facts.quantumControl()) {
                report(errors, location(domain, service), strict, "PUSH_GROUP_QUANTUM_CONTROL",
                        name + " uses a quantum value to select control flow. Declare a push group for this service.");
            }
        }

        for (var type : mutable) {
            var users = usage.get(type);
            var placements = new LinkedHashSet<PushGroup>();
            users.forEach(user -> placements.add(owners.get(user)));
            if (placements.size() <= 1) continue;
            var first = placements.stream().filter(group -> group != null).findFirst().orElseThrow();
            var assignments = users.stream().map(user -> user + " (" + (owners.get(user) == null
                    ? "application" : owners.get(user).name()) + ")").toList();
            // Completeness: every operation that touches the sink's state must be pushed down with it,
            // otherwise part of the state is served outside the sink. Always an error, whatever check pushdown strict says.
            report(errors, domain.sourceOf(first), true, "PUSH_GROUP_STRUCTURE_HOME",
                    "Incomplete pushdown for APP `push group " + first.name() + "` under PHY " + SinkPhyChecks.describePhy(domain)
                            + ": services sharing " + type.getName() + " must execute together: " + String.join(", ", assignments));
        }

        for (var schedule : rules.getSchedules()) {
            for (String trigger : schedule.triggers()) {
                var triggerGroup = owners.get(trigger);
                var targetGroup = owners.get(schedule.service());
                if (triggerGroup != targetGroup) {
                    var pushed = triggerGroup != null ? triggerGroup : targetGroup;
                    report(errors, domain.sourceOf(schedule), true, "PUSH_GROUP_SCHEDULE_HOME",
                            "Incomplete pushdown for APP `push group " + pushed.name() + "` under PHY " + SinkPhyChecks.describePhy(domain)
                                    + ": scheduled service " + schedule.service() + " and trigger " + trigger + " must execute together.");
                }
            }
        }
    }

    private static SppSourcePosition location(SppDomain domain, SppService service) {
        for (var statement : service.getDeclaredJavaStatements()) {
            var position = domain.sourceOf(statement);
            if (position != null) return position;
        }
        return domain.sourceOf(service);
    }

    private static void report(List<String> errors, SppSourcePosition position, boolean error,
                               String code, String message) {
        if (position == null) position = new SppSourcePosition("<source>", 1, 1);
        var file = new File(position.file());
        if (error) {
            CompilerDiagnostics.error(code, file, position.line(), position.column(), message, "Check the APP push group.");
            errors.add(file + ":" + position.line() + ":" + position.column() + " [" + code + "] " + message);
        } else {
            CompilerDiagnostics.warning(code, file, position.line(), position.column(), message);
        }
    }

    private static final class Facts {
        private final Set<SppClass> structures = new LinkedHashSet<>();
        private final Set<SppClass> mutable = new LinkedHashSet<>();
        private final Set<SppService> visited = new LinkedHashSet<>();
        private final Set<SppLocalVar> conditions = new LinkedHashSet<>();
        private final Map<SppLocalVar, Set<SppLocalVar>> assignments = new LinkedHashMap<>();

        private void scan(SppService service) {
            if (visited.add(service)) statements(service.getDeclaredJavaStatements());
        }

        private void statements(List<IJavaStatement> statements) {
            if (statements == null) return;
            for (var statement : statements) {
                switch (statement) {
                    case CalculationRule rule -> {
                        conditions.addAll(reads(rule.getCondition()));
                        statements(rule.getWhenTrue());
                        statements(rule.getWhenFalse());
                    }
                    case CalculationControl control -> {
                        var inputs = reads(control.condition);
                        if (control.kind == CalculationControl.Kind.LOCAL) assign(control.local, inputs);
                        else conditions.addAll(inputs);
                        control.pickKeys.forEach(key -> conditions.addAll(reads(key.match())));
                        statements(control.children());
                    }
                    case CalculationServiceCall call -> {
                        call.resolvedArguments.forEach(this::reads);
                        if (call.callee != null) scan(call.callee);
                    }
                    case QuantumTransferStatement transfer -> {
                        reads(transfer.source());
                        reads(transfer.destination());
                        reads(transfer.amount());
                    }
                    case RequireStatement require -> {
                        var dependencies = reads(require.getCondition());
                        if (!require.isQuantumConstraint()) conditions.addAll(dependencies);
                        reads(require.getRejectionCode());
                    }
                    case IOperationExpression operation when operation.getOperation() instanceof IAssignOperation
                            && operation.getLeft() instanceof CalculationReference target -> {
                        reads(target);
                        var field = target.field == null ? target.root : target.field;
                        if (field instanceof SppField member && !member.isQuantum() && member.getParent() != null)
                            mutable.add(member.getParent());
                        assign(field, reads(operation.getRight()));
                    }
                    case IExpression expression -> reads(expression);
                    default -> { }
                }
            }
        }

        private void assign(SppLocalVar field, Set<SppLocalVar> dependencies) {
            if (field != null) assignments.computeIfAbsent(field, ignored -> new LinkedHashSet<>()).addAll(dependencies);
        }

        private boolean quantumControl() {
            var remaining = new ArrayList<>(conditions);
            var seen = new LinkedHashSet<SppLocalVar>();
            while (!remaining.isEmpty()) {
                var field = remaining.removeLast();
                if (field instanceof SppField member && member.isQuantum()) return true;
                if (seen.add(field)) remaining.addAll(assignments.getOrDefault(field, Set.of()));
            }
            return false;
        }

        private Set<SppLocalVar> reads(IExpression expression) {
            var fields = new LinkedHashSet<SppLocalVar>();
            expression(expression, fields);
            return fields;
        }

        private void expression(IExpression expression, Set<SppLocalVar> fields) {
            switch (expression) {
                case CalculationReference ref -> {
                    var field = ref.field == null ? ref.root : ref.field;
                    if (field != null) fields.add(field);
                    if (field instanceof SppField member && !member.isQuantum() && member.getParent() != null) {
                        structures.add(member.getParent());
                        if (member.getArrayDimension() > 0) mutable.add(member.getParent());
                    }
                }
                case ArrayExpression array -> {
                    expression(array.source, fields);
                    var predicate = reads(array.condition);
                    conditions.addAll(predicate);
                    fields.addAll(predicate);
                }
                case IOperationExpression operation -> {
                    expression(operation.getLeft(), fields);
                    expression(operation.getRight(), fields);
                }
                case CalculationFunction function -> function.getArguments().forEach(value -> expression(value, fields));
                case ConditionalExpression conditional -> {
                    conditions.addAll(reads(conditional.getCondition()));
                    expression(conditional.getCondition(), fields);
                    expression(conditional.getWhenTrue(), fields);
                    expression(conditional.getWhenFalse(), fields);
                }
                case ParticipantConstruction construction -> construction.getElements().forEach(value -> expression(value, fields));
                case EnumConstruction construction -> expression(construction.getCode(), fields);
                case null, default -> { }
            }
        }
    }

    /** A calculate named in a push group: a scheduled step that computes inside QService (a matcher round). */
    static boolean groupCalculate(com.servpp.lang.models.app.RuleBlock rules, SppService service) {
        return service.getServiceType() == com.servpp.lang.general.IConstance.ServiceType.calculate
                && rules.getPushGroups().stream().anyMatch(group -> group.services().contains(service.getFuncName()));
    }

    /** A member the APP schedules after members of the same group: it runs in their command, never as an entry. */
    public static boolean step(com.servpp.lang.models.app.RuleBlock rules, PushGroup group, String member) {
        return rules.getSchedules().stream().anyMatch(schedule -> schedule.service().equals(member)
                && !schedule.triggers().isEmpty() && group.services().containsAll(schedule.triggers()));
    }

    /** The services called inside scenario loops. */
    private static void loopCalls(List<? extends IServiceBodyStatement> statements, Set<String> called) {
        if (statements == null) return;
        for (var statement : statements) {
            if (statement instanceof LoopBlock loop) {
                for (var call : ScenarioLoopRules.calls(loop.getBody()))
                    if (call.getCallee() != null) called.add(call.getCallee().getFuncName());
            } else if (statement instanceof SppServiceCall call) loopCalls(call.getGuardStatements(), called);
            else if (statement instanceof TryBlock block) {
                loopCalls(block.getTryStatements(), called);
                loopCalls(block.getCatchStatements(), called);
            } else if (statement instanceof ServiceBaseBody block) loopCalls(block.getSppServiceCallList(), called);
        }
    }

    private static void scenarioCalls(List<? extends IServiceBodyStatement> statements, Set<String> called) {
        if (statements == null) return;
        for (var statement : statements) {
            switch (statement) {
                case SppServiceCall call -> {
                    if (call.getCallee() != null) called.add(call.getCallee().getFuncName());
                    scenarioCalls(call.getGuardStatements(), called);
                }
                case TryBlock block -> {
                    scenarioCalls(block.getTryStatements(), called);
                    scenarioCalls(block.getCatchStatements(), called);
                }
                case ConditionalBlock block -> {
                    scenarioCalls(block.getThenStatements(), called);
                    scenarioCalls(block.getElseStatements(), called);
                }
                case ExecuteBlock block -> scenarioCalls(block.getExecuteCallList(), called);
                case TransactionBlock block -> scenarioCalls(block.getTransactionCallList(), called);
                default -> { }
            }
        }
    }
}
