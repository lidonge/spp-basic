package com.servpp.sdk.basic;

import com.servpp.lang.models.*;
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
            import { compareDates, dateBetween, dateDifference, dateFact, dateQuantity, divideDates, gregorianFact, isGregorianDate, shiftDate } from './dates';
            import { compareText, concat, matchesBlank, equalsAsciiIgnoreCase, includesFact, textAt, textFact, textSlice } from './text';
            """;
    private final TsRepository repository;
    private final TsQueries queries;
    private final List<SppScenario> scenarios;
    private final Map<SppService, String> rules = new LinkedHashMap<>();
    private final Set<SppService> loweringRules = new HashSet<>();
    private final Set<SppService> rulesWithCalls = new HashSet<>();

    TsScenarios(SppDomain domain, TsRepository repository) {
        this.repository = repository;
        queries = new TsQueries(repository);
        scenarios = domain.getMapsOfClass().values().stream().filter(SppScenario.class::isInstance)
                .map(SppScenario.class::cast).filter(SppScenario::isReal)
                .sorted(Comparator.comparing(SppScenario::getFuncName)).toList();
    }

    List<SppScenario> all() {
        return scenarios;
    }

    static List<SppLocalVar> parameters(SppService service) {
        return service.getServiceBody().getSppLocalVarList();
    }

    String emit() throws CompilationException {
        var ts = new StringBuilder(EXPRESSION_IMPORTS).append("""
                import { Injectable } from '@nestjs/common';
                import type { Kysely } from 'kysely';
                import * as model from './model';
                import * as repository from './repository';
                import * as queries from './queries';
                import * as rules from './rules';
                import { Rejection } from './problem';

                @Injectable()
                export class Service {
                  constructor(private readonly db: Kysely<repository.Database>) {}
                """);
        if (repository.hasQuantum()) ts.insert(0, "import { Settlement, type Leg } from './settlement';\n");
        if (scenarios.stream().anyMatch(TsRequests::coordinated))
            ts.insert(0, "import { coordinate, type RequestContext } from './requests';\nimport { inputAt } from './wire';\n");
        for (var scenario : scenarios) emitScenario(ts, scenario);
        return ts.append("}\n").toString();
    }

    private void emitScenario(StringBuilder ts, SppScenario scenario) throws CompilationException {
        String name = scenario.getFuncName();
        if (scenario.getScenarioType() != serial || scenario.isUsesSystemResult())
            throw unsupported("non-serial or system-result scenario " + name);
        var steps = scenario.getServiceBody().getSppServiceCallList();
        if (steps.size() == 1 && steps.getFirst() instanceof ExecuteBlock block
                && block.getScenarioType() == serial)
            steps = block.getSppServiceCallList();
        boolean transactional = steps.size() == 1 && steps.getFirst() instanceof TransactionBlock;
        if (transactional) {
            var transaction = (TransactionBlock) steps.getFirst();
            if (transaction.isParallelOrdinaryUpdates() || !"REQUIRED".equals(transaction.getPropagation())
                    || !Set.of("", "DB", "LOCAL").contains(Objects.toString(transaction.getDeclaredMode(), "")))
                throw unsupported("transaction options in " + name);
            steps = transaction.getSppServiceCallList();
        } else if (!scenario.isReadonly()) {
            throw unsupported("mutation outside a single transaction in " + name);
        }
        boolean coordinated = TsRequests.coordinated(scenario);
        if (coordinated && !transactional)
            throw unsupported("request coordination outside a single LOCAL transaction on " + name);
        String signature = signature(scenario);
        if (coordinated) signature += (signature.isEmpty() ? "" : ", ") + "$request?: RequestContext";
        ts.append("\n  async ").append(name).append("(").append(signature).append(") {\n");
        if (transactional) ts.append("    return this.db.transaction().execute(async (trx) => {\n");
        var output = new ArrayList<String>();
        var replay = new ArrayList<String>();
        for (var participant : parameters(scenario)) {
            String argument = variable(participant.getName());
            String wire = participant.getParticipantWireName();
            output.add(wire.equals(argument) ? argument : quote(wire) + ": " + argument);
            if (coordinated) replay.add(quote(wire) + ": " + decode(participant,
                    "inputAt($reply, [" + quote(wire) + "])", "model."));
        }
        String reply = "{ " + String.join(", ", output) + " }";
        String indent = transactional ? "      " : "    ";
        if (coordinated) {
            ts.append(indent).append("return coordinate(trx, $request, ").append(TsRequests.policy(scenario))
                    .append(", ").append(reply).append(",\n")
                    .append(indent).append("  ($reply) => ({ ").append(String.join(", ", replay)).append(" }),\n")
                    .append(indent).append("  async () => {\n");
            indent += "    ";
        }
        Set<String> identities = new LinkedHashSet<>();
        collectIdentities(steps, new TsExpressions(scenario), identities);
        for (var target : identities)
            ts.append(indent).append("let ").append(identityFlag(target)).append(" = false;\n");
        emitSteps(ts, scenario, steps, indent, transactional, identities);
        ts.append(indent).append("return ").append(reply).append(";\n");
        if (coordinated) ts.append("        },\n      );\n");
        if (transactional) ts.append("    });\n");
        ts.append("  }\n");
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
            }
        }
    }

    private void emitSteps(StringBuilder ts, SppScenario scenario, List<IServiceBodyStatement> steps,
                           String indent, boolean transactional, Set<String> identities) throws CompilationException {
        String name = scenario.getFuncName();
        for (int index = 0; index < steps.size(); index++) {
            var statement = steps.get(index);
            if (statement instanceof ConditionalBlock branch) {
                var expressions = new TsExpressions(scenario);
                ts.append(indent).append("if (").append(expressions.scenarioCondition(branch.getCondition(), identities)).append(") {\n");
                emitSteps(ts, scenario, branch.getThenStatements(), indent + "  ", transactional, identities);
                if (!branch.getElseStatements().isEmpty()) {
                    ts.append(indent).append("} else {\n");
                    emitSteps(ts, scenario, branch.getElseStatements(), indent + "  ", transactional, identities);
                }
                ts.append(indent).append("}\n");
                continue;
            }
            if (!(statement instanceof SppServiceCall call))
                throw unsupported("scenario statement " + statement.getClass().getSimpleName() + " in " + name);
            if (call.getGuardStatements() != null) throw unsupported("call guard in " + name);
            if (call.getResultTarget() != null) throw unsupported("call result target in " + name);
            if (call.isBreaksTransaction() && (!transactional || call.getCallee() == null
                    || call.getCallee().getServiceType() != check))
                throw unsupported("explicit transaction break outside a local transaction in " + name);
            if (!call.getSharedPlayerBindings().isEmpty()) throw unsupported("mapped call arguments in " + name);
            String target = call.getIdentityTarget();
            if (target != null) {
                ts.append(indent).append("if (!").append(identityFlag(target))
                        .append(") throw new Rejection('PARTICIPANT_NOT_IDENTIFIED');\n");
                continue;
            }
            var callee = call.getCallee();
            if (callee == null || callee instanceof SppScenario || callee.hasLocalServiceBinding())
                throw unsupported("call without a supported local callee in " + name);
            var args = call.getSppParameterList();
            if (args.stream().anyMatch(arg -> !arg.getName().matches("[A-Za-z_][A-Za-z_0-9]*")))
                throw unsupported("non-participant argument in " + name);
            if (!call.getReadKeys().isEmpty()) {
                var body = new StringBuilder();
                if (call.isUniqueRead() && (!call.isPrimaryKeyCovered() || !call.getUniquePredicatePaths().isEmpty())) {
                    emitUniqueRead(body, indent + "  ", call, transactional, identities);
                } else if (queries.handles(callee)) {
                    queries.emitCall(body, indent + "  ", call, transactional, identities);
                } else if (callee.isImplicitParticipantCrud() && callee.getServiceType() == query) {
                    emitCrud(body, indent + "  ", call, transactional, identities);
                } else {
                    throw unsupported("read keys for " + callee.getFuncName());
                }
                emitReadKeys(ts, indent, scenario, call, body);
            } else if (queries.handles(callee)) {
                queries.emitCall(ts, indent, call, transactional, identities);
            } else if (callee.isDeclaredQuantumService()) {
                if (!transactional || !repository.hasQuantum())
                    throw unsupported("quantum update outside the local transaction in " + name);
                var transfers = new ArrayList<SppServiceCall>();
                transfers.add(call);
                while (index + 1 < steps.size() && steps.get(index + 1) instanceof SppServiceCall next
                        && next.getCallee() != null && next.getCallee().isDeclaredQuantumService()) {
                    if (next.getGuardStatements() != null || next.getResultTarget() != null || !next.getReadKeys().isEmpty()
                            || next.isBreaksTransaction() || !next.getSharedPlayerBindings().isEmpty()
                            || next.getSppParameterList().stream().anyMatch(argument -> !argument.getName().matches("[A-Za-z_][A-Za-z_0-9]*")))
                        throw unsupported("scenario statement in quantum settlement on " + name);
                    transfers.add(next);
                    index++;
                }
                new TsSettlement(repository).emit(ts, indent, scenario, transfers);
            } else if (callee.isImplicitParticipantCrud()) {
                emitCrud(ts, indent, call, transactional, identities);
            } else {
                registerRule(callee);
                var names = new ArrayList<String>();
                for (var argument : args) names.add(variable(argument.getName()));
                ts.append(indent).append("rules.").append(callee.getFuncName()).append("(")
                        .append(String.join(", ", names))
                        .append(");\n");
            }
        }
    }

    private void emitCrud(StringBuilder ts, String indent, SppServiceCall call, boolean transactional,
                          Set<String> identities) throws CompilationException {
        var callee = call.getCallee();
        var args = call.getSppParameterList();
        var argument = args.getFirst();
        String model = argument.getType().getName();
        var table = argument.getType() instanceof SppClass type ? repository.playerTable(type) : null;
        String verb = callee.getServiceType() == query ? "find" : callee.getPersistenceOperation();
        if (table == null || args.size() != 1 || verb == null
                || !Set.of("find", "insert", "update", "delete").contains(verb)
                || !transactional && !verb.equals("find")
                || !verb.equals("find") && !table.model().getName().equals(model)
                || verb.equals("update") && table.ordinary().isEmpty())
            throw unsupported("CRUD " + callee.getFuncName());
        ts.append(indent);
        boolean lookup = verb.equals("find");
        String parameter = variable(argument.getName());
        if (lookup && identities.contains(argument.getName()))
            ts.append(identityFlag(argument.getName())).append(" = ");
        ts.append("await repository.").append(verb).append(table.model().getName()).append("(")
                .append(transactional ? "trx" : "this.db").append(", ").append(parameter)
                .append(lookup && transactional ? ", true" : "").append(");\n");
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

    private static String readPath(String path) throws CompilationException {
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
            String converted = TsExpressions.convert(field, "decimal(" + source + ")");
            return source + " == null ? null : " + converted;
        }
        if (TsExpressions.numeric(field))
            return TsExpressions.convert(field, "decimal(" + quote(key.numericLiteral()) + ")");
        String value = key.source() instanceof SppConstant constant ? constant.getLiteral() : key.value();
        if (value.startsWith("\"") || value.equals("true") || value.equals("false")) return value;
        if (value.startsWith("'") && value.endsWith("'"))
            return "\"" + value.substring(1, value.length() - 1).replace("\\'", "'").replace("\"", "\\\"") + "\"";
        throw unsupported("read key literal " + key.target());
    }

    private void emitUniqueRead(StringBuilder ts, String indent, SppServiceCall call, boolean transactional,
                                Set<String> identities) throws CompilationException {
        var callee = call.getCallee();
        var args = call.getSppParameterList();
        var model = callee.getImplicitCrudTarget();
        var table = model == null ? null : repository.table(model.getName());
        if (table == null || args.size() != 1 || args.getFirst().getType() != model
                || !callee.getRoleHydrations().isEmpty())
            throw unsupported("non-primary unique read without a direct local table on " + callee.getFuncName());
        String target = args.getFirst().getName();
        String participant = variable(target);
        ts.append(indent).append("let $unique = ").append(transactional ? "trx" : "this.db")
                .append(".selectFrom(").append(table.name()).append(").selectAll().limit(2);\n");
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
                    .append(column.name()).append(", '=', ").append(TsRepository.encodeValue(column, local, false))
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
        ts.append(indent).append("if ($row) repository.hydrate").append(model.getName())
                .append("(").append(participant).append(", $row);\n");
    }

    static String identityFlag(String target) throws CompilationException {
        return "found_" + variable(target.replace(".", "$"));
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
                        .append(") throw new Rejection(").append(value).append(");\n");
            } else if (statement instanceof AssignExpression assignment && (rule.getServiceType() == calculate
                    || assignment.getLeft() instanceof CalculationReference reference && reference.local)) {
                ts.append(indent).append(expressions.assignment(assignment)).append("\n");
            } else if (statement instanceof CalculationServiceCall call && rule.getServiceType() == calculate) {
                var callee = call.callee;
                if (callee == null || callee.getDeclaringDomain() != rule.getDeclaringDomain()
                        || callee.getServiceType() != calculate || callee.hasLocalServiceBinding()
                        || !call.roleBindings.isEmpty() || call.resolvedArguments.size() != parameters(callee).size())
                    throw unsupported("projected, delegated, or unresolved calculation call " + call.name
                            + " in " + rule.getFuncName());
                registerRule(callee);
                rulesWithCalls.add(rule);
                var arguments = new ArrayList<String>();
                for (var argument : call.resolvedArguments) arguments.add(expressions.value(argument));
                ts.append(indent).append(callee.getFuncName()).append("(")
                        .append(String.join(", ", arguments)).append(");\n");
            } else if (statement instanceof CalculationRule branch) {
                ts.append(indent).append("if (").append(expressions.value(branch.getCondition())).append(") {\n");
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

    private void lowerControl(StringBuilder ts, String indent, SppService rule, TsExpressions expressions,
                                     CalculationControl control) throws CompilationException {
        switch (control.kind) {
            case LOCAL -> {
                ts.append(indent).append("let $local_").append(variable(control.local.getName()))
                        .append(": ").append(type(control.local, "model.")).append(" = ")
                        .append(expressions.initialValue(control.local, control.condition)).append(";\n");
                lowerStatements(ts, indent, rule, expressions, control.body);
            }
            case BLOCK -> {
                if (control.appendTarget != null) throw unsupported("collection append in " + rule.getFuncName());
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
                ts.append(indent).append("for (const $local_").append(variable(control.local.getName()))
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
            case BREAK -> ts.append(indent).append("break;\n");
            case CONTINUE -> ts.append(indent).append("continue;\n");
            case EMPTY -> { }
            default -> throw unsupported("calculation " + control.kind + " in " + rule.getFuncName());
        }
    }

    String rules() {
        return EXPRESSION_IMPORTS + """
                import * as model from './model';
                import { Rejection } from './problem';

                """ + String.join("", rules.values());
    }

    ResourceRoutes.FieldUse fieldUsage(SppServiceCall call, String participant, String field)
            throws CompilationException {
        var callee = call.getCallee();
        if (callee == null) return UNUSED;
        var args = call.getSppParameterList();
        for (int index = 0; index < args.size(); index++) {
            if (!args.get(index).getName().equals(participant)) continue;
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
