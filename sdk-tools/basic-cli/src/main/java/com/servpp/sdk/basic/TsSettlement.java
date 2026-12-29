package com.servpp.sdk.basic;

import com.servpp.lang.models.*;
import com.servpp.lang.models.app.expr.*;
import com.servpp.sdk.CompilationException;

import java.util.*;

import static com.servpp.sdk.basic.SpringDomainEmitter.variable;
import static com.servpp.sdk.basic.TsNestEmitter.*;

final class TsSettlement {
    private final TsRoles roles;

    TsSettlement(TsRoles roles) {
        this.roles = roles;
    }

    private record Position(String expression, int scale) { }
    private record Member(String variable, SppClass model, String source, boolean perRow) { }

    private static final class TransferPlan {
        final StringBuilder maps = new StringBuilder();
        final StringBuilder prelude = new StringBuilder();
        final StringBuilder locks = new StringBuilder();
        // A scalar endpoint (no loop variable) is one leg per update: declared and locked once, before any loop.
        final StringBuilder scalars = new StringBuilder();
        final Map<String, Position> scalarPositions = new HashMap<>();
        // Per scalar leg, in declaration order: the guard of each transfer that uses it (null = always), so a leg is
        // locked, and needs an identity, only when a transfer that uses it executes.
        final Map<String, List<String>> scalarUses = new LinkedHashMap<>();
        final StringBuilder stages = new StringBuilder();
        final List<String> constraints = new ArrayList<>();
        int memberLoops;
        int legCount;
    }

    private record CallPlan(SppScenario scenario, SppService atomic, TsRepository repository,
                            Map<String, String> aliases, Map<String, QuantumCallBound> bounds,
                            Set<String> usedBounds, TsExpressions expressions, String fakeLegs) { }

    void emit(StringBuilder ts, String indent, SppScenario scenario, List<SppServiceCall> calls)
            throws CompilationException {
        // one update is one command: its own snapshot, its own lock/stage/apply and its own bounds on its net result.
        int legs = 0;
        for (var call : calls) {
            var transfers = new TransferPlan();
            transfers.legCount = legs;
            emitCall(ts, indent, scenario, call, transfers);
            legs = transfers.legCount;
        }
    }

    private void emitCall(StringBuilder ts, String indent, SppScenario scenario, SppServiceCall call, TransferPlan transfers)
            throws CompilationException {
        {
            var callee = call.getCallee();
            var atomic = callee.hasLocalServiceBinding() ? callee.getLocalServiceProvider() : callee;
            var repository = roles.repository(atomic.getDeclaringDomain().getName());
            if (repository == null || atomic.hasLocalServiceBinding())
                throw unsupported("quantum provider outside the local project");
            var declared = atomic.getDeclaredJavaStatements();
            if (declared == null || declared.isEmpty()) throw unsupported("empty quantum update " + atomic.getFuncName());
            // check(...) reads the values after the transfers; it runs once, before the bounds of the net result.
            var constraints = declared.stream().filter(statement -> statement instanceof RequireStatement require
                    && require.isQuantumConstraint()).map(RequireStatement.class::cast).toList();
            var statements = declared.stream().filter(statement -> !constraints.contains(statement)).toList();
            if (statements.isEmpty()) throw unsupported("quantum update without a transfer " + atomic.getFuncName());
            if (!call.getSharedPlayerBindings().isEmpty())
                throw unsupported("projected quantum update " + atomic.getFuncName());
            var bounds = new HashMap<String, QuantumCallBound>();
            for (var bound : call.getQuantumBounds()) {
                if (bounds.putIfAbsent(bound.path, bound) != null)
                    throw unsupported("repeated bounds in " + scenario.getFuncName());
            }
            var aliases = new HashMap<String, String>();
            var formals = TsScenarios.parameters(atomic);
            if (formals.size() != call.getSppParameterList().size())
                throw unsupported("quantum provider argument count on " + atomic.getFuncName());
            for (int index = 0; index < formals.size(); index++)
                aliases.put(formals.get(index).getName(), call.getSppParameterList().get(index).getName());
            String stageIndent = indent + "  ";
            String fake = roles.providerFakes() && callee.hasLocalServiceBinding() ? "$fake" + transfers.legCount : null;
            String fakeLegs = fake == null ? null : fake + "Legs";
            if (fake != null) {
                transfers.maps.append("const ").append(fake).append(" = fakeTransfers(")
                        .append(quote(callee.getDeclaringDomain().getName())).append(", ")
                        .append(quote(callee.getLocalServiceBinding().getTarget())).append(");\n");
                transfers.maps.append("const ").append(fakeLegs).append(" = new Map<string, [Leg, number]>();\n");
            }
            var plan = new CallPlan(scenario, atomic, repository, aliases, bounds, new HashSet<>(),
                    new TsExpressions(atomic, aliases), fakeLegs);
            var members = new HashMap<String, Member>();
            if (atomic.hasMemberEndpoints() || TsMembers.mutates(atomic)) {
                if (fake != null || atomic.getDeclaringDomain() != scenario.getDeclaringDomain())
                    throw unsupported("delegated or faked shared member update " + atomic.getFuncName());
                if (!containsTransfer(statements)) {
                    if (!constraints.isEmpty() || !bounds.isEmpty())
                        throw unsupported("quantum constraints without a transfer on " + atomic.getFuncName());
                    emitMemberChanges(ts, indent, atomic, plan.expressions(), aliases, statements);
                    return;
                }
                statements = emitPrelude(transfers.prelude, stageIndent, plan, statements, members);
            }
            if (fake != null) transfers.stages.append(stageIndent).append("if (").append(fake).append(" === null) {\n");
            lower(transfers, plan, stageIndent, fake == null ? stageIndent : stageIndent + "  ", statements, new HashMap<>(), members, false, List.of(), false);
            if (fake != null) emitFakeStages(transfers.stages, stageIndent, fake, fakeLegs);
            if (!plan.usedBounds().containsAll(bounds.keySet()))
                throw unsupported("a bound outside the transfer in " + scenario.getFuncName());
            for (var constraint : constraints)
                transfers.constraints.add(plan.expressions().ruleCondition(constraint.getCondition()));
        }
        ts.append(indent).append("{\n").append(transfers.prelude)
                .append(indent).append("  const $legs: Leg[] = [];\n")
                .append(transfers.maps.toString().indent(indent.length() + 2))
                .append(transfers.scalars.toString().indent(indent.length() + 2)).append(transfers.locks);
        // Legs of scalar endpoints join the lock only under the guards of the transfers that use them.
        for (var use : transfers.scalarUses.entrySet()) {
            String leg = use.getKey();
            if (use.getValue().contains(null)) {
                ts.append(indent).append("  $legs.push(").append(leg).append(");\n");
            } else {
                ts.append(indent).append("  if (").append(String.join(" || ", use.getValue().stream().map(term -> "(" + term + ")")
                        .toList())).append(") $legs.push(").append(leg).append(");\n");
            }
        }
        ts.append(indent).append("  const $settlement = new Settlement(trx);\n");
        ts.append(indent).append("  await $settlement.lock($legs);\n");
        ts.append(transfers.stages);
        if (transfers.constraints.isEmpty()) ts.append(indent).append("  await $settlement.apply();\n");
        else {
            ts.append(indent).append("  await $settlement.apply(() => {\n");
            for (var condition : transfers.constraints)
                ts.append(indent).append("    if (!(").append(condition)
                        .append(")) throw new Rejection(\"QUANTUM_CONSTRAINT_REJECTED\");\n");
            ts.append(indent).append("  });\n");
        }
        if (transfers.memberLoops > 0)
            ts.append(indent).append("  for (const remove of $removals) await remove();\n");
        ts.append(indent).append("}\n");
    }

    private static boolean containsTransfer(List<IJavaStatement> statements) {
        for (var statement : statements) {
            if (statement instanceof QuantumTransferStatement) return true;
            if (statement instanceof CalculationRule branch
                    && (containsTransfer(branch.getWhenTrue()) || containsTransfer(branch.getWhenFalse()))) return true;
            if (statement instanceof CalculationControl control && containsTransfer(control.body)) return true;
        }
        return false;
    }

    private static List<IJavaStatement> emitPrelude(StringBuilder ts, String indent, CallPlan call,
                                                     List<IJavaStatement> statements, Map<String, Member> members)
            throws CompilationException {
        int index = 0;
        for (; index < statements.size(); index++) {
            var statement = statements.get(index);
            if (statement instanceof CalculationControl local && local.kind == CalculationControl.Kind.LOCAL
                    && local.body.isEmpty() && local.local.getType() instanceof SppClass model) {
                String name = local.local.getName();
                String path = call.atomic().memberPath(name);
                TsScenarios.emitLocal(ts, indent, call.expressions(), local);
                if (path != null) {
                    String[] parts = path.split("\\.", 2);
                    String actual = call.aliases().get(parts[0]);
                    if (actual == null || parts.length != 2 || call.repository().table(model.getName()) == null)
                        throw unsupported("unbound shared member on " + call.atomic().getFuncName());
                    members.put(name, new Member("$local_" + SpringDomainEmitter.localName(name),
                            model, actual + "." + parts[1], false));
                }
            } else if (statement instanceof AssignExpression assignment) {
                var layout = TsMembers.assignment(call.atomic(), assignment);
                if (layout != null && TsMembers.addition(assignment))
                    TsMembers.emitChange(ts, indent, call.atomic(), call.expressions(), call.aliases(), layout, assignment);
                else if (layout == null && (assignment.getLeft() instanceof CalculationReference ref && ref.local
                        && !SpringDomainEmitter.readsQuantum(call.atomic(), assignment.getRight())
                        || publishesMemberNumber(call, members, assignment)))
                    ts.append(indent).append(call.expressions().assignment(assignment)).append("\n");
                else break;
            } else break;
        }
        return statements.subList(index, statements.size());
    }

    /** The built-in update rule lets a newly allocated business number leave the update through its typed facts. */
    private static boolean publishesMemberNumber(CallPlan call, Map<String, Member> members, AssignExpression assignment) {
        if (!(assignment.getRight() instanceof Reference source)) return false;
        String[] path = source.getValue().split("\\.", 2);
        var member = members.get(path[0]);
        return member != null && path.length == 2
                && call.atomic().memberNumbers.containsKey(member.model().getName() + "." + path[1]);
    }

    void emitMemberChanges(StringBuilder ts, String indent, SppService service, TsExpressions expressions,
                           Map<String, String> aliases, List<IJavaStatement> statements) throws CompilationException {
        emitMemberBlock(ts, indent, service, expressions, aliases, statements, null, Map.of());
    }

    // Walk the selected branch once. Insertions establish the keys before locking, while removals
    // must check the final balances. The closures capture the actual rows of each iteration.
    private void emitMemberBlock(StringBuilder ts, String indent, SppService service, TsExpressions expressions,
                                 Map<String, String> aliases, List<IJavaStatement> statements,
                                 CallPlan plan, Map<String, Member> enclosing) throws CompilationException {
        var members = new HashMap<>(enclosing);
        ts.append(indent).append("{\n");
        String line = indent + "  ";
        for (var statement : statements) {
            if (statement instanceof CalculationControl local && local.kind == CalculationControl.Kind.LOCAL) {
                if (plan != null && local.condition != null && SpringDomainEmitter.readsQuantum(service, local.condition))
                    throw unsupported("balance-dependent collection quantum transfer at " + local.condition.getExpr()
                            + " in " + service.getFuncName());
                TsScenarios.emitLocal(ts, line, expressions, local);
                if (!local.body.isEmpty())
                    emitMemberBlock(ts, line, service, expressions, aliases, local.body, plan, members);
            } else if (statement instanceof CalculationControl block && block.kind == CalculationControl.Kind.BLOCK
                    && block.appendTarget == null) {
                emitMemberBlock(ts, line, service, expressions, aliases, block.body, plan, members);
            } else if (statement instanceof CalculationControl each && each.kind == CalculationControl.Kind.EACH
                    && each.local.getType() instanceof SppClass model && model == each.condition.getReturnType()) {
                String variable = "$local_" + SpringDomainEmitter.localName(each.local.getName());
                ts.append(line).append("for (const ").append(variable).append(" of ")
                        .append(expressions.value(each.condition)).append(" ?? [])\n");
                var nested = new HashMap<>(members);
                if (each.condition instanceof Reference ref)
                    nested.put(each.local.getName(), new Member(variable, model, aliases.get(ref.getValue()), true));
                emitMemberBlock(ts, line, service, expressions, aliases, each.body, plan, nested);
            } else if (statement instanceof CalculationControl empty && empty.kind == CalculationControl.Kind.EMPTY) {
                continue;
            } else if (statement instanceof AssignExpression assignment && TsMembers.assignment(service, assignment) != null) {
                boolean defer = plan != null && !TsMembers.addition(assignment);
                if (defer) {
                    // The row is fixed now: the local may be reassigned before the removal runs after the settlement.
                    ts.append(line).append("{\n").append(line).append("  const $member = ")
                            .append(expressions.value(assignment.getRight())).append(";\n")
                            .append(line).append("  $removals.push(async () => {\n");
                    TsMembers.emitChange(ts, line + "    ", service, expressions, aliases, TsMembers.assignment(service, assignment),
                            assignment, "$member");
                    ts.append(line).append("  });\n").append(line).append("}\n");
                } else TsMembers.emitChange(ts, line, service, expressions, aliases, TsMembers.assignment(service, assignment), assignment);
            } else if (plan != null && statement instanceof AssignExpression assignment
                    && assignment.getLeft() instanceof CalculationReference ref && ref.local
                    && !SpringDomainEmitter.readsQuantum(service, assignment.getRight())) {
                ts.append(line).append(expressions.assignment(assignment)).append("\n");
            } else if (plan != null && statement instanceof QuantumTransferStatement transfer) {
                // The amount would be read before the lock refills the balances: refuse like the Spring target.
                if (SpringDomainEmitter.readsQuantum(service, transfer.amount()))
                    throw unsupported("balance-dependent collection quantum transfer at " + transfer.amount().getExpr()
                            + " in " + service.getFuncName());
                ts.append(line).append("{\n");
                String inner = line + "  ";
                int from = memberLeg(ts, inner, "$from", plan, transfer.source(), members);
                int to = memberLeg(ts, inner, "$to", plan, transfer.destination(), members);
                if (from != to) throw unsupported("different balance scales in " + service.getFuncName());
                ts.append(inner).append("$legs.push($from, $to);\n")
                        .append(inner).append("const $amount = ").append(expressions.decimal(transfer.amount())).append(";\n")
                        .append(inner).append("$steps.push(() => $settlement.stage($from, $to, ").append(from)
                        .append(", $amount));\n")
                        .append(line).append("}\n");
            } else if (statement instanceof CalculationRule branch) {
                if (plan != null && SpringDomainEmitter.readsQuantum(service, branch.getCondition()))
                    throw unsupported("balance-dependent member selection in " + service.getFuncName());
                ts.append(line).append("if (").append(expressions.ruleCondition(branch.getCondition())).append(")\n");
                emitMemberBlock(ts, line, service, expressions, aliases, branch.getWhenTrue(), plan, members);
                if (!branch.getWhenFalse().isEmpty()) {
                    ts.append(line).append("else\n");
                    emitMemberBlock(ts, line, service, expressions, aliases, branch.getWhenFalse(), plan, members);
                }
            } else {
                throw unsupported("statement " + (statement instanceof CalculationControl control
                        ? control.kind : statement.getClass().getSimpleName())
                        + " in shared member update " + service.getFuncName());
            }
        }
        ts.append(indent).append("}\n");
    }

    private int memberLeg(StringBuilder ts, String indent, String name, CallPlan call, Reference endpoint,
                          Map<String, Member> members) throws CompilationException {
        String[] parts = endpoint.getValue().split("\\.");
        if (parts.length != 2) throw unsupported("non-scalar transfer path " + endpoint.getValue());
        String path = call.atomic().memberPath(endpoint);
        Member member = members.get(parts[0]);
        if (path != null && endpoint instanceof CalculationReference local && local.root != null
                && local.root.getType() instanceof SppClass model) {
            String[] owner = path.split("\\.", 2);
            member = new Member("$local_" + SpringDomainEmitter.localName(parts[0]), model,
                    call.aliases().get(owner[0]) + "." + owner[1], true);
        }
        if (member != null && member.source() != null) {
            // The hydrate closure runs after the lock: it must keep this row even if the local is reassigned.
            String row = name + "$member";
            ts.append(indent).append("const ").append(row).append(" = ").append(member.variable()).append(";\n");
            return leg(ts, indent, name, call, member.model(), endpoint, member.source(), row, parts[1], true);
        }
        String actual = call.aliases().get(parts[0]);
        if (actual == null || !(call.atomic().getLocalVar(parts[0]).getType() instanceof SppClass model))
            throw unsupported("unbound transfer participant " + endpoint.getValue());
        return leg(ts, indent, name, call, model, endpoint, actual, variable(actual), parts[1], false);
    }

    private static void emitFakeStages(StringBuilder ts, String indent, String fake, String fakeLegs) {
        ts.append(indent).append("} else {\n")
                .append(indent).append("  for (const move of ").append(fake).append(") {\n")
                .append(indent).append("    const from = ").append(fakeLegs).append(".get(move.from);\n")
                .append(indent).append("    const to = ").append(fakeLegs).append(".get(move.to);\n")
                .append(indent).append("    if (!from || !to || from[1] !== to[1]) throw new Error('Invalid fake transfer paths');\n")
                .append(indent).append("    $settlement.stage(from[0], to[0], from[1], move.amount);\n")
                .append(indent).append("  }\n").append(indent).append("}\n");
    }

    private void lower(TransferPlan transfers, CallPlan call, String lockIndent, String stageIndent,
                       List<IJavaStatement> statements, Map<String, Position> positions,
                       Map<String, Member> members, boolean looped, List<String> guards, boolean tentative)
            throws CompilationException {
        members = new HashMap<>(members);
        for (var statement : statements) {
            if (statement instanceof CalculationControl pick && pick.kind == CalculationControl.Kind.PICK
                    && pick.local.getType() instanceof SppClass picked) {
                // A balance holder picked out of a collection by key: locked like a participant.
                TsScenarios.lowerPick(transfers.locks, lockIndent, call.atomic(), call.expressions(), pick);
                // Inside a loop the lock and stage passes are separate loops: each needs the picked holder in scope.
                if (looped) TsScenarios.lowerPick(transfers.stages, stageIndent, call.atomic(), call.expressions(), pick);
                members.put(pick.local.getName(), new Member("$local_" + SpringDomainEmitter.localName(pick.local.getName()) + "!",
                        picked, pick.condition instanceof Reference collection && call.aliases().get(collection.getValue()) != null
                        ? call.aliases().get(collection.getValue()) : pick.local.getName(), true));
            } else if (statement instanceof QuantumTransferStatement transfer) {
                var source = position(transfers, call, lockIndent, transfer.source(), positions, members);
                var destination = position(transfers, call, lockIndent, transfer.destination(), positions, members);
                if (source.scale() != destination.scale())
                    throw unsupported("different balance scales in " + call.scenario().getFuncName());
                // A guard of a transfer inside a loop or on a picked member is not in scope before the lock: always used.
                boolean everywhere = looped || members.values().stream().anyMatch(Member::perRow) || call.fakeLegs() != null;
                for (var leg : List.of(source.expression(), destination.expression())) {
                    var uses = transfers.scalarUses.get(leg);
                    if (uses == null) continue;
                    if (everywhere || guards.isEmpty() && !tentative) uses.add(null);
                    else {
                        var terms = new ArrayList<>(guards);
                        if (tentative) terms.add("identified(" + leg + ")");
                        uses.add(String.join(" && ", terms));
                    }
                }
                transfers.stages.append(stageIndent).append("$settlement.stage(").append(source.expression()).append(", ")
                        .append(destination.expression()).append(", ").append(source.scale()).append(", ")
                        .append(call.expressions().decimal(transfer.amount())).append(");\n");
            } else if (statement instanceof CalculationRule branch) {
                transfers.stages.append(stageIndent).append("if (").append(call.expressions().ruleCondition(branch.getCondition()))
                        .append(") {\n");
                String condition = call.expressions().ruleCondition(branch.getCondition());
                boolean unknown = SpringDomainEmitter.readsQuantum(call.atomic(), branch.getCondition());
                var whenTrue = new ArrayList<>(guards);
                if (!unknown) whenTrue.add(condition);
                lower(transfers, call, lockIndent, stageIndent + "  ", branch.getWhenTrue(), positions, members, looped,
                        whenTrue, tentative || unknown);
                if (!branch.getWhenFalse().isEmpty()) {
                    transfers.stages.append(stageIndent).append("} else {\n");
                    var whenFalse = new ArrayList<>(guards);
                    if (!unknown) whenFalse.add("!(" + condition + ")");
                    lower(transfers, call, lockIndent, stageIndent + "  ", branch.getWhenFalse(), positions, members, looped,
                            whenFalse, tentative || unknown);
                }
                transfers.stages.append(stageIndent).append("}\n");
            } else if (statement instanceof CalculationControl loop && loop.kind == CalculationControl.Kind.EACH
                    && loop.local.getType() instanceof SppClass model && loop.condition instanceof Reference reference
                    && loop.local.getType() == loop.condition.getReturnType()) {
                if (!looped && (call.atomic().hasMemberEndpoints() || TsMembers.mutates(call.atomic()))) {
                    if (!guards.isEmpty() || tentative)
                        throw unsupported("nested member selection in " + call.atomic().getFuncName());
                    if (transfers.memberLoops == 0)
                        transfers.maps.append("const $removals: Array<() => Promise<void>> = [];\n");
                    String steps = "$steps" + transfers.memberLoops++;
                    transfers.maps.append("const ").append(steps).append(": Array<() => void> = [];\n");
                    transfers.locks.append(lockIndent).append("{\n").append(lockIndent)
                            .append("  const $steps = ").append(steps).append(";\n");
                    emitMemberBlock(transfers.locks, lockIndent + "  ", call.atomic(), call.expressions(),
                            call.aliases(), List.of(loop), call, members);
                    transfers.locks.append(lockIndent).append("}\n");
                    transfers.stages.append(stageIndent).append("for (const step of ").append(steps).append(") step();\n");
                    continue;
                }
                String variable = "$local_" + SpringDomainEmitter.localName(loop.local.getName());
                String header = "for (const " + variable + " of " + call.expressions().value(loop.condition) + " ?? []) {\n";
                transfers.locks.append(lockIndent).append(header);
                transfers.stages.append(stageIndent).append(header);
                var nested = new HashMap<>(members);
                nested.put(loop.local.getName(), new Member(variable, model, call.aliases().get(reference.getValue()), true));
                lower(transfers, call, lockIndent + "  ", stageIndent + "  ", loop.body, new HashMap<>(), nested, true, guards, tentative);
                transfers.locks.append(lockIndent).append("}\n");
                transfers.stages.append(stageIndent).append("}\n");
            } else if (statement instanceof CalculationControl block && block.kind == CalculationControl.Kind.BLOCK
                    && block.appendTarget == null) {
                lower(transfers, call, lockIndent, stageIndent, block.body, positions, members, looped, guards, tentative);
            } else {
                throw unsupported("the statement " + statement.getClass().getSimpleName() + " in quantum update "
                        + call.atomic().getFuncName() + " called from scenario " + call.scenario().getFuncName()
                        + " (this target lowers only transfer, if, each, pick and block statements in a quantum update; use the native target for this program, see docs/design/emit-typescript-nest.md, section Community key and storage shapes)");
            }
        }
    }

    private Position position(TransferPlan transfers, CallPlan call, String indent, Reference endpoint,
                              Map<String, Position> positions, Map<String, Member> members) throws CompilationException {
        var known = positions.get(endpoint.getValue());
        if (known != null) return known;
        String[] path = endpoint.getValue().split("\\.");
        if (path.length != 2) throw unsupported("non-scalar transfer path " + endpoint.getValue());
        var member = members.get(path[0]);
        String argument = member == null ? call.aliases().get(path[0]) : member.source();
        var formal = TsScenarios.parameters(call.atomic()).stream().filter(value -> value.getName().equals(path[0]))
                .findFirst().orElse(null);
        var model = member == null ? formal == null || !(formal.getType() instanceof SppClass type) ? null : type : member.model();
        if (model == null || argument == null) throw unsupported("unbound transfer participant " + endpoint.getValue());
        if (argument.contains(".") && member == null) throw unsupported("transfer endpoint on the nested participant " + argument);
        boolean perRow = member != null && member.perRow();
        if (!perRow) {
            var scalar = transfers.scalarPositions.get(endpoint.getValue());
            if (scalar != null) return scalar;
        }
        String name = "$leg" + transfers.legCount++;
        String participant = member == null ? variable(argument) : member.variable();
        String target = name;
        String legIndent = indent;
        var locks = !perRow ? transfers.scalars : transfers.locks;
        if (!perRow) legIndent = indent = "";
        if (perRow) {
            transfers.maps.append("const ").append(name).append(" = new WeakMap<object, Leg>();\n");
            locks.append(indent).append("if (!").append(name).append(".has(").append(participant).append(")) {\n");
            target += "_member";
            legIndent += "  ";
        }
        int scale = leg(locks, legIndent, target, call, model, endpoint, argument, participant, path[1], member != null && !perRow);
        if (!perRow) transfers.scalarUses.put(name, new ArrayList<>());
        else locks.append(legIndent).append("$legs.push(").append(target).append(");\n");
        if (call.fakeLegs() != null) {
            String wire = TsScenarios.parameters(call.atomic()).stream()
                    .filter(parameter -> argument.equals(call.aliases().get(parameter.getName())))
                    .findFirst().orElseThrow(() -> unsupported("unresolved fake transfer argument " + argument))
                    .getParticipantWireName();
            String key = member == null ? quote(wire + "." + path[1])
                    : quote(wire + "[") + " + " + variable(argument) + ".indexOf(" + participant + ") + " + quote("]." + path[1]);
            locks.append(legIndent).append(call.fakeLegs()).append(".set(").append(key).append(", [")
                    .append(target).append(", ").append(scale).append("]);\n");
        }
        String expression = name;
        if (perRow) {
            locks.append(legIndent).append(name).append(".set(").append(participant).append(", ").append(target)
                    .append(");\n").append(indent).append("}\n");
            expression = name + ".get(" + participant + ")!";
        }
        var position = new Position(expression, scale);
        positions.put(endpoint.getValue(), position);
        if (!perRow) transfers.scalarPositions.put(endpoint.getValue(), position);
        return position;
    }

    private int leg(StringBuilder ts, String indent, String legName, CallPlan call, SppClass model,
                    Reference endpoint, String argument, String name, String fact, boolean nullableMember) throws CompilationException {
        var table = call.repository().playerTable(model);
        String columnFact = fact;
        Map<String, String> roleKeys = null;
        if (table == null) {
            // A role played by a fact of another domain: the leg addresses that domain's table.
            var play = call.atomic().getDeclaringDomain().getRuleBlock().getRolePlays().stream()
                    .filter(candidate -> candidate.role().equals(model.getName())).findFirst().orElse(null);
            var peer = play == null ? null : roles.repository(play.providerDomain());
            table = peer == null || !play.codeTables().isEmpty() ? null : peer.table(play.providerType());
            if (table != null) {
                columnFact = play.fields().get(fact);
                roleKeys = new HashMap<>();
                for (var mapping : play.fields().entrySet()) roleKeys.putIfAbsent(mapping.getValue(), mapping.getKey());
            }
        }
        var column = table == null || columnFact == null ? null : table.column(columnFact);
        if (table == null || column == null || !column.field().isQuantum()
                || !column.type().startsWith("DECIMAL(") && !Set.of("INTEGER", "BIGINT").contains(column.type())
                || !table.keys().stream().allMatch(key -> (Set.of("int", "long", "String", "boolean").contains(key.field().getType().getName())
                        || key.field().getType() instanceof SppEnum) && key.field().getArrayDimension() == 0))
            throw unsupported("transfer endpoint without a scalar key and fixed-scale balance " + endpoint.getValue());
        var parts = new ArrayList<String>();
        for (var key : table.keys()) {
            String property = key.property();
            if (roleKeys != null) {
                String[] path = property.split("\\.", 2);
                String roleKey = roleKeys.get(path[0]);
                if (roleKey == null)
                    throw unsupported("transfer endpoint " + endpoint.getValue() + " without mapped player key " + property);
                property = path.length == 1 ? roleKey : roleKey + "." + path[1];
            }
            String value = TsRepository.fact(name, property);
            parts.add(nullableMember ? name + " == null ? null : " + value : value);
        }
        String boundPath = argument + "." + fact;
        var bound = call.bounds().get(boundPath);
        if (bound != null) call.usedBounds().add(boundPath);
        var expressions = new TsExpressions(call.scenario(), name);
        ts.append(indent).append("const ").append(legName).append(": Leg = {\n");
        property(ts, indent, "table", table.name());
        property(ts, indent, "keyColumns", "[" + String.join(", ", table.keys().stream().map(key -> key.name()).toList()) + "]");
        property(ts, indent, "balanceColumn", column.name());
        // The declared capacity of the balance: a balance beyond it is the caller's amount rejection, not a database limit.
        property(ts, indent, "capacity", switch (column.type()) {
            case "INTEGER" -> "{ bits: 32 }";
            case "BIGINT" -> "{ bits: 64 }";
            default -> {
                String dimensions = column.type().substring(column.type().indexOf('(') + 1, column.type().length() - 1);
                yield "{ precision: " + dimensions.split(",")[0].trim() + ", scale: " + dimensions.split(",")[1].trim() + " }";
            }
        });
        property(ts, indent, "attribute", quote(table.model().getName() + "." + column.property()));
        // Composite legs pass the key parts in provider table order.
        property(ts, indent, "key", parts.size() == 1 ? parts.getFirst() : "[" + String.join(", ", parts) + "]");
        property(ts, indent, "minimum", bound == null || bound.minimum == null ? "null" : expressions.value(bound.minimum));
        property(ts, indent, "maximum", bound == null || bound.maximum == null ? "null" : expressions.value(bound.maximum));
        property(ts, indent, "hydrate", "($balance) => { " + (nullableMember ? "if (" + name + " !== null) " : "")
                + name + "." + fact + " = $balance; }");
        ts.append(indent).append("};\n");
        if (Set.of("INTEGER", "BIGINT").contains(column.type())) return 0;
        return Integer.parseInt(column.type().substring(column.type().indexOf(',') + 1, column.type().length() - 1).trim());
    }

    private static void property(StringBuilder ts, String indent, String key, String value) {
        ts.append(indent).append("  ").append(key).append(": ").append(value).append(",\n");
    }
}
