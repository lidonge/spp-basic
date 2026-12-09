package com.servpp.sdk.basic;

import com.servpp.lang.models.*;
import com.servpp.lang.models.app.expr.*;
import com.servpp.sdk.CompilationException;

import java.util.*;

import static com.servpp.sdk.basic.SpringDomainEmitter.variable;
import static com.servpp.sdk.basic.TsNestEmitter.*;

final class TsSettlement {
    private final TsRepository repository;

    TsSettlement(TsRepository repository) {
        this.repository = repository;
    }

    private record Position(String name, int scale) { }

    void emit(StringBuilder ts, String indent, SppScenario scenario, List<SppServiceCall> calls)
            throws CompilationException {
        var declared = new StringBuilder();
        var stages = new StringBuilder();
        var legNames = new ArrayList<String>();
        for (var call : calls) {
            var atomic = call.getCallee();
            var statements = atomic.getDeclaredJavaStatements();
            if (statements == null || statements.isEmpty()) throw unsupported("empty quantum update " + atomic.getFuncName());
            if (!call.getSharedPlayerBindings().isEmpty())
                throw unsupported("projected quantum update " + atomic.getFuncName());
            var bounds = new HashMap<String, QuantumCallBound>();
            for (var bound : call.getQuantumBounds()) {
                if (bound.perMemberMinimum || bound.perMemberMaximum || bounds.putIfAbsent(bound.path, bound) != null)
                    throw unsupported("collection or repeated bounds in " + scenario.getFuncName());
            }
            var aliases = new HashMap<String, String>();
            var formals = TsScenarios.parameters(atomic);
            for (int index = 0; index < formals.size(); index++)
                aliases.put(formals.get(index).getName(), call.getSppParameterList().get(index).getName());
            lowerStages(declared, stages, indent + "  ", indent + "  ", scenario, call, statements,
                    new TsExpressions(atomic, aliases), aliases, bounds, new LinkedHashMap<>(), legNames);
            if (!bounds.isEmpty()) throw unsupported("a bound outside the transfer in " + scenario.getFuncName());
        }
        ts.append(indent).append("{\n").append(declared);
        ts.append(indent).append("  const $settlement = new Settlement(trx);\n");
        ts.append(indent).append("  await $settlement.lock([").append(String.join(", ", legNames)).append("]);\n");
        ts.append(stages);
        ts.append(indent).append("  await $settlement.apply();\n").append(indent).append("}\n");
    }

    private void lowerStages(StringBuilder declarations, StringBuilder stages, String declarationIndent,
                             String indent, SppScenario scenario, SppServiceCall call, List<IJavaStatement> statements,
                             TsExpressions expressions, Map<String, String> aliases, Map<String, QuantumCallBound> bounds,
                             Map<String, Position> positions, List<String> legNames) throws CompilationException {
        for (var statement : statements) {
            if (statement instanceof QuantumTransferStatement transfer) {
                var source = position(declarations, declarationIndent, scenario, call, transfer.source(),
                        aliases, bounds, positions, legNames);
                var destination = position(declarations, declarationIndent, scenario, call, transfer.destination(),
                        aliases, bounds, positions, legNames);
                if (source.scale() != destination.scale())
                    throw unsupported("different balance scales in " + scenario.getFuncName());
                stages.append(indent).append("$settlement.stage(").append(source.name()).append(", ")
                        .append(destination.name()).append(", ").append(source.scale()).append(", ")
                        .append(expressions.value(transfer.amount())).append(");\n");
            } else if (statement instanceof CalculationRule branch) {
                stages.append(indent).append("if (").append(expressions.value(branch.getCondition())).append(") {\n");
                lowerStages(declarations, stages, declarationIndent, indent + "  ", scenario, call,
                        branch.getWhenTrue(), expressions, aliases, bounds, positions, legNames);
                if (!branch.getWhenFalse().isEmpty()) {
                    stages.append(indent).append("} else {\n");
                    lowerStages(declarations, stages, declarationIndent, indent + "  ", scenario, call,
                            branch.getWhenFalse(), expressions, aliases, bounds, positions, legNames);
                }
                stages.append(indent).append("}\n");
            } else if (statement instanceof CalculationControl block && block.kind == CalculationControl.Kind.BLOCK
                    && block.appendTarget == null) {
                lowerStages(declarations, stages, declarationIndent, indent, scenario, call, block.body,
                        expressions, aliases, bounds, positions, legNames);
            } else {
                throw unsupported("quantum statement " + statement.getClass().getSimpleName()
                        + " in " + call.getCallee().getFuncName());
            }
        }
    }

    private Position position(StringBuilder declarations, String indent, SppScenario scenario, SppServiceCall call,
                              Reference endpoint, Map<String, String> aliases, Map<String, QuantumCallBound> bounds,
                              Map<String, Position> positions, List<String> legNames) throws CompilationException {
        var prior = positions.get(endpoint.getValue());
        if (prior != null) return prior;
        String name = "$leg" + legNames.size();
        int scale = leg(declarations, indent, name, scenario, call, endpoint, aliases, bounds);
        var position = new Position(name, scale);
        legNames.add(name);
        positions.put(endpoint.getValue(), position);
        return position;
    }

    private int leg(StringBuilder ts, String indent, String legName, SppScenario scenario, SppServiceCall call, Reference endpoint,
                    Map<String, String> aliases, Map<String, QuantumCallBound> bounds) throws CompilationException {
        String[] path = endpoint.getValue().split("\\.");
        String argument = path.length == 2 ? aliases.get(path[0]) : null;
        var participant = call.getSppParameterList().stream().filter(parameter -> parameter.getName().equals(argument))
                .findFirst().orElse(null);
        var table = participant != null && participant.getType() instanceof SppClass model
                ? repository.playerTable(model) : null;
        var column = table == null ? null : table.column(path[1]);
        if (table == null || table.keys().size() != 1 || column == null || !column.field().isQuantum()
                || !column.type().startsWith("DECIMAL(") && !Set.of("INTEGER", "BIGINT").contains(column.type())
                || !Set.of("int", "long", "String").contains(table.key().field().getType().getName()))
            throw unsupported("transfer endpoint without a scalar key and fixed-scale balance " + endpoint.getValue());
        var bound = bounds.remove(argument + "." + path[1]);
        var expressions = new TsExpressions(scenario);
        String name = variable(argument);
        ts.append(indent).append("const ").append(legName).append(": Leg = {\n");
        property(ts, indent, "table", table.name());
        property(ts, indent, "keyColumn", table.key().name());
        property(ts, indent, "balanceColumn", column.name());
        property(ts, indent, "attribute", quote(table.model().getName() + "." + column.property()));
        property(ts, indent, "key", TsRepository.fact(name, table.key().property()));
        property(ts, indent, "minimum", bound == null || bound.minimum == null ? "null" : expressions.value(bound.minimum));
        property(ts, indent, "maximum", bound == null || bound.maximum == null ? "null" : expressions.value(bound.maximum));
        property(ts, indent, "hydrate", "(balance) => { " + name + "." + path[1] + " = balance; }");
        ts.append(indent).append("};\n");
        if (Set.of("INTEGER", "BIGINT").contains(column.type())) return 0;
        return Integer.parseInt(column.type().substring(column.type().indexOf(',') + 1, column.type().length() - 1).trim());
    }

    private static void property(StringBuilder ts, String indent, String key, String value) {
        ts.append(indent).append("  ").append(key).append(": ").append(value).append(",\n");
    }
}
