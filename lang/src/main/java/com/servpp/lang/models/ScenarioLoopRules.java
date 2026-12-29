package com.servpp.lang.models;

import com.servpp.lang.general.NameUtil;

import com.servpp.lang.general.IConstance;
import com.servpp.lang.models.app.expr.ParticipantFactFlow;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The rules of the bounded, sequential scenario loop: form and bound, placement, body statements, quantum, and
 * the dependency rule that rejects a pure read in the body that does not depend on the previous item (those reads stay
 * array queries before the loop). Runs after participant binding, on resolved calls.
 *
 * <p>The dependency rule is a tripwire, not a proof: it finds the reads whose inputs and guards provably do not carry
 * anything from an earlier iteration and that no check on read data stands in front of. A business that launders the
 * element through a conditional copy passes it; review still applies.
 */
public final class ScenarioLoopRules {
    private ScenarioLoopRules() { }

    public static final String BOUND = "SPP_SCENARIO_LOOP_BOUND";
    public static final String FORM = "SPP_SCENARIO_LOOP_FORM";
    public static final String BODY = "SPP_SCENARIO_LOOP_BODY";
    public static final String QUANTUM = "SPP_SCENARIO_LOOP_QUANTUM";
    public static final String INDEPENDENT_READ = "SPP_SCENARIO_LOOP_INDEPENDENT_READ";

    /**
     * The rejection code of a collection longer than the bound. A loop never truncates: every target refuses the
     * request with this code when the loop is reached with more than {@code max N} elements, before the first item.
     */
    public static final String BOUND_EXCEEDED = "SCENARIO_LOOP_BOUND_EXCEEDED";

    /** Both parsers pass the quoted token, including escapes, for a legacy require code. */
    public static boolean reservedRejectionLiteral(String literal) {
        String value = literal.substring(1, literal.length() - 1);
        return BOUND_EXCEEDED.equals(org.apache.commons.lang3.StringEscapeUtils.unescapeJava(value));
    }

    public static List<String> validate(SppDomain domain) {
        List<String> errors = new ArrayList<>();
        for (var unit : domain.getMapsOfClass().values())
            if (unit instanceof SppScenario scenario)
                walk(domain, scenario, scenario.getServiceBody().getSppServiceCallList(), errors);
        return errors;
    }

    /**
     * Types the call arguments that name a loop variable. The parser leaves them untyped when the header's element type
     * comes from a file parsed later; every SPP file is known here, before binding and validation.
     */
    public static List<String> resolveArguments(SppDomain domain) {
        List<String> errors = new ArrayList<>();
        for (var unit : domain.getMapsOfClass().values())
            if (unit instanceof SppScenario scenario)
                resolveArguments(domain, scenario, scenario.getServiceBody().getSppServiceCallList(), errors);
        return errors;
    }

    private static void resolveArguments(SppDomain domain, SppScenario scenario, List<IServiceBodyStatement> statements,
                                         List<String> errors) {
        if (statements == null) return;
        for (var statement : statements) {
            if (statement instanceof LoopBlock loop && loop.getElement() == null) loop.resolveHeader();
            if (statement instanceof SppServiceCall call && LoopBlock.enclosing(call) != null) {
                for (var parameter : call.getSppParameterList()) {
                    if (parameter.getType() != null || parameter.getName() == null
                            || LoopBlock.declaring(call, parameter.getName()) == null) continue;
                    var resolved = call.getParent().getQualifieField(NameUtil.normalizeParticipantReference(parameter.getName()));
                    if (resolved == null) {
                        errors.add("Scenario " + scenario.getFuncName() + ": participant argument '" + parameter.getName()
                                + "' must resolve to an explicitly declared participant or its declared attribute.");
                        continue;
                    }
                    parameter.setType(resolved.getType());
                    parameter.setArrayDimension(resolved.getArrayDimension());
                }
            }
            for (var children : domain.statementChildren(statement)) resolveArguments(domain, scenario, children, errors);
        }
    }

    private static void walk(SppDomain domain, SppScenario scenario, List<IServiceBodyStatement> statements, List<String> errors) {
        if (statements == null) return;
        for (var statement : statements) {
            if (statement instanceof LoopBlock loop) {
                validateLoop(domain, scenario, loop, errors);
                continue; // a loop inside the body is reported by the body rule
            }
            for (var children : domain.statementChildren(statement)) walk(domain, scenario, children, errors);
        }
    }

    static String location(SppDomain domain, LoopBlock loop, Object at) {
        var position = domain.sourceOf(at);
        if (position != null) return position.file() + ":" + position.line() + ":" + position.column();
        return "line " + loop.getLine() + ":" + loop.getColumn();
    }

    private static String error(SppDomain domain, LoopBlock loop, Object at, String code, SppScenario scenario, String message) {
        return "[" + code + "] " + location(domain, loop, at) + " Scenario " + scenario.getFuncName() + ": " + message
                + " Run spp-basic explain " + code + ".";
    }

    private static void validateLoop(SppDomain domain, SppScenario scenario, LoopBlock loop, List<String> errors) {
        String header = loop.getHeader();
        loop.resolveHeader();
        // Form: one way to write the loop.
        if (loop.getDeclaredType() != null)
            errors.add(error(domain, loop, loop, FORM, scenario, "write for (" + loop.getVariable() + " : " + header
                    + ", max " + (loop.getBound() == null ? "N" : loop.getBound()) + "); the element type comes from " + header + "."));
        var collection = loop.getCollection();
        if (!header.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*") || collection == null
                || collection.getArrayDimension() != 1 || !(collection.getType() instanceof SppClass type) || type.getType() == null)
            errors.add(error(domain, loop, loop, FORM, scenario, "the loop header " + header + " must name a one-dimensional"
                    + " participant collection (a T[] parameter or an array field such as req.lines). Filter, project or"
                    + " index the collection in a calculate first."));
        String variable = loop.getVariable();
        if (scenario.getServiceBody().getLocalVar(variable) != null || "ResultInfo".equals(variable)
                || LoopBlock.declaring(loop, variable) != null)
            errors.add(error(domain, loop, loop, FORM, scenario, "the loop variable " + variable
                    + " names a participant already in scope; choose another name."));
        if (loop.getParent() instanceof ExecuteBlock group && !(group instanceof LoopBlock)
                && group.getScenarioType() == IConstance.ScenarioType.parallel)
            errors.add(error(domain, loop, loop, FORM, scenario, "a loop is sequential; it cannot stand directly in parallel { }."));
        // Bound: a compile-time constant of at least 1.
        loop.setMaximum(0);
        String bound = loop.getBound();
        Integer maximum = null;
        if (bound != null && bound.matches("-?[0-9]+")) {
            try { maximum = Integer.valueOf(bound); } catch (NumberFormatException tooLarge) { maximum = null; }
        } else if (bound != null) {
            var constant = domain.getConstants().get(bound);
            if (constant != null && "int".equals(constant.getType().getName()) && constant.getLiteral().matches("-?[0-9]+")) {
                try { maximum = Integer.valueOf(constant.getLiteral()); } catch (NumberFormatException tooLarge) { maximum = null; }
            }
        }
        if (maximum == null || maximum < 1)
            errors.add(error(domain, loop, loop, BOUND, scenario, "a scenario loop needs a constant bound: for ("
                    + variable + " : " + header + ", max 20). Use an integer literal or a const int of at least 1"
                    + (bound == null ? "." : "; got " + bound + ".")));
        else loop.setMaximum(maximum);
        // Body: only atomic calls and if.
        boolean shaped = body(domain, scenario, loop, loop.getBody(), errors);
        if (!quantum(domain, scenario, loop, errors) || !shaped) return;
        new Dependency(domain, scenario, loop).check(errors);
    }

    /** The body holds only atomic calls, guarded checks and if/else of those; returns false after reporting. */
    private static boolean body(SppDomain domain, SppScenario scenario, LoopBlock loop, List<IServiceBodyStatement> statements,
                                List<String> errors) {
        boolean valid = true;
        if (statements == null) return true;
        for (var statement : statements) {
            String rejected = null;
            if (statement instanceof SppServiceCall call) {
                if (call.getResultTarget() != null) rejected = "a call with a result target";
                else if (call.getIdentityTarget() != null && Dependency.within(NameUtil.normalizeParticipantReference(
                        call.getIdentityTarget()), loop.getVariable())) {
                    // The element comes from the collection, never from a read: identify has nothing to report on it.
                    valid = false;
                    errors.add(error(domain, loop, statement, BODY, scenario, "identify(" + call.getIdentityTarget()
                            + ") names the loop variable; an element of " + loop.getHeader() + " is always present."
                            + " Identify what the loop read for it, or check a field of " + loop.getVariable() + "."));
                    continue;
                }
                else if (call.getGuardStatements() != null && !body(domain, scenario, loop, guardBody(call), errors)) valid = false;
            } else if (statement instanceof ConditionalBlock branch) {
                if (!body(domain, scenario, loop, branch.getThenStatements(), errors)) valid = false;
                if (!body(domain, scenario, loop, branch.getElseStatements(), errors)) valid = false;
            } else if (statement instanceof LoopBlock) rejected = "a nested for";
            else if (statement instanceof TransactionFailureBlock || statement instanceof TransactionBlock) rejected = "transaction";
            else if (statement instanceof TryBlock) rejected = "try";
            else if (statement instanceof ExecuteBlock group)
                rejected = group.getScenarioType() == IConstance.ScenarioType.parallel ? "parallel" : "serial";
            else rejected = statement.getClass().getSimpleName();
            if (rejected != null) {
                valid = false;
                errors.add(error(domain, loop, statement, BODY, scenario, "a scenario loop body holds only atomic service"
                        + " calls and if, not " + rejected + ". Move the transaction around the loop or out of it."));
            }
        }
        return valid;
    }

    /** The statements of a guarded check: its braces are parsed as one serial block that is not a bare block. */
    static List<IServiceBodyStatement> guardBody(SppServiceCall call) {
        var guard = call.getGuardStatements();
        if (guard != null && guard.size() == 1 && guard.getFirst() instanceof ExecuteBlock group
                && !(group instanceof ConditionalBlock) && !(group instanceof LoopBlock) && group.getParent() == call)
            return group.getExecuteCallList() == null ? List.of() : group.getExecuteCallList();
        return guard == null ? List.of() : guard;
    }

    private static boolean quantumCallee(SppDomain domain, SppServiceCall call) {
        var callee = call.getCallee();
        return callee != null && callee.getServiceType() == IConstance.ServiceType.update && domain.isQuantumUpdate(callee);
    }

    /** No quantum update in the body, and no quantum update in a transaction around the loop. */
    private static boolean quantum(SppDomain domain, SppScenario scenario, LoopBlock loop, List<String> errors) {
        boolean valid = true;
        for (var call : calls(loop.getBody())) if (quantumCallee(domain, call)) {
            valid = false;
            errors.add(error(domain, loop, call, QUANTUM, scenario, "quantum update " + call.getCallee().getFuncName()
                    + " cannot run in a scenario loop. Validate in the loop before the transaction, then call one quantum"
                    + " update that loops over the lines: transaction { moveAll bounds { ... }; recordJournal; }."));
        }
        TransactionBlock transaction = null;
        for (ServiceBaseBody body = loop.getParent(); body != null; body = body.getParent()) {
            if (body instanceof TransactionBlock block) {
                transaction = block;
                if (!"REQUIRED".equals(block.getPropagation())) break;
            }
        }
        if (transaction != null) {
            var transfer = joinedCalls(domain, transaction.getTransactionCallList()).stream()
                    .filter(call -> quantumCallee(domain, call)).findFirst().orElse(null);
            if (transfer != null) {
                valid = false;
                errors.add(error(domain, loop, loop, QUANTUM, scenario, "the loop over " + loop.getHeader()
                        + " shares a transaction with quantum update " + transfer.getCallee().getFuncName() + ". Quantum"
                        + " transfers do not share a transaction with a scenario loop: validate in the loop before the"
                        + " transaction, then transaction { moveAll bounds { ... }; recordJournal; }."));
            }
        }
        return valid;
    }

    /** Whether the statements hold a scenario loop (a loop body always holds a call). */
    public static boolean containsLoop(List<IServiceBodyStatement> statements) {
        return calls(statements).stream().anyMatch(call -> LoopBlock.enclosing(call) != null);
    }

    /** Every call of the statements, at any depth (bodies, branches, guards, nested blocks). */
    public static List<SppServiceCall> calls(List<IServiceBodyStatement> statements) {
        var result = new ArrayList<SppServiceCall>();
        collect(statements, result, false);
        return result;
    }

    /** The calls that join the transaction of {@code statements}: REQUIRES_NEW children commit on their own. */
    private static List<SppServiceCall> joinedCalls(SppDomain domain, List<IServiceBodyStatement> statements) {
        var result = new ArrayList<SppServiceCall>();
        collect(statements, result, true);
        return result;
    }

    private static void collect(List<IServiceBodyStatement> statements, List<SppServiceCall> result, boolean joined) {
        if (statements == null) return;
        for (var statement : statements) {
            if (statement instanceof SppServiceCall call) {
                result.add(call);
                collect(call.getGuardStatements(), result, joined);
            } else if (statement instanceof TransactionBlock block) {
                if (!joined || !"REQUIRES_NEW".equals(block.getPropagation())) collect(block.getTransactionCallList(), result, joined);
            } else if (statement instanceof TryBlock block) {
                collect(block.getTryStatements(), result, joined);
                collect(block.getCatchStatements(), result, joined);
            } else if (statement instanceof ServiceBaseBody block) collect(block.getSppServiceCallList(), result, joined);
        }
    }

    // ----------------------------------------------------------------------------------------------------------------
    // the dependency rule

    /**
     * A possible definition of a path that crosses the loop's back edge. A read of one of its key paths does not see it
     * (a read by primary key writes its key back unchanged); the statements that may have made it are its sources.
     */
    private record Def(String path, Set<String> keys, Set<Node> sources) { }

    private static final class Node {
        final IServiceBodyStatement statement;
        final SppServiceCall call;               // a call (also a guarded check), else null
        final ConditionalBlock branch;           // an if/else, else null
        final ParticipantFactFlow.Effects effects;
        final Set<String> conditionReads;
        final List<Node> guard = new ArrayList<>(), then = new ArrayList<>(), otherwise = new ArrayList<>();
        final List<Node> enclosing = new ArrayList<>(); // enclosing if nodes and guarding checks inside the loop
        Map<String, Def> carriedBefore = Map.of();

        Node(IServiceBodyStatement statement, SppServiceCall call, ConditionalBlock branch,
             ParticipantFactFlow.Effects effects, Set<String> conditionReads) {
            this.statement = statement; this.call = call; this.branch = branch;
            this.effects = effects; this.conditionReads = conditionReads;
        }

        boolean pureRead(SppDomain domain) {
            if (call == null || call.getCallee() == null) return false;
            var callee = call.getCallee().getLocalServiceProvider() == null ? call.getCallee() : call.getCallee().getLocalServiceProvider();
            return callee.getServiceType() == IConstance.ServiceType.query;
        }

        boolean calculation() {
            if (call == null || call.getCallee() == null) return false;
            var callee = call.getCallee().getLocalServiceProvider() == null ? call.getCallee() : call.getCallee().getLocalServiceProvider();
            return callee.getServiceType() == IConstance.ServiceType.calculate;
        }

        /** An unguarded check or identify: a failure ends the enclosing bare block, so no later item runs. */
        boolean exit() {
            if (call == null || call.getGuardStatements() != null) return false;
            return call.getIdentityTarget() != null
                    || call.getCallee() != null && call.getCallee().getServiceType() == IConstance.ServiceType.check;
        }

        Set<String> reads() { return effects == null ? conditionReads : effects.reads(); }
        Set<String> mayWrites() { return effects == null ? Set.of() : effects.mayWrites(); }
        Set<String> mustWrites() { return effects == null ? Set.of() : effects.mustWrites(); }
    }

    private static final class Dependency {
        private final SppDomain domain;
        private final SppScenario scenario;
        private final LoopBlock loop;
        private final String variable;
        private final List<Node> body = new ArrayList<>();
        private final List<Node> all = new ArrayList<>();
        private final Map<Node, Set<String>> keyExclusions = new IdentityHashMap<>();
        /** Statements whose results can change from item to item; only their writes cross the back edge. */
        private Set<Node> variant = Set.of();

        Dependency(SppDomain domain, SppScenario scenario, LoopBlock loop) {
            this.domain = domain; this.scenario = scenario; this.loop = loop; this.variable = loop.getVariable();
            build(loop.getBody(), body, List.of());
        }

        private void build(List<IServiceBodyStatement> statements, List<Node> into, List<Node> enclosing) {
            if (statements == null) return;
            for (var statement : statements) {
                Node node;
                if (statement instanceof SppServiceCall call) {
                    node = new Node(statement, call, null, alias(ParticipantFactFlow.effects(domain, call)), null);
                    node.enclosing.addAll(enclosing);
                    var inner = new ArrayList<>(enclosing);
                    inner.add(node);
                    if (call.getGuardStatements() != null) build(guardBody(call), node.guard, inner);
                } else if (statement instanceof ConditionalBlock branch) {
                    node = new Node(statement, null, branch, null, ParticipantFactFlow.conditionReads(domain, branch.getCondition()));
                    node.enclosing.addAll(enclosing);
                    var inner = new ArrayList<>(enclosing);
                    inner.add(node);
                    build(branch.getThenStatements(), node.then, inner);
                    build(branch.getElseStatements(), node.otherwise, inner);
                } else continue;
                into.add(node);
                all.add(node);
            }
        }

        /** A write of slot.f is also a possible write of items.f: the element is the collection's element. */
        private ParticipantFactFlow.Effects alias(ParticipantFactFlow.Effects effects) {
            var may = new LinkedHashSet<>(effects.mayWrites());
            for (String path : effects.mayWrites()) {
                if (path.equals(variable)) may.add(loop.getCollectionPath());
                else if (path.startsWith(variable + ".")) may.add(loop.getCollectionPath() + path.substring(variable.length()));
            }
            return new ParticipantFactFlow.Effects(effects.reads(), Set.copyOf(may), effects.mustWrites(), effects.opaque());
        }

        static boolean overlaps(String a, String b) {
            return a.equals(b) || a.startsWith(b + ".") || b.startsWith(a + ".");
        }

        static boolean within(String path, String root) {
            return path.equals(root) || path.startsWith(root + ".");
        }

        private boolean overlapsAny(Set<String> paths, Set<String> others) {
            for (String path : paths) for (String other : others) if (overlaps(path, other)) return true;
            return false;
        }

        private boolean iterationInput(Set<String> paths) {
            for (String path : paths) if (within(path, variable)) return true;
            return false;
        }

        /**
         * Whether a read of {@code paths} at {@code reader} sees a value of an earlier iteration. A call whose
         * implementation is not visible may write every argument, but that is no evidence that its own output feeds
         * its next input: such a call does not carry a value to itself.
         */
        private static boolean overlapsCarried(Node reader, Set<String> paths, Map<String, Def> carried) {
            for (String path : paths)
                for (var def : carried.values()) {
                    if (!overlaps(path, def.path()) || def.keys().stream().anyMatch(key -> within(path, key))) continue;
                    if (reader.effects != null && reader.effects.opaque() && def.sources().size() == 1 && def.sources().contains(reader)) continue;
                    return true;
                }
            return false;
        }

        /**
         * The key paths of a read whose hydrate writes them back unchanged: a read by primary key returns the row of that
         * key, so its own result never changes its next key (a self-carry, {@code findRecord}).
         */
        private Set<String> keys(Node node) {
            return keyExclusions.computeIfAbsent(node, unused -> {
                Set<String> keys = new LinkedHashSet<>();
                if (!node.pureRead(domain)) return keys;
                for (String written : node.mayWrites()) {
                    var participant = loop.getQualifieField(written);
                    if (participant == null || participant.getArrayDimension() != 0 || !(participant.getType() instanceof SppClass model)) continue;
                    for (String key : ParticipantRoleBindings.primaryKeys(domain, model)) {
                        String path = written + "." + key;
                        if (node.reads().stream().anyMatch(read -> within(read, path))) keys.add(path);
                    }
                }
                return keys;
            });
        }

        private Map<String, Def> kill(Map<String, Def> defs, Set<String> must) {
            if (must.isEmpty() || defs.isEmpty()) return defs;
            var result = new LinkedHashMap<String, Def>();
            for (var def : defs.values()) if (must.stream().noneMatch(path -> within(def.path(), path))) result.put(def.path(), def);
            return result;
        }

        private static Map<String, Def> union(Map<String, Def> a, Map<String, Def> b) {
            var result = new LinkedHashMap<>(a);
            for (var def : b.values()) {
                var other = result.get(def.path());
                if (other == null) result.put(def.path(), def);
                else if (other != def) {
                    var keys = new LinkedHashSet<>(other.keys());
                    keys.retainAll(def.keys());
                    Set<Node> sources = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
                    sources.addAll(other.sources());
                    sources.addAll(def.sources());
                    result.put(def.path(), new Def(def.path(), Set.copyOf(keys), sources));
                }
            }
            return result;
        }

        /** Reaching definitions from the body itself, through the statements. */
        private Map<String, Def> flow(List<Node> nodes, Map<String, Def> defs) {
            for (var node : nodes) {
                if (node.branch != null) {
                    defs = union(flow(node.then, defs), flow(node.otherwise, defs));
                } else {
                    defs = kill(defs, node.mustWrites());
                    var generated = new LinkedHashMap<>(defs);
                    if (variant.contains(node)) for (String path : node.mayWrites()) {
                        Set<Node> source = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
                        source.add(node);
                        generated.put(path, new Def(path, keys(node), source));
                    }
                    defs = generated;
                    if (!node.guard.isEmpty()) defs = union(defs, flow(node.guard, defs));
                }
            }
            return defs;
        }

        /** The definitions of the previous iteration that reach each node: only certain earlier writes kill them. */
        private void carried(List<Node> nodes, Map<String, Def> carried) {
            for (var node : nodes) {
                node.carriedBefore = carried;
                if (node.branch != null) {
                    carried(node.then, carried);
                    carried(node.otherwise, carried);
                } else {
                    var after = kill(carried, node.mustWrites());
                    carried(node.guard, after);
                    carried = after;
                }
            }
        }

        /** The node's own reads take a value of an earlier iteration, or so do its enclosing conditions and guards (D1). */
        private boolean dataDependent(Node node) {
            if (overlapsCarried(node, node.reads(), node.carriedBefore)) return true;
            for (var outer : node.enclosing) if (overlapsCarried(outer, outer.reads(), outer.carriedBefore)) return true;
            return false;
        }

        private Set<String> inputs(Node node) {
            Set<String> inputs = new LinkedHashSet<>(node.reads());
            for (var outer : node.enclosing) inputs.addAll(outer.reads());
            return inputs;
        }

        /**
         * The statements whose results can differ from item to item: their inputs (without their own primary-key paths)
         * read the element, or a value such a statement wrote, or a value they wrote themselves in the previous item (an
         * accumulator or a next-key walk; a call whose implementation is not visible gets no such base case). A read
         * whose inputs are all loop invariant returns the same row each time: it carries nothing and can be hoisted.
         */
        private Set<Node> variant() {
            var calls = all.stream().filter(node -> node.call != null).toList();
            Map<Node, Set<String>> inputs = new IdentityHashMap<>();
            for (var node : calls) {
                var own = new LinkedHashSet<>(inputs(node));
                var keys = keys(node);
                own.removeIf(path -> keys.stream().anyMatch(key -> within(path, key)));
                inputs.put(node, own);
            }
            // X feeds Y when Y reads what X may write. A statement on a cycle of such edges feeds itself across items:
            // an accumulator or a next-key walk. A call whose implementation is not visible gets no self-cycle.
            Map<Node, Set<Node>> feeds = new IdentityHashMap<>();
            for (var from : calls) {
                Set<Node> targets = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
                for (var to : calls) if (overlapsAny(inputs.get(to), from.mayWrites())) targets.add(to);
                feeds.put(from, targets);
            }
            Set<Node> variant = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
            for (var node : calls) {
                if (iterationInput(inputs.get(node))) { variant.add(node); continue; }
                if (feeds.get(node).contains(node) && !node.effects.opaque()) { variant.add(node); continue; }
                for (var other : reachable(node, feeds)) if (other != node && reachable(other, feeds).contains(node)) { variant.add(node); break; }
            }
            for (boolean changed = true; changed; ) {
                changed = false;
                for (var node : calls) {
                    if (variant.contains(node)) continue;
                    for (var writer : variant) if (feeds.get(writer).contains(node)) { variant.add(node); changed = true; break; }
                }
            }
            return variant;
        }

        private static Set<Node> reachable(Node start, Map<Node, Set<Node>> feeds) {
            Set<Node> seen = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
            var pending = new java.util.ArrayDeque<Node>(feeds.get(start));
            while (!pending.isEmpty()) {
                var next = pending.poll();
                if (seen.add(next)) pending.addAll(feeds.get(next));
            }
            return seen;
        }

        void check(List<String> errors) {
            var reads = all.stream().filter(node -> node.pureRead(domain)).toList();
            // A loop of only writes or calculations says what an array update or a calculate loop already says once.
            if (reads.isEmpty() && all.stream().noneMatch(Node::exit)) {
                errors.add(error(domain, loop, loop, BODY, scenario, "the loop over " + loop.getHeader() + " holds no read"
                        + " and no check, so no item depends on the previous one. Write an array update for per-item writes, or loop in a"
                        + " calculate for per-item computation."));
                return;
            }
            if (reads.isEmpty()) return;
            variant = variant();
            var reaching = flow(body, Map.of());
            // The loop header writes the variable for each element: nothing of slot crosses the back edge.
            carried(body, kill(reaching, Set.of(variable)));
            // Read-derived: what reads whose inputs change per item return, and what is computed from it.
            Set<String> derived = new LinkedHashSet<>();
            for (var node : reads) if (variant.contains(node)) derived.addAll(node.mayWrites());
            for (boolean changed = true; changed; ) {
                changed = false;
                for (var node : all)
                    if ((node.calculation() || node.pureRead(domain)) && overlapsAny(node.reads(), derived) && derived.addAll(node.mayWrites()))
                        changed = true;
            }
            // An exit that checks only the element (or the collection) can run over the whole array before the loop.
            derived.removeIf(path -> within(path, variable) || within(path, loop.getCollectionPath()));
            // Accumulated: what is computed from a value an earlier item left behind.
            Set<String> accumulated = new LinkedHashSet<>();
            for (boolean changed = true; changed; ) {
                changed = false;
                for (var node : all)
                    if (node.call != null && (dataDependent(node) || overlapsAny(inputs(node), accumulated))
                            && accumulated.addAll(node.mayWrites())) changed = true;
            }
            accumulated.removeIf(path -> within(path, variable));
            // A check on data read in the loop (or accumulated from earlier items) makes every read of the loop depend
            // on the previous item: item k+1 is read only after item k passed the check (control dependency).
            boolean control = all.stream().anyMatch(node -> node.exit()
                    && (overlapsAny(node.reads(), derived) || overlapsAny(node.reads(), accumulated)
                        || overlapsCarried(node, node.reads(), node.carriedBefore)));
            if (control) return;
            for (var node : reads) {
                if (dataDependent(node)) continue;
                errors.add(error(domain, loop, node.call, INDEPENDENT_READ, scenario, "reads " + node.call.getCallee().getFuncName()
                        + " inside the loop over " + loop.getHeader() + ", but " + node.call.getCallee().getFuncName()
                        + " does not depend on the previous item (no value from an earlier iteration and no check on data read"
                        + " in the loop decides whether it runs). Read the set once with an array query before the loop and"
                        + " loop in a calculate."));
            }
        }
    }
}
