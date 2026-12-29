package com.servpp.sdk.basic;

import com.servpp.lang.emit.native_.TxEmit;
import com.servpp.lang.models.*;
import com.servpp.lang.models.app.InterfaceDeclarations;
import com.servpp.lang.models.app.PersistenceVersion;
import com.servpp.lang.models.app.expr.*;
import com.servpp.sdk.CompilationException;

import java.util.*;

import static com.servpp.lang.general.IConstance.ScenarioType.serial;
import static com.servpp.lang.general.IConstance.ServiceType.*;
import static com.servpp.sdk.basic.TsNestEmitter.*;
import static com.servpp.sdk.basic.ResourceRoutes.FieldUse.*;
import static com.servpp.sdk.basic.SpringDomainEmitter.variable;

final class TsScenarios {
    private static final String EXPRESSION_IMPORTS = """
            import { add, assignDecimal, clamp, decimal, decimalEquals, DecimalValue, type Decimal, divide, divideRounded, integer, logarithm, multiply, power, remainder, root, round, subtract } from './decimal';
            import { compareDates, dateBetween, dateDifference, dateFact, dateFrom, dateOf, dateQuantity, divideDates, isDate, shiftDate } from './dates';
            import { confirmIdentity, copyFacts, isIdentified, mergeProviderCollection, rememberStorageRevision, sameFacts, sameIdentity, storageRevision } from './wire';
            import { collect } from './collections';
            import { appendFact, hydrateFacts, compareText, concat, matchesBlank, sameScalar, equalsAsciiIgnoreCase, includesFact, textAt, textFact, textSlice } from './text';
            """;
    private static final String INSTANT_IMPORTS = """
            import { compareInstants, divideInstants, instantBetween, instantDate, instantDifference, instantOf, instantQuantity, parseInstant, readInstantColumn, shiftInstant, writeInstantColumn } from './datetimes';
            """;

    /** The runtime helpers of rules and services; the DateTime ones only in a domain that has a DateTime. */
    private String expressionImports() {
        return domain.usesDateTime() ? EXPRESSION_IMPORTS + INSTANT_IMPORTS : EXPRESSION_IMPORTS;
    }

    private final SppDomain domain;
    private final TsRepository repository;
    private final TsQueries queries;
    private final TsRoles roles;
    private final List<SppScenario> scenarios;
    private final Map<SppService, String> rules = new LinkedHashMap<>();
    private final Set<SppService> plans = new HashSet<>();
    private final Map<SppService, Map<String, SpringTestEmitter.UnitPosition>> planPositions = new HashMap<>();
    private final Set<SppService> loweringRules = new HashSet<>();
    private final Set<SppService> rulesWithCalls = new HashSet<>();
    private final Set<String> providerImports = new TreeSet<>();
    private final Set<String> ruleProviderImports = new TreeSet<>();
    private final Set<SppCompilationUnit> playedFactTypes = new LinkedHashSet<>();
    private Map<String, TsScenarios> peers;
    private boolean orderKeysInProject;

    TsScenarios(SppDomain domain, TsRepository repository, TsRoles roles) {
        this.domain = domain;
        this.repository = repository;
        this.roles = roles;
        queries = new TsQueries(repository, roles);
        scenarios = domain.getMapsOfClass().values().stream().filter(SppScenario.class::isInstance)
                .map(SppScenario.class::cast).filter(SppScenario::isReal)
                .sorted(Comparator.comparing(SppScenario::getFuncName)).toList();
    }

    List<SppScenario> all() {
        return scenarios;
    }

    Set<SppCompilationUnit> playedFactTypes() {
        return playedFactTypes;
    }

    static List<SppLocalVar> parameters(SppService service) {
        return service.getServiceBody().getSppLocalVarList();
    }

    void configure(Map<String, TsScenarios> peers, boolean providerFakes) {
        this.peers = peers;
        roles.enableProviderFakes(providerFakes);
        orderKeysInProject = peers.values().stream().flatMap(peer -> peer.all().stream()).anyMatch(TsOrderKeys::bound);
    }

    String emit() throws CompilationException {
        var ts = new StringBuilder(expressionImports()).append("""
                import { Injectable } from '@nestjs/common';
                import { sql, type Kysely } from 'kysely';
                import * as model from './model';
                import * as repository from './repository';
                import * as queries from './queries';
                import * as $rules from './rules';
                import { Rejection } from './problem';

                @Injectable()
                export class Service {
                  constructor(private readonly db: Kysely<repository.Database>) {}
                """);
        if (TsTrace.enabled(domain)) ts.insert(0, "import { traceInvocation } from './trace';\n");
        ts.insert(0, "import { randomUUID } from 'node:crypto';\n");
        if (repository.hasQuantum()) ts.insert(0, "import { Settlement, identified, type Leg } from './settlement';\n");
        if (scenarios.stream().anyMatch(TsRequests::coordinated))
            ts.insert(0, "import { coordinate, coordinateLocal, type RequestContext } from './requests';\nimport { inputAt, readStoredFact } from './wire';\n");
        if (scenarios.stream().anyMatch(TsOrderKeys::bound))
            ts.insert(0, "import { withOrderKey } from './order-keys';\n");
        if (scenarios.stream().anyMatch(SppScenario::isUsesSystemResult))
            ts.insert(0, "import { transactionOutcome, newResultInfo } from './outcome';\n");
        for (var scenario : scenarios) emitScenario(ts, scenario);
        if (ts.indexOf("await appendInsert(") >= 0)
            ts.insert(0, "import { appendInsert } from './durable-inserts';\n");
        if (ts.indexOf(" + uuid7()") >= 0) ts.insert(0, "import { uuid7 } from './numbers';\n");
        if (ts.indexOf("await optimisticStep(") >= 0)
            ts.insert(0, "import { optimisticStep } from './retry';\nimport { checkpointParticipants } from './wire';\n");
        if (!repository.hasQuantum() && ts.indexOf("new Settlement(") >= 0)
            ts.insert(0, "import { Settlement, identified, type Leg } from './settlement';\n");
        if (roles.hasHydration()) ts.insert(0, "import * as roles from './roles';\n");
        // A transfer to an owner-scoped member names its row by the array instance it is stored under.
        if (ts.indexOf("memberOwner(") >= 0) ts.insert(0, "import { memberOwner } from './member-transactions';\n");
        if (repository.members().present()) ts.insert(0, """
                import * as $members from './member-views';
                import { finishMemberChanges } from './member-transactions';
                """);
        ts.insert(0, providerImports(providerImports));
        if (roles.providerFakes())
            ts.insert(0, "import { applyProviderFake, fakeTransfers } from '../../provider-fakes';\n");
        return withHelpers(ts.append("}\n").toString());
    }

    private void emitScenario(StringBuilder ts, SppScenario scenario) throws CompilationException {
        String name = scenario.getFuncName();
        var steps = scenario.getServiceBody().getSppServiceCallList();
        if (scenario.getScenarioType() != serial
                && !(scenario.getScenarioType() == com.servpp.lang.general.IConstance.ScenarioType.parallel
                && scenario.isReadonly() && queryGroup(steps)))
            throw unsupported("non-serial scenario " + name);
        if (steps.size() == 1 && steps.getFirst() instanceof ExecuteBlock block
                && block.getScenarioType() == serial)
            steps = block.getSppServiceCallList();
        int retries = scenario.isReadonly() || distributedModes ? 0 : InterfaceDeclarations.optimisticRetries(domain);
        var order = TsOrderKeys.policy(scenario);
        boolean transactional = order == null && steps.size() == 1 && steps.getFirst() instanceof TransactionBlock block
                && (retries == 0 || !TxEmit.retryable(scenario, steps, block));
        if (transactional) {
            var transaction = (TransactionBlock) steps.getFirst();
            steps = transactionSteps(scenario, transaction);
        }
        boolean coordinated = TsRequests.coordinated(scenario);
        boolean scoped = coordinated && !transactional;
        if (scoped && (!localRequestClaims && !"LOCAL".equals(domain.getRuleBlock().getDeploymentTransactionMode())
                || steps.isEmpty() || !transactionBoundary(steps.getLast())))
            throw unsupported("request coordination without a final LOCAL transaction on " + name);
        String signature = signature(scenario);
        if (coordinated) signature += (signature.isEmpty() ? "" : ", ") + "$request?: RequestContext";
        ts.append("\n  async ").append(name).append("(").append(signature).append(") {\n");
        boolean traced = TsTrace.enabled(scenario);
        if (traced) ts.append("    return traceInvocation(").append(TsTrace.arguments(scenario)).append(", async () => {\n");
        if (transactional) ts.append("    return this.db.transaction().execute(async (trx) => {\n");
        var output = new ArrayList<String>();
        var replay = new ArrayList<String>();
        for (var participant : parameters(scenario)) {
            String argument = variable(participant.getName());
            String wire = participant.getParticipantWireName();
            output.add(wire.equals(argument) ? argument : quote(wire) + ": " + argument);
            if (coordinated) {
                String input = "inputAt($reply, [" + quote(wire) + "])";
                replay.add(quote(wire) + ": readStoredFact(" + input + ", ($fact) => "
                        + decode(participant, "$fact", "model.") + ")");
            }
        }
        String reply = "{ " + String.join(", ", output) + " }";
        String indent = transactional ? "      " : "    ";
        if (order != null) {
            var keys = new ArrayList<String>();
            for (String path : order.keys()) keys.add(TsOrderKeys.read(path));
            ts.append(indent).append("return withOrderKey(this.db, ").append(TsOrderKeys.descriptor(scenario, order))
                    .append(", [").append(String.join(", ", keys)).append("],\n")
                    .append(indent).append("  () => (").append(reply).append("), async ($previous) => {\n");
            indent += "    ";
            if (order.previous() != null)
                ts.append(indent).append(readPath(order.previous())).append(" = $previous;\n");
        }
        if (coordinated) {
            ts.append(indent).append(scoped ? "return coordinateLocal(this.db, $request, "
                    : "return coordinate(trx, $request, ").append(TsRequests.policy(scenario))
                    .append(", ").append(reply).append(",\n")
                    .append(indent).append("  ($reply) => ({ ").append(String.join(", ", replay)).append(" }),\n")
                    .append(indent).append(scoped ? "  async ($db, $confirm) => {\n" : "  async () => {\n");
            indent += "    ";
        }
        Set<String> identities = new LinkedHashSet<>();
        collectIdentities(steps, new TsExpressions(scenario), identities);
        if (scenario.isUsesSystemResult()) {
            ts.append(indent).append("const resultInfo = newResultInfo();\n");
            for (var participant : parameters(scenario)) {
                if (participant.getArrayDimension() == 0 && participant.getType() instanceof SppClass model
                        && model.getField("resultInfo") != null && model.getField("resultInfo").isSystemResult())
                    ts.append(indent).append(variable(participant.getName())).append(".resultInfo = resultInfo;\n");
            }
        }
        for (var target : identities)
            ts.append(indent).append("let ").append(identityFlag(target)).append(" = false;\n");
        String db = scoped ? "$db" : "this.db";
        var completion = scoped ? new Completion(reply, steps.getLast()) : null;
        if (!transactional && retries > 0) emitOptimisticSteps(ts, scenario, steps, indent, identities, db, completion, retries);
        else emitSteps(ts, scenario, steps, indent, transactional, identities, db, completion);
        if (transactional) finishMemberChanges(ts, indent);
        if (scenario.isUsesSystemResult())
            ts.append(indent).append("if (resultInfo.status === 'PENDING') resultInfo.status = 'SUCCEEDED';\n");
        ts.append(indent).append("return ").append(reply).append(";\n");
        if (coordinated) ts.append("        },\n      );\n");
        if (order != null) ts.append("      }, () => ").append(order.applied() == null
                ? "true" : TsOrderKeys.read(order.applied()) + " === true").append(");\n");
        if (transactional) ts.append("    });\n");
        if (traced) ts.append("    });\n");
        ts.append("  }\n");
    }

    private void emitOptimisticSteps(StringBuilder ts, SppScenario scenario, List<IServiceBodyStatement> steps,
                                     String indent, Set<String> identities, String db, Completion completion, int retries)
            throws CompilationException {
        int first = 0, emitted = 0;
        for (int i = 0; i < steps.size(); i++) {
            var statement = steps.get(i);
            if (TxEmit.continuesStep(statement)) continue;
            var step = steps.subList(first, i + 1);
            if (statement instanceof TransactionBlock block && TxEmit.retryable(scenario, step, block)) {
                emitSteps(ts, scenario, steps.subList(emitted, first), indent, false, identities, db, completion);
                emitOptimisticStep(ts, scenario, step, block, indent, identities, db, completion, retries);
                emitted = i + 1;
            }
            first = i + 1;
        }
        emitSteps(ts, scenario, steps.subList(emitted, steps.size()), indent, false, identities, db, completion);
    }

    private void emitOptimisticStep(StringBuilder ts, SppScenario scenario, List<IServiceBodyStatement> step,
                                    TransactionBlock block, String indent, Set<String> identities, String db,
                                    Completion completion, int retries) throws CompilationException {
        var participants = new ArrayList<String>();
        for (var participant : parameters(scenario)) participants.add(variable(participant.getName()));
        if (scenario.isUsesSystemResult()) participants.add("resultInfo");
        var flags = new ArrayList<String>();
        for (String path : identities) flags.add(identityFlag(path));
        ts.append(indent).append("await optimisticStep(").append(db).append(", ").append(retries).append(", () => {\n")
                .append(indent).append("  const $restore = checkpointParticipants([")
                .append(String.join(", ", participants)).append("]);\n");
        if (flags.isEmpty()) ts.append(indent).append("  return $restore;\n");
        else {
            ts.append(indent).append("  const $flags = [").append(String.join(", ", flags)).append("];\n")
                    .append(indent).append("  return () => {\n")
                    .append(indent).append("    $restore();\n")
                    .append(indent).append("    [").append(String.join(", ", flags)).append("] = $flags;\n")
                    .append(indent).append("  };\n");
        }
        ts.append(indent).append("}, async ($transaction) => {\n");
        emitSteps(ts, scenario, step.subList(0, step.size() - 1), indent + "  ", false, identities, db, null);
        ts.append(indent).append("  await $transaction(async (trx) => {\n");
        emitSteps(ts, scenario, transactionSteps(scenario, block), indent + "    ", true, identities, db, null);
        finishMemberChanges(ts, indent + "    ");
        emitCompletion(ts, indent + "    ", scenario, completion, block);
        ts.append(indent).append("  });\n").append(indent).append("});\n");
    }

    private static void collectIdentities(List<IServiceBodyStatement> steps, TsExpressions expressions,
                                          Set<String> identities) throws CompilationException {
        for (var step : steps) {
            if (step instanceof SppServiceCall call && call.getIdentityTarget() != null) {
                identities.add(call.getIdentityTarget());
            } else if (step instanceof ConditionalBlock branch) {
                expressions.scenarioCondition(branch.getCondition(), identities);
                collectIdentities(branch.getThenStatements(), expressions, identities);
                collectIdentities(branch.getElseStatements(), expressions, identities);
            } else if (step instanceof TransactionFailureBlock failure) {
                collectIdentities(failure.getTransaction().getSppServiceCallList(), expressions, identities);
                collectIdentities(failure.getFailureHandler().getSppServiceCallList(), expressions, identities);
            } else if (step instanceof TransactionBlock transaction) {
                collectIdentities(transaction.getSppServiceCallList(), expressions, identities);
            } else if (step instanceof ExecuteBlock group) {
                collectIdentities(group.getSppServiceCallList(), expressions, identities);
            }
        }
    }

    private record Completion(String reply, IServiceBodyStatement boundary) { }

    private static boolean transactionBoundary(IServiceBodyStatement statement) {
        return statement instanceof TransactionBlock || statement instanceof TransactionFailureBlock;
    }

    private static void emitCompletion(StringBuilder ts, String indent, SppScenario scenario,
                                       Completion completion, IServiceBodyStatement step) {
        if (completion == null) return;
        boolean last = completion.boundary() == step;
        if (last && scenario.isUsesSystemResult())
            ts.append(indent).append("if (resultInfo.status === 'PENDING') resultInfo.status = 'SUCCEEDED';\n");
        ts.append(indent).append("await $confirm(trx, ").append(last ? completion.reply() : "null").append(");\n");
    }

    private void emitSteps(StringBuilder ts, SppScenario scenario, List<IServiceBodyStatement> steps,
                           String indent, boolean transactional, Set<String> identities, String db,
                           Completion completion) throws CompilationException {
        String name = scenario.getFuncName();
        for (int index = 0; index < steps.size(); index++) {
            var statement = steps.get(index);
            if (statement instanceof ConditionalBlock branch) {
                var expressions = new TsExpressions(scenario);
                ts.append(indent).append("if (").append(expressions.scenarioCondition(branch.getCondition(), identities)).append(") {\n");
                emitSteps(ts, scenario, branch.getThenStatements(), indent + "  ", transactional, identities, db, null);
                if (!branch.getElseStatements().isEmpty()) {
                    ts.append(indent).append("} else {\n");
                    emitSteps(ts, scenario, branch.getElseStatements(), indent + "  ", transactional, identities, db, null);
                }
                ts.append(indent).append("}\n");
                continue;
            }
            if (statement instanceof LoopBlock loop) {
                // The body runs once per element of the snapshot, in order, each await before the next.
                if (loop.getElement() == null || loop.getMaximum() < 1)
                    throw unsupported("unresolved scenario loop over " + loop.getHeader() + " in " + name);
                String snapshot = "$sppLoop" + loopOrdinal++;
                ts.append(indent).append("{\n");
                emitLoopSnapshot(ts, indent + "  ", readPath(loop.getCollectionPath()), snapshot, loop.getMaximum());
                ts.append(indent).append("  for (const ").append(variable(loop.getVariable())).append(" of ")
                        .append(snapshot).append(") {\n");
                emitSteps(ts, scenario, loop.getBody(), indent + "    ", transactional, identities, db, null);
                ts.append(indent).append("  }\n").append(indent).append("}\n");
                continue;
            }
            if (statement instanceof TransactionFailureBlock failure) {
                if (transactional || scenario.isReadonly() || !scenario.isUsesSystemResult())
                    throw unsupported("transaction failure disposition inside an active transaction in " + name);
                emitFailure(ts, scenario, failure, indent, identities, db, completion);
                continue;
            }
            if (statement instanceof TransactionBlock transaction) {
                var nested = transactionSteps(scenario, transaction);
                if (scenario.isReadonly()) throw unsupported("transaction in read-only scenario " + name);
                if (transactional) {
                    emitSteps(ts, scenario, nested, indent, true, identities, db, null);
                } else {
                    ts.append(indent).append("await ").append(db).append(".transaction().execute(async (trx) => {\n");
                    emitSteps(ts, scenario, nested, indent + "  ", true, identities, db, null);
                    finishMemberChanges(ts, indent + "  ");
                    emitCompletion(ts, indent + "  ", scenario, completion, transaction);
                    ts.append(indent).append("});\n");
                }
                continue;
            }
            if (statement instanceof ExecuteBlock group
                    && group.getScenarioType() == com.servpp.lang.general.IConstance.ScenarioType.parallel) {
                if (transactional && !scenario.isReadonly() || !queryGroup(group.getSppServiceCallList()))
                    throw unsupported("parallel block outside read-only queries in " + name);
                emitSteps(ts, scenario, group.getSppServiceCallList(), indent, transactional, identities, db, null);
                continue;
            }
            if (statement instanceof ExecuteBlock group && group.getScenarioType() == serial) {
                var children = group.getSppServiceCallList();
                if (containsScopedCheck(children)) throw unsupported("scoped check in serial block in " + name);
                emitSteps(ts, scenario, children, indent, transactional, identities, db, null);
                continue;
            }
            if (!(statement instanceof SppServiceCall call))
                throw unsupported("scenario statement " + statement.getClass().getSimpleName() + " in " + name);
            if (call.getGuardStatements() != null && !guarded.contains(call)) {
                // The body runs only if the call passes: an unidentified participant or a failed check skips it.
                var body = call.getGuardStatements();
                if (body.size() == 1 && body.getFirst() instanceof ExecuteBlock group && group.getScenarioType() == serial
                        && group.getParent() == call) body = group.getSppServiceCallList();
                if (call.getIdentityTarget() != null) {
                    ts.append(indent).append("if (").append(identityFlag(call.getIdentityTarget())).append(") {\n");
                } else if (call.getCallee() != null && call.getCallee().getServiceType() == check && !call.isBreaksTransaction()) {
                    guarded.add(call);
                    ts.append(indent).append("{\n").append(indent).append("  let $passed = true;\n")
                            .append(indent).append("  try {\n");
                    emitSteps(ts, scenario, List.of(call), indent + "    ", transactional, identities, db, null);
                    ts.append(indent).append("  } catch ($failure) {\n")
                            .append(indent).append("    if (!($failure instanceof Rejection)) throw $failure;\n")
                            .append(indent).append("    $passed = false;\n").append(indent).append("  }\n")
                            .append(indent).append("  if ($passed) {\n");
                    emitSteps(ts, scenario, body, indent + "    ", transactional, identities, db, null);
                    ts.append(indent).append("  }\n").append(indent).append("}\n");
                    continue;
                } else throw unsupported("call guard in " + name);
                emitSteps(ts, scenario, body, indent + "  ", transactional, identities, db, null);
                ts.append(indent).append("}\n");
                continue;
            }
            if (call.getResultTarget() != null) throw unsupported("call result target in " + name);
            if (call.isBreaksTransaction() && (!transactional || call.getCallee() == null
                    || call.getCallee().getServiceType() != check))
                throw unsupported("explicit transaction break outside a local transaction in " + name);
            String target = call.getIdentityTarget();
            if (target != null) {
                ts.append(indent).append("if (!").append(identityFlag(target))
                        .append(") throw new Rejection('PARTICIPANT_NOT_IDENTIFIED');\n");
                continue;
            }
            var callee = call.getCallee();
            if (callee == null || callee instanceof SppScenario)
                throw unsupported("call without a supported local callee in " + name);

            var args = call.getSppParameterList();
            if (args.stream().anyMatch(arg -> !arg.getName().matches("[A-Za-z_][A-Za-z_0-9]*(?:\\.[A-Za-z_][A-Za-z_0-9]*)*")))
                throw unsupported("non-participant argument in " + name);
            if (!call.getSharedPlayerBindings().isEmpty() && !callee.hasLocalServiceBinding()
                    && (callee.getServiceType() != calculate && callee.getServiceType() != check
                    || callee.isDeclaredQuantumService()) && !roleLookup(call, callee))
                throw unsupported("mapped storage or quantum call in " + name);
            boolean traced = TsTrace.enabled(callee);
            String callIndent = indent;
            if (traced) {
                ts.append(indent).append("await traceInvocation(").append(TsTrace.arguments(callee))
                        .append(", async () => {\n");
                callIndent += "  ";
            }
            if (callee.hasLocalServiceBinding() && !quantumCall(callee)) {
                var sources = new ArrayList<String>();
                for (var argument : args) sources.add(readPath(argument.getName()));
                var body = new StringBuilder();
                String inner = call.getReadKeys().isEmpty() ? callIndent : callIndent + "  ";
                emitProviderCall(body, inner, callee, sources, call.getSharedPlayerBindings(), transactional, db, identities, args);
                if (call.getReadKeys().isEmpty()) ts.append(body);
                else emitReadKeys(ts, callIndent, scenario, call, body);
            } else if (!call.getReadKeys().isEmpty()) {
                var body = new StringBuilder();
                if (call.isUniqueRead() && (!call.isPrimaryKeyCovered() || !call.getUniquePredicatePaths().isEmpty())) {
                    emitUniqueRead(body, callIndent + "  ", call, transactional, identities, db);
                } else if (queries.handles(callee)) {
                    queries.emitCall(body, callIndent + "  ", call, transactional, identities, db);
                } else if (callee.isImplicitParticipantCrud() && callee.getServiceType() == query) {
                    emitCrud(body, callIndent + "  ", call, transactional, identities, db);
                } else {
                    throw unsupported("read keys for " + callee.getFuncName());
                }
                emitReadKeys(ts, callIndent, scenario, call, body);
            } else if (queries.handles(callee)) {
                queries.emitCall(ts, callIndent, call, transactional, identities, db);
            } else if (quantumCall(callee)) {
                if (!transactional)
                    throw unsupported("quantum update outside the local transaction in " + name);
                var transfers = new ArrayList<SppServiceCall>();
                transfers.add(call);
                while (index + 1 < steps.size() && steps.get(index + 1) instanceof SppServiceCall next
                        && next.getCallee() != null && quantumCall(next.getCallee())) {
                    if (TsTrace.enabled(next.getCallee())) break;
                    if (next.getGuardStatements() != null || next.getResultTarget() != null || !next.getReadKeys().isEmpty()
                            || next.isBreaksTransaction() || !next.getSharedPlayerBindings().isEmpty()
                            || !next.getSppParameterList().stream().allMatch(argument -> argument.getName().matches("[A-Za-z_][A-Za-z_0-9]*(?:\\.[A-Za-z_][A-Za-z_0-9]*)*")))
                        throw unsupported("scenario statement in quantum settlement on " + name);
                    transfers.add(next);
                    index++;
                }
                new TsSettlement(roles).emit(ts, callIndent, scenario, transfers);
            } else if (callee.isImplicitParticipantCrud()) {
                emitCrud(ts, callIndent, call, transactional, identities, db);
            } else if (callee.getScopeItem() != null && !callee.getScopeItem().getPersistenceRules().isEmpty()) {
                emitPersistence(ts, callIndent, call, transactional);
            } else if (callee.getServiceType() == calculate && TsMembers.mutates(callee)) {
                if (!transactional || !call.getSharedPlayerBindings().isEmpty())
                    throw unsupported("shared member changes outside a direct LOCAL transaction on " + callee.getFuncName());
                var aliases = new HashMap<String, String>();
                var formals = parameters(callee);
                for (int i = 0; i < formals.size(); i++)
                    aliases.put(formals.get(i).getName(), args.get(i).getName());
                new TsSettlement(roles).emitMemberChanges(ts, callIndent, callee, new TsExpressions(callee, aliases),
                        aliases, callee.getDeclaredJavaStatements());
            } else {
                if (callee.getServiceType() != check && callee.getServiceType() != calculate)
                    throw unsupported("custom " + callee.getServiceType() + " " + callee.getFuncName());
                registerRule(callee);
                var names = new ArrayList<String>();
                for (var argument : args) {
                    String path = readPath(argument.getName());
                    names.add(argument.getName().contains(".") && argument.getType() instanceof SppClass model
                            && model.getType() != null ? path + "!" : path);
                }
                emitRuleCall(ts, callIndent, "$rules.", callee, names, call.getSharedPlayerBindings());
            }
            if (traced) ts.append(indent).append("});\n");
        }
    }

    private int loopOrdinal;

    /**
     * The snapshot of a scenario loop: the element references of the collection; a collection left out of the request
     * is empty. A collection longer than the bound refuses the request before the first item; a loop never truncates.
     */
    private static void emitLoopSnapshot(StringBuilder ts, String indent, String collection, String snapshot, int maximum) {
        String source = snapshot + "Source";
        ts.append(indent).append("const ").append(source).append(" = ").append(collection).append(" ?? [];\n");
        ts.append(indent).append("if (").append(source).append(".length > ").append(maximum)
                .append(") throw new Rejection('").append(ScenarioLoopRules.BOUND_EXCEEDED).append("');\n");
        ts.append(indent).append("const ").append(snapshot).append(" = [...").append(source).append("];\n");
    }

    private void finishMemberChanges(StringBuilder ts, String indent) {
        if (repository.members().present())
            ts.append(indent).append("await finishMemberChanges(trx);\n");
    }

    /**
     * A find or an explicit APP write of a stored player through a role view whose facts keep the player's names (and,
     * for a write, are all of the player's facts): the player is read or written in place.
     */
    private static boolean roleLookup(SppServiceCall call, SppService callee) {
        boolean find = callee.isImplicitParticipantCrud() && callee.getServiceType() == query;
        boolean write = !find && callee.getServiceType() == update && callee.getScopeItem() != null
                && !callee.getScopeItem().getPersistenceRules().isEmpty();
        if (!find && !write || call.getSppParameterList().size() != 1 || call.getSharedPlayerBindings().size() != 1)
            return false;
        var binding = call.getSharedPlayerBindings().get(0);
        if (binding == null || binding.projection() != null
                || !binding.fields().entrySet().stream().allMatch(entry -> entry.getKey().equals(entry.getValue())))
            return false;
        return !write || call.getSppParameterList().getFirst().getType() instanceof SppClass player
                && binding.fields().size() == player.getSppFieldList().size();
    }

    private static String providerImports(Set<String> domains) {
        var imports = new StringBuilder();
        for (String owner : domains) {
            String path = "../" + owner;
            for (String module : List.of("model", "repository", "queries", "rules"))
                imports.append("import * as ").append(module).append("_").append(owner).append(" from '")
                        .append(path).append("/").append(module).append("';\n");
        }
        return imports.toString();
    }

    private void emitProviderCall(StringBuilder ts, String indent, SppService callee, List<String> sources,
                                  Map<Integer, SharedPlayerBinding> adapters, boolean transactional, String db,
                                  Set<String> identities, List<SppParameter> actuals) throws CompilationException {
        var binding = callee.getLocalServiceBinding();
        var provider = callee.getLocalServiceProvider();
        String diagnostic = "APP provider on " + callee.getFuncName();
        if (provider == null || provider.hasLocalServiceBinding()
                || !Set.of(query, update, check, calculate).contains(provider.getServiceType()))
            throw unsupported(diagnostic);
        String owner = provider.getDeclaringDomain().getName();
        var peer = peers.get(owner);
        if (peer == null || peer == this || provider.getServiceType() == update && !transactional)
            throw unsupported(diagnostic + " outside its local application scope");
        (db == null ? ruleProviderImports : providerImports).add(owner);
        var formals = parameters(provider);
        var views = parameters(callee);
        if (sources.size() != formals.size() || views.size() != formals.size())
            throw unsupported(diagnostic + " with mismatched arguments");
        var names = new ArrayList<String>();
        var fakeArguments = new ArrayList<String>();
        var merged = new StringBuilder();
        String inside = indent + "  ";
        ts.append(indent).append("{\n");
        for (int index = 0; index < formals.size(); index++) {
            var formal = formals.get(index);
            var view = views.get(index);
            var facts = binding.getParticipantFacts().get(index);
            var adapter = adapters.get(index);
            if (!(formal.getType() instanceof SppClass destination) || !(view.getType() instanceof SppClass callerView)
                    || facts == null || view.getArrayDimension() != formal.getArrayDimension()
                    || view.getArrayDimension() > 1 || adapter != null && adapter.projection() != null)
                throw unsupported(diagnostic + " with an incompatible participant");
            var props = new ArrayList<String>();
            var edits = new ArrayList<String>();
            for (var fact : facts) {
                String source = adapter == null ? fact : adapter.fields().getOrDefault(fact, fact);
                var target = destination.getField(fact);
                var original = (adapter == null ? callerView : adapter.source()).getField(source);
                if (target == null || original == null || target.getArrayDimension() != original.getArrayDimension()
                        || target.isQuantum() != original.isQuantum())
                    throw unsupported(diagnostic + " with an incompatible fact " + fact);
                props.add(fact + ": $original." + source);
                edits.add("$original." + source + " = $returned." + fact + ";");
            }
            String original = "$source" + index;
            String returned = "$provider" + index;
            String initializer = "Object.assign(model_" + owner + ".read" + destination.getName()
                    + "({}), { " + String.join(", ", props) + " })";
            ts.append(inside).append("const ").append(original).append(" = ").append(sources.get(index)).append(";\n");
            String project = TsNestEmitter.quote("APP_PROVIDER_PARTICIPANT_REQUIRED");
            boolean collection = formal.getArrayDimension() == 1;
            if (collection) {
                ts.append(inside).append("const ").append(returned).append(" = ").append(original)
                        .append(".map(($original) => ").append(initializer).append(");\n");
            } else {
                ts.append(inside).append("if (").append(original).append(" == null) throw new Rejection(").append(project)
                        .append(");\n")
                        .append(inside).append("const ").append(returned).append(" = ")
                        .append(initializer.replace("$original", original)).append(";\n")
                        .append(inside).append("confirmIdentity(").append(returned).append(", isIdentified(")
                        .append(original).append("));\n");
            }
            names.add(returned);
            fakeArguments.add("{ name: " + quote(formal.getParticipantWireName()) + ", type: "
                    + quote(destination.getName()) + ", value: " + returned + ", read: model_" + owner + ".read" + destination.getName() + " }");
            if (provider.getServiceType() == check) continue;
            if (collection) {
                if (provider.isImplicitParticipantCrud()) {
                    merged.append(inside).append("for (let $index = 0; $index < ").append(returned).append(".length; $index++) {\n")
                            .append(inside).append("  const $original = ").append(original).append("[$index];\n")
                            .append(inside).append("  const $returned = ").append(returned).append("[$index];\n");
                    for (var edit : edits) merged.append(inside).append("  ").append(edit).append("\n");
                    if (provider.getServiceType() == query)
                        merged.append(inside).append("  confirmIdentity($original, isIdentified($returned));\n");
                    merged.append(inside).append("}\n");
                } else {
                    var keys = binding.getParticipantIdentities().getOrDefault(index, List.of());
                    if (keys.isEmpty()) throw unsupported(diagnostic + " without collection identity mapping");
                    merged.append(inside).append("mergeProviderCollection(").append(original).append(", ").append(returned)
                            .append(", ").append(json(keys)).append(", ").append(binding.getExistingCollections().contains(index))
                            .append(", () => model.read").append((adapter == null ? callerView : adapter.source()).getName())
                            .append("({}), ($original, $returned) => {\n");
                    for (var edit : edits) merged.append(inside).append("  ").append(edit).append("\n");
                    merged.append(inside).append("});\n");
                }
            } else {
                for (var edit : edits) merged.append(inside).append(edit.replace("$original", original).replace("$returned", returned))
                        .append("\n");
                if (provider.getServiceType() == query) {
                    merged.append(inside).append("confirmIdentity(").append(original).append(", isIdentified(")
                            .append(returned).append("));\n");
                    if (!actuals.isEmpty() && identities.contains(actuals.get(index).getName()))
                        merged.append(inside).append(identityFlag(actuals.get(index).getName())).append(" = isIdentified(")
                                .append(returned).append(");\n");
                }
            }
            if (collection && provider.getServiceType() == query && !actuals.isEmpty() && identities.contains(actuals.get(index).getName()))
                merged.append(inside).append(identityFlag(actuals.get(index).getName())).append(" = ").append(returned)
                        .append(".length > 0 && ").append(returned).append(".every(isIdentified);\n");
        }
        String executor = transactional ? "trx" : db;
        String mergeIndent = inside;
        if (roles.providerFakes()) {
            ts.append(inside).append("if (!applyProviderFake(").append(quote(domain.getName())).append(", ")
                    .append(quote(binding.getTarget())).append(", ").append(provider.getServiceType() == query).append(", [")
                    .append(String.join(", ", fakeArguments)).append("])) {\n");
            inside += "  ";
        }
        if (provider.isImplicitParticipantCrud()) {
            var formal = formals.getFirst();
            var model = (SppClass) formal.getType();
            var table = peer.repository.table(model.getName());
            String verb = provider.getServiceType() == query ? "find" : provider.getPersistenceOperation();
            if (formals.size() != 1 || executor == null || table == null || verb == null)
                throw unsupported(diagnostic + " without local storage");
            String argument = names.getFirst();
            boolean collection = formal.getArrayDimension() == 1;
            if (collection) {
                ts.append(inside).append("for (const $member of ").append(argument).append(") {\n");
                argument = "$member";
            }
            String line = inside + (collection ? "  " : "");
            if ("insert".equals(verb)) emitBusinessNumbers(ts, line, provider, table, argument, 0);
            if ("update".equals(verb) && binding.getParticipantFacts().get(0) != null) {
                // The provider view carries only the facts the caller shows: the stored row keeps all the others.
                String type = model.getName();
                ts.append(line).append("{\n").append(line).append("  const $stored = model_").append(owner).append(".read")
                        .append(type).append("({});\n");
                for (var key : table.keys())
                    ts.append(line).append("  $stored.").append(key.property()).append(" = ").append(argument).append(".")
                            .append(key.property()).append(";\n");
                ts.append(line).append("  if (!await repository_").append(owner).append(".find").append(type)
                        .append("(").append(executor).append(", $stored, true)) throw new Rejection('PERSISTENCE_MISSING_TARGET');\n");
                for (var fact : binding.getParticipantFacts().get(0)) {
                    var column = table.column(fact);
                    if (column == null || column.field().isQuantum()) continue;
                    ts.append(line).append("  $stored.").append(fact).append(" = ").append(argument).append(".")
                            .append(fact).append(";\n");
                }
                ts.append(line).append("  await repository_").append(owner).append(".update").append(type).append("(")
                        .append(executor).append(", $stored);\n").append(line).append("}\n");
                if (collection) ts.append(inside).append("}\n");
                if (roles.providerFakes()) ts.append(mergeIndent).append("}\n");
                ts.append(merged).append(indent).append("}\n");
                return;
            }
            if (TsTrace.durable(provider))
                peer.emitDetached(ts, line, provider, table, argument, "repository_" + owner);
            else ts.append(line).append("await repository_").append(owner).append(".").append(verb).append(model.getName())
                    .append("(").append(executor).append(", ").append(argument)
                    .append(verb.equals("find") && transactional ? ", true" : "").append(");\n");
            if (verb.equals("find") && !provider.getRoleHydrations().isEmpty())
                ts.append(line).append("if (isIdentified(").append(argument).append(")) ")
                        .append(roles.hydrate(provider, 0, argument, executor, Boolean.toString(transactional))).append(";\n");
            if (collection) ts.append(inside).append("}\n");
        } else if (peer.queries.handles(provider)) {
            if (executor == null) throw unsupported(diagnostic + " outside a read scope");
            for (var lookup : peer.queries.providerQueries(provider))
                ts.append(inside).append("await queries_").append(owner).append(".").append(lookup).append("(")
                        .append(executor).append(", ").append(transactional).append(", ").append(String.join(", ", names)).append(");\n");
        } else if (provider.getScopeItem() != null && !provider.getScopeItem().getPersistenceRules().isEmpty()) {
            if (!transactional) throw unsupported(diagnostic + " outside a LOCAL transaction");
            for (var write : provider.getScopeItem().getPersistenceRules()) {
                var table = peer.repository.table(write.objectType());
                var target = formals.get(write.argumentIndex());
                String operation = write.operation();
                if (table == null || target.getType() != table.model() || target.getArrayDimension() > 1
                        || !Set.of("insert", "update").contains(operation)
                        || operation.equals("update") && table.ordinary().isEmpty())
                    throw unsupported(diagnostic + " with a persistence rule");
                var keys = new HashSet<String>();
                for (var key : write.keys())
                    if (key.argumentIndex() != write.argumentIndex()
                            || !key.getObjectIdPath().equals(key.getRepositoryObjectIdPath())
                            || !keys.add(key.getObjectIdPath())) throw unsupported(diagnostic + " with projected keys");
                if (!keys.equals(Set.copyOf(peer.repository.keys(table.model().getName()))))
                    throw unsupported(diagnostic + " without all primary keys");
                String argument = names.get(write.argumentIndex());
                String line = inside;
                if (target.getArrayDimension() == 1) {
                    ts.append(inside).append("for (const $member of ").append(argument).append(") {\n");
                    argument = "$member";
                    line = inside + "  ";
                }
                if (operation.equals("insert")) emitBusinessNumbers(ts, line, provider, table, argument, write.argumentIndex());
                for (var column : table.keys()) {
                    String value = TsRepository.fact(argument, column.property());
                    String missing = peer.repository.keyValue(table, column, value) + " == null";
                    if ("String".equals(column.field().getType().getName()) && peer.repository.blankKey(table, column) == null)
                        missing += " || " + value + ".trim() === ''";
                    ts.append(line).append("if (").append(missing).append(") throw new Rejection('PERSISTENCE_MISSING_KEY');\n");
                }
                if (TsTrace.durable(provider))
                    peer.emitDetached(ts, line, provider, table, argument, "repository_" + owner);
                else ts.append(line).append("await repository_").append(owner).append(".").append(operation)
                        .append(table.model().getName()).append("(trx, ").append(argument).append(");\n");
                if (target.getArrayDimension() == 1) ts.append(inside).append("}\n");
            }
        } else if (Set.of(calculate, check).contains(provider.getServiceType())) {
            peer.registerRule(provider);
            ts.append(inside).append("rules_").append(owner).append(".").append(provider.getFuncName()).append("(")
                    .append(String.join(", ", names)).append(");\n");
        } else throw unsupported(diagnostic + " without a supported provider operation");
        if (roles.providerFakes()) ts.append(mergeIndent).append("}\n");
        ts.append(merged).append(indent).append("}\n");
    }

    private final Set<SppServiceCall> guarded = new HashSet<>();

    private static boolean quantumCall(SppService service) {
        return service.isDeclaredQuantumService()
                || service.getLocalServiceProvider() != null && service.getLocalServiceProvider().isDeclaredQuantumService();
    }

    private static boolean containsScopedCheck(List<IServiceBodyStatement> steps) {
        for (var step : steps) {
            if (step instanceof SppServiceCall call) {
                if (!call.isBreaksTransaction() && (call.getIdentityTarget() != null || call.getCallee() != null
                        && call.getCallee().getServiceType() == check)) return true;
            } else if (step instanceof ConditionalBlock branch) {
                if (containsScopedCheck(branch.getThenStatements()) || containsScopedCheck(branch.getElseStatements()))
                    return true;
            } else if (step instanceof LoopBlock loop) {
                if (containsScopedCheck(loop.getBody())) return true;
            } else if (step instanceof ExecuteBlock) return true;
        }
        return false;
    }

    private static boolean queryGroup(List<IServiceBodyStatement> statements) {
        return statements.stream().allMatch(step -> step instanceof SppServiceCall call && call.getCallee() != null
                && call.getCallee().getServiceType() == query && call.getGuardStatements() == null);
    }

    /** A claimed distributed environment: the {@code TargetEmitExtension} realizes the declared mode (AT, TCC, ...). */
    private boolean distributedModes;
    private boolean localRequestClaims;

    TsScenarios localRequestClaims(boolean enabled) {
        this.localRequestClaims = enabled;
        return this;
    }

    TsScenarios distributedModes(boolean distributed) {
        this.distributedModes = distributed;
        return this;
    }

    private List<IServiceBodyStatement> transactionSteps(SppScenario scenario, TransactionBlock block)
            throws CompilationException {
        if (!distributedModes && block.isParallelOrdinaryUpdates() && !"LOCAL".equals(block.getDeclaredMode())
                || !"REQUIRED".equals(block.getPropagation())
                || !distributedModes && !Set.of("", "DB", "LOCAL").contains(Objects.toString(block.getDeclaredMode(), "")))
            throw unsupported("transaction options in " + scenario.getFuncName());
        return scenario.transactionStatementsInSourceOrder(block);
    }

    private void emitFailure(StringBuilder ts, SppScenario scenario, TransactionFailureBlock failure, String indent,
                             Set<String> identities, String db, Completion completion) throws CompilationException {
        if (failure.getContractTarget() == null)
            throw unsupported("transaction failure disposition without a result contract in " + scenario.getFuncName());
        String contract = readPath(failure.getContractTarget());
        var participants = new ArrayList<String>();
        for (var participant : parameters(scenario)) participants.add(variable(participant.getName()));
        var flags = new ArrayList<String>();
        for (var path : identities) flags.add(identityFlag(path));
        // A scenario loop over too many elements refuses the whole request: the disposition never takes it over, and
        // a refusal inside the disposition answers with its own code.
        boolean loops = ScenarioLoopRules.containsLoop(failure.getTransaction().getTransactionCallList())
                || ScenarioLoopRules.containsLoop(failure.getFailureHandler().getExecuteCallList());
        String refusal = "$e instanceof Rejection && $e.code === '" + ScenarioLoopRules.BOUND_EXCEEDED + "'";
        ts.append(indent).append("{\n")
                .append(indent).append("  ").append(contract).append(".resultInfo = resultInfo;\n")
                .append(indent).append("  const $flags = [").append(String.join(", ", flags)).append("];\n");
        if (loops) ts.append(indent).append("  let $refused: unknown;\n")
                .append(indent).append("  try {\n");
        String inner = loops ? indent + "  " : indent;
        ts.append(inner).append("  await transactionOutcome(").append(db).append(", [")
                .append(String.join(", ", participants)).append("], resultInfo, async (trx) => {\n");
        if (loops) ts.append(inner).append("    try {\n");
        String steps = loops ? inner + "      " : inner + "    ";
        emitSteps(ts, scenario, transactionSteps(scenario, failure.getTransaction()), steps, true, identities, db, null);
        finishMemberChanges(ts, steps);
        emitCompletion(ts, steps, scenario, completion, failure);
        if (loops) ts.append(inner).append("    } catch ($e) {\n")
                .append(inner).append("      if (").append(refusal).append(") $refused = $e;\n")
                .append(inner).append("      throw $e;\n")
                .append(inner).append("    }\n");
        ts.append(inner).append("  }, async ($rolledBack) => {\n");
        if (loops) ts.append(inner).append("    if ($refused) throw $refused;\n")
                .append(inner).append("    try {\n"); // the disposition follows at its usual indent
        for (int index = 0; index < flags.size(); index++)
            ts.append(indent).append("    if ($rolledBack) ")
                    .append(flags.get(index)).append(" = $flags[").append(index).append("];\n");
        ts.append(indent).append("    ").append(contract).append(".resultInfo = resultInfo;\n");
        var disposition = failure.getFailureHandler().getSppServiceCallList();
        if (completion == null) {
            emitSteps(ts, scenario, disposition, indent + "    ", false, identities, db, null);
        } else {
            ts.append(indent).append("    await ").append(db).append(".transaction().execute(async (trx) => {\n");
            emitSteps(ts, scenario, disposition, indent + "      ", true, identities, db, null);
            finishMemberChanges(ts, indent + "      ");
            ts.append(indent).append("      if ($rolledBack) {\n")
                    .append(indent).append("        resultInfo.handled = true;\n")
                    .append(indent).append("        await $confirm(trx, ")
                    .append(completion.boundary() == failure ? completion.reply() : "null").append(");\n")
                    .append(indent).append("      }\n")
                    .append(indent).append("    });\n");
        }
        if (loops) ts.append(inner).append("    } catch ($e) {\n")
                .append(inner).append("      if (").append(refusal).append(") $refused = $e;\n")
                .append(inner).append("      throw $e;\n")
                .append(inner).append("    }\n");
        ts.append(inner).append("  });\n");
        if (loops) ts.append(indent).append("  } catch ($e) {\n")
                .append(indent).append("    if (").append(refusal).append(") throw $e;\n")
                .append(indent).append("    throw $refused ?? $e;\n")
                .append(indent).append("  }\n");
        ts.append(indent).append("}\n");
    }

    private void emitPersistence(StringBuilder ts, String indent, SppServiceCall call, boolean transactional)
            throws CompilationException {
        var callee = call.getCallee();
        var scope = callee.getScopeItem();
        String detail = "explicit APP persistence on " + callee.getFuncName();
        if (!transactional || callee.getServiceType() != update || !scope.isLocal() || scope.isAsync()
                || callee.hasBusinessImplementation()
                || !callee.getOwnedRoleWrites().isEmpty()) throw unsupported(detail);
        for (var write : scope.getPersistenceRules()) {
            var table = repository.table(write.objectType());
            var target = call.getSppParameterList().get(write.argumentIndex());
            var version = scope.getPersistenceVersions().stream()
                    .filter(rule -> rule.proposed().argumentIndex() == write.argumentIndex()).findFirst().orElse(null);
            boolean collection = target.isParticipantCollection();
            String operation = write.operation();
            if (table == null || target.getType() != table.model() || target.getArrayDimension() != 0 && !collection
                    || !Set.of("insert", "insertIfAbsent", "upsert", "update", "delete").contains(operation)
                    || operation.equals("update") && table.ordinary().isEmpty()
                    || operation.equals("delete") && table.hasQuantum())
                throw unsupported(detail);
            Set<String> keys = new HashSet<>();
            for (var key : write.keys())
                if (key.argumentIndex() != write.argumentIndex()
                        || !key.getObjectIdPath().equals(key.getRepositoryObjectIdPath())
                        || !keys.add(key.getObjectIdPath())) throw unsupported(detail + " with projected keys");
            if (!keys.equals(Set.copyOf(repository.keys(table.model().getName()))))
                throw unsupported(detail + " without all primary keys");
            String argument = readPath(target.getName());
            ts.append(indent).append("if (").append(argument).append(" == null) throw new Rejection('PERSISTENCE_MISSING_TARGET');\n");
            String line = indent;
            if (collection) {
                ts.append(line).append("for (const $member of ").append(argument).append(") {\n");
                argument = "$member";
                line += "  ";
                ts.append(line).append("if ($member == null) throw new Rejection('PERSISTENCE_MISSING_TARGET');\n");
            }
            if (operation.equals("insert")) emitBusinessNumbers(ts, line, callee, table, argument, write.argumentIndex());
            for (var column : table.keys()) {
                String value = TsRepository.fact(argument, column.property());
                String effective = repository.keyValue(table, column, value);
                String missing = effective + " == null";
                if ("String".equals(column.field().getType().getName()) && repository.blankKey(table, column) == null)
                    missing += " || " + value + ".trim() === ''";
                ts.append(line).append("if (").append(missing)
                        .append(") throw new Rejection('PERSISTENCE_MISSING_KEY');\n");
            }
            boolean upsertWritten = false;
            if (TsTrace.durable(callee)) {
                emitDetached(ts, line, callee, table, argument, "repository");
            } else if (version != null) {
                emitVersionedWrite(ts, line, call, table, version, argument);
            } else {
                boolean alternate = operation.equals("upsert") || operation.equals("insertIfAbsent");
                // The members a request supplied inside the owner follow its insert; an insertIfAbsent or an upsert stores
                // them only when it inserted the row (the repository function reports it for an owner of stored collections).
                boolean members = repository.members().stores(table.model()) && table.relationships() == null;
                boolean reported = members && alternate;
                ts.append(line);
                if (reported) ts.append("if (");
                ts.append("await repository.").append(alternate ? "insert" : operation)
                        .append(table.model().getName()).append("(trx, ").append(argument);
                if (alternate) ts.append(", ").append(quote(operation));
                ts.append(reported ? ")) {\n" : ");\n");
                if (reported) {
                    repository.members().emitInserts(ts, line + "  ", "$members", table.model(), argument);
                    if (operation.equals("upsert")) {
                        // A hit writes the owner the request carries: only members loaded in this call (with a
                        // baseline) are written; the members the request carries are accepted, not written.
                        ts.append(line).append("} else {\n");
                        repository.members().emitWriteBacks(ts, line + "  ", "$members", table.model(), argument, true);
                    }
                    ts.append(line).append("}\n");
                    upsertWritten = operation.equals("upsert");
                } else if (members && operation.equals("insert"))
                    repository.members().emitInserts(ts, line, "$members", table.model(), argument);
            }
            // update and upsert store the changed existing members; insertIfAbsent writes nothing. An
            // upsert writes the owner the request carries: only members loaded in this call (with a baseline) are written.
            if (operation.equals("update")) repository.members().emitWriteBacks(ts, line, "$members", table.model(), argument);
            else if (operation.equals("upsert") && !upsertWritten) repository.members().emitWriteBacks(ts, line, "$members", table.model(), argument, true);
            if (collection) ts.append(indent).append("}\n");
        }
    }

    private void emitVersionedWrite(StringBuilder ts, String indent, SppServiceCall call, SpringDomainEmitter.Table table,
                                    PersistenceVersion version, String argument) throws CompilationException {
        var column = table.column(version.proposed().getObjectIdPath());
        if (column == null || table.hasQuantum() || !table.ordinary().contains(column))
            throw unsupported("version outside ordinary columns on " + call.getCallee().getFuncName());
        boolean internal = version.expected().argumentIndex() == version.proposed().argumentIndex();
        String expected;
        ts.append(indent).append("{\n");
        String line = indent + "  ";
        if (internal) {
            ts.append(line).append("const $baseline = storageRevision(").append(argument).append(");\n")
                    .append(line).append("if ($baseline === null) throw new Rejection('PERSISTENCE_READ_REVISION_REQUIRED');\n");
            expected = "$baseline.versions?.[" + column.name() + "]";
        } else {
            String source = readPath(call.getSppParameterList().get(version.expected().argumentIndex()).getName());
            expected = TsRepository.fact(source, version.expected().getObjectIdPath());
        }
        ts.append(line).append("const $expected = ").append(expected).append(";\n")
                .append(line).append("if ($expected == null) throw new Rejection('PERSISTENCE_VERSION_REQUIRED');\n");
        if (version.advanceVersion())
            ts.append(line).append("const $next = integer(add(decimal($expected), decimal(1)), ")
                    .append(column.type().equals("BIGINT") ? 64 : 32).append(");\n");
        ts.append(line).append("await repository.update").append(table.model().getName()).append("(trx, ")
                .append(argument).append(", { column: ").append(column.name()).append(", expected: $expected.toString()")
                .append(version.advanceVersion() ? ", next: $next" : "").append(" });\n");
        if (version.advanceVersion())
            ts.append(line).append(argument).append(".").append(column.property().replace(".", "!.")).append(" = $next;\n");
        ts.append(indent).append("}\n");
    }

    private void emitCrud(StringBuilder ts, String indent, SppServiceCall call, boolean transactional,
                          Set<String> identities, String db) throws CompilationException {
        var callee = call.getCallee();
        var args = call.getSppParameterList();
        var argument = args.getFirst();
        String model = argument.getType().getName();
        var table = argument.getType() instanceof SppClass type ? repository.playerTable(type) : null;
        String verb = callee.getServiceType() == query ? "find" : callee.getPersistenceOperation();
        if (("find".equals(verb) || table == null && "update".equals(verb) && transactional) && args.size() == 1
                && argument.getArrayDimension() == 0 && !argument.isParticipantCollection()
                && argument.getType() instanceof SppClass role
                && (table == null || table.model() != role)
                && emitForeignFind(ts, indent, role, argument, verb, transactional, identities, db, table != null)) return;
        if (table == null || args.size() != 1 || verb == null
                || argument.getArrayDimension() != 0 && !argument.isParticipantCollection()
                || !Set.of("find", "insert", "update", "delete").contains(verb)
                || !transactional && !verb.equals("find")
                || !verb.equals("find") && !table.model().getName().equals(model)
                || verb.equals("update") && table.ordinary().isEmpty() && !bareOwnerUpdate(table)
                || verb.equals("delete") && table.hasQuantum())
            throw unsupported("CRUD " + callee.getFuncName());
        if (verb.equals("update") && table.ordinary().isEmpty()) {
            // An owner without ordinary facts: its update writes back its changed members, no owner UPDATE (S13).
            String target = argument.isParticipantCollection() ? "$member" : readPath(argument.getName()) + (argument.getName().contains(".") ? "!" : "");
            if (argument.isParticipantCollection())
                ts.append(indent).append("for (const $member of ").append(readPath(argument.getName())).append(") {\n");
            repository.members().emitWriteBacks(ts, argument.isParticipantCollection() ? indent + "  " : indent, "$members", table.model(), target);
            if (argument.isParticipantCollection()) ts.append(indent).append("}\n");
            return;
        }
        String parameter = readPath(argument.getName()) + (argument.getName().contains(".") ? "!" : "");
        boolean lookup = verb.equals("find");
        boolean identified = lookup && identities.contains(argument.getName());
        boolean hydrate = lookup && table.model().getName().equals(model) && !callee.getRoleHydrations().isEmpty();
        String executor = transactional ? "trx" : db;
        String lock = Boolean.toString(transactional);
        if (argument.isParticipantCollection()) {
            ts.append(indent).append("{\n");
            if (identified) ts.append(indent).append("  let $found = ").append(parameter).append(".length > 0;\n");
            ts.append(indent).append("  for (const $member of ").append(parameter).append(") {\n");
            if ("insert".equals(verb)) emitBusinessNumbers(ts, indent + "    ", callee, table, "$member", 0);
            ts.append(indent).append("    ");
            if (identified || hydrate) ts.append("const $identified = ");
            ts.append("await repository.").append(verb).append(table.model().getName()).append("(")
                    .append(transactional ? "trx" : db).append(", $member")
                    .append(lookup && transactional ? ", true" : "").append(");\n");
            if ("update".equals(verb))
                repository.members().emitWriteBacks(ts, indent + "    ", "$members", table.model(), "$member");
            if ("insert".equals(verb) && table.relationships() == null)
                repository.members().emitInserts(ts, indent + "    ", "$members", table.model(), "$member");
            if (hydrate) {
                ts.append(indent).append("    const $hydrated = $identified && ")
                        .append(roles.hydrate(callee, 0, "$member", executor, lock)).append(";\n");
            }
            if (identified) ts.append(indent).append(hydrate ? "    $found &&= $hydrated;\n" : "    $found &&= $identified;\n");
            ts.append(indent).append("  }\n");
            if (identified) ts.append(indent).append("  ").append(identityFlag(argument.getName())).append(" = $found;\n");
            ts.append(indent).append("}\n");
            return;
        }
        if ("insert".equals(verb)) emitBusinessNumbers(ts, indent, callee, table, parameter, 0);
        if (TsTrace.durable(callee)) {
            emitDetached(ts, indent, callee, table, parameter, "repository");
            return;
        }
        ts.append(indent);
        if (identified)
            ts.append(identityFlag(argument.getName())).append(" = ");
        String lookupEnd = hydrate ? ") && " + roles.hydrate(callee, 0, parameter, executor, lock) : ")";
        ts.append("await repository.").append(verb).append(table.model().getName()).append("(")
                .append(executor).append(", ").append(parameter)
                .append(lookup && transactional ? ", true" : "").append(lookupEnd).append(";\n");
        if ("update".equals(verb)) repository.members().emitWriteBacks(ts, indent, "$members", table.model(), parameter);
        if ("insert".equals(verb) && table.relationships() == null)
            repository.members().emitInserts(ts, indent, "$members", table.model(), parameter);
    }

    /** Member write-back S13: an owner row whose only facts beside its key are stored member collections. */
    private boolean bareOwnerUpdate(SpringDomainEmitter.Table table) {
        return table.performer() == null && table.relationships() == null && !table.hasQuantum()
                && repository.members().writesBack(table.model());
    }

    /** A role played by a fact of another domain of the same LOCAL application: read that domain's row, copy the mapped facts. */
    private boolean emitForeignFind(StringBuilder ts, String indent, SppClass role, SppParameter argument,
                                    String verb, boolean transactional, Set<String> identities, String db,
                                    boolean hasLocalPlayerTable) throws CompilationException {
        var play = domain.getRuleBlock().getRolePlays().stream()
                .filter(candidate -> candidate.role().equals(role.getName())).findFirst().orElse(null);
        if (play == null || !play.codeTables().isEmpty()) return false;
        var peer = roles.repository(play.providerDomain());
        var table = peer == null ? null : peer.table(play.providerType());
        if (table == null) return false;
        var inverse = new LinkedHashMap<String, String>();
        play.fields().forEach((roleFact, playerFact) -> inverse.put(playerFact, roleFact));
        String owner = play.providerDomain();
        boolean sameDomain = owner.equals(domain.getName());
        // The whole-row lookup can find a consumer table by the foreign player's simple name.
        // Reads that need conversion must use the declared provider in that case as well.
        if (hasLocalPlayerTable && inverse.entrySet().stream().noneMatch(entry ->
                convertsPlayedFact(table.model().getField(entry.getKey()), role.getField(entry.getValue()), sameDomain)))
            return false;
        for (var key : table.keys())
            if (!inverse.containsKey(key.property()))
                throw unsupported("foreign role lookup without key " + key.property() + " on " + role.getName());
        providerImports.add(owner);
        String parameter = readPath(argument.getName()) + (argument.getName().contains(".") ? "!" : "");
        String type = play.providerType();
        String executor = transactional ? "trx" : db;
        ts.append(indent).append("{\n").append(indent).append("  const $player = model_").append(owner).append(".read")
                .append(type).append("({});\n");
        for (var key : table.keys())
            ts.append(indent).append("  $player.").append(key.property()).append(" = ").append(parameter).append(".")
                    .append(inverse.get(key.property())).append(";\n");
        if ("update".equals(verb)) {
            ts.append(indent).append("  if (!await repository_").append(owner).append(".find").append(type)
                    .append("(trx, $player, true)) throw new Rejection('PERSISTENCE_MISSING_TARGET');\n");
            for (var entry : inverse.entrySet()) {
                var fact = table.column(entry.getKey());
                if (fact == null || fact.field().isQuantum() || table.keys().stream().anyMatch(key -> key == fact)) continue;
                ts.append(indent).append("  $player.").append(entry.getKey()).append(" = ").append(parameter).append(".")
                        .append(entry.getValue()).append(";\n");
            }
            ts.append(indent).append("  await repository_").append(owner).append(".update").append(type)
                    .append("(trx, $player);\n").append(indent).append("}\n");
            return true;
        }
        String lookup = "await repository_" + owner + ".find" + type + "(" + executor + ", $player"
                + (transactional ? ", true" : "") + ")";
        if (roles.providerFakes() && !owner.equals(domain.getName()))
            // The real row is read first and a fake only overlays the facts it names.
            ts.append(indent).append("  const $stored = ").append(lookup).append(";\n")
                    .append(indent).append("  const $found = applyProviderFake(").append(quote(domain.getName())).append(", ")
                    .append(quote(owner + ".find" + type)).append(", true, [{ name: ").append(quote(argument.getParticipantWireName()))
                    .append(", type: ").append(quote(type)).append(", value: $player, read: model_").append(owner)
                    .append(".read").append(type).append(" }]) || $stored;\n");
        else ts.append(indent).append("  const $found = ").append(lookup).append(";\n");
        ts.append(indent).append("  confirmIdentity(").append(parameter).append(", $found);\n");
        if (identities.contains(argument.getName()))
            ts.append(indent).append("  ").append(identityFlag(argument.getName())).append(" = $found;\n");
        ts.append(indent).append("  if ($found) {\n");
        inverse.forEach((playerFact, roleFact) -> {
            var origin = table.model().getField(playerFact);
            var fact = role.getField(roleFact);
            String value = "$player." + playerFact;
            if (convertsPlayedFact(origin, fact, sameDomain)) {
                playedFactTypes.add(fact.getType());
                value = "model.$readPlayedFact(" + value + ", " + quote(role.getName() + "." + roleFact)
                        + ", input => " + readExact(fact, "input", "model.") + ")";
            }
            ts.append(indent).append("    ").append(parameter).append(".").append(roleFact)
                    .append(" = ").append(value).append(";\n");
        });
        ts.append(indent).append("  }\n");
        TsMembers.emitLoads(ts, indent + "  ", "$members", TsMembers.of(role), executor, parameter);
        ts.append(indent).append("}\n");
        return true;
    }

    private static boolean convertsPlayedFact(SppField origin, SppField fact, boolean sameDomain) {
        return origin != null && fact != null && origin.getType() != fact.getType()
                && SpringDomainEmitter.sameNamedModel(origin, fact, sameDomain);
    }

    private void emitDetached(StringBuilder ts, String line, SppService service, SpringDomainEmitter.Table table,
                              String argument, String module) throws CompilationException {
        if (service.isImplicitParticipantCrud()) {
            ts.append(line).append("if (").append(argument).append(" == null) throw new Rejection('PERSISTENCE_MISSING_TARGET');\n");
            for (var key : table.keys()) {
                String value = TsRepository.fact(argument, key.property());
                String missing = repository.keyValue(table, key, value) + " == null";
                if ("String".equals(key.field().getType().getName()) && repository.blankKey(table, key) == null)
                    missing += " || " + value + ".trim() === ''";
                ts.append(line).append("if (").append(missing).append(") throw new Rejection('PERSISTENCE_MISSING_KEY');\n");
            }
        }
        ts.append(line).append("await appendInsert(this.db, ").append(TsTrace.name(service)).append(", ")
                .append(module).append(".insertValues").append(table.model().getName()).append("(").append(argument)
                .append("));\n");
    }

    private static void emitBusinessNumbers(StringBuilder ts, String indent, SppService callee,
                                            SpringDomainEmitter.Table table, String parameter, int argumentIndex)
            throws CompilationException {
        if (callee.getScopeItem() != null) {
            for (var number : callee.getScopeItem().getBusinessNumbers()) {
                if (number.target().argumentIndex() != argumentIndex) continue;
                var column = table.column(number.target().getObjectIdPath());
                if (column == null) throw unsupported("unmapped business number on " + callee.getFuncName());
                String path = parameter + "." + column.property();
                ts.append(indent).append("if (").append(path).append(" == null || ").append(path).append(".trim() === '') ")
                        .append(path).append(" = ").append(quote(number.prefix() + "-")).append(" + uuid7();\n");
            }
        }
    }

    private static void emitReadKeys(StringBuilder ts, String indent, SppScenario scenario, SppServiceCall call,
                                     StringBuilder body) throws CompilationException {
        var keys = call.getBoundReadKeys();
        if (keys.isEmpty()) throw unsupported("unresolved read keys in " + scenario.getFuncName());
        var assignments = new StringBuilder();
        var initialized = new HashSet<String>();
        ts.append(indent).append("{\n");
        String inner = indent + "  ";
        for (int index = 0; index < keys.size(); index++) {
            var key = keys.get(index);
            ts.append(inner).append("const $readKey").append(index).append(" = ")
                    .append(readKeyValue(scenario, key)).append(";\n");
            for (var parent : key.parents()) {
                if (initialized.add(parent.path()))
                    assignments.append(inner).append(readPath(parent.path())).append(" ??= model.read")
                            .append(parent.type()).append("({});\n");
            }
            assignments.append(inner).append(readPath(key.target())).append(" = $readKey")
                    .append(index).append(";\n");
        }
        ts.append(assignments).append(body).append(assignments).append(indent).append("}\n");
    }

    static String readPath(String path) throws CompilationException {
        var parts = path.split("\\.");
        var reference = new StringBuilder(variable(parts[0]));
        for (int index = 1; index < parts.length; index++) {
            if (index > 1) reference.append("!.");
            else reference.append('.');
            reference.append(parts[index]);
        }
        return reference.toString();
    }

    private static String readKeyValue(SppScenario scenario, SppServiceCall.BoundReadKey key)
            throws CompilationException {
        var field = key.field();
        if (field.getNumericAdapter() != null || key.source() != null && key.source().getNumericAdapter() != null)
            throw unsupported("read key numeric adapter on " + key.target());
        if (key.blank()) return TsBlank.write(
                com.servpp.lang.models.app.BlankPolicy.resolve(scenario.getDeclaringDomain(), field), field);
        if (key.sourcePath() != null) {
            String source = readPath(key.sourcePath());
            if (!TsExpressions.numeric(field)) return source;
            String converted = TsExpressions.convertReadKey(field, "decimal(" + source + ")");
            return source + " == null ? null : " + converted;
        }
        if (TsExpressions.numeric(field))
            return TsExpressions.convertReadKey(field, "decimal(" + quote(key.numericLiteral()) + ")");
        String value = key.source() instanceof SppConstant constant ? constant.getLiteral() : key.value();
        if (value.startsWith("\"") || value.equals("true") || value.equals("false")) return value;
        if (value.startsWith("'") && value.endsWith("'"))
            return "\"" + value.substring(1, value.length() - 1).replace("\\'", "'").replace("\"", "\\\"") + "\"";
        throw unsupported("read key literal " + key.target());
    }

    private void emitUniqueRead(StringBuilder ts, String indent, SppServiceCall call, boolean transactional,
                                Set<String> identities, String db) throws CompilationException {
        var callee = call.getCallee();
        var args = call.getSppParameterList();
        var model = callee.getImplicitCrudTarget();
        var table = model == null ? null : repository.table(model.getName());
        if (table == null || args.size() != 1 || args.getFirst().getType() != model
                || !callee.getRoleHydrations().isEmpty())
            throw unsupported("non-primary unique read without a direct local table on " + callee.getFuncName());
        String target = args.getFirst().getName();
        String participant = readPath(target) + (target.contains(".") ? "!" : "");
        ts.append(indent).append("let $unique = ").append(transactional ? "trx" : db)
                .append(".selectFrom(").append(table.name()).append(").selectAll()").append(TsRepository.selectInstants(table))
                .append(repository.selectRevision(table)).append(".limit(2);\n");
        var missing = new ArrayList<String>();
        for (var key : call.getBoundReadKeys()) {
            var column = key.target().startsWith(target + ".")
                    ? table.column(key.target().substring(target.length() + 1)) : null;
            if (column == null || column.field().isQuantum() || column.property().contains("."))
                throw unsupported("unmapped unique read predicate " + key.target());
            boolean nullableBlank = key.blank() && !table.keys().contains(column);
            String fact = participant + "." + column.property();
            String value = nullableBlank ? fact : repository.keyValue(table, column, fact);
            String local = "$uniqueKey" + missing.size();
            ts.append(indent).append("const ").append(local).append(" = ").append(value).append(";\n");
            if (!nullableBlank) missing.add(local + " === null");
            else missing.add("false");
            ts.append(indent).append("if (").append(local).append(" !== null) $unique = $unique.where(")
                    .append(column.name()).append(", '=', ").append(TsRepository.encodeValue(table, column, local, false))
                    .append(");\n");
            if (nullableBlank)
                ts.append(indent).append("else $unique = $unique.where(").append(column.name()).append(", 'is', null);\n");
        }
        ts.append(indent).append("const $rows = ").append(String.join(" || ", missing)).append(" ? [] : await $unique")
                .append(transactional ? ".forUpdate()" : "").append(".execute();\n")
                .append(indent).append("if ($rows.length > 1) throw new Rejection(")
                .append(call.getUniqueCodeJava()).append(");\n")
                .append(indent).append("const $row = $rows[0];\n");
        if (identities.contains(target)) ts.append(indent).append(identityFlag(target)).append(" = $row !== undefined;\n");
        ts.append(indent).append("confirmIdentity(").append(participant).append(", $row !== undefined);\n");
        ts.append(indent).append("if ($row) repository.hydrate").append(model.getName())
                .append("(").append(participant).append(", $row);\n");
        if (!table.hasQuantum())
            ts.append(indent).append("else rememberStorageRevision(").append(participant).append(", null);\n");
        TsMembers.emitLoads(ts, indent, "$members", TsMembers.of(model), transactional ? "trx" : db, participant);
    }

    static String identityFlag(String target) throws CompilationException {
        return "found_" + variable(target.replace(".", "$"));
    }

    TsRepository externalRepository(String owner) {
        return roles.repository(owner);
    }

    boolean anyQuantum() {
        return roles.anyQuantum();
    }

    String ownerOfTable(String model) {
        return roles.ownerOfTable(model);
    }

    TsRepository externalRepository(SppClass reference) {
        if (reference.getReferenceSource() == null) return null;
        return roles.repository(reference.getReferenceSource().split("\\.", 2)[0]);
    }

    boolean hasRoleHydration() {
        return roles.hasHydration();
    }

    String roles() {
        return roles.emit();
    }

    String queries() throws CompilationException {
        return queries.emit();
    }

    static String signature(SppService service) throws CompilationException {
        var args = new ArrayList<String>();
        for (var parameter : parameters(service)) {
            if (!parameter.getName().matches("[A-Za-z_][A-Za-z_0-9]*"))
                throw unsupported("parameter " + parameter.getName() + " in " + service.getFuncName());
            String type = parameter.getArrayDimension() == 0 && parameter.getType() instanceof SppClass model
                    && model.getType() != null ? "model." + model.getName()
                    : type(parameter, "model.");
            args.add(variable(parameter.getName()) + ": " + type);
        }
        return String.join(", ", args);
    }

    void registerUnit(SppService service) throws CompilationException {
        if (service.isDeclaredQuantumService() && !service.hasLocalServiceBinding()) {
            registerPlan(service);
            return;
        }
        if (service.getServiceType() != check && service.getServiceType() != calculate)
            throw unsupported("atomic test service " + service.getFuncName());
        registerRule(service);
    }

    /** A quantum update as a plain function over its participants that lists the transfers it makes (for unit tests). */
    private void registerPlan(SppService service) throws CompilationException {
        if (rules.containsKey(service)) return;
        var statements = service.getDeclaredJavaStatements();
        if (statements == null || statements.isEmpty()) throw unsupported("quantum update " + service.getFuncName());
        var ts = new StringBuilder("export function ").append(service.getFuncName()).append("(").append(signature(service))
                .append("): Array<{ source: string; sourceKey: string; destination: string; destinationKey: string; amount: Decimal }> {\n")
                .append("  const $moves: Array<{ source: string; sourceKey: string; destination: string; destinationKey: string; amount: Decimal }> = [];\n");
        var positions = new TreeMap<String, SpringTestEmitter.UnitPosition>(String.CASE_INSENSITIVE_ORDER);
        if (statements.size() == 1 && statements.getFirst() instanceof QuantumTransferStatement transfer) {
            ts.append("  $moves.push({ ");
            positions.put(transfer.source().getValue(), endpoint(ts, service, transfer.source(), "source", Map.of()));
            ts.append(", ");
            positions.put(transfer.destination().getValue(), endpoint(ts, service, transfer.destination(), "destination", Map.of()));
            ts.append(", amount: ").append(new TsExpressions(service).decimal(transfer.amount())).append(" });\n");
            ts.append("  if ($moves[0].amount.lt(0)) throw new Rejection(\"QUANTUM_TRANSFER_INVALID_AMOUNT\");\n");
        } else {
            var registered = new LinkedHashSet<String>();
            lowerPlan(ts, "  ", service, new TsExpressions(service), statements, Map.of(), registered, positions, true);
            plans.add(service);
            // Native journals every position of the update's legs once any leg moves, an untaken branch's at zero.
            if (!registered.isEmpty()) {
                ts.append("  if ($moves.length > 0) {\n");
                for (var leg : registered) ts.append("    ").append(leg).append("\n");
                ts.append("  }\n");
            }
        }
        ts.append("  if ($moves.length > 0) {\n");
        ts.append("    const $owners = new Set<string>();\n");
        for (var entry : positions.entrySet()) {
            String path = entry.getKey();
            int dot = path.lastIndexOf('.');
            String participant = path.substring(0, dot);
            String property = path.substring(dot + 1);
            String[] parts = participant.split("\\.");
            String receiver = variable(parts[0]);
            if (parts.length == 2) receiver += "." + parts[1];
            boolean collection = SpringTestEmitter.unitCollection(service, participant);
            if (collection) {
                ts.append("    for (const $member of ").append(receiver).append(" ?? []) {\n");
                receiver = "$member";
            }
            var position = entry.getValue();
            String key = unitRowKey(receiver, position.keys());
            ts.append(collection ? "      " : "    ").append("checkOpening($owners, ").append(quote(position.attribute()))
                    .append(", ").append(key).append(", ").append(receiver).append(".").append(property).append(");\n");
            if (collection) ts.append("    }\n");
        }
        ts.append("  }\n");
        planPositions.put(service, positions);
        rules.put(service, ts.append("  return $moves;\n}\n\n").toString());
    }

    /** True when the unit plan of {@code service} is a body other than one transfer (its legs are matched net per position). */
    boolean listPlan(SppService service) {
        return plans.contains(service);
    }

    Map<String, SpringTestEmitter.UnitPosition> unitPlan(SppService service) {
        return planPositions.get(service);
    }

    /**
     * The plan of a body other than one transfer, over the statements the settlement lowers: transfers, if/else, blocks
     * and a trailing each over a collection participant. A negative amount rejects the update (a missing one is zero),
     * as on native. {@code members}: loop variable to its collection participant; {@code registered}: the legs on
     * scalar participants.
     */
    private void lowerPlan(StringBuilder ts, String indent, SppService service, TsExpressions expressions,
                           List<IJavaStatement> statements, Map<String, SppClass> members, Set<String> registered,
                           Map<String, SpringTestEmitter.UnitPosition> positions, boolean top)
            throws CompilationException {
        for (int index = 0; index < statements.size(); index++) {
            var statement = statements.get(index);
            if (statement instanceof QuantumTransferStatement transfer) {
                var leg = new StringBuilder();
                var from = endpoint(leg, service, transfer.source(), "source", members);
                leg.append(", ");
                var to = endpoint(leg, service, transfer.destination(), "destination", members);
                for (var side : List.of(Map.entry(transfer.source().getValue(), from), Map.entry(transfer.destination().getValue(), to)))
                    positions.put(side.getKey(), side.getValue());
                ts.append(indent).append("{\n")
                        .append(indent).append("  const $amount = ").append(expressions.decimal(transfer.amount())).append(";\n")
                        .append(indent).append("  if ($amount.lt(0)) throw new Rejection(\"QUANTUM_TRANSFER_INVALID_AMOUNT\");\n")
                        .append(indent).append("  $moves.push({ ").append(leg).append(", amount: $amount });\n")
                        .append(indent).append("}\n");
                registered.add("$moves.push({ " + leg + ", amount: decimal(0) });");
            } else if (statement instanceof CalculationRule branch) {
                ts.append(indent).append("if (").append(expressions.ruleCondition(branch.getCondition())).append(") {\n");
                lowerPlan(ts, indent + "  ", service, expressions, branch.getWhenTrue(), members, registered, positions, false);
                if (!branch.getWhenFalse().isEmpty()) {
                    ts.append(indent).append("} else {\n");
                    lowerPlan(ts, indent + "  ", service, expressions, branch.getWhenFalse(), members, registered, positions, false);
                }
                ts.append(indent).append("}\n");
            } else if (statement instanceof CalculationControl block && block.kind == CalculationControl.Kind.BLOCK
                    && block.appendTarget == null) {
                lowerPlan(ts, indent, service, expressions, block.body, members, registered, positions, false);
            } else if (statement instanceof CalculationControl empty && empty.kind == CalculationControl.Kind.EMPTY) {
                continue;
            } else if (statement instanceof CalculationControl loop && loop.kind == CalculationControl.Kind.EACH && top
                    && members.isEmpty() && index == statements.size() - 1 && loop.local.getType() instanceof SppClass model
                    && loop.condition instanceof Reference reference && loop.local.getType() == loop.condition.getReturnType()
                    && SpringTestEmitter.unitCollection(service, reference.getValue())) {
                String variable = "$local_" + SpringDomainEmitter.localName(loop.local.getName());
                ts.append(indent).append("for (const ").append(variable).append(" of ").append(expressions.value(loop.condition))
                        .append(" ?? []) {\n");
                var loopLegs = new LinkedHashSet<String>();
                var loopPositions = new LinkedHashMap<String, SpringTestEmitter.UnitPosition>();
                lowerPlan(ts, indent + "  ", service, expressions, loop.body, Map.of(loop.local.getName(), model),
                        loopLegs, loopPositions, false);
                ts.append(indent).append("}\n");
                loopPositions.forEach((path, position) -> positions.put(path.startsWith(loop.local.getName() + ".")
                        ? reference.getValue() + path.substring(path.indexOf('.')) : path, position));
                registered.add("for (const " + variable + " of " + expressions.value(loop.condition) + " ?? []) { "
                        + String.join(" ", loopLegs) + " }");
            } else throw unsupported("quantum statement " + statement.getClass().getSimpleName() + " in " + service.getFuncName());
        }
    }

    /** {@code members}: a loop variable over a collection participant, keyed as a member of that collection. */
    private SpringTestEmitter.UnitPosition endpoint(StringBuilder ts, SppService service, Reference reference, String side,
                                                   Map<String, SppClass> members)
            throws CompilationException {
        String[] path = reference.getValue().split("\\.");
        var formal = path.length == 2 ? parameters(service).stream().filter(value -> value.getName().equals(path[0]))
                .findFirst().orElse(null) : null;
        var member = path.length == 2 ? members.get(path[0]) : null;
        var table = formal != null && formal.getArrayDimension() == 0 && formal.getType() instanceof SppClass model
                ? repository.playerTable(model) : member != null ? repository.playerTable(member) : null;
        String receiver = member != null ? "$local_" + SpringDomainEmitter.localName(path[0]) : variable(path[0]);
        var column = table == null ? null : table.column(path[1]);
        if (column == null || !column.field().isQuantum())
            throw unsupported("transfer endpoint " + reference.getValue() + " in " + service.getFuncName());
        // A composite key is named as the transfer journal names it (see compositeKey in settlement.ts).
        var keys = table.keys().stream().map(SpringDomainEmitter.Column::property).toList();
        String key = unitRowKey(receiver, keys);
        String attribute = table.model().getName() + "." + column.property();
        ts.append(side).append(": ").append(quote(attribute)).append(", ").append(side).append("Key: ").append(key);
        return new SpringTestEmitter.UnitPosition(attribute, keys);
    }

    private static String unitRowKey(String receiver, List<String> keys) {
        var parts = keys.stream().map(key -> TsRepository.fact(receiver, key)).toList();
        return parts.size() == 1 ? "String(" + parts.getFirst() + ")" : "compositeKey([" + String.join(", ", parts) + "])";
    }

    private void registerRule(SppService rule) throws CompilationException {
        if (rules.containsKey(rule)) return;
        if (!loweringRules.add(rule)) throw unsupported("recursive calculation " + rule.getFuncName());
        try {
            rules.put(rule, lowerRule(rule));
        } finally {
            loweringRules.remove(rule);
        }
    }

    private String lowerRule(SppService rule) throws CompilationException {
        var expressions = new TsExpressions(rule);
        var statements = rule.getDeclaredJavaStatements();
        if (statements == null || statements.isEmpty()) throw unsupported("rule " + rule.getFuncName());
        var ts = new StringBuilder("export function ").append(rule.getFuncName())
                .append("(").append(signature(rule)).append("): void {\n");
        lowerStatements(ts, "  ", rule, expressions, statements);
        return ts.append("}\n\n").toString();
    }

    private void lowerStatements(StringBuilder ts, String indent, SppService rule, TsExpressions expressions,
                                        List<IJavaStatement> statements) throws CompilationException {
        for (var statement : statements) {
            if (statement instanceof RequireStatement requirement && rule.getServiceType() == check
                    && !requirement.isQuantumConstraint()) {
                var code = requirement.getRejectionCode();
                String value = code instanceof EnumValue member ? quote(member.getValue())
                        : "(" + expressions.value(code) + " ?? 'REJECTION_CODE_REQUIRED')";
                ts.append(indent).append("if (").append(expressions.rejectedWhen(requirement.getCondition()))
                        .append(orderKeysInProject ? ") throw new CheckRejection(" : ") throw new Rejection(")
                        .append(value).append(");\n");
            } else if (statement instanceof AssignExpression assignment && (rule.getServiceType() == calculate
                    || assignment.getLeft() instanceof CalculationReference reference && reference.local)) {
                ts.append(indent).append(expressions.assignment(assignment)).append("\n");
            } else if (statement instanceof CalculationServiceCall call && rule.getServiceType() == calculate) {
                var callee = call.callee;
                if (callee == null || callee.getDeclaringDomain() != rule.getDeclaringDomain()
                        || callee.getServiceType() != calculate
                        || call.resolvedArguments.size() != parameters(callee).size())
                    throw unsupported("projected, delegated, or unresolved calculation call " + call.name
                            + " in " + rule.getFuncName());
                rulesWithCalls.add(rule);
                var arguments = new ArrayList<String>();
                for (var argument : call.resolvedArguments) {
                    String value = expressions.value(argument);
                    if (argument instanceof CalculationReference ref && ref.local && ref.getReturnType() instanceof SppClass model
                            && model.getType() != null) value = "(" + value + ")!";
                    arguments.add(value);
                }
                if (callee.hasLocalServiceBinding()) {
                    emitProviderCall(ts, indent, callee, arguments, call.roleBindings, false, null, Set.of(), List.of());
                } else {
                    registerRule(callee);
                    emitRuleCall(ts, indent, "", callee, arguments, call.roleBindings);
                }
            } else if (statement instanceof CalculationRule branch) {
                ts.append(indent).append("if (").append(expressions.ruleCondition(branch.getCondition())).append(") {\n");
                lowerStatements(ts, indent + "  ", rule, expressions, branch.getWhenTrue());
                if (!branch.getWhenFalse().isEmpty()) {
                    ts.append(indent).append("} else {\n");
                    lowerStatements(ts, indent + "  ", rule, expressions, branch.getWhenFalse());
                }
                ts.append(indent).append("}\n");
            } else if (statement instanceof CalculationControl control) {
                lowerControl(ts, indent, rule, expressions, control);
            } else {
                throw unsupported("rule statement " + statement.getClass().getSimpleName() + " in " + rule.getFuncName());
            }
        }
    }

    private static void emitRuleCall(StringBuilder ts, String indent, String qualifier, SppService callee,
                                     List<String> sources, Map<Integer, SharedPlayerBinding> bindings)
            throws CompilationException {
        if (bindings.isEmpty()) {
            ts.append(indent).append(qualifier).append(callee.getFuncName()).append("(")
                    .append(String.join(", ", sources)).append(");\n");
            return;
        }
        var arguments = new ArrayList<>(sources);
        var merge = new StringBuilder();
        boolean writes = callee.getServiceType() == calculate;
        ts.append(indent).append("{\n");
        String inner = indent + "  ";
        for (var entry : new TreeMap<>(bindings).entrySet()) {
            int index = entry.getKey();
            var binding = entry.getValue();
            var formal = parameters(callee).get(index);
            if (formal.getArrayDimension() != 0 || binding.projection() != null
                    || !(formal.getType() instanceof SppClass view))
                throw unsupported("collection or calculated role projection on " + callee.getFuncName());
            String source = "$source" + index;
            String target = "$role" + index;
            ts.append(inner).append("const ").append(source).append(" = ").append(sources.get(index)).append(";\n")
                    .append(inner).append("const ").append(target).append(" = ").append(source)
                    .append(" == null ? null : model.read").append(view.getName()).append("({});\n");
            arguments.set(index, target + "!");
            for (var fact : binding.fields().entrySet()) {
                var from = binding.source().getField(fact.getValue());
                var to = view.getField(fact.getKey());
                if (from == null || to == null || to.isQuantum() || from.isQuantum()
                        || to.getArrayDimension() != 0 || from.getArrayDimension() != 0
                        || to.getType() instanceof SppClass && to.getType().getType() != null
                        || !to.getType().getName().equals(from.getType().getName()))
                    throw unsupported("non-scalar or converted role fact " + fact.getKey() + " on " + callee.getFuncName());
                String previous = target + "_" + to.getName();
                String oldFact = source + "?." + from.getName() + " ?? null";
                String newFact = target + "." + to.getName();
                ts.append(inner).append("const ").append(previous).append(" = ").append(oldFact).append(";\n")
                        .append(inner).append("if (").append(target).append(") ").append(newFact)
                        .append(" = ").append(previous).append(";\n");
                if (writes) {
                    String changed = TsExpressions.numeric(to) ? "!decimalEquals(" + previous + ", " + newFact + ")"
                            : previous + " !== " + newFact;
                    merge.append(inner).append("if (").append(source).append(" && ").append(target)
                            .append(" && ").append(changed).append(") ")
                            .append(source).append(".").append(from.getName()).append(" = ").append(newFact).append(";\n");
                }
            }
        }
        ts.append(inner).append(qualifier).append(callee.getFuncName()).append("(")
                .append(String.join(", ", arguments)).append(");\n").append(merge).append(indent).append("}\n");
    }

    private void lowerControl(StringBuilder ts, String indent, SppService rule, TsExpressions expressions,
                                     CalculationControl control) throws CompilationException {
        switch (control.kind) {
            case LOCAL -> {
                emitLocal(ts, indent, expressions, control);
                lowerStatements(ts, indent, rule, expressions, control.body);
            }
            case BLOCK -> {
                ts.append(indent).append("{\n");
                lowerStatements(ts, indent + "  ", rule, expressions, control.body);
                ts.append(indent).append("}\n");
            }
            case WHILE -> {
                ts.append(indent).append("while (").append(expressions.value(control.condition)).append(") {\n");
                lowerStatements(ts, indent + "  ", rule, expressions, control.body);
                ts.append(indent).append("}\n");
            }
            case EACH -> {
                if (control.local.getType() != control.condition.getReturnType())
                    throw unsupported("projected collection loop in " + rule.getFuncName());
                ts.append(indent).append("for (const $local_").append(SpringDomainEmitter.localName(control.local.getName()))
                        .append(" of ").append(expressions.value(control.condition)).append(" ?? []) {\n");
                lowerStatements(ts, indent + "  ", rule, expressions, control.body);
                ts.append(indent).append("}\n");
            }
            case FOR -> {
                ts.append(indent).append("{\n");
                lowerStatements(ts, indent + "  ", rule, expressions, control.init);
                var updates = new ArrayList<String>();
                for (var statement : control.update) {
                    if (!(statement instanceof AssignExpression assignment))
                        throw unsupported("loop update in " + rule.getFuncName());
                    String expression = expressions.assignment(assignment);
                    updates.add(expression.substring(0, expression.length() - 1));
                }
                ts.append(indent).append("  for (; ")
                        .append(control.condition == null ? "" : expressions.value(control.condition))
                        .append("; ").append(String.join(", ", updates)).append(") {\n");
                lowerStatements(ts, indent + "    ", rule, expressions, control.body);
                ts.append(indent).append("  }\n").append(indent).append("}\n");
            }
            case SWITCH -> lowerSwitch(ts, indent, rule, expressions, control);
            case PICK -> lowerPick(ts, indent, rule, expressions, control);
            case BREAK -> ts.append(indent).append("break;\n");
            case CONTINUE -> ts.append(indent).append("continue;\n");
            case EMPTY -> { }
            default -> throw unsupported("calculation " + control.kind + " in " + rule.getFuncName());
        }
    }

    static void emitLocal(StringBuilder ts, String indent, TsExpressions expressions, CalculationControl control)
            throws CompilationException {
        ts.append(indent).append("let $local_").append(SpringDomainEmitter.localName(control.local.getName()))
                .append(": ").append(type(control.local, "model.")).append(" = ")
                .append(expressions.initialValue(control.local, control.condition)).append(";\n");
    }

    private void lowerSwitch(StringBuilder ts, String indent, SppService rule, TsExpressions expressions,
                             CalculationControl control) throws CompilationException {
        var selector = control.condition.getReturnType();
        String type = selector.getName();
        if (!(selector instanceof SppEnum) && !Set.of("String", "int").contains(type))
            throw unsupported("switch on " + type + " in " + rule.getFuncName());
        String selected = expressions.value(control.condition);
        if (type.equals("int")) selected = "(" + selected + ")?.toNumber()";
        if (selector instanceof SppEnum enumeration && enumeration.preservesUnknownWireValues())
            selected = "model.member" + type + "(" + selected + ")";
        ts.append(indent).append("switch (").append(selected).append(") {\n");
        for (var statement : control.body) {
            var entry = (CalculationControl) statement;
            if (entry.condition == null) {
                ts.append(indent).append("  default: {\n");
            } else if (selector instanceof SppEnum enumeration) {
                var label = switch (entry.condition) {
                    case EnumValue value -> enumeration.getWireItem(value.getValue());
                    case Literal literal -> {
                        String wire = literal.getValue();
                        if (wire.startsWith("\"") && wire.endsWith("\""))
                            wire = wire.substring(1, wire.length() - 1);
                        yield enumeration.getWireItem(wire);
                    }
                    default -> null;
                };
                if (label == null) throw unsupported("unresolved enum switch label in " + rule.getFuncName());
                ts.append(indent).append("  case model.").append(type).append(".").append(label.getName()).append(": {\n");
            } else if (entry.condition instanceof Literal literal) {
                String label = type.equals("int") ? literal.getValue() : expressions.value(literal);
                if (type.equals("int") && !label.matches("-?(0|[1-9][0-9]*)"))
                    throw unsupported("non-integer switch label in " + rule.getFuncName());
                ts.append(indent).append("  case ").append(label).append(": {\n");
            } else {
                throw unsupported("nonliteral switch label in " + rule.getFuncName());
            }
            lowerStatements(ts, indent + "    ", rule, expressions, entry.body);
            ts.append(indent).append("  }\n");
        }
        ts.append(indent).append("}\n");
    }

    static void lowerPick(StringBuilder ts, String indent, SppService rule, TsExpressions expressions,
                                  CalculationControl control) throws CompilationException {
        if (control.pickKeys.isEmpty()) throw unsupported("unbound collection pick in " + rule.getFuncName());
        String selected = "$local_" + SpringDomainEmitter.localName(control.local.getName());
        String member = "$local_" + CalculationControl.PICK_ELEMENT;
        boolean unique = control.pickMode == CalculationControl.PickMode.ONE;
        var conditions = new ArrayList<String>();
        for (var key : control.pickKeys)
            conditions.add("(" + expressions.value(key.value()) + " != null && " + expressions.value(key.match()) + ")");
        ts.append(indent).append("let ").append(selected).append(": ").append(type(control.local, "model.")).append(" = null;\n")
                .append(indent).append("{\n");
        if (unique) ts.append(indent).append("  let $matches = 0;\n");
        ts.append(indent).append("  for (const ").append(member).append(" of ")
                .append(expressions.value(control.condition)).append(" ?? []) {\n")
                .append(indent).append("    if (").append(String.join(" && ", conditions)).append(") {\n")
                .append(indent).append("      ").append(selected).append(" = ").append(member).append(";\n");
        if (unique) ts.append(indent).append("      $matches++;\n");
        if (control.pickMode == CalculationControl.PickMode.FIRST) ts.append(indent).append("      break;\n");
        ts.append(indent).append("    }\n").append(indent).append("  }\n");
        if (unique) ts.append(indent).append("  if ($matches === 0) throw new Rejection('PICK_MATCH_MISSING');\n")
                .append(indent).append("  if ($matches > 1) throw new Rejection('PICK_MATCH_AMBIGUOUS');\n");
        ts.append(indent).append("}\n");
    }

    String rules() {
        String fakes = roles.providerFakes() ? "import { applyProviderFake } from '../../provider-fakes';\n" : "";
        String body = String.join("", rules.values());
        if (!planPositions.isEmpty()) fakes += """
                import { type Decimal as UnitDecimal } from './decimal';
                function checkOpening(owners: Set<string>, attribute: string, key: string,
                                      given: UnitDecimal | number | string | null | undefined) {
                  const id = JSON.stringify([attribute, key]);
                  if (owners.has(id)) throw new Error("ambiguous unit balance " + attribute + "[" + key + "]");
                  owners.add(id);
                  if (!decimal(given).isZero())
                    throw new Error("quantum conservation violated at " + attribute + "[" + key + "]: opening value " + given);
                }
                """;
        if (body.contains("new CheckRejection(")) fakes += "import { CheckRejection } from './problem';\n";
        if (body.contains("compositeKey(")) fakes += "import { compositeKey } from './settlement';\n";
        return withHelpers(fakes + providerImports(ruleProviderImports) + expressionImports() + """
                import * as model from './model';
                import { Rejection } from './problem';

                """ + body);
    }

    /** The checked-link helper is imported (and its file written) only by code that reads a path through a middle participant. */
    static boolean usesPaths(String code) { return code.contains("requireParticipant("); }

    static boolean usesInstants(String code) {
        return code.contains(INSTANT_IMPORTS);
    }

    private static String withHelpers(String code) {
        // Rules can construct and compare instants even when every model field is text.
        if (!usesInstants(code) && (code.contains("compareInstants(") || code.contains("divideInstants(")
                || code.contains("instantBetween(") || code.contains("instantDate(") || code.contains("instantDifference(")
                || code.contains("instantOf(") || code.contains("instantQuantity(") || code.contains("parseInstant(")
                || code.contains("shiftInstant("))) code = INSTANT_IMPORTS + code;
        return usesPaths(code) ? "import { requireParticipant } from './paths';\n" + code : code;
    }

    ResourceRoutes.FieldUse fieldUsage(SppServiceCall call, String participant, String field)
            throws CompilationException {
        var callee = call.getCallee();
        if (callee == null) return UNUSED;
        var args = call.getSppParameterList();
        for (int index = 0; index < args.size(); index++) {
            String argument = args.get(index).getName();
            if (argument.equals(participant + "." + field) || argument.startsWith(participant + "." + field + "."))
                return INPUT;
            if (!argument.equals(participant)) continue;
            if (!rules.containsKey(callee) || rulesWithCalls.contains(callee)
                    || !call.getSharedPlayerBindings().isEmpty()) return INPUT;
            String member = variable(parameters(callee).get(index).getName()) + "." + field;
            var access = java.util.regex.Pattern.compile("(?<![\\w.])" + java.util.regex.Pattern.quote(member) + "(?![\\w.])");
            for (String line : rules.get(callee).lines().skip(1).toList()) {
                var match = access.matcher(line);
                if (!match.find()) continue;
                if (line.startsWith("  " + member + " = ") && !match.find()) return INITIALIZED;
                return INPUT;
            }
        }
        return UNUSED;
    }
}
